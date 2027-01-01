package com.fridge.manager.core.network

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Tag
import retrofit2.http.Url
import okhttp3.RequestBody

/** Phase 137·138: 생성 요청 중복 방지 키 머리글 이름. */
const val IDEMPOTENCY_KEY_HEADER = "Idempotency-Key"

interface ApiService {

    @GET("health")
    suspend fun getHealth(): HealthResponseDto

    @GET("releases/android/latest")
    suspend fun getLatestAndroidRelease(): AndroidLatestReleaseDto

    @POST("auth/login")
    suspend fun login(@Body body: LoginRequest): TokenResponseDto

    @POST("auth/register")
    suspend fun register(@Body body: RegisterRequest): TokenResponseDto

    @POST("auth/dev-login")
    suspend fun devLogin(@Body body: DevLoginRequest): TokenResponseDto

    @POST("auth/refresh")
    suspend fun refreshTokens(@Body body: RefreshRequest): Response<TokenResponseDto>

    @POST("auth/logout")
    suspend fun logout(@Body body: RefreshRequest): Response<Unit>

    /**
     * Phase 77: 로그아웃 뒤에 끝난 토큰 갱신의 새 리프레시 토큰을 폐기할 때 쓴다(인증 인터셉터가 없는
     * `authRefresh` 클라이언트에서 갱신 응답의 액세스 토큰을 직접 붙임).
     */
    @POST("auth/logout")
    suspend fun logoutWithAccessToken(
        @Header("Authorization") authorization: String,
        @Body body: RefreshRequest,
    ): Response<Unit>

    @GET("users/me")
    suspend fun getMe(): UserMeDto

    @PATCH("users/me")
    suspend fun updateMe(@Body body: UpdateUserMeRequest): UserSummaryDto

    /** Phase 156: 비밀번호 바꾸기. 성공하면 다른 기기 리프레시 토큰은 폐기되고 이 기기용 새 토큰 쌍이 온다. */
    @POST("users/me/password")
    suspend fun changePassword(@Body body: ChangePasswordRequest): TokenResponseDto

    @GET("households")
    suspend fun getHouseholds(): List<HouseholdDto>

    @POST("households")
    suspend fun createHousehold(@Body body: CreateHouseholdRequest): HouseholdDto

    @PATCH("households/{householdId}")
    suspend fun updateHousehold(
        @Path("householdId") householdId: Long,
        @Body body: UpdateHouseholdRequest,
    ): HouseholdDto

    @POST("households/join")
    suspend fun joinHousehold(@Body body: JoinHouseholdRequest): HouseholdDto

    @GET("households/{householdId}/members")
    suspend fun getMembers(@Path("householdId") householdId: Long): List<HouseholdMemberDto>

    /** Phase 156: 내보내기(방장) 또는 나가기(자기 자신). 마지막 방장이면 `400 LAST_OWNER_CANNOT_LEAVE`. */
    @DELETE("households/{householdId}/members/{userId}")
    suspend fun removeMember(
        @Path("householdId") householdId: Long,
        @Path("userId") userId: Long,
    ): Response<Unit>

    /** Phase 156: 방장 넘기기 — 대상은 `OWNER`, 요청한 방장은 `MEMBER` 가 되고 바뀐 구성원 목록이 온다. */
    @PATCH("households/{householdId}/members/{userId}")
    suspend fun transferOwner(
        @Path("householdId") householdId: Long,
        @Path("userId") userId: Long,
        @Body body: UpdateMemberRoleRequest,
    ): List<HouseholdMemberDto>

    @POST("households/{householdId}/invites")
    suspend fun createInvite(
        @Path("householdId") householdId: Long,
        @Body body: CreateInviteRequest = CreateInviteRequest(),
    ): InviteCodeDto

    @GET("households/{householdId}/categories")
    suspend fun getCategories(
        @Path("householdId") householdId: Long,
    ): List<CategoryDto>

    @POST("households/{householdId}/categories")
    suspend fun createCategory(
        @Path("householdId") householdId: Long,
        @Body body: CreateCategoryRequest,
    ): CategoryDto

    @PATCH("households/{householdId}/categories/{categoryId}")
    suspend fun updateCategory(
        @Path("householdId") householdId: Long,
        @Path("categoryId") categoryId: Long,
        @Body body: UpdateCategoryRequest,
    ): CategoryDto

