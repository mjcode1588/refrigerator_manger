package com.fridge.manager.ui.main

/**
 * Phase 228: 소비 요청(`POST .../consume`, `POST .../lots/{lotId}/consume`)의 중복 방지 키(Phase 226 서버).
 *
 * 생성 요청의 키([SubmissionKeyStore])와 달리 요청 내용으로 정하지 않는다. `1개 먹기` 를 일부러 두 번 누르면 두 번
 * 빠져야 하므로 **누를 때마다(동작 하나마다) 새 키**를 만든다. 그 동작의 요청 하나가 전송 단계에서 다시 나갈 때
 * (토큰 갱신 뒤 재전송, 연결 재시도)만 같은 키가 쓰여 서버가 한 번만 뺀다. 키는 메모리에만 있고 저장하지 않는다.
 *
 * 화면 동작은 그대로다 — `amount` 소비에 `다시 시도` 를 주지 않는 것([ActionRetryPolicy])도 바뀌지 않는다.
 */
/**
 * Phase 229: 소비 요청이 전송 단계에서 다시 나갔는데 앞 요청이 아직 처리 중이면 서버가 `409 IDEMPOTENCY_IN_PROGRESS`
 * 를 준다. 앞 요청은 그대로 끝나므로 "다시 시도해 주세요"라고 하면 한 번 더 빼게 된다. 잠시 기다렸다 목록을 다시
 * 받고, 수량을 확인하라고만 안내한다(`다시 시도` 없음).
 */
object ConsumeInProgress {
    const val MESSAGE = "처리 중이에요. 잠시 후 목록에서 수량을 확인해 주세요."
    const val SETTLE_DELAY_MS = 1_200L

    fun applies(errorCode: String?): Boolean = errorCode == IdempotencyKeys.IN_PROGRESS
}

object ConsumeActionKeys {
    /**
     * 동작 하나의 새 키. 서버 형식(`[A-Za-z0-9_-]` 1~128자)에 맞지 않으면 `null`(머리글 없이 지금처럼 보낸다 —
     * 형식이 틀린 키는 서버가 `422` 로 거절해 소비 자체가 막힌다).
     */
    fun newActionKey(newKey: () -> String = IdempotencyKeys::newKey): String? =
        newKey().takeIf(IdempotencyKeys::isValid)
}
