package com.fridge.manager.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
)

@Serializable
data class RegisterRequest(
    val username: String,
    val password: String,
    val nickname: String,
    @SerialName("registration_code") val registrationCode: String,
)

@Serializable
data class ApiErrorBody(
    val code: String? = null,
    val message: String? = null,
    @SerialName("request_id") val requestId: String? = null,
    val details: Map<String, JsonElement>? = null,
)

@Serializable
data class ApiErrorEnvelope(
    val error: ApiErrorBody? = null,
)

@Serializable
data class DevLoginRequest(
    val nickname: String,
    val email: String? = null,
)

@Serializable
data class RefreshRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
data class UserSummaryDto(
    val id: Long,
    val nickname: String,
    val email: String? = null,
)

@Serializable
data class TokenResponseDto(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("token_type") val tokenType: String = "bearer",
    @SerialName("expires_in") val expiresIn: Int,
    val user: UserSummaryDto,
)

@Serializable
data class UserHouseholdBriefDto(
    val id: Long,
    val name: String,
    val role: String,
)

@Serializable
data class UserMeDto(
    val id: Long,
    val nickname: String,
    val email: String? = null,
    val households: List<UserHouseholdBriefDto> = emptyList(),
)

@Serializable
data class UpdateUserMeRequest(
    val nickname: String,
)

/** Phase 156: `POST /users/me/password` — 응답은 로그인과 같은 [TokenResponseDto]. */
@Serializable
data class ChangePasswordRequest(
    @SerialName("current_password") val currentPassword: String,
    @SerialName("new_password") val newPassword: String,
)

/**
 * Phase 156: `PATCH /households/{id}/members/{userId}` — 서버는 `{"role": "OWNER"}`(방장 넘기기)만 받는다.
 * 기본값은 직렬화되지 않으므로(`encodeDefaults = false`) 기본값을 두지 않는다.
 */
@Serializable
data class UpdateMemberRoleRequest(
    val role: String,
)

@Serializable
data class CreateHouseholdRequest(
    val name: String,
    @SerialName("create_default_locations") val createDefaultLocations: Boolean = true,
)

@Serializable
data class UpdateHouseholdRequest(
    val name: String,
)

@Serializable
data class JoinHouseholdRequest(
    val code: String,
)

@Serializable
data class UpdateHouseholdLocationRequest(
    @SerialName("region_name") val regionName: String? = null,
    @SerialName("preferred_marts") val preferredMarts: String? = null,
    /** Phase 136: `true` 면 보낸 칸만 바꾼다(빠진 칸 그대로, `""` 는 지움). 기본값이라 `false` 는 보내지 않는다. */
    val partial: Boolean = false,
)

@Serializable
data class HouseholdDto(
    val id: Long,
    val name: String,
    val role: String,
    @SerialName("region_name") val regionName: String? = null,
    @SerialName("preferred_marts") val preferredMarts: String? = null,
    @SerialName("created_at") val createdAt: String,
)

@Serializable
data class HouseholdMemberDto(
    @SerialName("user_id") val userId: Long,
    val nickname: String,
    val email: String? = null,
    val role: String,
    @SerialName("joined_at") val joinedAt: String,
)

@Serializable
data class CreateInviteRequest(
    @SerialName("expires_in_hours") val expiresInHours: Int = 24,
    @SerialName("max_uses") val maxUses: Int = 5,
)

@Serializable
data class InviteCodeDto(
    val code: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("max_uses") val maxUses: Int,
    @SerialName("used_count") val usedCount: Int,
)

@Serializable
data class CreateLocationRequest(
    @SerialName("parent_id") val parentId: Long? = null,
    val name: String,
    @SerialName("storage_type") val storageType: String = "CUSTOM",
    val icon: String? = null,
    // Phase 88: 기본값(null)은 JSON 에 싣지 않는다 → 서버가 같은 상위의 마지막 순서 + 1 (Phase 86)
    @SerialName("sort_order") val sortOrder: Int? = null,
)

@Serializable
data class UpdateLocationRequest(
    @SerialName("parent_id") val parentId: Long? = null,
    @SerialName("change_parent") val changeParent: Boolean = false,
    val name: String? = null,
    @SerialName("storage_type") val storageType: String? = null,
    /** Phase 88: null = 보내지 않음(그대로), `""` = 지움(유형 따라 기본 아이콘) */
    val icon: String? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
)

