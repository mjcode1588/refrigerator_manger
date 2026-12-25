package com.fridge.manager.domain.model

enum class ExpiryState {
    EXPIRED,
    TODAY,
    EXPIRING_SOON,
    SAFE,
    NONE,
}

data class HouseholdInfo(
    val id: Long,
    val name: String,
    val role: String,
    val regionName: String? = null,
    val preferredMarts: String? = null,
)

data class HouseholdCategory(
    val id: Long,
    val householdId: Long,
    val code: String,
    val name: String,
    val icon: String?,
    val colorHex: String?,
    val sortOrder: Int,
    val isDefault: Boolean,
)

data class StorageLocationNode(
    val id: Long,
    val householdId: Long,
    val parentId: Long?,
    val name: String,
    val storageType: String,
    val icon: String?,
    val sortOrder: Int,
    val depth: Int,
    val fullPath: String,
    val children: List<StorageLocationNode> = emptyList(),
)

data class FoodItem(
    val id: Long,
    val householdId: Long,
    val locationId: Long,
    val locationPath: String,
    val name: String,
    val category: String,
    val quantity: Double,
    val initialQuantity: Double = quantity,
    val unit: String,
    val expiryDate: String?,
    val expiryType: String,
    val dDay: Int?,
    val expiryState: ExpiryState,
    val status: String,
    val memo: String?,
    val detailImageUrl: String? = null,
    val thumbImageUrl: String? = null,
    /** Phase 36: ACTIVE 묶음(FIFO 순서). 구버전 서버·캐시에서는 빈 목록일 수 있다. */
    val lots: List<ItemLot> = emptyList(),
    /** Phase 38: 서버 `updated_at`(ISO-8601). 같은 품목 후보 정렬(최근 수정 순)에 쓴다. */
    val updatedAt: String? = null,
)

/** Phase 36: 품목 안에서 수량·유통기한·개봉일이 같은 단위(묶음, 로트). */
data class ItemLot(
    val id: Long,
    val quantity: Double,
    val initialQuantity: Double = quantity,
    val expiryDate: String?,
    val dDay: Int?,
    val expiryState: ExpiryState,
    val openedAt: String? = null,
    val memo: String? = null,
) {
    val isOpened: Boolean
        get() = openedAt != null
}

data class ActivityLogItem(
    val id: Long,
    val actorNickname: String,
    val entityType: String,
    val actionType: String,
    val summaryName: String?,
    val createdAt: String,
    // Phase 158: 활동 기록 `되돌리기`(지금 가구·품목 id·묶음 폐기가 품목까지 버렸는지)
    val householdId: Long? = null,
    val entityId: Long? = null,
    val itemDiscarded: Boolean? = null,
    // Phase 235: 무엇이 바뀌었는지 짧은 문구(`2개 추가`·`3개 → 1개`). 서버 상세에서 읽을 것이 없으면 null
    val detailText: String? = null,
)

data class ShoppingItem(
    val id: Long,
    val householdId: Long,
    val name: String,
    val category: String,
    val quantity: Double,
    val unit: String,
    val memo: String?,
    val isPurchased: Boolean,
    val purchasedBy: Long?,
    val purchasedByNickname: String?,
    val purchasedAt: String?,
    val createdBy: Long,
    val createdAt: String,
    val updatedAt: String,
    /** Phase 46: 구매 체크가 기기에만 저장되어 서버 반영을 기다리는 중 */
    val isPendingSync: Boolean = false,
)

data class PriceOption(
    val channel: String,
    val storeName: String,
    val productName: String,
    val priceKrw: Int?,
    val priceDisplay: String,
    val distanceOrDelivery: String?,
    val url: String?,
    val note: String?,
)

data class AvailableIngredient(
    val name: String,
    val requiredAmount: String,
    val matchedItemId: Long?,
    val fridgeQuantity: Double?,
    val fridgeUnit: String?,
    val daysUntilExpiry: Int?,
    /** Phase 151: 서버가 보유 양이 모자랄 수 있다고 본 재료(Phase 150 `insufficient: true`). */
    val insufficient: Boolean = false,
)

