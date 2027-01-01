package com.fridge.manager

import androidx.compose.runtime.mutableLongStateOf
import com.fridge.manager.ui.main.ActivityHistory
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import com.fridge.manager.ui.main.InitialListLoading
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.RestaurantMenu
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Kitchen
import androidx.compose.material.icons.rounded.RestaurantMenu
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.fridge.manager.ui.main.BottomNavDotState
import com.fridge.manager.ui.main.Phase130A11y
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.fridge.manager.core.diagnostics.ServerConnectionState
import com.fridge.manager.ui.components.ConnectionStatusBanner
import com.fridge.manager.ui.main.OfflineWriteGuard
import com.fridge.manager.ui.main.RetryPrompt
import com.fridge.manager.ui.main.ShoppingShortcutPrompt
import com.fridge.manager.ui.main.MenuFollowUpAction
import com.fridge.manager.domain.model.MenuRating
import com.fridge.manager.ui.main.FinishedSnackbarText
import com.fridge.manager.ui.main.UndoFinishPolicy
import com.fridge.manager.ui.main.UndoSnackbarTimeout
import com.fridge.manager.ui.components.AppSnackbar
import com.fridge.manager.ui.components.TwoActionSnackbarVisuals
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import com.fridge.manager.ui.main.HouseholdRecheckState
import com.fridge.manager.ui.main.OfflineEntryPolicy
import com.fridge.manager.ui.main.RestoredSheetTarget
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.core.media.AiShareFiles
import com.fridge.manager.core.media.CameraTempFiles
import com.fridge.manager.core.media.EditSheetPhotoFiles
import com.fridge.manager.core.notification.ExpiryNotificationLaunch
import com.fridge.manager.core.notification.NotificationHelper
import com.fridge.manager.core.notification.NotificationPermissions
import com.fridge.manager.core.update.ApkDownloadState
import com.fridge.manager.core.update.AppUpdateOfferPolicy
import com.fridge.manager.core.update.InAppApkUpdater
import com.fridge.manager.domain.model.ExpiryState
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.lifecycleScope
import com.fridge.manager.ui.main.MainViewModel
import com.fridge.manager.ui.main.AfterRegisterNavigation
import com.fridge.manager.ui.screens.AuthOnboardingScreen
import com.fridge.manager.ui.screens.AvoidIngredientsScreen
import com.fridge.manager.ui.screens.HouseholdMembersScreen
import com.fridge.manager.ui.screens.FamilyAndSettingsScreen
import com.fridge.manager.ui.screens.AddItemScreen
import com.fridge.manager.ui.screens.InventoryScreen
import com.fridge.manager.ui.screens.ItemLotCallbacks
import com.fridge.manager.ui.screens.LaunchConnectionGateScreen
import com.fridge.manager.ui.screens.LocalOkHttpClient
import com.fridge.manager.ui.screens.ShoppingListScreen
import com.fridge.manager.ui.screens.TodayMenuScreen
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenMotion
import com.fridge.manager.ui.theme.FridgeTheme
import dagger.hilt.android.AndroidEntryPoint
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Named

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    /** Phase 120: 사진 전용 클라이언트(메인 클라이언트 + HTTP 디스크 캐시) */
    @Inject
    @field:Named("media")
    lateinit var okHttpClient: OkHttpClient

    @Inject
    lateinit var inAppApkUpdater: InAppApkUpdater

    override fun onResume() {
        super.onResume()
        inAppApkUpdater.refreshInstallPermissionState()
    }

    /**
     * Phase 100: 알림을 눌러 `임박` 목록을 열라는 요청 번호. 0 이면 요청 없음.
     * 앱이 열려 있을 때 알림을 누르면 화면을 다시 만들지 않고([NotificationHelper]의 `SINGLE_TOP`)
     * [onNewIntent]에서 번호를 올려 냉장고 탭의 `임박` 필터를 다시 연다.
     */
    private var expiringOpenRequest by mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExpiryNotificationIntent(intent, restoredFromSavedState = false)
    }

    /** 알림 Intent 를 처리하고 표시를 지운다(회전으로 다시 만들어져도 다시 처리하지 않게). */
    private fun handleExpiryNotificationIntent(intent: Intent?, restoredFromSavedState: Boolean) {
        val open = ExpiryNotificationLaunch.shouldOpenExpiring(
            hasOpenExpiringExtra = intent?.getBooleanExtra(NotificationHelper.EXTRA_OPEN_EXPIRING, false) ?: false,
            restoredFromSavedState = restoredFromSavedState,
            launchedFromHistory = ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0,
        )
        intent?.removeExtra(NotificationHelper.EXTRA_OPEN_EXPIRING)
        expiringOpenRequest = ExpiryNotificationLaunch.nextOpenRequest(expiringOpenRequest, open, System.currentTimeMillis())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phase 130: 앱은 밝은 테마뿐이라 시스템 다크 모드에서도 어두운 상태·탐색 표시줄 아이콘을 쓴다
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        // Phase 75: 회전 등으로 다시 만들어질 때는 알림 Intent를 다시 처리하지 않는다
        handleExpiryNotificationIntent(intent, restoredFromSavedState = savedInstanceState != null)
        if (savedInstanceState == null) {
            // Phase 77: 앞선 실행에서 설치하고 남은 업데이트 APK 정리(이번 실행의 다운로드·설치 대기 중이면 건너뜀)
            lifecycleScope.launch(Dispatchers.IO) { inAppApkUpdater.cleanupLeftoverApk() }
            // Phase 88: 촬영 중 종료돼 남은 하루 지난 카메라 임시 파일 정리
            lifecycleScope.launch(Dispatchers.IO) { runCatching { CameraTempFiles.cleanupStale(cacheDir) } }
            // Phase 116: 수정 시트가 열린 채 종료돼 남은 하루 지난 새 사진 캐시 파일 정리
            lifecycleScope.launch(Dispatchers.IO) { runCatching { EditSheetPhotoFiles.cleanupStale(cacheDir) } }
            // Phase 131: 챗봇에 보낸 뒤 지우지 못한 하루 지난 공유 사본 정리
            lifecycleScope.launch(Dispatchers.IO) { runCatching { AiShareFiles.cleanupStale(cacheDir) } }
        }

        setContent {
            CompositionLocalProvider(LocalOkHttpClient provides okHttpClient) {
            FridgeTheme {
                val vm: MainViewModel = hiltViewModel()
                val token by vm.isLoggedIn.collectAsStateWithLifecycle()
                val householdId by vm.currentHouseholdId.collectAsStateWithLifecycle()
                val households by vm.households.collectAsStateWithLifecycle()
                val memberCount by vm.memberCount.collectAsStateWithLifecycle()
                val logoutUnsentPurchaseCount by vm.logoutUnsentPurchaseCount.collectAsStateWithLifecycle()
                val isLoggingOut by vm.isLoggingOut.collectAsStateWithLifecycle()
                val monthlyStats by vm.monthlyStats.collectAsStateWithLifecycle()
                val pastMonthStats by vm.pastMonthStats.collectAsStateWithLifecycle()
                val isRefreshing by vm.isRefreshing.collectAsStateWithLifecycle()
                val isShoppingRefreshing by vm.isShoppingRefreshing.collectAsStateWithLifecycle()
                val syncError by vm.syncError.collectAsStateWithLifecycle()
                val readdPromptItem by vm.readdPromptItem.collectAsStateWithLifecycle()
                val categories by vm.categories.collectAsStateWithLifecycle()
                val nickname by vm.nickname.collectAsStateWithLifecycle()
                val locationsTree by vm.locationTree.collectAsStateWithLifecycle()
                val flatLocations by vm.flatLocations.collectAsStateWithLifecycle()
                val activeItems by vm.activeItems.collectAsStateWithLifecycle()
                // Phase 158: 활동 기록 `되돌리기`가 `409` 로 거절돼 숨긴 기록
                val hiddenUndoActivityIds by vm.hiddenUndoActivityIds.collectAsStateWithLifecycle()
                val activities by vm.activities.collectAsStateWithLifecycle()
                val itemHistory by vm.itemHistory.collectAsStateWithLifecycle()
                val addToShoppingNote by vm.addToShoppingNote.collectAsStateWithLifecycle()
                val activityLoadMoreError by vm.activityLoadMoreError.collectAsStateWithLifecycle()
                val recentlyConsumed by vm.recentlyConsumed.collectAsStateWithLifecycle()
                val activityHistory by vm.activityHistory.collectAsStateWithLifecycle()
                val activityHasMore by vm.activityHasMore.collectAsStateWithLifecycle()
                val isLoadingMoreActivities by vm.isLoadingMoreActivities.collectAsStateWithLifecycle()
                val shoppingItems by vm.shoppingItems.collectAsStateWithLifecycle()
                // Phase 98: 실제로 읽은 목록(가구 번호 포함) — 복원된 시트 대상이 끝내 없을 때 지우는 데 쓴다
                val activeItemsSnapshot by vm.activeItemsSnapshot.collectAsStateWithLifecycle()
                val shoppingItemsSnapshot by vm.shoppingItemsSnapshot.collectAsStateWithLifecycle()
                val menuRecommendations by vm.menuRecommendations.collectAsStateWithLifecycle()
                val isGeneratingMenu by vm.isGeneratingMenu.collectAsStateWithLifecycle()
                val isAddingMissing by vm.isAddingMissing.collectAsStateWithLifecycle()
                val isMovingToInventory by vm.isMovingToInventory.collectAsStateWithLifecycle()
                // Phase 144: 이 메뉴로 요리했어요 진행 중, 자주 등록한 품목 칩, 등록 기록(냉장고에 넣기 지난번 장소)
                val isApplyingCookedUsage by vm.isApplyingCookedUsage.collectAsStateWithLifecycle()
                // Phase 164: 메뉴 평가(화면에서 바꾼 값)
                val menuFeedback by vm.menuFeedback.collectAsStateWithLifecycle()
                val menuReplaceState by vm.menuReplaceState.collectAsStateWithLifecycle() // Phase 270
                val catalogPickState by vm.catalogPickState.collectAsStateWithLifecycle()
                val frequentItems by vm.frequentItems.collectAsStateWithLifecycle()
                val registrationRecords by vm.registrationRecords.collectAsStateWithLifecycle()
                val isReordering by vm.isReordering.collectAsStateWithLifecycle()
                val isSettingUpHousehold by vm.isSettingUpHousehold.collectAsStateWithLifecycle()
                val aiMenuStatus by vm.aiMenuStatus.collectAsStateWithLifecycle()
                val menuGenerationStage by vm.menuGenerationStage.collectAsStateWithLifecycle()
                val lastMenuError by vm.lastMenuError.collectAsStateWithLifecycle()
                val menuGenerationStartedAtMs by vm.menuGenerationStartedAtMs.collectAsStateWithLifecycle()
                val latestCompletedMenuRecommendationId by vm.latestCompletedMenuRecommendationId.collectAsStateWithLifecycle()
                // Phase 272: 요리 후보로 만든 추천(고르고 내려가기만 — `이번만 뺄 재료`는 그대로)
                val catalogCreatedMenuRecommendationId by vm.catalogCreatedMenuRecommendationId.collectAsStateWithLifecycle()
                val aiUsage by vm.aiUsage.collectAsStateWithLifecycle()
                val isAiUsageLoading by vm.isAiUsageLoading.collectAsStateWithLifecycle()
                val freeQuotaNotice by vm.freeQuotaNotice.collectAsStateWithLifecycle()
                val aiProviderPreference by vm.providerPreference.collectAsStateWithLifecycle()
                val diagnosticLogs by vm.diagnosticLogs.collectAsStateWithLifecycle()
                val isSendingDiagnosticReport by vm.isSendingDiagnosticReport.collectAsStateWithLifecycle()
                val featureRequests by vm.featureRequests.collectAsStateWithLifecycle()
                val isSubmittingFeatureRequest by vm.isSubmittingFeatureRequest.collectAsStateWithLifecycle()
                val deletingFeatureRequestIds by vm.deletingFeatureRequestIds.collectAsStateWithLifecycle()
                // Phase 116: 저장 진행 중 표시·결과(회전 뒤 다시 만든 창이 쓰도록 뷰모델에 둠)
                val inFlightSaves by vm.inFlightSaves.collectAsStateWithLifecycle()
                val saveResults by vm.saveResults.collectAsStateWithLifecycle()
                // Phase 138: 품목 동작(소비·폐기·이동·삭제) 진행 중 이름도 함께 넘겨 화면이 버튼을 막는다([ItemActionKeys])
                val inFlightItemActions by vm.inFlightItemActions.collectAsStateWithLifecycle()
                val saveState = remember(inFlightSaves, inFlightItemActions, saveResults, vm) {
                    SaveRequestUiState(inFlightSaves + inFlightItemActions, saveResults, vm::consumeSaveResult, vm::dropSubmissionKeyForSave)
                }
                // Phase 138: 사용 중 오프라인 표시
                val isOnline by vm.isOnline.collectAsStateWithLifecycle()
                val retryPrompt by vm.retryPrompt.collectAsStateWithLifecycle()
                // Phase 143: 부족 재료를 담은 뒤 `장보기 보기`, 가구별로 저장한 추천 조건
                val shoppingShortcutPrompt by vm.shoppingShortcutPrompt.collectAsStateWithLifecycle()
                // Phase 269: 동작이 붙은 메뉴 알림(`다시 추천받기`·`좋아요`)
                val menuFollowUpPrompt by vm.menuFollowUpPrompt.collectAsStateWithLifecycle()
                val savedMenuConditions by vm.savedMenuConditions.collectAsStateWithLifecycle()
                // Phase 117: 묶음별 진행 중 표시(남은 양 기록·개봉·수정·폐기 버튼을 막음)
                val inFlightLotActions by vm.inFlightLotActions.collectAsStateWithLifecycle()
                val inviteCode by vm.inviteCode.collectAsStateWithLifecycle()
                val isGeneratingInvite by vm.isGeneratingInvite.collectAsStateWithLifecycle()
                val notificationSettings by vm.notificationSettings.collectAsStateWithLifecycle()
                val message by vm.message.collectAsStateWithLifecycle()
                val isLoginLoading by vm.isLoginLoading.collectAsStateWithLifecycle()
                val appUpdateInfo by vm.appUpdateInfo.collectAsStateWithLifecycle()
                val serverConnectionState by vm.serverConnectionState.collectAsStateWithLifecycle()
                val offlineEntry by vm.offlineEntry.collectAsStateWithLifecycle()
                val householdRecheck by vm.householdRecheck.collectAsStateWithLifecycle()
                val hasPendingMenuRecommendation by vm.hasPendingMenuRecommendation.collectAsStateWithLifecycle()
                val apkDownloadState by inAppApkUpdater.state.collectAsStateWithLifecycle()

                // Phase 53: 화면 복귀 시 D-day 기준 날짜(KST)를 다시 계산한다
                // Phase 84: 화면에 보이는 동안에는 다음 KST 자정에도 다시 계산하고, 안 보이면 멈춘다
                DisposableEffect(vm) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> vm.onAppStart()
                            Lifecycle.Event.ON_STOP -> vm.onAppStop()
                            else -> Unit
                        }
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }

                val snackbarHostState = remember { SnackbarHostState() }
                // Phase 92: 회전·프로세스 종료 뒤에도 선택한 탭 유지
                var selectedTab by rememberSaveable { mutableIntStateOf(TAB_FRIDGE) }
                // Phase 100: 알림을 눌러 열면(앱이 열려 있던 경우 포함) 냉장고 탭으로 이동한다
                val openExpiringRequest = expiringOpenRequest
                LaunchedEffect(openExpiringRequest) {
                    if (openExpiringRequest > 0) selectedTab = TAB_FRIDGE
                }
                // Phase 131: 등록에 성공하면(AI 대기열이 남지 않았을 때) `냉장고` 탭으로 옮긴다.
                // 처리한 요청은 뷰모델에서 비우므로 회전해도 다시 옮기지 않는다.
                val goToFridgeRequest by vm.goToFridgeRequest.collectAsStateWithLifecycle()
                LaunchedEffect(goToFridgeRequest) {
                    if (goToFridgeRequest > 0) {
                        if (AfterRegisterNavigation.appliesTo(onAddTab = selectedTab == TAB_ADD)) {
                            selectedTab = TAB_FRIDGE
                        }
                        vm.consumeGoToFridgeRequest(goToFridgeRequest)
                    }
                }
                val hasUrgentAlerts = activeItems.any {
                    it.expiryState == ExpiryState.EXPIRED ||
                        it.expiryState == ExpiryState.TODAY ||
                        it.expiryState == ExpiryState.EXPIRING_SOON
                }
                val hasPendingShopping = shoppingItems.any { !it.isPurchased }

                LaunchedEffect(message) {
                    message?.let {
                        snackbarHostState.showSnackbar(it)
                        vm.clearMessage()
                    }
                }

                // Phase 138: 연결 오류로 실패한 품목 동작은 `다시 시도`로 같은 동작을 다시 실행한다
                LaunchedEffect(retryPrompt) {
                    retryPrompt?.let { prompt ->
                        val result = snackbarHostState.showSnackbar(
                            message = prompt.message,
                            actionLabel = RetryPrompt.ACTION_LABEL,
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) prompt.retry()
                        vm.clearRetryPrompt(prompt.id)
                    }
                }

                // Phase 143: 부족 재료를 장보기에 담은 뒤 `장보기 보기`로 장보기 탭으로 이동
                LaunchedEffect(shoppingShortcutPrompt) {
                    shoppingShortcutPrompt?.let { prompt ->
                        val result = snackbarHostState.showSnackbar(
                            message = prompt.message,
                            actionLabel = ShoppingShortcutPrompt.ACTION_LABEL,
                            duration = SnackbarDuration.Short,
                        )
                        if (result == SnackbarResult.ActionPerformed) selectedTab = TAB_SHOPPING
                        vm.clearShoppingShortcutPrompt(prompt.id)
                    }
                }

                // Phase 269: `별로예요` 뒤 `다시 추천받기`(오늘 메뉴 탭에서 지금 조건으로), 요리 기록 뒤 `좋아요`
                var menuRegenerateRequest by remember { mutableLongStateOf(0L) }
                LaunchedEffect(menuFollowUpPrompt) {
                    menuFollowUpPrompt?.let { prompt ->
                        val result = snackbarHostState.showSnackbar(
                            message = prompt.message,
                            actionLabel = prompt.actionLabel,
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) {
                            when (val action = prompt.action) {
                                MenuFollowUpAction.Regenerate -> {
                                    selectedTab = TAB_MENU
                                    menuRegenerateRequest = prompt.id
                                }
                                // Phase 272: 알림을 만들 때의 메뉴 제목을 함께 보낸다(그사이 그 자리가 바뀌었으면 서버가 거절)
                                is MenuFollowUpAction.Like ->
                                    vm.rateMenu(action.ref, null, MenuRating.LIKE, expectedTitle = action.title)
                            }
                        }
                        vm.clearMenuFollowUpPrompt(prompt.id)
                    }
                }

                // Phase 154: 다 먹었어요·폐기 뒤 `되돌리기`(처리한 가구로) + Phase 72 `장보기에 추가`
                // Phase 158: 앞 알림을 기다리는 동안은 세지 않고 이 알림이 실제로 보일 때부터 재며,
                // 접근성 권장 시간(톡백 등 사용자 설정, 기본 15초)만큼 보인다
                val accessibilityManager = LocalAccessibilityManager.current
                LaunchedEffect(readdPromptItem) {
                    readdPromptItem?.let { prompt ->
                        var addToShopping = false
                        val visuals = TwoActionSnackbarVisuals(
                            // Phase 143: 용어 통일 `'우유'를 다 먹음으로 정리했어요` / Phase 154 `'우유'를 버렸어요`
                            message = FinishedSnackbarText.of(prompt.item.name, prompt.kind),
                            actionLabel = UndoFinishPolicy.ACTION_LABEL,
                            secondaryLabel = UndoFinishPolicy.SHOPPING_LABEL,
                            onSecondary = { addToShopping = true },
                        )
                        val visibleMs = UndoSnackbarTimeout.resolve(
                            accessibilityManager?.calculateRecommendedTimeoutMillis(
                                UndoSnackbarTimeout.BASE_MS,
                                containsIcons = false,
                                containsText = true,
                                containsControls = true,
                            ),
                        )
                        val result = coroutineScope {
                            val timer = launch {
                                snapshotFlow { snackbarHostState.currentSnackbarData }
                                    .first { it?.visuals === visuals }
                                delay(visibleMs)
                                snackbarHostState.currentSnackbarData
                                    ?.takeIf { it.visuals === visuals }
                                    ?.dismiss()
                            }
                            try {
                                snackbarHostState.showSnackbar(visuals)
                            } finally {
                                timer.cancel()
                            }
                        }
                        if (result == SnackbarResult.ActionPerformed) vm.undoFinishedItem(prompt)
                        if (addToShopping) vm.addFoodItemToShopping(prompt.item)
                        vm.clearReaddPrompt(prompt.id)
                    }
                }

                LaunchedEffect(serverConnectionState, householdId) {
                    if (serverConnectionState is ServerConnectionState.Connected && householdId != null) {
                        vm.refreshAll(force = false, showIndicator = false)
                    }
                }

                LaunchedEffect(apkDownloadState) {
                    if (apkDownloadState is ApkDownloadState.ReadyToInstall) {
                        val file = (apkDownloadState as ApkDownloadState.ReadyToInstall).apkFile
                        runCatching {
                            startActivity(inAppApkUpdater.buildInstallIntent(file))
                        }
                    }
                }

                appUpdateInfo?.let { update ->
                    val canInAppDownload = BuildConfig.ENABLE_IN_APP_APK_UPDATER &&
                        !update.downloadUrl.isNullOrBlank() &&
                        !update.expectedSha256.isNullOrBlank()
                    val isDownloading = canInAppDownload && apkDownloadState is ApkDownloadState.Downloading
                    // Phase 96: 최소 버전을 채우는 새 APK 가 아직 없으면 내려받기 없이 준비 중 안내만(사용은 계속 막음)
                    val isPreparing = BuildConfig.ENABLE_IN_APP_APK_UPDATER && update.isForceUpdate &&
                        update.isPreparing && !canInAppDownload
                    AlertDialog(
                        onDismissRequest = {
                            if (!update.isForceUpdate && !isDownloading) {
                                inAppApkUpdater.reset()
                                vm.dismissAppUpdate()
                            }
                        },
                        containerColor = FreshKitchenColors.SurfaceWhite,
                        title = {
                            Text(
                                text = if (update.isForceUpdate) "필수 업데이트 안내" else "새 버전이 출시되었어요",
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                        },
                        text = {
                            Column {
                                Text(
                                    text = if (isPreparing) {
                                        AppUpdateOfferPolicy.PREPARING_MESSAGE
                                    } else if (canInAppDownload) {
                                        "최신 버전 v${update.latestVersionName} (Build ${update.latestVersionCode})을 앱 안에서 바로 다운로드하고 설치할 수 있어요."
                                    } else {
                                        "Google Play에서 최신 버전 v${update.latestVersionName} (Build ${update.latestVersionCode})으로 업데이트할 수 있어요."
                                    },
                                    color = FreshKitchenColors.TextSecondary,
                                )
                                if (canInAppDownload) {
                                    when (val st = apkDownloadState) {
                                        is ApkDownloadState.Downloading -> {
                                            Spacer(Modifier.height(14.dp))
                                            if (st.progressPercent != null) {
                                                LinearProgressIndicator(
                                                    progress = { st.progressPercent / 100f },
                                                    modifier = Modifier.fillMaxWidth(),
                                                    color = FreshKitchenColors.Primary,
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                Text(
                                                    text = "다운로드 중... ${st.progressPercent}% (${st.downloadedMb} / ${st.totalMb ?: "?"} MB)",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = FreshKitchenColors.TextMuted,
                                                )
                                            } else {
                                                LinearProgressIndicator(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    color = FreshKitchenColors.Primary,
                                                )
                                                Spacer(Modifier.height(6.dp))
                                                Text(
                                                    text = "다운로드 중... ${st.downloadedMb} MB",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = FreshKitchenColors.TextMuted,
                                                )
                                            }
                                        }
                                        is ApkDownloadState.PermissionRequired -> {
                                            Spacer(Modifier.height(12.dp))
                                            Text(
                                                text = "다운로드가 완료됐어요. 최초 1회 '이 출처 허용'을 켜면 바로 설치할 수 있어요.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = FreshKitchenColors.TodayText,
                                            )
                                        }
                                        is ApkDownloadState.ReadyToInstall -> {
                                            Spacer(Modifier.height(12.dp))
                                            Text(
                                                text = "다운로드가 완료됐어요. 설치 팝업이 뜨지 않으면 아래 버튼을 눌러 주세요.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = FreshKitchenColors.SafeText,
                                            )
                                        }
                                        is ApkDownloadState.Failed -> {
                                            Spacer(Modifier.height(12.dp))
                                            Text(
                                                text = st.reason,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = FreshKitchenColors.ExpiredText,
                                            )
                                        }
                                        ApkDownloadState.Idle -> Unit
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            if (isPreparing) {
                                Button(
                                    onClick = { vm.recheckAppUpdate() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = FreshKitchenColors.Primary,
                                        contentColor = FreshKitchenColors.SurfaceWhite,
                                    ),
                                ) {
                                    Text("다시 확인")
                                }
                            } else if (!canInAppDownload) {
                                Button(
                                    onClick = {
                                        val marketIntent = Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse("market://details?id=$packageName"),
                                        )
                                        val webIntent = Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse("https://play.google.com/store/apps/details?id=$packageName"),
                                        )
                                        runCatching { startActivity(marketIntent) }
                                            .onFailure { runCatching { startActivity(webIntent) } }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = FreshKitchenColors.Primary,
                                        contentColor = FreshKitchenColors.SurfaceWhite,
                                    ),
                                ) {
                                    Text("Google Play로 이동")
                                }
                            } else {
                                val downloadUrl = update.downloadUrl!!
                                val expectedSha256 = update.expectedSha256
                                when (val st = apkDownloadState) {
                                    is ApkDownloadState.Downloading -> {
                                        Button(
                                            onClick = {},
                                            enabled = false,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = FreshKitchenColors.Primary,
                                                contentColor = FreshKitchenColors.SurfaceWhite,
                                            ),
                                        ) {
                                            Text("다운로드 중...")
                                        }
                                    }
                                    is ApkDownloadState.PermissionRequired -> {
                                        Button(
                                            onClick = {
                                                runCatching {
                                                    startActivity(inAppApkUpdater.buildUnknownSourcesSettingsIntent())
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = FreshKitchenColors.Primary,
                                                contentColor = FreshKitchenColors.SurfaceWhite,
                                            ),
                                        ) {
                                            Text("설치 권한 허용")
                                        }
                                    }
                                    is ApkDownloadState.ReadyToInstall -> {
                                        Button(
                                            onClick = {
                                                runCatching {
                                                    startActivity(inAppApkUpdater.buildInstallIntent(st.apkFile))
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = FreshKitchenColors.Primary,
                                                contentColor = FreshKitchenColors.SurfaceWhite,
                                            ),
                                        ) {
                                            Text("설치 실행")
                                        }
                                    }
                                    is ApkDownloadState.Failed -> {
                                        Button(
                                            onClick = {
                                                // Phase 96: 해시 불일치 등은 정보가 바뀐 경우가 많아 정보를 다시 받은 뒤 내려받는다
                                                vm.recheckAppUpdate { fresh ->
                                                    val url = fresh?.downloadUrl
                                                    val sha = fresh?.expectedSha256
                                                    if (!url.isNullOrBlank() && !sha.isNullOrBlank()) {
                                                        inAppApkUpdater.startDownload(url, sha, fresh.latestVersionCode)
                                                    }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = FreshKitchenColors.Primary,
                                                contentColor = FreshKitchenColors.SurfaceWhite,
                                            ),
                                        ) {
                                            Text("다시 시도")
                                        }
                                    }
                                    ApkDownloadState.Idle -> {
                                        Button(
                                            onClick = {
                                                // Phase 96: 업데이트 관리자 범위에서 실행(회전해도 이어짐), 진행 중이면 무시
                                                inAppApkUpdater.startDownload(
                                                    downloadUrl,
                                                    expectedSha256,
                                                    update.latestVersionCode,
                                                )
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = FreshKitchenColors.Primary,
                                                contentColor = FreshKitchenColors.SurfaceWhite,
                                            ),
                                        ) {
                                            Text("바로 업데이트")
                                        }
                                    }
                                }
                            }
                        },
                        dismissButton = when {
                            isDownloading -> null
                            !update.isForceUpdate -> {
                                {
                                    TextButton(
                                        onClick = {
                                            inAppApkUpdater.reset()
                                            vm.dismissAppUpdate()
                                        },
                                    ) {
                                        Text("나중에", color = FreshKitchenColors.TextMuted)
                                    }
                                }
                            }
                            else -> null
                        },
                    )
                }

                val isServerConnected = serverConnectionState is ServerConnectionState.Connected
                val isOnboarding = token.isNullOrBlank() || householdId == null
                // Phase 84: `저장된 목록 보기`로 들어오면 연결되지 않아도 메인 화면(저장된 목록, 상단 배너로 안내)
                val isSavedListMode = offlineEntry && !isServerConnected && !isOnboarding
                val rootStage = when {
                    isSavedListMode -> 2
                    !isServerConnected -> 0
                    isOnboarding -> 1
                    else -> 2
                }
                // Phase 149: `못 먹는 재료` 하위 화면 열림(회전·프로세스 종료 뒤에도 유지)과 가구 못 먹는 재료
                var showAvoidIngredients by rememberSaveable { mutableStateOf(false) }
                val avoidIngredientsState by vm.avoidIngredients.collectAsStateWithLifecycle()
                val avoidIngredientCount = avoidIngredientsState.savedFor(householdId)?.avoidIngredients?.size
                LaunchedEffect(householdId, selectedTab, rootStage) {
                    if (rootStage == 2 && householdId != null && (selectedTab == TAB_MENU || selectedTab == TAB_ALL)) {
                        vm.loadAvoidIngredients()
                    }
                }
                LaunchedEffect(rootStage) {
                    if (rootStage != 2) showAvoidIngredients = false
                }
                // Phase 156: `가족 구성원` 하위 화면 — 연 가구 id 를 저장해 가구가 바뀌면(나가기·전환) 닫는다
                var membersScreenFor by rememberSaveable { mutableStateOf<Long?>(null) }
                var inviteSheetRequested by rememberSaveable { mutableStateOf(false) }
                val householdMembersState by vm.householdMembers.collectAsStateWithLifecycle()
                val passwordChangeState by vm.passwordChange.collectAsStateWithLifecycle()
                LaunchedEffect(rootStage, householdId, membersScreenFor) {
                    if (membersScreenFor != null && (rootStage != 2 || membersScreenFor != householdId)) {
                        membersScreenFor = null
                    }
                }
                // 이 화면에서 고른 오늘 메뉴 추천 칩(가구별, 탭을 옮겨도 유지)
                var selectedMenuRecommendationId by remember(householdId) { mutableStateOf<Long?>(null) }
                var hasRequestedNotificationPermission by rememberSaveable { mutableStateOf(false) }
                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    // 거부되어도 앱 내 임박 품목 대시보드로 확인 가능, `전체` 탭 알림 설정에서 다시 안내(Phase 52)
                    // Phase 88: 결과를 기록해 창을 그냥 닫은 첫 거절은 `권한 허용`으로 한 번 더 묻게 한다(자동으로 설정을 열지는 않음)
                    NotificationPermissions.recordRequestResult(this@MainActivity, this@MainActivity, granted)
                }

                LaunchedEffect(isServerConnected, isOnboarding, notificationSettings.enabled) {
                    if (
                        isServerConnected &&
                        !isOnboarding &&
                        notificationSettings.enabled &&
                        !hasRequestedNotificationPermission &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ) {
                        val granted = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) == PackageManager.PERMISSION_GRANTED
                        hasRequestedNotificationPermission = true
                        if (!granted) {
                            // Phase 52·88: 결과를 기록해 연달아 거부되면 알림 설정에서 `설정 열기`로 안내
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
                Crossfade(
                    targetState = rootStage,
                    animationSpec = tween(
                        durationMillis = FreshKitchenMotion.StandardMs,
                        easing = FreshKitchenMotion.EnterEasing,
                    ),
                    label = "root_screen_transition",
                ) { stage ->
                    if (stage == 0) {
                        Scaffold(
                            containerColor = FreshKitchenColors.SurfaceWhite,
                            // Phase 253: 키보드가 올라와 있어도 알림이 그 위에 보이게 한다. 하단 바가 없는 화면은
                            // Scaffold 가 알림을 탐색 표시줄만큼 이미 올리므로 그만큼은 소비하고 나머지만 더한다
                            snackbarHost = {
                                SnackbarHost(
                                    snackbarHostState,
                                    Modifier.consumeWindowInsets(WindowInsets.navigationBars).imePadding(),
                                ) { AppSnackbar(it) }
                            },
                        ) { innerPadding ->
                            LaunchConnectionGateScreen(
                                // Phase 240: 시스템 바 여백은 Scaffold 가 준 값 하나만 쓴다(화면 안에서 따로 더하지 않는다)
                                contentPadding = innerPadding,
                                state = serverConnectionState,
                                diagnosticLogs = diagnosticLogs,
                                onRetry = vm::checkServerConnectionOnLaunch,
                                onClearLogs = vm::clearDiagnosticLogs,
                                onCopiedLogMessage = vm::showMessage,
                                canOpenSavedList = OfflineEntryPolicy.canEnter(
                                    state = serverConnectionState,
                                    hasToken = !token.isNullOrBlank(),
                                    householdId = householdId,
                                ),
                                onOpenSavedList = vm::enterSavedListMode,
                            )
                        }
                    } else if (stage == 1) {
                        Scaffold(
                            containerColor = FreshKitchenColors.CanvasBackground,
                            // Phase 253: 위와 같다(로그인·가입 입력 중 오류 알림이 키보드에 가려지지 않게)
                            snackbarHost = {
                                SnackbarHost(
                                    snackbarHostState,
                                    Modifier.consumeWindowInsets(WindowInsets.navigationBars).imePadding(),
                                ) { AppSnackbar(it) }
                            },
                        ) { padding ->
                            Box(Modifier.padding(padding)) {
                                AuthOnboardingScreen(
                                    isLoggedIn = !token.isNullOrBlank(),
                                    isLoggingIn = isLoginLoading,
                                    onLogin = vm::login,
                                    onRegister = vm::register,
                                    onDevLogin = vm::devLogin,
                                    onCreateHousehold = vm::createHousehold,
                                    onJoinHousehold = vm::joinHousehold,
                                    isSettingUpHousehold = isSettingUpHousehold,
                                    isCheckingHousehold = householdRecheck is HouseholdRecheckState.Checking,
                                    householdCheckError = (householdRecheck as? HouseholdRecheckState.Failed)?.message,
                                    onRetryHouseholdCheck = vm::retryHouseholdCheck,
                                    onLogout = vm::logout,
                                    isLoggingOut = isLoggingOut,
                                )
                            }
                            // Phase 84: 가구 선택 단계에서 로그아웃할 때도 보내지 못한 장보기 체크가 있으면 확인한다
                            logoutUnsentPurchaseCount?.let { count ->
                                AlertDialog(
                                    onDismissRequest = vm::cancelLogoutWithPending,
                                    containerColor = FreshKitchenColors.SurfaceWhite,
                                    title = { Text("보내지 못한 구매 체크가 있어요", fontWeight = FontWeight.Bold) },
                                    text = {
                                        Text(
                                            "장보기 구매 체크 ${count}개를 아직 서버에 보내지 못했어요. 로그아웃하면 사라져요.",
                                            color = FreshKitchenColors.TextSecondary,
                                        )
                                    },
                                    confirmButton = {
                                        TextButton(onClick = { vm.confirmLogoutDiscardingPending() }) {
                                            Text("로그아웃", color = FreshKitchenColors.ExpiredText)
                                        }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = vm::cancelLogoutWithPending) {
                                            Text("취소", color = FreshKitchenColors.TextMuted)
                                        }
                                    },
                                )
                            }
                        }
                    } else {
                        Box(Modifier.fillMaxSize()) {
                        // Phase 253: 키보드가 올라와 있어도 알림이 그 위에 보이게 한다. Scaffold 가 알림을 하단 바
                        // 높이만큼 이미 올리므로(창은 키보드에 맞춰 줄지 않고 하단 바는 키보드 뒤에 그대로 있다)
                        // 그 높이는 소비하고 키보드의 나머지 높이만 더한다 — 두 번 올라가지 않는다
                        var bottomBarHeightPx by remember { mutableIntStateOf(0) }
                        val snackbarDensity = LocalDensity.current
                        Scaffold(
                            containerColor = FreshKitchenColors.CanvasBackground,
                            snackbarHost = {
                                SnackbarHost(
                                    snackbarHostState,
                                    Modifier
                                        .consumeWindowInsets(
                                            PaddingValues(bottom = with(snackbarDensity) { bottomBarHeightPx.toDp() }),
                                        )
                                        .imePadding(),
                                ) { AppSnackbar(it) }
                            },
                            bottomBar = {
                                Column(Modifier.onSizeChanged { bottomBarHeightPx = it.height }) {
                                    HorizontalDivider(thickness = 0.5.dp, color = FreshKitchenColors.BorderSubtle)
                                    NavigationBar(
                                        containerColor = FreshKitchenColors.SurfaceWhite,
                                        tonalElevation = 0.dp,
                                    ) {
                                        val itemColors = NavigationBarItemDefaults.colors(
                                            indicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                            selectedIconColor = FreshKitchenColors.TextPrimary,
                                            selectedTextColor = FreshKitchenColors.TextPrimary,
                                            unselectedIconColor = FreshKitchenColors.TextMuted,
                                            unselectedTextColor = FreshKitchenColors.TextMuted,
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == TAB_FRIDGE,
                                            onClick = { selectedTab = TAB_FRIDGE },
                                            icon = {
                                                Icon(
                                                    imageVector = if (selectedTab == TAB_FRIDGE) {
                                                        Icons.Rounded.Kitchen
                                                    } else {
                                                        Icons.Outlined.Kitchen
                                                    },
                                                    contentDescription = "냉장고",
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = "냉장고",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    // Phase 130: 큰 글꼴에서 줄바꿈 대신 한 줄 말줄임
                                                    maxLines = Phase130A11y.NAV_LABEL_MAX_LINES,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontWeight = if (selectedTab == TAB_FRIDGE) FontWeight.Bold else FontWeight.Medium,
                                                )
                                            },
                                            colors = itemColors,
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == TAB_SHOPPING,
                                            onClick = { selectedTab = TAB_SHOPPING },
                                            // Phase 130: 알림 점은 색뿐이라 상태 설명으로도 알린다
                                            modifier = Modifier.semantics {
                                                BottomNavDotState.shopping(hasPendingShopping)?.let { stateDescription = it }
                                            },
                                            icon = {
                                                Box {
                                                    Icon(
                                                        imageVector = if (selectedTab == TAB_SHOPPING) {
                                                            Icons.Rounded.ShoppingCart
                                                        } else {
                                                            Icons.Outlined.ShoppingCart
                                                        },
                                                        contentDescription = "장보기",
                                                    )
                                                    if (hasPendingShopping) {
                                                        Box(
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .offset(x = 3.dp, y = (-2).dp)
                                                                .size(6.dp)
                                                                .clip(CircleShape)
                                                                .background(FreshKitchenColors.Primary),
                                                        )
                                                    }
                                                }
                                            },
                                            label = {
                                                Text(
                                                    text = "장보기",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    // Phase 130: 큰 글꼴에서 줄바꿈 대신 한 줄 말줄임
                                                    maxLines = Phase130A11y.NAV_LABEL_MAX_LINES,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontWeight = if (selectedTab == TAB_SHOPPING) FontWeight.Bold else FontWeight.Medium,
                                                )
                                            },
                                            colors = itemColors,
                                        )
                                        // Phase 30: 품목 등록 탭 (가운데)
                                        NavigationBarItem(
                                            selected = selectedTab == TAB_ADD,
                                            onClick = { selectedTab = TAB_ADD },
                                            icon = {
                                                Icon(
                                                    imageVector = if (selectedTab == TAB_ADD) {
                                                        Icons.Rounded.AddCircle
                                                    } else {
                                                        Icons.Outlined.AddCircleOutline
                                                    },
                                                    contentDescription = "등록",
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = "등록",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    // Phase 130: 큰 글꼴에서 줄바꿈 대신 한 줄 말줄임
                                                    maxLines = Phase130A11y.NAV_LABEL_MAX_LINES,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontWeight = if (selectedTab == TAB_ADD) FontWeight.Bold else FontWeight.Medium,
                                                )
                                            },
                                            colors = itemColors,
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == TAB_MENU,
                                            onClick = { selectedTab = TAB_MENU },
                                            icon = {
                                                Icon(
                                                    imageVector = if (selectedTab == TAB_MENU) {
                                                        Icons.Rounded.RestaurantMenu
                                                    } else {
                                                        Icons.Outlined.RestaurantMenu
                                                    },
                                                    contentDescription = "오늘 메뉴",
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = "오늘 메뉴",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    // Phase 130: 큰 글꼴에서 줄바꿈 대신 한 줄 말줄임
                                                    maxLines = Phase130A11y.NAV_LABEL_MAX_LINES,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontWeight = if (selectedTab == TAB_MENU) FontWeight.Bold else FontWeight.Medium,
                                                )
                                            },
                                            colors = itemColors,
                                        )
                                        NavigationBarItem(
                                            selected = selectedTab == TAB_ALL,
                                            onClick = { selectedTab = TAB_ALL },
                                            // Phase 130: 알림 점은 색뿐이라 상태 설명으로도 알린다
                                            modifier = Modifier.semantics {
                                                BottomNavDotState.allTab(hasUrgentAlerts)?.let { stateDescription = it }
                                            },
                                            icon = {
                                                Box {
                                                    Icon(
                                                        imageVector = if (selectedTab == TAB_ALL) {
                                                            Icons.Rounded.Menu
                                                        } else {
                                                            Icons.Outlined.Menu
                                                        },
                                                        contentDescription = "전체",
                                                    )
                                                    if (hasUrgentAlerts) {
                                                        Box(
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .offset(x = 3.dp, y = (-2).dp)
                                                                .size(6.dp)
                                                                .clip(CircleShape)
                                                                .background(FreshKitchenColors.ExpiredText),
                                                        )
                                                    }
                                                }
                                            },
                                            label = {
                                                Text(
                                                    text = "전체",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    // Phase 130: 큰 글꼴에서 줄바꿈 대신 한 줄 말줄임
                                                    maxLines = Phase130A11y.NAV_LABEL_MAX_LINES,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontWeight = if (selectedTab == TAB_ALL) FontWeight.Bold else FontWeight.Medium,
                                                )
                                            },
                                            colors = itemColors,
                                        )
                                    }
                                }
                            },
                        ) { padding ->
                            val currentHousehold = households.find { it.id == householdId }
                            val loadedItemIds = remember(householdId, activeItemsSnapshot) {
                                RestoredSheetTarget.loadedIdsFor(
                                    householdId,
                                    activeItemsSnapshot?.householdId,
                                    activeItemsSnapshot?.items.orEmpty(),
                                ) { it.id }
                            }
                            val loadedShoppingIds = remember(householdId, shoppingItemsSnapshot) {
                                RestoredSheetTarget.loadedIdsFor(
                                    householdId,
                                    shoppingItemsSnapshot?.householdId,
                                    shoppingItemsSnapshot?.items.orEmpty(),
                                ) { it.id }
                            }
                            // Phase 30: 하단 바 여백을 소비 처리해 등록 페이지의 imePadding 이 중복 적용되지 않게 한다
                            Column(Modifier.padding(padding).consumeWindowInsets(padding)) {
                            // Phase 84: 저장된 목록 보기 중에는 연결 상태(점검 안내 포함)를 상단 배너로 알린다
                            val connectionBanner = if (isSavedListMode) {
                                OfflineEntryPolicy.bannerText(serverConnectionState)
                            } else {
                                null
                            }
                            if (connectionBanner != null) {
                                ConnectionStatusBanner(
                                    text = connectionBanner,
                                    retryEnabled = serverConnectionState is ServerConnectionState.Failed,
                                    onRetry = vm::checkServerConnectionOnLaunch,
                                )
                            } else if (OfflineWriteGuard.showBanner(isOnline, isSavedListMode, !token.isNullOrBlank())) {
                                // Phase 138: 평소 사용 중 신호가 끊기면 얇은 띠로 알린다(쓰기는 바로 오프라인 안내)
                                ConnectionStatusBanner(
                                    text = OfflineWriteGuard.BANNER_TEXT,
                                    retryEnabled = false,
                                    onRetry = {},
                                    showRetry = false,
                                )
                            }
                            // Phase 94: 탭별 저장 상태를 따로 보관해 다른 탭에 다녀와도(회전·프로세스 종료 포함)
                            // 각 탭의 `rememberSaveable` 입력(메뉴 추천 조건 등)이 유지되게 한다
                            val tabStateHolder = rememberSaveableStateHolder()
                            Box(Modifier.weight(1f)) {
                                AnimatedContent(
                                    targetState = selectedTab,
                                    transitionSpec = {
                                        val direction = if (targetState > initialState) 1 else -1
                                        (fadeIn(
                                            animationSpec = tween(
                                                durationMillis = FreshKitchenMotion.StandardMs,
                                                easing = FreshKitchenMotion.EnterEasing,
                                            ),
                                        ) + slideInHorizontally(
                                            animationSpec = tween(
                                                durationMillis = FreshKitchenMotion.StandardMs,
                                                easing = FreshKitchenMotion.EnterEasing,
                                            ),
                                            initialOffsetX = { fullWidth -> direction * (fullWidth / 16) },
                                        )) togetherWith (fadeOut(
                                            animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
                                        ) + slideOutHorizontally(
                                            animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
                                            targetOffsetX = { fullWidth -> -direction * (fullWidth / 16) },
                                        ))
                                    },
                                    label = "bottom_tab_transition",
                                ) { tab ->
                                    tabStateHolder.SaveableStateProvider(tab) {
                                    when (tab) {
                                        TAB_FRIDGE -> InventoryScreen(
                                            households = households,
                                            currentHouseholdId = householdId,
                                            categories = categories,
                                            locationsTree = locationsTree,
                                            flatLocations = flatLocations,
                                            items = activeItems,
                                            loadedItemIds = loadedItemIds,
                                            // Phase 253: 읽기 전에는 `비어 있어요` 대신 `불러오는 중`
                                            isInitialLoading = InitialListLoading.isLoading(householdId, loadedItemIds),
                                            expiringOnlyInitial = openExpiringRequest > 0,
                                            expiringOpenRequest = openExpiringRequest,
                                            isRefreshing = isRefreshing,
                                            syncError = syncError,
                                            onRefresh = vm::refreshFromUser,
                                            onSwitchHousehold = vm::switchHousehold,
                                            onUpdateHouseholdName = vm::updateHouseholdName,
                                            onCreateLocation = { parentId, name, storageType, icon ->
                                                vm.createLocation(parentId, name, storageType, icon)
                                            },
                                            onUpdateLocation = { locId, parentId, changeParent, name, storageType, icon ->
                                                vm.updateLocation(locId, parentId, changeParent, name, storageType, icon)
                                            },
                                            saveState = saveState,
                                            onSwapLocationOrder = vm::swapLocationOrder,
                                            onDeleteLocation = vm::deleteLocation,
                                            isReorderingLocations = isReordering,
                                            onOpenAddItem = { locationId ->
                                                vm.addItemDraft.defaultLocationId = locationId
                                                selectedTab = TAB_ADD
                                            },
                                            onUpdateItem = vm::updateItem,
                                            onAdjustQuantity = vm::adjustQuantity,
                                            onMoveItem = vm::moveItem,
                                            onConsumeItem = { id, amount, remainingQuantity, note ->
                                                vm.consumeItem(id, amount, remainingQuantity, note)
                                            },
                                            onDiscardItem = vm::discardItem,
                                            onAddItemToShopping = { vm.addFoodItemToShopping(it) },
                                            itemHistory = itemHistory,
                                            onLoadItemHistory = vm::loadItemHistory,
                                            onClearItemHistory = vm::clearItemHistory,
                                            addToShoppingNote = addToShoppingNote,
                                            onDeleteItem = vm::deleteItem,
                                            lotCallbacks = remember(vm, inFlightLotActions, saveState) {
                                                ItemLotCallbacks(
                                                    onConsumeLot = { itemId, lotId, remaining, note ->
                                                        vm.consumeItemLot(itemId, lotId, remaining, note)
                                                    },
                                                    onOpenLot = { itemId, lotId, input -> vm.openItemLot(itemId, lotId, input) },
                                                    onUpdateLot = { itemId, lotId, input -> vm.updateItemLot(itemId, lotId, input) },
                                                    onDiscardLot = { itemId, lotId -> vm.discardItemLot(itemId, lotId) },
                                                    onAddLot = { itemId, input -> vm.addItemLot(itemId, input) },
                                                    busyLots = inFlightLotActions,
                                                    saveState = saveState,
                                                )
                                            },
                                            onOpenProfile = { selectedTab = TAB_ALL },
                                        )
                                        TAB_SHOPPING -> ShoppingListScreen(
                                            recentlyConsumed = recentlyConsumed
                                                ?.takeIf { it.first == householdId }?.second.orEmpty(),
                                            onLoadBuyAgain = vm::loadRecentlyConsumed,
                                            onBuyAgain = { vm.addBuyAgainToShopping(it) },
                                            // Phase 231: 여러 이름 추가 중 가구가 바뀌면 멈추도록 넘긴다
                                            householdId = householdId,
                                            householdName = currentHousehold?.name ?: "우리집",
                                            items = shoppingItems,
                                            loadedItemIds = loadedShoppingIds,
                                            // Phase 253: 읽기 전에는 `비어 있어요` 대신 `불러오는 중`
                                            isInitialLoading = InitialListLoading.isLoading(householdId, loadedShoppingIds),
                                            categories = categories,
                                            flatLocations = flatLocations,
                                            isRefreshing = isShoppingRefreshing,
                                            onRefresh = vm::refreshShoppingItems,
                                            onTogglePurchased = vm::toggleShoppingItemPurchased,
                                            onCreateItem = { name, category, quantity, unit, memo, saveKey ->
                                                vm.createShoppingItem(name, category, quantity, unit, memo, saveKey)
                                            },
                                            onUpdateItem = { itemId, initial, edited ->
                                                vm.updateShoppingItem(itemId, initial, edited)
                                            },
                                            saveState = saveState,
                                            onDeleteItem = vm::deleteShoppingItem,
                                            onClearPurchased = vm::clearPurchasedShoppingItems,
                                            onMoveToInventory = vm::moveShoppingItemsToInventory,
                                            activeItems = activeItems,
                                            isMovingToInventory = isMovingToInventory,
                                            registrationRecords = registrationRecords,
                                        )
                                        TAB_ADD -> AddItemScreen(
                                            householdName = currentHousehold?.name ?: "우리집 냉장고",
                                            draft = vm.addItemDraft,
                                            categories = categories,
                                            flatLocations = flatLocations,
                                            onSubmit = { req, photos -> vm.createItem(req, photos) },
                                            onGoToInventory = { selectedTab = TAB_FRIDGE },
                                            activeItems = activeItems,
                                            onMergeIntoItem = { target, lots -> vm.mergeDraftIntoItem(target, lots) },
                                            onPhotoPicked = vm::compressDraftPhoto,
                                            onAiSharePhotoPicked = vm::shareDraftPhotoToAi,
                                            onRegisterTogether = vm::registerImportsTogether,
                                            frequentItems = frequentItems,
                                        )
                                        TAB_MENU -> TodayMenuScreen(
                                            household = currentHousehold,
                                            activeItemCount = activeItems.size,
                                            activeItems = activeItems,
                                            categories = categories,
                                            recommendations = menuRecommendations,
                                            isGenerating = isGeneratingMenu,
                                            aiMenuStatus = aiMenuStatus,
                                            menuGenerationStage = menuGenerationStage,
                                            lastMenuError = lastMenuError,
                                            menuGenerationStartedAtMs = menuGenerationStartedAtMs,
                                            latestCompletedRecommendationId = latestCompletedMenuRecommendationId,
                                            aiUsage = aiUsage,
                                            isAiUsageLoading = isAiUsageLoading,
                                            freeQuotaNotice = freeQuotaNotice,
                                            providerPreference = aiProviderPreference,
                                            onProviderPreferenceChange = vm::setProviderPreference,
                                            onRefreshAiUsage = vm::refreshAiUsage,
                                            onDismissFreeQuotaNotice = vm::clearFreeQuotaNotice,
                                            onRefresh = vm::refreshMenuRecommendations,
                                            onDismissError = vm::clearLastMenuError,
                                            onCopiedMessage = vm::showMessage,
                                            onGenerate = vm::generateMenuRecommendation,
                                            onAddMissingToShopping = vm::addMissingIngredientsToShopping,
                                            isAddingMissing = isAddingMissing,
                                            onLatestCompletedConsumed = vm::consumeLatestCompletedMenuRecommendation,
                                            initialSelectedRecommendationId = selectedMenuRecommendationId,
                                            onSelectedRecommendationChange = { selectedMenuRecommendationId = it },
                                            hasPendingRecommendation = hasPendingMenuRecommendation,
                                            savedConditions = savedMenuConditions,
                                            onSaveConditions = vm::saveMenuConditions,
                                            onGoToAddItem = { selectedTab = TAB_ADD },
                                            onApplyCookedUsage = { ref, actions ->
                                                vm.applyCookedUsage(
                                                    actions = actions,
                                                    cookedMenu = ref.takeIf { it.menuIndex >= 0 },
                                                )
                                            },
                                            isApplyingCookedUsage = isApplyingCookedUsage,
                                            onRecordCookedOnly = { ref -> vm.recordCookedOnly(ref) },
                                            menuFeedback = menuFeedback,
                                            onRateMenu = { ref, current, tapped -> vm.rateMenu(ref, current, tapped) },
                                            menuReplaceState = menuReplaceState, // Phase 270
                                            onReplaceMenu = { ref -> vm.replaceMenu(ref) },
                                            catalogPickState = catalogPickState,
                                            onLoadMenuCandidates = vm::loadMenuCandidates,
                                            onToggleMenuCandidate = vm::toggleMenuCandidate,
                                            onCreateMenuFromCandidates = vm::createMenuFromCandidates,
                                            catalogCreatedRecommendationId = catalogCreatedMenuRecommendationId,
                                            onCatalogCreatedConsumed = vm::consumeCatalogCreatedMenuRecommendation,
                                            avoidIngredientCount = avoidIngredientCount,
                                            onOpenAvoidIngredients = { showAvoidIngredients = true },
                                            regenerateRequest = menuRegenerateRequest,
                                            onRegenerateRequestConsumed = { handled ->
                                                if (menuRegenerateRequest == handled) menuRegenerateRequest = 0L
                                            },
                                        )
                                        else -> FamilyAndSettingsScreen(
                                            nickname = nickname,
                                            householdName = currentHousehold?.name ?: "행복한 우리집 냉장고",
                                            householdRole = currentHousehold?.role,
                                            memberCount = memberCount,
                                            monthlyStats = monthlyStats,
                                            householdId = householdId,
                                            pastMonthStats = pastMonthStats,
                                            onLoadPastMonthStats = vm::loadPastMonthStats,
                                            inviteCode = inviteCode,
                                            activities = activities,
                                            activityHistory = activityHistory,
                                            canLoadMoreActivities = ActivityHistory.canLoadMore(activityHistory.size, activityHasMore),
                                            isLoadingMoreActivities = isLoadingMoreActivities,
                                            onLoadMoreActivities = vm::loadMoreActivities,
                                            activityLoadMoreError = activityLoadMoreError,
                                            categories = categories,
                                            flatLocations = flatLocations,
                                            activeItems = activeItems,
                                            diagnosticLogs = diagnosticLogs,
                                            isSendingDiagnosticReport = isSendingDiagnosticReport,
                                            featureRequests = featureRequests,
                                            isSubmittingFeatureRequest = isSubmittingFeatureRequest,
                                            deletingFeatureRequestIds = deletingFeatureRequestIds,
                                            notificationSettings = notificationSettings,
                                            onGenerateInvite = vm::generateInviteCode,
                                            isGeneratingInvite = isGeneratingInvite,
                                            onUpdateNotificationSettings = vm::updateNotificationSettings,
                                            onUpdateProfile = vm::updateProfile,
                                            onCreateCategory = { name, icon, colorHex ->
                                                vm.createCategory(name, icon, colorHex)
                                            },
                                            onUpdateCategory = { id, name, icon, colorHex ->
                                                vm.updateCategory(id, name, icon, colorHex)
                                            },
                                            onSwapCategoryOrder = vm::swapCategoryOrder,
                                            onDeleteCategory = vm::deleteCategory,
                                            onCreateLocation = { parentId, name, storageType, icon ->
                                                vm.createLocation(parentId, name, storageType, icon)
                                            },
                                            onUpdateLocation = { locId, parentId, changeParent, name, storageType, icon ->
                                                vm.updateLocation(locId, parentId, changeParent, name, storageType, icon)
                                            },
                                            saveState = saveState,
                                            onSwapLocationOrder = vm::swapLocationOrder,
                                            onDeleteLocation = vm::deleteLocation,
                                            isReorderingLocations = isReordering,
                                            onClearDiagnosticLogs = vm::clearDiagnosticLogs,
                                            onSendDiagnosticReport = vm::sendDiagnosticReport,
                                            onRefreshFeatureRequests = vm::refreshFeatureRequests,
                                            onSubmitFeatureRequest = vm::submitFeatureRequest,
                                            onDeleteFeatureRequest = vm::deleteFeatureRequest,
                                            onCopiedMessage = vm::showMessage,
                                            onLogout = vm::logout,
                                            logoutUnsentPurchaseCount = logoutUnsentPurchaseCount,
                                            isLoggingOut = isLoggingOut,
                                            onConfirmLogoutDiscardingPending = vm::confirmLogoutDiscardingPending,
                                            onCancelLogoutWithPending = vm::cancelLogoutWithPending,
                                            avoidIngredientCount = avoidIngredientCount,
                                            onOpenAvoidIngredients = { showAvoidIngredients = true },
                                            onOpenMembers = { membersScreenFor = householdId },
                                            // Phase 269: `AI 추천 방식`(조건 창에서 옮긴 AI 엔진 선택 — 저장 위치는 그대로)
                                            aiProviderPreference = aiProviderPreference,
                                            aiQuotas = aiUsage?.quotas?.takeIf { it.isNotEmpty() }
                                                ?: aiMenuStatus?.quotas.orEmpty(),
                                            onAiProviderPreferenceChange = vm::setProviderPreference,
                                            inviteSheetRequested = inviteSheetRequested,
                                            onInviteSheetRequestConsumed = { inviteSheetRequested = false },
                                            passwordChange = passwordChangeState,
                                            onOpenPasswordChange = vm::openPasswordChange,
                                            onPasswordDraftChange = { current, newPassword, confirm ->
                                                vm.updatePasswordDraft(current, newPassword, confirm)
                                            },
                                            onSubmitPasswordChange = vm::submitPasswordChange,
                                            onClosePasswordChange = vm::closePasswordChange,
                                            hiddenUndoActivityIds = hiddenUndoActivityIds,
                                            onUndoActivity = vm::undoFromActivity,
                                        )
                                    }
                                    }
                                }
                            }
                            }
                        }
                        // Phase 156: 설정 하위 화면 `가족 구성원`
                        if (membersScreenFor != null && membersScreenFor == householdId) {
                            HouseholdMembersScreen(
                                householdId = householdId,
                                householdName = households.find { it.id == householdId }?.name ?: "우리집",
                                state = householdMembersState,
                                onLoad = vm::loadHouseholdMembers,
                                onTransferOwner = vm::transferHouseholdOwner,
                                onRemove = vm::removeHouseholdMember,
                                onLeave = vm::leaveHousehold,
                                onClearError = vm::clearMemberActionError,
                                isJoiningOther = isSettingUpHousehold,
                                onJoinOther = vm::joinOtherHousehold,
                                onOpenInvite = {
                                    membersScreenFor = null
                                    inviteSheetRequested = true
                                },
                                onClose = {
                                    membersScreenFor = null
                                    vm.clearMemberActionError()
                                },
                            )
                        }
                        // Phase 149: 설정 하위 화면 `못 먹는 재료` — 탭 화면 위에 덮어 열어 탭의 입력 상태를 그대로 둔다
                        if (showAvoidIngredients) {
                            AvoidIngredientsScreen(
                                householdId = householdId,
                                state = avoidIngredientsState,
                                onLoad = { force -> vm.loadAvoidIngredients(force) },
                                onSave = vm::saveAvoidIngredients,
                                onClearError = vm::clearAvoidIngredientsError,
                                onClose = {
                                    showAvoidIngredients = false
                                    // 돌아오면 조건 창 한 줄이 최신 값이 되게 다시 받는다
                                    vm.loadAvoidIngredients(force = true)
                                },
                            )
                        }
                        }
                    }
                }
            }
            }
        }
    }
}

// Phase 30: 하단 내비게이션 탭 순서 (냉장고 · 장보기 · 등록 · 오늘 메뉴 · 전체)
private const val TAB_FRIDGE = 0
private const val TAB_SHOPPING = 1
private const val TAB_ADD = 2
private const val TAB_MENU = 3
private const val TAB_ALL = 4
