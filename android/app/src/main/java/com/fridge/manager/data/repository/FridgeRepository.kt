package com.fridge.manager.data.repository

import com.fridge.manager.ui.main.ItemHistory
import com.fridge.manager.ui.main.BuyAgainChips
import com.fridge.manager.ui.main.BuyAgainEntry
import com.fridge.manager.core.network.ActivityLogDto
import com.fridge.manager.ui.main.ActivityHistory
import com.fridge.manager.ui.main.LotStaleErrors
import com.fridge.manager.ui.main.DeleteGonePolicy
import com.fridge.manager.ui.main.QuantityDeltaRequest
import com.fridge.manager.domain.shopping.ShoppingItemGone
import com.fridge.manager.domain.shopping.ShoppingItemGoneException
import com.fridge.manager.domain.shopping.ItemCachePolicy
import com.fridge.manager.domain.shopping.PendingPurchaseFailureAction
import com.fridge.manager.domain.shopping.PendingPurchaseFlushPolicy
import com.fridge.manager.domain.shopping.PendingPurchaseHouseholds
import com.fridge.manager.domain.shopping.PurchaseToggleDecision
import com.fridge.manager.domain.shopping.PurchaseToggleTracker
import com.fridge.manager.BuildConfig
import com.fridge.manager.core.update.AppUpdateOfferPolicy
import com.fridge.manager.core.database.CategoryDao
import com.fridge.manager.core.database.CategoryEntity
import com.fridge.manager.core.database.ItemDao
import com.fridge.manager.core.database.ItemEntity
import com.fridge.manager.core.database.LocationDao
import com.fridge.manager.core.database.LocationEntity
import com.fridge.manager.core.database.ShoppingItemDao
import com.fridge.manager.core.database.ShoppingItemEntity
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.network.CreatedResponse
import com.fridge.manager.core.network.toCreatedOrThrow
import com.fridge.manager.core.network.AddMissingToShoppingRequestDto
import com.fridge.manager.core.network.AddMissingToShoppingResponseDto
import com.fridge.manager.core.network.AiMenuStatusDto
import com.fridge.manager.core.network.AiMenuUsageDto
import com.fridge.manager.core.network.AiQuotaBucketStatusDto
import com.fridge.manager.core.network.AiUsageSummaryDto
import com.fridge.manager.core.network.ApiErrorBody
import com.fridge.manager.core.network.ApiErrorEnvelope
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.MenuCandidateDto
import com.fridge.manager.core.network.MenuExpectedTitleDto
import com.fridge.manager.core.network.MenuFeedbackRequestDto
import com.fridge.manager.core.network.MenuFromCatalogRequestDto
import com.fridge.manager.core.network.ChangePasswordRequest
import com.fridge.manager.core.network.UpdateMemberRoleRequest
import com.fridge.manager.core.network.HouseholdMemberDto
import com.fridge.manager.ui.main.HouseholdMember
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import com.fridge.manager.core.network.CategoryDto
import com.fridge.manager.core.network.ConsumeItemRequest
import com.fridge.manager.core.network.CreateCategoryRequest
import com.fridge.manager.core.network.CreateDiagnosticReportRequest
import com.fridge.manager.core.network.CreateDiagnosticReportResponse
import com.fridge.manager.core.network.CreateFeatureRequestDto
import com.fridge.manager.core.network.FeatureRequestDto
import com.fridge.manager.core.network.RefreshRequest
import com.fridge.manager.core.network.TokenRefresher
import javax.inject.Provider
import com.fridge.manager.core.network.CreateHouseholdRequest
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.core.network.CreateLocationRequest
import com.fridge.manager.core.network.CreateShoppingItemRequest
import com.fridge.manager.core.network.DevLoginRequest
import com.fridge.manager.core.network.HealthResponseDto
import com.fridge.manager.core.network.InviteCodeDto
import com.fridge.manager.core.network.ItemDto
import com.fridge.manager.core.network.JoinHouseholdRequest
import com.fridge.manager.core.network.LocationNodeDto
import com.fridge.manager.core.network.LoginRequest
import com.fridge.manager.core.network.MenuPreferencesDto
import com.fridge.manager.core.network.UpdateMenuPreferencesRequestDto
import com.fridge.manager.core.network.MenuRecommendationDto
import com.fridge.manager.core.network.MenuRecommendationRequestDto
import com.fridge.manager.core.network.MissingIngredientShoppingEntryDto
import com.fridge.manager.core.network.MoveShoppingItemEntryDto
import com.fridge.manager.core.network.MoveToInventoryRequestDto
import com.fridge.manager.core.network.MoveToInventoryResponseDto
import com.fridge.manager.core.network.PhotoUploadUrlRequest
import com.fridge.manager.core.network.RegisterRequest
import com.fridge.manager.core.network.ShoppingItemDto
import com.fridge.manager.core.network.TokenResponseDto
import com.fridge.manager.core.network.UserMeDto
import com.fridge.manager.core.network.ValidationErrorMessages
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import com.fridge.manager.core.network.UpdateCategoryRequest
import com.fridge.manager.core.network.UpdateHouseholdRequest
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.core.network.UpdateLocationRequest
import com.fridge.manager.core.network.UpdateShoppingItemRequest
import com.fridge.manager.core.network.UpdateUserMeRequest
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.datastore.PendingPurchaseVault
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.datastore.TokenUnavailableException
import com.fridge.manager.core.error.UserFacingException
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.LotUpdateInput
import com.fridge.manager.domain.item.OpenLotInput
import com.fridge.manager.domain.model.ActivityLogItem
import com.fridge.manager.domain.model.MenuRating
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.AiQuotaBucket
import com.fridge.manager.domain.model.AiUsageBreakdown
import com.fridge.manager.domain.model.AiUsageOverview
import com.fridge.manager.domain.model.AiUsageRun
import com.fridge.manager.domain.model.AiUsageSummary
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.FeatureRequestItem
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuCookedRecord
import com.fridge.manager.domain.model.MenuPreferences
import com.fridge.manager.domain.model.MenuCandidate
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.MenuRequestConditions
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.MonthlyItemStats
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.fridge.manager.core.coroutines.KeyedSerialRunner
import com.fridge.manager.core.coroutines.runCatchingCancellable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

class ServerUnavailableException(
    val userMessage: String,
    val isMaintenance: Boolean = false,
    val isForceUpdate: Boolean = false,
) : Exception(userMessage), UserFacingException
class AuthApiException(userMessage: String) : Exception(userMessage), UserFacingException

/** Phase 46: 구매 체크 결과 — 서버 반영 완료 또는 기기에 저장 후 대기 */
enum class ShoppingPurchaseResult { SYNCED, QUEUED }

/** Phase 82: 대기 중인 구매 체크를 서버에 보내지 못해 `완료 비우기`를 하지 않았다. */
class PendingShoppingPurchasesException(cause: Throwable? = null) :
    IllegalStateException("보내지 못한 구매 체크가 있어 완료 비우기를 하지 않았어요.", cause),
    UserFacingException