@Serializable
data class CategoryDto(
    val id: Long,
    @SerialName("household_id") val householdId: Long,
    val code: String,
    val name: String,
    val icon: String? = null,
    @SerialName("color_hex") val colorHex: String? = null,
    @SerialName("sort_order") val sortOrder: Int = 0,
    @SerialName("is_default") val isDefault: Boolean = false,
)

@Serializable
data class CreateCategoryRequest(
    val name: String,
    val icon: String? = null,
    @SerialName("color_hex") val colorHex: String? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
)

@Serializable
data class UpdateCategoryRequest(
    val name: String? = null,
    val icon: String? = null,
    @SerialName("color_hex") val colorHex: String? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
)

@Serializable
data class LocationNodeDto(
    val id: Long,
    @SerialName("household_id") val householdId: Long,
    @SerialName("parent_id") val parentId: Long? = null,
    val name: String,
    @SerialName("storage_type") val storageType: String,
    val icon: String? = null,
    @SerialName("sort_order") val sortOrder: Int = 0,
    val depth: Int = 0,
    @SerialName("full_path") val fullPath: String = "",
    val children: List<LocationNodeDto> = emptyList(),
)

@Serializable
data class CreateItemRequest(
    @SerialName("location_id") val locationId: Long,
    val name: String,
    val category: String = "ETC",
    val quantity: Double = 1.0,
    val unit: String = "개",
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("expiry_type") val expiryType: String = "USE_BY",
    val memo: String? = null,
    @SerialName("detail_image_key") val detailImageKey: String? = null,
    @SerialName("thumb_image_key") val thumbImageKey: String? = null,
    // Phase 36: 2개 이상이면 묶음별 수량·기한으로 등록 (있으면 서버가 최상위 quantity·expiry_date 무시)
    val lots: List<CreateItemLotRequest>? = null,
)

/** Phase 36: 품목 생성 `lots[]` 원소이자 `POST .../items/{id}/lots` 본문. */
@Serializable
data class CreateItemLotRequest(
    val quantity: Double,
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("opened_at") val openedAt: String? = null,
    val memo: String? = null,
)

/** Phase 36: `POST .../lots/{lot_id}/open` 본문 (모두 선택, 생략 시 서버 기본값). */
@Serializable
data class OpenItemLotRequest(
    val quantity: Double? = null,
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("opened_at") val openedAt: String? = null,
)

/** Phase 36: `PATCH .../lots/{lot_id}` 본문. */
@Serializable
data class UpdateItemLotRequest(
    val quantity: Double? = null,
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("clear_expiry_date") val clearExpiryDate: Boolean = false,
    @SerialName("opened_at") val openedAt: String? = null,
    @SerialName("clear_opened_at") val clearOpenedAt: Boolean = false,
    val memo: String? = null,
    @SerialName("clear_memo") val clearMemo: Boolean = false,
)

