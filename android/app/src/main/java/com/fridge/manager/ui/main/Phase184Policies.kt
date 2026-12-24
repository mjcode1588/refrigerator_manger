package com.fridge.manager.ui.main

import com.fridge.manager.core.diagnostics.ServerConnectionState
import com.fridge.manager.domain.model.ExpiryState

/**
 * Phase 185: 상세 화면의 `남은 양 기록`을 어디에 보낼지. 병(묶음)이 하나만 보이면 그 병에 보낸다 —
 * 품목 전체로 보내면 서버가 모든 병의 합에서 빼므로 이 기기가 아직 모르는 새 병까지 줄어든다.
 */
object SingleLotConsume {
    fun lotId(lotIds: List<Long>): Long? = lotIds.singleOrNull()
}

/**
 * Phase 184: 앱을 다시 화면에 띄웠을 때 목록을 새로 받을지. 다른 가족이 추가·체크한 내용이 당겨서 새로고침을 하기 전까지
 * 보이지 않던 문제를 막는다. 화면을 자주 오가도 서버를 계속 부르지 않게 [MIN_INTERVAL_MS] 안에는 다시 받지 않는다.
 */
object ForegroundRefresh {
    const val MIN_INTERVAL_MS = 30_000L

    /** [lastRefreshMs] 는 지난번 화면 복귀 새로고침 시각(없으면 `null`). 시계가 뒤로 갔으면 새로 받는다. */
    fun shouldRefresh(lastRefreshMs: Long?, nowMs: Long, connected: Boolean): Boolean {
        if (!connected) return false
        if (lastRefreshMs == null) return true
        val elapsed = nowMs - lastRefreshMs
        return elapsed < 0 || elapsed >= MIN_INTERVAL_MS
    }
}

/**
 * Phase 184: 보내지 못해 `반영 대기`가 된 장보기 체크를 다시 보내는 간격. 기기가 `연결 없음`을 알리지 않는 약한 신호·
 * 서버 재시작에서는 `다시 연결됨` 신호도 오지 않아, 화면을 당기기 전까지 체크가 남아 있었다.
 */
object PendingCheckRetry {
    val DELAYS_MS: List<Long> = listOf(5_000L, 15_000L, 45_000L, 120_000L)

    /** 체크가 대기 상태가 됐을 때 다시 보내기를 예약할지. 기기가 오프라인이면 `다시 연결됨` 동기화(Phase 47)가 맡는다. */
    fun shouldSchedule(online: Boolean, alreadyScheduled: Boolean): Boolean = online && !alreadyScheduled
}

/** Phase 186: 다른 가족이 진행 중이던 추천을 대신 받았을 때의 안내. */
object SharedMenuRecommendation {
    const val MESSAGE = "가족이 먼저 요청한 추천을 함께 보여 드려요. 방금 고른 조건은 반영되지 않았어요."

    fun successMessage(shared: Boolean, menuCount: Int): String =
        if (shared) MESSAGE else "오늘의 메뉴 ${menuCount}가지를 추천했습니다."

    /** 새로 받은 목록에서 기억해 둔 추천이 이미 끝났으면 그 id (기억을 지운다). 진행 중이거나 목록에 없으면 `null`. */
    fun finishedPendingId(pendingId: Long?, statuses: Map<Long, String>): Long? {
        val status = pendingId?.let { statuses[it] } ?: return null
        return pendingId.takeIf { status == "SUCCEEDED" || status == "FAILED" }
    }
}

/** Phase 188: 아직 등록하지 않은 대기 품목이 있을 때 새 AI 답을 채우려면 먼저 확인받는다(말없이 지우지 않는다). */
object ImportReplaceConfirm {
    const val TITLE = "남은 품목을 지우고 채울까요?"
    const val CONFIRM = "새 답으로 채우기"
    const val DISMISS = "취소"

    fun needsConfirm(queueSize: Int): Boolean = queueSize > 0

    /** [queueSize] 는 폼에 채워진 품목을 뺀 대기 품목 수. */
    fun message(queueSize: Int): String =
        "아직 등록하지 않은 품목이 ${queueSize + 1}개 남아 있어요. 새 답으로 채우면 이 품목들은 지워집니다."
}

/**
 * Phase 187: `한 번에 등록`으로 이미 보낸 품목(결과를 모름)을 폼의 버튼으로 다시 보낼 때.
 * 그때와 같은 방식(새 품목·같은 품목에 묶음 1개)이면 그때의 중복 방지 키로 보내 두 번 등록되지 않게 하고,
 * 다른 방식이면 보내지 않고 맞는 버튼을 안내한다(새 키로 보내면 앞 요청과 겹쳐 두 번 들어갈 수 있다).
 */
object PinnedAttemptGuard {
    const val CREATE_FIRST = "이 품목은 이미 새 품목으로 등록됐을 수 있어요. '등록하기'를 눌러 먼저 확인해 주세요."
    const val MERGE_FIRST = "이 품목은 이미 기존 품목에 더해졌을 수 있어요. '기존 품목에 묶음 추가'를 눌러 먼저 확인해 주세요."
    const val CHECK_FRIDGE = "이 품목은 이미 등록됐을 수 있어요. 냉장고 목록에서 확인하고, 들어가 있으면 '이 품목 건너뛰기'를 눌러 주세요."

