package com.fridge.manager.ui.main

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
