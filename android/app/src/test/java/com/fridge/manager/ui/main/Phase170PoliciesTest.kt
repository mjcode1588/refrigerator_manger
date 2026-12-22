package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ResolvedItemImport
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.CancellationException

/** Phase 170: AI가 찾은 여러 품목을 한 번에 등록하는 규칙과 대기열 처리. */
class Phase170PoliciesTest {
    private val today = LocalDate.of(2026, 12, 22)
    private val NOW = System.currentTimeMillis()
    private val locations = listOf(loc(2, "냉장실"), loc(3, "냉동실"))

    private fun rows(vararg items: ResolvedItemImport, active: List<FoodItem> = emptyList()) =
        BulkImport.rows(items.toList(), locations, 2, listOf("VEG", "ETC"), active, today)

    @Test
    fun createsWithDefaultsWhenAiLeftBlanks() {
        val row = rows(import("깐 양파", location = null, category = "없는코드", quantity = null, unit = null)).single()
        val request = (row.action as BulkImportAction.Create).request
        assertEquals(2L, request.locationId)
        assertEquals("VEG", request.category)
        assertEquals(1.0, request.quantity, 0.0)
        assertEquals("NONE", request.expiryType)
        assertNull(request.expiryDate)
        assertEquals("냉장실 · 1개", row.detail)
        assertEquals("기한 없음", row.expiryText)
    }

    @Test
    fun doubtfulItemsCannotBeRegisteredHere() {
        val past = rows(import("두부", expiry = "2026-12-01")).single()
        assertNull(past.action)
        assertTrue(past.problem!!.contains("2026-12-01"))
        assertNull(rows(import(" ")).single().action)
        assertNull(rows(import("우유").copy(expiryType = "USE_BY", expiryDate = null)).single().action)
        // 오늘까지는 지난 날짜가 아니다
        assertNull(rows(import("우유", expiry = "2026-12-22")).single().problem)
    }

    @Test
    fun sameItemInSamePlaceBecomesALot() {
        val milk = food(10, "우유", 2, "USE_BY")
        val row = rows(import("우유", quantity = 2.0, unit = "팩", expiry = "2027-01-05"), active = listOf(milk)).single()
        val action = row.action as BulkImportAction.AddLot
        assertEquals(10L, action.target.id)
        assertEquals("2027-01-05", action.lot.expiryDate)
        assertEquals(2.0, action.lot.quantity, 0.0)
        assertTrue(row.detail.endsWith("있던 품목에 더하기"))
        // 장소가 다르면 새로 등록
        assertTrue(rows(import("우유", location = 3, unit = "팩"), active = listOf(milk)).single().action is BulkImportAction.Create)
        // 기한 없는 품목에 더하면 새 날짜가 사라지므로 새로 등록
        val noExpiry = food(11, "우유", 2, "NONE")
        assertTrue(
            rows(import("우유", unit = "팩", expiry = "2027-01-05"), active = listOf(noExpiry)).single().action
                is BulkImportAction.Create,
        )
    }

    @Test
    fun formEditsAreIncludedAndPastDateStaysFlagged() {
        val draft = AddItemDraftState { today }
        draft.loadImports(listOf(import("두부", expiry = "2026-12-01"), import("만두", location = 3)))
        assertEquals(listOf("2026-12-01", null), draft.bulkImportItems().map { it.expiryDate })
        assertNull(rows(draft.bulkImportItems().first()).single().action)
        draft.name = "순두부"
        assertEquals("순두부", draft.bulkImportItems().first().name)
    }

    @Test
    fun notOfferedForSingleItemOrMultipleLots() {
        val draft = AddItemDraftState { today }
        draft.loadImports(listOf(import("두부")))
        assertTrue(draft.bulkImportItems().isEmpty())
        draft.loadImports(listOf(import("두부"), import("만두")))
        draft.addLotRow()
        assertTrue(draft.bulkImportItems().isEmpty())
    }

    @Test
    fun finishingKeepsOnlyWhatIsLeft() {
        val draft = AddItemDraftState { today }
        draft.loadImports(listOf(import("가"), import("나"), import("다")))
        draft.isSubmitting = true
        draft.bulkProgress = 1 to 3
        assertFalse(draft.finishBulkImport(listOf(import("나"), import("다"))))
        assertEquals("나", draft.name)
        assertEquals(listOf("다"), draft.importQueue.map { it.name })
        assertFalse(draft.isSubmitting)
        assertNull(draft.bulkProgress)
        assertTrue(draft.finishBulkImport(emptyList()))
        assertEquals("", draft.name)
        assertTrue(draft.importQueue.isEmpty())
    }