data class MissingIngredient(
    val name: String,
    val requiredAmount: String,
    val category: String,
    val nearbyMartOptions: List<PriceOption>,
    val onlineShoppingOptions: List<PriceOption>,
)

data class RecommendedMenu(
    val title: String,
    val summary: String,
    val cookMinutes: Int?,
    val difficulty: String,
    val recipeUrl: String?,
    val recipeSource: String,
    val usedExpiringItems: List<String>,
    val availableIngredients: List<AvailableIngredient>,
    val missingIngredients: List<MissingIngredient>,
    val estimatedMissingCostNearbyKrw: Int?,
    val estimatedMissingCostOnlineKrw: Int?,
    // Phase 23 확장 필드
    val usedSelectedItems: List<String> = emptyList(),
    val pantrySeasonings: List<String> = emptyList(),
    val youtubeUrl: String? = null,
    val youtubeVideoId: String? = null,
    val youtubeTitle: String? = null,
    /** Phase 143: 서버가 다시 센 임박 재료 사용 수(Phase 142). 없으면 `null`. */
    val expiringUsedCount: Int? = null,
    /** Phase 149: 서버가 만든 추천 이유(Phase 145 `reason_line`). 없으면 `null`(앱이 직접 조합). */
    val reasonLine: String? = null,
    /** Phase 151: 서버 메뉴 종류(Phase 150 `dish_type`, 앞뒤 공백 제거). 없으면 `null`. */
    val dishType: String? = null,
    /** Phase 164: 이 가구의 메뉴 평가(서버 `feedback`). 없으면 `null`. */
    val feedback: MenuRating? = null,
)

/** Phase 164: 메뉴 평가(`좋아요`·`별로예요`). [wire] 는 서버 값. */
enum class MenuRating(val wire: String) {
    LIKE("LIKE"),
    DISLIKE("DISLIKE"),
    ;

    companion object {
        fun fromWire(raw: String?): MenuRating? = entries.firstOrNull { it.wire == raw?.trim() }
    }
}

/** Phase 149: 가구 못 먹는 재료(Phase 145 `menu-preferences`). [updatedAt] 은 서버 UTC 시각(저장 전이면 `null`). */
data class MenuPreferences(
    val avoidIngredients: List<String>,
    val updatedAt: String?,
)

/** Phase 149: `요리했어요` 서버 기록 결과. [alreadyRecorded] 면 같은 KST 날짜에 이미 기록됨(성공으로 본다). */
data class MenuCookedRecord(
    val id: Long,
    val recommendationId: Long,
    val menuIndex: Int,
    val menuTitle: String,
    val alreadyRecorded: Boolean,
)

data class AiMenuStatus(
    val aiMenuMode: String,
    val pipelineMode: String,
    val openaiModel: String,
    val fallbackModels: List<String>,
    val apiKeyConfigured: Boolean,
    val daisoMcpEnabled: Boolean,
    val dailyLimit: Int = 1,
    val usedToday: Int = 0,
    val remainingToday: Int = 1,
    val resetsAt: String? = null,
    val todayRecommendationId: Long? = null,
    // Phase 24 확장 필드 (구버전 서버는 quotas 빈 목록 / activeProviders null)
    val quotas: List<AiQuotaBucket> = emptyList(),
    val routingStrategy: String? = null,
    val strictFreeTierGuard: Boolean = true,
    val activeProviders: List<String>? = null,
) {
    val isDailyLimitReached: Boolean
        get() = dailyLimit > 0 && remainingToday <= 0
}

/** Phase 24 `AiQuotaBucketStatus` — 무료 AI 버킷별 잔여 사용량. */
data class AiQuotaBucket(
    val bucket: String,
    val label: String,
    val modelName: String,
    val configured: Boolean,
    val tokenLimit: Long,
    val tokensUsed: Long,
    val tokensRemaining: Long,
    val tokenUsagePercent: Double,
    val requestLimit: Int?,
    val requestsUsed: Int,
    val requestsRemaining: Int?,
    val searchLimit: Int,
    val searchesUsed: Int,
    val searchesRemaining: Int,
    val status: String,
    val resetsAt: String?,
)

