package com.fridge.manager.ui.main

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fridge.manager.BuildConfig
import com.fridge.manager.core.datastore.AiMenuPreferences
import com.fridge.manager.core.datastore.ItemRegistrationHistory
import com.fridge.manager.core.datastore.NotificationPreferences
import com.fridge.manager.core.datastore.NotificationSettings
import com.fridge.manager.core.datastore.SessionEvents
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.coroutines.runCatchingCancellable
import com.fridge.manager.core.diagnostics.DiagnosticErrorKind
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.core.diagnostics.DiagnosticLogStore
import com.fridge.manager.core.diagnostics.LaunchConnectionClassifier
import com.fridge.manager.core.diagnostics.ServerConnectionState
import com.fridge.manager.core.media.AiShareFiles
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.ImageCompressor
import com.fridge.manager.core.network.NetworkAvailabilityMonitor
import com.fridge.manager.core.network.NetworkErrorMessages
import com.fridge.manager.core.network.DiagnosticSummaries
import com.fridge.manager.core.network.ReconnectPendingWork
import com.fridge.manager.core.network.ReconnectSyncDecider
import com.fridge.manager.core.network.ReconnectSyncGate
import com.fridge.manager.core.media.RemoteImageCache
import com.fridge.manager.core.network.CreateDiagnosticReportRequest
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.core.network.CreateShoppingItemRequest
import com.fridge.manager.core.network.MenuRecommendationRequestDto
import com.fridge.manager.core.network.MissingIngredientShoppingEntryDto
import com.fridge.manager.core.network.MoveShoppingItemEntryDto
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.core.network.UpdateLocationRequest
import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.core.notification.ExpiryCheckWorker
import com.fridge.manager.core.notification.NotificationHelper
import com.fridge.manager.domain.notification.Phase100Policies
import com.fridge.manager.data.repository.AuthApiException
import com.fridge.manager.data.repository.FridgeRepository
import com.fridge.manager.data.repository.ServerUnavailableException
import com.fridge.manager.data.repository.PendingShoppingPurchasesException
import com.fridge.manager.domain.model.ActivityLogItem
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.FeatureRequestItem
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.domain.item.LotUpdateInput
import com.fridge.manager.domain.item.OpenLotInput
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuRating
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.menu.AiProviderPreference
import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.menu.MenuFailureKind
import com.fridge.manager.domain.menu.MenuPollRetry
import com.fridge.manager.domain.menu.PendingMenuRecommendation
import com.fridge.manager.domain.menu.MissingShoppingMessage
import com.fridge.manager.domain.menu.TodayMenuLogic
import com.fridge.manager.domain.model.AiUsageOverview
import com.fridge.manager.domain.model.FreeQuotaExhaustedNotice
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.MonthlyItemStats
import com.fridge.manager.data.repository.ShoppingPurchaseResult
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.domain.shopping.LogoutPendingDecision
import com.fridge.manager.domain.usecase.KstToday
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import com.fridge.manager.domain.item.ImportAttempt
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.YearMonth
import okhttp3.Cache
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repository: FridgeRepository,
    private val tokenStorage: TokenStorage,
    private val notificationPreferences: NotificationPreferences,
    private val diagnosticLogStore: DiagnosticLogStore,
    private val aiMenuPreferences: AiMenuPreferences,
    private val networkAvailabilityMonitor: NetworkAvailabilityMonitor,
    private val sessionEvents: SessionEvents,
    /** Phase 120: 사진 HTTP 디스크 캐시(로그아웃 때 비움) */
    private val mediaHttpCache: Cache,
    // Phase 94: 등록 탭 초안(AI 가져오기 대기열 포함)을 프로세스 종료 뒤에도 되살린다
    private val savedStateHandle: SavedStateHandle,
    // Phase 144: 가구별 품목 등록 기록(자주 등록한 품목 칩·냉장고에 넣기 지난번 장소)
    private val registrationHistory: ItemRegistrationHistory,
) : ViewModel() {

    /** Phase 53: D-day 기준 날짜(KST). 화면 복귀 시 [onAppStart] 로 갱신한다. */
    private val kstToday = KstToday()

    /** Phase 64: 세션 만료 정리와 로그인이 겹쳐 새 세션을 지우지 않게 직렬화한다. */
    private val sessionMutex = Mutex()

    /** Phase 72: 늦게 도착한 가구 A 결과를 가구 B 화면에 반영하지 않기 위한 확인. */
    private val householdCheck = CurrentHouseholdCheck { tokenStorage.getCurrentHouseholdId() }

    private suspend fun isCurrentHousehold(hhId: Long): Boolean = householdCheck.isCurrent(hhId)

    /** Phase 72: `새 우리집 만들기`·`참여하기` 진행 중(중복 실행 방지·버튼 비활성). */
    private val householdSetupFlag = InFlightFlag()
    val isSettingUpHousehold: StateFlow<Boolean> = householdSetupFlag.active

    /** Phase 72: `부족 재료 N개 장보기에 추가` 진행 중(중복 실행 방지·버튼 비활성). */
    private val addMissingFlag = InFlightFlag()
    val isAddingMissing: StateFlow<Boolean> = addMissingFlag.active

    /** Phase 82: `냉장고에 넣기` 응답 전 다시 눌러 두 번 보내지 않게 한다. */
    private val moveToInventoryFlag = InFlightFlag()
    val isMovingToInventory: StateFlow<Boolean> = moveToInventoryFlag.active

    /**
     * Phase 138: 기기 연결 상태(오프라인이면 상단 띠·쓰기 바로 안내). 처음 값은 온라인으로 보고(막지 않음)
     * 연결 감시가 첫 값을 내보내면 바뀐다.
     */
    val isOnline: StateFlow<Boolean> = networkAvailabilityMonitor.isOnline
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** Phase 138: 품목 동작(소비·폐기·이동, 장보기·카테고리·장소 삭제) 진행 중 이름. 같은 이름은 다시 시작하지 않는다. */
    private val itemActionsInFlight = InFlightKeys()

    /** Phase 138: 수량 −/+ 진행 표시(연타는 Phase 79 순서 실행기가 차례로 보냄). */
    private val quantityInFlight = InFlightCounts()

    /** Phase 138: 화면이 버튼을 막거나 진행 표시를 보이는 데 쓰는 이름들([ItemActionKeys]). */
    val inFlightItemActions: StateFlow<Set<String>> = combine(
        itemActionsInFlight.keys,
        quantityInFlight.keys,
    ) { exclusive, counted -> exclusive + counted }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Phase 138: 연결 오류로 실패한 품목 동작의 `다시 시도` 스낵바. */
    private val _retryPrompt = MutableStateFlow<RetryPrompt?>(null)
    val retryPrompt: StateFlow<RetryPrompt?> = _retryPrompt.asStateFlow()
    private var retryPromptSeq = 0L

    fun clearRetryPrompt(id: Long) {
        _retryPrompt.update { if (it?.id == id) null else it }
    }

    /** Phase 269: 동작이 붙은 메뉴 알림(`다시 추천받기`·`좋아요`). */
    private val _menuFollowUpPrompt = MutableStateFlow<MenuFollowUpPrompt?>(null)
    val menuFollowUpPrompt: StateFlow<MenuFollowUpPrompt?> = _menuFollowUpPrompt.asStateFlow()
    private var menuFollowUpSeq = 0L

    fun clearMenuFollowUpPrompt(id: Long) {
        _menuFollowUpPrompt.update { if (it?.id == id) null else it }
    }

    /** Phase 269: 화면에 보이는 그 메뉴의 평가(이번 실행에서 바꾼 값이 먼저, 없으면 서버 값). */
    private fun currentMenuRating(ref: CookedMenuRef): MenuRating? {
        val server = _menuRecommendations.value.firstOrNull { it.id == ref.recommendationId }
            ?.menus?.getOrNull(ref.menuIndex)?.feedback
        return MenuFeedbackPolicy.effective(server, _menuFeedback.value[ref])
    }

    /** Phase 269: 요리 기록 뒤 알림 — 아직 좋아요가 아닌 메뉴면 [askMessage] + `좋아요`, 아니면 [plainMessage] 만. */
    private fun showCookedMessage(
        ref: CookedMenuRef?,
        plainMessage: String,
        askMessage: String,
        // Phase 272: 기록한 메뉴 제목 — `좋아요`를 누를 때 `expected_title` 로 보낸다
        title: String? = null,
    ) {
        if (ref != null && MenuFollowUpPrompt.shouldAskTaste(ref, currentMenuRating(ref))) {
            _menuFollowUpPrompt.value =
                MenuFollowUpPrompt.afterCooked(++menuFollowUpSeq, ref, title ?: heldMenuTitle(ref)).copy(message = askMessage)
        } else {
            _message.value = plainMessage
        }
    }

    /** Phase 272: 화면(지금 들고 있는 목록)에 보이는 그 자리의 메뉴 제목 — `expected_title` 로 보낸다. */
    private fun heldMenuTitle(ref: CookedMenuRef): String? = MenuChanged.titleOf(_menuRecommendations.value, ref)

    /** Phase 272: 그 자리의 메뉴가 바뀌었다 — 화면 평가 값·알림을 버린다. */
    private fun dropLocalMenuSlotState(ref: CookedMenuRef) {
        if (menuFeedbackQueue.forget(ref)) _menuFeedback.value = menuFeedbackQueue.snapshot()
        _menuFollowUpPrompt.update { MenuChanged.promptAfterSlotChanged(it, ref) }
    }

    /**
     * Phase 272: 서버가 `409 MENU_CHANGED`(화면에서 본 메뉴가 그 자리에 없음)로 거절했다. 그 자리의 화면 값(평가 표시·
     * 진행 표시·알림)을 버리고, 서버 문구를 보이고, 목록을 새로 받는다.
     */
    private fun onMenuChanged(ref: CookedMenuRef, err: Throwable) {
        dropLocalMenuSlotState(ref)
        _menuReplaceState.update { it.copy(inFlight = it.inFlight - ref) }
        _message.value = readableError(err, MenuChanged.MESSAGE)
        refreshMenuRecommendations()
    }

    /** Phase 138: 창에서 여는 생성 요청의 중복 방지 키(저장 이름별, 성공하면 지움). */
    private val submissionKeys = SubmissionKeyStore()

    val diagnosticLogs: StateFlow<List<DiagnosticEvent>> = diagnosticLogStore.events

    val isLoggedIn: StateFlow<String?> = tokenStorage.accessTokenFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val currentHouseholdId: StateFlow<Long?> = tokenStorage.currentHouseholdIdFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val nickname: StateFlow<String?> = tokenStorage.nicknameFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val notificationSettings: StateFlow<NotificationSettings> = notificationPreferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NotificationSettings())

    val locationTree: StateFlow<List<StorageLocationNode>> = currentHouseholdId
        .filterNotNull()
        .flatMapLatest { repository.observeLocationTree(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val flatLocations: StateFlow<List<StorageLocationNode>> = currentHouseholdId
        .filterNotNull()
        .flatMapLatest { repository.observeFlatLocations(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // Phase 98: 로컬 DB에서 실제로 읽은 목록과 그 가구 번호. `null` 이면 아직 읽기 전(복원 직후 자리표시).
    val activeItemsSnapshot: StateFlow<HouseholdListSnapshot<FoodItem>?> = combine(
        currentHouseholdId.filterNotNull(),
        notificationSettings.map { it.alertDays }.distinctUntilChanged(),
        kstToday.today,
    ) { householdId, alertDays, today -> Triple(householdId, alertDays, today) }
        .flatMapLatest { (householdId, alertDays, today) ->
            repository.observeActiveItems(householdId, alertDays, today)
                .map { HouseholdListSnapshot(householdId, it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val activeItems: StateFlow<List<FoodItem>> = activeItemsSnapshot
        .map { it?.items.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val categories: StateFlow<List<HouseholdCategory>> = currentHouseholdId
        .filterNotNull()
        .flatMapLatest { repository.observeCategories(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // Phase 98: 장보기 목록도 실제로 읽은 가구 번호와 함께 둔다(복원된 편집 대상 정리용).
    val shoppingItemsSnapshot: StateFlow<HouseholdListSnapshot<ShoppingItem>?> = currentHouseholdId
        .filterNotNull()
        .flatMapLatest { householdId ->
            repository.observeShoppingItems(householdId).map { HouseholdListSnapshot(householdId, it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val shoppingItems: StateFlow<List<ShoppingItem>> = shoppingItemsSnapshot
        .map { it?.items.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Phase 144: 이 가구의 등록 기록 + 기록에 없는 이름의 사용 중 품목(마지막 수정 시각으로 한 번 등록한 것으로 봄).
     */
    val registrationRecords: StateFlow<List<RegistrationRecord>> = combine(
        currentHouseholdId.filterNotNull().flatMapLatest { registrationHistory.observe(it) },
        activeItems,
    ) { history, active -> FrequentItemRanking.withActiveItems(history, active) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Phase 144: 등록 탭 `자주 등록한 품목` 칩(최근 90일 횟수 → 최근 순, 최대 8개). */
    val frequentItems: StateFlow<List<FrequentItem>> = registrationRecords
        .map { FrequentItemRanking.rank(it, System.currentTimeMillis()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Phase 144: `이 메뉴로 요리했어요` 사용 처리 진행 중(두 번 보내지 않게, 버튼 비활성). */
    private val cookedUsageFlag = InFlightFlag()
    val isApplyingCookedUsage: StateFlow<Boolean> = cookedUsageFlag.active

    /**
     * Phase 147: 앞선 사용 처리에서 연결 오류가 났고 뒤이은 목록 동기화도 실패했으면 `true` — 다음 처리 전에 반드시 목록을 받는다.
     */
    @Volatile
    private var cookedUsageUnsynced = false

    /** Phase 149: 가구 못 먹는 재료(설정 화면·추천 조건 창 한 줄). 지금 가구 값만 들고 있다. */
    private val _avoidIngredients = MutableStateFlow(AvoidIngredientsState())
    val avoidIngredients: StateFlow<AvoidIngredientsState> = _avoidIngredients.asStateFlow()
    private var avoidLoadJob: Job? = null

    /**
     * Phase 147: 쓰기 시작 시점의 세션 세대를 받아 두고, 그사이 로그아웃으로 기록을 지웠으면(세대가 바뀜) 쓰지 않는다.
     */
    private fun recordRegistrations(householdId: Long, records: List<RegistrationRecord>) {
        if (records.isEmpty()) return
        val generation = registrationHistory.currentGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            runCatchingCancellable { registrationHistory.append(householdId, records, generation) }
        }
    }

    private val _households = MutableStateFlow<List<HouseholdInfo>>(emptyList())
    val households: StateFlow<List<HouseholdInfo>> = _households.asStateFlow()

    private val _memberCount = MutableStateFlow<Int?>(null)
    val memberCount: StateFlow<Int?> = _memberCount.asStateFlow()

    // Phase 156: 가족 구성원 화면(목록·진행 중 동작)과 비밀번호 바꾸기 시트(입력은 메모리에만)
    private val _householdMembers = MutableStateFlow(HouseholdMembersState())
    val householdMembers: StateFlow<HouseholdMembersState> = _householdMembers.asStateFlow()
    private var membersLoadJob: Job? = null
    private val _passwordChange = MutableStateFlow(PasswordChangeState())
    val passwordChange: StateFlow<PasswordChangeState> = _passwordChange.asStateFlow()

    private val _monthlyStats = MutableStateFlow<MonthlyItemStats?>(null)
    val monthlyStats: StateFlow<MonthlyItemStats?> = _monthlyStats.asStateFlow()

    /** Phase 155: `◀ 지난 달`로 고른 달의 리포트(이번 달은 [monthlyStats]). */
    private val _pastMonthStats = MutableStateFlow<PastMonthStatsState>(PastMonthStatsState.Idle)
    val pastMonthStats: StateFlow<PastMonthStatsState> = _pastMonthStats.asStateFlow()
    private var pastMonthStatsJob: Job? = null

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isShoppingRefreshing = MutableStateFlow(false)
    val isShoppingRefreshing: StateFlow<Boolean> = _isShoppingRefreshing.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    /** Phase 143: 부족 재료를 장보기에 담은 뒤 `장보기 보기` 알림 */
    private val _shoppingShortcutPrompt = MutableStateFlow<ShoppingShortcutPrompt?>(null)
    val shoppingShortcutPrompt: StateFlow<ShoppingShortcutPrompt?> = _shoppingShortcutPrompt.asStateFlow()
    private var shoppingShortcutSeq = 0L

    fun clearShoppingShortcutPrompt(id: Long) {
        _shoppingShortcutPrompt.update { if (it?.id == id) null else it }
    }

    // Phase 154: 다 먹었어요·폐기 뒤 알림 — `되돌리기`(처리한 가구 고정)와 Phase 72 `장보기에 추가`
    private val _readdPromptItem = MutableStateFlow<FinishedItemPrompt?>(null)
    val readdPromptItem: StateFlow<FinishedItemPrompt?> = _readdPromptItem.asStateFlow()
    private var finishedPromptSeq = 0L

    private var refreshJob: Job? = null
    private var secondaryRefreshJob: Job? = null
    private var launchCheckJob: Job? = null
    private var launchCheckAttempt: Int = 0
    private var activeRefreshHouseholdId: Long? = null
    private var menuPollingJob: Job? = null

    private val _activities = MutableStateFlow<List<ActivityLogItem>>(emptyList())
    val activities: StateFlow<List<ActivityLogItem>> = _activities.asStateFlow()

    // Phase 209: 활동 이력 `더 보기` — 지금까지 본 기록(최근 20건 + 더 불러온 쪽). 가구가 바뀌면 비운다
    private val _activityHistory = MutableStateFlow<List<ActivityLogItem>>(emptyList())
    val activityHistory: StateFlow<List<ActivityLogItem>> = _activityHistory.asStateFlow()
    private val _activityHasMore = MutableStateFlow<Boolean?>(null)
    val activityHasMore: StateFlow<Boolean?> = _activityHasMore.asStateFlow()
    private val activityLoadMoreFlag = InFlightFlag()
    val isLoadingMoreActivities: StateFlow<Boolean> = activityLoadMoreFlag.active

    // Phase 220: 활동 이력 창이 스낵바를 가리므로 `더 보기` 실패를 창 안에 보인다
    private val _activityLoadMoreError = MutableStateFlow<String?>(null)
    val activityLoadMoreError: StateFlow<String?> = _activityLoadMoreError.asStateFlow()

    fun loadMoreActivities() {
        _activityLoadMoreError.value = null
        if (offlineBlocked { _activityLoadMoreError.value = it }) return
        val cursor = ActivityHistory.cursor(_activityHistory.value) { it.id } ?: return
        if (!activityLoadMoreFlag.tryStart()) return
        viewModelScope.launch {
            try {
                val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
                runCatchingCancellable { repository.getOlderActivities(hhId, cursor) }
                    .onSuccess { (page, next) ->
                        // 그사이 가구가 바뀌어 기록이 비워졌으면(다른 가구) 붙이지 않는다
                        if (isCurrentHousehold(hhId) && _activityHistory.value.isNotEmpty()) {
                            _activityHistory.value = ActivityHistory.merge(page, _activityHistory.value) { it.id }
                            _activityHasMore.value = next != null
                        }
                    }
                    .onFailure {
                        _message.value = readableError(it, ActivityHistory.FAILED)
                        _activityLoadMoreError.value = _message.value
                    }
            } finally {
                activityLoadMoreFlag.finish()
            }
        }
    }

    private val _menuRecommendations = MutableStateFlow<List<MenuRecommendation>>(emptyList())
    val menuRecommendations: StateFlow<List<MenuRecommendation>> = _menuRecommendations.asStateFlow()

    private val _aiMenuStatus = MutableStateFlow<AiMenuStatus?>(null)
    val aiMenuStatus: StateFlow<AiMenuStatus?> = _aiMenuStatus.asStateFlow()

    private val _isGeneratingMenu = MutableStateFlow(false)
    val isGeneratingMenu: StateFlow<Boolean> = _isGeneratingMenu.asStateFlow()

    private val _menuGenerationStage = MutableStateFlow<String?>(null)
    val menuGenerationStage: StateFlow<String?> = _menuGenerationStage.asStateFlow()

    private val _lastMenuError = MutableStateFlow<DiagnosticEvent?>(null)
    val lastMenuError: StateFlow<DiagnosticEvent?> = _lastMenuError.asStateFlow()

    // Phase 23: 추천 실행 시작 시각(경과 시간 카운터용) 및 방금 완료된 신규 추천 ID(자동 선택용)
    private val _menuGenerationStartedAtMs = MutableStateFlow<Long?>(null)
    val menuGenerationStartedAtMs: StateFlow<Long?> = _menuGenerationStartedAtMs.asStateFlow()

    private val _latestCompletedMenuRecommendationId = MutableStateFlow<Long?>(null)
    val latestCompletedMenuRecommendationId: StateFlow<Long?> =
        _latestCompletedMenuRecommendationId.asStateFlow()

    // Phase 24: 무료 AI 사용량 대시보드 / AI 엔진 선호 / 무료 한도 소진 안내
    private val _aiUsage = MutableStateFlow<AiUsageOverview?>(null)
    val aiUsage: StateFlow<AiUsageOverview?> = _aiUsage.asStateFlow()

    private val _isAiUsageLoading = MutableStateFlow(false)
    val isAiUsageLoading: StateFlow<Boolean> = _isAiUsageLoading.asStateFlow()

    private val _freeQuotaNotice = MutableStateFlow<FreeQuotaExhaustedNotice?>(null)
    val freeQuotaNotice: StateFlow<FreeQuotaExhaustedNotice?> = _freeQuotaNotice.asStateFlow()

    val providerPreference: StateFlow<AiProviderPreference> = aiMenuPreferences.providerPreferenceFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AiProviderPreference.AUTO)

    // Phase 93: 코드와 함께 만료 시각·사용 횟수를 둔다(화면이 만료 여부를 현재 시각과 비교해 지운다)
    private val _inviteCode = MutableStateFlow<InviteCodeInfo?>(null)
    val inviteCode: StateFlow<InviteCodeInfo?> = _inviteCode.asStateFlow()

    /** Phase 93: 초대 코드 발급 중(연타로 코드가 여러 개 생기지 않게) */
    private val inviteFlag = InFlightFlag()
    val isGeneratingInvite: StateFlow<Boolean> = inviteFlag.active

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _isLoginLoading = MutableStateFlow(false)
    val isLoginLoading: StateFlow<Boolean> = _isLoginLoading.asStateFlow()

    private val _isSendingDiagnosticReport = MutableStateFlow(false)
    val isSendingDiagnosticReport: StateFlow<Boolean> = _isSendingDiagnosticReport.asStateFlow()

    private val _featureRequests = MutableStateFlow<List<FeatureRequestItem>>(emptyList())
    val featureRequests: StateFlow<List<FeatureRequestItem>> = _featureRequests.asStateFlow()

    private val _isSubmittingFeatureRequest = MutableStateFlow(false)
    val isSubmittingFeatureRequest: StateFlow<Boolean> = _isSubmittingFeatureRequest.asStateFlow()

    private val _appUpdateInfo = MutableStateFlow<com.fridge.manager.domain.model.AppUpdateInfo?>(null)
    val appUpdateInfo: StateFlow<com.fridge.manager.domain.model.AppUpdateInfo?> = _appUpdateInfo.asStateFlow()

    private val _serverConnectionState = MutableStateFlow<ServerConnectionState>(
        ServerConnectionState.Checking(),
    )
    val serverConnectionState: StateFlow<ServerConnectionState> = _serverConnectionState.asStateFlow()

    /**
     * Phase 84: 연결 화면에서 `저장된 목록 보기`로 들어왔는지(오프라인·점검 중 진입).
     * 연결 확인이 성공하면 풀리고, 강제 업데이트가 필요하다고 확인되면 연결 화면으로 돌아간다.
     */
    private val _offlineEntry = MutableStateFlow(false)
    val offlineEntry: StateFlow<Boolean> = _offlineEntry.asStateFlow()

    /** Phase 84: 토큰은 있는데 가구 id 가 없을 때 가구 다시 확인 상태(가구 선택 단계의 `다시 확인`·`로그아웃`). */
    private val _householdRecheck = MutableStateFlow<HouseholdRecheckState>(HouseholdRecheckState.Idle)
    val householdRecheck: StateFlow<HouseholdRecheckState> = _householdRecheck.asStateFlow()

    /** Phase 84: 확인이 끊긴 진행 중 AI 추천. `다시 시도`는 새로 요청하지 않고 먼저 이 추천을 확인한다. */
    private val pendingMenuRecommendation = PendingMenuRecommendation()
    val hasPendingMenuRecommendation: StateFlow<Boolean> = combine(
        pendingMenuRecommendation.pending,
        currentHouseholdId,
    ) { pending, hhId -> pending != null && pending.householdId == hhId }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Phase 94: 늦게 도착한 추천 목록 새로고침이 방금 끝난 추천을 지우지 않게 한다. */
    private val menuListFreshness = MenuListFreshness()

    /** Phase 120: 다시 연결 동기화는 앱이 보일 때만(보이지 않는 동안 다시 연결되면 복귀 때 한 번) */
    private val reconnectSyncGate = ReconnectSyncGate()

    /** Phase 84: 화면에 보이는 동안 다음 KST 자정에 D-day 기준 날짜를 다시 계산하는 작업 */
    private var midnightTickJob: Job? = null
    private var lastForegroundRefreshMs: Long? = null

    /** Phase 189: 화면에 돌아왔을 때 오프라인이라 새로고침을 건너뛰었다 → 다시 연결되면 받는다 */
    @Volatile
    private var foregroundRefreshOwed = false

    /** Phase 188: 시작 때 저장된 `진행 중 추천` 복원·이어서 확인 시작이 끝났는지 */
    @Volatile
    private var pendingMenuRestoreSettled = false

    /** Phase 104: 앱 시작·KST 자정에 AI 메뉴 상태를 다시 불러오는 중인지(겹쳐 부르지 않음) */
    private val aiMenuStatusDayReload = AiMenuStatusDayReload()

    /** Phase 110: 월별 리포트를 불러온 KST 월(불러온 적 없으면 `null`). 월이 바뀌면 다시 불러온다. */
    @Volatile
    private var monthlyStatsLoadedMonth: YearMonth? = null

    /** Phase 110: 월 바뀜 리포트 다시 불러오기(겹쳐 부르지 않음) */
    private var monthlyStatsRolloverJob: Job? = null

    init {
        // Phase 209: 최근 20건이 바뀔 때마다 본 기록에 합친다. 비워지면(가구 전환·로그아웃) 함께 비운다
        viewModelScope.launch {
            _activities.collect { latest ->
                if (latest.isEmpty()) {
                    _activityHistory.value = emptyList()
                    _activityHasMore.value = null
                } else {
                    val seen = _activityHistory.value.filter { it.householdId == null || it.householdId == latest.first().householdId }
                    if (ActivityHistory.hasGap(latest, seen) { it.id }) {
                        // Phase 210: 사이에 받지 않은 기록이 있다 — 최근 목록부터 다시 시작
                        _activityHistory.value = latest
                        _activityHasMore.value = null
                    } else {
                        _activityHistory.value = ActivityHistory.merge(latest, seen) { it.id }
                    }
                }
            }
        }
        checkServerConnectionOnLaunch()
        observeReconnectForSync()
        observeSessionExpiry()
        restoreAndPersistPendingMenuRecommendation()
        syncNotificationScheduleOnLaunch()
    }

    /**
     * Phase 100: 매일 알림은 작업이 다음 날 작업을 스스로 예약하므로, 한 번 끊기면(작업 실패·작업 기록 삭제)
     * 설정을 바꾸거나 다시 로그인할 때까지 멈춘다. 앱 시작 때 로그인·가구가 있으면 예약을 다시 맞춘다
     * (같은 시각으로 대기 중이면 `KEEP` 이라 멱등).
     */
    private fun syncNotificationScheduleOnLaunch() {
        viewModelScope.launch {
            runCatchingCancellable {
                val hasToken = tokenStorage.hasAccessToken()
                val householdId = tokenStorage.getCurrentHouseholdId()
                if (Phase100Policies.shouldSyncScheduleOnLaunch(hasToken, householdId)) {
                    ensureNotificationScheduleSynced()
                }
            } // 실패하면 다음 앱 시작·로그인·설정 변경 때 다시 맞춘다
        }
    }

    /**
     * Phase 94: 진행 중 AI 추천 기억을 설정 저장소에 남겨, 확인 중 앱이 종료돼도 다시 켰을 때 새로 요청하지 않고
     * 이어서 확인한다. 지금 고른 가구와 같으면 바로 이어서 확인하고, 아니면 그 가구로 돌아가 `다시 시도`할 때 확인한다.
     */
    private fun restoreAndPersistPendingMenuRecommendation() {
        viewModelScope.launch {
            val saved = runCatchingCancellable { aiMenuPreferences.readPendingRecommendation() }.getOrNull()
            var resumeHouseholdId: Long? = null
            if (saved != null) {
                if (!PendingMenuRestorePolicy.isFresh(saved.savedAtMs, System.currentTimeMillis())) {
                    runCatchingCancellable { aiMenuPreferences.clearPendingRecommendation() }
                } else if (pendingMenuRecommendation.pending.value == null) {
                    pendingMenuRecommendation.track(saved.householdId, saved.recommendationId)
                    resumeHouseholdId = saved.householdId
                }
            }
            launch {
                // 기억이 바뀔 때마다 저장소에 반영(끝나거나 로그아웃하면 지움)
                pendingMenuRecommendation.pending.collect { entry ->
                    runCatchingCancellable {
                        if (entry == null) {
                            aiMenuPreferences.clearPendingRecommendation()
                        } else {
                            // 되살린 기억은 처음 저장한 시각을 유지한다(다시 켤 때마다 오래된 기억이 새로워지지 않게)
                            val savedAt = saved?.takeIf {
                                it.householdId == entry.householdId && it.recommendationId == entry.recommendationId
                            }?.savedAtMs ?: System.currentTimeMillis()
                            aiMenuPreferences.setPendingRecommendation(
                                entry.householdId,
                                entry.recommendationId,
                                savedAt,
                            )
                        }
                    }
                }
            }
            if (resumeHouseholdId != null) {
                val currentHh = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
                if (PendingMenuRestorePolicy.shouldAutoResume(resumeHouseholdId, currentHh, _isGeneratingMenu.value)) {
                    resumePendingMenuRecommendationOnStart()
                }
            }
            pendingMenuRestoreSettled = true
        }
    }

    /**
     * Phase 53: 앱이 다시 화면에 보일 때(`ON_START`) 호출한다.
     * 켜 둔 채 자정(KST)을 넘겼으면 D-day·임박 개수를 새 날짜로 다시 계산한다.
     */
    fun onAppStart() {
        kstToday.refresh()
        // Phase 199: 강제 업데이트 창은 연결 화면의 `다시 연결하기`를 가린다. 화면에 돌아올 때 다시 확인해,
        // 업데이트했거나 서버의 최소 버전이 내려갔으면 창과 연결 화면이 스스로 풀리게 한다.
        val forceDialogShowing = _appUpdateInfo.value?.isForceUpdate == true
        if (ForceUpdateRecheck.shouldRecheck(_serverConnectionState.value, forceDialogShowing)) {
            checkServerConnectionOnLaunch()
        }
        // Phase 120: 보이지 않는 동안 연결이 돌아왔으면 다시 연결 동기화를 한 번 실행한다
        if (reconnectSyncGate.onStart()) {
            viewModelScope.launch { runReconnectSync() }
        }
        // Phase 184: 다른 가족이 바꾼 냉장고·장보기 목록이 보이도록 화면에 돌아올 때 조용히 새로 받는다
        val nowMs = System.currentTimeMillis()
        // Phase 188: 기기가 오프라인이면 받지 않는다(실패 안내·동기화 실패 표시가 뜨지 않게, 다시 연결되면 Phase 47 이 맡음)
        val connected = _serverConnectionState.value is ServerConnectionState.Connected &&
            !_offlineEntry.value && isOnline.value
        // Phase 189: 오프라인이라 건너뛰었으면 다시 연결됐을 때 받도록 표시해 둔다(밀린 일이 없으면 Phase 47 이 돌지 않는다)
        if (!isOnline.value && _serverConnectionState.value is ServerConnectionState.Connected && !_offlineEntry.value) {
            foregroundRefreshOwed = true
        }
        if (ForegroundRefresh.shouldRefresh(lastForegroundRefreshMs, nowMs, connected)) {
            foregroundRefreshOwed = false
            lastForegroundRefreshMs = nowMs
            viewModelScope.launch {
                runCatchingCancellable { repository.flushPendingShoppingPurchasesForAllHouseholds() }
                refreshAll(force = false, showIndicator = false)
            }
        }
        // Phase 104: 밤에 하루 추천 한도를 다 쓰고 아침에 돌아와도 `오늘 추천 완료`가 남지 않게 다시 불러온다
        reloadAiMenuStatusForNewDay()
        // Phase 110: 켜 둔 채 KST 월이 바뀌었으면 지난달 리포트 대신 이번 달 리포트를 불러온다
        reloadMonthlyStatsIfMonthChanged()
        // Phase 84: 켜 둔 채 자정을 넘겨도(화면에 보이는 동안) D-day 를 새 날짜로 다시 계산한다
        midnightTickJob?.cancel()
        midnightTickJob = viewModelScope.launch {
            while (true) {
                delay(kstToday.millisUntilNextMidnight() + MIDNIGHT_TICK_SLACK_MS)
                kstToday.refresh()
                // Phase 270: 자정이 지나면 `직접 고르기` 하루 횟수 막힘을 푼다
                _catalogPickState.update { if (it.dailyCapReached) it.copy(dailyCapReached = false, inlineMessage = null) else it }
                reloadAiMenuStatusForNewDay()
                reloadMonthlyStatsIfMonthChanged()
            }
        }
    }

    /** Phase 104: 가구가 골라져 있으면 AI 메뉴 상태(하루 추천 한도)를 다시 불러온다. 이미 불러오는 중이면 건너뛴다. */
    private fun reloadAiMenuStatusForNewDay() {
        aiMenuStatusDayReload.launchIn(
            scope = viewModelScope,
            currentHouseholdId = { runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull() },
            load = { loadAiMenuStatus(it) },
        )
    }

    /** Phase 110: 리포트를 불러온 뒤 KST 월이 바뀌었으면 지금 가구의 월별 리포트를 다시 불러온다. */
    private fun reloadMonthlyStatsIfMonthChanged() {
        if (!MonthlyStatsMonthRollover.shouldReload(monthlyStatsLoadedMonth, kstToday.today.value)) return
        if (monthlyStatsRolloverJob?.isActive == true) return
        monthlyStatsRolloverJob = viewModelScope.launch {
            val hhId = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull() ?: return@launch
            refreshMonthlyStatsQuietly(hhId)
        }
    }

    /** Phase 110: 월별 리포트를 화면에 반영하고, 요청한 때의 KST 월을 기억한다. */
    private fun setMonthlyStats(stats: MonthlyItemStats, requestedMonth: YearMonth) {
        _monthlyStats.value = stats
        monthlyStatsLoadedMonth = requestedMonth
    }

    /** Phase 110: 월별 리포트를 비울 때 불러온 월도 잊는다. Phase 155: 지난 달 리포트도 비운다. */
    private fun clearMonthlyStats() {
        _monthlyStats.value = null
        monthlyStatsLoadedMonth = null
        pastMonthStatsJob?.cancel()
        pastMonthStatsJob = null
        _pastMonthStats.value = PastMonthStatsState.Idle
    }

    /**
     * Phase 155: 지난 달 리포트를 `?month=YYYY-MM` 으로 받는다. 이미 같은 가구·같은 달을 받았거나 받는 중이면
     * 다시 묻지 않는다([force] 는 `다시 시도`). 그사이 가구를 바꿨으면 반영하지 않는다.
     */
    fun loadPastMonthStats(month: YearMonth, force: Boolean = false) {
        val target = StatsMonthNavigation.queryParam(month)
        pastMonthStatsJob?.cancel()
        pastMonthStatsJob = viewModelScope.launch {
            val hhId = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull() ?: return@launch
            val existing = _pastMonthStats.value.forMonth(hhId, target)
            if (!force && (existing is PastMonthStatsState.Loaded)) return@launch
            _pastMonthStats.value = PastMonthStatsState.Loading(hhId, target)
            runCatchingCancellable { repository.getMonthlyItemStats(hhId, target) }
                .onSuccess { stats ->
                    householdCheck.ifCurrent(hhId) { _pastMonthStats.value = PastMonthStatsState.Loaded(hhId, target, stats) }
                }
                .onFailure {
                    householdCheck.ifCurrent(hhId) { _pastMonthStats.value = PastMonthStatsState.Failed(hhId, target) }
                }
        }
    }

    /** Phase 84: 화면이 보이지 않게 되면(`ON_STOP`) 자정 확인을 멈춘다. 다시 보이면 [onAppStart] 에서 확인한다. */
    fun onAppStop() {
        reconnectSyncGate.onStop()
        midnightTickJob?.cancel()
        midnightTickJob = null
    }

    /**
     * Phase 53: 토큰 갱신이 거절되어 네트워크 계층이 토큰을 지우면, 로그아웃과 같은 정리를 하고 안내한다.
     * 토큰만 지워지고 이전 계정의 변경 이력·메뉴·의견 등이 화면에 남던 문제를 막는다.
     * Phase 64: 만료 신호는 상태로 남아 있어 구독 전에 난 만료도 처리하고, 보내지 못한 장보기 체크는 보관한 뒤 지운다.
     */
    private fun observeSessionExpiry() {
        viewModelScope.launch {
            sessionEvents.expiredPending.filter { it }.collect { handlePendingSessionExpiry() }
        }
    }

    /** Phase 64: 처리하지 않은 세션 만료가 있으면 한 번만 정리·안내한다. 로그인과 겹치지 않게 [sessionMutex] 안에서 실행. */
    private suspend fun handlePendingSessionExpiry() = sessionMutex.withLock {
        if (!sessionEvents.consumeExpired()) return@withLock
        // 정리 중 오류가 나도 구독은 유지하고, 토큰은 이미 지워졌으므로 안내는 보여 준다
        runCatchingCancellable { clearSession(preservePendingPurchases = true) }
        _message.value = SESSION_EXPIRED_MESSAGE
    }

    /**
     * Phase 47: 연결이 끊겼다가 돌아오면, 보내지 못한 장보기 체크나 동기화 실패 표시가 있을 때 스스로 다시 동기화한다.
     * 연결 직후에는 DNS·경로가 아직 준비되지 않은 경우가 있어 잠깐 기다린 뒤 시도한다.
     */
    private fun observeReconnectForSync() {
        val decider = ReconnectSyncDecider()
        viewModelScope.launch {
            networkAvailabilityMonitor.isOnline.collectLatest { online ->
                // Phase 84: 연결 화면 실패 상태·저장된 목록 보기 중에도 연결이 돌아오면 다시 확인한다
                val hasPendingWork = ReconnectPendingWork.has(
                    serverCheckFailed = _serverConnectionState.value is ServerConnectionState.Failed,
                    offlineEntry = _offlineEntry.value,
                    hasSyncError = _syncError.value != null,
                    // Phase 102: 현재 가구만이 아니라 모든 가구의 대기 체크를 본다
                    hasPendingPurchases = repository.countPendingShoppingPurchases() > 0,
                ) || foregroundRefreshOwed
                if (!decider.onConnectivityChanged(online, hasPendingWork)) return@collectLatest
                // Phase 120: 앱이 보이지 않으면 미뤄 두고 다음 화면 복귀(onAppStart) 때 한 번 실행한다
                if (!reconnectSyncGate.onReconnectSyncNeeded()) return@collectLatest
                delay(RECONNECT_SYNC_DELAY_MS)
                runReconnectSync()
            }
        }
    }

    /** Phase 47·102: 대기 체크를 보내고, 서버 연결 상태에 따라 다시 확인하거나 조용히 새로고침한다. */
    private suspend fun runReconnectSync() {
        foregroundRefreshOwed = false
        if (_serverConnectionState.value is ServerConnectionState.Connected) {
            // Phase 102: 대기 체크가 있는 모든 가구를 보낸다(로그아웃 전 전송과 같은 방식, 한 가구 실패가 다른 가구를 막지 않음)
            runCatchingCancellable { repository.flushPendingShoppingPurchasesForAllHouseholds() }
        }
        when {
            _serverConnectionState.value is ServerConnectionState.Failed -> checkServerConnectionOnLaunch()
            _serverConnectionState.value is ServerConnectionState.Connected ->
                refreshAll(force = false, showIndicator = false)
        }
    }

    fun checkServerConnectionOnLaunch() {
        launchCheckJob?.cancel()
        launchCheckAttempt += 1
        val attempt = launchCheckAttempt
        val stepLabel = if (attempt == 1) "서버 상태 확인 중" else "재연결 시도 중 (${attempt}회)"
        _serverConnectionState.value = ServerConnectionState.Checking(
            stepLabel = stepLabel,
            attempt = attempt,
        )

        launchCheckJob = viewModelScope.launch {
            val startedNs = System.nanoTime()
            val latestLogIdBefore = diagnosticLogStore.events.value.firstOrNull()?.id

            val healthOutcome = runCatchingCancellable {
                repository.checkServerHealth(timeoutMs = LAUNCH_HEALTH_TIMEOUT_MS)
            }

            healthOutcome.onSuccess { health ->
                val launchUpdate = repository.extractAppUpdateInfo(health)
                _appUpdateInfo.value = launchUpdate?.takeIf {
                    AppUpdateDismissal.shouldShow(it.isForceUpdate, it.latestVersionCode, dismissedUpdateVersionCode)
                }
                _serverConnectionState.value = ServerConnectionState.Connected
                // Phase 84: 연결되면 저장된 목록 보기(제한 모드)를 풀고 평소처럼 동기화한다
                _offlineEntry.value = false
                recheckHouseholdIfMissing()
            }.onFailure { err ->
                if (err is CancellationException && err !is TimeoutCancellationException) {
                    throw err
                }
                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
                val networkAvailable = isDeviceNetworkAvailable()
                val classified = LaunchConnectionClassifier.classify(
                    err = err,
                    elapsedMs = elapsedMs,
                    isNetworkAvailable = networkAvailable,
                )

                val latestAfter = diagnosticLogStore.events.value.firstOrNull()
                val recordedEvent = if (
                    latestAfter != null &&
                    latestAfter.id != latestLogIdBefore &&
                    latestAfter.path.contains("/health")
                ) {
                    latestAfter
                } else {
                    diagnosticLogStore.record(
                        method = "GET",
                        path = "/api/v1/health",
                        statusCode = classified.statusCode,
                        errorKind = classified.errorKind,
                        elapsedMs = elapsedMs,
                        summary = classified.detail,
                        stage = "launch_connection_gate",
                        errorType = classified.errorType,
                        hint = classified.hint,
                    )
                }

                _serverConnectionState.value = ServerConnectionState.Failed(
                    badge = classified.badge,
                    title = classified.title,
                    detail = classified.detail,
                    logPreview = LaunchConnectionClassifier.formatLogPreview(recordedEvent),
                    isMaintenance = classified.isMaintenance,
                    attempt = attempt,
                    isForceUpdate = classified.isForceUpdate,
                )
                // Phase 84: 강제 업데이트가 필요하면 저장된 목록 보기 중이어도 연결 화면으로 돌아가 막는다
                if (classified.isForceUpdate) {
                    _offlineEntry.value = false
                    // Phase 190: 앱을 새로 켰을 때 강제 업데이트면 연결 화면에 `다시 연결하기`만 있어 업데이트할 길이 없었다.
                    // 업데이트 정보를 받아 업데이트 창(Play 이동·내려받기)을 연결 화면 위에 띄운다.
                    runCatchingCancellable { repository.checkAppUpdate() }.getOrNull()?.let { info ->
                        _appUpdateInfo.value = info
                    }
                }
            }
        }
    }

    /**
     * Phase 84: 연결 화면의 `저장된 목록 보기`. 로그인·가구 정보가 있고 강제 업데이트가 아니면
     * 기기에 저장된 목록으로 메인 화면에 들어간다(상단 배너로 연결 상태 안내).
     */
    fun enterSavedListMode() = viewModelScope.launch {
        val allowed = OfflineEntryPolicy.canEnter(
            state = _serverConnectionState.value,
            hasToken = tokenStorage.hasAccessToken(),
            householdId = tokenStorage.getCurrentHouseholdId(),
        )
        if (allowed) _offlineEntry.value = true
    }

    /**
     * Phase 84: 당겨서 새로고침·배너 `다시 시도`. 서버에 연결되지 않은 상태(저장된 목록 보기)면 먼저 연결을 다시 확인하고,
     * 연결되면 화면이 평소처럼 동기화한다.
     */
    fun refreshFromUser() {
        if (_serverConnectionState.value is ServerConnectionState.Connected) {
            refreshAll(force = true, showIndicator = true)
        } else if (_serverConnectionState.value is ServerConnectionState.Failed) {
            checkServerConnectionOnLaunch()
        }
    }

    /** Phase 84: 앱 시작 때 토큰은 있는데 가구 id 가 없으면(로그인 반쯤 성공 등) 가구 목록을 다시 확인한다. */
    private fun recheckHouseholdIfMissing() {
        viewModelScope.launch {
            if (!tokenStorage.hasAccessToken()) return@launch
            if (tokenStorage.getCurrentHouseholdId() != null) return@launch
            recheckHouseholdNow()
        }
    }

    /** Phase 84: 가구 선택 단계의 `다시 확인` */
    fun retryHouseholdCheck() {
        viewModelScope.launch { recheckHouseholdNow() }
    }

    private suspend fun recheckHouseholdNow() {
        if (_householdRecheck.value == HouseholdRecheckState.Checking) return
        _householdRecheck.value = HouseholdRecheckState.Checking
        runCatchingCancellable { repository.fetchAndSelectHousehold() }
            .onSuccess { list ->
                _households.value = list
                _householdRecheck.value = HouseholdRecheckState.Idle
                // 가구가 골라졌으면 화면이 가구 id 변화를 보고 동기화한다
                if (tokenStorage.getCurrentHouseholdId() != null) {
                    runCatchingCancellable { ensureNotificationScheduleSynced() }
                }
            }
            .onFailure { err ->
                // 확인하는 사이 로그아웃했으면 안내하지 않는다
                _householdRecheck.value = if (!tokenStorage.hasAccessToken()) {
                    HouseholdRecheckState.Idle
                } else {
                    HouseholdRecheckState.Failed(readableError(err, HOUSEHOLD_RECHECK_FAILED_MESSAGE))
                }
            }
    }

    private fun isDeviceNetworkAvailable(): Boolean {
        return runCatchingCancellable {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val activeNetwork = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    fun checkAppUpdate() = viewModelScope.launch {
        _appUpdateInfo.value = repository.checkAppUpdate()
    }

    /**
     * Phase 96: `다시 확인`·`다시 시도`에서 업데이트 정보를 다시 받는다. 서버에 닿지 못하면 지금 안내(강제 업데이트 창)를
     * 그대로 두고 안내 문구만 보이며 [onFetched]는 부르지 않는다.
     */
    fun recheckAppUpdate(onFetched: (com.fridge.manager.domain.model.AppUpdateInfo?) -> Unit = {}) = viewModelScope.launch {
        repository.checkAppUpdateResult()
            .onSuccess { info ->
                _appUpdateInfo.value = info
                onFetched(info)
            }
            .onFailure { _message.value = APP_UPDATE_RECHECK_FAILED_MESSAGE }
    }

    /** Phase 190: `나중에`로 닫은 선택 업데이트의 버전. 같은 버전 안내를 이번 실행에서 다시 띄우지 않는다. */
    private var dismissedUpdateVersionCode: Int? = null

    fun dismissAppUpdate() {
        val info = _appUpdateInfo.value
        if (info?.isForceUpdate != true) {
            dismissedUpdateVersionCode = info?.latestVersionCode ?: dismissedUpdateVersionCode
            _appUpdateInfo.value = null
        }
    }

    private fun readableError(err: Throwable, fallback: String, isCreate: Boolean = false): String {
        val body = (err as? HttpException)?.let { repository.extractErrorBody(it) }
        // Phase 38·43·53: 서버 오류 코드·메시지, 오프라인·지연 안내, 기본 문구 순으로 정한다
        // Phase 138: 생성 요청의 `504`는 저장됐을 수 있다고 안내한다
        return NetworkErrorMessages.userMessage(err, body, fallback, isCreate)
    }

    /** Phase 138: 오류 본문의 서버 코드(없으면 `null`). 본문은 소비하지 않고 읽는다. */
    private fun errorCodeOf(err: Throwable): String? =
        (err as? HttpException)?.let { repository.extractErrorBody(it) }?.code

    /**
     * Phase 138: 오프라인이면 서버에 보내지 않고 바로 [NetworkErrorMessages.OFFLINE] 을 알린다([report] 가 있으면 창에도).
     * 장보기 구매 체크(오프라인 대기열)에는 쓰지 않는다.
     */
    private fun offlineBlocked(report: ((String?) -> Unit)? = null): Boolean {
        val text = OfflineWriteGuard.blockMessage(isOnline.value) ?: return false
        _message.value = text
        report?.invoke(text)
        return true
    }

    /**
     * Phase 138: 품목 동작 실패 안내. 연결 오류(끊김·시간 초과)면 `다시 시도` 스낵바로 같은 동작을 다시 실행할 수 있게 한다.
     * 다시 보내도 결과가 같은 동작(남은 양·다 먹음 소비, 폐기, `404` 를 성공으로 보는 삭제, 이동)에만 쓴다.
     * Phase 139: 수량 차이(`quantity_delta`)·`amount` 소비는 시간 초과 뒤 실제로 저장됐으면 다시 보낼 때 두 번 적용되므로
     * 여기 대신 [reportNonRetryableFailure] 를 쓴다([ActionRetryPolicy]).
     */
    private fun reportActionFailure(err: Throwable, fallback: String, retry: () -> Unit) {
        val text = readableError(err, fallback)
        if (ConnectivityRetry.isRetryable(err)) {
            _retryPrompt.value = RetryPrompt(++retryPromptSeq, text, retry)
        } else {
            _message.value = text
        }
    }

    /**
     * Phase 139: 다시 보내면 두 번 적용되는 동작([ActionRetryPolicy.isRetrySafe] 가 아님)의 실패 안내. 연결 오류면
     * `다시 시도` 없이 품목 목록을 다시 받고 `목록을 새로 받았어요. 수량을 확인해 주세요.` 를 덧붙인다.
     */
    private suspend fun reportNonRetryableFailure(err: Throwable, fallback: String, householdId: Long) {
        val text = readableError(err, fallback)
        if (!ConnectivityRetry.isRetryable(err)) {
            _message.value = text
            return
        }
        val refreshed = runCatchingCancellable { repository.syncItems(householdId) }.isSuccess
        _message.value = ActionRetryPolicy.nonRetryableMessage(text, refreshed)
    }

    // Phase 236: 진행 중에 또 누른 `먹었어요` 안내를 동작 하나에 한 번만 띄우기 위한 기억
    private val busyTapNotice = BusyTapNotice()

    /** Phase 236: 진행 중이라 무시한 누름을 한 번만 알린다([noticeKey] 의 동작이 끝나면 다시 알릴 수 있다). */
    private fun notifyBusyTapOnce(noticeKey: String) {
        if (busyTapNotice.shouldNotify(noticeKey)) _message.value = BusyTapNotice.MESSAGE
    }

    /**
     * Phase 138: [key] 가 진행 중이면 무시하고, 아니면 진행 중으로 표시한 채 [block] 을 실행한다.
     * Phase 236: [notifyWhenBusy] 면(`먹었어요`) 무시할 때 `앞의 요청을 처리하고 있어요` 를 한 번 알린다.
     */
    private fun launchKeyedAction(key: String, notifyWhenBusy: Boolean = false, block: suspend () -> Unit) {
        if (!itemActionsInFlight.tryStart(key)) {
            if (notifyWhenBusy) notifyBusyTapOnce(key)
            return
        }
        viewModelScope.launch {
            try {
                block()
            } finally {
                itemActionsInFlight.finish(key)
                // Phase 236: 이 동작이 끝났으니 다음 진행 중 동작에서는 다시 알릴 수 있다
                busyTapNotice.clear(key)
            }
        }
    }

    /**
     * Phase 236: 지금 가구의 장보기 목록을 저장소에서 바로 읽는다. `shoppingItems.value` 는 화면이 모으고 있을 때만
     * 채워져(`WhileSubscribed`) 동작의 판단에 쓰면 빈 목록·오래된 목록으로 잘못 처리할 수 있다.
     */
    private suspend fun shoppingItemsNow(hhId: Long): List<ShoppingItem> = repository.observeShoppingItems(hhId).first()

    /** Phase 236: [shoppingItemsNow] 와 같은 이유로 사용 중(ACTIVE) 품목을 저장소에서 바로 읽는다. */
    private suspend fun activeItemsNow(hhId: Long): List<FoodItem> = repository.observeActiveItems(hhId).first()

    /**
     * Phase 236: `다시 담기` 안내에 쓸 품목. 화면이 모으는 중이면 그 목록에서(임박 표시가 화면과 같음), 모으는 곳이 없어
     * 비었거나 다른 가구 것이면 저장소에서 바로 읽는다.
     */
    private suspend fun activeItemNow(hhId: Long, itemId: Long): FoodItem? =
        activeItemsSnapshot.value?.takeIf { it.householdId == hhId }?.items?.find { it.id == itemId }
            ?: runCatchingCancellable { activeItemsNow(hhId) }.getOrNull()?.find { it.id == itemId }

    fun showMessage(text: String) {
        _message.value = text
    }

    fun clearDiagnosticLogs() {
        diagnosticLogStore.clear()
        _lastMenuError.value = null
    }

    fun sendDiagnosticReport() = viewModelScope.launch {
        if (_isSendingDiagnosticReport.value) return@launch
        val events = diagnosticLogs.value
        if (events.isEmpty()) {
            _message.value = "전송할 진단 로그가 없어요."
            return@launch
        }
        _isSendingDiagnosticReport.value = true
        try {
            val rawPayload = events.joinToString("\n\n---\n\n") { it.formatReport() }
            val redactedPayload = redactClientSecrets(rawPayload)
            val summary = events.firstOrNull()?.let { "${it.badgeLabel()} · ${it.method} ${it.path}" }
            val deviceModel = listOfNotNull(
                Build.MANUFACTURER?.takeIf { it.isNotBlank() },
                Build.MODEL?.takeIf { it.isNotBlank() },
            ).joinToString(" ").ifBlank { "Android" }

            runCatchingCancellable {
                repository.submitDiagnosticReport(
                    CreateDiagnosticReportRequest(
                        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        deviceModel = deviceModel,
                        androidVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
                        eventCount = events.size,
                        summary = summary,
                        payloadText = redactedPayload,
                    ),
                )
            }.onSuccess { created ->
                // Phase 82: 보낸 기록은 지워 같은 보고를 다시 보내지 않게 한다 (보내는 사이 새로 생긴 기록은 남김)
                val sentIds = events.map { it.id }.toSet()
                diagnosticLogStore.removeAll(sentIds)
                if (_lastMenuError.value?.id in sentIds) _lastMenuError.value = null
                // Phase 232: 번호에 맞는 조사
                val reportNo = created.id.toString()
                _message.value = "진단 리포트 #$reportNo${ValidationErrorMessages.josaForName(reportNo, "을", "를")} 서버로 전송했어요. (14일 후 자동 삭제)"
            }.onFailure { err ->
                _message.value = readableError(err, "진단 리포트 전송에 실패했어요.")
            }
        } finally {
            _isSendingDiagnosticReport.value = false
        }
    }

    private fun redactClientSecrets(raw: String): String {
        return raw
            .replace(Regex("(?i)(Bearer\\s+)[A-Za-z0-9\\-._~+/]+=*"), "$1[REDACTED]")
            .replace(Regex("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b"), "[REDACTED_JWT]")
            .take(30_000)
    }

    fun refreshFeatureRequests() = viewModelScope.launch {
        runCatchingCancellable {
            _featureRequests.value = repository.getFeatureRequests()
        }
    }

    /** Phase 82: 올리기에 성공했을 때만 [onSuccess] 를 불러 화면이 입력란을 비우게 한다. */
    fun submitFeatureRequest(
        category: String,
        title: String,
        content: String,
        onSuccess: () -> Unit = {},
    ) = viewModelScope.launch {
        if (_isSubmittingFeatureRequest.value) return@launch
        _isSubmittingFeatureRequest.value = true
        try {
            runCatchingCancellable {
                val created = repository.createFeatureRequest(
                    category = category,
                    title = redactClientSecrets(title).take(120),
                    content = redactClientSecrets(content).take(4000),
                    appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                )
                _featureRequests.value = listOf(created) + _featureRequests.value.filterNot { it.id == created.id }
                // Phase 232: 번호에 맞는 조사
                val requestNo = created.id.toString()
                _message.value = "기능 제안 #$requestNo${ValidationErrorMessages.josaForName(requestNo, "을", "를")} 서버에 올렸어요."
                onSuccess()
            }.onFailure { err ->
                _message.value = readableError(err, "기능 제안 전송에 실패했어요.")
            }
        } finally {
            _isSubmittingFeatureRequest.value = false
        }
    }

    /** Phase 114: 삭제 요청 중인 의견 메모 id. 같은 id 로 다시 누르면 무시한다(두 번 보내지 않음). */
    private val deletingFeatureRequests = InFlightIds()
    val deletingFeatureRequestIds: StateFlow<Set<Long>> = deletingFeatureRequests.ids

    fun deleteFeatureRequest(feedbackId: Long) = viewModelScope.launch {
        if (!deletingFeatureRequests.tryStart(feedbackId)) return@launch
        try {
            runCatchingCancellable {
                repository.deleteFeatureRequest(feedbackId)
                _featureRequests.value = _featureRequests.value.filterNot { it.id == feedbackId }
                _message.value = "메모를 삭제했어요."
            }.onFailure { err ->
                _message.value = readableError(err, "메모 삭제에 실패했어요.")
            }
        } finally {
            deletingFeatureRequests.finish(feedbackId)
        }
    }

    fun clearLastMenuError() {
        _lastMenuError.value = null
    }

    fun clearMessage() {
        _message.value = null
    }

    fun clearReaddPrompt(id: Long) {
        _readdPromptItem.update { if (it?.id == id) null else it }
    }

    /**
     * Phase 154: 알림의 `되돌리기` — 처리할 때 잡은 가구([FinishedItemPrompt.householdId])로 되돌리기를 보내고 목록을 다시 받는다.
     * 실패하면 `되돌리지 못했어요`(오프라인이면 다른 쓰기와 같이 막음).
     */
    fun undoFinishedItem(prompt: FinishedItemPrompt) {
        if (offlineBlocked()) return
        launchKeyedAction(ItemActionKeys.item(prompt.item.id)) {
            val hhId = prompt.householdId
            runCatchingCancellable {
                repository.restoreItem(hhId, prompt.item.id, prompt.restoreKey)
            }.onSuccess {
                refreshActivitiesQuietly(hhId)
                refreshMonthlyStatsQuietly(hhId)
                _message.value = UndoFinishPolicy.SUCCESS_MESSAGE
            }.onFailure {
                _message.value = UndoFinishPolicy.FAILED_MESSAGE
            }
        }
    }

    // Phase 158: 활동 기록 `되돌리기` — `409` 로 거절돼 버튼을 숨긴 기록 id, 기록마다 한 번 만든 중복 방지 키
    private val _hiddenUndoActivityIds = MutableStateFlow<Set<Long>>(emptySet())
    val hiddenUndoActivityIds: StateFlow<Set<Long>> = _hiddenUndoActivityIds.asStateFlow()
    private val activityUndoKeys = mutableMapOf<Long, String>()

    /**
     * Phase 158: 활동 기록 줄의 `되돌리기`. 기록의 가구가 지금 가구일 때만 보내고(누른 순간의 가구로 고정),
     * 성공하면 `되돌렸어요`, `409` 면 `되돌릴 수 없어요` 와 함께 그 줄 버튼을 숨긴다.
     */
    fun undoFromActivity(log: ActivityLogItem) {
        val itemId = log.entityId ?: return
        val hhId = log.householdId ?: return
        if (offlineBlocked()) return
        launchKeyedAction(ItemActionKeys.item(itemId)) {
            if (!isCurrentHousehold(hhId)) return@launchKeyedAction
            val key = activityUndoKeys.getOrPut(log.id) { IdempotencyKeys.newKey() }
            runCatchingCancellable {
                repository.restoreItem(hhId, itemId, key)
            }.onSuccess {
                activityUndoKeys.remove(log.id)
                refreshActivitiesQuietly(hhId)
                refreshMonthlyStatsQuietly(hhId)
                _message.value = UndoFinishPolicy.SUCCESS_MESSAGE
            }.onFailure { err ->
                val code = (err as? HttpException)?.code()
                if (ActivityUndoEligibility.hideAfterFailure(code)) {
                    activityUndoKeys.remove(log.id)
                    _hiddenUndoActivityIds.update { it + log.id }
                    _message.value = ActivityUndoEligibility.NOT_RESTORABLE_MESSAGE
                } else {
                    _message.value = readableError(err, UndoFinishPolicy.FAILED_MESSAGE)
                }
            }
        }
    }

    /** Phase 154: 수정 창 `잘못 등록했어요 · 삭제` — 서버에서 지우고 기기 목록에서도 뺀다(통계에 남지 않음). */
    fun deleteItem(itemId: Long) {
        if (offlineBlocked()) return
        launchKeyedAction(ItemActionKeys.item(itemId)) {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launchKeyedAction
            runCatchingCancellable { repository.deleteItem(hhId, itemId) }
                .onSuccess {
                    refreshActivitiesQuietly(hhId)
                    _message.value = ItemDeleteText.SUCCESS_MESSAGE
                }
                .onFailure { _message.value = readableError(it, ItemDeleteText.FAILED_MESSAGE) }
        }
    }

    fun login(username: String, password: String) = launchAuthFlow {
        val list = repository.login(username = username, password = password)
        _households.value = list
        ensureNotificationScheduleSynced()
        if (BuildConfig.ENABLE_IN_APP_APK_UPDATER) {
            checkAppUpdate()
        }
        refreshAll(force = false, showIndicator = false)
    }

    fun register(
        username: String,
        password: String,
        nickname: String,
        registrationCode: String,
    ) = launchAuthFlow {
        val list = repository.register(
            username = username,
            password = password,
            nickname = nickname,
            registrationCode = registrationCode,
        )
        _households.value = list
        ensureNotificationScheduleSynced()
        if (BuildConfig.ENABLE_IN_APP_APK_UPDATER) {
            checkAppUpdate()
        }
        refreshAll(force = false, showIndicator = false)
    }

    fun devLogin(nickname: String) = launchAuthFlow {
        val list = repository.devLogin(nickname)
        _households.value = list
        ensureNotificationScheduleSynced()
        if (BuildConfig.ENABLE_IN_APP_APK_UPDATER) {
            checkAppUpdate()
        }
        refreshAll(force = false, showIndicator = false)
    }

    // Phase 205: 설정을 빠르게 두 번 바꾸면 먼저 시작한 예약이 나중에 끝나 옛 시각으로 남을 수 있어 차례로 처리한다
    private val notificationScheduleMutex = kotlinx.coroutines.sync.Mutex()

    private suspend fun ensureNotificationScheduleSynced() = notificationScheduleMutex.withLock {
        val settings = notificationPreferences.getSettings()
        if (settings.enabled) {
            // Phase 52: 예약 시각이 그대로면 KEEP, 바뀌었을 때만 다시 예약
            ExpiryCheckWorker.scheduleDaily(appContext, settings.hour, settings.minute, notificationPreferences)
        } else {
            ExpiryCheckWorker.cancel(appContext, notificationPreferences)
        }
    }

    private fun launchAuthFlow(authBlock: suspend () -> Unit) = viewModelScope.launch {
        if (_isLoginLoading.value) return@launch
        _isLoginLoading.value = true
        try {
            runCatchingCancellable {
                repository.checkServerHealth()
            }.onFailure { err ->
                _message.value = if (err is ServerUnavailableException) {
                    err.userMessage
                } else {
                    "서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요."
                }
                return@launch
            }

            // Phase 64: 아직 처리하지 않은 이전 세션 만료가 있으면 먼저 정리한다 (새 세션을 지우지 않게)
            handlePendingSessionExpiry()
            runCatchingCancellable {
                sessionMutex.withLock { authBlock() }
                _householdRecheck.value = HouseholdRecheckState.Idle
            }.onFailure { err ->
                _message.value = when (err) {
                    is AuthApiException -> err.message
                    else -> readableError(err, "로그인 실패")
                }
            }
        } finally {
            _isLoginLoading.value = false
        }
    }

    fun createHousehold(name: String, createDefaultLocations: Boolean = true) {
        // Phase 72: 느린 네트워크에서 두 번 눌러 가구가 2개 생기지 않게 한다
        if (!householdSetupFlag.tryStart()) return
        viewModelScope.launch {
            try {
                // Phase 111: 실패 문구는 만들기 요청 자체가 실패했을 때만
                val created = runCatchingCancellable { repository.createHousehold(name, createDefaultLocations) }
                    .getOrElse {
                        _message.value = readableError(it, "가구 생성 실패")
                        return@launch
                    }
                finishHouseholdSetup(created, isJoin = false)
            } finally {
                householdSetupFlag.finish()
            }
        }
    }

    fun joinHousehold(code: String) {
        if (!householdSetupFlag.tryStart()) return
        viewModelScope.launch {
            try {
                val joined = runCatchingCancellable { repository.joinHousehold(code) }
                    .getOrElse {
                        _message.value = readableError(it, "초대 참여 실패")
                        return@launch
                    }
                finishHouseholdSetup(joined, isJoin = true)
            } finally {
                householdSetupFlag.finish()
            }
        }
    }

    /**
     * Phase 201: 이미 가구가 있는 상태에서 초대 코드로 다른 가구에 참여한다. 참여하면 그 가구로 바뀐다
     * (가구 전환과 같이 이전 가구의 화면 상태를 비운다). [onResult]: 성공 `null`, 실패면 창에 보일 문구.
     */
    fun joinOtherHousehold(code: String, onResult: (String?) -> Unit) {
        if (offlineBlocked(onResult)) return
        if (!householdSetupFlag.tryStart()) return
        viewModelScope.launch {
            try {
                val previous = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
                // 저장소가 참여한 가구를 현재 가구로 저장한다
                val joined = runCatchingCancellable { repository.joinHousehold(code) }
                    .getOrElse {
                        val text = readableError(it, JoinOtherHousehold.FALLBACK_ERROR)
                        // Phase 204: 화면이 다시 만들어져(회전) 창이 결과를 받지 못해도 이유가 보이게 한다
                        _message.value = text
                        onResult(text)
                        return@launch
                    }
                if (joined.id != previous) {
                    resetHouseholdScopedState()
                    runCatching { NotificationHelper.cancelExpirySummary(appContext) }
                }
                finishHouseholdSetup(joined, isJoin = true)
                _message.value = JoinOtherHousehold.successMessage(joined.name)
                onResult(null)
            } finally {
                householdSetupFlag.finish()
            }
        }
    }

    /**
     * Phase 111: 가구 만들기·참여가 성공한 뒤의 후속 작업. 사용자 정보 조회가 실패해도 가구는 이미 선택돼 있으므로
     * 실패 문구 대신 부드러운 안내만 보이고, 만든·참여한 가구를 목록에 넣은 채 새로고침을 이어 간다.
     */
    private suspend fun finishHouseholdSetup(household: HouseholdInfo, isJoin: Boolean) {
        runCatchingCancellable { repository.fetchAndSelectHousehold() }
            .onSuccess { _households.value = it }
            .onFailure {
                _households.value = HouseholdSetupFollowUp.withHousehold(_households.value, household)
                _message.value = HouseholdSetupFollowUp.message(isJoin)
            }
        runCatchingCancellable { ensureNotificationScheduleSynced() }
        refreshAll(force = false, showIndicator = false)
    }

    fun refreshAll(force: Boolean = true, showIndicator: Boolean = false) {
        viewModelScope.launch {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
            if (!force && refreshJob?.isActive == true && activeRefreshHouseholdId == hhId) {
                return@launch
            }
            refreshJob?.cancel()
            activeRefreshHouseholdId = hhId
            refreshJob = viewModelScope.launch {
                if (showIndicator) {
                    _isRefreshing.value = true
                }
                try {
                    runCatching { ensureNotificationScheduleSynced() }
                    var coreFailureReason: String? = null
                    var membershipChanged = false
                    try {
                        // Phase 139: 이 시각 전에 실패로 끝난 중복 방지 키는 목록을 받은 뒤 버린다
                        val syncStartedAtMs = System.currentTimeMillis()
                        // 1단계: 냉장고·장보기 핵심 데이터만 병렬 동기화 (개별 10초 / 전체 12초 하드 타임아웃)
                        withTimeout(CORE_REFRESH_TIMEOUT_MS) {
                            supervisorScope {
                                val householdsDeferred = async {
                                    runStepWithTimeout { repository.getFullHouseholds() }
                                }
                                val locationsDeferred = async {
                                    runStepWithTimeout { repository.syncLocations(hhId) }
                                }
                                val itemsDeferred = async {
                                    runStepWithTimeout { repository.syncItems(hhId) }
                                }
                                val categoriesDeferred = async {
                                    runStepWithTimeout { repository.getCategories(hhId) }
                                }
                                val shoppingDeferred = async {
                                    runStepWithTimeout { repository.getShoppingItems(hhId) }
                                }

                                val householdsResult = householdsDeferred.await()
                                val locResult = locationsDeferred.await()
                                val itemsResult = itemsDeferred.await()
                                val categoriesResult = categoriesDeferred.await()
                                val shoppingResult = shoppingDeferred.await()

                                recordStepTimeoutIfNeeded("households", householdsResult)
                                recordStepTimeoutIfNeeded("locations", locResult)
                                recordStepTimeoutIfNeeded("items", itemsResult)
                                recordStepTimeoutIfNeeded("categories", categoriesResult)
                                recordStepTimeoutIfNeeded("shopping", shoppingResult)

                                // Phase 139: 목록을 받았으면 사용자가 결과를 보고 다시 만들 수 있으니 그 전에 실패한 키를 버린다
                                if (locResult.isSuccess) dropSettledSubmissionKeys(SubmissionScopes.LOCATION_PREFIXES, syncStartedAtMs)
                                if (itemsResult.isSuccess) dropSettledSubmissionKeys(SubmissionScopes.ITEM_PREFIXES, syncStartedAtMs)
                                if (shoppingResult.isSuccess) {
                                    dropSettledSubmissionKeys(SubmissionScopes.SHOPPING_PREFIXES, syncStartedAtMs)
                                }

                                // Phase 84: 가구 목록에 현재 가구가 없거나 동기화가 403 이면(내보내짐) 가구를 다시 확인한다
                                val forbidden = isForbidden(locResult.exceptionOrNull()) ||
                                    isForbidden(itemsResult.exceptionOrNull())
                                val membershipList = if (forbidden) {
                                    runStepWithTimeout { repository.getFullHouseholds() }.getOrNull()
                                } else {
                                    householdsResult.getOrNull()
                                }
                                if (membershipList != null && applyHouseholdMembership(hhId, membershipList)) {
                                    membershipChanged = true
                                    return@supervisorScope
                                }

                                val firstCoreError = locResult.exceptionOrNull() ?: itemsResult.exceptionOrNull()
                                if (firstCoreError != null) {
                                    coreFailureReason = formatSyncFailureReason(firstCoreError)
                                }
                            }
                        }
                    } catch (err: TimeoutCancellationException) {
                        diagnosticLogStore.record(
                            method = "SYNC",
                            path = "/api/v1/households/$hhId/*",
                            errorKind = DiagnosticErrorKind.TIMEOUT,
                            elapsedMs = CORE_REFRESH_TIMEOUT_MS,
                            summary = "핵심 데이터 동기화가 ${CORE_REFRESH_TIMEOUT_MS / 1000}초를 초과해 중단됐어요.",
                            stage = "refresh_all_core",
                            errorType = "TimeoutCancellationException",
                            hint = DiagnosticSummaries.exceptionHint(err), // Phase 101: 앱 예외만 원문, 그 밖은 종류·호스트 가림
                        )
                        coreFailureReason = "서버 응답이 12초 이상 지연되어 저장해 둔 내용을 보여 드리고 있어요."
                    }

                    if (membershipChanged) {
                        // 가구를 바꿨거나 가구 선택 단계로 보냈다 — 이전 가구의 오류·보조 데이터는 반영하지 않는다
                        return@launch
                    }
                    if (!isCurrentHousehold(hhId)) return@launch
                    if (coreFailureReason != null) {
                        _syncError.value = coreFailureReason
                        _message.value = "동기화 실패 (오프라인 캐시 표시 중)"
                    } else {
                        _syncError.value = null
                    }
                } finally {
                    _isRefreshing.value = false
                    if (activeRefreshHouseholdId == hhId) {
                        activeRefreshHouseholdId = null
                    }
                }

                // 2단계: 보조 데이터(활동 이력·통계·구성원 수·AI 메뉴)는 메인 로딩을 막지 않고 백그라운드 병렬 갱신
                launchSecondaryRefresh(hhId)
            }
        }
    }

    private fun launchSecondaryRefresh(hhId: Long) {
        secondaryRefreshJob?.cancel()
        secondaryRefreshJob = viewModelScope.launch {
            supervisorScope {
                // Phase 84: 응답이 늦게 와 그사이 가구를 바꿨으면 이전 가구 값을 새 가구 화면에 쓰지 않는다
                async {
                    runStepWithTimeout {
                        val count = repository.getMembersCount(hhId)
                        householdCheck.ifCurrent(hhId) { _memberCount.value = count }
                    }
                }
                async {
                    runStepWithTimeout {
                        val list = repository.getActivities(hhId)
                        householdCheck.ifCurrent(hhId) { _activities.value = list }
                    }
                }
                async {
                    runStepWithTimeout {
                        val month = YearMonth.from(kstToday.today.value)
                        val stats = repository.getMonthlyItemStats(hhId)
                        householdCheck.ifCurrent(hhId) { setMonthlyStats(stats, month) }
                    }
                }
                async {
                    runStepWithTimeout {
                        val token = menuListFreshness.requestToken()
                        val settledFeedback = menuFeedbackQueue.settledSnapshot()
                        val list = repository.getMenuRecommendations(hhId)
                        householdCheck.ifCurrent(hhId) {
                            _menuRecommendations.value = menuListFreshness.merge(list, _menuRecommendations.value, token)
                            onMenuListRefreshed(hhId, list, settledFeedback)
                        }
                    }
                }
                async {
                    runStepWithTimeout {
                        val status = repository.getAiMenuStatus(hhId)
                        householdCheck.ifCurrent(hhId) { _aiMenuStatus.value = status }
                    }
                }
                async {
                    runStepWithTimeout {
                        val usage = repository.getAiMenuUsage(hhId)
                        householdCheck.ifCurrent(hhId) { _aiUsage.value = usage }
                    }
                }
                if (BuildConfig.ENABLE_IN_APP_APK_UPDATER) {
                    async {
                        runStepWithTimeout {
                            repository.checkAppUpdate()?.let { info ->
                                // Phase 190: `나중에`로 닫은 버전은 새로고침할 때마다 다시 띄우지 않는다
                                if (AppUpdateDismissal.shouldShow(info.isForceUpdate, info.latestVersionCode, dismissedUpdateVersionCode)) {
                                    _appUpdateInfo.value = info
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun isForbidden(err: Throwable?): Boolean = (err as? HttpException)?.code() == 403

    /**
     * Phase 84: 가구 목록을 반영하고, 현재 가구([hhId])가 목록에 없으면(내보내짐·삭제) 그 가구의 저장된 목록을 지운 뒤
     * 다른 가구로 바꾸거나(첫 가구) 남은 가구가 없으면 가구 선택 단계로 보낸다. 가구를 바꿨으면 `true`.
     * 그사이 사용자가 다른 가구로 바꿨으면 목록만 반영한다.
     */
    private suspend fun applyHouseholdMembership(hhId: Long, households: List<HouseholdInfo>): Boolean {
        _households.value = households
        if (!isCurrentHousehold(hhId)) return false
        return when (val decision = HouseholdMembershipDecision.decide(hhId, households)) {
            HouseholdMembershipDecision.Keep -> false
            is HouseholdMembershipDecision.SwitchTo -> {
                runCatchingCancellable { repository.forgetHousehold(hhId) }
                _message.value = REMOVED_FROM_HOUSEHOLD_SWITCHED_MESSAGE
                switchHousehold(decision.householdId)
                true
            }
            HouseholdMembershipDecision.NoHousehold -> {
                runCatchingCancellable { repository.forgetHousehold(hhId) }
                tokenStorage.clearCurrentHouseholdId()
                resetHouseholdScopedState()
                _message.value = REMOVED_FROM_HOUSEHOLD_NO_HOUSEHOLD_MESSAGE
                true
            }
        }
    }

    private suspend fun <T> runStepWithTimeout(
        timeoutMs: Long = STEP_REFRESH_TIMEOUT_MS,
        block: suspend () -> T,
    ): Result<T> {
        return try {
            Result.success(withTimeout(timeoutMs) { block() })
        } catch (err: TimeoutCancellationException) {
            Result.failure(err)
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            Result.failure(err)
        }
    }

    private fun recordStepTimeoutIfNeeded(stepName: String, result: Result<*>) {
        val err = result.exceptionOrNull()
        if (err is TimeoutCancellationException) {
            diagnosticLogStore.record(
                method = "SYNC",
                path = "/api/v1/$stepName",
                errorKind = DiagnosticErrorKind.TIMEOUT,
                elapsedMs = STEP_REFRESH_TIMEOUT_MS,
                summary = "$stepName 동기화 응답이 ${STEP_REFRESH_TIMEOUT_MS / 1000}초를 초과했어요.",
                stage = "refresh_all:$stepName",
                errorType = "TimeoutCancellationException",
                hint = DiagnosticSummaries.exceptionHint(err), // Phase 101: 앱 예외만 원문, 그 밖은 종류·호스트 가림
            )
        }
    }

    private fun formatSyncFailureReason(err: Throwable): String {
        return when (err) {
            is TimeoutCancellationException, is SocketTimeoutException ->
                "서버 응답이 지연되어 저장해 둔 내용을 보여 드리고 있어요."
            is IOException ->
                "네트워크 연결을 확인해 주세요. (오프라인 캐시 표시 중)"
            is HttpException ->
                repository.extractErrorMessage(err)
                    ?: "서버 오류가 발생했어요 (HTTP ${err.code()})."
            // Phase 72: 예외 원문(영문·내부 정보)을 보여 주지 않는다
            else -> SYNC_FAILURE_FALLBACK
        }
    }

    companion object {
        private const val LAUNCH_HEALTH_TIMEOUT_MS = 8_000L
        private const val STEP_REFRESH_TIMEOUT_MS = 10_000L
        private const val CORE_REFRESH_TIMEOUT_MS = 12_000L

        /**
         * Phase 58: AI 메뉴 비동기 작업 폴링. 서버 작업 전체 제한 시간(`AI_MENU_JOB_DEADLINE_SECONDS`, 기본 240초)보다
         * 짧게 포기하면, 서버에서는 성공해 하루 횟수가 차감됐는데 화면에는 시간 초과로 보였다. 기본 제한 시간 + 여유 20초.
         */
        private const val MENU_POLL_INTERVAL_MS = 2_000L
        private const val MENU_POLL_MAX_ATTEMPTS = 130
        private const val RECONNECT_SYNC_DELAY_MS = 1_500L
        internal const val SYNC_FAILURE_FALLBACK = "동기화에 실패해 저장해 둔 내용을 보여 드리고 있어요."
        internal const val SESSION_EXPIRED_MESSAGE = "로그인이 만료되었어요. 다시 로그인해 주세요."

        /** Phase 96: 업데이트 정보를 다시 받지 못했을 때 */
        internal const val APP_UPDATE_RECHECK_FAILED_MESSAGE = "업데이트 정보를 확인하지 못했어요. 연결을 확인한 뒤 다시 시도해 주세요."

        /** Phase 84: 자정 직후 확인이 KST 날짜 경계보다 조금 늦게 실행되도록 더하는 여유 */
        private const val MIDNIGHT_TICK_SLACK_MS = 1_000L
        internal const val HOUSEHOLD_RECHECK_FAILED_MESSAGE =
            "우리집 정보를 확인하지 못했어요. 연결을 확인한 뒤 다시 확인해 주세요."
        internal const val REMOVED_FROM_HOUSEHOLD_SWITCHED_MESSAGE =
            "이전 우리집에 더 이상 참여하고 있지 않아 다른 우리집으로 바꿨어요."
        internal const val REMOVED_FROM_HOUSEHOLD_NO_HOUSEHOLD_MESSAGE =
            "우리집에 더 이상 참여하고 있지 않아요. 새 우리집을 만들거나 초대 코드로 참여해 주세요."
    }

    fun switchHousehold(householdId: Long) = viewModelScope.launch {
        if (tokenStorage.getCurrentHouseholdId() == householdId) return@launch
        // Phase 72: 새 가구 id 를 먼저 저장한다. 이후 도착한 이전 가구 결과는 isCurrentHousehold 에서 걸러지고,
        // 그 전에 도착한 결과는 아래에서 비운다(저장 뒤 비우기까지 중단 지점 없음).
        tokenStorage.saveCurrentHouseholdId(householdId)
        resetHouseholdScopedState()
        // Phase 100: 이전 가구 품목이 적힌 요약 알림을 지운다
        runCatching { NotificationHelper.cancelExpirySummary(appContext) }
        refreshAll(force = false, showIndicator = false)
        // Phase 115: 돌아온 가구에 진행 중이던 추천이 남아 있으면 이어서 확인한다(진행 카드 복원)
        if (Phase115HouseholdSwitchResume.shouldResume(pendingMenuRecommendation.resumeIdFor(householdId), _isGeneratingMenu.value)) {
            resumePendingMenuRecommendationOnStart()
        }
    }

    /**
     * 가구 전환·가구에서 내보내짐 공통: 진행 중인 새로고침·메뉴 확인을 취소하고 가구별 화면 상태를 비운다.
     * Phase 84: 진행 중인 핵심 새로고침([refreshJob])도 바로 취소한다(이전 가구 결과가 늦게 반영되지 않게).
     */
    private fun resetHouseholdScopedState() {
        refreshJob?.cancel()
        refreshJob = null
        activeRefreshHouseholdId = null
        _isRefreshing.value = false
        secondaryRefreshJob?.cancel()
        secondaryRefreshJob = null
        menuPollingJob?.cancel()
        menuPollingJob = null
        _syncError.value = null
        _isGeneratingMenu.value = false
        _menuGenerationStage.value = null
        _inviteCode.value = null
        _memberCount.value = null
        clearMonthlyStats()
        _readdPromptItem.value = null
        _activities.value = emptyList()
        clearPhase208State()
        _menuRecommendations.value = emptyList()
        _menuReplaceState.value = MenuReplaceState() // Phase 270
        // Phase 272: 다른 가구의 메뉴를 가리키는 알림·표시가 남지 않게 비운다
        _menuFollowUpPrompt.value = null
        _catalogCreatedMenuRecommendationId.value = null
        catalogLoadSeq += 1
        _catalogPickState.value = CatalogPickState()
        _aiMenuStatus.value = null
        _lastMenuError.value = null
        _menuGenerationStartedAtMs.value = null
        _latestCompletedMenuRecommendationId.value = null
        _aiUsage.value = null
        _freeQuotaNotice.value = null
        menuListFreshness.reset()
        addItemDraft.reset()
        addItemDraft.keepAdding = false
        // Phase 120: 이전 가구 사진 메모리 캐시·실패 주소 기억을 비운다
        RemoteImageCache.clear()
    }

    fun updateHouseholdName(newName: String) = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return@launch
        runCatchingCancellable {
            val updated = repository.updateHouseholdName(hhId, trimmed)
            _households.value = _households.value.map { if (it.id == updated.id) updated else it }
            _message.value = "냉장고 이름을 변경했어요."
        }.onFailure { _message.value = readableError(it, "냉장고 이름 변경에 실패했어요.") }
    }

    /**
     * Phase 93: 프로필 시트 저장. 닉네임·냉장고 이름을 차례로 바꾸고 결과를 한 안내로 합쳐 [onResult] 로 알린다
     * (성공 `null`, 하나라도 실패하면 시트에 보여 줄 문구). 화면은 성공했을 때만 시트를 닫는다.
     */
    fun updateProfile(
        nickname: String?,
        householdName: String?,
        onResult: (error: String?) -> Unit = {},
    ) = viewModelScope.launch {
        val nick = nickname?.trim()?.takeIf { it.isNotEmpty() }
        val hhName = householdName?.trim()?.takeIf { it.isNotEmpty() }
        val nickResult: ProfileStepResult? = nick?.let {
            runCatchingCancellable { repository.updateNickname(it) }.fold(
                onSuccess = { ProfileStepResult.Success },
                onFailure = { e -> ProfileStepResult.Failure(readableError(e, "닉네임 변경에 실패했어요.")) },
            )
        }
        val hhResult: ProfileStepResult? = hhName?.let { name ->
            val hhId = tokenStorage.getCurrentHouseholdId()
            if (hhId == null) {
                ProfileStepResult.Failure(ProfileSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            } else {
                runCatchingCancellable {
                    val updated = repository.updateHouseholdName(hhId, name)
                    _households.value = _households.value.map { if (it.id == updated.id) updated else it }
                }.fold(
                    onSuccess = { ProfileStepResult.Success },
                    onFailure = { e -> ProfileStepResult.Failure(readableError(e, "냉장고 이름 변경에 실패했어요.")) },
                )
            }
        }
        val outcome = ProfileSaveOutcome.combine(nickResult, hhResult)
        outcome.message?.let { _message.value = it }
        onResult(outcome.error)
    }

    /**
     * Phase 116: 저장 요청(장보기 추가·수정, 카테고리·장소 추가·수정)의 진행 중 표시와 마지막 결과.
     * 화면 회전 뒤 다시 만든 창도 이것으로 저장 버튼을 막고, 결과가 오면 닫히거나 문구를 보여 준다.
     */
    private val saveRequests = SaveRequestTracker()
    val inFlightSaves: StateFlow<Set<String>> = saveRequests.inFlight
    val saveResults: StateFlow<Map<String, SaveResult>> = saveRequests.results

    /** Phase 116: 화면이 결과를 반영한 뒤 지운다. */
    fun consumeSaveResult(key: String, token: Long) = saveRequests.consume(key, token)

    /**
     * Phase 116: [key] 가 진행 중이면 무시하고(두 번째 저장 방지), 아니면 [block] 을 실행한다. [block] 은
     * `report` 로 결과를 한 번 알린다 — 진행 중 표시를 풀고 결과를 남긴 뒤 [onResult] 도 부른다.
     * 알리지 못하고 끝나면(취소) 진행 중 표시만 푼다.
     */
    private fun launchSave(
        key: String,
        onResult: (error: String?) -> Unit,
        block: suspend (report: (error: String?) -> Unit) -> Unit,
    ) {
        val token = saveRequests.tryStart(key) ?: return
        viewModelScope.launch {
            var reported = false
            val report: (String?) -> Unit = { error ->
                if (!reported) {
                    reported = true
                    saveRequests.finish(key, token, error)
                    onResult(error)
                }
            }
            try {
                block(report)
            } finally {
                if (!reported) saveRequests.abandon(key, token)
            }
        }
    }

    /** Phase 114: [onResult] 로 결과를 알린다(성공 `null`, 실패 문구). 화면은 성공했을 때만 창을 닫는다. */
    fun createCategory(
        name: String,
        icon: String?,
        colorHex: String?,
        onResult: (error: String?) -> Unit = {},
    ) = launchSave(SaveKeys.CATEGORY_CREATE, onResult) { report ->
        val hhId = tokenStorage.getCurrentHouseholdId()
        if (hhId == null) {
            report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            return@launchSave
        }
        if (offlineBlocked(report)) return@launchSave
        runCatchingCancellable {
            repository.createCategory(hhId, name = name, icon = icon, colorHex = colorHex)
            report(null)
            refreshAfterChange(hhId, categories = true)
            _message.value = "카테고리를 추가했어요."
        }.onFailure {
            val text = readableError(it, "카테고리 추가에 실패했어요.")
            _message.value = text
            report(text)
        }
    }

    fun updateCategory(
        categoryId: Long,
        name: String?,
        icon: String?,
        colorHex: String?,
        sortOrder: Int? = null,
        // Phase 114: 결과 콜백(성공 `null`, 실패 문구)
        onResult: (error: String?) -> Unit = {},
    ) = launchSave(SaveKeys.categoryUpdate(categoryId), onResult) { report ->
        val hhId = tokenStorage.getCurrentHouseholdId()
        if (hhId == null) {
            report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            return@launchSave
        }
        if (offlineBlocked(report)) return@launchSave
        runCatchingCancellable {
            repository.updateCategory(
                householdId = hhId,
                categoryId = categoryId,
                name = name,
                icon = icon,
                colorHex = colorHex,
                sortOrder = sortOrder,
            )
            report(null)
            refreshAfterChange(hhId, categories = true)
            _message.value = "카테고리를 수정했어요."
        }.onFailure {
            val text = readableError(it, "카테고리 수정에 실패했어요.")
            _message.value = text
            report(text)
        }
    }

    /** Phase 88: 순서 바꾸기 진행 중 연타 방지(카테고리·장소 공용 — 하나씩 처리). */
    private val reorderFlag = InFlightFlag()
    val isReordering: StateFlow<Boolean> = reorderFlag.active

    /**
     * Phase 88: 화면 순서대로 0부터 다시 매기며 두 카테고리 자리를 바꾸고, 정렬 순서가 바뀐 것만 보낸다
     * (같은 순서끼리 값만 맞바꾸면 반대로 움직이던 문제). 진행 중이면 무시하고, 끝나면(실패해도) 목록을 다시 받는다.
     */
    fun swapCategoryOrder(first: HouseholdCategory, second: HouseholdCategory) = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        if (!reorderFlag.tryStart()) return@launch
        try {
            val siblings = categories.value.takeIf { list -> list.any { it.id == first.id } }
                ?: listOf(first, second)
            val changes = SiblingReorder.swapAndRenumber(
                siblings.map { SiblingReorder.Entry(it.id, it.sortOrder) },
                first.id,
                second.id,
            )
            runCatchingCancellable {
                changes.forEach { (id, order) -> repository.updateCategory(hhId, id, sortOrder = order) }
            }.onFailure { _message.value = readableError(it, "카테고리 순서 변경에 실패했어요.") }
            // 일부만 저장됐어도 서버 순서로 맞춘다
            runCatchingCancellable { repository.getCategories(hhId) }
        } finally {
            reorderFlag.finish()
        }
    }

    fun deleteCategory(categoryId: Long, moveToCode: String?) {
        if (offlineBlocked()) return
        // Phase 138: 진행 중이면 다시 보내지 않고, 연결 오류면 `다시 시도`(이미 지워졌으면 `404` 성공)
        launchKeyedAction(ItemActionKeys.categoryDelete(categoryId)) {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launchKeyedAction
            runCatchingCancellable {
                repository.deleteCategory(hhId, categoryId, moveToCode)
                refreshAfterChange(hhId, categories = true, shopping = true)
                _message.value = "카테고리를 삭제했어요."
            }.onFailure {
                reportActionFailure(it, "카테고리 삭제에 실패했어요.") { deleteCategory(categoryId, moveToCode) }
            }
        }
    }

    fun createLocation(
        parentId: Long?,
        name: String,
        storageType: String = "CUSTOM",
        icon: String? = null,
        // Phase 88: 보내지 않으면 서버가 같은 상위의 마지막 순서 + 1 로 정한다(Phase 86)
        sortOrder: Int? = null,
        // Phase 114: 결과 콜백(성공 `null`, 실패 문구) — 화면은 성공했을 때만 창을 닫는다
        onResult: (error: String?) -> Unit = {},
    ) = launchSave(SaveKeys.LOCATION_CREATE, onResult) { report ->
        val hhId = tokenStorage.getCurrentHouseholdId()
        if (hhId == null) {
            report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            return@launchSave
        }
        if (offlineBlocked(report)) return@launchSave
        // Phase 138: 같은 내용으로 다시 시도하면 같은 중복 방지 키(시간 초과 뒤 다시 눌러도 장소가 두 번 생기지 않음)
        val scope = SubmissionScopes.LOCATION_CREATE
        val idempotencyKey = submissionKeys.keyFor(scope, listOf(hhId, parentId, name.trim(), storageType, icon, sortOrder))
        runCatchingCancellable {
            repository.createLocation(hhId, parentId, name, storageType, icon, sortOrder, idempotencyKey)
            submissionKeys.succeeded(scope)
            report(null)
            refreshActivitiesQuietly(hhId)
            _message.value = "보관 장소를 추가했어요."
        }.onFailure {
            submissionKeys.failed(scope, errorCodeOf(it))
            val text = readableError(it, "보관 장소 추가에 실패했어요.", isCreate = true)
            _message.value = text
            report(text)
        }
    }

    fun updateLocation(
        locationId: Long,
        parentId: Long?,
        changeParent: Boolean,
        name: String?,
        storageType: String?,
        icon: String?,
        sortOrder: Int? = null,
        // Phase 114: 결과 콜백(성공 `null`, 실패 문구)
        onResult: (error: String?) -> Unit = {},
    ) = launchSave(SaveKeys.locationUpdate(locationId), onResult) { report ->
        val hhId = tokenStorage.getCurrentHouseholdId()
        if (hhId == null) {
            report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            return@launchSave
        }
        if (offlineBlocked(report)) return@launchSave
        runCatchingCancellable {
            repository.updateLocation(
                householdId = hhId,
                locationId = locationId,
                request = UpdateLocationRequest(
                    // Phase 136: 부모는 바꿀 때만 보낸다(서버는 `parent_id` 가 있으면 부모를 바꿈 — 다른 가족의 이동을 되돌리지 않게)
                    parentId = parentId.takeIf { changeParent },
                    changeParent = changeParent,
                    name = name?.trim()?.takeIf { it.isNotEmpty() },
                    storageType = storageType,
                    // Phase 88: null = 그대로, "" = 지움(기본 아이콘), 그 밖 = 새 아이콘 ([LocationIconChange])
                    icon = icon?.trim(),
                    sortOrder = sortOrder,
                ),
            )
            report(null)
            refreshActivitiesQuietly(hhId)
            _message.value = "보관 장소를 수정했어요."
        }.onFailure {
            val text = readableError(it, "보관 장소 수정에 실패했어요.")
            _message.value = text
            report(text)
        }
    }

    /** Phase 88: [swapCategoryOrder] 와 같은 규칙으로 같은 상위 장소 안에서 순서를 바꾼다. */
    fun swapLocationOrder(first: StorageLocationNode, second: StorageLocationNode) = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        if (!reorderFlag.tryStart()) return@launch
        try {
            val current = flatLocations.value
            val parentId = current.find { it.id == first.id }?.parentId ?: first.parentId
            val siblings = current.filter { it.parentId == parentId }
                .takeIf { list -> list.any { it.id == first.id } && list.any { it.id == second.id } }
                ?: listOf(first, second)
            val changes = SiblingReorder.swapAndRenumber(
                siblings.map { SiblingReorder.Entry(it.id, it.sortOrder) },
                first.id,
                second.id,
            )
            runCatchingCancellable {
                changes.forEach { (id, order) ->
                    repository.updateLocation(hhId, id, UpdateLocationRequest(sortOrder = order), syncAfter = false)
                }
            }.onFailure { _message.value = readableError(it, "정렬 순서 변경에 실패했어요.") }
            // 일부만 저장됐어도 서버 순서로 맞춘다
            runCatchingCancellable { repository.refreshLocationsAndItems(hhId) }
        } finally {
            reorderFlag.finish()
        }
    }

    /**
     * Phase 88: `409 LOCATION_NOT_EMPTY`(그사이 하위 장소·품목이 생김)면 목록을 다시 받고 [onNotEmpty] 를 불러
     * 삭제 방식(옮기기·함께 삭제)을 다시 고르게 한다. `409 LAST_LOCATION` 은 마지막 장소라 지울 수 없다고 안내한다.
     */
    fun deleteLocation(
        locationId: Long,
        strategy: String = "restrict",
        moveToLocationId: Long? = null,
        onNotEmpty: () -> Unit = {},
    ) {
        if (offlineBlocked()) return
        // Phase 138: 진행 중이면 다시 보내지 않고, 연결 오류면 `다시 시도`(이미 지워졌으면 `404` 성공)
        launchKeyedAction(ItemActionKeys.locationDelete(locationId)) {
            deleteLocationNow(locationId, strategy, moveToLocationId, onNotEmpty)
        }
    }

    private suspend fun deleteLocationNow(
        locationId: Long,
        strategy: String,
        moveToLocationId: Long?,
        onNotEmpty: () -> Unit,
    ) {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return
        runCatchingCancellable {
            repository.deleteLocation(hhId, locationId, strategy, moveToLocationId)
            refreshActivitiesQuietly(hhId)
            _message.value = "보관 장소를 삭제했어요."
        }.onFailure { err ->
            val http = err as? HttpException
            val body = http?.let { repository.extractErrorBody(it) }
            when (LocationDeleteFailure.classify(http?.code(), body?.code)) {
                LocationDeleteFailure.NOT_EMPTY -> {
                    runCatchingCancellable { repository.refreshLocationsAndItems(hhId) }
                    if (isCurrentHousehold(hhId)) {
                        _message.value = LocationDeleteFailure.NOT_EMPTY_MESSAGE
                        onNotEmpty()
                    }
                }
                LocationDeleteFailure.LAST_LOCATION -> {
                    runCatchingCancellable { repository.refreshLocationsAndItems(hhId) }
                    _message.value = LocationDeleteFailure.LAST_LOCATION_MESSAGE
                }
                LocationDeleteFailure.OTHER ->
                    reportActionFailure(err, "보관 장소 삭제에 실패했어요.") {
                        deleteLocation(locationId, strategy, moveToLocationId, onNotEmpty)
                    }
            }
        }
    }

    /**
     * Phase 27: `새 품목 등록` 시트의 작성 중 초안. 시트 닫힘·탭 이동·목록 갱신에도 유지되며
     * 등록 성공·초기화·로그아웃·가구 전환 시에만 비운다.
     */
    val addItemDraft = AddItemDraftState()

    init {
        // Phase 94: 프로세스 종료 뒤 되살린 초안(붙여 넣은 답변·대기열·입력값, 사진 제외)을 채우고,
        // 저장할 때마다 지금 초안을 JSON 으로 넘긴다(100KB 를 넘으면 답변·대기열을 빼고, 그래도 넘으면 저장 안 함)
        AddItemDraftSaved.attach(savedStateHandle, addItemDraft)
        // Phase 131: 대기열이 끝나거나 초안을 비우면 챗봇에 보낸 공유 사본을 지운다
        addItemDraft.onAiShareFileReleased = { path ->
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { AiShareFiles.delete(appContext.cacheDir, path) }
            }
        }
    }

    /**
     * Phase 131: 등록 성공 뒤 `냉장고` 탭으로 옮기라는 요청 번호(0 은 요청 없음). 화면이 옮긴 뒤
     * [consumeGoToFridgeRequest] 로 비우므로 회전해도 다시 옮기지 않는다.
     */
    private val _goToFridgeRequest = MutableStateFlow(0)
    val goToFridgeRequest: StateFlow<Int> = _goToFridgeRequest.asStateFlow()

    fun consumeGoToFridgeRequest(request: Int) {
        _goToFridgeRequest.compareAndSet(request, 0)
    }

    private fun requestGoToFridgeAfterRegister(queueRemaining: Int) {
        _goToFridgeRequest.update {
            AfterRegisterNavigation.nextRequest(
                it,
                AfterRegisterNavigation.shouldGoToFridge(queueRemaining, addItemDraft.keepAdding),
            )
        }
    }

    /**
     * Phase 131: `사진 찍고 AI에 보내기`·`앨범 사진으로 AI에 보내기`. 한 장으로
     * (1) 챗봇에 보낼 공유 사본(`cache/ai_share`)을 만들어 화면에 공유 요청을 남기고
     * (2) Phase 108 압축으로 품목 사진을 넣는다(붙여 넣은 답을 채워도 유지, 대기열 품목에도 다시 씀).
     */
    fun shareDraftPhotoToAi(uri: Uri, tempFilePath: String?) {
        val generation = addItemDraft.beginAiSharePhotoPick()
        addItemDraft.photoError = null
        addItemDraft.importError = null
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            PhotoPickRun.run(
                compress = {
                    // 촬영 임시 파일을 지우기 전에 공유 사본부터 만든다
                    val shareFile = withContext(Dispatchers.IO) {
                        runCatchingCancellable { AiShareFiles.createShareCopy(appContext, uri) }.getOrNull()
                    }
                    if (shareFile != null) {
                        // Phase 135: 사본을 만드는 사이 초기화·다시 고르기를 했으면 붙이지 않고 지운다
                        addItemDraft.attachAiShareFileIfCurrent(generation, shareFile.absolutePath)
                    } else if (addItemDraft.isAiSharePickCurrent(generation)) {
                        addItemDraft.importNotice = null
                        addItemDraft.importError = AiShareFlow.PREPARE_FAILED
                    }
                    withContext(Dispatchers.IO) { ImageCompressor.compressFromUri(appContext, uri) }
                },
                deleteTemp = { if (!tempFilePath.isNullOrBlank()) File(tempFilePath).delete() },
                accept = { photos ->
                    if (addItemDraft.acceptAiSharePhotos(generation, photos)) addItemDraft.photoError = null
                },
                release = { addItemDraft.finishAiSharePhotoPick(generation) },
                onError = { message -> addItemDraft.photoError = message },
            )
        }
    }

    /**
     * Phase 108: 등록 탭에서 고른 사진([uri], 카메라 촬영본이면 [tempFilePath])을 뷰모델 범위에서 압축해 초안에 넣는다.
     * 화면 범위에서 돌리면 압축 중 회전·탭 전환으로 작업이 취소돼 `압축 중` 표시가 남고 `등록하기`가 영영 꺼졌다.
     * 성공·실패·취소 어느 길이든 표시를 내리고 임시 파일을 지운다([PhotoPickRun]).
     */
    fun compressDraftPhoto(uri: Uri, tempFilePath: String?) {
        // Phase 79·88: 압축 중 `초기화`·지우기·다시 고르기가 있으면 늦게 끝난 결과는 버린다
        val generation = addItemDraft.beginPhotoPick()
        addItemDraft.photoError = null
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            PhotoPickRun.run(
                compress = { withContext(Dispatchers.IO) { ImageCompressor.compressFromUri(appContext, uri) } },
                deleteTemp = { if (!tempFilePath.isNullOrBlank()) File(tempFilePath).delete() },
                accept = { photos ->
                    if (addItemDraft.acceptCompressedPhotos(generation, photos)) addItemDraft.photoError = null
                },
                release = { addItemDraft.finishPhotoPick(generation) },
                onError = { message -> addItemDraft.photoError = message },
            )
        }
    }

    fun createItem(
        request: CreateItemRequest,
        photos: CompressedItemPhotos? = null,
    ) {
        // 요청 중 중복 등록 방지
        // Phase 108: 첫 일시 중단(저장소 읽기) 전에 `등록 중`을 켜야 빠른 두 번 누름이 두 품목을 만들지 않는다
        if (addItemDraft.isSubmitting) return
        // Phase 138: 오프라인이면 보내지 않고 등록 버튼 위에 바로 안내한다
        OfflineWriteGuard.blockMessage(isOnline.value)?.let { text ->
            addItemDraft.submitError = text
            _message.value = text
            return
        }
        if (!DraftSubmitGate.tryBegin(addItemDraft)) return
        // Phase 187: `한 번에 등록`에서 기존 품목에 더하는 요청으로 이미 보낸 품목은 새 품목으로 또 보내지 않는다
        val pinnedForCreate = usablePinnedAttempt()
        val createDecision = PinnedAttemptGuard.forCreate(pinnedForCreate != null, pinnedForCreate?.lotTargetId)
        if (createDecision is PinnedAttemptGuard.Decision.Block) {
            DraftSubmitGate.abort(addItemDraft)
            addItemDraft.submitError = createDecision.message
            _message.value = createDecision.message
            return
        }
        viewModelScope.launch { submitCreateItem(request, photos) }
    }

    private suspend fun submitCreateItem(request: CreateItemRequest, photos: CompressedItemPhotos?) {
        val hhIdRead = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }
        val hhId = hhIdRead.getOrNull()
        if (hhId == null) {
            // Phase 108: 보내기 전에 끝나는 길에서도 `등록 중`을 내린다
            DraftSubmitGate.abort(addItemDraft)
            hhIdRead.exceptionOrNull()?.let { err ->
                val text = readableError(err, "품목 등록에 실패했어요.")
                addItemDraft.submitError = text
                _message.value = text
            }
            return
        }
        runCatchingCancellable {
            val finalRequest = if (photos != null) {
                // Phase 138: 같은 사진으로 다시 시도하면 첫 시도에 올린 사진 키를 그대로 쓴다(본문이 같아 같은 중복 방지 키)
                val (detailKey, thumbKey) = addItemDraft.uploadedPhotoKeys?.keysFor(photos)
                    ?: repository.uploadItemPhotos(hhId, photos).also { (detail, thumb) ->
                        if (isCurrentHousehold(hhId)) addItemDraft.uploadedPhotoKeys = UploadedPhotoKeys(photos, detail, thumb)
                    }
                request.copy(detailImageKey = detailKey, thumbImageKey = thumbKey)
            } else {
                request
            }
            // Phase 138: 제출 단위 중복 방지 키 — 같은 내용으로 다시 시도하면 같은 키(시간 초과 뒤 두 번 생기지 않음)
            // Phase 175: 한 번에 등록으로 이미 보낸 품목이면 그때 키를 쓴다(두 번 등록되지 않게)
            val attempt = addItemDraft.currentAttempt?.takeIf { it.lotTargetId == null }
            val idempotencyKey = attempt?.key
                ?: addItemDraft.submitIdempotencyKey.keyFor(IdempotencyKeys.fingerprint(finalRequest))
            try {
                repository.createItem(hhId, finalRequest, idempotencyKey)
            } catch (err: HttpException) {
                if (attempt != null && errorCodeOf(err) == IdempotencyKeys.KEY_REUSED) {
                    if (isCurrentHousehold(hhId)) addItemDraft.currentAttempt = null
                    throw AlreadyRegisteredException()
                }
                // Phase 187: 올려 둔 사진 키가 이미 다른 품목의 것이면(앞 요청이 응답 없이 저장됨) 키를 버리고
                // `이미 등록됐을 수 있어요`로 안내한다. 발급·업로드가 확인되지 않는 키도 버려 다음 시도에 새로 올린다.
                when (errorCodeOf(err)) {
                    "MEDIA_KEY_ALREADY_USED" -> {
                        if (isCurrentHousehold(hhId)) addItemDraft.uploadedPhotoKeys = null
                        throw AlreadyRegisteredException()
                    }
                    "MEDIA_KEY_NOT_ISSUED", "MEDIA_NOT_UPLOADED" ->
                        if (isCurrentHousehold(hhId)) addItemDraft.uploadedPhotoKeys = null
                }
                addItemDraft.submitIdempotencyKey.onFailure(errorCodeOf(err))
                throw err
            }
        }.onSuccess {
            // Phase 144: 자주 등록한 품목·지난번 장소 기록(묶음이 여러 개면 수량은 합계)
            recordRegistrations(
                hhId,
                listOf(
                    RegistrationRecord(
                        name = request.name.trim(),
                        category = request.category,
                        locationId = request.locationId,
                        unit = request.unit,
                        quantity = request.lots?.takeIf { it.isNotEmpty() }?.sumOf { it.quantity } ?: request.quantity,
                        atMs = System.currentTimeMillis(),
                    ),
                ),
            )
            // Phase 72: 등록 중 다른 가구로 전환했으면 새 가구의 입력 내용을 지우지 않는다
            // (전환 때 초안은 이미 비웠고 등록 중 표시도 풀렸다)
            // Phase 232: 이름 끝 글자에 맞는 조사
            val nameJosa = ValidationErrorMessages.josaForName(request.name, "을", "를")
            if (!isCurrentHousehold(hhId)) {
                _message.value = "'${request.name}'$nameJosa 이전 우리집에 등록했어요."
                return@onSuccess
            }
            // 등록이 끝난 뒤에만 초안을 비운다 (AI 가져오기 대기열이 있으면 다음 품목을 채움)
            // 결과는 스낵바로 알린다(Phase 131: 대기열이 끝났으면 `냉장고` 탭으로 옮김)
            // Phase 131: 대기열에 다음 품목이 없었으면 `냉장고` 탭으로 옮긴다
            val queueRemaining = addItemDraft.importQueue.size
            addItemDraft.onSubmitSucceeded()
            requestGoToFridgeAfterRegister(queueRemaining)
            _message.value = "'${request.name}'$nameJosa 등록했어요."
            refreshActivitiesQuietly(hhId)
        }.onFailure {
            // 실패 시 입력은 그대로 두고 등록 버튼 위에 오류를 표시한다
            val text = readableError(it, "품목 등록에 실패했어요.", isCreate = true)
            if (isCurrentHousehold(hhId)) {
                addItemDraft.isSubmitting = false
                addItemDraft.submitError = text
            }
            _message.value = text
        }
    }

    /** Phase 170: 한 번에 등록하다 실패한 품목의 올린 사진 키(다시 시도 때 본문이 같아 같은 중복 방지 키를 쓴다). */
    private val bulkUploadedPhotos = mutableMapOf<String, UploadedPhotoKeys>()

    /**
     * Phase 170: AI가 찾은 여러 품목을 한 번에 등록한다. 하나씩 차례로 보내고, 고르지 않았거나 실패한 품목은
     * 폼과 대기열에 남긴다. 연결이 끊기면 나머지는 보내지 않고 남긴다.
     */
    fun registerImportsTogether(rows: List<BulkImportRow>, selected: Set<Int>) {
        if (addItemDraft.isSubmitting || selected.isEmpty()) return
        OfflineWriteGuard.blockMessage(isOnline.value)?.let { text ->
            // 창이 스낵바를 가리므로 창 안에도 보여 준다
            addItemDraft.submitError = text
            _message.value = text
            return
        }
        if (!DraftSubmitGate.tryBegin(addItemDraft)) return
        addItemDraft.bulkProgress = 0 to selected.size
        // Phase 175: 보내기 전에 품목마다 키와 방식을 정해 초안에 적는다(도중에 앱이 종료돼도 두 번 등록되지 않게)
        val sentBefore = rows.indices.filter { rows[it].item.attempt != null }.toSet()
        val pinned = BulkImport.pinAttempts(rows, selected, System.currentTimeMillis())
        val firstEdited = addItemDraft.hasEditsSinceImport
        addItemDraft.rememberAttempts(pinned.map { it.item })
        viewModelScope.launch { submitBulkImport(pinned, selected, sentBefore, firstEdited) }
    }

    private suspend fun submitBulkImport(
        rows: List<BulkImportRow>,
        selected: Set<Int>,
        sentBefore: Set<Int>,
        firstEdited: Boolean,
    ) {
        val hhId = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
        if (hhId == null) {
            DraftSubmitGate.abort(addItemDraft)
            addItemDraft.bulkProgress = null
            _message.value = "품목 등록에 실패했어요."
            return
        }
        val formPhotos = addItemDraft.photos
        val queuePhotos = addItemDraft.aiSharePhotos.takeIf { addItemDraft.reuseAiPhotoForQueue }
        val withPhoto = BulkImport.attachesPhoto(selected.size)
        val outcome = BulkImportRunner.run(
            rows = rows,
            selected = selected,
            sentBefore = sentBefore,
            canContinue = { isCurrentHousehold(hhId) },
            // 가구를 바꿔 초안을 비웠으면(진행 표시 없음) 새 초안을 건드리지 않는다
            onProgress = { done ->
                if (addItemDraft.bulkProgress != null) addItemDraft.bulkProgress = done to selected.size
            },
            isOutcomeUnknown = { BulkImport.isOutcomeUnknown(it, (it as? HttpException)?.code()) },
        ) { index, row ->
            sendBulkImport(
                hhId = hhId,
                row = row,
                photos = (if (index == 0) formPhotos else queuePhotos).takeIf { withPhoto },
                edited = index == 0 && firstEdited,
            )
        }
        val registered = outcome.registered.filterIsInstance<BulkImportAction.Create>().map { (request) ->
            RegistrationRecord(
                name = request.name,
                category = request.category,
                locationId = request.locationId,
                unit = request.unit,
                quantity = request.quantity,
                atMs = System.currentTimeMillis(),
            )
        }
        val added = outcome.registered.size
        if (registered.isNotEmpty()) recordRegistrations(hhId, registered)
        if (added > 0) refreshActivitiesQuietly(hhId)
        // Phase 72: 등록 중 가구를 바꿨으면 새 가구의 입력을 건드리지 않는다
        if (!isCurrentHousehold(hhId)) {
            if (added > 0) _message.value = "${added}개를 이전 우리집에 등록했어요."
            return
        }
        if (addItemDraft.finishBulkImport(outcome.remaining, outcome.firstRemains)) {
            bulkUploadedPhotos.clear()
            requestGoToFridgeAfterRegister(0)
        }
        val reason = outcome.firstError?.let { readableError(it, "품목 등록에 실패했어요.", isCreate = true) }
        _message.value = BulkImport.resultMessage(added, outcome.remaining.size, reason)
    }

    private suspend fun sendBulkImport(
        hhId: Long,
        row: BulkImportRow,
        photos: CompressedItemPhotos?,
        /** 폼에서 고친 품목인지. */
        edited: Boolean,
    ) {
        val key = row.item.attempt?.key ?: IdempotencyKeys.newKey()
        try {
            when (val action = row.action) {
                null -> return
                is BulkImportAction.AddLot -> repository.addItemLot(hhId, action.target.id, action.lot, key)
                is BulkImportAction.Create -> {
                    val request = if (photos == null) {
                        action.request
                    } else {
                        val (detail, thumb) = bulkUploadedPhotos[key]?.keysFor(photos)
                            ?: repository.uploadItemPhotos(hhId, photos).also { (detail, thumb) ->
                                bulkUploadedPhotos[key] = UploadedPhotoKeys(photos, detail, thumb)
                            }
                        action.request.copy(detailImageKey = detail, thumbImageKey = thumb)
                    }
                    repository.createItem(hhId, request, key)
                }
            }
        } catch (err: HttpException) {
            // 서버는 성공한 요청의 키만 남긴다. 같은 키에 내용(대개 사진)만 다르다는 답은 이미 등록됐다는 뜻이다.
            if (errorCodeOf(err) != IdempotencyKeys.KEY_REUSED) throw err
            if (edited) throw AlreadyRegisteredException()
        }
        bulkUploadedPhotos.remove(key)
    }

    /**
     * Phase 38: 등록 탭 `기존 품목에 묶음 추가`. 묶음마다 `POST .../items/{id}/lots` 를 차례로 호출한다.
     * 모두 성공하면 등록 성공처럼 입력을 비우고, 중간에 실패하면 멈추고 입력은 그대로 둔다
     * (이미 추가된 묶음은 유지). 명세: `06-item-lots.md` 5.3절.
     */
    fun mergeDraftIntoItem(target: FoodItem, lots: List<LotInput>) {
        if (lots.isEmpty()) return
        // Phase 108: 등록과 같이 첫 일시 중단 전에 `등록 중`을 켠다
        if (addItemDraft.isSubmitting) return
        OfflineWriteGuard.blockMessage(isOnline.value)?.let { text ->
            addItemDraft.submitError = text
            _message.value = text
            return
        }
        if (!DraftSubmitGate.tryBegin(addItemDraft)) return
        viewModelScope.launch { submitMergeIntoItem(target, lots) }
    }

    /**
     * Phase 188: 폼의 품목이 `한 번에 등록`으로 이미 보낸 것이면 그 표시. 더 확인할 수 없는 표시(오래됨 — 서버가 키를
     * 잊었을 수 있음, 또는 더하려던 품목이 목록에서 사라짐)는 지우고 `null` — 그대로 두면 어느 버튼으로도 보낼 수 없다.
     */
    private fun usablePinnedAttempt(): ImportAttempt? {
        val attempt = addItemDraft.currentAttempt ?: return null
        // Phase 189: 목록을 아직 읽지 못했거나 다른 가구의 목록이면 `대상이 없어졌다`고 판단하지 않는다
        val snapshot = activeItemsSnapshot.value?.takeIf { it.householdId == currentHouseholdId.value }
        val usable = PinnedAttemptGuard.isUsable(
            ageMs = System.currentTimeMillis() - attempt.atMs,
            lotTargetId = attempt.lotTargetId,
            activeItemIds = snapshot?.items?.mapTo(HashSet()) { it.id },
        )
        if (!usable) addItemDraft.currentAttempt = null
        return attempt.takeIf { usable }
    }

    private suspend fun submitMergeIntoItem(target: FoodItem, lots: List<LotInput>) {
        val hhIdRead = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }
        val hhId = hhIdRead.getOrNull()
        if (hhId == null) {
            // Phase 108: 보내기 전에 끝나는 길에서도 `등록 중`을 내린다
            DraftSubmitGate.abort(addItemDraft)
            hhIdRead.exceptionOrNull()?.let { err ->
                val text = readableError(err, "묶음 추가에 실패했어요.")
                addItemDraft.submitError = text
                _message.value = text
            }
            return
        }
        // Phase 187: `한 번에 등록`으로 이미 보낸 품목이면 그때와 같은 요청일 때만 그 키로 다시 보낸다
        val pinned = usablePinnedAttempt()
        val pinnedDecision = PinnedAttemptGuard.forMerge(
            hasAttempt = pinned != null,
            attemptLotTargetId = pinned?.lotTargetId,
            targetId = target.id,
            lotCount = lots.size,
        )
        if (pinnedDecision is PinnedAttemptGuard.Decision.Block) {
            DraftSubmitGate.abort(addItemDraft)
            addItemDraft.submitError = pinnedDecision.message
            _message.value = pinnedDecision.message
            return
        }
        val pinnedKey = pinned?.key?.takeIf { pinnedDecision == PinnedAttemptGuard.Decision.UsePinned }
        var added = 0
        var failure: Throwable? = null
        for (lot in lots) {
            // Phase 117: 다른 구성원이 지운 품목이면(`404`) 저장소가 목록을 다시 받아 오래된 합치기 카드가 사라진다
            // Phase 138: 묶음마다 중복 방지 키. 실패한 묶음은 앞쪽 행만 지우고 남으므로 다시 시도하면 같은 키를 쓴다
            val scope = SubmissionScopes.lotAdd(target.id)
            val idempotencyKey = pinnedKey ?: submissionKeys.keyFor(scope, hhId to lot)
            val result = runCatchingCancellable { repository.addItemLot(hhId, target.id, lot, idempotencyKey) }
            if (result.isFailure) {
                failure = result.exceptionOrNull()
                // Phase 188: 더하려던 품목이 없어졌거나 끝났으면(404·409) 그 요청은 더 볼 것이 없다 → 표시를 지워
                // 다음에는 새 품목으로 등록할 수 있게 한다
                // Phase 189: `409 IDEMPOTENCY_IN_PROGRESS` 는 앞 요청이 아직 처리 중이라는 뜻이라 지우지 않는다
                // (지우면 앞 요청이 저장된 뒤 새 키로 한 번 더 들어간다)
                if (pinnedKey != null && isCurrentHousehold(hhId) && PinnedAttemptGuard.isDefinitiveFailure(
                        (failure as? HttpException)?.code(),
                        failure?.let { errorCodeOf(it) },
                    )
                ) {
                    addItemDraft.currentAttempt = null
                }
                if (pinnedKey != null && failure?.let { errorCodeOf(it) } == IdempotencyKeys.KEY_REUSED) {
                    // 고친 내용으로 다시 보냈다: 앞 요청은 이미 저장됐다
                    if (isCurrentHousehold(hhId)) addItemDraft.currentAttempt = null
                    failure = AlreadyRegisteredException()
                    break
                }
                if (pinnedKey == null) failure?.let { submissionKeys.failed(scope, errorCodeOf(it)) }
                break
            }
            submissionKeys.succeeded(scope)
            added++
        }
        if (added > 0) {
            runCatchingCancellable { repository.syncItems(hhId) }
            refreshActivitiesQuietly(hhId)
        }
        val error = failure
        // Phase 72: 진행 중 다른 가구로 전환했으면 새 가구의 입력 내용은 건드리지 않고 결과만 알린다
        if (!isCurrentHousehold(hhId)) {
            _message.value = if (error == null) {
                SameItemMatcher.mergeSuccessMessage(target.name, added)
            } else {
                readableError(error, "묶음 추가에 실패했어요.")
            }
            return
        }
        if (error == null) {
            val queueRemaining = addItemDraft.importQueue.size
            addItemDraft.onSubmitSucceeded()
            requestGoToFridgeAfterRegister(queueRemaining)
            _message.value = SameItemMatcher.mergeSuccessMessage(target.name, added)
        } else {
            val text = SameItemMatcher.mergePartialFailureMessage(
                readableError(error, "묶음 추가에 실패했어요.", isCreate = true),
                added,
            )
            // 다시 눌렀을 때 이미 추가된 묶음이 중복되지 않도록 추가된 앞쪽 행은 지우고 남은 행만 둔다.
            // lots 는 lotRows 와 같은 순서로 1:1 이다(기한 없음 입력은 행 1개라 added 가 0).
            addItemDraft.dropLeadingLotRows(added)
            addItemDraft.isSubmitting = false
            addItemDraft.submitError = text
            _message.value = text
        }
    }

    /**
     * Phase 92: [onResult] 로 결과를 알린다(성공 `null`, 실패면 사용자 문구). 화면은 성공했을 때만 수정 시트를 닫는다.
     * Phase 140: 저장 추적(`item-update:<id>`)으로 진행 중 표시·결과를 뷰모델에 둔다(회전 뒤 시트도 같은 결과를 받음).
     */
    fun updateItem(
        itemId: Long,
        request: UpdateItemRequest,
        newPhotos: CompressedItemPhotos? = null,
        onResult: (error: String?) -> Unit = {},
    ) = launchSave(SaveKeys.itemUpdate(itemId), onResult) { report ->
        val hhId = tokenStorage.getCurrentHouseholdId()
        if (hhId == null) {
            report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            return@launchSave
        }
        if (offlineBlocked(report)) return@launchSave
        runCatchingCancellable {
            // Phase 32: 새 사진이 있으면 먼저 업로드하고 키를 담아 교체한다 (서버가 이전 파일 삭제)
            val finalRequest = if (newPhotos != null) {
                val (detailKey, thumbKey) = repository.uploadItemPhotos(hhId, newPhotos)
                request.copy(detailImageKey = detailKey, thumbImageKey = thumbKey, clearImages = false)
            } else {
                request
            }
            repository.updateItem(hhId, itemId, finalRequest)
            _message.value = "품목 정보를 수정했어요."
            report(null)
            refreshActivitiesQuietly(hhId)
        }.onFailure {
            val text = readableError(it, "품목 수정에 실패했어요.")
            _message.value = text
            report(text)
        }
    }

    /** 품목 동작이 성공한 뒤 변경 이력만 다시 받는다. 실패해도 동작 결과 안내는 바꾸지 않는다. */
    private suspend fun refreshActivitiesQuietly(hhId: Long) {
        // Phase 219: 무언가 바뀐 뒤에 불린다(다 먹음·폐기·묶음 소비·수량 조절 등 모든 경로가 여기를 지난다).
        // `최근 다 먹은 것`을 다음에 장보기 탭을 열 때 다시 받게 한다. Phase 216 은 이 줄을 품목 변경이 지나지 않는
        // 함수에 넣어 효과가 없었다.
        recentlyConsumedLoadedAtMs = null
        runCatchingCancellable {
            val list = repository.getActivities(hhId)
            // Phase 72: 그사이 가구를 바꿨으면 이전 가구 이력을 보여 주지 않는다
            if (isCurrentHousehold(hhId)) _activities.value = list
        }
        // Phase 219: 품목 상세 창에 `이 품목 기록`을 펼쳐 둔 채 그 창에서 바꿨으면 방금 한 것도 보이게 조용히 다시 받는다
        _itemHistory.value?.takeIf { it.logs != null }?.let { shown ->
            runCatchingCancellable { repository.getItemActivities(hhId, shown.itemId) }.onSuccess { logs ->
                if (isCurrentHousehold(hhId) && _itemHistory.value?.itemId == shown.itemId) {
                    _itemHistory.value = ItemHistoryState(shown.itemId, logs)
                }
            }
        }
    }

    /** Phase 72: 월별 통계를 다시 받되, 그사이 가구를 바꿨으면 반영하지 않는다. */
    private suspend fun refreshMonthlyStatsQuietly(hhId: Long) {
        runCatchingCancellable {
            val month = YearMonth.from(kstToday.today.value)
            val stats = repository.getMonthlyItemStats(hhId)
            if (isCurrentHousehold(hhId)) setMonthlyStats(stats, month)
        }
    }

    /** Phase 72: 다 쓴 품목 다시 담기 안내. 시작한 가구가 아직 현재 가구일 때만 띄운다. */
    private suspend fun showReaddPrompt(hhId: Long, item: FoodItem, kind: FinishedKind): Boolean =
        householdCheck.ifCurrent(hhId) {
            _readdPromptItem.value = FinishedItemPrompt(++finishedPromptSeq, item, hhId, kind)
        }

    /**
     * Phase 69: 서버 변경이 성공한 뒤의 목록·활동 새로고침. 실패해도 동작을 실패로 알리지 않는다
     * (저장소가 서버 응답을 Room 에 먼저 반영하므로 다시 눌러 중복 추가되지 않음, 다음 새로고침에 맞춰짐).
     */
    private suspend fun refreshAfterChange(
        hhId: Long,
        categories: Boolean = false,
        shopping: Boolean = false,
    ) {
        if (categories) runCatchingCancellable { repository.getCategories(hhId) }
        if (shopping) runCatchingCancellable { repository.getShoppingItems(hhId) }
        refreshActivitiesQuietly(hhId)
    }

    /** Phase 79: 같은 품목의 수량 −/+ 를 차례로 처리한다. */
    private val quantityAdjustRunner = KeyedSerialRunner<Long>()

    fun adjustQuantity(item: FoodItem, delta: Double) {
        if (offlineBlocked()) return
        // Phase 138: 진행 표시만(연타는 막지 않고 차례로 보냄)
        val busyKey = ItemActionKeys.quantity(item.id)
        quantityInFlight.start(busyKey)
        viewModelScope.launch {
            try {
                adjustQuantityNow(item, delta)
            } finally {
                quantityInFlight.finish(busyKey)
            }
        }
    }

    private suspend fun adjustQuantityNow(item: FoodItem, delta: Double) {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return
        runCatchingCancellable {
            // Phase 79: 누를 때 잡은 품목 값이 아니라, 앞선 조정이 끝난 뒤의 최신 수량으로 계산한다
            quantityAdjustRunner.run(item.id) {
                val current = repository.currentItemQuantity(hhId, item.id)
                    ?: return@run // 그사이 소비·폐기되어 목록에서 빠진 품목
                val next = adjustedQuantity(current, delta)
                if (next == null) {
                    // Phase 92: `−`로 0 이하가 되면 화면이 확인 창을 띄우고 `consumeItem` 으로 처리한다.
                    // 연타로 화면 값보다 최신 수량이 먼저 줄어 여기서 0 이하가 되면 확인 없이 다 먹음 처리하지 않는다.
                    _message.value = QuantityStepDecision.STALE_MESSAGE
                } else {
                    // Phase 136: 계산한 절대값이 아니라 차이만 보낸다(다른 가족의 변경과 겹쳐도 서버 수량 기준)
                    repository.updateQuantity(hhId, item.id, delta)
                }
            }
        }.onSuccess {
            // Phase 53: 변경 이력 새로고침 실패를 수량 변경 실패로 표시하지 않는다
            refreshActivitiesQuietly(hhId)
        }.onFailure {
            // Phase 139: 차이는 다시 보내면 또 더해지므로 `다시 시도` 대신 목록을 다시 받아 안내한다
            reportNonRetryableFailure(it, "수량 변경에 실패했어요.", hhId)
        }
    }

    fun consumeItem(
        itemId: Long,
        amount: Double? = null,
        remainingQuantity: Double? = null,
        note: String? = null,
    ) {
        if (offlineBlocked()) return
        // Phase 138: 같은 품목의 소비·폐기·이동은 하나만 진행, 연결 오류면 `다시 시도`
        // Phase 228: 누를 때마다 새 중복 방지 키(같은 내용으로 일부러 두 번 눌러도 두 번 빠진다). 이 한 번의 요청이
        // 전송 단계에서 다시 나가도(토큰 갱신 뒤 재전송·연결 재시도) 같은 키라 서버가 한 번만 뺀다. `다시 시도` 도 새 키.
        val idempotencyKey = ConsumeActionKeys.newActionKey()
        // Phase 236: 앞의 요청이 진행 중이면 조용히 무시하지 않고 한 번 알린다
        launchKeyedAction(ItemActionKeys.item(itemId), notifyWhenBusy = true) {
            consumeItemNow(itemId, amount, remainingQuantity, note, idempotencyKey)
        }
    }

    private suspend fun consumeItemNow(
        itemId: Long,
        amount: Double?,
        remainingQuantity: Double?,
        note: String?,
        // Phase 228: 이 동작 하나의 중복 방지 키([consumeItem] 이 누를 때 만든다)
        idempotencyKey: String?,
    ) {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return
        // Phase 236: 화면이 모으지 않아도 `다시 담기` 안내가 빠지지 않게 저장소에서도 찾는다
        val targetItem = activeItemNow(hhId, itemId)
        runCatchingCancellable {
            repository.consumeItem(
                householdId = hhId,
                itemId = itemId,
                amount = amount,
                remainingQuantity = remainingQuantity,
                note = note,
                idempotencyKey = idempotencyKey,
            )
        }.onSuccess { status ->
            // Phase 53: 소비는 이미 성공했으므로 이력 새로고침 실패는 소비 실패로 표시하지 않는다
            refreshActivitiesQuietly(hhId)
            // Phase 136: `−`로 0이 될 때 보이던 수량만 소비하면 그사이 더해진 묶음이 남을 수 있어 응답 상태로 정한다
            val isPartial = ConsumeResultKind.isPartial(status)
            if (isPartial) {
                _message.value = "먹고 남은 양을 기록했어요."
            } else {
                refreshMonthlyStatsQuietly(hhId)
                if (targetItem == null || !showReaddPrompt(hhId, targetItem, FinishedKind.CONSUMED)) {
                    _message.value = "다 먹음으로 정리했어요."
                }
            }
        }.onFailure {
            // Phase 229: 앞 요청이 아직 처리 중 — 다시 누르라고 하지 않고 잠시 뒤 목록을 다시 받는다
            if (ConsumeInProgress.applies(errorCodeOf(it))) {
                settleConsumeInProgress(hhId)
                return@onFailure
            }
            // Phase 139: `amount` 소비는 다시 보내면 또 빼므로 `다시 시도` 를 주지 않는다(남은 양·다 먹음은 그대로)
            if (ActionRetryPolicy.isRetrySafe(ActionRetryPolicy.consumeKind(amount, remainingQuantity))) {
                reportActionFailure(it, "소비 처리에 실패했어요.") { consumeItem(itemId, amount, remainingQuantity, note) }
            } else {
                reportNonRetryableFailure(it, "소비 처리에 실패했어요.", hhId)
            }
        }
    }

    /** Phase 229: 처리 중인 소비가 끝날 시간을 준 뒤 목록을 다시 받고 안내한다. */
    private suspend fun settleConsumeInProgress(hhId: Long) {
        delay(ConsumeInProgress.SETTLE_DELAY_MS)
        runCatchingCancellable { repository.syncItems(hhId) }
        if (isCurrentHousehold(hhId)) _message.value = ConsumeInProgress.MESSAGE
    }

    fun discardItem(itemId: Long) {
        if (offlineBlocked()) return
        launchKeyedAction(ItemActionKeys.item(itemId)) { discardItemNow(itemId) }
    }

    private suspend fun discardItemNow(itemId: Long) {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return
        // Phase 236: 화면이 모으지 않아도 `다시 담기` 안내가 빠지지 않게 저장소에서도 찾는다
        val targetItem = activeItemNow(hhId, itemId)
        runCatchingCancellable {
            repository.discardItem(hhId, itemId)
        }.onSuccess {
            refreshActivitiesQuietly(hhId)
            refreshMonthlyStatsQuietly(hhId)
            if (targetItem == null || !showReaddPrompt(hhId, targetItem, FinishedKind.DISCARDED)) {
                _message.value = "폐기 처리했어요."
            }
        }.onFailure { reportActionFailure(it, "폐기 처리에 실패했어요.") { discardItem(itemId) } }
    }

    // ---- Phase 36: 품목 묶음(로트) ----

    /**
     * Phase 117: 묶음별 진행 중 표시(`"$itemId:$lotId"`). 남은 양 기록·개봉·수정·폐기가 함께 써서 진행 중이면
     * 같은 묶음의 다른 요청을 무시하고, 화면은 그 묶음의 버튼을 막는다.
     */
    private val lotActionsInFlight = InFlightKeys()
    val inFlightLotActions: StateFlow<Set<String>> = lotActionsInFlight.keys

    /**
     * 묶음 작업 공통: 실행 → 이력 갱신 → 품목이 더 이상 ACTIVE 가 아니면 다시 담기 안내.
     *
     * Phase 117: [lotId] 가 있으면 그 묶음이 진행 중일 때 무시한다. [saveKey] 가 있으면(창에서 연 동작) Phase 116
     * [launchSave] 처럼 저장 이름별 진행 중 표시와 결과를 남겨 창이 성공했을 때만 닫히고 실패 문구를 창 안에 보여 준다
     * (회전으로 다시 만든 창도 같은 결과를 받음).
     */
    private fun runLotAction(
        itemId: Long,
        lotId: Long?,
        saveKey: String?,
        successMessage: String,
        failureMessage: String,
        isCreate: Boolean = false,
        // Phase 229: 소비 동작이면 `처리 중`(409)을 "다시 시도" 대신 "수량을 확인"으로 안내한다
        isConsume: Boolean = false,
        action: suspend (hhId: Long) -> String,
    ) {
        // Phase 138: 오프라인이면 보내지 않고 바로 안내(창에서 연 동작이면 창 안에도 문구)
        OfflineWriteGuard.blockMessage(isOnline.value)?.let { text ->
            _message.value = text
            if (saveKey != null) saveRequests.tryStart(saveKey)?.let { saveRequests.finish(saveKey, it, text) }
            return
        }
        val busyKey = lotId?.let { LotActionKeys.lot(itemId, it) }
        if (busyKey != null && !lotActionsInFlight.tryStart(busyKey)) {
            // Phase 236: 같은 묶음의 `먹었어요` 가 진행 중이면 조용히 무시하지 않고 한 번 알린다
            if (isConsume) notifyBusyTapOnce(busyKey)
            return
        }
        val token = if (saveKey != null) {
            saveRequests.tryStart(saveKey) ?: run {
                busyKey?.let(lotActionsInFlight::finish)
                return
            }
        } else {
            null
        }
        viewModelScope.launch {
            var reported = false
            var released = false
            // 같은 묶음의 다음 요청이 이미 시작했을 수 있으니 진행 중 표시는 한 번만 푼다
            val release: () -> Unit = {
                if (!released) {
                    released = true
                    busyKey?.let(lotActionsInFlight::finish)
                    // Phase 236: 이 묶음 동작이 끝났으니 다음 진행 중 동작에서는 다시 알릴 수 있다
                    busyKey?.let(busyTapNotice::clear)
                }
            }
            val report: (String?) -> Unit = { error ->
                if (!reported && saveKey != null && token != null) {
                    reported = true
                    saveRequests.finish(saveKey, token, error)
                }
            }
            try {
                val hhId = tokenStorage.getCurrentHouseholdId()
                if (hhId == null) {
                    release()
                    report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
                    return@launch
                }
                // Phase 236: 화면이 모으지 않아도 `다시 담기` 안내가 빠지지 않게 저장소에서도 찾는다
                val targetItem = activeItemNow(hhId, itemId)
                val result = try {
                    runCatchingCancellable { action(hhId) }
                } finally {
                    // 서버 응답이 오면 바로 버튼을 다시 켠다(이력 새로고침을 기다리지 않음)
                    release()
                }
                result.onSuccess { status ->
                    report(null)
                    refreshActivitiesQuietly(hhId)
                    if (status != "ACTIVE") {
                        refreshMonthlyStatsQuietly(hhId)
                        val kind = FinishedKind.fromStatus(status) ?: FinishedKind.CONSUMED
                        if (targetItem != null && showReaddPrompt(hhId, targetItem, kind)) return@onSuccess
                    }
                    _message.value = successMessage
                }.onFailure {
                    if (isConsume && ConsumeInProgress.applies(errorCodeOf(it))) {
                        settleConsumeInProgress(hhId)
                        report(ConsumeInProgress.MESSAGE)
                        return@onFailure
                    }
                    val text = readableError(it, failureMessage, isCreate)
                    _message.value = text
                    report(text)
                }
            } finally {
                release()
                if (!reported && saveKey != null && token != null) saveRequests.abandon(saveKey, token)
            }
        }
    }

    fun addItemLot(itemId: Long, lot: LotInput) = runLotAction(
        itemId = itemId,
        lotId = null,
        saveKey = LotActionKeys.add(itemId),
        successMessage = "유통기한이 다른 묶음을 추가했어요.",
        // Phase 132: 버튼·창 이름(`유통기한 다른 병 추가`)과 맞춤
        failureMessage = "유통기한이 다른 묶음 추가에 실패했어요.",
        isCreate = true,
    ) { hhId ->
        // Phase 138: 창에서 같은 내용으로 다시 시도하면 같은 중복 방지 키(성공하면 지움)
        withSubmissionKey(hhId, SubmissionScopes.lotAdd(itemId), lot) { key -> repository.addItemLot(hhId, itemId, lot, key) }
    }

    /** Phase 139: 생성 창이 성공 없이 닫힘 — 그 창의 중복 방지 키를 버린다(다시 열어 만들면 새 요청). */
    fun dropSubmissionKeyForSave(saveKey: String) {
        SubmissionScopes.forSaveKey(saveKey)?.let { submissionKeys.drop(it) }
    }

    /** Phase 139: 목록 동기화 성공 뒤 그 전에 실패로 끝난 키를 버린다. */
    private fun dropSettledSubmissionKeys(prefixes: List<String>, syncStartedAtMs: Long) {
        submissionKeys.dropSettled(prefixes, syncStartedAtMs)
    }

    /**
     * Phase 138: [scope] 의 중복 방지 키로 [block] 을 실행한다. 같은 내용([request])이면 다시 시도해도 같은 키,
     * 성공하면 키를 지우고 실패하면 남긴다(`422 IDEMPOTENCY_KEY_REUSED` 면 지움).
     * Phase 139: 남긴 키는 만든 지 10분 안의 같은 내용에만 다시 쓰고, 창을 닫거나 목록을 다시 받으면 버린다.
     */
    private suspend fun <T> withSubmissionKey(
        householdId: Long,
        scope: String,
        request: Any?,
        block: suspend (key: String) -> T,
    ): T {
        // 가구를 바꾸면 같은 내용이어도 다른 요청이다(지문에 가구 번호를 넣음)
        val key = submissionKeys.keyFor(scope, householdId to request)
        val result = try {
            block(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            submissionKeys.failed(scope, errorCodeOf(e))
            throw e
        }
        submissionKeys.succeeded(scope)
        return result
    }

    fun consumeItemLot(
        itemId: Long,
        lotId: Long,
        remainingQuantity: Double?,
        note: String?,
    ) {
        // Phase 117: 반올림한 남은 양을 보내고, 문구도 그 값으로 정한다(0이면 다 먹음)
        val rounded = ConsumeAmountPlan.roundedRemaining(remainingQuantity)
        // Phase 228: 누를 때마다 새 중복 방지 키(이 요청이 전송 단계에서 다시 나가도 서버가 한 번만 처리)
        val idempotencyKey = ConsumeActionKeys.newActionKey()
        runLotAction(
            itemId = itemId,
            lotId = lotId,
            saveKey = null,
            successMessage = ConsumeAmountPlan.lotSuccessMessage(rounded),
            failureMessage = "소비 기록에 실패했어요.",
            isConsume = true,
        ) { hhId ->
            repository.consumeItemLot(
                hhId,
                itemId,
                lotId,
                remainingQuantity = rounded,
                note = note,
                idempotencyKey = idempotencyKey,
            )
        }
    }

    fun openItemLot(itemId: Long, lotId: Long, input: OpenLotInput) = runLotAction(
        itemId = itemId,
        lotId = lotId,
        saveKey = LotActionKeys.open(lotId),
        successMessage = "개봉 처리했어요.",
        failureMessage = "개봉 처리에 실패했어요.",
        isCreate = true,
    ) { hhId ->
        withSubmissionKey(hhId, SubmissionScopes.lotOpen(lotId), input) { key ->
            repository.openItemLot(hhId, itemId, lotId, input, key)
        }
    }

    fun updateItemLot(itemId: Long, lotId: Long, input: LotUpdateInput) = runLotAction(
        itemId = itemId,
        lotId = lotId,
        saveKey = LotActionKeys.edit(lotId),
        successMessage = "묶음 정보를 수정했어요.",
        failureMessage = "묶음 수정에 실패했어요.",
    ) { hhId -> repository.updateItemLot(hhId, itemId, lotId, input) }

    fun discardItemLot(itemId: Long, lotId: Long) = runLotAction(
        itemId = itemId,
        lotId = lotId,
        saveKey = LotActionKeys.discard(lotId),
        successMessage = "묶음을 폐기했어요.",
        failureMessage = "묶음 폐기에 실패했어요.",
    ) { hhId -> repository.discardItemLot(hhId, itemId, lotId) }

    // Phase 210: 상세 창의 `장보기에 추가`는 계속 눌러 볼 수 있다. 저장한 뒤 목록을 다시 받기 전에 또 누르면
    // 같은 이름 확인을 통과해 두 줄이 생기므로, 다시 받을 때까지 한 번에 하나만 처리한다.
    // Phase 213: 건너뛰지 않고 차례로 처리한다(칩 두 개를 연달아 눌러도 둘 다 담김). 앞의 것이 목록을 다시 받은 뒤
    // 다음 것이 같은 이름 확인을 하므로 두 줄이 생기지 않는다.
    private val addToShoppingMutex = Mutex()

    fun addFoodItemToShopping(item: FoodItem) = addToShoppingByName(item.name, item.category, item.unit)

    // Phase 217: 품목 상세 창 `이 품목 기록`. 창을 열고 누를 때만 받는다(저장하지 않음)
    private val _itemHistory = MutableStateFlow<ItemHistoryState?>(null)
    val itemHistory: StateFlow<ItemHistoryState?> = _itemHistory.asStateFlow()

    fun loadItemHistory(itemId: Long) {
        if (offlineBlocked()) {
            // Phase 220: 창이 스낵바를 가리므로 창 안에 실패로 보인다
            _itemHistory.value = ItemHistoryState(itemId, emptyList(), failed = true)
            return
        }
        _itemHistory.value = ItemHistoryState(itemId, logs = null)
        viewModelScope.launch {
            val hhId = tokenStorage.getCurrentHouseholdId()
            if (hhId == null) {
                // Phase 219: `불러오는 중`에 멈춰 있지 않게 한다
                _itemHistory.value = null
                return@launch
            }
            val result = runCatchingCancellable { repository.getItemActivities(hhId, itemId) }
            // 그사이 다른 품목을 열었거나 닫았으면 덮어쓰지 않는다
            if (_itemHistory.value?.itemId != itemId) return@launch
            if (!isCurrentHousehold(hhId)) {
                _itemHistory.value = null
                return@launch
            }
            _itemHistory.value = result.fold(
                onSuccess = { ItemHistoryState(itemId, it) },
                onFailure = {
                    _message.value = readableError(it, ItemHistory.FAILED)
                    ItemHistoryState(itemId, emptyList(), failed = true)
                },
            )
        }
    }

    fun clearItemHistory() {
        _itemHistory.value = null
        _addToShoppingNote.value = null
    }

    /** Phase 220: 상세 창 `장보기에 추가`의 결과(품목 이름, 문구). 창이 닫히면 비운다. */
    private val _addToShoppingNote = MutableStateFlow<Pair<String, String>?>(null)
    val addToShoppingNote: StateFlow<Pair<String, String>?> = _addToShoppingNote.asStateFlow()

    /** Phase 220: 가구 전환·로그아웃 때 이번에 더한 화면 상태를 모두 비운다. */
    private fun clearPhase208State() {
        _itemHistory.value = null
        _addToShoppingNote.value = null
        _recentlyConsumed.value = null
        recentlyConsumedLoadedAtMs = null
        _activityHistory.value = emptyList()
        _activityHasMore.value = null
        _activityLoadMoreError.value = null
    }

    // Phase 211: 장보기 탭 `최근 다 먹은 것` — 가구별로 받아 둔다(다른 가구 것은 보여 주지 않음)
    private val _recentlyConsumed = MutableStateFlow<Pair<Long, List<BuyAgainEntry>>?>(null)
    val recentlyConsumed: StateFlow<Pair<Long, List<BuyAgainEntry>>?> = _recentlyConsumed.asStateFlow()
    private val recentlyConsumedFlag = InFlightFlag()
    // Phase 234: "아직 안 받음"을 0 으로 두면 기기를 켠 지 5분 안에는(경과 시간 < 5분) 다시 받지 않았다
    private var recentlyConsumedLoadedAtMs: Long? = null

    /** 장보기 탭을 열 때 부른다. 실패는 조용히 넘긴다(칩이 안 보일 뿐). */
    fun loadRecentlyConsumed() {
        if (!isOnline.value) return
        if (!recentlyConsumedFlag.tryStart()) return
        viewModelScope.launch {
            try {
                val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
                val now = android.os.SystemClock.elapsedRealtime()
                if (!BuyAgainChips.shouldReload(_recentlyConsumed.value?.first, recentlyConsumedLoadedAtMs, hhId, now)) {
                    return@launch
                }
                runCatchingCancellable { repository.getRecentlyConsumed(hhId) }
                    .onSuccess {
                        if (isCurrentHousehold(hhId)) {
                            _recentlyConsumed.value = hhId to it
                            recentlyConsumedLoadedAtMs = now
                        }
                    }
            } finally {
                recentlyConsumedFlag.finish()
            }
        }
    }

    fun addBuyAgainToShopping(entry: BuyAgainEntry) = addToShoppingByName(entry.name, entry.category, entry.unit)

    private fun addToShoppingByName(name: String, category: String, unit: String) = viewModelScope.launch {
        // Phase 216: 누른 때의 가구를 기억한다. 차례를 기다리는 사이 가구를 바꾸면 새 가구에 담지 않는다
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        addToShoppingMutex.withLock {
            if (isCurrentHousehold(hhId)) addToShoppingLocked(hhId, name, category, unit)
        }
    }

    private suspend fun addToShoppingLocked(hhId: Long, name: String, category: String, unit: String) {
        val normalizedName = name.trim()
        // Phase 236: 화면이 모으고 있을 때만 채워지는 `shoppingItems.value` 대신, 차례를 잡은 뒤 이 가구의 목록을
        // 저장소에서 바로 읽어 확인한다(모으는 곳이 없으면 빈 목록이라 같은 이름이 두 번 만들어지던 문제).
        // 읽지 못하면 이전처럼 없는 것으로 보고 서버 요청으로 넘어간다.
        val current = runCatchingCancellable { shoppingItemsNow(hhId) }.getOrDefault(emptyList())
        val alreadyExists = ShoppingDuplicateCheck.exists(current, normalizedName)
        // Phase 220: 품목 상세 창은 화면 아래 안내(스낵바)를 가린다. 결과를 창 안에도 보이게 남긴다
        fun report(text: String?) {
            if (text != null) _addToShoppingNote.value = normalizedName to text
        }
        if (alreadyExists) {
            // Phase 232: `장보기 목록`으로 통일, 이름 끝 글자에 맞는 조사
            _message.value = "'$normalizedName'${ValidationErrorMessages.josaForName(normalizedName, "은", "는")} 이미 장보기 목록에 있어요."
            report(_message.value)
            return
        }
        if (offlineBlocked(::report)) return
        runCatchingCancellable {
            val request = CreateShoppingItemRequest(
                name = normalizedName,
                category = category,
                quantity = 1.0,
                unit = unit.ifBlank { "개" },
            )
            withSubmissionKey(hhId, SubmissionScopes.SHOPPING_FROM_ITEM, request) { key ->
                repository.createShoppingItem(hhId, request, key)
            }
            refreshAfterChange(hhId, shopping = true)
            _message.value = "'$normalizedName'${ValidationErrorMessages.josaForName(normalizedName, "을", "를")} 장보기 목록에 추가했어요."
            report(_message.value)
        }.onFailure {
            _message.value = readableError(it, "장보기 목록 추가 실패")
            report(_message.value)
        }
    }

    fun moveItem(itemId: Long, newLocationId: Long) {
        if (offlineBlocked()) return
        launchKeyedAction(ItemActionKeys.item(itemId)) {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launchKeyedAction
            runCatchingCancellable {
                repository.moveItem(hhId, itemId, newLocationId)
            }.onSuccess {
                refreshActivitiesQuietly(hhId)
                _message.value = "보관 장소를 이동했어요."
            }.onFailure { reportActionFailure(it, "보관 장소 이동에 실패했어요.") { moveItem(itemId, newLocationId) } }
        }
    }

    fun generateInviteCode() {
        // Phase 93: 발급 중에는 다시 누르지 못하게 한다(연타로 코드가 여러 개 생기지 않게)
        if (!inviteFlag.tryStart()) return
        viewModelScope.launch {
            try {
                val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
                runCatchingCancellable {
                    val dto = repository.createInvite(hhId)
                    val info = InviteCodeInfo(
                        code = dto.code,
                        expiresAt = dto.expiresAt,
                        maxUses = dto.maxUses,
                        usedCount = dto.usedCount,
                    )
                    // Phase 72: 전환한 가구 화면에서 이전 가구 초대 코드를 공유하지 않게 한다
                    if (isCurrentHousehold(hhId)) _inviteCode.value = info
                }.onFailure { _message.value = readableError(it, "초대 코드 생성에 실패했어요.") }
            } finally {
                inviteFlag.finish()
            }
        }
    }

    /**
     * Phase 93: 알림 설정을 저장소 안에서 지금 값에 [transform] 을 적용해 바꾼다(연속 변경이 서로 덮어쓰지 않게).
     * 매번 스낵바를 띄우지 않고, 저장에 실패했을 때만 안내한다.
     */
    fun updateNotificationSettings(transform: (NotificationSettings) -> NotificationSettings) = viewModelScope.launch {
        try {
            notificationPreferences.updateSettings(transform)
        } catch (e: IOException) {
            _message.value = "알림 설정을 저장하지 못했어요. 잠시 후 다시 시도해 주세요."
            return@launch
        }
        runCatchingCancellable { ensureNotificationScheduleSynced() }
            .onFailure { _message.value = "알림 예약을 갱신하지 못했어요. 잠시 후 다시 시도해 주세요." }
    }

    fun refreshShoppingItems() = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        _isShoppingRefreshing.value = true
        try {
            val syncStartedAtMs = System.currentTimeMillis()
            runStepWithTimeout {
                repository.getShoppingItems(hhId)
            }.onSuccess {
                // Phase 139: 목록을 다시 받았으면 그 전에 실패한 장보기 추가 키를 버린다
                dropSettledSubmissionKeys(SubmissionScopes.SHOPPING_PREFIXES, syncStartedAtMs)
            }.onFailure { _message.value = formatSyncFailureReason(it) }
        } finally {
            _isShoppingRefreshing.value = false
        }
    }

    /**
     * Phase 113: [onResult] 로 결과를 알린다(성공 `null`, 실패면 사용자 문구). 화면은 성공했을 때만 입력을 비우거나
     * 시트를 닫는다(Phase 92 [ItemEditSaveOutcome] 과 같은 방식).
     */
    fun createShoppingItem(
        name: String,
        category: String,
        quantity: Double,
        unit: String,
        memo: String?,
        // Phase 116: 진행 중 표시·결과 이름(빠른 추가와 편집 시트가 따로 씀)
        saveKey: String = SaveKeys.SHOPPING_CREATE,
        onResult: (error: String?) -> Unit = {},
    ) = launchSave(saveKey, onResult) { report ->
        val hhId = tokenStorage.getCurrentHouseholdId()
        if (hhId == null) {
            report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            return@launchSave
        }
        if (offlineBlocked(report)) return@launchSave
        runCatchingCancellable {
            val request = CreateShoppingItemRequest(
                name = name.trim(),
                category = category,
                quantity = quantity,
                unit = unit.trim().ifEmpty { "개" },
                memo = memo?.trim()?.takeIf { it.isNotEmpty() },
            )
            // Phase 138: 같은 내용으로 다시 시도하면 같은 중복 방지 키(시간 초과 뒤 두 번 담기지 않음)
            withSubmissionKey(hhId, SubmissionScopes.shoppingCreate(saveKey), request) { key ->
                repository.createShoppingItem(hhId, request, key)
            }
            report(null)
            refreshAfterChange(hhId, shopping = true)
        }.onFailure {
            val text = readableError(it, "장보기 품목 추가 실패", isCreate = true)
            _message.value = text
            report(text)
        }
    }

    private var pendingCheckRetryJob: Job? = null

    /**
     * Phase 184: 체크가 `반영 대기`가 됐는데 기기는 온라인이면(약한 신호·서버 재시작) 잠시 뒤 스스로 다시 보낸다.
     * 모두 보내면 목록을 새로 받고 끝낸다. 끝까지 못 보내면 화면 복귀·다시 연결·당겨서 새로고침이 이어서 맡는다.
     */
    private fun schedulePendingCheckRetry() {
        val scheduled = pendingCheckRetryJob?.isActive == true
        if (!PendingCheckRetry.shouldSchedule(online = isOnline.value, alreadyScheduled = scheduled)) return
        pendingCheckRetryJob = viewModelScope.launch {
            for (waitMs in PendingCheckRetry.DELAYS_MS) {
                delay(waitMs)
                if (repository.countPendingShoppingPurchases() == 0) return@launch
                if (_serverConnectionState.value !is ServerConnectionState.Connected) continue
                runCatchingCancellable { repository.flushPendingShoppingPurchasesForAllHouseholds() }
                if (repository.countPendingShoppingPurchases() == 0) {
                    tokenStorage.getCurrentHouseholdId()?.let { refreshAfterChange(it, shopping = true) }
                    return@launch
                }
            }
        }
    }

    fun toggleShoppingItemPurchased(item: ShoppingItem) = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        runCatchingCancellable {
            // Phase 46: 체크는 기기에 먼저 반영된다. 오프라인이면 대기 상태로 남고 다음 동기화 때 서버에 보낸다.
            // Phase 102: 다른 가족이 먼저 지운 품목(`404`)은 저장소가 목록에서 지우고 `이미 삭제된 항목` 안내를 던진다.
            // Phase 107: 기기 반영은 누르는 즉시(보낼 값은 기기의 최신 상태의 반대), 서버 보내기만 저장소가 품목별로
            // 차례대로 한다(대기 체크 보내기와 같은 차례).
            val result = repository.toggleShoppingItemPurchased(hhId, item.id, shownPurchased = item.isPurchased)
            if (result == ShoppingPurchaseResult.SYNCED) {
                refreshAfterChange(hhId, shopping = true)
            } else {
                schedulePendingCheckRetry()
            }
        }.onFailure { _message.value = readableError(it, "구매 상태 변경 실패") }
    }

    /**
     * Phase 92: 시트를 열 때 값([initial])과 편집한 값([edited])을 받아, 사용자가 바꾼 필드 중 목록의 최신 값과
     * 다른 것만 보낸다(손대지 않은 필드는 다른 가족이 바꾼 값을 되돌리지 않음, 메모는 지웠을 때만 `clear_memo`).
     */
    fun updateShoppingItem(
        itemId: Long,
        initial: ShoppingEditFields,
        edited: ShoppingEditFields,
        onResult: (error: String?) -> Unit = {},
    ) = launchSave(SaveKeys.shoppingUpdate(itemId), onResult) { report ->
        val hhId = tokenStorage.getCurrentHouseholdId()
        if (hhId == null) {
            report(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
            return@launchSave
        }
        if (offlineBlocked(report)) return@launchSave
        // Phase 236: 어떤 칸을 보낼지 정하는 최신 값은 저장소에서 바로 읽는다(`shoppingItems.value` 는 모으는 곳이 없으면 빔)
        val latest = runCatchingCancellable { shoppingItemsNow(hhId) }.getOrNull()
            ?.find { it.id == itemId }?.let(ShoppingEditFields::fromItem)
        val request = ShoppingItemUpdate.build(initial = initial, edited = edited, latest = latest)
        if (ShoppingItemUpdate.hasNoChanges(request)) {
            report(null)
            return@launchSave
        }
        runCatchingCancellable {
            repository.updateShoppingItem(hhId, itemId, request)
            report(null)
            refreshAfterChange(hhId, shopping = true)
        }.onFailure {
            val text = readableError(it, "장보기 품목 수정 실패")
            _message.value = text
            // Phase 113: 이미 지워진 항목이면 입력을 지켜도 저장할 곳이 없다 — 시트는 목록에서 사라져 닫힌다
            report(text)
        }
    }

    fun deleteShoppingItem(itemId: Long) {
        if (offlineBlocked()) return
        // Phase 138: 진행 중이면 다시 보내지 않고, 연결 오류면 `다시 시도`(이미 지워졌으면 `404` 성공, Phase 92)
        launchKeyedAction(ItemActionKeys.shoppingDelete(itemId)) {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launchKeyedAction
            runCatchingCancellable {
                repository.deleteShoppingItem(hhId, itemId)
                refreshAfterChange(hhId, shopping = true)
            }.onFailure { reportActionFailure(it, "장보기 품목 삭제 실패") { deleteShoppingItem(itemId) } }
        }
    }

    fun clearPurchasedShoppingItems() = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        if (offlineBlocked()) return@launch
        runCatchingCancellable {
            val count = repository.clearPurchasedShoppingItems(hhId)
            refreshAfterChange(hhId, shopping = true)
            if (count > 0) {
                _message.value = "구매 완료 항목 ${count}개를 정리했어요."
            }
        }.onFailure { err ->
            _message.value = if (err is PendingShoppingPurchasesException) {
                // Phase 82: 대기 체크를 못 보냈으면 비우지 않는다 (체크를 푼 항목이 서버에서 지워지지 않게)
                "아직 보내지 못한 구매 체크가 있어 비우지 않았어요. 연결을 확인한 뒤 다시 시도해 주세요."
            } else {
                readableError(err, "구매 완료 정리 실패")
            }
        }
    }

    /**
     * Phase 113: 50개씩 나눠 차례로 보내고, [onResult] 로 결과를 알린다(모두 성공했을 때만 시트를 닫음).
     * 한 묶음이 실패하면 멈추고 `N개 넣었고, 나머지 M개는 …` 로 안내한다. 단위 불일치(`409 MERGE_UNIT_MISMATCH`)면
     * 그 품목 이름으로 안내하고 시트가 그 품목의 합치기를 끄게 한다.
     */
    fun moveShoppingItemsToInventory(
        entries: List<MoveShoppingItemEntryDto>,
        onResult: (ShoppingMoveOutcome) -> Unit = {},
    ) {
        if (entries.isEmpty()) return
        OfflineWriteGuard.blockMessage(isOnline.value)?.let { text ->
            _message.value = text
            onResult(ShoppingMoveOutcome.failure(text))
            return
        }
        // Phase 82: 진행 중이면 다시 보내지 않는다 (두 번째 요청의 409 가 성공 안내를 덮지 않게)
        if (!moveToInventoryFlag.tryStart()) return
        viewModelScope.launch {
            try {
                onResult(moveShoppingItemsToInventoryNow(entries))
            } finally {
                moveToInventoryFlag.finish()
            }
        }
    }

    private suspend fun moveShoppingItemsToInventoryNow(entries: List<MoveShoppingItemEntryDto>): ShoppingMoveOutcome {
        val hhId = tokenStorage.getCurrentHouseholdId()
            ?: return ShoppingMoveOutcome.failure(ItemEditSaveOutcome.NO_HOUSEHOLD_MESSAGE)
        // 오류의 품목 이름을 찾도록 보내기 전 이름을 기억한다(앞 묶음이 성공하면 목록에서 빠짐)
        // Phase 236: 등록 기록에 남길 항목이라 저장소에서 바로 읽는다(`shoppingItems.value` 는 모으는 곳이 없으면 빔)
        val shoppingNow = runCatchingCancellable { shoppingItemsNow(hhId) }.getOrDefault(emptyList())
        val namesById = shoppingNow.associate { it.id to it.name }
        val shoppingById = shoppingNow.associateBy { it.id }
        // Phase 138: 시간 초과 뒤 다시 보낸 묶음이 이미 옮겨졌으면(`409 SHOPPING_ITEM_ALREADY_MOVED`) 넣은 것으로 보고 다음 묶음을 보낸다
        // Phase 139: 서버는 그 묶음 전체를 되돌리므로 장보기 목록을 다시 받아 실제로 사라진 항목만 옮긴 것으로 센다.
        // 남은 항목이 있으면 거기서 멈추고 실패로 안내한다(시트는 열어 둠).
        var alreadyMovedCount = 0
        val result = ShoppingMoveChunks.run(entries) { chunk ->
            try {
                repository.moveShoppingItemsToInventory(hhId, chunk, syncAfter = false)
            } catch (err: HttpException) {
                if (!InventoryMoveRecovery.isAlreadyMoved(err.code(), errorCodeOf(err))) throw err
                val refreshedIds = runCatchingCancellable { repository.getShoppingItems(hhId) }
                    .getOrNull()?.mapTo(mutableSetOf()) { it.id }
                val split = AlreadyMovedChunk.split(chunk.map { it.shoppingItemId }, refreshedIds)
                if (split.remainingIds.isNotEmpty()) {
                    throw AlreadyMovedPartialException(split.movedIds.size, split.remainingIds.size)
                }
                alreadyMovedCount += split.movedIds.size
                null
            }
        }
        val error = result.error
        val partialMoved = (error as? AlreadyMovedPartialException)?.movedCount ?: 0
        val errorBody = (error as? HttpException)?.let { repository.extractErrorBody(it) }
        // Phase 138: 응답만 못 받았을 수 있으니(시간 초과·끊김) 보낸 묶음이 없어도 목록을 다시 받는다
        if (result.sent.isNotEmpty() || error is AlreadyMovedPartialException ||
            InventoryMoveRecovery.shouldSync(error, errorBody?.code)
        ) {
            repository.syncAfterInventoryMove(hhId)
            // Phase 184: 고른 장소가 지워졌으면 장소 목록도 다시 받는다
            if (errorBody?.code == InventoryMoveRecovery.LOCATION_NOT_FOUND) {
                runCatchingCancellable { repository.syncLocations(hhId) }
            }
            if (result.sent.isNotEmpty()) refreshActivitiesQuietly(hhId)
        }
        val movedCount = result.responses.sumOf { it?.movedCount ?: 0 } + alreadyMovedCount
        // Phase 144: 새 품목으로 넣은 항목은 등록 기록에 남긴다(다음에 같은 이름의 기본 장소·자주 등록한 품목)
        val nowMs = System.currentTimeMillis()
        recordRegistrations(
            hhId,
            result.sent.filter { it.mergeIntoItemId == null }.mapNotNull { entry ->
                val shopping = shoppingById[entry.shoppingItemId] ?: return@mapNotNull null
                RegistrationRecord(shopping.name, shopping.category, entry.locationId, shopping.unit, shopping.quantity, nowMs)
            },
        )
        if (error == null) {
            // Phase 38: 기존 품목에 합친 항목 수는 요청 기준 (응답 merged_item_ids 는 품목 중복 제거)
            val mergedCount = entries.count { it.mergeIntoItemId != null }
            _message.value = ShoppingMoveChunks.successMessage(movedCount, mergedCount)
            return ShoppingMoveOutcome.SUCCESS
        }
        // 오류 본문은 한 번만 읽을 수 있으므로 문구와 단위 불일치 품목을 같은 본문에서 정한다
        val body = errorBody
        val mismatchId = MergeUnitMismatch.shoppingItemId(body)
        val reason = when {
            error is AlreadyMovedPartialException -> AlreadyMovedChunk.REASON
            body?.code == MergeUnitMismatch.CODE -> MergeUnitMismatch.message(mismatchId?.let { namesById[it] })
            else -> InventoryMoveRecovery.staleMessage(body?.code)
                ?: NetworkErrorMessages.userMessage(error, body, "냉장고에 넣지 못했어요.")
        }
        // Phase 139: 멈춘 묶음에서 실제로 옮겨진 항목은 넣은 수에 더하고 실패 수에서 뺀다
        val text = ShoppingMoveChunks.partialFailureMessage(
            result.sent.size + partialMoved,
            result.failed.size - partialMoved,
            reason,
        )
        _message.value = text
        return ShoppingMoveOutcome.failure(text, mismatchId)
    }

    /**
     * Phase 186: 추천 목록을 새로 받은 뒤 정리.
     * - 기억해 둔 `진행 중` 추천이 이미 끝났으면 기억을 지운다(다음 `추천받기`가 새 조건으로 요청하도록).
     * - 목록을 받기 전에 끝난 평가의 화면 값은 버려 서버 값(다른 가족의 평가)을 보여 준다.
     */
    private fun onMenuListRefreshed(
        householdId: Long,
        list: List<MenuRecommendation>,
        settledFeedback: Map<CookedMenuRef, MenuRatingOverride>,
    ) {
        // Phase 188: 이어서 확인(시작 때 복원 포함)이 그 추천을 처리하는 중이면 건드리지 않는다
        // (먼저 지우면 완료 안내와 방금 끝난 추천 고르기가 빠진다)
        // Phase 189: 이어서 확인 코루틴이 막 시작해 아직 `추천 중` 표시를 올리기 전인 틈도 건너뛴다
        if (pendingMenuRestoreSettled && !_isGeneratingMenu.value && menuPollingJob?.isActive != true) {
            SharedMenuRecommendation.finishedPendingId(
                pendingMenuRecommendation.resumeIdFor(householdId),
                list.associate { it.id to it.status },
            )?.let { pendingMenuRecommendation.clear(it) }
        }
        if (menuFeedbackQueue.dropSettled(settledFeedback)) {
            _menuFeedback.value = menuFeedbackQueue.snapshot()
        }
    }

    fun refreshMenuRecommendations() = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        runCatchingCancellable {
            // Phase 94: 요청 뒤 성공으로 끝난 추천이 늦게 온 응답에 없으면 지우지 않는다
            val token = menuListFreshness.requestToken()
            val settledFeedback = menuFeedbackQueue.settledSnapshot()
            val list = repository.getMenuRecommendations(hhId)
            if (isCurrentHousehold(hhId)) {
                _menuRecommendations.value = menuListFreshness.merge(list, _menuRecommendations.value, token)
                onMenuListRefreshed(hhId, list, settledFeedback)
            }
        }
        loadAiMenuStatus(hhId)
        loadAiUsage(hhId)
    }

    /** Phase 24: 무료 AI 사용량 대시보드 수동 새로고침 (바텀시트 진입·당겨서 새로고침). */
    fun refreshAiUsage() = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        loadAiMenuStatus(hhId)
        loadAiUsage(hhId)
    }

    private suspend fun loadAiMenuStatus(hhId: Long) {
        runCatchingCancellable {
            val status = repository.getAiMenuStatus(hhId)
            if (isCurrentHousehold(hhId)) _aiMenuStatus.value = status
        }
    }

    private suspend fun loadAiUsage(hhId: Long) {
        _isAiUsageLoading.value = true
        try {
            runCatchingCancellable {
                val usage = repository.getAiMenuUsage(hhId)
                // Phase 72: 그사이 가구를 바꿨으면 이전 가구 사용량을 보여 주지 않는다
                if (isCurrentHousehold(hhId)) _aiUsage.value = usage
            }
        } finally {
            _isAiUsageLoading.value = false
        }
    }

    /**
     * Phase 143: 지금 가구의 저장된 추천 조건. 아직 읽지 못했으면 `null`, 읽었는데 저장한 적 없으면 `defaults = null`.
     */
    val savedMenuConditions: StateFlow<SavedMenuConditions?> = currentHouseholdId
        .flatMapLatest { hhId ->
            if (hhId == null) {
                flowOf(null)
            } else {
                aiMenuPreferences.menuConditionsFlow(hhId)
                    .map { raw -> SavedMenuConditions(hhId, MenuConditionDefaults.decode(raw)) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Phase 143: 추천 조건을 가구별로 기기에 저장한다(다음에 앱을 열어도 유지). */
    fun saveMenuConditions(householdId: Long, defaults: MenuConditionDefaults) {
        viewModelScope.launch {
            runCatchingCancellable { aiMenuPreferences.setMenuConditions(householdId, defaults.encode()) }
        }
    }

    /** Phase 24: 선택한 AI 엔진 선호를 기기에 저장 (다음 진입 시 복원). */
    fun setProviderPreference(preference: AiProviderPreference) = viewModelScope.launch {
        runCatchingCancellable { aiMenuPreferences.setProviderPreference(preference) }
    }

    fun clearFreeQuotaNotice() {
        _freeQuotaNotice.value = null
    }

    /** 비동기 FAILED / 동기 429 공통: 최신 quotas로 보완한 무료 한도 소진 안내 상태 구성. */
    private suspend fun applyFreeQuotaExhausted(hhId: Long, parsed: FreeQuotaExhaustedNotice?, fallbackMessage: String?) {
        loadAiMenuStatus(hhId)
        loadAiUsage(hhId)
        if (!isCurrentHousehold(hhId)) return
        val quotas = _aiUsage.value?.quotas?.takeIf { it.isNotEmpty() } ?: _aiMenuStatus.value?.quotas.orEmpty()
        _freeQuotaNotice.value = AiUsageLogic.buildFreeQuotaNotice(parsed, fallbackMessage, quotas)
    }

    fun generateMenuRecommendation(
        servings: Int,
        maxCookMinutes: Int?,
        stylePreference: String?,
        prioritizeExpiring: Boolean,
        // Phase 259: 위도·경도 인자를 없앴다(위치를 모으지 않음)
        // Phase 261: 동네 인자도 없앴다(동네 기능 삭제)
        selectedItemIds: List<Long> = emptyList(),
        fridgeOnly: Boolean = false,
        providerPreference: AiProviderPreference? = null,
        // Phase 226: 이번 추천에만 뺄 재료(`exclude_ingredients`) — 화면 `onGenerate` 의 8번째 인자(Phase 259: 위도·경도, Phase 261: 동네 인자 제거)
        excludeIngredients: List<String> = emptyList(),
        resumeOnly: Boolean = false,
    ) {
        if (_isGeneratingMenu.value) return
        // Phase 272: 요리 후보로 메뉴를 만드는 중에는 AI 추천을 시작하지 않는다(화면 버튼도 꺼 둔다)
        if (_catalogPickState.value.isCreating) return
        menuPollingJob?.cancel()
        // Phase 115: 가구 전환으로 취소된 이전 작업의 마무리가 새로 이어서 확인하는 작업의 진행 표시를 지우지 않게
        val generationSeq = ++menuGenerationSeq
        menuPollingJob = viewModelScope.launch {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
        // Phase 84: 확인이 끊긴 진행 중 추천이 있으면 새로 요청하지 않고 먼저 그 추천을 이어서 확인한다
        // (진행 중 추천이 이미 오늘 횟수를 썼을 수 있어 한도·엔진 확인보다 먼저)
        val resumeId = pendingMenuRecommendation.resumeIdFor(hhId)
        // Phase 94: 앱을 다시 켰을 때 이어서 확인하는 경우 기억이 없으면 새로 요청하지 않는다
        if (resumeOnly && resumeId == null) return@launch
        if (resumeId == null && _aiMenuStatus.value?.isDailyLimitReached == true) {
            val limit = _aiMenuStatus.value?.dailyLimit ?: 0
            _message.value = "오늘의 AI 메뉴 추천은 하루 ${limit}회까지 이용할 수 있어요. 내일 0시에 초기화돼요."
            refreshMenuRecommendations()
            return@launch
        }
        if (resumeId == null && !AiUsageLogic.hasActiveProvider(_aiMenuStatus.value)) {
            _message.value = "사용 가능한 무료 AI가 없어 추천을 시작할 수 없어요. 초기화 이후 다시 시도해 주세요."
            return@launch
        }
        val preference = providerPreference ?: this@MainViewModel.providerPreference.value
        _isGeneratingMenu.value = true
        _lastMenuError.value = null
        _freeQuotaNotice.value = null
        _menuGenerationStage.value = if (resumeId != null) "진행 중인 추천 확인 중..." else "AI 추천 요청 전송 중..."
        val beforeEventId = diagnosticLogStore.events.value.firstOrNull()?.id ?: 0L
        val startedMs = System.currentTimeMillis()
        _menuGenerationStartedAtMs.value = startedMs
        // Phase 138: 새 추천 요청(`POST`)을 보내는 중인지 — 끊기거나 시간 초과되면 서버에 만들어진 작업을 찾아 이어서 확인한다
        var postInFlight = false
        var recoveredRecommendationId: Long? = null
        try {
            // 요청 직전 현재 보유(ACTIVE) 품목 기준으로 선택 ID 정규화 (중복·소진 품목·30개 초과 제거)
            // Phase 236: `activeItems.value` 는 모으는 화면이 없으면 비어 고른 재료가 모두 빠진다 — 저장소에서 바로 읽는다
            // Phase 237: 이 읽기는 멈출 수 있어 `try` 안에서 한다 — 여기서 취소돼도 `finally` 가 진행 중 표시를 끈다
            val activeNow = runCatchingCancellable { activeItemsNow(hhId) }.getOrDefault(activeItems.value)
            val sanitizedSelectedIds = TodayMenuLogic.sanitizeSelectedItemIds(selectedItemIds, activeNow)
            runCatchingCancellable {
                val resumed = resumeId?.let { id -> resumePendingMenuRecommendation(hhId, id) }
                if (resumeOnly && resumed == null) {
                    // Phase 94: 기억한 추천이 실패·삭제로 끝났으면 새로 요청하지 않고 목록만 다시 받는다
                    refreshMenuRecommendations()
                    return@launch
                }
                postInFlight = resumed == null
                val initial = resumed ?: repository.generateMenuRecommendation(
                    householdId = hhId,
                    request = MenuRecommendationRequestDto(
                        servings = servings,
                        maxCookMinutes = maxCookMinutes,
                        stylePreference = stylePreference?.trim()?.takeIf { it.isNotEmpty() },
                        // Phase 226: 이번만 뺄 재료 — 비어 있으면 기본값(빈 목록)이라 요청 본문에 실리지 않는다
                        excludeIngredients = ExcludeOnceIngredients.sanitize(excludeIngredients),
                        prioritizeExpiring = prioritizeExpiring,
                        selectedItemIds = sanitizedSelectedIds,
                        fridgeOnly = fridgeOnly,
                        providerPreference = preference.wire,
                    ),
                    asyncMode = true,
                )
                postInFlight = false

                var finalResult = initial
                if (PendingMenuRecommendation.isInProgress(initial.status)) {
                    // Phase 84: 확인이 끊겨도 다음 `다시 시도`가 이 추천을 이어서 확인하도록 기억한다
                    pendingMenuRecommendation.track(hhId, initial.id)
                    _menuGenerationStage.value = initial.progressStage ?: "AI가 메뉴를 생성 중입니다..."
                    var consecutivePollErrors = 0
                    for (attempt in 1..MENU_POLL_MAX_ATTEMPTS) {
                        delay(MENU_POLL_INTERVAL_MS)
                        val polled = runCatchingCancellable {
                            repository.getMenuRecommendation(hhId, initial.id)
                        }.getOrElse { pollErr ->
                            consecutivePollErrors += 1
                            // Phase 84: 표시 `(n/3)` 과 멈추는 기준이 같은 상수를 쓴다(3번 다시 확인 뒤 멈춤)
                            _menuGenerationStage.value = MenuPollRetry.stageAfterError(consecutivePollErrors)
                                ?: throw pollErr
                            null
                        }
                        if (polled != null) {
                            consecutivePollErrors = 0
                            finalResult = polled
                            _menuGenerationStage.value = polled.progressStage ?: "AI가 메뉴를 생성 중입니다..."
                            if (polled.status == "SUCCEEDED" || polled.status == "FAILED") {
                                break
                            }
                        }
                    }
                }

                val elapsedMs = System.currentTimeMillis() - startedMs
                if (!PendingMenuRecommendation.isInProgress(finalResult.status)) {
                    pendingMenuRecommendation.clear(finalResult.id)
                }
                val outcome = if (Phase115MenuFailure.isEmptySuccess(finalResult.status, finalResult.menus.size)) {
                    EMPTY_SUCCESS_OUTCOME
                } else {
                    finalResult.status
                }
                when (outcome) {
                    EMPTY_SUCCESS_OUTCOME -> {
                        // Phase 115: 메뉴 0개 성공(구버전 서버)은 빈 화면 대신 실패 안내, 방금 완료 추천으로 고르지 않음
                        menuListFreshness.markCompleted(finalResult.id)
                        runCatchingCancellable { _aiMenuStatus.value = repository.getAiMenuStatus(hhId) }
                        loadAiUsage(hhId)
                        _message.value = Phase115MenuFailure.EMPTY_RESULT_MESSAGE
                    }
                    "SUCCEEDED" -> {
                        menuListFreshness.markCompleted(finalResult.id)
                        _menuRecommendations.value = listOf(finalResult) +
                            _menuRecommendations.value.filterNot { it.id == finalResult.id }
                        // Phase 23: 화면이 방금 완료된 신규 추천을 즉시 자동 선택하도록 알림
                        _latestCompletedMenuRecommendationId.value = finalResult.id
                        runCatchingCancellable { _activities.value = repository.getActivities(hhId) }
                        runCatchingCancellable { _aiMenuStatus.value = repository.getAiMenuStatus(hhId) }
                        // Phase 24: 추천 완료 시 무료 AI 잔여 사용량 자동 갱신
                        loadAiUsage(hhId)
                        _message.value = SharedMenuRecommendation.successMessage(
                            shared = initial.sharedFromOtherMember,
                            menuCount = finalResult.menus.size,
                        )
                    }
                    "FAILED" -> {
                        // Phase 115: 코드별 실제 상태(항상 502 아님)
                        val recorded = diagnosticLogStore.record(
                            method = "POST",
                            path = "/api/v1/households/$hhId/menu-recommendations/${finalResult.id}",
                            statusCode = Phase115MenuFailure.statusFor(finalResult.errorCode),
                            errorKind = Phase115MenuFailure.errorKindFor(finalResult.errorCode),
                            serverErrorCode = finalResult.errorCode ?: "AI_RECOMMENDATION_FAILED",
                            elapsedMs = elapsedMs,
                            summary = finalResult.errorMessage ?: if (
                                TodayMenuLogic.isNoFridgeOnlyMenuFound(finalResult.errorCode)
                            ) {
                                "선택한 냉장고 재료만으로는 만들 수 있는 요리를 찾지 못했어요."
                            } else {
                                "AI 메뉴 추천에 실패했어요."
                            },
                            model = finalResult.modelName,
                        )
                        // Phase 115: 화면에는 코드별 사용자 문구, 서버 문구는 진단 힌트에만
                        val event = Phase115MenuFailure.present(recorded)
                        _lastMenuError.value = event
                        if (AiUsageLogic.classifyFailure(finalResult.errorCode, null) == MenuFailureKind.FREE_QUOTA_EXHAUSTED) {
                            applyFreeQuotaExhausted(hhId, null, event.summary)
                        } else {
                            runCatchingCancellable { _aiMenuStatus.value = repository.getAiMenuStatus(hhId) }
                            loadAiUsage(hhId)
                        }
                        if (Phase115MenuFailure.shouldRefreshItems(finalResult.errorCode)) {
                            runCatchingCancellable { repository.syncItems(hhId) }
                        }
                        _message.value = Phase115MenuFailure.toastMessage(event)
                    }
                    else -> {
                        val event = diagnosticLogStore.record(
                            method = "GET",
                            path = "/api/v1/households/$hhId/menu-recommendations/${finalResult.id}",
                            errorKind = DiagnosticErrorKind.TIMEOUT,
                            elapsedMs = elapsedMs,
                            summary = "AI 추천 생성이 ${MENU_POLL_MAX_ATTEMPTS * MENU_POLL_INTERVAL_MS / 1000}초 내에 완료되지 않았어요. 잠시 후 다시 확인해 주세요.",
                            stage = finalResult.progressStage,
                            model = finalResult.modelName,
                        )
                        _lastMenuError.value = event
                        _message.value = "${event.badgeLabel()}: ${event.summary}"
                        // Phase 84: 시간 초과여도 서버에서 끝났을 수 있어 추천 목록·남은 횟수를 다시 받는다
                        refreshMenuRecommendations()
                    }
                }
            }.onFailure { err ->
                // Phase 138: 추천 요청이 끊기거나 시간 초과됐으면 목록을 다시 받아 방금 만든 진행 중 작업을 이어서 확인한다
                if (MenuPostTimeoutRecovery.shouldRecover(err, postInFlight)) {
                    val recovered = runCatchingCancellable { repository.getMenuRecommendations(hhId) }.getOrNull()
                        ?.let { MenuPostTimeoutRecovery.pickRunning(it, hhId, System.currentTimeMillis()) }
                    if (recovered != null && isCurrentHousehold(hhId)) {
                        pendingMenuRecommendation.track(hhId, recovered)
                        recoveredRecommendationId = recovered
                        _message.value = MenuPostTimeoutRecovery.RESUME_MESSAGE
                        return@onFailure
                    }
                }
                val elapsedMs = System.currentTimeMillis() - startedMs
                val recorded = diagnosticLogStore.events.value
                    .firstOrNull { it.id > beforeEventId && it.path.contains("menu-recommendations") }
                val rawEvent = recorded ?: run {
                    val kind = when {
                        err is SocketTimeoutException -> DiagnosticErrorKind.TIMEOUT
                        err is SerializationException -> DiagnosticErrorKind.PARSE_ERROR
                        err is HttpException -> DiagnosticErrorKind.HTTP_ERROR
                        err is IOException -> DiagnosticErrorKind.NETWORK_ERROR
                        else -> DiagnosticErrorKind.UNKNOWN
                    }
                    diagnosticLogStore.record(
                        method = "POST",
                        path = "/api/v1/households/$hhId/menu-recommendations",
                        statusCode = (err as? HttpException)?.code(),
                        errorKind = kind,
                        elapsedMs = elapsedMs,
                        summary = readableError(err, "메뉴 추천 생성 중 오류가 발생했어요."),
                        errorType = err.javaClass.simpleName,
                        hint = DiagnosticSummaries.exceptionHint(err), // Phase 101: 앱 예외만 원문, 그 밖은 종류·호스트 가림
                    )
                }
                // Phase 115: 코드별 사용자 문구(서버 문구는 진단 힌트에만)
                val event = Phase115MenuFailure.present(rawEvent)
                // Phase 115: 다른 구성원이 쓴 품목이 선택에 남은 경우 — 품목을 새로 받아 다음 요청 때 선택을 정리한다
                if (Phase115MenuFailure.shouldRefreshItems(event.serverErrorCode)) {
                    runCatchingCancellable { repository.syncItems(hhId) }
                }
                // Phase 24: 같은 429라도 error.code로 일일 한도 / 무료 AI 한도 소진을 구분
                when (AiUsageLogic.classifyFailure(event.serverErrorCode, event.statusCode)) {
                    MenuFailureKind.DAILY_LIMIT_REACHED -> {
                        // 다른 구성원이 받은 오늘 추천을 즉시 동기화
                        runCatchingCancellable { _menuRecommendations.value = repository.getMenuRecommendations(hhId) }
                        runCatchingCancellable { _aiMenuStatus.value = repository.getAiMenuStatus(hhId) }
                    }
                    MenuFailureKind.FREE_QUOTA_EXHAUSTED -> {
                        val rawBody = runCatchingCancellable {
                            (err as? HttpException)?.response()?.errorBody()?.string()
                        }.getOrNull()
                        applyFreeQuotaExhausted(hhId, AiUsageLogic.parseFreeQuotaError(rawBody), event.summary)
                    }
                    else -> {
                        // Phase 84: 확인이 끊겨도 서버에서는 추천이 끝났을 수 있어 목록·남은 횟수를 다시 받는다
                        refreshMenuRecommendations()
                    }
                }
                _lastMenuError.value = event
                _message.value = Phase115MenuFailure.toastMessage(event)
            }
        } finally {
            if (generationSeq == menuGenerationSeq) {
                _isGeneratingMenu.value = false
                _menuGenerationStage.value = null
                _menuGenerationStartedAtMs.value = null
            }
        }
        // Phase 138: 찾은 진행 중 작업을 기존 이어서 확인(Phase 84·94) 경로로 확인한다(새 요청은 보내지 않음)
        if (recoveredRecommendationId != null && generationSeq == menuGenerationSeq) {
            resumePendingMenuRecommendationOnStart()
        }
        }
    }

    /** Phase 115: 가장 최근에 시작한 메뉴 추천 작업 번호(취소된 이전 작업의 마무리 구분용). */
    private var menuGenerationSeq = 0L
    private val EMPTY_SUCCESS_OUTCOME = "SUCCEEDED_EMPTY"

    /**
     * Phase 84: 기억해 둔 진행 중 추천을 먼저 확인한다. 아직 진행 중이거나 이미 성공했으면 그 추천을 돌려주고
     * (새 요청 없이 이어서 확인·표시), 실패로 끝났거나 없어졌으면(`404`) 기억을 지우고 `null`(새로 요청).
     * 확인 자체가 실패(연결 끊김 등)하면 기억은 그대로 두고 오류를 던진다.
     */
    private suspend fun resumePendingMenuRecommendation(hhId: Long, recommendationId: Long): MenuRecommendation? {
        val existing = try {
            repository.getMenuRecommendation(hhId, recommendationId)
        } catch (err: HttpException) {
            if (err.code() == 404) {
                pendingMenuRecommendation.clear(recommendationId)
                return null
            }
            throw err
        }
        if (existing.status == "FAILED") {
            pendingMenuRecommendation.clear(recommendationId)
            return null
        }
        return existing
    }

    /**
     * Phase 94: 앱을 다시 켰을 때 설정 저장소에 기억된 진행 중 추천을 이어서 확인한다.
     * 실패·삭제로 끝났으면 새로 요청하지 않는다(폼 값은 쓰이지 않음).
     */
    private fun resumePendingMenuRecommendationOnStart() {
        generateMenuRecommendation(
            servings = 2,
            maxCookMinutes = null,
            stylePreference = null,
            prioritizeExpiring = true,
            resumeOnly = true,
        )
    }

    /**
     * Phase 149: `요리했어요` 서버 기록 — 안내 없이 보내고, 실패하면 한 번만 다시 보낸 뒤 포기한다(기록만 남김).
     * 같은 날 이미 기록(`already_recorded`)도 성공이다. 같은 키라 다시 보내도 두 번 기록되지 않는다.
     */
    /** Phase 272: 요리 기록 보내기 — 화면에서 본 제목(`expected_title`)을 함께 보낸다. */
    private suspend fun sendCookedRecord(householdId: Long, request: CookedMenuRecordRequest) =
        CookedRecordOnly.send(householdId, request) { hh, rec, idx, key ->
            repository.recordMenuCooked(hh, rec, idx, key, request.expectedTitle)
        }

    private fun recordMenuCookedQuietly(householdId: Long, request: CookedMenuRecordRequest) {
        viewModelScope.launch {
            for (attempt in 0 until CookedMenuRecordPolicy.MAX_ATTEMPTS) {
                // Phase 153: 처리를 시작할 때 고정한 가구 경로로 보낸다(그사이 가구를 바꿔도 새 가구로 가지 않음)
                val result = runCatchingCancellable { sendCookedRecord(householdId, request) }
                if (result.isSuccess) return@launch
                val err = result.exceptionOrNull()
                val code = (err as? HttpException)?.code()
                // Phase 272: 그 자리가 다른 요리로 바뀌었으면 다시 보내지 않고, 알리고 목록을 새로 받는다
                if (err != null && MenuChanged.isMenuChanged(errorCodeOf(err))) {
                    if (isCurrentHousehold(householdId)) onMenuChanged(request.ref, err)
                    return@launch
                }
                if (!CookedMenuRecordPolicy.shouldRetry(attempt, code)) {
                    runCatching { Log.w(TAG_PHASE149, "menu cooked record gave up: ${err?.javaClass?.simpleName} $code") }
                    return@launch
                }
                delay(CookedMenuRecordPolicy.RETRY_DELAY_MS)
            }
        }
    }

    /**
     * Phase 149: 지금 가구의 못 먹는 재료를 받는다. [force] 가 아니면 이미 받은 값이 있을 때 다시 받지 않는다
     * (추천 조건 창). 설정 화면을 열거나 다시 시도할 때는 [force].
     */
    fun loadAvoidIngredients(force: Boolean = false) {
        viewModelScope.launch {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
            val current = _avoidIngredients.value
            if (!force && current.savedFor(hhId) != null) return@launch
            if (current.householdId == hhId && current.isLoading) return@launch
            avoidLoadJob?.cancel()
            _avoidIngredients.value = if (current.householdId == hhId) {
                current.copy(isLoading = true, loadError = null)
            } else {
                AvoidIngredientsState(householdId = hhId, isLoading = true)
            }
            avoidLoadJob = viewModelScope.launch {
                val result = runCatchingCancellable { repository.getMenuPreferences(hhId) }
                _avoidIngredients.update { st ->
                    if (st.householdId != hhId) return@update st
                    result.fold(
                        onSuccess = { st.copy(saved = it, isLoading = false, loadError = null) },
                        onFailure = { st.copy(isLoading = false, loadError = readableError(it, AvoidIngredients.LOAD_FAILED_MESSAGE)) },
                    )
                }
            }
        }
    }

    /** Phase 149: 못 먹는 재료 저장. 실패하면 편집 내용은 화면에 그대로 두고 문구만 보인다. */
    fun saveAvoidIngredients(list: List<String>) {
        val cleaned = AvoidIngredients.normalize(list)
        AvoidIngredients.validate(cleaned)?.let { msg ->
            _avoidIngredients.update { it.copy(saveError = msg) }
            return
        }
        if (_avoidIngredients.value.isSaving) return
        if (OfflineWriteGuard.blockMessage(isOnline.value) != null) {
            _avoidIngredients.update { it.copy(saveError = NetworkErrorMessages.OFFLINE) }
            return
        }
        viewModelScope.launch {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
            if (_avoidIngredients.value.householdId != hhId) {
                _avoidIngredients.value = AvoidIngredientsState(householdId = hhId)
            }
            _avoidIngredients.update { it.copy(isSaving = true, saveError = null) }
            val result = runCatchingCancellable { repository.updateMenuPreferences(hhId, cleaned) }
            _avoidIngredients.update { st ->
                if (st.householdId != hhId) return@update st
                result.fold(
                    onSuccess = {
                        st.copy(saved = it, isSaving = false, saveError = null, loadError = null, saveSeq = st.saveSeq + 1)
                    },
                    onFailure = { err ->
                        val text = if (err is HttpException && err.code() == 422) {
                            readableError(err, AvoidIngredients.SAVE_FAILED_MESSAGE)
                        } else {
                            NetworkErrorMessages.forConnectivity(err)?.let { "$it ${AvoidIngredients.SAVE_FAILED_MESSAGE}" }
                                ?: AvoidIngredients.SAVE_FAILED_MESSAGE
                        }
                        st.copy(isSaving = false, saveError = text)
                    },
                )
            }
            if (result.isSuccess) _message.value = AvoidIngredients.SAVED_MESSAGE
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 156: 가족 구성원 관리(나가기·내보내기·방장 넘기기)
    // ---------------------------------------------------------------------------------------------

    /** Phase 156: 지금 가구의 구성원 목록과 내 id 를 받는다(화면을 열 때·다시 시도·동작 뒤). */
    fun loadHouseholdMembers() {
        viewModelScope.launch {
            val hhId = tokenStorage.getCurrentHouseholdId() ?: return@launch
            membersLoadJob?.cancel()
            _householdMembers.update { st ->
                if (st.householdId == hhId) st.copy(isLoading = true, loadError = null)
                else HouseholdMembersState(householdId = hhId, isLoading = true)
            }
            membersLoadJob = viewModelScope.launch {
                val result = runCatchingCancellable { repository.getMembersWithMe(hhId) }
                _householdMembers.update { st ->
                    if (st.householdId != hhId) return@update st
                    result.fold(
                        onSuccess = { (list, me) ->
                            st.copy(members = list, myUserId = me, isLoading = false, loadError = null)
                        },
                        onFailure = {
                            st.copy(isLoading = false, loadError = readableError(it, HouseholdMemberRules.LOAD_FAILED_MESSAGE))
                        },
                    )
                }
                result.onSuccess { (list, _) -> householdCheck.ifCurrent(hhId) { _memberCount.value = list.size } }
            }
        }
    }

    fun clearMemberActionError() {
        _householdMembers.update { it.copy(actionError = null) }
    }

    /**
     * Phase 156: 구성원 동작 공통 — 오프라인이면 보내지 않고, 다른 동작이 진행 중이면 무시한다.
     * 실패하면 화면 안 문구로 알리고, 권한·구성원이 바뀐 오류(`403`·`404`)면 목록을 새로 받는다.
     */
    private fun runMemberAction(
        action: MemberAction,
        targetUserId: Long,
        block: suspend (hhId: Long) -> Unit,
    ) {
        val st = _householdMembers.value
        if (st.isBusy) return
        OfflineWriteGuard.blockMessage(isOnline.value)?.let { text ->
            _householdMembers.update { it.copy(actionError = text) }
            return
        }
        _householdMembers.update { it.copy(busyAction = action, busyTargetUserId = targetUserId, actionError = null) }
        viewModelScope.launch {
            val hhId = tokenStorage.getCurrentHouseholdId()
            try {
                if (hhId == null || _householdMembers.value.householdId != hhId) return@launch
                runCatchingCancellable { block(hhId) }.onFailure { err ->
                    val body = (err as? HttpException)?.let { repository.extractErrorBody(it) }
                    val status = (err as? HttpException)?.code()
                    val text = MemberActionMessages.forError(body?.code, status)
                        ?: readableError(err, MemberActionMessages.failedFallback(action))
                    _householdMembers.update { if (it.householdId == hhId) it.copy(actionError = text) else it }
                    if (MemberActionMessages.shouldReload(body?.code, status)) {
                        loadHouseholdMembers()
                        // 방장이 바뀌었을 수 있다 — 설정 화면 역할 표시도 맞춘다
                        runCatchingCancellable { repository.getFullHouseholds() }.onSuccess { _households.value = it }
                    }
                }
            } finally {
                _householdMembers.update { it.copy(busyAction = null, busyTargetUserId = null) }
            }
        }
    }

    /** Phase 156: 방장 넘기기(방장만). 성공하면 바뀐 목록을 쓰고 설정 화면 역할도 다시 받는다. */
    fun transferHouseholdOwner(targetUserId: Long) = runMemberAction(MemberAction.TRANSFER_OWNER, targetUserId) { hhId ->
        val list = repository.transferOwner(hhId, targetUserId)
        _householdMembers.update { if (it.householdId == hhId) it.copy(members = list) else it }
        _households.value = _households.value.map { if (it.id == hhId) it.copy(role = "MEMBER") else it }
        _message.value = MemberActionMessages.TRANSFERRED
        runCatchingCancellable { repository.getFullHouseholds() }.onSuccess { _households.value = it }
    }

    /** Phase 156: 내보내기(방장만). */
    fun removeHouseholdMember(targetUserId: Long) = runMemberAction(MemberAction.REMOVE, targetUserId) { hhId ->
        val name = _householdMembers.value.members?.firstOrNull { it.userId == targetUserId }?.nickname.orEmpty()
        repository.removeMember(hhId, targetUserId)
        _householdMembers.update { st ->
            if (st.householdId != hhId) return@update st
            st.copy(members = st.members?.filterNot { it.userId == targetUserId })
        }
        householdCheck.ifCurrent(hhId) {
            _householdMembers.value.members?.let { _memberCount.value = it.size }
        }
        _message.value = MemberActionMessages.removed(name.ifBlank { "구성원" })
        refreshActivitiesQuietly(hhId)
    }

    /**
     * Phase 156: 이 가구에서 나가기. 성공하면 Phase 84 내보내짐 처리와 같이 그 가구의 기기 목록을 지우고
     * 남은 가구가 있으면 그 가구로, 없으면 가구 선택(만들기·참여) 단계로 보낸다. 마지막 방장이면 서버가 거절한다.
     */
    fun leaveHousehold() {
        val me = _householdMembers.value.myUserId ?: return
        runMemberAction(MemberAction.LEAVE, me) { hhId ->
            try {
                repository.removeMember(hhId, me)
            } catch (e: HttpException) {
                // Phase 157: 앞선 나가기 응답이 사라졌으면 서버는 이미 내보냈다 — 404·403 은 나간 것으로 본다
                if (!LeaveHouseholdPolicy.treatAsAlreadyLeft(e.code())) throw e
            }
            val remaining = runCatchingCancellable { repository.getFullHouseholds() }
                .getOrElse { _households.value }
                .filterNot { it.id == hhId }
            _households.value = remaining
            runCatchingCancellable { repository.forgetHousehold(hhId) }
            _householdMembers.value = HouseholdMembersState()
            when (val decision = HouseholdMembershipDecision.decide(hhId, remaining)) {
                is HouseholdMembershipDecision.SwitchTo -> {
                    switchHousehold(decision.householdId)
                    _message.value = MemberActionMessages.LEFT_SWITCHED
                }
                else -> {
                    tokenStorage.clearCurrentHouseholdId()
                    resetHouseholdScopedState()
                    runCatching { NotificationHelper.cancelExpirySummary(appContext) }
                    _message.value = MemberActionMessages.LEFT_NO_HOUSEHOLD
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 156: 비밀번호 바꾸기
    // ---------------------------------------------------------------------------------------------

    fun openPasswordChange() {
        _passwordChange.value = PasswordChangeState(isOpen = true)
    }

    /** 닫으면 입력을 지운다. 보내는 중이면 결과는 그대로 반영된다(토큰 저장). */
    fun closePasswordChange() {
        _passwordChange.update { PasswordChangeState(isSubmitting = it.isSubmitting) }
    }

    fun updatePasswordDraft(current: String? = null, newPassword: String? = null, confirm: String? = null) {
        _passwordChange.update {
            it.copy(
                current = current ?: it.current,
                newPassword = newPassword ?: it.newPassword,
                confirm = confirm ?: it.confirm,
                error = null,
            )
        }
    }

    fun submitPasswordChange() {
        val st = _passwordChange.value
        if (st.isSubmitting) return
        PasswordChangeRules.validate(st.current, st.newPassword, st.confirm)?.let { msg ->
            _passwordChange.update { it.copy(error = msg) }
            return
        }
        OfflineWriteGuard.blockMessage(isOnline.value)?.let { text ->
            _passwordChange.update { it.copy(error = text) }
            return
        }
        _passwordChange.update { it.copy(isSubmitting = true, error = null) }
        viewModelScope.launch {
            val result = runCatchingCancellable { repository.changePassword(st.current, st.newPassword) }
            result.fold(
                onSuccess = {
                    _passwordChange.value = PasswordChangeState()
                    _message.value = PasswordChangeRules.SUCCESS
                },
                onFailure = { err ->
                    val body = (err as? HttpException)?.let { repository.extractErrorBody(it) }
                    val text = PasswordChangeRules.forError(body?.code, body?.message)
                        ?: readableError(err, PasswordChangeRules.FAILED)
                    val stillOpen = _passwordChange.value.isOpen
                    _passwordChange.update { it.copy(isSubmitting = false, error = if (it.isOpen) text else it.error) }
                    // 시트를 닫은 뒤 실패하면 스낵바로 알린다
                    if (!stillOpen) _message.value = text
                },
            )
        }
    }

    /** Phase 149: 저장 실패 문구를 지운다(입력을 다시 고치기 시작할 때). */
    fun clearAvoidIngredientsError() {
        _avoidIngredients.update { it.copy(saveError = null) }
    }

    /** Phase 84: 화면이 방금 완료된 추천으로 한 번 전환한 뒤 부른다(탭에 다시 들어와도 고른 추천을 바꾸지 않게). */
    fun consumeLatestCompletedMenuRecommendation() {
        _latestCompletedMenuRecommendationId.value = null
    }

    /**
     * Phase 144: `이 메뉴로 요리했어요` — 체크한 재료를 차례로 처리한다. `다 씀`은 `다 먹었어요`와 같은 소비(남은 양 없음),
     * `일부 씀`은 보낼 때의 최신 수량 기준 차이(`quantity_delta`, Phase 136)로 남은 양에 맞춘다(이미 그 이하면 보내지 않음 —
     * 다시 시도해도 두 번 빼지 않음). 실패한 재료만 모아 `N개 중 M개를 정리하지 못했어요` + `다시 시도`(실패한 것만).
     * 진행 중에는 다시 보내지 않는다.
     *
     * Phase 147: 시작했으면 `true`(화면은 그때만 시트를 닫음). 오프라인이면 안내 띠·문구, 이미 처리 중이면 `이미 처리 중이에요.`
     * 를 보이고 `false`. 다시 시도([isRetry])이거나 앞선 시도가 연결 오류 뒤 동기화하지 못했으면 목록을 먼저 받고, 받지 못하면
     * 보내지 않는다([CookedUsageRetryPolicy] — 옛 수량으로 차이를 다시 계산해 두 번 빼지 않게).
     */
    fun applyCookedUsage(
        actions: List<CookedUsageAction>,
        onResult: (CookedUsageOutcome) -> Unit = {},
        isRetry: Boolean = false,
        cookedMenu: CookedMenuRef? = null,
        expectedTitle: String? = null,
    ): Boolean = applyCookedUsageWithRecord(
        actions = actions,
        onResult = onResult,
        isRetry = isRetry,
        // Phase 149: 중복 방지 키는 처리 하나에 한 번 만든다(동기화 실패 뒤 `다시 시도`에도 같은 키)
        // Phase 272: 화면에서 본 메뉴 제목을 함께 보낸다(그사이 그 자리가 바뀌었으면 기록하지 않음)
        record = cookedMenu?.let { CookedMenuRecordRequest.create(it, expectedTitle = expectedTitle ?: heldMenuTitle(it)) },
        pinnedHouseholdId = null,
    )

    /**
     * Phase 153: [pinnedHouseholdId] 는 앞선 시도에서 고정한 가구(첫 시도면 `null` — 지금 가구로 고정).
     * 재료 처리·서버 기록·`다시 시도`는 모두 고정한 가구를 쓰고, 다시 시도할 때 가구가 바뀌었으면 보내지 않는다.
     */
    private fun applyCookedUsageWithRecord(
        actions: List<CookedUsageAction>,
        onResult: (CookedUsageOutcome) -> Unit,
        isRetry: Boolean,
        record: CookedMenuRecordRequest?,
        pinnedHouseholdId: Long?,
    ): Boolean {
        if (actions.isEmpty()) return false
        if (offlineBlocked()) return false
        if (!cookedUsageFlag.tryStart()) {
            _message.value = CookedUsageRetryPolicy.BUSY_MESSAGE
            return false
        }
        viewModelScope.launch {
            try {
                val hhId = pinCookedHousehold(pinnedHouseholdId) ?: return@launch
                val outcome = applyCookedUsageNow(hhId, actions, isRetry, record) ?: return@launch
                // Phase 149: 재료 처리 결과와 상관없이 서버에 `요리했어요`를 조용히 기록한다(처리 하나에 한 번)
                // Phase 153: 지금 가구가 아니라 처리를 시작할 때 고정한 가구로 기록한다
                record?.let { req -> recordMenuCookedQuietly(hhId, req) }
                onResult(outcome)
                if (outcome.failed.isEmpty()) {
                    // Phase 269: 요리 기록을 남긴 메뉴면 맛을 묻는다(`좋아요` 한 번으로 평가)
                    showCookedMessage(
                        ref = record?.ref,
                        plainMessage = outcome.message,
                        askMessage = MenuFollowUpPrompt.cookedUsageMessage(outcome.message),
                        title = record?.expectedTitle,
                    )
                } else {
                    val failed = outcome.failed
                    _retryPrompt.value = RetryPrompt(++retryPromptSeq, outcome.message) {
                        applyCookedUsageWithRecord(failed, onResult = {}, isRetry = true, record = null, pinnedHouseholdId = hhId)
                    }
                }
            } finally {
                cookedUsageFlag.finish()
            }
        }
        return true
    }

    /**
     * Phase 153: 처리에 쓸 가구. 첫 시도는 지금 가구로 고정하고, 다시 시도는 고정한 가구가 아직 지금 가구일 때만 그 가구.
     * 가구가 바뀌었으면 `가구가 바뀌어 다시 시도하지 않았어요` 를 보이고 `null`.
     */
    private suspend fun pinCookedHousehold(pinned: Long?): Long? {
        val current = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
        return when (val decision = CookedHouseholdPin.decide(pinned, current)) {
            is CookedHouseholdPin.Decision.Proceed -> decision.householdId
            CookedHouseholdPin.Decision.HouseholdChanged -> {
                _message.value = CookedHouseholdPin.CHANGED_MESSAGE
                null
            }
            CookedHouseholdPin.Decision.NoHousehold -> null
        }
    }

    // Phase 164: 메뉴 평가(좋아요·별로예요) — 화면에서 바꾼 값(낙관적), 저장 실패면 되돌림
    // Phase 165: 메뉴마다 요청을 하나씩 보내고, 보내는 중 바뀐 값은 끝난 뒤 마지막 값만 보낸다
    private val menuFeedbackQueue = FeedbackSendQueue()
    private val _menuFeedback = MutableStateFlow<Map<CookedMenuRef, MenuRatingOverride>>(emptyMap())
    val menuFeedback: StateFlow<Map<CookedMenuRef, MenuRatingOverride>> = _menuFeedback.asStateFlow()

    /**
     * Phase 164: 펼친 카드의 `👍 좋아요`·`👎 별로예요`. [current] 는 화면에 보이는 평가, 같은 버튼이면 취소한다.
     * 화면을 바로 바꾸고 처음 보낼 때의 가구 경로로 `PUT .../feedback`(요청마다 새 중복 방지 키)을 보낸다.
     * Phase 165: 같은 메뉴는 한 번에 하나만 보내고([FeedbackSendQueue]), 보내는 중 누른 값은 끝난 뒤 마지막 값만 보낸다
     * (가구가 바뀌었으면 버림). 끝내 실패하면 서버가 확인한 값으로 되돌리고 `평가를 저장하지 못했어요`,
     * 별로예요를 최종 저장하면 `다음 추천부터 덜 보여 드릴게요`. 오프라인·위치를 모르는 메뉴면 보내지 않고 `false`.
     */
    fun rateMenu(ref: CookedMenuRef, current: MenuRating?, tapped: MenuRating, expectedTitle: String? = null): Boolean {
        if (!MenuFeedbackPolicy.isEnabled(ref)) return false
        if (offlineBlocked()) return false
        // Phase 272: 화면에서 본 메뉴 제목(알림의 `좋아요`는 알림을 만들 때의 제목)을 함께 보낸다
        val title = expectedTitle ?: heldMenuTitle(ref)
        val rating = MenuFeedbackPolicy.next(current, tapped)
        val first = menuFeedbackQueue.tap(ref, rating)
        _menuFeedback.value = menuFeedbackQueue.snapshot()
        if (first == null) return true
        viewModelScope.launch {
            val hhId = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
            var sending: MenuRating? = first.rating
            while (true) {
                val key = IdempotencyKeys.newKey()
                val result = if (hhId == null) {
                    Result.failure(IllegalStateException("no household"))
                } else {
                    runCatchingCancellable {
                        repository.setMenuFeedback(hhId, ref.recommendationId, ref.menuIndex, sending, key, title)
                    }
                }
                // Phase 272: 그 자리가 다른 요리로 바뀌었다 — 화면 값을 버리고(되돌리기·다시 보내기 없음) 목록을 새로 받는다
                val changedError = result.exceptionOrNull()?.takeIf { MenuChanged.isMenuChanged(errorCodeOf(it)) }
                if (changedError != null) {
                    menuFeedbackQueue.forget(ref)
                    _menuFeedback.value = menuFeedbackQueue.snapshot()
                    if (hhId != null && isCurrentHousehold(hhId)) onMenuChanged(ref, changedError)
                    break
                }
                val sameHousehold = hhId != null &&
                    runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull() == hhId
                val step = result.fold(
                    onSuccess = { saved -> menuFeedbackQueue.succeeded(ref, saved, sameHousehold) },
                    onFailure = { err ->
                        runCatching { Log.w(TAG_PHASE149, "menu feedback failed: ${err.javaClass.simpleName} ${(err as? HttpException)?.code()}") }
                        menuFeedbackQueue.failed(ref, sameHousehold)
                    },
                )
                _menuFeedback.value = menuFeedbackQueue.snapshot()
                when (step) {
                    is FeedbackSendQueue.Step.Send -> sending = step.rating
                    is FeedbackSendQueue.Step.Settled -> {
                        step.message?.let { text ->
                            // Phase 269: `별로예요`를 저장했으면 알림에 `다시 추천받기`를 붙인다
                            if (text == MenuFeedbackPolicy.DISLIKE_MESSAGE) {
                                // Phase 272: 남은 횟수를 알면 함께 알린다(그 자리가 바뀌면 알림을 지운다)
                                _menuFollowUpPrompt.value = MenuFollowUpPrompt.afterDislike(
                                    ++menuFollowUpSeq,
                                    ref = ref,
                                    remainingToday = _aiMenuStatus.value?.takeIf { it.dailyLimit > 0 }?.remainingToday,
                                )
                            } else {
                                _message.value = text
                            }
                        }
                        break
                    }
                }
            }
        }
        return true
    }

    // Phase 270: `이 메뉴 말고 다른 요리로` — 바꾸는 중인 카드, 더 바꿀 수 없는 추천·카드
    private val _menuReplaceState = MutableStateFlow(MenuReplaceState())
    val menuReplaceState: StateFlow<MenuReplaceState> = _menuReplaceState.asStateFlow()

    /**
     * Phase 270: 펼친 카드의 `이 메뉴 말고 다른 요리로`. 서버가 요리 목록에서 그 자리만 바꿔 준다(AI·하루 횟수와 무관).
     * 같은 카드를 바꾸는 중이면 무시(`false`). 성공하면 `다른 요리로 바꿨어요: 제목`.
     * `MENU_REPLACE_CONFLICT` 는 잠깐 쉬고 한 번만 다시 보내고, 더 바꿀 수 없다는 오류면 그 카드(추천) 버튼을 끈다.
     *
     * Phase 272:
     * - 서버는 바꾼 메뉴를 `별로예요`로 기록하지 않는다(평가는 건드리지 않음).
     * - 화면에서 본 제목을 `expected_title` 로 보내고, `MENU_CHANGED` 면 목록을 새로 받는다.
     * - 성공하면 그 추천을 응답 전체로 바꾼다(다른 사람이 바꾼 다른 자리도 반영). 제목이 달라진 자리의 화면 평가 값·알림은 버린다.
     * - 응답을 받지 못했거나(시간 초과·연결 끊김) `5xx` 면 서버에는 반영됐을 수 있어 안내 뒤 목록을 새로 받는다(버튼은 그대로 켜 둠).
     * - 중복 방지 키는 추천·자리·본 제목이 같으면 다시 눌러도 같은 키([withSubmissionKey]) — 응답을 잃은 뒤 다시 눌러도 한 번만 바뀐다.
     *   서버가 분명히 거절한 `4xx` 뒤에는 키를 버린다(서버도 실패한 키를 지운다). 그래서 겹침(`409`) 뒤 자동으로 다시 보낼 때는 새 키다.
     */
    fun replaceMenu(ref: CookedMenuRef, expectedTitle: String? = null): Boolean {
        if (!MenuReplace.isSupported(ref)) return false
        if (_menuReplaceState.value.start(ref) == null) return false
        if (offlineBlocked()) return false
        _menuReplaceState.update { it.start(ref) ?: it }
        val title = expectedTitle ?: heldMenuTitle(ref)
        val scope = SubmissionScopes.menuReplace(ref.recommendationId, ref.menuIndex)
        viewModelScope.launch {
            val hhId = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
            var attempt = 1
            var result: Result<MenuRecommendation>
            while (true) {
                result = if (hhId == null) {
                    Result.failure(IllegalStateException("no household"))
                } else {
                    runCatchingCancellable {
                        withSubmissionKey(hhId, scope, listOf(ref.recommendationId, ref.menuIndex, title)) { key ->
                            repository.replaceMenu(hhId, ref.recommendationId, ref.menuIndex, key, title)
                        }
                    }
                }
                val failure = result.exceptionOrNull() ?: break
                // 분명한 거절(`4xx`, `408` 제외)이면 키를 버린다 — 다음 시도(자동 재시도 포함)는 새 키
                if (MenuReplaceRecovery.isDefinitiveFailure((failure as? HttpException)?.code())) submissionKeys.drop(scope)
                if (!MenuReplace.shouldRetry(errorCodeOf(failure), attempt)) break
                attempt += 1
                delay(MenuReplace.CONFLICT_RETRY_DELAY_MS)
            }
            val sameHousehold = hhId != null && isCurrentHousehold(hhId)
            result.fold(
                onSuccess = { response ->
                    _menuReplaceState.update { it.succeeded(ref) }
                    if (sameHousehold) {
                        // 예전 메뉴의 평가 표시·알림이 새 카드에 남지 않게 버린다(제목이 달라진 다른 자리도)
                        val changed = MenuReplace.changedSlots(_menuRecommendations.value, response)
                            .map { CookedMenuRef(response.id, it) } + ref
                        changed.distinct().forEach { dropLocalMenuSlotState(it) }
                        // 먼저 시작한 목록 요청의 응답이 이 결과를 덮어쓰지 않게 표시한다
                        menuListFreshness.markReplaced(response.id)
                        _menuRecommendations.update { MenuReplace.swapSlot(it, response) }
                        response.menus.getOrNull(ref.menuIndex)?.let { _message.value = MenuReplace.successMessage(it.title) }
                    }
                },
                onFailure = { err ->
                    val code = errorCodeOf(err)
                    val httpCode = (err as? HttpException)?.code()
                    runCatching { Log.w(TAG_PHASE149, "menu replace failed: ${err.javaClass.simpleName} $httpCode $code") }
                    _menuReplaceState.update { it.failed(ref, code) }
                    if (sameHousehold) {
                        if (MenuChanged.isMenuChanged(code)) {
                            onMenuChanged(ref, err)
                        } else {
                            _message.value = readableError(err, MenuReplace.fallbackMessage(code))
                            if (MenuReplaceRecovery.shouldRefreshAfterFailure(httpCode, code)) refreshMenuRecommendations()
                        }
                    }
                },
            )
        }
        return true
    }

    // Phase 270: `냉장고 재료로 만들 수 있는 요리` — 후보·고른 것·만드는 중
    private val _catalogPickState = MutableStateFlow(CatalogPickState())
    val catalogPickState: StateFlow<CatalogPickState> = _catalogPickState.asStateFlow()
    private var catalogLoadSeq = 0L

    /**
     * Phase 272: 요리 후보로 방금 만든 추천 — 화면이 그 결과를 고르고 내려가게 하는 신호. AI 추천 완료 신호
     * ([latestCompletedMenuRecommendationId])와 달리 `이번만 뺄 재료`를 비우지 않는다.
     */
    private val _catalogCreatedMenuRecommendationId = MutableStateFlow<Long?>(null)
    val catalogCreatedMenuRecommendationId: StateFlow<Long?> = _catalogCreatedMenuRecommendationId.asStateFlow()

    fun consumeCatalogCreatedMenuRecommendation() {
        _catalogCreatedMenuRecommendationId.value = null
    }

    /**
     * Phase 270: 요리 후보를 (다시) 받는다. 조건은 조건 창의 `냉장고 재료만`·최대 조리 시간.
     * 늦게 온 예전 응답은 버리고(마지막 요청만 반영), 새 후보에 없는 선택은 지운다.
     */
    fun loadMenuCandidates(fridgeOnly: Boolean, maxCookMinutes: Int?) {
        val conditions = CatalogPickConditions(fridgeOnly, maxCookMinutes)
        val seq = ++catalogLoadSeq
        _catalogPickState.update { it.copy(isLoading = true, loadError = null) }
        viewModelScope.launch {
            val hhId = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
            val result = if (hhId == null) {
                Result.failure(IllegalStateException("no household"))
            } else {
                runCatchingCancellable { repository.getMenuCandidates(hhId, fridgeOnly, maxCookMinutes) }
            }
            if (seq != catalogLoadSeq || (hhId != null && !isCurrentHousehold(hhId))) return@launch
            result.fold(
                onSuccess = { list ->
                    _catalogPickState.update {
                        it.copy(
                            candidates = list,
                            conditions = conditions,
                            isLoading = false,
                            loadError = null,
                            selected = CatalogPick.prune(it.selected, list),
                            limitHint = false,
                        )
                    }
                },
                onFailure = { err ->
                    _catalogPickState.update {
                        it.copy(isLoading = false, loadError = readableError(err, CatalogPick.LOAD_FAILED))
                    }
                },
            )
        }
    }

    /** Phase 270: 후보 칩을 눌렀다 — 최대 3개, 네 번째는 넣지 않고 `3개까지 고를 수 있어요`. */
    fun toggleMenuCandidate(title: String) {
        _catalogPickState.update { state ->
            // Phase 272: 오늘 횟수를 다 썼으면 고를 수 없다
            if (!CatalogPick.chipsEnabled(state) || state.candidates?.any { it.title == title } != true) return@update state
            val toggled = CatalogPick.toggle(state.selected, title)
            state.copy(selected = toggled.selected, limitHint = toggled.limitHit, inlineMessage = null)
        }
    }

    /**
     * Phase 270: 고른 후보로 메뉴를 만든다(AI·하루 횟수와 무관 — AI 상태는 다시 받지 않는다). 조건은 후보를 받을 때 쓴 값.
     * 성공하면 AI 추천이 끝났을 때처럼 목록 맨 앞에 넣고 화면이 그 결과로 내려가게 알린다.
     * `422`(검증 오류가 `titles` — 후보가 바뀜)면 후보를 새로 받고 구역 안에 알리고, 하루 횟수(`429`)면 오늘은 버튼을 끈다.
     */
    fun createMenuFromCandidates(): Boolean {
        val state = _catalogPickState.value
        val conditions = state.conditions ?: return false
        if (!CatalogPick.canCreate(state, _isGeneratingMenu.value)) return false
        if (offlineBlocked()) return false
        val titles = state.selected
        _catalogPickState.update { it.copy(isCreating = true, inlineMessage = null, limitHint = false) }
        viewModelScope.launch {
            val hhId = runCatchingCancellable { tokenStorage.getCurrentHouseholdId() }.getOrNull()
            val result = if (hhId == null) {
                Result.failure(IllegalStateException("no household"))
            } else {
                runCatchingCancellable {
                    // Phase 272: 고른 요리·조건이 같으면 다시 눌러도 같은 중복 방지 키를 쓴다([withSubmissionKey]) —
                    // 응답을 받지 못한 뒤(시간 초과·연결 끊김) 다시 눌러도 추천이 두 번 만들어지지 않는다.
                    // 성공하거나 서버가 분명히 거절하면(`4xx`, `408` 제외) 키를 버려 다음에는 새 키를 쓴다.
                    val input = listOf(titles, conditions.fridgeOnly, conditions.maxCookMinutes)
                    try {
                        withSubmissionKey(hhId, SubmissionScopes.MENU_FROM_CATALOG, input) { key ->
                            repository.createMenuFromCatalog(hhId, titles, conditions.fridgeOnly, conditions.maxCookMinutes, key)
                        }
                    } catch (e: HttpException) {
                        if (MenuReplaceRecovery.isDefinitiveFailure(e.code())) submissionKeys.drop(SubmissionScopes.MENU_FROM_CATALOG)
                        throw e
                    }.also { check(it.status == "SUCCEEDED" && it.menus.isNotEmpty()) { "empty catalog result" } }
                }
            }
            if (hhId == null || !isCurrentHousehold(hhId)) {
                _catalogPickState.update { it.copy(isCreating = false) }
                return@launch
            }
            result.fold(
                onSuccess = { created ->
                    menuListFreshness.markCompleted(created.id)
                    _menuRecommendations.update { held -> listOf(created) + held.filterNot { it.id == created.id } }
                    // Phase 272: AI 추천 완료 신호가 아니라 따로 알린다(`이번만 뺄 재료`를 비우지 않게)
                    _catalogCreatedMenuRecommendationId.value = created.id
                    _catalogPickState.update { it.copy(isCreating = false, selected = emptyList(), inlineMessage = null) }
                    _message.value = CatalogPick.SUCCESS_MESSAGE
                },
                onFailure = { err ->
                    val code = errorCodeOf(err)
                    runCatching { Log.w(TAG_PHASE149, "catalog menu failed: ${err.javaClass.simpleName} ${(err as? HttpException)?.code()} $code") }
                    // Phase 272: `422` 는 검증 오류가 `titles` 를 가리킬 때만 후보 문제로 본다
                    val titlesInvalid = (err as? HttpException)
                        ?.let { repository.validationErrorMentions(it, CatalogPick.TITLES_FIELD) } == true
                    when (CatalogPick.createFailure((err as? HttpException)?.code(), code, titlesInvalid)) {
                        CatalogPick.CreateFailure.DailyCap -> _catalogPickState.update {
                            it.copy(
                                isCreating = false,
                                dailyCapReached = true,
                                inlineMessage = readableError(err, CatalogPick.DAILY_CAP_MESSAGE),
                            )
                        }
                        CatalogPick.CreateFailure.RefreshCandidates -> {
                            _catalogPickState.update {
                                it.copy(isCreating = false, inlineMessage = CatalogPick.UNKNOWN_TITLE_MESSAGE)
                            }
                            loadMenuCandidates(conditions.fridgeOnly, conditions.maxCookMinutes)
                        }
                        CatalogPick.CreateFailure.Other -> {
                            _catalogPickState.update { it.copy(isCreating = false) }
                            _message.value = readableError(err, CatalogPick.CREATE_FAILED)
                        }
                    }
                },
            )
        }
        return true
    }

    /**
     * Phase 153: `재료 처리 없이 기록만` — 재료는 건드리지 않고 `요리했어요` 기록만 서버에 남긴다(Phase 149 와 같은 중복 방지 키·
     * 가구 고정). 시작했으면 `true`(화면은 그때만 시트를 닫음). 성공(`already_recorded` 포함)하면 `요리 기록을 남겼어요`,
     * 실패하면 `기록하지 못했어요` + `다시 시도`(한 번, 같은 키·같은 가구).
     */
    fun recordCookedOnly(ref: CookedMenuRef, expectedTitle: String? = null): Boolean {
        if (!CookedRecordOnly.isEnabled(ref, isApplying = false)) return false
        // Phase 272: 화면에서 본 메뉴 제목을 함께 보낸다
        return recordCookedOnlyWith(
            CookedMenuRecordRequest.create(ref, expectedTitle = expectedTitle ?: heldMenuTitle(ref)),
            pinnedHouseholdId = null,
            isRetry = false,
        )
    }

    private fun recordCookedOnlyWith(request: CookedMenuRecordRequest, pinnedHouseholdId: Long?, isRetry: Boolean): Boolean {
        if (offlineBlocked()) return false
        if (!cookedUsageFlag.tryStart()) {
            _message.value = CookedUsageRetryPolicy.BUSY_MESSAGE
            return false
        }
        viewModelScope.launch {
            try {
                val hhId = pinCookedHousehold(pinnedHouseholdId) ?: return@launch
                val result = runCatchingCancellable { sendCookedRecord(hhId, request) }
                if (result.isSuccess) {
                    // Phase 269: `요리 기록을 남겼어요. 맛은 어땠나요?` + `좋아요`
                    showCookedMessage(
                        ref = request.ref,
                        plainMessage = CookedRecordOnly.SUCCESS_MESSAGE,
                        askMessage = MenuFollowUpPrompt.COOKED_MESSAGE,
                        title = request.expectedTitle,
                    )
                    return@launch
                }
                val err = result.exceptionOrNull()
                // Phase 272: 그 자리가 다른 요리로 바뀌었으면 `다시 시도` 없이 알리고 목록을 새로 받는다
                if (err != null && MenuChanged.isMenuChanged(errorCodeOf(err))) {
                    if (isCurrentHousehold(hhId)) onMenuChanged(request.ref, err)
                    return@launch
                }
                val code = (err as? HttpException)?.code()
                runCatching { Log.w(TAG_PHASE149, "menu cooked record-only failed: ${err?.javaClass?.simpleName} $code") }
                if (CookedRecordOnly.offerRetry(isRetry, code)) {
                    _retryPrompt.value = RetryPrompt(++retryPromptSeq, CookedRecordOnly.FAILED_MESSAGE) {
                        recordCookedOnlyWith(request, pinnedHouseholdId = hhId, isRetry = true)
                    }
                } else {
                    _message.value = CookedRecordOnly.FAILED_MESSAGE
                }
            } finally {
                cookedUsageFlag.finish()
            }
        }
        return true
    }

    private suspend fun applyCookedUsageNow(
        hhId: Long,
        actions: List<CookedUsageAction>,
        isRetry: Boolean,
        record: CookedMenuRecordRequest? = null,
    ): CookedUsageOutcome? {
        if (CookedUsageRetryPolicy.mustSyncFirst(isRetry, cookedUsageUnsynced)) {
            // Phase 147: 기기 수량이 서버와 같다고 확인되기 전에는 차이를 계산하지 않는다
            val synced = runCatchingCancellable { repository.syncItems(hhId) }.isSuccess
            if (!synced) {
                cookedUsageUnsynced = true
                _retryPrompt.value = RetryPrompt(++retryPromptSeq, CookedUsageRetryPolicy.SYNC_FAILED_MESSAGE) {
                    // Phase 149: 아직 보내지 못한 `요리했어요` 기록은 같은 키로 이어서 보낸다
                    // Phase 153: 같은 가구로만 다시 시도한다(가구가 바뀌었으면 보내지 않음)
                    applyCookedUsageWithRecord(actions, onResult = {}, isRetry = true, record = record, pinnedHouseholdId = hhId)
                }
                return null
            }
            cookedUsageUnsynced = false
        }
        val failed = mutableListOf<CookedUsageAction>()
        var connectionLost = false
        for (action in actions) {
            val ok = runCatchingCancellable {
                // 같은 품목의 수량 −/+ 와 겹치지 않게 차례로 처리한다(Phase 79)
                quantityAdjustRunner.run(action.itemId) {
                    // 그사이 끝난 품목(다른 가족이 정리했거나 앞선 시도가 저장됨)은 할 일이 없다
                    val current = repository.currentItemQuantity(hhId, action.itemId)
                    if (current != null) {
                        when (action) {
                            is CookedUsageAction.Finish -> {
                                // Phase 228: 요청 하나마다 새 중복 방지 키(다시 시도는 최신 수량으로 새로 계산한 새 요청)
                                repository.consumeItem(
                                    householdId = hhId,
                                    itemId = action.itemId,
                                    idempotencyKey = ConsumeActionKeys.newActionKey(),
                                )
                            }
                            is CookedUsageAction.Remain -> {
                                val delta = action.deltaFrom(current)
                                if (delta != null) repository.updateQuantity(hhId, action.itemId, delta)
                            }
                        }
                    }
                    Unit
                }
            }.onFailure { err ->
                if (ConnectivityRetry.isRetryable(err)) connectionLost = true
            }.isSuccess
            if (!ok) failed += action
        }
        // 응답만 못 받았을 수 있으니(시간 초과·끊김) 목록을 다시 받아 다시 시도 때 최신 수량으로 계산한다
        val syncSucceeded = connectionLost && runCatchingCancellable { repository.syncItems(hhId) }.isSuccess
        cookedUsageUnsynced = CookedUsageRetryPolicy.unsyncedAfter(connectionLost, syncSucceeded)
        if (failed.size < actions.size) {
            refreshActivitiesQuietly(hhId)
            refreshMonthlyStatsQuietly(hhId)
        }
        return CookedUsageOutcome(total = actions.size, failed = failed)
    }

    /**
     * Phase 72: 서버는 받은 재료를 그대로 추가하므로 진행 중에 다시 누르면 같은 재료가 두 번 들어간다.
     * 진행 중에는 무시하고([isAddingMissing] 로 버튼 비활성), 성공하면 [onAdded] 로 화면의 선택을 비운다.
     */
    fun addMissingIngredientsToShopping(
        recommendationId: Long,
        menuTitle: String,
        selectedIngredients: List<MissingIngredient>,
        onAdded: () -> Unit = {},
    ) {
        if (selectedIngredients.isEmpty()) return
        if (!addMissingFlag.tryStart()) return
        viewModelScope.launch {
            try {
                addMissingIngredients(recommendationId, menuTitle, selectedIngredients, onAdded)
            } finally {
                addMissingFlag.finish()
            }
        }
    }

    private suspend fun addMissingIngredients(
        recommendationId: Long,
        menuTitle: String,
        selectedIngredients: List<MissingIngredient>,
        onAdded: () -> Unit,
    ) {
        val hhId = tokenStorage.getCurrentHouseholdId() ?: return
        runCatchingCancellable {
            val entries = selectedIngredients.map { ing ->
                MissingIngredientShoppingEntryDto(
                    name = ing.name,
                    category = ing.category,
                    quantity = 1.0,
                    unit = "개",
                    // Phase 143: 어느 메뉴용인지·필요량 `된장찌개용 · 200g`
                    memo = MissingShoppingMemo.build(menuTitle, ing),
                )
            }
            val result = repository.addMissingIngredientsToShopping(
                householdId = hhId,
                recommendationId = recommendationId,
                items = entries,
            )
            refreshAfterChange(hhId, shopping = true)
            // Phase 143: 알림에 `장보기 보기`(장보기 탭으로 이동)를 붙인다
            _shoppingShortcutPrompt.value = ShoppingShortcutPrompt(
                ++shoppingShortcutSeq,
                MissingShoppingMessage.format(result.addedCount, result.skippedNames),
            )
            if (isCurrentHousehold(hhId)) onAdded()
        }.onFailure { _message.value = readableError(it, "장보기 목록 추가 실패") }
    }

    /** Phase 55: 로그아웃하면 사라질, 보내지 못한 장보기 체크 건수 (null 이면 확인 대화상자 없음) */
    private val _logoutUnsentPurchaseCount = MutableStateFlow<Int?>(null)
    val logoutUnsentPurchaseCount: StateFlow<Int?> = _logoutUnsentPurchaseCount.asStateFlow()

    /** 로그아웃 전 대기 체크를 보내는 중인지 (화면에 진행 표시, 중복 실행 방지) */
    private val _isLoggingOut = MutableStateFlow(false)
    val isLoggingOut: StateFlow<Boolean> = _isLoggingOut.asStateFlow()

    /**
     * 로그아웃. Phase 55: 지우기 전에 보내지 못한 장보기 체크를 먼저 보내 보고,
     * 남은 체크가 있으면 바로 지우지 않고 [logoutUnsentPurchaseCount] 로 확인을 받는다.
     */
    fun logout() {
        // 대기 체크 전송(가구당 최대 5초) 중에는 버튼을 다시 눌러도 한 번만 진행한다
        if (_isLoggingOut.value) return
        _isLoggingOut.value = true
        viewModelScope.launch {
            try {
                val unsent = runCatchingCancellable { repository.flushPendingShoppingPurchasesBeforeLogout() }
                    .getOrElse { runCatchingCancellable { repository.countPendingShoppingPurchases() }.getOrDefault(0) }
                when (val decision = LogoutPendingDecision.decide(unsent)) {
                    LogoutPendingDecision.Proceed -> clearSession()
                    is LogoutPendingDecision.ConfirmDiscard -> _logoutUnsentPurchaseCount.value = decision.unsentCount
                }
            } finally {
                _isLoggingOut.value = false
            }
        }
    }

    /** Phase 55: 보내지 못한 체크가 사라져도 로그아웃 */
    fun confirmLogoutDiscardingPending() = viewModelScope.launch {
        _logoutUnsentPurchaseCount.value = null
        clearSession()
    }

    /** Phase 55: 로그아웃 취소 (체크는 남아 다음 동기화 때 전송) */
    fun cancelLogoutWithPending() {
        _logoutUnsentPurchaseCount.value = null
    }

    /**
     * 로그아웃·세션 만료 공통 정리: 진행 중 작업 취소, 토큰·Room 캐시 삭제, 알림 예약 취소·마지막 알림 날짜 삭제, 화면 상태 초기화.
     * Phase 64: 세션 만료([preservePendingPurchases])면 보내지 못한 장보기 체크를 보관한 뒤 지운다.
     */
    private suspend fun clearSession(preservePendingPurchases: Boolean = false) {
        refreshJob?.cancel()
        refreshJob = null
        secondaryRefreshJob?.cancel()
        secondaryRefreshJob = null
        activeRefreshHouseholdId = null
        menuPollingJob?.cancel()
        menuPollingJob = null
        pendingCheckRetryJob?.cancel()
        pendingCheckRetryJob = null
        lastForegroundRefreshMs = null
        foregroundRefreshOwed = false
        // Phase 100: 저장소(Room)를 비우기 전에 알림 작업부터 취소한다(그 사이 끝난 동기화가 이전 품목을 다시 쓰지 않게).
        // 취소 실패로 로그아웃이 막히지 않게 하고, 작업은 토큰이 없으면 스스로도 예약을 취소한다.
        runCatchingCancellable { ExpiryCheckWorker.cancel(appContext, notificationPreferences) }
        // Phase 100: 알림창에 남은 이전 가구 품목 알림을 지운다
        runCatching { NotificationHelper.cancelExpirySummary(appContext) }
        // Phase 259: 기기에 남는 개인 자료도 지운다 — 사진 임시 폴더(챗봇에 보낸 사본·촬영 임시 파일·수정 시트 사진)는
        // 로그아웃·세션 만료 모두, 가구별 추천 조건(직접 적은 `스타일` 글)은 직접 로그아웃할 때만.
        // Phase 265: 세션 만료는 쓰는 도중에도 일어난다 — 방금(2분 안) 바뀐 사진 파일은 찍거나 보내는 중일 수 있어 남긴다(직접 로그아웃은 모두 지움).
        // 서버 토큰 폐기(최대 4초)를 기다리는 사이 화면이 닫혀도 끝까지 하도록 그 앞에서, 취소되지 않게 IO 에서 한다.
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { LogoutLeftovers.clearPhotoCaches(appContext.cacheDir, keepRecent = preservePendingPurchases) }
            if (!preservePendingPurchases) runCatching { aiMenuPreferences.clearAllMenuConditions() }
        }
        if (preservePendingPurchases) repository.clearAfterSessionExpired() else repository.logout()
        // Phase 259: 토큰을 지우는 사이 화면이 늦게 저장한 조건(스타일 입력 뒤 잠깐 기다렸다 저장)·방금 만든 사본까지 한 번 더 지운다
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching { LogoutLeftovers.clearPhotoCaches(appContext.cacheDir, keepRecent = preservePendingPurchases) }
            if (!preservePendingPurchases) runCatching { aiMenuPreferences.clearAllMenuConditions() }
        }
        _logoutUnsentPurchaseCount.value = null
        // Phase 75: 같은 기기에서 다른 사용자가 같은 날 로그인해도 알림을 받도록 마지막 알림 날짜를 지운다
        notificationPreferences.clearLastNotifiedDate()
        addItemDraft.reset()
        addItemDraft.keepAdding = false
        _isRefreshing.value = false
        _isShoppingRefreshing.value = false
        _syncError.value = null
        _households.value = emptyList()
        _memberCount.value = null
        clearMonthlyStats()
        _readdPromptItem.value = null
        _activities.value = emptyList()
        clearPhase208State()
        _menuRecommendations.value = emptyList()
        _menuReplaceState.value = MenuReplaceState() // Phase 270
        // Phase 272: 다른 가구의 메뉴를 가리키는 알림·표시가 남지 않게 비운다
        _menuFollowUpPrompt.value = null
        _catalogCreatedMenuRecommendationId.value = null
        catalogLoadSeq += 1
        _catalogPickState.value = CatalogPickState()
        _aiMenuStatus.value = null
        _lastMenuError.value = null
        _menuGenerationStartedAtMs.value = null
        _latestCompletedMenuRecommendationId.value = null
        _aiUsage.value = null
        _freeQuotaNotice.value = null
        _inviteCode.value = null
        _isGeneratingMenu.value = false
        _menuGenerationStage.value = null
        _featureRequests.value = emptyList()
        // Phase 84: 저장된 목록 보기·가구 다시 확인·진행 중 추천 기억도 지운다(다른 계정에 이어지지 않게)
        _offlineEntry.value = false
        _householdRecheck.value = HouseholdRecheckState.Idle
        pendingMenuRecommendation.clearAll()
        cookedUsageUnsynced = false
        // Phase 149: 못 먹는 재료도 지운다(다른 계정에 이어지지 않게)
        avoidLoadJob?.cancel()
        _avoidIngredients.value = AvoidIngredientsState()
        // Phase 156: 구성원 목록·비밀번호 입력도 지운다
        membersLoadJob?.cancel()
        _householdMembers.value = HouseholdMembersState()
        _passwordChange.value = PasswordChangeState()
        // Phase 144: 등록 기록도 지운다(다른 계정에 칩·지난번 장소가 이어지지 않게)
        runCatchingCancellable { withContext(Dispatchers.IO) { registrationHistory.clearAll() } }
        // Phase 94: 설정 저장소의 진행 중 추천 기억·늦은 목록 비교 기록도 지운다
        runCatchingCancellable { aiMenuPreferences.clearPendingRecommendation() }
        menuListFreshness.reset()
        // Phase 120: 사진 메모리 캐시·실패 주소 기억과 사진 HTTP 디스크 캐시를 비운다(다른 계정에 남지 않게)
        RemoteImageCache.clear()
        runCatchingCancellable { withContext(Dispatchers.IO) { mediaHttpCache.evictAll() } }
    }
}

private const val TAG_PHASE149 = "Phase149"