    @Test
    fun messagesTellWhatHappened() {
        assertEquals("4개를 등록했어요.", BulkImport.resultMessage(4, 0, null))
        assertEquals("3개를 등록했어요. 남은 1개는 하나씩 확인해 주세요.", BulkImport.resultMessage(3, 1, null))
        assertEquals("2개를 등록하고 2개는 남겨 두었어요. 연결 끊김", BulkImport.resultMessage(2, 2, "연결 끊김"))
        assertEquals("등록하지 못했어요. 연결 끊김", BulkImport.resultMessage(0, 4, "연결 끊김"))
        assertTrue(BulkImport.attachesPhoto(10))
        assertFalse(BulkImport.attachesPhoto(11))
    }

    private fun runBulk(
        selected: Set<Int>,
        canContinue: suspend () -> Boolean = { true },
        fail: Map<Int, Exception> = emptyMap(),
    ): Triple<BulkImportOutcome, List<Int>, List<Int>> {
        val sent = mutableListOf<Int>()
        val progress = mutableListOf<Int>()
        val rows = rows(import("가"), import("나"), import("다"), import("라"))
        val outcome = runBlocking {
            BulkImportRunner.run(rows, selected, emptySet(), canContinue, { progress += it }, { it is IOException }) { index, _ ->
                sent += index
                fail[index]?.let { throw it }
            }
        }
        return Triple(outcome, sent, progress)
    }

    private fun BulkImportOutcome.left() = remaining.map { it.name }

    @Test
    fun rejectedItemIsLeftAndTheRestContinue() {
        val (outcome, sent, progress) = runBulk(setOf(0, 1, 3), fail = mapOf(1 to IllegalStateException("422")))
        assertEquals(listOf(0, 1, 3), sent)
        assertEquals(listOf("나", "다"), outcome.left())
        assertEquals(2, outcome.registered.size)
        assertEquals(listOf(1, 2), progress)
        assertEquals("422", outcome.firstError?.message)
    }

    @Test
    fun lostConnectionStopsAndLeavesTheRest() {
        val (outcome, sent, _) = runBulk(setOf(0, 1, 2, 3), fail = mapOf(1 to IOException("끊김")))
        assertEquals(listOf(0, 1), sent)
        assertEquals(listOf("나", "다", "라"), outcome.left())
    }

    @Test
    fun switchingHouseholdStopsSending() {
        var checks = 0
        val (outcome, sent, _) = runBulk(setOf(0, 1, 2), canContinue = { ++checks <= 1 })
        assertEquals(listOf(0), sent)
        assertEquals(listOf("나", "다", "라"), outcome.left())
        assertNull(outcome.firstError)
    }

    @Test
    fun timeoutIsAFailureNotACancellation() {
        val outcome = runBlocking {
            BulkImportRunner.run(rows(import("가"), import("나")), setOf(0, 1), emptySet(), { true }, {}, { true }) { _, _ ->
                withTimeout(1) { delay(1_000) }
            }
        }
        assertEquals(listOf("가", "나"), outcome.left())
        assertTrue(outcome.registered.isEmpty())
    }

    @Test
    fun cancellationIsNotSwallowed() {
        assertThrows(CancellationException::class.java) {
            runBulk(setOf(0), fail = mapOf(0 to CancellationException("닫힘")))
        }
    }

    // ---- Phase 175: 결과를 모르는 품목을 다시 보내도 두 번 등록되지 않게 ----

    private fun pinned(rows: List<BulkImportRow>, selected: Set<Int>): List<BulkImportRow> {
        var n = 0
        return BulkImport.pinAttempts(rows, selected, NOW) { "key-${n++}" }
    }

    @Test
    fun retryKeepsKeyAndMethodEvenIfItemNowAppearsInFridge() {
        val first = pinned(rows(import("우유", unit = "팩")), setOf(0)).single()
        assertEquals("key-0", first.item.attempt?.key)
        // 서버에는 저장됐고 목록 동기화로 나타났다 — 묶음 더하기로 바뀌면 수량이 두 배가 된다
        val saved = food(10, "우유", 2, "NONE")
        val again = rows(first.item, active = listOf(saved)).single()
        assertTrue(again.action is BulkImportAction.Create)
        assertEquals("key-0", pinned(listOf(again), setOf(0)).single().item.attempt?.key)
    }

    @Test
    fun retryOfLotStaysOnTheSameTarget() {
        val milk = food(10, "우유", 2, "NONE")
        val first = pinned(rows(import("우유", unit = "팩"), active = listOf(milk)), setOf(0)).single()
        assertEquals(10L, first.item.attempt?.lotTargetId)
        assertEquals(10L, (rows(first.item, active = listOf(milk)).single().action as BulkImportAction.AddLot).target.id)
        assertNull(rows(first.item).single().action)
    }

