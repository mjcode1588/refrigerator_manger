package com.fridge.manager.domain.menu

import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.AiQuotaBucket
import com.fridge.manager.domain.model.AiUsageSummary
import com.fridge.manager.domain.model.FreeQuotaExhaustedNotice
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Phase 24 AI 엔진 선호(`provider_preference`). */
enum class AiProviderPreference(
    val wire: String,
    val label: String,
    val description: String,
) {
    AUTO("auto", "자동 절약", "무료 한도를 가장 아껴 쓰는 경로를 자동으로 골라요 (권장)"),
    OPENAI_BULK("openai_bulk", "GPT-5.6 대량 우선", "대량 작업 모델 gpt-5.6-luna를 먼저 사용해요"),
    GEMINI_FREE("gemini_free", "Gemini 무료 우선", "Gemini 무료 API를 먼저 쓰고 소진되면 대량 모델로 넘어가요"),
    BALANCED_PREMIUM(
        "balanced_premium",
        "고품질 최소사용",
        "상위 모델 잔여량이 부족하면 자동으로 대량 모델을 사용해요",
    ),
    ;

    companion object {
        fun fromWire(value: String?): AiProviderPreference =
            entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/** Phase 24 버킷 상태 칩. */
enum class AiQuotaStatus(val wire: String, val label: String) {
    AVAILABLE("AVAILABLE", "사용 가능"),
    LOW("LOW", "잔여 적음"),
    EXHAUSTED("EXHAUSTED", "소진"),
    UNCONFIGURED("UNCONFIGURED", "미설정"),
    ;

    val isUsable: Boolean
        get() = this == AVAILABLE || this == LOW
}

/** 추천 실패 분류 — HTTP 상태가 아닌 `error.code`로 구분합니다. */
enum class MenuFailureKind {
    DAILY_LIMIT_REACHED,
    FREE_QUOTA_EXHAUSTED,
    NO_FRIDGE_ONLY_MENU_FOUND,
    OTHER,
}

/**
 * Phase 24 무료 AI 사용량·라우팅 순수 로직 (JVM 단위 테스트 대상).
 * ViewModel/화면은 이 함수들만 호출해 상태 판정·포맷을 일관되게 유지합니다.
 */
object AiUsageLogic {

    const val BUCKET_OPENAI_BULK = "openai_bulk"
    const val BUCKET_OPENAI_PREMIUM = "openai_premium"
    const val BUCKET_GEMINI_FREE = "gemini_free"

    const val ERROR_FREE_QUOTA_EXHAUSTED = "AI_FREE_QUOTA_EXHAUSTED"
    const val ERROR_DAILY_LIMIT_REACHED = "AI_DAILY_LIMIT_REACHED"

    /** 서버 기본값과 동일한 클라이언트 보조 판정 임계치 (서버 status 누락 시에만 사용). */
    private const val LOW_PERCENT = 80.0
    private const val SAFETY_MARGIN_PERCENT = 10.0

    val KST: ZoneId = ZoneId.of("Asia/Seoul")

    private val errorJson = Json { ignoreUnknownKeys = true }

    // ---------------------------------------------------------------------
    // 상태 판정
    // ---------------------------------------------------------------------

    /**
     * 버킷 상태: 서버 `status`를 우선 사용하고, 누락·미지 값이면 API 명세 규칙으로 보조 판정합니다.
     * 키 미설정 → UNCONFIGURED, 토큰·요청 중 하나라도 한도의 90% 이상 → EXHAUSTED, 80% 이상 → LOW.
     * 웹검색 한도 소진만으로는 EXHAUSTED가 되지 않습니다.
     */
    fun resolveStatus(bucket: AiQuotaBucket): AiQuotaStatus {
        AiQuotaStatus.entries.firstOrNull { it.wire.equals(bucket.status, ignoreCase = true) }?.let { return it }
        if (!bucket.configured) return AiQuotaStatus.UNCONFIGURED
        val tokenPercent = percent(bucket.tokensUsed, bucket.tokenLimit)
        val requestPercent = bucket.requestLimit?.let { percent(bucket.requestsUsed.toLong(), it.toLong()) } ?: 0.0
        val maxPercent = maxOf(tokenPercent, requestPercent)
        return when {
            maxPercent >= 100.0 - SAFETY_MARGIN_PERCENT -> AiQuotaStatus.EXHAUSTED
            maxPercent >= LOW_PERCENT -> AiQuotaStatus.LOW
            else -> AiQuotaStatus.AVAILABLE
        }
    }

    fun findBucket(quotas: List<AiQuotaBucket>, key: String): AiQuotaBucket? =
        quotas.firstOrNull { it.bucket.equals(key, ignoreCase = true) }

    private fun isBucketUsable(quotas: List<AiQuotaBucket>, key: String): Boolean =
        findBucket(quotas, key)?.let { resolveStatus(it).isUsable } ?: false

    /**
     * 선택지 활성화 여부: 비활성 버킷(EXHAUSTED/UNCONFIGURED)만 쓰는 선택지는 비활성화합니다.
     * Phase 24 이전 서버(quotas 비어 있음)에서는 모두 활성화합니다.
     */
    fun isPreferenceEnabled(preference: AiProviderPreference, quotas: List<AiQuotaBucket>): Boolean {
        if (quotas.isEmpty()) return true
        return when (preference) {
            AiProviderPreference.AUTO ->
                isBucketUsable(quotas, BUCKET_OPENAI_BULK) || isBucketUsable(quotas, BUCKET_GEMINI_FREE)
            AiProviderPreference.OPENAI_BULK -> isBucketUsable(quotas, BUCKET_OPENAI_BULK)
            AiProviderPreference.GEMINI_FREE -> isBucketUsable(quotas, BUCKET_GEMINI_FREE)
            AiProviderPreference.BALANCED_PREMIUM -> isBucketUsable(quotas, BUCKET_OPENAI_PREMIUM)
        }
    }

    /**
     * 추천 버튼 활성 여부: Phase 24 서버가 `active_providers`를 빈 목록으로 내려주면 비활성화.
     * 필드가 없는 구버전 서버(null)는 기존 동작을 유지합니다.
     */
    fun hasActiveProvider(status: AiMenuStatus?): Boolean {
        val active = status?.activeProviders ?: return true
        return active.isNotEmpty()
    }

    /** 가장 이른 다음 리셋 시각 (파싱 불가 값 무시). */
    fun earliestResetAt(quotas: List<AiQuotaBucket>, onlyBuckets: Collection<String>? = null): String? {
        return quotas
            .asSequence()
            .filter { onlyBuckets == null || onlyBuckets.any { key -> key.equals(it.bucket, ignoreCase = true) } }
            .mapNotNull { q -> q.resetsAt?.let { raw -> parseInstant(raw)?.let { raw to it } } }
            .minByOrNull { it.second }
            ?.first
    }

    // ---------------------------------------------------------------------
    // 실패 분류 / 429 AI_FREE_QUOTA_EXHAUSTED
    // ---------------------------------------------------------------------

    fun classifyFailure(serverErrorCode: String?, statusCode: Int?): MenuFailureKind = when {
        serverErrorCode == ERROR_FREE_QUOTA_EXHAUSTED -> MenuFailureKind.FREE_QUOTA_EXHAUSTED
        serverErrorCode == ERROR_DAILY_LIMIT_REACHED -> MenuFailureKind.DAILY_LIMIT_REACHED
        serverErrorCode == TodayMenuLogic.ERROR_NO_FRIDGE_ONLY_MENU_FOUND -> MenuFailureKind.NO_FRIDGE_ONLY_MENU_FOUND
        // error.code를 해석할 수 없는 구버전 429만 일일 한도로 간주
        serverErrorCode.isNullOrBlank() && statusCode == 429 -> MenuFailureKind.DAILY_LIMIT_REACHED
        else -> MenuFailureKind.OTHER
    }

    /** `429 AI_FREE_QUOTA_EXHAUSTED` 에러 본문(`error.details`) 파싱. 다른 코드면 null. */
    fun parseFreeQuotaError(rawBody: String?): FreeQuotaExhaustedNotice? {
        if (rawBody.isNullOrBlank()) return null
        val error = runCatching { errorJson.parseToJsonElement(rawBody).jsonObject["error"]?.jsonObject }
            .getOrNull() ?: return null
        val code = error["code"]?.jsonPrimitive?.contentOrNull
        if (code != ERROR_FREE_QUOTA_EXHAUSTED) return null
        val details = error["details"] as? JsonObject
        return FreeQuotaExhaustedNotice(
            message = error["message"]?.jsonPrimitive?.contentOrNull,
            resetsAt = details?.get("resets_at")?.jsonPrimitive?.contentOrNull,
            exhaustedBuckets = (details?.get("exhausted_buckets") as? JsonArray)
                ?.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                .orEmpty(),
            providerPreference = details?.get("provider_preference")?.jsonPrimitive?.contentOrNull,
        )
    }

    /**
     * 안내 카드 상태 구성: 에러 본문 정보를 우선하고, 없으면(비동기 FAILED) 최신 quotas로 보완합니다.
     */
    fun buildFreeQuotaNotice(
        parsed: FreeQuotaExhaustedNotice?,
        fallbackMessage: String?,
        quotas: List<AiQuotaBucket>,
    ): FreeQuotaExhaustedNotice {
        val exhausted = parsed?.exhaustedBuckets?.takeIf { it.isNotEmpty() }
            ?: quotas.filter { resolveStatus(it) == AiQuotaStatus.EXHAUSTED }.map { it.bucket }
        val resetsAt = parsed?.resetsAt
            ?: earliestResetAt(quotas, exhausted.takeIf { it.isNotEmpty() })
            ?: earliestResetAt(quotas)
        return FreeQuotaExhaustedNotice(
            message = parsed?.message ?: fallbackMessage,
            resetsAt = resetsAt,
            exhaustedBuckets = exhausted,
            providerPreference = parsed?.providerPreference,
        )
    }

    /** 소진 상황에서 아직 시도해 볼 수 있는 다른 엔진 선호 목록. */
    fun alternativePreferences(
        current: AiProviderPreference,
        quotas: List<AiQuotaBucket>,
    ): List<AiProviderPreference> =
        AiProviderPreference.entries.filter { it != current && quotas.isNotEmpty() && isPreferenceEnabled(it, quotas) }

    // ---------------------------------------------------------------------
    // 포맷
    // ---------------------------------------------------------------------

    fun formatNumber(value: Long): String = NumberFormat.getNumberInstance(Locale.KOREA).format(value)

    fun formatPercent(value: Double): String = String.format(Locale.ROOT, "%.1f%%", value.coerceIn(0.0, 100.0))

    /** 진행 바 비율 (0f~1f, 한도 0 이하면 0). */
    fun progressFraction(used: Long, limit: Long?): Float {
        if (limit == null || limit <= 0) return 0f
        return (used.toDouble() / limit.toDouble()).coerceIn(0.0, 1.0).toFloat()
    }

    /** 예: `184,320 / 2,000,000 토큰 · 9.2%`. */
    fun tokenProgressText(bucket: AiQuotaBucket): String =
        "${formatNumber(bucket.tokensUsed)} / ${formatNumber(bucket.tokenLimit)} 토큰 · ${formatPercent(bucket.tokenUsagePercent)}"

    /** 요청 진행 줄 (요청 한도 없음이면 null → 숨김). */
    fun requestProgressText(bucket: AiQuotaBucket): String? {
        val limit = bucket.requestLimit ?: return null
        if (limit <= 0) return null
        val remaining = bucket.requestsRemaining ?: (limit - bucket.requestsUsed).coerceAtLeast(0)
        return "요청 ${formatNumber(bucket.requestsUsed.toLong())} / ${formatNumber(limit.toLong())}회 · ${remaining}회 남음"
    }

    /** 웹검색 진행 줄 (검색 한도 0이면 null → 숨김). */
    fun searchProgressText(bucket: AiQuotaBucket): String? {
        if (bucket.searchLimit <= 0) return null
        return "웹검색 ${bucket.searchesUsed} / ${bucket.searchLimit}회 · ${bucket.searchesRemaining}회 남음"
    }

    /** 잔여 토큰 요약 (예: `181만 토큰 남음`). */
    fun remainingTokensShort(tokens: Long): String = when {
        tokens >= 10_000 -> "${formatNumber(tokens / 10_000)}만 토큰 남음"
        else -> "${formatNumber(tokens)} 토큰 남음"
    }

    /** 버킷 역할 부제. */
    fun bucketRoleLabel(bucketKey: String): String = when (bucketKey.lowercase(Locale.ROOT)) {
        BUCKET_OPENAI_BULK -> "대량 작업 버킷"
        BUCKET_OPENAI_PREMIUM -> "최소 사용 보호 버킷"
        BUCKET_GEMINI_FREE -> "Gemini 무료 API 버킷"
        else -> "AI 버킷"
    }

    /** 미설정 공급자 안내 문구. */
    fun unconfiguredGuide(bucketKey: String): String = when (bucketKey.lowercase(Locale.ROOT)) {
        BUCKET_GEMINI_FREE -> "서버에 Gemini API 키가 설정되지 않아 이 버킷은 추천에 쓰이지 않아요."
        BUCKET_OPENAI_BULK, BUCKET_OPENAI_PREMIUM -> "서버에 OpenAI API 키가 설정되지 않아 이 버킷은 추천에 쓰이지 않아요."
        else -> "API 키가 설정되지 않아 사용할 수 없어요."
    }

    fun taskRoleLabel(taskRole: String): String = when (taskRole.uppercase(Locale.ROOT)) {
        "RECIPE_RESEARCH" -> "레시피 검색"
        "PRICE_RESEARCH" -> "가격 조사"
        "SUPERVISOR" -> "작업 계획"
        "SYNTHESIS" -> "최종 추천 생성"
        "REPAIR" -> "결과 보정"
        else -> taskRole
    }

    /** 결과 카드 `이번 추천 사용량` 한 줄. 사용 기록이 없으면 null. */
    fun usageSummaryLine(summary: AiUsageSummary?): String? {
        if (summary == null || summary.isEmpty) return null
        val parts = buildList {
            add("${formatNumber(summary.totalTokens)} 토큰")
            add("검색 ${summary.searchCalls}회")
            if (summary.modelsUsed.isNotEmpty()) add(summary.modelsUsed.joinToString(", "))
        }
        return parts.joinToString(" · ")
    }

    // ---------------------------------------------------------------------
    // 시각 (KST 변환)
    // ---------------------------------------------------------------------

    fun parseInstant(iso: String?): Instant? {
        val raw = iso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(raw) }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(raw).toInstant() }.getOrNull()
            ?: runCatching { java.time.LocalDateTime.parse(raw).atZone(java.time.ZoneOffset.UTC).toInstant() }.getOrNull()
    }

    /** 리셋 시각 KST 표기: `오늘 오후 3:00 초기화` / `내일 오전 9:00 초기화` / `12월 10일 오전 9:00 초기화`. */
    fun formatResetKst(iso: String?, now: Instant = Instant.now()): String? {
        val instant = parseInstant(iso) ?: return null
        val target = instant.atZone(KST)
        val today = now.atZone(KST).toLocalDate()
        val days = ChronoUnit.DAYS.between(today, target.toLocalDate())
        val time = target.format(DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN))
        val dayLabel = when (days) {
            0L -> "오늘"
            1L -> "내일"
            else -> target.format(DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN))
        }
        return "$dayLabel $time 초기화"
    }

    /** 최근 실행 일시 KST 표기: `12월 8일 오후 8:00`. */
    fun formatRunTimeKst(iso: String?): String {
        val instant = parseInstant(iso) ?: return iso.orEmpty()
        return instant.atZone(KST).format(DateTimeFormatter.ofPattern("M월 d일 a h:mm", Locale.KOREAN))
    }

    private fun percent(used: Long, limit: Long): Double =
        if (limit <= 0) 0.0 else used.toDouble() * 100.0 / limit.toDouble()
}