@Singleton
class FridgeRepository @Inject constructor(
    private val apiService: ApiService,
    private val locationDao: LocationDao,
    private val itemDao: ItemDao,
    private val shoppingItemDao: ShoppingItemDao,
    private val categoryDao: CategoryDao,
    private val appDatabase: AppDatabase,
    private val tokenStorage: TokenStorage,
    private val pendingPurchaseVault: PendingPurchaseVault,
    private val buildLocationTreeUseCase: BuildLocationTreeUseCase,
    private val calculateDDayUseCase: CalculateDDayUseCase,
    // Phase 77: 로그인 저장·로그아웃 지우기를 토큰 갱신과 같은 세션 번호로 묶는다(테스트는 기본값 사용)
    private val tokenRefresher: TokenRefresher = TokenRefresher(tokenStorage, Provider { apiService }),
) {
    // Phase 69: 늦게 도착한 목록 응답이 방금 한 변경을 덮어쓰지 않게 하는 가구별 변경 번호
    private val itemSyncGuard = HouseholdSyncGuard()
    private val locationSyncGuard = HouseholdSyncGuard()
    private val shoppingSyncGuard = HouseholdSyncGuard()

    // Phase 107: 같은 장보기 품목의 서버 보내기(사용자 체크·대기 체크 보내기)를 품목별로 차례대로(Phase 102 에서 화면 쪽에 있던 것)
    private val shoppingPurchaseRunner = KeyedSerialRunner<Long>()

    // Phase 107: 체크의 기기 반영·결과 맞추기를 짧게 묶는 잠금(네트워크를 기다리는 동안 잡지 않음)
    private val purchaseToggleLock = Mutex()
    private val purchaseToggles = PurchaseToggleTracker<ShoppingItemEntity>()

    // Phase 84: 늦게 온 카테고리 목록이 방금 만든·고친·지운 카테고리를 되돌리지 않게 한다
    private val categorySyncGuard = HouseholdSyncGuard()

    suspend fun checkServerHealth(timeoutMs: Long = 8_000L): HealthResponseDto {
        val health = withTimeout(timeoutMs) {
            apiService.getHealth()
        }
        if (health.status != "healthy") {
            throw ServerUnavailableException("서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.")
        }
        if (health.maintenance) {
            throw ServerUnavailableException(
                userMessage = health.maintenanceMessage?.takeIf { it.isNotBlank() }
                    ?: "현재 서버 점검 중이에요. 잠시 후 다시 이용해 주세요.",
                isMaintenance = true,
            )
        }
        if (BuildConfig.VERSION_CODE < health.minAndroidVersionCode) {
            throw ServerUnavailableException(
                userMessage = "최신 버전의 앱으로 업데이트가 필요해요.",
                isForceUpdate = true,
            )
        }
        return health
    }

    /** 이미 조회한 /health 응답에서 앱 업데이트 버전 정보를 추출한다 (다운로드 URL은 미포함). */
    fun extractAppUpdateInfo(health: HealthResponseDto): com.fridge.manager.domain.model.AppUpdateInfo? {
        val decision = decideAppUpdate(
            currentVersionCode = BuildConfig.VERSION_CODE,
            minVersionCode = health.minAndroidVersionCode,
            latestVersionCode = health.latestAndroidVersionCode,
            latestVersionName = health.latestAndroidVersionName,
        ) ?: return null
        return com.fridge.manager.domain.model.AppUpdateInfo(
            latestVersionCode = decision.versionCode,
            latestVersionName = decision.versionName,
            downloadUrl = null,
            expectedSha256 = null,
            isForceUpdate = decision.isForce,
            isPreparing = decision.isPreparing,
        )
    }

    /**
     * 최신 앱 업데이트 정보를 조회한다.
     * - 사이드로드 모드(ENABLE_IN_APP_APK_UPDATER=true) + 로그인 상태이면 인증 API(/releases/android/latest)에서
     *   신뢰 호스트 URL과 SHA-256 무결성 해시를 받아온다.
     * - Play 기본 모드 또는 비로그인 상태에서는 /health 메타데이터로 업데이트 안내만 제공한다.
     */
    suspend fun checkAppUpdate(): com.fridge.manager.domain.model.AppUpdateInfo? = checkAppUpdateResult().getOrNull()

    /**
     * Phase 96: [checkAppUpdate]와 같지만 서버에 닿지 못한 경우(실패)와 업데이트가 필요 없음(null)을 구분한다.
     * `다시 확인`·`다시 시도`에서 연결 실패로 강제 업데이트 창이 사라지지 않게 쓴다.
     */
    suspend fun checkAppUpdateResult(): Result<com.fridge.manager.domain.model.AppUpdateInfo?> {
        if (BuildConfig.ENABLE_IN_APP_APK_UPDATER && tokenStorage.hasAccessToken()) {
            val release = runCatching {
                withTimeout(5_000L) { apiService.getLatestAndroidRelease() }
            }.getOrNull()
            if (release != null) {
                val decision = decideAppUpdate(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    minVersionCode = release.minAndroidVersionCode,
                    latestVersionCode = release.latestAndroidVersionCode,
                    latestVersionName = release.latestAndroidVersionName,
                ) ?: return Result.success(null)
                // Phase 96: 최신 버전이 최소 버전을 채우지 못하면(또는 모르면) 받아도 다시 강제 업데이트가 뜨므로 주소를 주지 않는다
                val canOfferDownload = AppUpdateOfferPolicy.canOfferDownload(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    minVersionCode = release.minAndroidVersionCode,
                    latestVersionCode = release.latestAndroidVersionCode,
                )
                val resolvedUrl = resolveMediaUrl(release.downloadUrl)
                    ?.takeIf { canOfferDownload && isTrustedApiUrl(it) }
                val validSha = release.sha256?.trim()?.lowercase()
                    ?.takeIf { SHA256_REGEX.matches(it) }
                return Result.success(com.fridge.manager.domain.model.AppUpdateInfo(
                    latestVersionCode = decision.versionCode,
                    latestVersionName = decision.versionName,
                    downloadUrl = if (resolvedUrl != null && validSha != null) resolvedUrl else null,
                    expectedSha256 = if (resolvedUrl != null && validSha != null) validSha else null,
                    isForceUpdate = decision.isForce,
                    isPreparing = decision.isPreparing,
                ))
            }
        }
        return runCatching {
            withTimeout(5_000L) { apiService.getHealth() }
        }.map { health -> extractAppUpdateInfo(health) }
    }

    /** 서버 Refresh Token 폐기(실패해도 무시) 후 토큰·Room 캐시를 일괄 삭제한다. */
    suspend fun logout() {
        runCatching { withTimeout(4_000L) { revokeCurrentRefreshToken() } }
        // Phase 77: 세션 번호를 올리고 지워, 제한 시간으로 끊긴 로그아웃 요청의 토큰 갱신이 뒤늦게 저장하지 못하게 한다
        tokenRefresher.clearSession()
        // Phase 64: 직접 로그아웃은 Phase 55 확인을 거쳤으므로 세션 만료 보관함도 함께 지운다
        // Phase 240: 보관함은 commit() 으로 바로 기록하므로 메인 스레드가 아닌 IO 에서 지운다
        // Phase 246: 로그아웃 도중 화면이 닫혀 호출한 쪽이 취소돼도 기기 데이터 정리는 끝까지 한다
        withContext(NonCancellable + Dispatchers.IO) {
            pendingPurchaseVault.clear()
            appDatabase.clearAllTables()
        }
    }

    /**
     * Phase 77: 로그아웃 요청이 액세스 토큰 만료로 401 → 갱신(R1→R2)을 타면 재시도한 요청 본문은 옛 R1 이라
     * 새 R2 가 서버에 남는다. 요청 뒤 저장된 리프레시 토큰이 바뀌었으면(=갱신됨) 새 토큰으로 한 번 더 보낸다.
     * 두 번째 요청은 방금 받은 액세스 토큰을 쓰므로 다시 갱신되지 않는다.
     */
    private suspend fun revokeCurrentRefreshToken() {
        var sent: String? = null
        repeat(2) {
            val current = readRefreshTokenForRevoke()
            if (current.isNullOrBlank() || current == sent) return
            apiService.logout(RefreshRequest(current))
            sent = current
        }
    }

    /**
     * Phase 89: 키 저장소 일시 오류로 리프레시 토큰을 못 읽어도 서버 폐기를 바로 건너뛰지 않고,
     * 로그아웃 제한 시간(4초) 안에서 잠시 뒤 다시 읽는다. 토큰이 정말 없으면(null) 그대로 돌려준다.
     */
    private suspend fun readRefreshTokenForRevoke(): String? {
        repeat(LOGOUT_TOKEN_READ_ATTEMPTS - 1) {
            try {
                return tokenStorage.getRefreshToken()
            } catch (_: TokenUnavailableException) {
                delay(LOGOUT_TOKEN_READ_RETRY_MS)
            }
        }
        return tokenStorage.getRefreshToken()
    }

    /**
     * Phase 64: 세션 만료(토큰 갱신 거절) 정리. 서버 토큰 폐기는 하지 않는다(이미 거절됨).
     * 보내지 못한 장보기 체크는 지우기 전에 [PendingPurchaseVault] 에 사용자와 함께 보관해,
     * 같은 사용자가 다시 로그인하면 [restoreVaultedPurchases] 로 되살려 보낸다. 보관한 건수를 돌려준다.
     */
    suspend fun clearAfterSessionExpired(): Int {
        val stashed = withContext(Dispatchers.IO) {
            pendingPurchaseVault.stash(shoppingItemDao.getAllPendingPurchases())
        }
        tokenRefresher.clearSession()
        withContext(Dispatchers.IO) { appDatabase.clearAllTables() }
        return stashed
    }

    /**
     * Phase 64: 로그인 성공 직후 호출. 사용자 id 를 기록하고, 같은 사용자가 세션 만료로 남긴 대기 체크가 있으면
     * Room 에 대기 상태 그대로 다시 넣는다(다른 사용자 것이면 버림). 이후 전송은 기존 경로가 맡는다:
     * 목록 새로고침 전 [flushPendingShoppingPurchases](404 는 삭제, 연결 문제면 대기 유지), 연결 복구(Phase 47),
     * 로그아웃 전 전송·확인(Phase 55). 다시 넣은 건수를 돌려준다.
     */
    private suspend fun onLoggedIn(userId: Long): Int = withContext(Dispatchers.IO) {
        // 만료 신호를 처리하기 전에 앱이 종료되면 이전 사용자의 캐시가 남을 수 있다. 다른 사용자면 지우고,
        // 같은 사용자면 남은 대기 체크를 그대로 두어 다음 동기화 때 보낸다.
        val previousUserId = pendingPurchaseVault.sessionUserId()
        // Phase 183: 로그아웃하면 기록한 사용자도 지워져 null 이다. 로그아웃 도중 끝난 요청이 Room 에 다시 쓴
        // 이전 계정의 품목이 남았을 수 있으므로, 같은 사용자라고 확인된 때만 캐시를 남긴다.
        if (shouldClearCacheOnLogin(previousUserId, userId)) appDatabase.clearAllTables()
        pendingPurchaseVault.recordSessionUser(userId)
        val restored = pendingPurchaseVault.pendingFor(userId)
        if (restored.isNotEmpty()) {
            shoppingItemDao.insertAll(restored.map { it.toEntity() })
        }
        pendingPurchaseVault.discardStash()
        restored.size
    }

    suspend fun devLogin(nickname: String): List<HouseholdInfo> {
        val tokens = apiService.devLogin(DevLoginRequest(nickname = nickname))
        return completeLogin(tokens)
    }

    /**
     * Phase 84: 로그인·가입 응답을 받은 뒤 공통 처리. 토큰을 저장하고 `/users/me` 로 가구를 확인한다.
     * 가구 확인이 실패하면(연결 끊김·서버 오류 등) 토큰만 남아 가구가 있는 사용자도 `우리집 만들기` 단계에 머물러
     * 가구를 하나 더 만들 수 있었다 → 리프레시 토큰을 폐기(실패해도 무시)하고 세션을 지운 뒤 오류를 알린다.
     * 대기 체크 복원([onLoggedIn])은 가구 확인이 끝난 뒤에 해, 세션을 지울 때 복원한 체크가 사라지지 않게 한다.
     */
    private suspend fun completeLogin(tokens: TokenResponseDto): List<HouseholdInfo> {
        tokenRefresher.startSession(tokens.accessToken, tokens.refreshToken, tokens.user.nickname)
        val me = try {
            apiService.getMe()
        } catch (err: Throwable) {
            withContext(NonCancellable) { abortHalfLogin() }
            if (err is CancellationException) throw err
            throw AuthApiException(LOGIN_HOUSEHOLD_CHECK_FAILED_MESSAGE)
        }
        onLoggedIn(tokens.user.id)
        return selectHousehold(me)
    }

    /** Phase 84: 로그인 직후 가구 확인 실패 — 서버 토큰 폐기(최대 4초, 실패 무시) 후 기기 토큰 삭제. */
    private suspend fun abortHalfLogin() {
        runCatching { withTimeout(4_000L) { revokeCurrentRefreshToken() } }
        tokenRefresher.clearSession()
    }

    suspend fun login(username: String, password: String): List<HouseholdInfo> {
        val tokens = executeAuthCall {
            apiService.login(LoginRequest(username = username.trim(), password = password))
        }
        return completeLogin(tokens)
    }

    suspend fun register(
        username: String,
        password: String,
        nickname: String,
        registrationCode: String,
    ): List<HouseholdInfo> {
        val tokens = executeAuthCall {
            apiService.register(
                RegisterRequest(
                    username = username.trim(),
                    password = password,
                    nickname = nickname.trim(),
                    registrationCode = registrationCode.trim(),
                ),
            )
        }
        return completeLogin(tokens)
    }

    private suspend fun <T> executeAuthCall(block: suspend () -> T): T {
        return try {
            block()
        } catch (err: HttpException) {
            // Phase 111: 입력 검증 오류(`422`)는 `인증에 실패했습니다` 대신 입력 확인 안내
            val fallback = if (err.code() == 422) {
                ValidationErrorMessages.GENERIC
            } else {
                "인증에 실패했어요. 입력 내용을 확인해 주세요."
            }
            throw AuthApiException(extractErrorMessage(err) ?: fallback)
        }
    }

    internal fun extractErrorMessage(err: HttpException): String? =
        extractErrorBody(err)?.message?.takeIf { it.isNotBlank() }

    /**
     * 공통 오류 본문 `{"error": {"code", "message", ...}}`. 오류 본문은 한 번만 읽을 수 있다.
     * Phase 111: 봉투가 없는 입력 검증 오류(`422`, `{"detail":[{"type","loc","msg"}]}`)는 첫 항목을 한국어 문구로 바꿔
     * `ApiErrorBody(message = …)` 로 돌려준다([ValidationErrorMessages]).
     */
    internal fun extractErrorBody(err: HttpException): ApiErrorBody? {
        // Phase 117: 본문을 소비하지 않고 읽는다(묶음 오류 동기화 판단과 화면 문구가 같은 오류를 두 번 읽음)
        val raw = runCatching {
            val source = err.response()?.errorBody()?.source() ?: return@runCatching null
            source.request(Long.MAX_VALUE)
            source.buffer.clone().readUtf8()
        }.getOrNull() ?: return null
        return runCatching {
            errorJson.decodeFromString<ApiErrorEnvelope>(raw).error
        }.getOrNull() ?: ValidationErrorMessages.fromRawBody(raw)
    }

    /**
     * Phase 272: 입력 검증 오류(`422 {"detail":[{"loc":[...]}]}`)가 [field] 를 가리키는지. 다른 모양(오류 코드가 있는 `422` 등)이면 `false`.
     * 본문은 소비하지 않고 읽는다.
     */
    internal fun validationErrorMentions(err: HttpException, field: String): Boolean {
        val raw = runCatching {
            val source = err.response()?.errorBody()?.source() ?: return@runCatching null
            source.request(Long.MAX_VALUE)
            source.buffer.clone().readUtf8()
        }.getOrNull() ?: return false
        return ValidationErrorMessages.locMentions(raw, field)
    }

    companion object {
        private const val TAG = "FridgeRepository"

        /** Phase 84: 로그인은 됐지만 가구 확인(`/users/me`)이 실패해 세션을 지웠을 때 안내 */
        internal const val LOGIN_HOUSEHOLD_CHECK_FAILED_MESSAGE =
            "로그인 후 우리집 정보를 확인하지 못했어요. 연결을 확인한 뒤 다시 로그인해 주세요."

        /** Phase 69: 목록 동기화 중 변경이 끼어들면 한 번 더 받아 본다 */
        private const val SYNC_ATTEMPTS = 2

        /** Phase 89: 로그아웃 서버 폐기 전 리프레시 토큰 읽기 시도 횟수·간격(일시 오류일 때) */
        private const val LOGOUT_TOKEN_READ_ATTEMPTS = 3
        private const val LOGOUT_TOKEN_READ_RETRY_MS = 300L
        private val errorJson = Json { ignoreUnknownKeys = true }
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        /** Phase 96: [isPreparing] — 강제인데 최신 버전이 최소 버전보다 낮거나 없어 받을 APK 가 없음(안내만) */
        internal data class AppUpdateDecision(
            val versionCode: Int,
            val versionName: String,
            val isForce: Boolean,
            val isPreparing: Boolean = false,
        )

        /**
         * Phase 77: 강제 여부를 먼저 판단한다. 최소 버전보다 낮으면 최신 버전 코드가 비어 있어도 강제 업데이트로
         * 안내하고(버전 표시는 최소 버전 코드), 강제가 아니면 최신 버전이 현재보다 높을 때만 안내한다.
         */
        internal fun decideAppUpdate(
            currentVersionCode: Int,
            minVersionCode: Int,
            latestVersionCode: Int?,
            latestVersionName: String?,
        ): AppUpdateDecision? {
            val isForce = currentVersionCode < minVersionCode
            if (!isForce && (latestVersionCode == null || latestVersionCode <= currentVersionCode)) return null
            val code = latestVersionCode?.takeIf { it >= minVersionCode } ?: minVersionCode
            val name = latestVersionName?.takeIf { code == latestVersionCode && it.isNotBlank() } ?: "0.1.$code"
            return AppUpdateDecision(
                versionCode = code,
                versionName = name,
                isForce = isForce,
                isPreparing = AppUpdateOfferPolicy.isPreparing(currentVersionCode, minVersionCode, latestVersionCode),
            )
        }

        internal fun isTrustedApiUrl(
            url: String,
            apiBaseUrl: String = BuildConfig.API_BASE_URL,
        ): Boolean {
            val parsed = url.trim().toHttpUrlOrNull() ?: return false
            val base = apiBaseUrl.trim().toHttpUrlOrNull() ?: return false
            return parsed.scheme == "https" &&
                parsed.host.equals(base.host, ignoreCase = true) &&
                parsed.port == base.port
        }
    }

    suspend fun fetchAndSelectHousehold(): List<HouseholdInfo> {
        val me = apiService.getMe()
        // Phase 64: 이 버전 이전부터 로그인해 있던 경우에도 세션 만료 때 소유자를 알 수 있게 기록한다
        // Phase 240: 디스크 기록(commit)이라 IO 에서 한다. 기록이 끝난 뒤에 다음 단계로 넘어간다
        withContext(Dispatchers.IO) { pendingPurchaseVault.recordSessionUser(me.id) }
        return selectHousehold(me)
    }

    /**
     * 현재 가구가 목록에 없으면 첫 가구를 고른다.
     * Phase 84: 남은 가구가 없으면 이전 가구 선택을 지워 가구 선택 단계로 보낸다(내보내진 가구가 남지 않게).
     */
    private suspend fun selectHousehold(me: UserMeDto): List<HouseholdInfo> {
        val households = me.households.map { HouseholdInfo(it.id, it.name, it.role) }
        val current = tokenStorage.getCurrentHouseholdId()
        if (current == null || households.none { it.id == current }) {
            val first = households.firstOrNull()
            if (first != null) {
                tokenStorage.saveCurrentHouseholdId(first.id)
            } else if (current != null) {
                tokenStorage.clearCurrentHouseholdId()
            }
        }
        return households
    }

    /**
     * Phase 84: 내보내진(또는 접근할 수 없게 된) 가구의 저장된 목록을 지운다.
     * 진행 중인 그 가구의 목록 동기화가 늦게 다시 쓰지 않도록 변경 번호도 올린다.
     */
    suspend fun forgetHousehold(householdId: Long) {
        itemSyncGuard.write(householdId) { itemDao.deleteByHousehold(householdId) }
        locationSyncGuard.write(householdId) { locationDao.deleteByHousehold(householdId) }
        shoppingSyncGuard.write(householdId) { shoppingItemDao.deleteByHousehold(householdId) }
        categorySyncGuard.write(householdId) { categoryDao.deleteByHousehold(householdId) }
    }

    suspend fun createHousehold(
        name: String,
        createDefaultLocations: Boolean = true,
    ): HouseholdInfo {
        val dto = apiService.createHousehold(
            CreateHouseholdRequest(
                name = name,
                createDefaultLocations = createDefaultLocations,
            ),
        )
        tokenStorage.saveCurrentHouseholdId(dto.id)
        return HouseholdInfo(dto.id, dto.name, dto.role)
    }

    suspend fun getMembersCount(householdId: Long): Int {
        return apiService.getMembers(householdId).size
    }

    /** Phase 156: 구성원 목록과 내 사용자 id(방장·`(나)` 판단). 둘 다 받아야 성공. */
    suspend fun getMembersWithMe(householdId: Long): Pair<List<HouseholdMember>, Long> = coroutineScope {
        val me = async { apiService.getMe() }
        val members = async { apiService.getMembers(householdId) }
        members.await().map { it.toMember() } to me.await().id
    }

    /** Phase 156: 내보내기·나가기. 서버 오류는 [HttpException] 으로 던진다(`404` 도 — 화면이 목록을 새로 받음). */
    suspend fun removeMember(householdId: Long, userId: Long) {
        val res = apiService.removeMember(householdId, userId)
        if (!res.isSuccessful) throw HttpException(res)
    }

    /** Phase 156: 방장 넘기기 → 바뀐 구성원 목록. */
    suspend fun transferOwner(householdId: Long, userId: Long): List<HouseholdMember> =
        apiService.transferOwner(householdId, userId, UpdateMemberRoleRequest(role = "OWNER")).map { it.toMember() }

    private fun HouseholdMemberDto.toMember() = HouseholdMember(userId = userId, nickname = nickname, role = role)

    /**
     * Phase 156: 비밀번호 바꾸기. 성공 응답의 새 토큰 쌍을 로그인과 같은 경로([TokenRefresher.startSession])로 저장한다
     * — 세션 번호가 올라가 바꾸기 전에 시작한 토큰 갱신이 폐기된 옛 토큰 결과로 덮어쓰거나 세션을 지우지 못한다.
     */
    suspend fun changePassword(currentPassword: String, newPassword: String) {
        val tokens = apiService.changePassword(
            ChangePasswordRequest(currentPassword = currentPassword, newPassword = newPassword),
        )
        tokenRefresher.startSession(tokens.accessToken, tokens.refreshToken, tokens.user.nickname)
    }

    suspend fun joinHousehold(code: String): HouseholdInfo {
        val dto = apiService.joinHousehold(JoinHouseholdRequest(code = code))
        tokenStorage.saveCurrentHouseholdId(dto.id)
        return HouseholdInfo(dto.id, dto.name, dto.role)
    }

    fun observeLocationTree(householdId: Long): Flow<List<StorageLocationNode>> {
        return locationDao.observeByHousehold(householdId).map { entities ->
            val flat = entities.map {
                StorageLocationNode(
                    id = it.id,
                    householdId = it.householdId,
                    parentId = it.parentId,
                    name = it.name,
                    storageType = it.storageType,
                    icon = it.icon,
                    sortOrder = it.sortOrder,
                    depth = it.depth,
                    fullPath = it.fullPath,
                )
            }
            buildLocationTreeUseCase(flat)
        }.flowOn(Dispatchers.Default)
    }

    fun observeFlatLocations(householdId: Long): Flow<List<StorageLocationNode>> {
        return locationDao.observeByHousehold(householdId).map { entities ->
            entities.map {
                StorageLocationNode(
                    id = it.id,
                    householdId = it.householdId,
                    parentId = it.parentId,
                    name = it.name,
                    storageType = it.storageType,
                    icon = it.icon,
                    sortOrder = it.sortOrder,
                    depth = it.depth,
                    fullPath = it.fullPath,
                )
            }
        }.flowOn(Dispatchers.Default)
    }

    /**
     * Phase 69: 요청을 보낸 뒤 보관 장소가 바뀌었으면 늦은 응답으로 덮어쓰지 않고 한 번 더 받는다.
     * 그래도 바뀌면 캐시를 그대로 두고 다음 새로고침에 맡긴다.
     */
    suspend fun syncLocations(householdId: Long) {
        repeat(SYNC_ATTEMPTS) {
            val seen = locationSyncGuard.epoch(householdId)
            val remote = apiService.getLocations(householdId, format = "flat")
            val replaced = locationSyncGuard.replaceIfUnchanged(householdId, seen) {
                locationDao.replaceHouseholdLocations(householdId, remote.map { it.toEntity() })
            }
            if (replaced) return
        }
    }

    /** Phase 69: 서버 변경은 성공했으니 뒤따르는 동기화 실패는 기록만 하고 넘어간다 (다음 새로고침에 맞춰짐) */
    private suspend fun syncQuietly(what: String, block: suspend () -> Unit) {
        runCatchingCancellable { block() }.onFailure {
            android.util.Log.w(TAG, "follow-up $what sync failed after successful change", it)
        }
    }

    /** Phase 139: 재생된 생성 응답 뒤 목록 받기. 성공했으면 `true`(실패는 던지지 않음). */
    private suspend fun syncSucceeded(block: suspend () -> Unit): Boolean =
        runCatchingCancellable { block() }.onFailure {
            android.util.Log.w(TAG, "sync after replayed create failed", it)
        }.isSuccess

    /**
     * Phase 139: 품목을 돌려주는 생성 요청(등록·묶음 추가·일부 개봉). 재생된 응답이면 품목 목록을 다시 받고
     * (못 받으면 응답을 넣음), 아니면 응답을 바로 넣는다.
     */
    private suspend fun applyCreatedItem(householdId: Long, created: CreatedResponse<ItemDto>) {
        if (created.replayed && syncSucceeded { syncItems(householdId) }) return
        upsertItem(householdId, created.body)
    }

    suspend fun updateNickname(nickname: String): String {
        val updated = apiService.updateMe(UpdateUserMeRequest(nickname = nickname.trim()))
        tokenStorage.saveNickname(updated.nickname)
        return updated.nickname
    }

    suspend fun updateHouseholdName(householdId: Long, name: String): HouseholdInfo {
        val dto = apiService.updateHousehold(householdId, UpdateHouseholdRequest(name = name.trim()))
        return HouseholdInfo(
            id = dto.id,
            name = dto.name,
            role = dto.role,
        )
    }

    /**
     * Phase 84: 품목·장소([syncItems]·[syncLocations])처럼 요청 이후 카테고리 변경이 있었으면
     * 늦은 응답으로 덮어쓰지 않고 한 번 더 받는다. 그래도 바뀌면 캐시는 그대로 두고 다음 새로고침에 맡긴다.
     */
    suspend fun getCategories(householdId: Long): List<HouseholdCategory> {
        var dtos: List<CategoryDto> = emptyList()
        repeat(SYNC_ATTEMPTS) {
            val seen = categorySyncGuard.epoch(householdId)
            dtos = apiService.getCategories(householdId)
            val replaced = categorySyncGuard.replaceIfUnchanged(householdId, seen) {
                categoryDao.replaceHouseholdCategories(
                    householdId,
                    dtos.map { it.toEntity() },
                )
            }
            if (replaced) return dtos.map { it.toDomain() }
        }
        return dtos.map { it.toDomain() }
    }

    fun observeCategories(householdId: Long): Flow<List<HouseholdCategory>> {
        return categoryDao.observeByHousehold(householdId).map { list ->
            list.map {
                HouseholdCategory(
                    id = it.id,
                    householdId = it.householdId,
                    code = it.code,
                    name = it.name,
                    icon = it.icon,
                    colorHex = it.colorHex,
                    sortOrder = it.sortOrder,
                    isDefault = it.isDefault,
                )
            }
        }.flowOn(Dispatchers.Default)
    }

    private fun CategoryDto.toEntity() = CategoryEntity(
        id = id,
        householdId = householdId,
        code = code,
        name = name,
        icon = icon,
        colorHex = colorHex,
        sortOrder = sortOrder,
        isDefault = isDefault,
    )

    suspend fun createCategory(
        householdId: Long,
        name: String,
        icon: String? = null,
        colorHex: String? = null,
        sortOrder: Int? = null,
    ): HouseholdCategory {
        val created = apiService.createCategory(
            householdId,
            CreateCategoryRequest(
                name = name.trim(),
                icon = icon?.trim()?.takeIf { it.isNotEmpty() },
                colorHex = colorHex?.trim()?.takeIf { it.isNotEmpty() },
                sortOrder = sortOrder,
            ),
        )
        // Phase 84: 바로 Room 에 넣고 번호를 올려, 진행 중이던 이전 목록 응답이 새 카테고리를 지우지 않게 한다
        categorySyncGuard.write(householdId) { categoryDao.insertAll(listOf(created.toEntity())) }
        return created.toDomain()
    }

    suspend fun updateCategory(
        householdId: Long,
        categoryId: Long,
        name: String? = null,
        icon: String? = null,
        colorHex: String? = null,
        sortOrder: Int? = null,
    ): HouseholdCategory {
        val updated = apiService.updateCategory(
            householdId,
            categoryId,
            UpdateCategoryRequest(
                name = name?.trim()?.takeIf { it.isNotEmpty() },
                icon = icon?.trim()?.takeIf { it.isNotEmpty() },
                colorHex = colorHex?.trim()?.takeIf { it.isNotEmpty() },
                sortOrder = sortOrder,
            ),
        )
        categorySyncGuard.write(householdId) { categoryDao.insertAll(listOf(updated.toEntity())) }
        return updated.toDomain()
    }

    suspend fun deleteCategory(
        householdId: Long,
        categoryId: Long,
        moveToCode: String? = null,
    ) {
        val res = apiService.deleteCategory(householdId, categoryId, moveToCode)
        // Phase 138: 시간 초과 뒤 다시 지울 때 이미 지워졌으면(`404`) 성공으로 보고 목록을 다시 받는다
        if (!res.isSuccessful && !DeleteGonePolicy.treatAsDeleted(res.code())) {
            throw HttpException(res)
        }
        categorySyncGuard.bump(householdId)
        itemSyncGuard.bump(householdId)
        syncQuietly("items") { syncItems(householdId) }
    }

    private fun CategoryDto.toDomain() = HouseholdCategory(
        id = id,
        householdId = householdId,
        code = code,
        name = name,
        icon = icon,
        colorHex = colorHex,
        sortOrder = sortOrder,
        isDefault = isDefault,
    )

    suspend fun createLocation(
        householdId: Long,
        parentId: Long?,
        name: String,
        storageType: String = "CUSTOM",
        icon: String? = null,
        sortOrder: Int? = null,
        idempotencyKey: String? = null,
    ) {
        val created = apiService.createLocation(
            householdId,
            CreateLocationRequest(
                parentId = parentId,
                name = name.trim(),
                storageType = storageType,
                icon = icon?.trim()?.takeIf { it.isNotEmpty() },
                sortOrder = sortOrder,
            ),
            idempotencyKey,
        ).toCreatedOrThrow()
        // Phase 139: 재생된 응답(`Idempotent-Replayed: true`)은 그사이 지워졌을 수 있어 목록을 받고, 받지 못했을 때만 넣는다
        if (created.replayed && syncSucceeded { syncLocations(householdId) }) return
        locationSyncGuard.write(householdId) { locationDao.insertAll(listOf(created.body.toEntity())) }
        syncQuietly("locations") { syncLocations(householdId) }
    }

    suspend fun updateLocation(
        householdId: Long,
        locationId: Long,
        request: UpdateLocationRequest,
        syncAfter: Boolean = true,
    ) {
        val updated = apiService.updateLocation(householdId, locationId, request)
        // 하위 장소 경로·품목 경로는 서버 목록으로 맞춘다
        locationSyncGuard.write(householdId) { locationDao.insertAll(listOf(updated.toEntity())) }
        itemSyncGuard.bump(householdId)
        // Phase 88: 순서 바꾸기처럼 여러 번 고칠 때는 마지막에 한 번만 받는다([refreshLocationsAndItems])
        if (!syncAfter) return
        syncQuietly("locations") { syncLocations(householdId) }
        syncQuietly("items") { syncItems(householdId) }
    }

    /** Phase 88: 보관 장소·품목 목록을 서버 기준으로 다시 받는다(순서 바꾸기 뒤·삭제 `409` 뒤). */
    suspend fun refreshLocationsAndItems(householdId: Long) {
        syncQuietly("locations") { syncLocations(householdId) }
        syncQuietly("items") { syncItems(householdId) }
    }

    suspend fun deleteLocation(
        householdId: Long,
        locationId: Long,
        strategy: String = "cascade",
        moveToLocationId: Long? = null,
    ) {
        val res = apiService.deleteLocation(
            householdId = householdId,
            locationId = locationId,
            strategy = strategy,
            moveToLocationId = moveToLocationId,
        )
        // Phase 138: 시간 초과 뒤 다시 지울 때 이미 지워졌으면(`404`) 성공으로 보고 목록을 다시 받는다
        if (!res.isSuccessful && !DeleteGonePolicy.treatAsDeleted(res.code())) {
            throw HttpException(res)
        }
        locationSyncGuard.bump(householdId)
        itemSyncGuard.bump(householdId)
        syncQuietly("locations") { syncLocations(householdId) }
        syncQuietly("items") { syncItems(householdId) }
    }

    /**
     * @param today D-day 기준 날짜(KST). Phase 53: 자정이 지나면 호출 측이 새 날짜로 다시 구독해 D-day 를 갱신한다.
     */
    fun observeActiveItems(
        householdId: Long,
        alertDays: Int = 3,
        today: LocalDate = LocalDate.now(CalculateDDayUseCase.KST_ZONE),
    ): Flow<List<FoodItem>> {
        return itemDao.observeItems(householdId, status = "ACTIVE").map { entities ->
            entities.map { entity ->
                val (dDay, state) = calculateDDayUseCase(entity.expiryDate, alertDays, today)
                FoodItem(
                    id = entity.id,
                    householdId = entity.householdId,
                    locationId = entity.locationId,
                    locationPath = entity.locationPath,
                    name = entity.name,
                    category = entity.category,
                    quantity = entity.quantity,
                    initialQuantity = entity.initialQuantity,
                    unit = entity.unit,
                    expiryDate = entity.expiryDate,
                    expiryType = entity.expiryType,
                    dDay = dDay,
                    expiryState = state,
                    status = entity.status,
                    memo = entity.memo,
                    detailImageUrl = resolveMediaUrl(entity.detailImageUrl),
                    thumbImageUrl = resolveMediaUrl(entity.thumbImageUrl),
                    lots = entity.lots.map { it.toDomain(calculateDDayUseCase, alertDays, today) },
                    updatedAt = entity.updatedAt,
                )
            }
        }.flowOn(Dispatchers.Default)
    }

    /** Phase 69: [syncLocations] 와 같이 요청 이후 품목 변경이 있으면 늦은 응답으로 덮어쓰지 않는다 */
    suspend fun syncItems(householdId: Long) {
        repeat(SYNC_ATTEMPTS) {
            val seen = itemSyncGuard.epoch(householdId)
            val remote = apiService.getItems(householdId, status = "ACTIVE")
            val replaced = itemSyncGuard.replaceIfUnchanged(householdId, seen) {
                itemDao.replaceHouseholdItems(householdId, "ACTIVE", remote.map { it.toEntity() })
            }
            if (replaced) return
        }
    }

    /** Phase 102: 응답 상태가 사용 중이 아니면(소비·폐기로 끝남) 저장하지 않고 기기 행을 지운다. */
    private suspend fun upsertItem(householdId: Long, dto: ItemDto) {
        itemSyncGuard.write(householdId) {
            if (ItemCachePolicy.keepInCache(dto.status)) {
                itemDao.upsert(dto.toEntity())
            } else {
                itemDao.deleteItem(householdId, dto.id)
            }
        }
    }

    suspend fun uploadItemPhotos(
        householdId: Long,
        photos: CompressedItemPhotos,
    ): Pair<String, String> {
        val uploadUrls = apiService.createPhotoUploadUrl(
            householdId = householdId,
            body = PhotoUploadUrlRequest(
                detailSizeBytes = photos.detailBytes.size,
                thumbSizeBytes = photos.thumbBytes.size,
            ),
        )
        val webpType = "image/webp".toMediaType()
        apiService.uploadMediaBytes(
            uploadUrl = resolveMediaUrl(uploadUrls.detailUploadUrl) ?: uploadUrls.detailUploadUrl,
            body = photos.detailBytes.toRequestBody(webpType),
        )
        apiService.uploadMediaBytes(
            uploadUrl = resolveMediaUrl(uploadUrls.thumbUploadUrl) ?: uploadUrls.thumbUploadUrl,
            body = photos.thumbBytes.toRequestBody(webpType),
        )
        return uploadUrls.detailImageKey to uploadUrls.thumbImageKey
    }

    /** Phase 138: [idempotencyKey]는 한 번의 제출에서 다시 시도해도 같은 값(Phase 137 중복 방지). */
    suspend fun createItem(householdId: Long, request: CreateItemRequest, idempotencyKey: String? = null) {
        val created = apiService.createItem(householdId, request, idempotencyKey).toCreatedOrThrow()
        applyCreatedItem(householdId, created)
    }

    suspend fun updateItem(householdId: Long, itemId: Long, request: UpdateItemRequest) {
        // Phase 136: 끝난 품목(`409 ITEM_NOT_ACTIVE`)·지워진 품목(`404`)이면 목록을 다시 받는다
        val updated = refreshItemsIfStale(householdId) { apiService.updateItem(householdId, itemId, request) }
        upsertItem(householdId, updated)
    }

    /**
     * Phase 79: 로컬(Room)에 저장된 최신 품목 수량. 서버 응답은 저장소가 Room 에 먼저 반영하므로
     * 앞선 수량 변경이 끝난 뒤 읽으면 그 결과가 들어 있다. 사용 중이 아니거나 없으면 `null`.
     */
    suspend fun currentItemQuantity(householdId: Long, itemId: Long): Double? =
        itemDao.getItem(householdId, itemId)?.takeIf { it.status == "ACTIVE" }?.quantity

    /**
     * Phase 136: 수량 `−`/`+` 는 차이([delta])만 보낸다. 서버가 잠근 지금 수량에 더하므로 다른 가족의 소비·묶음 추가와
     * 겹쳐도 사라지거나 반대로 기록되지 않는다. 결과가 0 이하면 `422 INVALID_QUANTITY_DELTA`(목록 다시 받기).
     */
    suspend fun updateQuantity(householdId: Long, itemId: Long, delta: Double) {
        val updated = refreshItemsIfStale(householdId) {
            apiService.updateItem(householdId, itemId, QuantityDeltaRequest.of(delta))
        }
        upsertItem(householdId, updated)
    }

    suspend fun moveItem(householdId: Long, itemId: Long, newLocationId: Long) {
        val updated = refreshItemsIfStale(householdId) {
            apiService.updateItem(householdId, itemId, UpdateItemRequest(locationId = newLocationId))
        }
        upsertItem(householdId, updated)
    }

    suspend fun consumeItem(
        householdId: Long,
        itemId: Long,
        amount: Double? = null,
        remainingQuantity: Double? = null,
        note: String? = null,
        // Phase 228: 한 번의 소비 동작에 하나씩 만든 중복 방지 키(없으면 머리글 없이 지금처럼 보낸다)
        idempotencyKey: String? = null,
    ): String {
        val updated = refreshItemsIfStale(householdId) {
            apiService.consumeItem(
                householdId,
                itemId,
                ConsumeItemRequest(
                    amount = amount,
                    remainingQuantity = remainingQuantity,
                    note = note?.trim()?.takeIf { it.isNotEmpty() },
                ),
                idempotencyKey, // Phase 228
            )
        }
        upsertItem(householdId, updated)
        // Phase 136: 화면은 남은 양 기록(`ACTIVE`)인지 다 먹음인지 응답 상태로 정한다
        return updated.status
    }

    suspend fun discardItem(householdId: Long, itemId: Long) {
        val updated = refreshItemsIfStale(householdId) { apiService.discardItem(householdId, itemId) }
        upsertItem(householdId, updated)
    }

    /**
     * Phase 154: `다 먹었어요`·`폐기` 되돌리기. [householdId] 는 처리할 때 잡은 가구. 되살린 품목을 기기 목록에 넣고
     * 목록을 다시 받는다(실패해도 되돌리기는 성공). `409 ITEM_NOT_RESTORABLE`·`404` 면 목록을 다시 받고 오류를 던진다.
     */
    suspend fun restoreItem(householdId: Long, itemId: Long, idempotencyKey: String? = null) {
        val restored = refreshItemsIfStale(householdId) {
            apiService.restoreItem(householdId, itemId, idempotencyKey)
        }
        upsertItem(householdId, restored)
        syncQuietly("items") { syncItems(householdId) }
    }

    /**
     * Phase 154: 잘못 등록한 품목 삭제. 이미 지워진 품목(`404`)은 성공으로 보고 기기 목록에서도 지운다.
     */
    suspend fun deleteItem(householdId: Long, itemId: Long) {
        val res = apiService.deleteItem(householdId, itemId)
        if (!res.isSuccessful && !DeleteGonePolicy.treatAsDeleted(res.code())) {
            throw HttpException(res)
        }
        itemSyncGuard.write(householdId) { itemDao.deleteItem(householdId, itemId) }
    }

    /**
     * Phase 78: 다른 가족이 먼저 소비·폐기·삭제한 품목에 동작하면 서버가 `409`(`ITEM_NOT_ACTIVE`·`LOT_NOT_ACTIVE`)나
     * `404`로 거절한다. 오류는 그대로 던지되(문구는 화면이 오류 본문에서 읽음) 그 전에 품목 목록을 다시 받아
     * 끝난 품목이 화면에 남아 같은 오류가 반복되지 않게 한다.
     */
    private suspend fun <T> refreshItemsIfStale(householdId: Long, block: suspend () -> T): T {
        return try {
            block()
        } catch (err: HttpException) {
            // Phase 117: 묶음 수량이 그사이 줄어 생긴 `422`(`INVALID_REMAINING_QUANTITY`·`INVALID_OPEN_QUANTITY`)도 다시 받는다
            val code = if (LotStaleErrors.needsErrorCode(err.code())) extractErrorBody(err)?.code else null
            if (LotStaleErrors.shouldSync(err.code(), code)) {
                syncQuietly("items") { syncItems(householdId) }
            }
            // Phase 185: 다른 가족이 지운 장소를 골랐으면 장소 목록도 다시 받아 같은 실패가 반복되지 않게 한다
            if (err.code() == 404 && extractErrorBody(err)?.code == "LOCATION_NOT_FOUND") {
                syncQuietly("locations") { syncLocations(householdId) }
            }
            throw err
        }
    }

    // ---- Phase 36: 품목 묶음(로트). 모두 갱신된 품목을 캐시에 반영하고 품목 상태를 돌려준다. ----

    suspend fun addItemLot(householdId: Long, itemId: Long, lot: LotInput, idempotencyKey: String? = null): String {
        // Phase 117: 다른 구성원이 지운 품목이면(`404`) 목록을 다시 받아 묶음 추가·합치기 후보에서 빠지게 한다
        val created = refreshItemsIfStale(householdId) {
            apiService.addItemLot(householdId, itemId, lot.toRequest(), idempotencyKey).toCreatedOrThrow()
        }
        applyCreatedItem(householdId, created)
        return created.body.status
    }

    suspend fun consumeItemLot(
        householdId: Long,
        itemId: Long,
        lotId: Long,
        amount: Double? = null,
        remainingQuantity: Double? = null,
        note: String? = null,
        // Phase 228: 한 번의 묶음 소비 동작에 하나씩 만든 중복 방지 키(없으면 머리글 없이 지금처럼 보낸다)
        idempotencyKey: String? = null,
    ): String {
        val updated = refreshItemsIfStale(householdId) {
            apiService.consumeItemLot(
                householdId,
                itemId,
                lotId,
                ConsumeItemRequest(
                    amount = amount,
                    remainingQuantity = remainingQuantity,
                    note = note?.trim()?.takeIf { it.isNotEmpty() },
                ),
                idempotencyKey, // Phase 228
            )
        }
        upsertItem(householdId, updated)
        return updated.status
    }

    suspend fun openItemLot(
        householdId: Long,
        itemId: Long,
        lotId: Long,
        input: OpenLotInput,
        idempotencyKey: String? = null,
    ): String {
        val created = refreshItemsIfStale(householdId) {
            apiService.openItemLot(householdId, itemId, lotId, input.toRequest(), idempotencyKey).toCreatedOrThrow()
        }
        applyCreatedItem(householdId, created)
        return created.body.status
    }

    suspend fun updateItemLot(householdId: Long, itemId: Long, lotId: Long, input: LotUpdateInput): String {
        val updated = refreshItemsIfStale(householdId) { apiService.updateItemLot(householdId, itemId, lotId, input.toRequest()) }
        upsertItem(householdId, updated)
        return updated.status
    }

    suspend fun discardItemLot(householdId: Long, itemId: Long, lotId: Long): String {
        val updated = refreshItemsIfStale(householdId) { apiService.discardItemLot(householdId, itemId, lotId) }
        upsertItem(householdId, updated)
        return updated.status
    }

    /** Phase 93: 만료 시각·사용 횟수도 함께 돌려준다. */
    suspend fun createInvite(householdId: Long): InviteCodeDto {
        return apiService.createInvite(householdId)
    }

    suspend fun getActivities(householdId: Long): List<ActivityLogItem> =
        toActivityLogItems(apiService.getActivities(householdId).items)

    /**
     * Phase 211: 최근에 다 먹은 품목(서버가 최근에 끝난 500개까지). 저장하지 않고 그때그때 받는다.
     * Phase 213: `sort=recent`(수정 시각 최근 순)로 받는다. 기본값 `expiry` 는 받은 것을 유통기한 순으로 다시
     * 늘어놓아, 앞의 8개가 "최근"이 아니라 기한이 가장 오래된 것이 됐다.
     */
    suspend fun getRecentlyConsumed(householdId: Long): List<BuyAgainEntry> =
        apiService.getItems(householdId, status = "CONSUMED", sort = BuyAgainChips.SERVER_SORT).map { BuyAgainEntry(it.name, it.category, it.unit) }

    /**
     * Phase 217: 한 품목의 최근 기록. 예전 서버는 `item_id` 를 모르고 가구 전체 기록을 돌려주므로
     * 받은 것에서 그 품목 것만 남긴다(그때는 최근 기록 안에 있는 것만 보인다).
     */
    suspend fun getItemActivities(householdId: Long, itemId: Long): List<ActivityLogItem> =
        ItemHistory.onlyFor(
            toActivityLogItems(apiService.getActivities(householdId, limit = ItemHistory.LIMIT, itemId = itemId).items),
            itemId,
        )

    /** Phase 209: [cursor] 보다 오래된 활동 기록 한 쪽과, 더 있으면 다음 cursor(없으면 `null`). */
    suspend fun getOlderActivities(householdId: Long, cursor: Long): Pair<List<ActivityLogItem>, Long?> {
        val page = apiService.getActivities(householdId, limit = ActivityHistory.PAGE_SIZE, cursor = cursor)
        return toActivityLogItems(page.items) to page.nextCursor
    }

    private fun toActivityLogItems(items: List<ActivityLogDto>): List<ActivityLogItem> {
        return items.map {
            val detailMap = it.detail
            val baseName = detailMap?.get("name")?.jsonPrimitive?.contentOrNull
                ?: detailMap?.get("nickname")?.jsonPrimitive?.contentOrNull
            val summary = if (it.actionType.uppercase() == "CONSUMED" && baseName != null && detailMap != null) {
                val consumed = detailMap["consumed"]?.jsonPrimitive?.doubleOrNull
                val remaining = detailMap["remaining"]?.jsonPrimitive?.doubleOrNull
                val unit = detailMap["unit"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val note = detailMap["note"]?.jsonPrimitive?.contentOrNull
                val amountText = when {
                    consumed != null && remaining != null && remaining > 0.0 ->
                        "$baseName ${formatQty(consumed)}$unit 소비 (남음: ${formatQty(remaining)}$unit)"
                    consumed != null && remaining == 0.0 ->
                        "$baseName ${formatQty(consumed)}$unit 전량 소비"
                    else -> baseName
                }
                if (!note.isNullOrBlank()) "$amountText · $note" else amountText
            } else {
                baseName
            }
            ActivityLogItem(
                id = it.id,
                actorNickname = it.actorNickname,
                entityType = it.entityType,
                actionType = it.actionType,
                summaryName = summary,
                createdAt = it.createdAt,
                householdId = it.householdId,
                entityId = it.entityId,
                itemDiscarded = detailMap?.get("item_discarded")?.jsonPrimitive?.booleanOrNull,
                // Phase 235: 무엇이 바뀌었는지(형식이 달라도 죽지 않고 null)
                detailText = com.fridge.manager.ui.main.ActivityDetailText.of(it.actionType, detailMap, it.entityType),
            )
        }
    }

    private fun formatQty(value: Double): String {
        val rounded = kotlin.math.round(value * 100.0) / 100.0
        return if (rounded % 1.0 == 0.0) {
            rounded.toLong().toString()
        } else {
            rounded.toString().trimEnd('0').trimEnd('.')
        }
    }

    private fun LocationNodeDto.toEntity() = LocationEntity(
        id = id,
        householdId = householdId,
        parentId = parentId,
        name = name,
        storageType = storageType,
        icon = icon,
        sortOrder = sortOrder,
        depth = depth,
        fullPath = fullPath,
    )

    private fun ItemDto.toEntity(): ItemEntity = toItemEntity()

    private fun resolveMediaUrl(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) return rawUrl
        val origin = mediaOrigin
        return if (rawUrl.startsWith("/")) "$origin$rawUrl" else "$origin/$rawUrl"
    }

    /** Phase 120: 사진 주소 기준(API 주소의 scheme·host·port)은 품목마다가 아니라 한 번만 계산한다. */
    private val mediaOrigin: String by lazy {
        val baseUri = URI(BuildConfig.API_BASE_URL)
        buildString {
            append(baseUri.scheme)
            append("://")
            append(baseUri.host)
            if (baseUri.port != -1) {
                append(":")
                append(baseUri.port)
            }
        }
    }

    suspend fun getShoppingItems(householdId: Long): List<ShoppingItem> {
        // Phase 46: 오프라인에서 쌓인 구매 체크를 먼저 보낸 뒤 목록을 받는다.
        // Phase 102: 연결 문제(IOException)일 때만 여기서 멈춘다. 서버가 거절한 체크는 대기로 남고 목록은 받는다.
        flushPendingShoppingPurchases(householdId)
        // Phase 69: 요청 이후 장보기 변경이 있으면 늦은 응답으로 덮어쓰지 않는다
        var dtos: List<ShoppingItemDto> = emptyList()
        for (attempt in 1..SYNC_ATTEMPTS) {
            val seen = shoppingSyncGuard.epoch(householdId)
            dtos = apiService.getShoppingItems(householdId)
            val replaced = shoppingSyncGuard.replaceIfUnchanged(householdId, seen) {
                shoppingItemDao.replaceHouseholdShoppingItems(householdId, dtos.map { it.toEntity() })
            }
            if (replaced) break
        }
        return dtos.map { it.toDomain() }
    }

    /**
     * Phase 46: 구매 체크를 기기에 먼저 반영하고 서버에 보낸다.
     * 연결 문제(IOException)로 보내지 못하면 체크를 유지한 채 대기 상태로 두고 [ShoppingPurchaseResult.QUEUED] 를 돌려준다.
     * 서버가 거절(HTTP 오류)하면 체크를 되돌리고 예외를 던진다.
     * Phase 102: 다른 가족이 먼저 지운 품목(`404`)이면 되돌리지 않고 기기 목록에서 지운 뒤 [ShoppingItemGoneException].
     * Phase 107: 기기 반영은 바로 하고 서버 보내기만 품목별 차례([shoppingPurchaseRunner])를 기다린다.
     * 거절 시 되돌리기는 이 요청이 그 품목의 최신 탭일 때만([PurchaseToggleTracker]).
     */
    suspend fun setShoppingItemPurchased(
        householdId: Long,
        shoppingItemId: Long,
        purchased: Boolean,
    ): ShoppingPurchaseResult {
        val token = purchaseToggleLock.withLock {
            markPurchasedLocally(shoppingItemId, shoppingItemDao.getById(shoppingItemId), purchased)
        }
        return sendShoppingPurchase(householdId, shoppingItemId, purchased, token)
    }

    /**
     * Phase 107: 체크·해제 탭. 보낼 값은 기기 행의 최신 상태(앞선 탭이 이미 바꿔 둔 값)의 반대로 누를 때 정하고
     * 기기에 바로 반영한 뒤 [setShoppingItemPurchased] 와 같은 차례로 서버에 보낸다.
     * [shownPurchased] 는 기기 행을 찾지 못할 때 쓰는 화면 값.
     */
    suspend fun toggleShoppingItemPurchased(
        householdId: Long,
        shoppingItemId: Long,
        shownPurchased: Boolean,
    ): ShoppingPurchaseResult {
        var purchased = false
        val token = purchaseToggleLock.withLock {
            val current = shoppingItemDao.getById(shoppingItemId)
            purchased = PurchaseToggleDecision.nextPurchased(current?.isPurchased, shownPurchased)
            markPurchasedLocally(shoppingItemId, current, purchased)
        }
        return sendShoppingPurchase(householdId, shoppingItemId, purchased, token)
    }

    /** Phase 107: [purchaseToggleLock] 안에서 부른다. 기기에 체크를 반영하고 이 탭의 번호를 돌려준다. */
    private suspend fun markPurchasedLocally(
        shoppingItemId: Long,
        current: ShoppingItemEntity?,
        purchased: Boolean,
    ): Long {
        shoppingItemDao.setPurchasedLocally(
            id = shoppingItemId,
            isPurchased = purchased,
            purchasedAt = if (purchased) Instant.now().toString() else null,
            pending = purchased,
        )
        return purchaseToggles.begin(shoppingItemId, current)
    }

    /**
     * Phase 107: 이미 기기에 반영한 체크([token] 번 탭)를 품목별 차례로 서버에 보내고 결과를 기기 행에 맞춘다.
     * 잠금 순서는 품목 차례 → [purchaseToggleLock] → [shoppingSyncGuard] 하나뿐이다(탭은 차례를 잡지 않음).
     */
    private suspend fun sendShoppingPurchase(
        householdId: Long,
        shoppingItemId: Long,
        purchased: Boolean,
        token: Long,
    ): ShoppingPurchaseResult = try {
        shoppingPurchaseRunner.run(shoppingItemId) {
            try {
                val dto = apiService.updateShoppingItem(
                    householdId,
                    shoppingItemId,
                    UpdateShoppingItemRequest(isPurchased = purchased),
                )
                val confirmed = dto.toEntity()
                purchaseToggleLock.withLock {
                    // 더 나중 탭이 있으면 그 값을 남긴다
                    val apply = purchaseToggles.onSent(shoppingItemId, token, confirmed)
                    shoppingSyncGuard.write(householdId) {
                        if (apply && shoppingItemDao.getById(shoppingItemId) != null) {
                            shoppingItemDao.insertAll(listOf(confirmed))
                        }
                    }
                }
                ShoppingPurchaseResult.SYNCED
            } catch (err: CancellationException) {
                throw err
            } catch (err: IOException) {
                purchaseToggleLock.withLock { purchaseToggles.onLeft(shoppingItemId) }
                ShoppingPurchaseResult.QUEUED
            } catch (err: HttpException) {
                if (!ShoppingItemGone.isGone(err.code())) {
                    restoreAfterRejectedPurchase(shoppingItemId, token)
                    throw err
                }
                purchaseToggleLock.withLock {
                    purchaseToggles.onLeft(shoppingItemId)
                    shoppingSyncGuard.write(householdId) { shoppingItemDao.deleteById(shoppingItemId) }
                }
                throw ShoppingItemGoneException()
            } catch (err: Throwable) {
                restoreAfterRejectedPurchase(shoppingItemId, token)
                throw err
            }
        }
    } catch (err: CancellationException) {
        // 차례를 기다리다·보내다 취소됨: 기기 체크는 대기로 남아 다음 대기 체크 보내기 때 간다
        withContext(NonCancellable) {
            purchaseToggleLock.withLock { purchaseToggles.onLeft(shoppingItemId) }
        }
        throw err
    }

    /** Phase 107: 거절된 체크는 이 요청이 최신 탭일 때만 마지막으로 서버가 받은 상태로 되돌린다. */
    private suspend fun restoreAfterRejectedPurchase(shoppingItemId: Long, token: Long) {
        purchaseToggleLock.withLock {
            val restore = purchaseToggles.onRejected(shoppingItemId, token) ?: return@withLock
            if (shoppingItemDao.getById(shoppingItemId) != null) shoppingItemDao.insertAll(listOf(restore))
        }
    }

    /**
     * Phase 46: 대기 중인 구매 체크를 서버에 보낸다. 보낸 건수를 돌려준다.
     * 연결 문제면 예외를 던지고 남은 체크는 그대로 둔다. 서버에서 이미 지워진 품목(404)은 캐시에서도 지운다.
     * Phase 102: 그 밖의 거절(5xx·401·429 등)은 던지지 않고 그 체크를 대기로 남긴 채 다음 품목을 보낸다
     * ([PendingPurchaseFlushPolicy]). 남은 체크는 [hasPendingShoppingPurchases] 로 확인한다.
     * Phase 107: 품목마다 사용자 체크와 같은 품목별 차례([shoppingPurchaseRunner])를 거치고, 차례 안에서 대기 값을
     * 다시 읽어 최신 값을 보내거나 대기가 없어졌으면 건너뛴다. 한 번에 한 품목의 차례만 잡는다.
     */
    suspend fun flushPendingShoppingPurchases(householdId: Long): Int {
        var sent = 0
        for (id in shoppingItemDao.getPendingPurchases(householdId).map { it.id }) {
            if (shoppingPurchaseRunner.run(id) { flushPendingShoppingPurchase(householdId, id) }) sent++
        }
        return sent
    }

    /** Phase 107: [shoppingPurchaseRunner] 의 [shoppingItemId] 차례 안에서 부른다. 보냈으면 `true`. */
    private suspend fun flushPendingShoppingPurchase(householdId: Long, shoppingItemId: Long): Boolean {
        val desired = shoppingItemDao.getById(shoppingItemId)
            ?.takeIf { it.householdId == householdId }
            ?.pendingPurchased
            ?: return false
        try {
            apiService.updateShoppingItem(
                householdId,
                shoppingItemId,
                UpdateShoppingItemRequest(isPurchased = desired),
            )
            purchaseToggleLock.withLock {
                // 보내는 사이 다시 누른 체크는 대기로 남는다(보낸 값과 같을 때만 지움)
                shoppingItemDao.clearPendingPurchase(shoppingItemId, desired)
                purchaseToggles.confirmedByFlush(shoppingItemId) {
                    it.copy(isPurchased = desired, pendingPurchased = null)
                }
            }
            return true
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            when (PendingPurchaseFlushPolicy.onFailure(err, (err as? HttpException)?.code())) {
                PendingPurchaseFailureAction.STOP -> throw err
                PendingPurchaseFailureAction.DROP_ITEM -> shoppingItemDao.deleteById(shoppingItemId)
                // 서버가 받아 주지 않는 요청은 다시 보내도 같으므로 대기를 풀고 서버 값을 따른다
                PendingPurchaseFailureAction.CLEAR_PENDING -> shoppingItemDao.clearPendingPurchase(shoppingItemId, desired)
                // 일시적일 수 있는 거절: 대기를 남기고 다음 동기화에서 다시 보낸다
                PendingPurchaseFailureAction.KEEP_PENDING -> Unit
            }
            return false
        }
    }

    /**
     * Phase 55: 로그아웃 전에 모든 가구의 보내지 못한 구매 체크를 보낸다.
     * 가구마다 [flushPendingShoppingPurchases] 를 재사용하고, 연결 문제·서버 오류·시간 초과로 실패한 가구는 건너뛴다.
     * 보내지 못하고 남은 체크 건수를 돌려준다 (0 이면 안심하고 지워도 됨).
     */
    suspend fun flushPendingShoppingPurchasesBeforeLogout(timeoutMs: Long = 5_000L): Int =
        flushPendingShoppingPurchasesForAllHouseholds(timeoutMs)

    /**
     * Phase 102: 대기 체크가 있는 모든 가구의 체크를 보낸다(연결 복구·로그아웃 전 공용).
     * 한 가구가 연결 문제·시간 초과로 실패해도 다른 가구는 계속 보낸다. 남은 체크 건수를 돌려준다.
     */
    suspend fun flushPendingShoppingPurchasesForAllHouseholds(timeoutMs: Long = 5_000L): Int {
        val householdIds = PendingPurchaseHouseholds.toFlush(
            shoppingItemDao.getAllPendingPurchases().map { it.householdId },
        )
        for (householdId in householdIds) {
            runCatchingCancellable {
                withTimeout(timeoutMs) { flushPendingShoppingPurchases(householdId) }
            }
        }
        return countPendingShoppingPurchases()
    }

    /** Phase 55: 모든 가구에서 서버에 보내지 못한 구매 체크 건수 */
    suspend fun countPendingShoppingPurchases(): Int = shoppingItemDao.getAllPendingPurchases().size

    /** Phase 47: 서버에 보내지 못한 구매 체크가 남아 있는지 */
    suspend fun hasPendingShoppingPurchases(householdId: Long): Boolean =
        shoppingItemDao.getPendingPurchases(householdId).isNotEmpty()

    fun observeShoppingItems(householdId: Long): Flow<List<ShoppingItem>> {
        return shoppingItemDao.observeByHousehold(householdId).map { list ->
            list.map {
                ShoppingItem(
                    id = it.id,
                    householdId = it.householdId,
                    name = it.name,
                    category = it.category,
                    quantity = it.quantity,
                    unit = it.unit,
                    memo = it.memo,
                    isPurchased = it.isPurchased,
                    purchasedBy = it.purchasedBy,
                    purchasedByNickname = it.purchasedByNickname,
                    purchasedAt = it.purchasedAt,
                    createdBy = it.createdBy,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt,
                    isPendingSync = it.pendingPurchased != null,
                )
            }
        }.flowOn(Dispatchers.Default)
    }

    private fun ShoppingItemDto.toEntity() = ShoppingItemEntity(
        id = id,
        householdId = householdId,
        name = name,
        category = category,
        quantity = quantity,
        unit = unit,
        memo = memo,
        isPurchased = isPurchased,
        purchasedBy = purchasedBy,
        purchasedByNickname = purchasedByNickname,
        purchasedAt = purchasedAt,
        createdBy = createdBy,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    /**
     * Phase 113: [syncAfter] 가 false 면 기기 행 삭제까지만 하고 목록 동기화는 건너뛴다(50개씩 나눠 보낼 때
     * 묶음마다 동기화하지 않고, 마지막에 [syncAfterInventoryMove] 를 한 번 부른다).
     */
    suspend fun moveShoppingItemsToInventory(
        householdId: Long,
        entries: List<MoveShoppingItemEntryDto>,
        syncAfter: Boolean = true,
    ): MoveToInventoryResponseDto {
        val res = apiService.moveShoppingItemsToInventory(
            householdId,
            MoveToInventoryRequestDto(items = entries),
        )
        // Phase 69: 서버가 입고한 장보기 항목은 목록에서 정리되므로 기기에서도 먼저 지운다.
        // 뒤따르는 동기화가 실패해도 성공으로 알리고, 다시 눌러 `409` 가 나는 일이 없게 한다.
        shoppingSyncGuard.write(householdId) {
            entries.forEach { shoppingItemDao.deleteById(it.shoppingItemId) }
        }
        itemSyncGuard.bump(householdId)
        if (syncAfter) syncAfterInventoryMove(householdId)
        return res
    }

    /** 냉장고에 넣기 뒤 품목·장보기 목록을 조용히 다시 받는다(실패해도 던지지 않음). */
    suspend fun syncAfterInventoryMove(householdId: Long) {
        syncQuietly("items") { syncItems(householdId) }
        syncQuietly("shopping") { getShoppingItems(householdId) }
    }

    /** Phase 155: [month](`YYYY-MM`)를 주면 그 달, `null` 이면 서버 기본(이번 달, KST). */
    suspend fun getMonthlyItemStats(householdId: Long, month: String? = null): MonthlyItemStats {
        val dto = apiService.getMonthlyItemStats(householdId, month)
        return MonthlyItemStats(
            month = dto.month,
            consumedCount = dto.consumedCount,
            discardedCount = dto.discardedCount,
            consumptionRatePercent = dto.consumptionRatePercent,
            topDiscardedCategory = dto.topDiscardedCategory,
            discardedNames = dto.discardedItems.map { it.name },
        )
    }

    suspend fun createShoppingItem(
        householdId: Long,
        request: CreateShoppingItemRequest,
        idempotencyKey: String? = null,
    ): ShoppingItem {
        val created = apiService.createShoppingItem(householdId, request, idempotencyKey).toCreatedOrThrow()
        val dto = created.body
        // Phase 139: 재생된 응답은 그사이 지워졌을 수 있어 목록을 다시 받는다(못 받으면 아래처럼 넣음)
        if (created.replayed && syncSucceeded { getShoppingItems(householdId) }) return dto.toDomain()
        // Phase 69: 뒤따르는 목록 새로고침이 실패해도 추가한 항목이 보이도록 바로 반영 (다시 눌러 중복 추가 방지)
        shoppingSyncGuard.write(householdId) { shoppingItemDao.insertAll(listOf(dto.toEntity())) }
        return dto.toDomain()
    }

    suspend fun updateShoppingItem(
        householdId: Long,
        shoppingItemId: Long,
        request: UpdateShoppingItemRequest,
    ): ShoppingItem {
        val dto = try {
            apiService.updateShoppingItem(householdId, shoppingItemId, request)
        } catch (err: HttpException) {
            // Phase 92: 다른 가족이 먼저 지운 항목 — 기기 목록에서도 지우고 `이미 삭제된 항목`으로 안내한다
            if (!ShoppingItemGone.isGone(err.code())) throw err
            shoppingSyncGuard.write(householdId) { shoppingItemDao.deleteById(shoppingItemId) }
            throw ShoppingItemGoneException()
        }
        shoppingSyncGuard.write(householdId) {
            // 아직 보내지 못한 구매 체크가 있으면 그 값은 다음 전송에 맡긴다
            if (shoppingItemDao.getById(shoppingItemId)?.pendingPurchased == null) {
                shoppingItemDao.insertAll(listOf(dto.toEntity()))
            }
        }
        return dto.toDomain()
    }

    suspend fun deleteShoppingItem(householdId: Long, shoppingItemId: Long) {
        val res = apiService.deleteShoppingItem(householdId, shoppingItemId)
        // Phase 92: 이미 지워진 항목(`404`)은 성공으로 보고 기기 목록에서도 지운다
        if (!res.isSuccessful && !ShoppingItemGone.isGone(res.code())) {
            throw HttpException(res)
        }
        shoppingSyncGuard.write(householdId) { shoppingItemDao.deleteById(shoppingItemId) }
    }

    /**
     * Phase 82: 서버의 구매 완료 항목을 지우기 전에 대기 중인 구매 체크를 먼저 보낸다.
     * 오프라인에서 체크를 푼 항목이 서버에는 아직 구매 완료로 남아 있으면 함께 지워지기 때문이다.
     * 보내지 못하고 남은 체크가 있으면 지우지 않고 [PendingShoppingPurchasesException] 을 던진다.
     * Phase 102: 전송이 서버 거절로 일부 남아도(예외 없이) 아래 남은 체크 확인에서 같은 규칙으로 멈춘다.
     */
    suspend fun clearPurchasedShoppingItems(householdId: Long): Int {
        try {
            flushPendingShoppingPurchases(householdId)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            throw PendingShoppingPurchasesException(err)
        }
        if (hasPendingShoppingPurchases(householdId)) throw PendingShoppingPurchasesException()
        val count = apiService.clearPurchasedShoppingItems(householdId).deletedCount
        shoppingSyncGuard.bump(householdId)
        return count
    }

    private fun ShoppingItemDto.toDomain() = ShoppingItem(
        id = id,
        householdId = householdId,
        name = name,
        category = category,
        quantity = quantity,
        unit = unit,
        memo = memo,
        isPurchased = isPurchased,
        purchasedBy = purchasedBy,
        purchasedByNickname = purchasedByNickname,
        purchasedAt = purchasedAt,
        createdBy = createdBy,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    suspend fun getFullHouseholds(): List<HouseholdInfo> {
        return apiService.getHouseholds().map {
            HouseholdInfo(
                id = it.id,
                name = it.name,
                role = it.role,
            )
        }
    }

    suspend fun getAiMenuStatus(householdId: Long): AiMenuStatus {
        return apiService.getAiMenuStatus(householdId).toAiMenuStatusDomain()
    }

    /** Phase 24: 무료 AI 버킷 잔여량 + 현재 가구 최근 실행 사용 내역. */
    suspend fun getAiMenuUsage(householdId: Long, limit: Int = 10): AiUsageOverview {
        return apiService.getAiMenuUsage(householdId, limit.coerceIn(1, 50)).toAiUsageOverviewDomain()
    }

    suspend fun generateMenuRecommendation(
        householdId: Long,
        request: MenuRecommendationRequestDto,
        asyncMode: Boolean = true,
    ): MenuRecommendation {
        return apiService.createMenuRecommendation(householdId, request, asyncMode).toDomain()
    }

    suspend fun getMenuRecommendation(
        householdId: Long,
        recommendationId: Long,
    ): MenuRecommendation {
        return apiService.getMenuRecommendation(householdId, recommendationId).toDomain()
    }

    suspend fun getMenuRecommendations(householdId: Long): List<MenuRecommendation> {
        return apiService.getMenuRecommendations(householdId).map { it.toDomain() }
    }

    suspend fun addMissingIngredientsToShopping(
        householdId: Long,
        recommendationId: Long,
        items: List<MissingIngredientShoppingEntryDto>,
    ): AddMissingToShoppingResponseDto {
        return apiService.addMissingToShopping(
            householdId = householdId,
            recommendationId = recommendationId,
            body = AddMissingToShoppingRequestDto(items = items),
        )
    }

    private fun MenuRecommendationDto.toDomain() = toMenuRecommendationDomain()

    /** Phase 149: 가구 못 먹는 재료 읽기. */
    suspend fun getMenuPreferences(householdId: Long): MenuPreferences =
        apiService.getMenuPreferences(householdId).toMenuPreferencesDomain()

    /** Phase 149: 가구 못 먹는 재료 저장(목록 전체를 바꿈). 서버가 정리한 목록을 돌려준다. */
    suspend fun updateMenuPreferences(householdId: Long, avoidIngredients: List<String>): MenuPreferences =
        apiService.updateMenuPreferences(
            householdId = householdId,
            body = UpdateMenuPreferencesRequestDto(avoidIngredients = avoidIngredients),
        ).toMenuPreferencesDomain()

    /**
     * Phase 149: `이 메뉴로 요리했어요` 서버 기록. [menuIndex] 는 서버 `menus` 배열 위치(0부터).
     * 새 기록 `201`, 같은 KST 날짜에 이미 기록이면 `200`(`already_recorded`) — 둘 다 성공.
     */
    suspend fun recordMenuCooked(
        householdId: Long,
        recommendationId: Long,
        menuIndex: Int,
        idempotencyKey: String?,
        // Phase 272: 화면에서 본 메뉴 제목(그사이 바뀌었으면 `409 MENU_CHANGED`)
        expectedTitle: String? = null,
    ): MenuCookedRecord {
        val dto = apiService.recordMenuCooked(
            householdId, recommendationId, menuIndex, idempotencyKey, MenuExpectedTitleDto(expectedTitle),
        )
        return MenuCookedRecord(
            id = dto.id,
            // Phase 237: 서버가 추천 번호를 비워 보내면(정리된 추천) 요청한 번호를 쓴다
            recommendationId = dto.recommendationId ?: recommendationId,
            menuIndex = dto.menuIndex,
            menuTitle = dto.menuTitle,
            alreadyRecorded = dto.alreadyRecorded,
        )
    }

    /**
     * Phase 164: 메뉴 평가 저장. [rating] 이 `null` 이면 취소. 서버가 저장한 평가를 돌려준다(모르는 값이면 `null`).
     */
    suspend fun setMenuFeedback(
        householdId: Long,
        recommendationId: Long,
        menuIndex: Int,
        rating: MenuRating?,
        idempotencyKey: String?,
        // Phase 272: 화면에서 본 메뉴 제목(그사이 바뀌었으면 `409 MENU_CHANGED`)
        expectedTitle: String? = null,
    ): MenuRating? {
        val dto = apiService.setMenuFeedback(
            householdId = householdId,
            recommendationId = recommendationId,
            menuIndex = menuIndex,
            body = MenuFeedbackRequestDto(rating = rating?.wire, expectedTitle = expectedTitle),
            idempotencyKey = idempotencyKey,
        )
        return MenuRating.fromWire(dto.rating)
    }

    /** Phase 270: 메뉴 하나를 요리 목록의 다른 요리로 바꾼다. 그 자리만 바뀐 추천 전체를 돌려준다. */
    suspend fun replaceMenu(
        householdId: Long,
        recommendationId: Long,
        menuIndex: Int,
        idempotencyKey: String?,
        // Phase 272: 화면에서 본 메뉴 제목(그사이 바뀌었으면 `409 MENU_CHANGED`)
        expectedTitle: String? = null,
    ): MenuRecommendation =
        apiService.replaceMenu(
            householdId, recommendationId, menuIndex, idempotencyKey, MenuExpectedTitleDto(expectedTitle),
        ).toDomain()

    /** Phase 270: 지금 냉장고로 만들 수 있는 요리 후보(AI 없음). */
    suspend fun getMenuCandidates(householdId: Long, fridgeOnly: Boolean, maxCookMinutes: Int?): List<MenuCandidate> =
        apiService.getMenuCandidates(householdId, fridgeOnly, maxCookMinutes).candidates.map { it.toMenuCandidateDomain() }

    /** Phase 270: 고른 후보(1~3개)로 추천을 만든다. 조건은 후보를 받을 때와 같은 값이어야 한다. */
    suspend fun createMenuFromCatalog(
        householdId: Long,
        titles: List<String>,
        fridgeOnly: Boolean,
        maxCookMinutes: Int?,
        idempotencyKey: String? = null,
    ): MenuRecommendation =
        apiService.createMenuFromCatalog(
            householdId,
            MenuFromCatalogRequestDto(titles, fridgeOnly, maxCookMinutes),
            idempotencyKey,
        ).toDomain()

    suspend fun submitDiagnosticReport(
        request: CreateDiagnosticReportRequest,
    ): CreateDiagnosticReportResponse = withTimeout(10_000L) {
        apiService.submitDiagnosticReport(request)
    }

    suspend fun getFeatureRequests(): List<FeatureRequestItem> = withTimeout(10_000L) {
        apiService.getFeatureRequests().map { it.toDomain() }
    }

    suspend fun createFeatureRequest(
        category: String,
        title: String,
        content: String,
        appVersion: String?,
    ): FeatureRequestItem = withTimeout(10_000L) {
        apiService.createFeatureRequest(
            CreateFeatureRequestDto(
                category = category,
                title = title,
                content = content,
                appVersion = appVersion,
            ),
        ).toDomain()
    }

    suspend fun deleteFeatureRequest(feedbackId: Long) = withTimeout(10_000L) {
        val res = apiService.deleteFeatureRequest(feedbackId)
        if (!res.isSuccessful) {
            throw HttpException(res)
        }
    }

    private fun FeatureRequestDto.toDomain() = FeatureRequestItem(
        id = id,
        userId = userId,
        userNickname = userNickname,
        category = category,
        title = title,
        content = content,
        status = status,
        appVersion = appVersion,
        createdAt = createdAt,
    )
}

/** Phase 270: 요리 후보 → 도메인 모델(이름 앞뒤 공백·빈 재료 이름은 버린다). */
internal fun MenuCandidateDto.toMenuCandidateDomain() = MenuCandidate(
    title = title.trim(),
    dishType = dishType?.trim()?.takeIf { it.isNotEmpty() },
    minutes = minutes?.takeIf { it > 0 },
    ownedMain = ownedMain.map { it.trim() }.filter { it.isNotEmpty() },
    missingMain = missingMain.map { it.trim() }.filter { it.isNotEmpty() },
    ownedOptional = ownedOptional.map { it.trim() }.filter { it.isNotEmpty() },
)

/**
 * `MenuRecommendationDto` → 도메인 모델 매핑 (Phase 23 확장 필드 포함).
 * 단위 테스트에서 직접 검증할 수 있도록 최상위 internal 함수로 분리합니다.
 */
internal fun MenuRecommendationDto.toMenuRecommendationDomain() = MenuRecommendation(
    id = id,
    householdId = householdId,
    requestedByNickname = requestedByNickname,
    sharedFromOtherMember = sharedFromOtherMember,
    modelName = modelName,
    status = status,
    progressStage = progressStage,
    errorCode = errorCode,
    errorMessage = errorMessage,
    menus = menus.map { menu ->
        RecommendedMenu(
            title = menu.title,
            summary = menu.summary,
            cookMinutes = menu.cookMinutes,
            difficulty = menu.difficulty,
            recipeUrl = menu.recipeUrl,
            recipeSource = menu.recipeSource,
            usedExpiringItems = menu.usedExpiringItems,
            expiringUsedCount = menu.expiringUsedCount,
            availableIngredients = menu.availableIngredients.map { ing ->
                AvailableIngredient(
                    name = ing.name,
                    requiredAmount = ing.requiredAmount,
                    matchedItemId = ing.matchedItemId,
                    fridgeQuantity = ing.fridgeQuantity,
                    fridgeUnit = ing.fridgeUnit,
                    daysUntilExpiry = ing.daysUntilExpiry,
                    insufficient = ing.insufficient == true,
                )
            },
            missingIngredients = menu.missingIngredients.map { miss ->
                MissingIngredient(
                    name = miss.name,
                    requiredAmount = miss.requiredAmount,
                    category = miss.category,
                )
            },
            usedSelectedItems = menu.usedSelectedItems.orEmpty(),
            pantrySeasonings = menu.pantrySeasonings.orEmpty(),
            youtubeUrl = menu.youtubeUrl?.trim()?.takeIf { it.isNotEmpty() },
            youtubeVideoId = menu.youtubeVideoId?.trim()?.takeIf { it.isNotEmpty() },
            youtubeTitle = menu.youtubeTitle?.trim()?.takeIf { it.isNotEmpty() },
            reasonLine = menu.reasonLine?.trim()?.takeIf { it.isNotEmpty() },
            dishType = menu.dishType?.trim()?.takeIf { it.isNotEmpty() },
            feedback = MenuRating.fromWire(menu.feedback),
        )
    },
    createdAt = createdAt,
    fridgeOnly = fridgeOnly ?: false,
    selectedItemIds = selectedItemIds.orEmpty(),
    selectedItemNames = selectedItemNames.orEmpty(),
    fallbackNotice = fallbackNotice?.trim()?.takeIf { it.isNotEmpty() },
    usageSummary = usageSummary?.toAiUsageSummaryDomain(),
    requestConditions = requestConditions?.let { c ->
        MenuRequestConditions(
            servings = c.servings,
            maxCookMinutes = c.maxCookMinutes,
            fridgeOnly = c.fridgeOnly ?: false,
            prioritizeExpiring = c.prioritizeExpiring ?: false,
        )
    },
)

/** Phase 149: 못 먹는 재료 응답 → 도메인. */
internal fun MenuPreferencesDto.toMenuPreferencesDomain() = MenuPreferences(
    avoidIngredients = avoidIngredients,
    updatedAt = updatedAt?.trim()?.takeIf { it.isNotEmpty() },
)

// ---------------------------------------------------------------------------
// Phase 24: 무료 AI 사용량 / 라우팅 매핑 (snake_case API 계약 → 도메인)
// ---------------------------------------------------------------------------

internal fun AiMenuStatusDto.toAiMenuStatusDomain() = AiMenuStatus(
    aiMenuMode = aiMenuMode,
    pipelineMode = pipelineMode,
    openaiModel = openaiModel,
    fallbackModels = fallbackModels,
    apiKeyConfigured = apiKeyConfigured,
    dailyLimit = dailyLimit,
    usedToday = usedToday,
    remainingToday = remainingToday,
    resetsAt = resetsAt,
    todayRecommendationId = todayRecommendationId,
    quotas = quotas.orEmpty().map { it.toAiQuotaBucketDomain() },
    routingStrategy = routingStrategy,
    strictFreeTierGuard = strictFreeTierGuard ?: true,
    activeProviders = activeProviders,
)

internal fun AiQuotaBucketStatusDto.toAiQuotaBucketDomain(): AiQuotaBucket {
    val safeLimit = tokenLimit.coerceAtLeast(0)
    val safeUsed = tokensUsed.coerceAtLeast(0)
    return AiQuotaBucket(
        bucket = bucket,
        label = label?.takeIf { it.isNotBlank() } ?: bucket,
        modelName = modelName.orEmpty(),
        configured = configured,
        tokenLimit = safeLimit,
        tokensUsed = safeUsed,
        tokensRemaining = tokensRemaining?.coerceAtLeast(0) ?: (safeLimit - safeUsed).coerceAtLeast(0),
        tokenUsagePercent = tokenUsagePercent
            ?: if (safeLimit > 0) (safeUsed * 1000 / safeLimit) / 10.0 else 0.0,
        requestLimit = requestLimit,
        requestsUsed = requestsUsed.coerceAtLeast(0),
        requestsRemaining = requestsRemaining
            ?: requestLimit?.let { (it - requestsUsed).coerceAtLeast(0) },
        searchLimit = searchLimit.coerceAtLeast(0),
        searchesUsed = searchesUsed.coerceAtLeast(0),
        searchesRemaining = searchesRemaining ?: (searchLimit - searchesUsed).coerceAtLeast(0),
        status = status?.trim()?.uppercase().orEmpty(),
        resetsAt = resetsAt,
    )
}

internal fun AiUsageSummaryDto.toAiUsageSummaryDomain() = AiUsageSummary(
    totalTokens = totalTokens,
    inputTokens = inputTokens,
    outputTokens = outputTokens,
    searchCalls = searchCalls,
    modelsUsed = modelsUsed.orEmpty(),
    breakdown = breakdown.orEmpty().map {
        AiUsageBreakdown(
            provider = it.provider,
            modelName = it.modelName,
            taskRole = it.taskRole,
            requestCount = it.requestCount,
            inputTokens = it.inputTokens,
            outputTokens = it.outputTokens,
            totalTokens = it.totalTokens,
            searchCalls = it.searchCalls,
        )
    },
)

internal fun AiMenuUsageDto.toAiUsageOverviewDomain() = AiUsageOverview(
    routingStrategy = routingStrategy,
    strictFreeTierGuard = strictFreeTierGuard ?: true,
    quotaResetTimezone = quotaResetTimezone,
    resetsAt = resetsAt,
    quotas = quotas.orEmpty().map { it.toAiQuotaBucketDomain() },
    recentRuns = recentRuns.orEmpty().map { run ->
        AiUsageRun(
            recommendationId = run.recommendationId,
            status = run.status,
            providerPreference = run.providerPreference,
            requestedByNickname = run.requestedByNickname,
            createdAt = run.createdAt,
            usageSummary = run.usageSummary?.toAiUsageSummaryDomain() ?: AiUsageSummary(),
        )
    },
)

/**
 * Phase 183: 로그인 직후 Room 캐시를 비울지. 이전 세션이 같은 사용자라고 기록돼 있을 때만(세션 만료 뒤 재로그인,
 * 대기 중인 장보기 체크 보존) 남기고, 다른 사용자이거나 기록이 없으면(직접 로그아웃 뒤·첫 로그인) 비운다.
 */
internal fun shouldClearCacheOnLogin(previousUserId: Long?, userId: Long): Boolean = previousUserId != userId