    @Test
    fun oldAttemptMustBeCheckedByHand() {
        val item = pinned(rows(import("우유")), setOf(0)).single().item
        val later = NOW + BulkImport.ATTEMPT_VALID_MS + 1
        val row = BulkImport.rows(listOf(item), locations, 2, listOf("ETC"), emptyList(), today, later).single()
        assertNull(row.action)
        assertTrue(row.problem!!.contains("이미 등록됐을 수 있어요"))
    }

    @Test
    fun onlyUnknownOutcomesKeepTheirKey() {
        val rows = pinned(rows(import("가"), import("나"), import("다"), import("라")), setOf(0, 1, 2))
        val outcome = runBlocking {
            BulkImportRunner.run(rows, setOf(0, 1, 2), emptySet(), { true }, {}, { it is IOException }) { index, _ ->
                when (index) {
                    0 -> error("422")
                    1 -> throw IOException("끊김")
                }
            }
        }
        // 거절된 `가`와 보내지 않은 `다`·`라`는 새로 보내도 되고, `나`만 같은 키로 다시 보낸다
        assertEquals(listOf(null, "key-1", null, null), outcome.remaining.map { it.attempt?.key })
        assertTrue(outcome.firstRemains)
    }

    @Test
    fun stoppedBeforeResendingKeepsEarlierKey() {
        val rows = pinned(rows(import("가"), import("나")), setOf(0, 1))
        val outcome = runBlocking {
            BulkImportRunner.run(rows, setOf(0, 1), setOf(1), { true }, {}, { true }) { _, _ -> throw IOException() }
        }
        assertEquals(listOf("key-0", "key-1"), outcome.remaining.map { it.attempt?.key })
    }

    @Test
    fun attemptsSurviveProcessDeath() {
        val draft = AddItemDraftState { today }
        draft.loadImports(listOf(import("가"), import("나")))
        draft.rememberAttempts(pinned(rows(*draft.bulkImportItems().toTypedArray()), setOf(0, 1)).map { it.item })
        val restored = AddItemDraftState { today }
        restored.restoreFrom(draft.toSnapshot())
        assertEquals(listOf("key-0", "key-1"), restored.bulkImportItems().map { it.attempt?.key })
    }

    @Test
    fun formStaysWhenFirstItemRemains() {
        val draft = AddItemDraftState { today }
        draft.loadImports(listOf(import("가"), import("나"), import("다")))
        draft.memo = "직접 적은 메모"
        assertFalse(draft.finishBulkImport(draft.bulkImportItems().filter { it.name != "나" }, firstRemains = true))
        assertEquals("가", draft.name)
        assertEquals("직접 적은 메모", draft.memo)
        assertEquals(listOf("다"), draft.importQueue.map { it.name })
    }

    @Test
    fun missingUnitDoesNotMergeIntoDifferentUnit() {
        // 단위를 모르면 `개`로 보내므로 `팩`인 품목에 더하지 않는다
        val row = rows(import("우유", unit = null), active = listOf(food(10, "우유", 2, "NONE"))).single()
        assertTrue(row.action is BulkImportAction.Create)
    }

    @Test
    fun longMemoIsCutForLots() {
        val item = import("우유", unit = "팩").copy(memo = "가".repeat(300))
        val row = rows(item, active = listOf(food(10, "우유", 2, "NONE"))).single()
        assertEquals(200, (row.action as BulkImportAction.AddLot).lot.memo?.length)
    }

    @Test
    fun unknownOutcomeRule() {
        assertTrue(BulkImport.isOutcomeUnknown(IOException(), null))
        listOf(500, 504, 408, 409).forEach { assertTrue(BulkImport.isOutcomeUnknown(Exception(), it)) }
        listOf(400, 404, 422, 429).forEach { assertFalse(BulkImport.isOutcomeUnknown(Exception(), it)) }
    }

    private fun import(
        name: String,
        location: Long? = 2,
        category: String? = "ETC",
        quantity: Double? = 1.0,
        unit: String? = "개",
        expiry: String? = null,
    ) = ResolvedItemImport(
        name = name, categoryCode = category, locationId = location, quantity = quantity, unit = unit,
        expiryType = if (expiry == null) "NONE" else "USE_BY", expiryDate = expiry, memo = null,
    )

    private fun loc(id: Long, name: String) = StorageLocationNode(
        id = id, householdId = 1, parentId = null, name = name, storageType = "FRIDGE",
        icon = null, sortOrder = id.toInt(), depth = 0, fullPath = name,
    )

    private fun food(id: Long, name: String, locationId: Long, expiryType: String) = FoodItem(
        id = id, householdId = 1, locationId = locationId, locationPath = "", name = name, category = "ETC",
        quantity = 1.0, unit = "팩", expiryDate = null, expiryType = expiryType, dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )
}