    /**
     * Phase 188: 표시를 아직 믿을 수 있는지. 오래됐거나(서버가 키를 잊었을 수 있음) 더하려던 품목이 없어졌으면
     * 더 확인할 방법이 없으므로 표시를 버리고 평소처럼 보낸다.
     */
    /**
     * [activeItemIds] 가 `null` 이면 목록을 아직 읽지 못한 것이라 `대상이 없어졌다`고 보지 않는다(Phase 189).
     * 기기 시계가 뒤로 가 나이가 음수여도 버리지 않는다.
     */
    fun isUsable(ageMs: Long, lotTargetId: Long?, activeItemIds: Set<Long>?): Boolean =
        ageMs <= BulkImport.ATTEMPT_VALID_MS &&
            (lotTargetId == null || activeItemIds == null || lotTargetId in activeItemIds)

    /**
     * Phase 189: 다시 보낸 묶음 추가가 `그 요청은 저장되지 않았다`로 확실히 끝났는지. `404`(품목 없음)와
     * 처리 중이 아닌 `409`(끝난 품목·개수 한도)만 해당한다. `409 IDEMPOTENCY_IN_PROGRESS` 는 앞 요청이 아직
     * 처리 중이라는 뜻이므로 표시를 남긴다.
     */
    fun isDefinitiveFailure(httpCode: Int?, errorCode: String?): Boolean = when (httpCode) {
        404 -> true
        409 -> errorCode != IdempotencyKeys.IN_PROGRESS
        else -> false
    }

    sealed interface Decision {
        /** 보낸 적이 없다: 평소처럼 새 키로 보낸다. */
        data object Fresh : Decision

        /** 그때와 같은 방식: 그때의 키로 보낸다. */
        data object UsePinned : Decision

        /** 다른 방식: 보내지 않고 [message] 를 보여 준다. */
        data class Block(val message: String) : Decision
    }

    /** `등록하기`(새 품목). [attemptLotTargetId] 는 보낸 요청이 묶음 추가였을 때 그 품목 id. */
    fun forCreate(hasAttempt: Boolean, attemptLotTargetId: Long?): Decision = when {
        !hasAttempt -> Decision.Fresh
        attemptLotTargetId == null -> Decision.UsePinned
        else -> Decision.Block(MERGE_FIRST)
    }

    /** `기존 품목에 묶음 추가`. 보낸 요청은 묶음 1개였으므로 같은 품목에 1개를 보낼 때만 같은 요청이다. */
    fun forMerge(hasAttempt: Boolean, attemptLotTargetId: Long?, targetId: Long, lotCount: Int): Decision = when {
        !hasAttempt -> Decision.Fresh
        attemptLotTargetId == null -> Decision.Block(CREATE_FIRST)
        attemptLotTargetId == targetId && lotCount == 1 -> Decision.UsePinned
        else -> Decision.Block(CHECK_FRIDGE)
    }
}

/**
 * Phase 190: 선택 업데이트 안내를 다시 띄울지. `나중에`로 닫은 버전은 이번 실행에서 다시 띄우지 않고,
 * 더 새 버전이 나왔거나 강제 업데이트면 띄운다.
 */
object AppUpdateDismissal {
    fun shouldShow(isForceUpdate: Boolean, latestVersionCode: Int, dismissedVersionCode: Int?): Boolean =
        isForceUpdate || dismissedVersionCode == null || latestVersionCode > dismissedVersionCode
}

/** Phase 199: 강제 업데이트로 막힌 연결 화면은 앱이 다시 보일 때마다 서버를 다시 확인한다. */
object ForceUpdateRecheck {
    /**
     * [forceDialogShowing]: 강제 업데이트 창이 떠 있다. Phase 204: 다시 확인이 다른 이유(시간 초과 등)로 실패하면
     * 상태는 일반 실패가 되지만 창은 남아 `다시 연결하기`를 가리므로, 창이 떠 있는 동안에도 다시 확인한다.
     */
    fun shouldRecheck(state: ServerConnectionState, forceDialogShowing: Boolean = false): Boolean =
        state is ServerConnectionState.Failed && (state.isForceUpdate || forceDialogShowing)
}

/** Phase 200: 재고 화면 `임박·만료 N` 칩의 개수 — 범위(장소·카테고리·검색) 안의 임박·당일·만료 품목. */
object UrgentChipCount {
    private val URGENT = setOf(ExpiryState.EXPIRED, ExpiryState.TODAY, ExpiryState.EXPIRING_SOON)

    fun isUrgent(state: ExpiryState): Boolean = state in URGENT

    fun <T> count(items: List<T>, inScope: (T) -> Boolean, stateOf: (T) -> ExpiryState): Int =
        items.count { inScope(it) && isUrgent(stateOf(it)) }
}

/**
 * Phase 201: 이미 가구가 있는 사람이 초대 코드로 다른 가구에 참여한다(가족 구성원 화면).
 * 먼저 `우리집 만들기`를 누른 사람이 나중에 가족의 코드를 입력할 곳이 없던 문제.
 */
object JoinOtherHousehold {
    const val ROW_LABEL = "초대 코드로 다른 가구 참여"
    const val TITLE = "초대 코드로 참여"
    const val BODY = "가족에게 받은 초대 코드를 입력하세요. 참여하면 그 가구의 냉장고를 함께 봅니다. " +
        "지금 가구는 그대로 남고, 냉장고 화면에서 가구를 바꿀 수 있어요."
    const val FIELD_LABEL = "초대 코드"
    const val CONFIRM = "참여"
    const val DISMISS = "취소"
    const val FALLBACK_ERROR = "초대 코드로 참여하지 못했어요. 코드를 다시 확인해 주세요."

    fun canSubmit(code: String, busy: Boolean): Boolean = !busy && InviteCodeInput.isComplete(code)

    fun successMessage(householdName: String): String =
        "'${householdName.trim().ifEmpty { "새 가구" }}'에 참여했어요. 지금 이 가구를 보고 있어요."
}
