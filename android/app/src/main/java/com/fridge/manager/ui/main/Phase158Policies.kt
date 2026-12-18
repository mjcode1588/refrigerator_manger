package com.fridge.manager.ui.main

import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.model.ActivityLogItem
import com.fridge.manager.domain.model.ExpiryState
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Phase 158: `되돌리기` 알림이 보이는 시간. 앞 알림을 기다리는 시간은 세지 않고(알림이 실제로 보일 때부터 잼),
 * 접근성 권장 시간(`AccessibilityManager.calculateRecommendedTimeoutMillis`)을 따른다. 기본은 15초.
 */
object UndoSnackbarTimeout {
    const val BASE_MS = 15_000L

    /** 접근성 권장 시간([recommendedMs], 모르면 `null`)을 보이는 시간으로. 기본보다 짧아지지 않는다. */
    fun resolve(recommendedMs: Long?): Long {
        val value = recommendedMs ?: return BASE_MS
        return if (value <= 0L) BASE_MS else maxOf(BASE_MS, value)
    }
}

/** Phase 158: 활동 기록 배지 색 묶음(화면이 색으로 바꿈). */
enum class ActivityBadgeTone { PRIMARY, SAFE, NEUTRAL, DANGER, WARNING }

/** Phase 158: 활동 기록 배지 이름. 서버 코드가 그대로 보이지 않게 모르는 값은 `변경`. */
object ActivityActionLabel {
    const val UNKNOWN = "변경"

    data class Label(val text: String, val tone: ActivityBadgeTone)

    fun of(actionType: String?): Label = when (actionType?.trim()?.uppercase()) {
        "CREATED" -> Label("등록", ActivityBadgeTone.PRIMARY)
        "UPDATED" -> Label("수정", ActivityBadgeTone.PRIMARY)
        "CONSUMED" -> Label("소비", ActivityBadgeTone.SAFE)
        "PURCHASED" -> Label("구매", ActivityBadgeTone.SAFE)
        "UNPURCHASED" -> Label("구매취소", ActivityBadgeTone.NEUTRAL)
        "CLEARED" -> Label("정리", ActivityBadgeTone.NEUTRAL)
        "DISCARDED" -> Label("폐기", ActivityBadgeTone.DANGER)
        "DELETED" -> Label("삭제", ActivityBadgeTone.DANGER)
        "RESTORED" -> Label("되돌림", ActivityBadgeTone.SAFE)
        "MOVED" -> Label("이동", ActivityBadgeTone.WARNING)
        "JOINED" -> Label("참여", ActivityBadgeTone.PRIMARY)
        "LEFT" -> Label("나감", ActivityBadgeTone.NEUTRAL)
        "OWNER_TRANSFERRED" -> Label("소유자 변경", ActivityBadgeTone.WARNING)
        "LOT_ADDED" -> Label("묶음 추가", ActivityBadgeTone.PRIMARY)
        "LOT_UPDATED" -> Label("묶음 수정", ActivityBadgeTone.PRIMARY)
        "LOT_OPENED" -> Label("개봉", ActivityBadgeTone.WARNING)
        "LOT_DISCARDED" -> Label("묶음 폐기", ActivityBadgeTone.DANGER)
        else -> Label(UNKNOWN, ActivityBadgeTone.NEUTRAL)
    }

    /** 이름이 없는 기록의 대상 이름(`ITEM UPDATED` 대신 `품목`). */
    fun entityLabel(entityType: String?): String = when (entityType?.trim()?.uppercase()) {
        "ITEM" -> "품목"
        "SHOPPING_ITEM" -> "장보기 항목"
        "LOCATION" -> "보관 장소"
        "CATEGORY" -> "분류"
        "MEMBER" -> "구성원"
        "HOUSEHOLD" -> "가구"
        "MENU_RECOMMENDATION" -> "메뉴 추천"
        else -> "기록"
    }

    /** 줄 본문: `닉네임 · 이름`(이름이 없으면 대상 이름). */
    fun rowText(log: ActivityLogItem): String =
        "${log.actorNickname} · ${log.summaryName?.takeIf { it.isNotBlank() } ?: entityLabel(log.entityType)}"
}

/**
 * Phase 158: 활동 기록 줄 `되돌리기` 버튼을 보일지. 서버 되돌리기(Phase 154)와 같은 조건을 앱에서 먼저 본다:
 * 품목의 `CONSUMED`·`DISCARDED`·품목까지 버린 `LOT_DISCARDED` 기록, 24시간 안, 지금 가구의 기록, 기기 목록에서 품목이
 * 보관 중(`ACTIVE`)이 아님, 같은 품목의 더 최근 끝냄 기록이 없음, `409` 로 거절돼 숨긴 기록이 아님.
 */
object ActivityUndoEligibility {
    const val ACTION_LABEL = "되돌리기"
    const val NOT_RESTORABLE_MESSAGE = "되돌릴 수 없어요"
    val WINDOW: Duration = Duration.ofHours(24)