    @DELETE("households/{householdId}/categories/{categoryId}")
    suspend fun deleteCategory(
        @Path("householdId") householdId: Long,
        @Path("categoryId") categoryId: Long,
        @Query("move_to_code") moveToCode: String? = null,
    ): Response<Unit>

    @GET("households/{householdId}/locations")
    suspend fun getLocations(
        @Path("householdId") householdId: Long,
        @Query("format") format: String = "flat",
    ): List<LocationNodeDto>

    @POST("households/{householdId}/locations")
    suspend fun createLocation(
        @Path("householdId") householdId: Long,
        @Body body: CreateLocationRequest,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): Response<LocationNodeDto>

    @PATCH("households/{householdId}/locations/{locationId}")
    suspend fun updateLocation(
        @Path("householdId") householdId: Long,
        @Path("locationId") locationId: Long,
        @Body body: UpdateLocationRequest,
    ): LocationNodeDto

    @DELETE("households/{householdId}/locations/{locationId}")
    suspend fun deleteLocation(
        @Path("householdId") householdId: Long,
        @Path("locationId") locationId: Long,
        @Query("strategy") strategy: String = "restrict",
        @Query("move_to_location_id") moveToLocationId: Long? = null,
    ): Response<Unit>

    @GET("households/{householdId}/items")
    suspend fun getItems(
        @Path("householdId") householdId: Long,
        @Query("location_id") locationId: Long? = null,
        @Query("include_sublocations") includeSublocations: Boolean = true,
        @Query("status") status: String = "ACTIVE",
        @Query("q") query: String? = null,
        @Query("sort") sort: String = "expiry",
    ): List<ItemDto>

    @GET("households/{householdId}/items/expiring")
    suspend fun getExpiringItems(
        @Path("householdId") householdId: Long,
        @Query("within_days") withinDays: Int = 7,
    ): List<ItemDto>

    @GET("households/{householdId}/items/stats")
    suspend fun getMonthlyItemStats(
        @Path("householdId") householdId: Long,
        @Query("month") month: String? = null,
    ): MonthlyItemStatsDto

    @POST("households/{householdId}/items/photo-upload-url")
    suspend fun createPhotoUploadUrl(
        @Path("householdId") householdId: Long,
        @Body body: PhotoUploadUrlRequest,
    ): PhotoUploadUrlResponse

    /** Phase 139: 사진 올리기는 메인 클라이언트의 전체 시간 제한(45초) 대신 [CallTimeoutTag.UPLOAD](120초). */
    @PUT
    suspend fun uploadMediaBytes(
        @Url uploadUrl: String,
        @Body body: RequestBody,
        @Tag timeout: CallTimeoutTag = CallTimeoutTag.UPLOAD,
    )

    @POST("households/{householdId}/items")
    suspend fun createItem(
        @Path("householdId") householdId: Long,
        @Body body: CreateItemRequest,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): Response<ItemDto>

    @PATCH("households/{householdId}/items/{itemId}")
    suspend fun updateItem(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Body body: UpdateItemRequest,
    ): ItemDto

    @POST("households/{householdId}/items/{itemId}/consume")
    suspend fun consumeItem(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Body body: ConsumeItemRequest = ConsumeItemRequest(),
        // Phase 228: 소비 요청 중복 방지 키(전송 단계에서 같은 요청이 두 번 가도 한 번만 빠진다). null 이면 머리글을 보내지 않는다
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): ItemDto

    @POST("households/{householdId}/items/{itemId}/discard")
    suspend fun discardItem(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
    ): ItemDto

    /** Phase 154: 다 먹었어요·폐기 되돌리기 (끝낸 지 24시간 안, 같은 가구). 응답이 사라져 다시 보내도 같은 결과(중복 방지 키). */
    @POST("households/{householdId}/items/{itemId}/restore")
    suspend fun restoreItem(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): ItemDto

    /** Phase 154: 잘못 등록한 품목 삭제(통계에 남지 않음). */
    @DELETE("households/{householdId}/items/{itemId}")
    suspend fun deleteItem(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
    ): Response<Unit>

    // Phase 36: 품목 묶음(로트). 모두 갱신된 ItemResponse 를 돌려준다.
    @POST("households/{householdId}/items/{itemId}/lots")
    suspend fun addItemLot(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Body body: CreateItemLotRequest,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): Response<ItemDto>