/** Phase 36: `ItemLotResponse`. */
@Serializable
data class ItemLotDto(
    val id: Long,
    @SerialName("item_id") val itemId: Long,
    val quantity: Double,
    @SerialName("initial_quantity") val initialQuantity: Double? = null,
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("d_day") val dDay: Int? = null,
    @SerialName("expiry_state") val expiryState: String? = null,
    @SerialName("opened_at") val openedAt: String? = null,
    val memo: String? = null,
    val status: String = "ACTIVE",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class UpdateItemRequest(
    @SerialName("location_id") val locationId: Long? = null,
    val name: String? = null,
    val category: String? = null,
    val quantity: Double? = null,
    /** Phase 136: 수량 `−`/`+` 차이. [quantity] 와 함께 보내지 않는다(서버 `422`). */
    @SerialName("quantity_delta") val quantityDelta: Double? = null,
    val unit: String? = null,
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("clear_expiry_date") val clearExpiryDate: Boolean = false,
    @SerialName("expiry_type") val expiryType: String? = null,
    val memo: String? = null,
    @SerialName("clear_memo") val clearMemo: Boolean = false,
    // Phase 32: 사진 교체(업로드한 새 키) / 삭제. 사진을 건드리지 않으면 보내지 않는다.
    @SerialName("detail_image_key") val detailImageKey: String? = null,
    @SerialName("thumb_image_key") val thumbImageKey: String? = null,
    @SerialName("clear_images") val clearImages: Boolean = false,
)

@Serializable
data class ConsumeItemRequest(
    val amount: Double? = null,
    @SerialName("remaining_quantity") val remainingQuantity: Double? = null,
    val note: String? = null,
    // Phase 36: 있으면 그 묶음만 소비, 없으면 서버가 FIFO로 분배. 묶음 소비 API 본문에서는 비워 둔다.
    @SerialName("lot_id") val lotId: Long? = null,
)

@Serializable
data class ItemDto(
    val id: Long,
    @SerialName("household_id") val householdId: Long,
    @SerialName("location_id") val locationId: Long,
    @SerialName("location_path") val locationPath: String,
    val name: String,
    val category: String,
    val quantity: Double,
    @SerialName("initial_quantity") val initialQuantity: Double? = null,
    val unit: String,
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("expiry_type") val expiryType: String,
    @SerialName("d_day") val dDay: Int? = null,
    @SerialName("expiry_state") val expiryState: String,
    val status: String,
    val memo: String? = null,
    @SerialName("detail_image_key") val detailImageKey: String? = null,
    @SerialName("thumb_image_key") val thumbImageKey: String? = null,
    @SerialName("detail_image_url") val detailImageUrl: String? = null,
    @SerialName("thumb_image_url") val thumbImageUrl: String? = null,
    @SerialName("updated_at") val updatedAt: String,
    // Phase 36: ACTIVE 묶음(FIFO 순서). 구버전 서버는 보내지 않으므로 빈 목록.
    val lots: List<ItemLotDto> = emptyList(),
    @SerialName("lot_count") val lotCount: Int? = null,
)

@Serializable
data class PhotoUploadUrlRequest(
    @SerialName("detail_size_bytes") val detailSizeBytes: Int,
    @SerialName("thumb_size_bytes") val thumbSizeBytes: Int,
    @SerialName("content_type") val contentType: String = "image/webp",
)

@Serializable
data class PhotoUploadUrlResponse(
    @SerialName("detail_image_key") val detailImageKey: String,
    @SerialName("thumb_image_key") val thumbImageKey: String,
    @SerialName("detail_upload_url") val detailUploadUrl: String,
    @SerialName("thumb_upload_url") val thumbUploadUrl: String,
    @SerialName("expires_in_seconds") val expiresInSeconds: Int = 300,
)

@Serializable
data class ActivityLogDto(
    val id: Long,
    @SerialName("household_id") val householdId: Long,
    @SerialName("actor_user_id") val actorUserId: Long,
    @SerialName("actor_nickname") val actorNickname: String,
    @SerialName("entity_type") val entityType: String,
    @SerialName("entity_id") val entityId: Long,
    @SerialName("action_type") val actionType: String,
    val detail: Map<String, JsonElement>? = null,
    @SerialName("created_at") val createdAt: String,
)

@Serializable
data class ActivityListDto(
    val items: List<ActivityLogDto> = emptyList(),
    @SerialName("next_cursor") val nextCursor: Long? = null,
)

@Serializable
data class HealthResponseDto(
    val status: String,
    @SerialName("db_provider") val dbProvider: String? = null,
    val detail: String? = null,
    val maintenance: Boolean = false,
    @SerialName("maintenance_message") val maintenanceMessage: String? = null,
    @SerialName("min_android_version_code") val minAndroidVersionCode: Int = 1,
    @SerialName("latest_android_version_code") val latestAndroidVersionCode: Int? = null,
    @SerialName("latest_android_version_name") val latestAndroidVersionName: String? = null,
)

@Serializable
data class AndroidLatestReleaseDto(
    @SerialName("min_android_version_code") val minAndroidVersionCode: Int = 1,
    @SerialName("latest_android_version_code") val latestAndroidVersionCode: Int? = null,
    @SerialName("latest_android_version_name") val latestAndroidVersionName: String? = null,
    val sha256: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long? = null,
    @SerialName("download_url") val downloadUrl: String? = null,
)

@Serializable
data class CreateShoppingItemRequest(
    val name: String,
    val category: String = "ETC",
    val quantity: Double = 1.0,
    val unit: String = "개",
    val memo: String? = null,
)

@Serializable
data class UpdateShoppingItemRequest(
    val name: String? = null,
    val category: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    val memo: String? = null,
    @SerialName("clear_memo") val clearMemo: Boolean = false,
    @SerialName("is_purchased") val isPurchased: Boolean? = null,
)

@Serializable
data class ShoppingItemDto(
    val id: Long,
    @SerialName("household_id") val householdId: Long,
    val name: String,
    val category: String,
    val quantity: Double,
    val unit: String,
    val memo: String? = null,
    @SerialName("is_purchased") val isPurchased: Boolean,
    @SerialName("purchased_by") val purchasedBy: Long? = null,
    @SerialName("purchased_by_nickname") val purchasedByNickname: String? = null,
    @SerialName("purchased_at") val purchasedAt: String? = null,
    @SerialName("created_by") val createdBy: Long,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class ClearPurchasedResponseDto(
    @SerialName("deleted_count") val deletedCount: Int,
)

@Serializable
data class MenuRecommendationRequestDto(
    val servings: Int = 2,
    @SerialName("max_cook_minutes") val maxCookMinutes: Int? = null,
    @SerialName("style_preference") val stylePreference: String? = null,
    @SerialName("exclude_ingredients") val excludeIngredients: List<String> = emptyList(),
    @SerialName("prioritize_expiring") val prioritizeExpiring: Boolean = true,
    // Phase 23: 사용자가 직접 고른 ACTIVE 식재료 ID (빈 목록이면 전체 임박순 재고 사용, 최대 30개)
    @SerialName("selected_item_ids") val selectedItemIds: List<Long> = emptyList(),
    // Phase 23: 냉장고 보유 재료 + 기본 양념류만으로 추천 (가격 비교 생략)
    @SerialName("fridge_only") val fridgeOnly: Boolean = false,
    // Phase 24: "auto" | "openai_bulk" | "gemini_free" | "balanced_premium" (null이면 서버 routing_strategy 사용)
    @SerialName("provider_preference") val providerPreference: String? = null,
    // Phase 259: `latitude`·`longitude` 는 보내지 않는다(서버도 쓰지 않음 — 없으면 null 로 읽는다)
    @SerialName("region_override") val regionOverride: String? = null,
)

@Serializable
data class PriceOptionDto(
    val channel: String,
    @SerialName("store_name") val storeName: String,
    @SerialName("product_name") val productName: String,
    @SerialName("price_krw") val priceKrw: Int? = null,
    @SerialName("price_display") val priceDisplay: String,
    @SerialName("distance_or_delivery") val distanceOrDelivery: String? = null,
    val url: String? = null,
    val note: String? = null,
)

@Serializable
data class AvailableIngredientDto(
    val name: String,
    @SerialName("required_amount") val requiredAmount: String = "적당량",
    @SerialName("matched_item_id") val matchedItemId: Long? = null,
    @SerialName("fridge_quantity") val fridgeQuantity: Double? = null,
    @SerialName("fridge_unit") val fridgeUnit: String? = null,
    @SerialName("days_until_expiry") val daysUntilExpiry: Int? = null,
    // Phase 151: Phase 150 서버 양 부족 표시(`true`일 때만 옴, 없으면 충분하거나 모름)
    val insufficient: Boolean? = null,
)

@Serializable
data class MissingIngredientDto(
    val name: String,
    @SerialName("required_amount") val requiredAmount: String = "1개",
    val category: String = "ETC",
    @SerialName("nearby_mart_options") val nearbyMartOptions: List<PriceOptionDto> = emptyList(),
    @SerialName("online_shopping_options") val onlineShoppingOptions: List<PriceOptionDto> = emptyList(),
)

@Serializable
data class RecommendedMenuDto(
    val title: String,
    val summary: String,
    @SerialName("cook_minutes") val cookMinutes: Int? = null,
    val difficulty: String = "보통",
    @SerialName("recipe_url") val recipeUrl: String? = null,
    @SerialName("recipe_source") val recipeSource: String = "웹 레시피",
    @SerialName("youtube_url") val youtubeUrl: String? = null,
    @SerialName("youtube_video_id") val youtubeVideoId: String? = null,
    @SerialName("youtube_title") val youtubeTitle: String? = null,
    @SerialName("used_expiring_items") val usedExpiringItems: List<String> = emptyList(),
    // Phase 143: Phase 142 서버가 다시 센 임박 재료 사용 수(구버전 서버는 없음)
    @SerialName("expiring_used_count") val expiringUsedCount: Int? = null,
    @SerialName("used_selected_items") val usedSelectedItems: List<String>? = null,
    @SerialName("pantry_seasonings") val pantrySeasonings: List<String>? = null,
    @SerialName("available_ingredients") val availableIngredients: List<AvailableIngredientDto> = emptyList(),
    @SerialName("missing_ingredients") val missingIngredients: List<MissingIngredientDto> = emptyList(),
    @SerialName("estimated_missing_cost_nearby_krw") val estimatedMissingCostNearbyKrw: Int? = null,
    @SerialName("estimated_missing_cost_online_krw") val estimatedMissingCostOnlineKrw: Int? = null,
    // Phase 149: Phase 145 서버가 만든 추천 이유(최대 40자, 옛 결과·구버전 서버는 없음)
    @SerialName("reason_line") val reasonLine: String? = null,
    // Phase 151: Phase 150 서버 메뉴 종류(국물·볶음·구이·조림·무침/나물·면·밥·전·샐러드·기타, 없으면 키 없음)
    @SerialName("dish_type") val dishType: String? = null,
    // Phase 164: 이 가구의 메뉴 평가(`LIKE`/`DISLIKE`, 평가가 없거나 옛 서버는 키 없음)
    val feedback: String? = null,
)

/** Phase 149: `GET/PUT /households/{id}/menu-preferences` 응답(Phase 145). */
@Serializable
data class MenuPreferencesDto(
    @SerialName("avoid_ingredients") val avoidIngredients: List<String> = emptyList(),
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** Phase 149: `PUT /households/{id}/menu-preferences` 본문. */
@Serializable
data class UpdateMenuPreferencesRequestDto(
    @SerialName("avoid_ingredients") val avoidIngredients: List<String>,
)

/**
 * Phase 164: `PUT .../menu-recommendations/{rid}/menus/{index}/feedback` 본문. `rating` 은 `LIKE`·`DISLIKE`·`null`(취소).
 * 기본값을 두지 않아 `null` 도 항상 `{"rating":null}` 로 보낸다.
 */
@Serializable
data class MenuFeedbackRequestDto(
    val rating: String?,
)

/** Phase 164: 메뉴 평가 저장 응답. */
@Serializable
data class MenuFeedbackDto(
    @SerialName("menu_title") val menuTitle: String = "",
    val rating: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

/** Phase 149: `POST .../menu-recommendations/{rid}/menus/{index}/cooked` 응답(새 기록 `201`, 같은 날 이미 기록 `200`). */
@Serializable
data class MenuCookedEventDto(
    val id: Long,
    @SerialName("household_id") val householdId: Long,
    // Phase 237: 오래된 추천 기록이 정리되면 서버가 `null` 을 보낸다(`Option<i64>`)
    @SerialName("recommendation_id") val recommendationId: Long? = null,
    @SerialName("menu_index") val menuIndex: Int,
    @SerialName("menu_title") val menuTitle: String = "",
    @SerialName("cooked_by") val cookedBy: Long? = null,
    @SerialName("cooked_by_nickname") val cookedByNickname: String? = null,
    @SerialName("cooked_at") val cookedAt: String? = null,
    @SerialName("already_recorded") val alreadyRecorded: Boolean = false,
)

@Serializable
data class AiMenuStatusDto(
    @SerialName("ai_menu_mode") val aiMenuMode: String,
    @SerialName("pipeline_mode") val pipelineMode: String,
    @SerialName("openai_model") val openaiModel: String,
    @SerialName("fallback_models") val fallbackModels: List<String> = emptyList(),
    @SerialName("api_key_configured") val apiKeyConfigured: Boolean = false,
    @SerialName("daiso_mcp_enabled") val daisoMcpEnabled: Boolean = true,
    @SerialName("daily_limit") val dailyLimit: Int = 1,
    @SerialName("used_today") val usedToday: Int = 0,
    @SerialName("remaining_today") val remainingToday: Int = 1,
    @SerialName("resets_at") val resetsAt: String? = null,
    @SerialName("today_recommendation_id") val todayRecommendationId: Long? = null,
    // Phase 24 확장
    val quotas: List<AiQuotaBucketStatusDto>? = null,
    @SerialName("routing_strategy") val routingStrategy: String? = null,
    @SerialName("strict_free_tier_guard") val strictFreeTierGuard: Boolean? = null,
    @SerialName("active_providers") val activeProviders: List<String>? = null,
)

/** Phase 24 `AiQuotaBucketStatus` (`/status`·`/usage` 공통). */
@Serializable
data class AiQuotaBucketStatusDto(
    val bucket: String,
    val label: String? = null,
    @SerialName("model_name") val modelName: String? = null,
    val configured: Boolean = false,
    @SerialName("token_limit") val tokenLimit: Long = 0,
    @SerialName("tokens_used") val tokensUsed: Long = 0,
    @SerialName("tokens_remaining") val tokensRemaining: Long? = null,
    @SerialName("token_usage_percent") val tokenUsagePercent: Double? = null,
    @SerialName("request_limit") val requestLimit: Int? = null,
    @SerialName("requests_used") val requestsUsed: Int = 0,
    @SerialName("requests_remaining") val requestsRemaining: Int? = null,
    @SerialName("search_limit") val searchLimit: Int = 0,
    @SerialName("searches_used") val searchesUsed: Int = 0,
    @SerialName("searches_remaining") val searchesRemaining: Int? = null,
    val status: String? = null,
    @SerialName("resets_at") val resetsAt: String? = null,
)

/** Phase 24 `usage_summary.breakdown[]`. */
@Serializable
data class AiUsageBreakdownDto(
    val provider: String = "",
    @SerialName("model_name") val modelName: String = "",
    @SerialName("task_role") val taskRole: String = "",
    @SerialName("request_count") val requestCount: Int = 0,
    @SerialName("input_tokens") val inputTokens: Long = 0,
    @SerialName("output_tokens") val outputTokens: Long = 0,
    @SerialName("total_tokens") val totalTokens: Long = 0,
    @SerialName("search_calls") val searchCalls: Int = 0,
)

/** Phase 24 `MenuRecommendationResponse.usage_summary`. */
@Serializable
data class AiUsageSummaryDto(
    @SerialName("total_tokens") val totalTokens: Long = 0,
    @SerialName("input_tokens") val inputTokens: Long = 0,
    @SerialName("output_tokens") val outputTokens: Long = 0,
    @SerialName("search_calls") val searchCalls: Int = 0,
    @SerialName("models_used") val modelsUsed: List<String>? = null,
    val breakdown: List<AiUsageBreakdownDto>? = null,
)

/** Phase 24 `GET /menu-recommendations/usage` `recent_runs[]`. */
@Serializable
data class AiUsageRunDto(
    @SerialName("recommendation_id") val recommendationId: Long,
    val status: String = "",
    @SerialName("provider_preference") val providerPreference: String? = null,
    @SerialName("requested_by_nickname") val requestedByNickname: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("usage_summary") val usageSummary: AiUsageSummaryDto? = null,
)

/** Phase 24 `GET /households/{household_id}/menu-recommendations/usage`. */
@Serializable
data class AiMenuUsageDto(
    @SerialName("routing_strategy") val routingStrategy: String? = null,
    @SerialName("strict_free_tier_guard") val strictFreeTierGuard: Boolean? = null,
    @SerialName("quota_reset_timezone") val quotaResetTimezone: String? = null,
    @SerialName("resets_at") val resetsAt: String? = null,
    val quotas: List<AiQuotaBucketStatusDto>? = null,
    @SerialName("recent_runs") val recentRuns: List<AiUsageRunDto>? = null,
)

@Serializable
data class MenuRecommendationDto(
    val id: Long,
    @SerialName("household_id") val householdId: Long,
    @SerialName("requested_by_nickname") val requestedByNickname: String? = null,
    // Phase 186: 다른 가족이 진행 중인 추천을 대신 받았다(이번에 고른 조건은 쓰이지 않음)
    @SerialName("shared_from_other_member") val sharedFromOtherMember: Boolean = false,
    @SerialName("model_name") val modelName: String,
    val status: String = "SUCCEEDED",
    @SerialName("progress_stage") val progressStage: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("error_message") val errorMessage: String? = null,
    @SerialName("resolved_region") val resolvedRegion: String,
    @SerialName("fridge_only") val fridgeOnly: Boolean? = null,
    @SerialName("selected_item_ids") val selectedItemIds: List<Long>? = null,
    @SerialName("selected_item_names") val selectedItemNames: List<String>? = null,
    @SerialName("fallback_notice") val fallbackNotice: String? = null,
    @SerialName("usage_summary") val usageSummary: AiUsageSummaryDto? = null,
    val menus: List<RecommendedMenuDto> = emptyList(),
    @SerialName("created_at") val createdAt: String,
    /** Phase 153: 이번 추천을 요청할 때의 조건(Phase 152). 옛 결과는 없음. */
    @SerialName("request_conditions") val requestConditions: MenuRequestConditionsDto? = null,
)

/** Phase 153: 추천 요청 조건 응답(Phase 152 `request_conditions`). */
@Serializable
data class MenuRequestConditionsDto(
    val servings: Int? = null,
    @SerialName("max_cook_minutes") val maxCookMinutes: Int? = null,
    @SerialName("fridge_only") val fridgeOnly: Boolean? = null,
    @SerialName("prioritize_expiring") val prioritizeExpiring: Boolean? = null,
)

@Serializable
data class MissingIngredientShoppingEntryDto(
    val name: String,
    val category: String = "ETC",
    val quantity: Double = 1.0,
    val unit: String = "개",
    val memo: String? = null,
)

@Serializable
data class AddMissingToShoppingRequestDto(
    val items: List<MissingIngredientShoppingEntryDto>,
)

@Serializable
data class AddMissingToShoppingResponseDto(
    @SerialName("added_count") val addedCount: Int,
    @SerialName("shopping_item_ids") val shoppingItemIds: List<Long> = emptyList(),
    /** Phase 73: 이미 장보기에 (아직 사지 않은 상태로) 있어 서버가 건너뛴 이름 (이전 서버는 보내지 않음) */
    @SerialName("skipped_names") val skippedNames: List<String> = emptyList(),
)

@Serializable
data class MoveShoppingItemEntryDto(
    @SerialName("shopping_item_id") val shoppingItemId: Long,
    @SerialName("location_id") val locationId: Long,
    @SerialName("expiry_date") val expiryDate: String? = null,
    @SerialName("expiry_type") val expiryType: String = "USE_BY",
    /** Phase 38: 지정하면 새 품목 대신 이 품목에 묶음으로 합친다. null 이면 키를 보내지 않는다(새 품목). */
    @SerialName("merge_into_item_id") val mergeIntoItemId: Long? = null,
)

@Serializable
data class MoveToInventoryRequestDto(
    val items: List<MoveShoppingItemEntryDto>,
)

@Serializable
data class MoveToInventoryResponseDto(
    @SerialName("moved_count") val movedCount: Int,
    @SerialName("created_item_ids") val createdItemIds: List<Long> = emptyList(),
    /** Phase 38: 묶음으로 합친 품목(요청 순서, 중복 제거). 구버전 서버는 보내지 않는다. */
    @SerialName("merged_item_ids") val mergedItemIds: List<Long> = emptyList(),
)

@Serializable
data class MonthlyItemStatsDto(
    val month: String,
    @SerialName("consumed_count") val consumedCount: Int,
    @SerialName("discarded_count") val discardedCount: Int,
    @SerialName("consumption_rate_percent") val consumptionRatePercent: Int? = null,
    @SerialName("top_discarded_category") val topDiscardedCategory: String? = null,
    // Phase 212: 그 달에 폐기한 품목(최근 순, 서버가 최대 30개). 예전 서버는 보내지 않는다
    @SerialName("discarded_items") val discardedItems: List<DiscardedItemNameDto> = emptyList(),
)

@Serializable
data class DiscardedItemNameDto(
    val name: String,
    val category: String = "",
)

@Serializable
data class CreateDiagnosticReportRequest(
    @SerialName("app_version") val appVersion: String,
    @SerialName("device_model") val deviceModel: String? = null,
    @SerialName("android_version") val androidVersion: String? = null,
    @SerialName("event_count") val eventCount: Int = 0,
    val summary: String? = null,
    @SerialName("payload_text") val payloadText: String,
)

@Serializable
data class CreateDiagnosticReportResponse(
    val id: Long,
    @SerialName("created_at") val createdAt: String,
    @SerialName("expires_at") val expiresAt: String,
)

@Serializable
data class CreateFeatureRequestDto(
    val category: String = "FEATURE",
    val title: String,
    val content: String,
    @SerialName("app_version") val appVersion: String? = null,
)

@Serializable
data class FeatureRequestDto(
    val id: Long,
    @SerialName("user_id") val userId: Long,
    @SerialName("user_nickname") val userNickname: String,
    val category: String,
    val title: String,
    val content: String,
    val status: String,
    @SerialName("app_version") val appVersion: String? = null,
    @SerialName("created_at") val createdAt: String,
)
