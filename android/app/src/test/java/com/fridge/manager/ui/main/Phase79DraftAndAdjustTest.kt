package com.fridge.manager.ui.main

import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.domain.item.ResolvedItemImport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Phase 79: 등록 기본 기한·초기화 뒤 사진, 수량 −/+ 차례 처리. */
@OptIn(ExperimentalCoroutinesApi::class)
class Phase79DraftAndAdjustTest {
    private var today = LocalDate.of(2026, 12, 9)
    private fun newDraft() = AddItemDraftState(today = { today })
    private val photos = CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2))

    @Test
    fun `untouched default expiry follows today`() {
        val draft = newDraft()
        assertEquals("2026-12-16", draft.expiryDate)
        today = LocalDate.of(2026, 12, 15)
        // 며칠 뒤 다시 보거나 등록해도 오늘 기준 +7일
        assertEquals("2026-12-22", draft.expiryDate)
        assertEquals("2026-12-22", draft.lotRows.single().expiryDate)
        assertFalse(draft.expiryDateEdited)
        // 손대지 않은 초안에는 `초기화`가 보이지 않는다
        assertFalse(draft.hasContent)
    }

    @Test
    fun `user picked expiry is kept across days`() {
        val draft = newDraft()
        draft.expiryDate = "2026-12-31"
        today = LocalDate.of(2026, 12, 20)
        assertEquals("2026-12-31", draft.expiryDate)
        assertTrue(draft.expiryDateEdited)
        assertTrue(draft.hasContent)
        draft.clearFields()
        assertFalse(draft.expiryDateEdited)
        assertEquals("2026-12-27", draft.expiryDate)
    }

    @Test
    fun `picking the current default date is not content`() {
        val draft = newDraft()
        draft.expiryDate = "2026-12-16"
        assertFalse(draft.hasContent)
    }

    @Test
    fun `import without expiry uses live default`() {
        val draft = newDraft()
        draft.loadImports(
            listOf(
                ResolvedItemImport(
                    name = "두부", categoryCode = "ETC", locationId = null, quantity = null, unit = null,
                    expiryType = "USE_BY", expiryDate = null, memo = null,
                ),
            ),
        )
        today = LocalDate.of(2026, 12, 10)
        assertEquals("2026-12-17", draft.expiryDate)
    }

    @Test
    fun `photo compressed before reset is dropped`() {
        val draft = newDraft()
        val started = draft.photoGeneration
        draft.name = "우유"
        draft.clearFields()
        assertFalse(draft.acceptCompressedPhotos(started, photos))
        assertNull(draft.photos)
        assertFalse(draft.hasContent)
    }

    @Test
    fun `photo compressed without reset is kept`() {
        val draft = newDraft()
        val started = draft.photoGeneration
        assertTrue(draft.acceptCompressedPhotos(started, photos))
        assertSame(photos, draft.photos)
    }

    @Test
    fun `adjusted quantity rounds and consumes at zero`() {
        assertEquals(3.0, adjustedQuantity(2.0, 1.0)!!, 0.0)
        assertEquals(0.5, adjustedQuantity(1.5, -1.0)!!, 0.0)
        assertNull(adjustedQuantity(1.0, -1.0))
        assertNull(adjustedQuantity(0.5, -1.0))
        assertEquals(30_000_001.0, adjustedQuantity(30_000_000.0, 1.0)!!, 0.0)
    }

    @Test
    fun `rapid taps on one item are applied in order from latest quantity`() = runTest {
        val runner = KeyedSerialRunner<Long>()
        var stored = 2.0 // Room 에 저장된 수량 역할
        val gate = CompletableDeferred<Unit>()
        fun tap(delta: Double) = async {
            runner.run(7L) {
                val current = stored
                gate.await() // 서버 응답 대기
                stored = adjustedQuantity(current, delta) ?: 0.0
            }
        }
        val taps = listOf(tap(1.0), tap(1.0), tap(1.0))
        runCurrent()
        gate.complete(Unit)
        taps.awaitAll()
        assertEquals(5.0, stored, 0.0)
        assertEquals(0, runner.activeKeyCount())
    }

    @Test
    fun `different items do not wait for each other`() = runTest {
        val runner = KeyedSerialRunner<Long>()
        val blockA = CompletableDeferred<Unit>()
        var bDone = false
        val a = async { runner.run(1L) { blockA.await() } }
        runCurrent()
        val b = async { runner.run(2L) { bDone = true } }
        runCurrent()
        assertTrue(bDone)
        blockA.complete(Unit)
        a.await()
        b.await()
        yield()
        assertEquals(0, runner.activeKeyCount())
    }

    @Test
    fun `failed action releases the key`() = runTest {
        val runner = KeyedSerialRunner<Long>()
        val failure = runCatching { runner.run(1L) { error("boom") } }
        assertTrue(failure.isFailure)
        assertEquals(0, runner.activeKeyCount())
        assertEquals(42, runner.run(1L) { 42 })
    }
}
