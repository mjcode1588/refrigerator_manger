package com.fridge.manager.ui.main

import com.fridge.manager.domain.menu.AiQuotaStatus
import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.model.AiQuotaBucket
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Phase 104: 활동 기록 날짜.
 *
 * 서버는 `created_at` 을 UTC ISO 문자열(`...Z`)로 보내므로 앞 10자리를 그대로 쓰면 00:00~08:59 KST 기록이
 * 전날로 보인다. KST 로 바꾼 날짜(`yyyy-MM-dd`)를 보여 주고, 해석하지 못하면 예전처럼 앞 10자리를 쓴다.
 */
object ActivityLogDate {
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    fun label(createdAt: String): String =
        AiUsageLogic.parseInstant(createdAt)?.atZone(AiUsageLogic.KST)?.format(DATE) ?: createdAt.take(10)

    /**
     * Phase 221: 활동 줄에 시각도 보인다(KST). 오늘 `오늘 오후 3:12`, 어제 `어제 오후 7:40`, 올해 `12월 20일`,
     * 그 이전 해는 `2025-12-20`. 날짜만 보이면 같은 날의 여러 기록을 구분할 수 없고, 되돌리기(24시간)와도 맞지 않았다.
     * 해석하지 못하면 [label] 과 같이 앞 10자리.
     */
    fun labelWithTime(createdAt: String, now: java.time.Instant = java.time.Instant.now()): String {
        val created = AiUsageLogic.parseInstant(createdAt)?.atZone(AiUsageLogic.KST) ?: return createdAt.take(10)
        val today = now.atZone(AiUsageLogic.KST).toLocalDate()
        val time = created.format(DateTimeFormatter.ofPattern("a h:mm", java.util.Locale.KOREAN))
        return when (java.time.temporal.ChronoUnit.DAYS.between(created.toLocalDate(), today)) {
            0L -> "오늘 $time"
            1L -> "어제 $time"
            else -> if (created.year == today.year) {
                created.format(DateTimeFormatter.ofPattern("M월 d일", java.util.Locale.KOREAN))
            } else {
                created.format(DATE)
            }
        }
    }
}

/**
 * Phase 104: `사용 가능한 무료 AI가 없어요` 안내에 붙일 초기화 시각.
 *
 * 설정 안 된 칸(OpenAI 등, 서버가 UTC 0시 = 09:00 KST 를 줌)까지 보면 실제로 풀리지 않는 시각을 안내하게 되므로
 * 설정됨(`configured`)·소진(`EXHAUSTED`) 칸 중 가장 빠른 초기화 시각을 고른다. 그런 칸이 없으면 예전처럼 전체 중 최솟값.
 *
 * Phase 107: 서버는 한도 0(`token_limit <= 0`)으로 끈 칸도 `EXHAUSTED` 로 보내므로 한도 > 0 칸만 본다
 * (서버 `earliest_usable_reset` 과 같은 기준).
 */
object NoFreeAiReset {
    fun resetAt(quotas: List<AiQuotaBucket>): String? {
        val exhausted = quotas.filter {
            it.configured && it.tokenLimit > 0 && it.status.equals(AiQuotaStatus.EXHAUSTED.wire, ignoreCase = true)
        }
        return AiUsageLogic.earliestResetAt(exhausted) ?: AiUsageLogic.earliestResetAt(quotas)
    }
}

/**
 * Phase 104: 앱 시작(포그라운드 복귀)·KST 자정에 AI 메뉴 상태(하루 추천 한도)를 다시 불러온다.
 *
 * 밤에 한도를 다 쓰고 화면을 켜 둔 채 아침에 돌아와도 `오늘 추천 완료 · 내일 0시 초기화`와 비활성 버튼이 남지 않게 한다.
 * 가구가 골라져 있을 때만 불러오고, 같은 이유로 이미 불러오는 중이면 겹쳐 부르지 않는다.
 */
class AiMenuStatusDayReload {
    private val inFlight = InFlightFlag()

    val isLoading: Boolean get() = inFlight.active.value

    /** 불러오기를 시작했으면 `true`, 이미 불러오는 중이라 건너뛰었으면 `false`. */
    fun launchIn(
        scope: CoroutineScope,
        currentHouseholdId: suspend () -> Long?,
        load: suspend (householdId: Long) -> Unit,
    ): Boolean {
        if (!inFlight.tryStart()) return false
        scope.launch {
            try {
                currentHouseholdId()?.let { load(it) }
            } finally {
                inFlight.finish()
            }
        }
        return true
    }
}