/** Phase 24 `usage_summary.breakdown[]` — (provider, model, task_role) 단위 합산. */
data class AiUsageBreakdown(
    val provider: String,
    val modelName: String,
    val taskRole: String,
    val requestCount: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val searchCalls: Int,
)

/** Phase 24 `usage_summary` — 추천 1회 실행의 LLM 사용량 합계. */
data class AiUsageSummary(
    val totalTokens: Long = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val searchCalls: Int = 0,
    val modelsUsed: List<String> = emptyList(),
    val breakdown: List<AiUsageBreakdown> = emptyList(),
) {
    val isEmpty: Boolean
        get() = totalTokens <= 0 && searchCalls <= 0 && modelsUsed.isEmpty() && breakdown.isEmpty()
}

/** Phase 24 `GET /menu-recommendations/usage` `recent_runs[]`. */
data class AiUsageRun(
    val recommendationId: Long,
    val status: String,
    val providerPreference: String?,
    val requestedByNickname: String?,
    val createdAt: String,
    val usageSummary: AiUsageSummary,
)

/** Phase 24 `GET /menu-recommendations/usage` 응답. */
data class AiUsageOverview(
    val routingStrategy: String?,
    val strictFreeTierGuard: Boolean,
    val quotaResetTimezone: String?,
    val resetsAt: String?,
    val quotas: List<AiQuotaBucket>,
    val recentRuns: List<AiUsageRun>,
)

/** Phase 24 `429 AI_FREE_QUOTA_EXHAUSTED` 안내 카드 상태. */
data class FreeQuotaExhaustedNotice(
    val message: String?,
    val resetsAt: String?,
    val exhaustedBuckets: List<String> = emptyList(),
    val providerPreference: String? = null,
)

data class MenuRecommendation(
    val id: Long,
    val householdId: Long,
    val requestedByNickname: String? = null,
    /** Phase 186: 새 요청 대신 다른 가족이 진행 중이던 추천을 받았다. */
    val sharedFromOtherMember: Boolean = false,
    val modelName: String,
    val status: String = "SUCCEEDED",
    val progressStage: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val resolvedRegion: String,
    val menus: List<RecommendedMenu>,
    val createdAt: String,
    // Phase 23 확장 필드
    val fridgeOnly: Boolean = false,
    val selectedItemIds: List<Long> = emptyList(),
    val selectedItemNames: List<String> = emptyList(),
    val fallbackNotice: String? = null,
    // Phase 24: 이번 추천 LLM 사용량 (사용 기록 없으면 null 또는 빈 요약)
    val usageSummary: AiUsageSummary? = null,
    /** Phase 153: 이번 추천을 요청할 때의 조건(Phase 152 `request_conditions`). 옛 결과는 `null`. */
    val requestConditions: MenuRequestConditions? = null,
)

/** Phase 153: 추천 요청 조건. [maxCookMinutes] 가 `null` 이면 조리 시간 제한 없음. */
data class MenuRequestConditions(
    val servings: Int?,
    val maxCookMinutes: Int?,
    val fridgeOnly: Boolean,
    val prioritizeExpiring: Boolean,
)

data class AppUpdateInfo(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val downloadUrl: String? = null,
    val expectedSha256: String? = null,
    val isForceUpdate: Boolean,
    /** Phase 96: 강제 업데이트인데 최소 버전을 채우는 새 버전이 아직 없음(내려받기 없이 준비 중 안내) */
    val isPreparing: Boolean = false,
)

data class MonthlyItemStats(
    val month: String,
    val consumedCount: Int,
    val discardedCount: Int,
    val consumptionRatePercent: Int?,
    val topDiscardedCategory: String?,
    // Phase 212: 그 달에 폐기한 품목 이름(최근 순)
    val discardedNames: List<String> = emptyList(),
)

data class FeatureRequestItem(
    val id: Long,
    val userId: Long,
    val userNickname: String,
    val category: String,
    val title: String,
    val content: String,
    val status: String,
    val appVersion: String?,
    val createdAt: String,
)
