package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ActivityLogItem
import com.fridge.manager.domain.model.ExpiryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Phase 158: 되돌리기 알림 시간, 활동 기록 배지 이름·되돌리기 조건, D-day 화면 읽기 문구, 빠른 선택 칩 배치. */
class Phase158PoliciesTest {

    private val now: Instant = Instant.parse("2026-12-18T12:00:00Z")

    private fun log(
        id: Long = 1L,
        action: String = "CONSUMED",
        entityType: String = "ITEM",
        entityId: Long? = 10L,
        householdId: Long? = 7L,
        createdAt: String = "2026-12-18T10:00:00Z",
        itemDiscarded: Boolean? = null,
        summaryName: String? = "우유",
    ) = ActivityLogItem(
        id = id,
        actorNickname = "엄마",
        entityType = entityType,
        actionType = action,
        summaryName = summaryName,
        createdAt = createdAt,
        householdId = householdId,
        entityId = entityId,
        itemDiscarded = itemDiscarded,
    )

    @Test
    fun undoTimeoutUsesRecommendedOrFallback() {
        assertEquals(15_000L, UndoSnackbarTimeout.resolve(null))
        assertEquals(15_000L, UndoSnackbarTimeout.resolve(0L))
        assertEquals(15_000L, UndoSnackbarTimeout.resolve(-5L))
        assertEquals(15_000L, UndoSnackbarTimeout.resolve(15_000L))
        assertEquals(60_000L, UndoSnackbarTimeout.resolve(60_000L))
        // 권장 시간이 기본보다 짧아도 기본 15초는 지킨다
        assertEquals(15_000L, UndoSnackbarTimeout.resolve(8_000L))
        assertTrue(UndoSnackbarTimeout.BASE_MS > UndoFinishPolicy.UNDO_WINDOW_MS)
    }

    @Test
    fun activityLabelsAreKorean() {
        assertEquals("되돌림", ActivityActionLabel.of("RESTORED").text)
        assertEquals("폐기", ActivityActionLabel.of("DISCARDED").text)
        assertEquals("삭제", ActivityActionLabel.of("DELETED").text)
        assertEquals("소비", ActivityActionLabel.of("consumed").text)
        assertEquals("묶음 폐기", ActivityActionLabel.of("LOT_DISCARDED").text)
        assertEquals(ActivityBadgeTone.DANGER, ActivityActionLabel.of("DISCARDED").tone)
        assertEquals(ActivityBadgeTone.SAFE, ActivityActionLabel.of("RESTORED").tone)
    }

    @Test
    fun unknownActivityTypeFallsBackToKorean() {
        val label = ActivityActionLabel.of("SOMETHING_NEW")
        assertEquals("변경", label.text)
        assertEquals(ActivityBadgeTone.NEUTRAL, label.tone)
        assertEquals("변경", ActivityActionLabel.of(null).text)
        assertEquals("변경", ActivityActionLabel.of("").text)
    }

    @Test
    fun rowTextUsesEntityLabelWhenNameMissing() {
        assertEquals("엄마 · 우유", ActivityActionLabel.rowText(log()))
        assertEquals("엄마 · 품목", ActivityActionLabel.rowText(log(action = "UPDATED", summaryName = null)))
        assertEquals("엄마 · 보관 장소", ActivityActionLabel.rowText(log(entityType = "LOCATION", summaryName = " ")))
        assertEquals("엄마 · 기록", ActivityActionLabel.rowText(log(entityType = "WHATEVER", summaryName = null)))
    }

    @Test
    fun undoEligibleForFinishRecordsOfCurrentHousehold() {
        assertTrue(ActivityUndoEligibility.isEligible(log(), now, 7L, emptySet()))
        assertTrue(ActivityUndoEligibility.isEligible(log(action = "DISCARDED"), now, 7L, emptySet()))
        assertTrue(
            ActivityUndoEligibility.isEligible(log(action = "LOT_DISCARDED", itemDiscarded = true), now, 7L, emptySet()),
        )
        assertFalse(
            ActivityUndoEligibility.isEligible(log(action = "LOT_DISCARDED", itemDiscarded = false), now, 7L, emptySet()),
        )
        assertFalse(ActivityUndoEligibility.isEligible(log(action = "LOT_DISCARDED"), now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(action = "RESTORED"), now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(action = "DELETED"), now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(entityType = "SHOPPING_ITEM"), now, 7L, emptySet()))
    }