    private val FINISH_ACTIONS = setOf("CONSUMED", "DISCARDED", "LOT_DISCARDED")

    /** 끝냄 기록인지(묶음 폐기는 품목까지 버린 경우만). */
    fun isFinishRecord(log: ActivityLogItem): Boolean {
        if (!log.entityType.equals("ITEM", ignoreCase = true)) return false
        return when (log.actionType.uppercase()) {
            "CONSUMED", "DISCARDED" -> true
            "LOT_DISCARDED" -> log.itemDiscarded == true
            else -> false
        }
    }

    /** 끝낸 지 24시간 안인지(정확히 24시간이면 지남). 시각을 읽지 못하면 보이지 않는다. */
    fun withinWindow(createdAt: String, now: Instant): Boolean {
        val at = AiUsageLogic.parseInstant(createdAt) ?: return false
        // 기기 시계가 조금 느려 미래 시각으로 보여도 방금 끝낸 것으로 본다
        return Duration.between(at, now) < WINDOW
    }

    fun isEligible(
        log: ActivityLogItem,
        now: Instant,
        currentHouseholdId: Long?,
        activeItemIds: Set<Long>,
        hiddenActivityIds: Set<Long> = emptySet(),
        newerFinishedEntityIds: Set<Long> = emptySet(),
    ): Boolean {
        if (!isFinishRecord(log)) return false
        val entityId = log.entityId ?: return false
        val hhId = log.householdId ?: return false
        if (currentHouseholdId == null || hhId != currentHouseholdId) return false
        if (log.id in hiddenActivityIds) return false
        if (entityId in activeItemIds) return false
        if (entityId in newerFinishedEntityIds) return false
        return withinWindow(log.createdAt, now)
    }

    /**
     * 목록 전체에서 버튼을 보일 기록 id. 서버는 품목마다 마지막 끝냄 기록만 되돌리므로 같은 품목은 가장 최근 끝냄
     * 기록(목록 앞쪽 = 최신)에만 보인다. 그 뒤에 되돌림(`RESTORED`)이 있으면 품목이 다시 보관 중이라 [activeItemIds] 로 걸러진다.
     */
    fun eligibleIds(
        logs: List<ActivityLogItem>,
        now: Instant,
        currentHouseholdId: Long?,
        activeItemIds: Set<Long>,
        hiddenActivityIds: Set<Long> = emptySet(),
    ): Set<Long> {
        val seen = mutableSetOf<Long>()
        val out = mutableSetOf<Long>()
        logs.sortedByDescending { it.id }.forEach { log ->
            val entityId = log.entityId
            val isFinish = isFinishRecord(log)
            if (isFinish && isEligible(log, now, currentHouseholdId, activeItemIds, hiddenActivityIds, seen)) {
                out += log.id
            }
            if (isFinish && entityId != null) seen += entityId
        }
        return out
    }

    /** 실패 뒤 버튼을 숨길지(`409 ITEM_NOT_RESTORABLE` — 이미 보관 중·24시간 지남·기록 없음). */
    fun hideAfterFailure(httpCode: Int?): Boolean = httpCode == 409
}

/** Phase 158: 재고 줄 D-day 배지를 화면 읽기에서 읽는 말(`D-3` 대신 `3일 남음`). */
object ExpiryBadgeSpeech {
    const val ROW_CLICK_LABEL = "상세 보기"

    fun of(state: ExpiryState, dDay: Int?, typeLabel: String = ""): String {
        val body = when (state) {
            ExpiryState.EXPIRED -> "${abs(dDay ?: 0)}일 지남"
            ExpiryState.TODAY -> "오늘까지"
            ExpiryState.EXPIRING_SOON, ExpiryState.SAFE -> "${dDay ?: 0}일 남음"
            ExpiryState.NONE -> return "기한 없음"
        }
        return if (typeLabel.isBlank()) body else "$typeLabel $body"
    }
}

/** Phase 158: 먹은 양 빠른 선택 칩 배치(큰 글씨에서 잘리지 않게). */
object ConsumePresetChipLayout {
    /** 칩 글자 최대 줄 수(넘치면 말줄임). */
    const val MAX_LINES = 2

    /** 한 줄에 놓을 칩 수. 큰 글씨([stacked])면 2개씩, 아니면 모두 한 줄. */
    fun columns(count: Int, stacked: Boolean): Int = when {
        count <= 0 -> 1
        stacked -> minOf(2, count)
        else -> count
    }
}

/** Phase 158: 관리 줄 아이콘 버튼(손가락 크기 48dp)과 `⋮` 메뉴 문구. */
object RowIconButtonSize {
    const val TOUCH_DP = 48
    const val MENU_ADD_CHILD = "하위 장소 추가"
    const val MENU_EDIT = "수정"
    const val MENU_DELETE = "삭제"

    /** `⋮` 버튼 화면 읽기 문구(구성원 관리와 같이 `이름 관리`). */
    fun moreLabel(name: String): String = "$name 관리"
}
