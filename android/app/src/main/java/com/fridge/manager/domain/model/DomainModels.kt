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
)

data class ActivityLogItem(
    val id: Long,
    val actorNickname: String,
    val entityType: String,
    val actionType: String,
    val summaryName: String?,
    val createdAt: String,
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
) {
    val isDailyLimitReached: Boolean
        get() = dailyLimit > 0 && remainingToday <= 0
}

data class MenuRecommendation(
    val id: Long,
    val householdId: Long,
    val requestedByNickname: String? = null,
    val modelName: String,
    val status: String = "SUCCEEDED",
    val progressStage: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val resolvedRegion: String,
    val menus: List<RecommendedMenu>,
    val createdAt: String,
)

data class AppUpdateInfo(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val downloadUrl: String? = null,
    val expectedSha256: String? = null,
    val isForceUpdate: Boolean,
)

data class MonthlyItemStats(
    val month: String,
    val consumedCount: Int,
    val discardedCount: Int,
    val consumptionRatePercent: Int?,
    val topDiscardedCategory: String?,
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
