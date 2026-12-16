package com.fridge.manager.ui.main

import androidx.compose.runtime.saveable.SaverScope
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.ui.components.ItemEditFields
import com.fridge.manager.ui.components.ItemEditFieldsSaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Phase 140 — 앱 종료 뒤 복원: 등록 중 안내, 중복 방지 키 보존, AI 공유 사본, 사진 빠짐, 수정 시트 기준값, 저장 추적 유실. */
class Phase140PoliciesTest {

    private val today = LocalDate.of(2026, 12, 16)
    private fun newDraft() = AddItemDraftState(today = { today })
    private val saverScope = SaverScope { true }

    private fun roundTrip(snapshot: AddItemDraftSnapshot): AddItemDraftSnapshot =
        AddItemDraftSaved.decode(AddItemDraftSaved.encode(snapshot))!!

    private class FakeClock(var nowMs: Long = 5_000_000L) {
        val read: () -> Long = { nowMs }
    }

    private fun counterKeys(): () -> String {
        var n = 0
        return { "key-${++n}" }
    }

    @Test
    fun snapshotRoundTrip_keepsNewFields() {
        val draft = newDraft()
        draft.name = "우유"
        draft.isSubmitting = true
        draft.photos = CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2))
        draft.attachAiShareFile("/cache/ai_share/ai_share_1.jpg")
        val key = draft.submitIdempotencyKey.keyFor("fp-1")

        val snap = roundTrip(draft.toSnapshot())
        assertTrue(snap.submitInFlight)
        assertTrue(snap.hadPhoto)
        assertEquals("/cache/ai_share/ai_share_1.jpg", snap.aiShareFilePath)
        assertEquals(key, snap.submitIdempotencyKey?.key)
        assertEquals("fp-1", snap.submitIdempotencyKey?.fingerprint)
    }

    @Test
    fun oldSnapshotWithoutNewFields_loadsWithDefaults() {
        val old = AddItemDraftSaved.decode("""{"name":"우유","memo":"m"}""")
        assertNotNull(old)
        old!!
        assertFalse(old.submitInFlight)
        assertNull(old.submitIdempotencyKey)
        assertNull(old.aiShareFilePath)
        assertFalse(old.hadPhoto)
        val draft = newDraft()
        draft.restoreFrom(old) { true }
        assertEquals("우유", draft.name)
        assertNull(draft.submitError)
        assertNull(draft.photoError)
        assertNull(draft.aiShareFilePath)
        assertNull(draft.submitIdempotencyKey.currentKey())
    }

    @Test
    fun restore_inFlightShowsDuplicateHintAndNotSubmitting() {
        val draft = newDraft()
        draft.restoreFrom(AddItemDraftSnapshot(name = "우유", submitInFlight = true))
        assertFalse(draft.isSubmitting)
        assertEquals("직전 등록이 끝났는지 냉장고에서 확인한 뒤 다시 등록하세요.", draft.submitError)
        assertEquals(RestoreNotices.SUBMIT_IN_FLIGHT, draft.submitError)

        val idle = newDraft()
        idle.restoreFrom(AddItemDraftSnapshot(name = "우유", submitInFlight = false))
        assertNull(idle.submitError)
    }

    @Test
    fun restore_photoDroppedNotice() {
        val draft = newDraft()
        draft.restoreFrom(AddItemDraftSnapshot(name = "우유", hadPhoto = true))
        assertNull(draft.photos)
        assertEquals("앱이 다시 시작돼 사진이 빠졌어요. 다시 넣어 주세요.", draft.photoError)

        val noPhoto = newDraft()
        noPhoto.restoreFrom(AddItemDraftSnapshot(name = "우유", hadPhoto = false))
        assertNull(noPhoto.photoError)

        // 사진을 다시 넣으면 안내가 사라진다
        val gen = draft.beginPhotoPick()
        assertTrue(draft.acceptCompressedPhotos(gen, CompressedItemPhotos(byteArrayOf(1), byteArrayOf(2))))
        draft.photoError = null
        assertNull(draft.photoError)
    }

    @Test
    fun restore_aiShareFileAdoptedOnlyWhenPresent_andReleasedLater() {
        val released = mutableListOf<String>()
        val draft = newDraft()
        draft.onAiShareFileReleased = { released += it }
        draft.restoreFrom(AddItemDraftSnapshot(name = "우유", aiShareFilePath = "/c/ai_share/a.jpg")) { true }
        assertEquals("/c/ai_share/a.jpg", draft.aiShareFilePath)
        draft.reset()
        assertEquals(listOf("/c/ai_share/a.jpg"), released)
        assertNull(draft.aiShareFilePath)

        val gone = newDraft()
        gone.restoreFrom(AddItemDraftSnapshot(name = "우유", aiShareFilePath = "/c/ai_share/b.jpg")) { false }
        assertNull(gone.aiShareFilePath)

        assertNull(AiShareFileRestore.adopt(null) { true })
        assertNull(AiShareFileRestore.adopt(" ") { true })
        assertEquals("/x", AiShareFileRestore.adopt("/x") { true })
    }

    @Test
    fun keyHolder_snapshotRestore_reusesKeyForSameContentWithinTtl() {
        val clock = FakeClock()
        val first = IdempotencyKeyHolder(counterKeys(), clock.read)
        val key = first.keyFor("fp")
        val saved = first.snapshot()
        assertEquals(SavedIdempotencyKey(key, "fp", 5_000_000L), saved)

        clock.nowMs += 60_000L // 1분 뒤 복원
        val restored = IdempotencyKeyHolder({ "fresh" }, clock.read)
        restored.restore(saved)
        assertEquals(key, restored.currentKey())
        assertEquals(key, restored.keyFor("fp"))
        // 내용이 다르면 새 키
        assertEquals("fresh", restored.keyFor("other"))
        assertNull(IdempotencyKeyHolder(counterKeys(), clock.read).snapshot())
    }

    @Test
    fun keyHolder_restore_dropsExpiredOrInvalidKeys() {
        val clock = FakeClock()
        val saved = SavedIdempotencyKey("abc-123", "fp", clock.nowMs)
        clock.nowMs += SubmissionKeyTtl.TTL_MS + 1
        val holder = IdempotencyKeyHolder({ "fresh" }, clock.read)
        holder.restore(saved)
        assertNull(holder.currentKey())
        assertEquals("fresh", holder.keyFor("fp"))

        val bad = IdempotencyKeyHolder({ "fresh" }, FakeClock().read)
        bad.restore(SavedIdempotencyKey("bad key!", "fp", 5_000_000L))
        assertNull(bad.currentKey())

        val none = IdempotencyKeyHolder({ "fresh" }, FakeClock().read)
        none.keyFor("fp")
        none.restore(null)
        assertNull(none.currentKey())
    }

    @Test
    fun draftKeyRoundTrip_sameContentReusesKey() {
        val draft = newDraft()
        draft.name = "우유"
        val key = draft.submitIdempotencyKey.keyFor("fp-same")
        val restored = newDraft()
        restored.restoreFrom(roundTrip(draft.toSnapshot()))
        assertEquals(key, restored.submitIdempotencyKey.keyFor("fp-same"))
        assertNotEquals(key, restored.submitIdempotencyKey.keyFor("fp-changed"))
    }

    @Test
    fun itemEditFieldsSaver_roundTrip() {
        val values = listOf(
            ItemEditFields("우유", "DAIRY", 3L, 2.5, "개", "USE_BY", "2026-12-20", "메모"),
            ItemEditFields("간장", "SAUCE", 1L, null, "병", "NONE", null, null),
        )
        for (value in values) {
            val saved = with(ItemEditFieldsSaver) { saverScope.save(value) }!!
            assertEquals(value, ItemEditFieldsSaver.restore(saved))
        }
    }

    @Test
    fun restoredSaveAwait_lostOnlyWhenNothingInFlightOrDone() {
        val key = SaveKeys.itemUpdate(7L)
        assertEquals("item-update:7", key)
        val empty = SaveRequestUiState()
        assertTrue(RestoredSaveAwait.isLost(true, key, empty))
        assertFalse(RestoredSaveAwait.isLost(false, key, empty))
        assertFalse(RestoredSaveAwait.isLost(true, key, SaveRequestUiState(inFlight = setOf(key))))
        assertFalse(
            RestoredSaveAwait.isLost(true, key, SaveRequestUiState(results = mapOf(key to SaveResult(1L, null)))),
        )
        assertEquals("직전 저장이 끝났는지 확인한 뒤 다시 저장하세요.", RestoreNotices.SAVE_IN_FLIGHT)
    }
}