    @Test
    fun undoHiddenForOtherHouseholdOrActiveItem() {
        assertFalse(ActivityUndoEligibility.isEligible(log(), now, 8L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(), now, null, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(householdId = null), now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(entityId = null), now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(), now, 7L, setOf(10L)))
        assertFalse(ActivityUndoEligibility.isEligible(log(), now, 7L, emptySet(), hiddenActivityIds = setOf(1L)))
    }

    @Test
    fun undoWindowBoundaryIs24Hours() {
        val justInside = log(createdAt = "2026-12-17T12:00:01Z")
        val exactly = log(createdAt = "2026-12-17T12:00:00Z")
        val older = log(createdAt = "2026-12-16T12:00:00Z")
        assertTrue(ActivityUndoEligibility.isEligible(justInside, now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(exactly, now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(older, now, 7L, emptySet()))
        // 오프셋 표기도 읽고, 기기 시계가 느려 미래로 보이면 방금 끝낸 것으로 본다
        assertTrue(ActivityUndoEligibility.isEligible(log(createdAt = "2026-12-18T19:00:00+09:00"), now, 7L, emptySet()))
        assertTrue(ActivityUndoEligibility.isEligible(log(createdAt = "2026-12-18T12:01:00Z"), now, 7L, emptySet()))
        assertFalse(ActivityUndoEligibility.isEligible(log(createdAt = "not a date"), now, 7L, emptySet()))
    }

    @Test
    fun eligibleIdsOnlyLatestFinishPerItem() {
        val logs = listOf(
            log(id = 5L, action = "DISCARDED", entityId = 10L),
            log(id = 4L, action = "RESTORED", entityId = 10L),
            log(id = 3L, action = "CONSUMED", entityId = 10L),
            log(id = 2L, action = "CONSUMED", entityId = 11L),
            log(id = 1L, action = "CONSUMED", entityId = 12L, householdId = 9L),
        )
        assertEquals(setOf(5L, 2L), ActivityUndoEligibility.eligibleIds(logs, now, 7L, emptySet()))
        assertEquals(setOf(2L), ActivityUndoEligibility.eligibleIds(logs, now, 7L, setOf(10L)))
        assertEquals(setOf(5L), ActivityUndoEligibility.eligibleIds(logs, now, 7L, emptySet(), setOf(2L)))
    }

    @Test
    fun hideAfterFailureOnlyFor409() {
        assertTrue(ActivityUndoEligibility.hideAfterFailure(409))
        assertFalse(ActivityUndoEligibility.hideAfterFailure(404))
        assertFalse(ActivityUndoEligibility.hideAfterFailure(500))
        assertFalse(ActivityUndoEligibility.hideAfterFailure(null))
        assertEquals("되돌릴 수 없어요", ActivityUndoEligibility.NOT_RESTORABLE_MESSAGE)
    }

    @Test
    fun badgeSpeechReadsDaysInKorean() {
        assertEquals("3일 남음", ExpiryBadgeSpeech.of(ExpiryState.EXPIRING_SOON, 3))
        assertEquals("유통기한 3일 남음", ExpiryBadgeSpeech.of(ExpiryState.EXPIRING_SOON, 3, "유통기한"))
        assertEquals("30일 남음", ExpiryBadgeSpeech.of(ExpiryState.SAFE, 30))
        assertEquals("오늘까지", ExpiryBadgeSpeech.of(ExpiryState.TODAY, 0))
        assertEquals("2일 지남", ExpiryBadgeSpeech.of(ExpiryState.EXPIRED, -2))
        assertEquals("소비기한 2일 지남", ExpiryBadgeSpeech.of(ExpiryState.EXPIRED, -2, "소비기한"))
        assertEquals("기한 없음", ExpiryBadgeSpeech.of(ExpiryState.NONE, null, "유통기한"))
        assertEquals("상세 보기", ExpiryBadgeSpeech.ROW_CLICK_LABEL)
    }

    @Test
    fun presetChipColumnsUnderLargeFont() {
        assertEquals(3, ConsumePresetChipLayout.columns(3, stacked = false))
        assertEquals(2, ConsumePresetChipLayout.columns(3, stacked = true))
        assertEquals(1, ConsumePresetChipLayout.columns(1, stacked = true))
        assertEquals(1, ConsumePresetChipLayout.columns(0, stacked = true))
        assertEquals(2, ConsumePresetChipLayout.MAX_LINES)
    }

    @Test
    fun rowMenuLabels() {
        assertEquals(48, RowIconButtonSize.TOUCH_DP)
        assertEquals("냉장실 관리", RowIconButtonSize.moreLabel("냉장실"))
    }
}