    @POST("households/{householdId}/items/{itemId}/lots/{lotId}/consume")
    suspend fun consumeItemLot(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Path("lotId") lotId: Long,
        @Body body: ConsumeItemRequest = ConsumeItemRequest(),
        // Phase 228: 묶음 소비 요청 중복 방지 키. null 이면 머리글을 보내지 않는다
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): ItemDto

    @POST("households/{householdId}/items/{itemId}/lots/{lotId}/open")
    suspend fun openItemLot(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Path("lotId") lotId: Long,
        @Body body: OpenItemLotRequest = OpenItemLotRequest(),
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): Response<ItemDto>

    @PATCH("households/{householdId}/items/{itemId}/lots/{lotId}")
    suspend fun updateItemLot(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Path("lotId") lotId: Long,
        @Body body: UpdateItemLotRequest,
    ): ItemDto

    @POST("households/{householdId}/items/{itemId}/lots/{lotId}/discard")
    suspend fun discardItemLot(
        @Path("householdId") householdId: Long,
        @Path("itemId") itemId: Long,
        @Path("lotId") lotId: Long,
    ): ItemDto

    @GET("households/{householdId}/activities")
    suspend fun getActivities(
        @Path("householdId") householdId: Long,
        @Query("limit") limit: Int = 20,
        // Phase 209: 이 id 보다 오래된 기록(`더 보기`)
        @Query("cursor") cursor: Long? = null,
        // Phase 217: 한 품목의 기록만
        @Query("item_id") itemId: Long? = null,
    ): ActivityListDto

    @GET("households/{householdId}/shopping-items")
    suspend fun getShoppingItems(
        @Path("householdId") householdId: Long,
    ): List<ShoppingItemDto>

    @POST("households/{householdId}/shopping-items")
    suspend fun createShoppingItem(
        @Path("householdId") householdId: Long,
        @Body body: CreateShoppingItemRequest,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): Response<ShoppingItemDto>

    @PATCH("households/{householdId}/shopping-items/{shoppingItemId}")
    suspend fun updateShoppingItem(
        @Path("householdId") householdId: Long,
        @Path("shoppingItemId") shoppingItemId: Long,
        @Body body: UpdateShoppingItemRequest,
    ): ShoppingItemDto

    @DELETE("households/{householdId}/shopping-items/{shoppingItemId}")
    suspend fun deleteShoppingItem(
        @Path("householdId") householdId: Long,
        @Path("shoppingItemId") shoppingItemId: Long,
    ): Response<Unit>

    @POST("households/{householdId}/shopping-items/clear-purchased")
    suspend fun clearPurchasedShoppingItems(
        @Path("householdId") householdId: Long,
    ): ClearPurchasedResponseDto

    @POST("households/{householdId}/shopping-items/move-to-inventory")
    suspend fun moveShoppingItemsToInventory(
        @Path("householdId") householdId: Long,
        @Body body: MoveToInventoryRequestDto,
    ): MoveToInventoryResponseDto

    @GET("households/{householdId}/menu-recommendations/status")
    suspend fun getAiMenuStatus(
        @Path("householdId") householdId: Long,
    ): AiMenuStatusDto

    /** Phase 24: 무료 AI 버킷 잔여 사용량 + 현재 가구 최근 실행 사용 내역 (`limit` 1~50). */
    @GET("households/{householdId}/menu-recommendations/usage")
    suspend fun getAiMenuUsage(
        @Path("householdId") householdId: Long,
        @Query("limit") limit: Int = 10,
    ): AiMenuUsageDto

    @POST("households/{householdId}/menu-recommendations")
    suspend fun createMenuRecommendation(
        @Path("householdId") householdId: Long,
        @Body body: MenuRecommendationRequestDto,
        @Query("async_mode") asyncMode: Boolean = true,
    ): MenuRecommendationDto

    @GET("households/{householdId}/menu-recommendations")
    suspend fun getMenuRecommendations(
        @Path("householdId") householdId: Long,
        @Query("limit") limit: Int = 20,
    ): List<MenuRecommendationDto>

    @GET("households/{householdId}/menu-recommendations/{recommendationId}")
    suspend fun getMenuRecommendation(
        @Path("householdId") householdId: Long,
        @Path("recommendationId") recommendationId: Long,
    ): MenuRecommendationDto

    @POST("households/{householdId}/menu-recommendations/{recommendationId}/add-to-shopping")
    suspend fun addMissingToShopping(
        @Path("householdId") householdId: Long,
        @Path("recommendationId") recommendationId: Long,
        @Body body: AddMissingToShoppingRequestDto,
    ): AddMissingToShoppingResponseDto

    /** Phase 149: 가구 못 먹는 재료(Phase 145). */
    @GET("households/{householdId}/menu-preferences")
    suspend fun getMenuPreferences(
        @Path("householdId") householdId: Long,
    ): MenuPreferencesDto

    @PUT("households/{householdId}/menu-preferences")
    suspend fun updateMenuPreferences(
        @Path("householdId") householdId: Long,
        @Body body: UpdateMenuPreferencesRequestDto,
    ): MenuPreferencesDto

    /** Phase 149: `이 메뉴로 요리했어요` 서버 기록(본문은 Phase 272 `expected_title` 뿐, [menuIndex]는 서버 `menus` 배열 위치, 0부터). */
    @POST("households/{householdId}/menu-recommendations/{recommendationId}/menus/{menuIndex}/cooked")
    suspend fun recordMenuCooked(
        @Path("householdId") householdId: Long,
        @Path("recommendationId") recommendationId: Long,
        @Path("menuIndex") menuIndex: Int,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
        // Phase 272: 화면에서 본 메뉴 제목(`expected_title`) — 그사이 바뀌었으면 서버가 `409 MENU_CHANGED`
        @Body body: MenuExpectedTitleDto = MenuExpectedTitleDto(),
    ): MenuCookedEventDto

    /** Phase 164: 메뉴 평가 저장(`LIKE`·`DISLIKE`, `null` 이면 취소). [menuIndex]는 서버 `menus` 배열 위치. */
    @PUT("households/{householdId}/menu-recommendations/{recommendationId}/menus/{menuIndex}/feedback")
    suspend fun setMenuFeedback(
        @Path("householdId") householdId: Long,
        @Path("recommendationId") recommendationId: Long,
        @Path("menuIndex") menuIndex: Int,
        @Body body: MenuFeedbackRequestDto,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): MenuFeedbackDto

    /**
     * Phase 270: `이 메뉴 말고 다른 요리로` — 본문은 Phase 272 `expected_title` 뿐, 그 자리만 바뀐 추천 전체를 돌려준다([menuIndex]는 서버 `menus` 위치).
     * AI를 쓰지 않아 하루 횟수는 줄지 않는다.
     */
    @POST("households/{householdId}/menu-recommendations/{recommendationId}/menus/{menuIndex}/replace")
    suspend fun replaceMenu(
        @Path("householdId") householdId: Long,
        @Path("recommendationId") recommendationId: Long,
        @Path("menuIndex") menuIndex: Int,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
        // Phase 272: 화면에서 본 메뉴 제목(`expected_title`) — 그사이 바뀌었으면 서버가 `409 MENU_CHANGED`
        @Body body: MenuExpectedTitleDto = MenuExpectedTitleDto(),
    ): MenuRecommendationDto

    /** Phase 270: AI 없이 고를 수 있는 요리 후보. 조건은 조건 창의 값(만들기 요청에도 같은 값을 보낸다). */
    @GET("households/{householdId}/menu-recommendations/candidates")
    suspend fun getMenuCandidates(
        @Path("householdId") householdId: Long,
        @Query("fridge_only") fridgeOnly: Boolean,
        @Query("max_cook_minutes") maxCookMinutes: Int? = null,
        @Query("limit") limit: Int? = null,
    ): MenuCandidatesDto

    /** Phase 270: 고른 후보로 추천 만들기(`201`, 보통 추천과 같은 모양 — AI·하루 횟수와 무관). */
    @POST("households/{householdId}/menu-recommendations/from-catalog")
    suspend fun createMenuFromCatalog(
        @Path("householdId") householdId: Long,
        @Body body: MenuFromCatalogRequestDto,
        @Header("Idempotency-Key") idempotencyKey: String? = null,
    ): MenuRecommendationDto

    @POST("diagnostics/reports")
    suspend fun submitDiagnosticReport(
        @Body body: CreateDiagnosticReportRequest,
    ): CreateDiagnosticReportResponse

    @POST("feedback")
    suspend fun createFeatureRequest(
        @Body body: CreateFeatureRequestDto,
    ): FeatureRequestDto

    @GET("feedback")
    suspend fun getFeatureRequests(
        @Query("limit") limit: Int = 50,
    ): List<FeatureRequestDto>

    @DELETE("feedback/{feedbackId}")
    suspend fun deleteFeatureRequest(
        @Path("feedbackId") feedbackId: Long,
    ): Response<Unit>
}
