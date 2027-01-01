package com.fridge.manager.ui.screens

import com.fridge.manager.ui.main.AiDataNotice
import com.fridge.manager.ui.main.MenuServingsOptions
// Phase 226: 이번만 뺄 재료
import com.fridge.manager.ui.main.ExcludeOnceIngredients
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.Close
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AssistChip
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.widthIn
import com.fridge.manager.ui.main.LikedMenuEntry
import com.fridge.manager.ui.main.LikedMenus
import com.fridge.manager.ui.main.MenuShareText
import androidx.compose.material.icons.outlined.Share
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AddShoppingCart
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.RestaurantMenu
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.style.TextAlign
import com.fridge.manager.ui.main.MenuCatalogFallback
import com.fridge.manager.ui.main.CatalogMenuMark
import com.fridge.manager.ui.main.MenuHeaderChip
import com.fridge.manager.ui.main.ExcludeOnceInlineError
import com.fridge.manager.ui.main.CatalogPick
import com.fridge.manager.ui.main.CatalogPickState
import com.fridge.manager.ui.main.MenuReplace
import com.fridge.manager.ui.main.MenuReplaceState
import com.fridge.manager.ui.main.MissingSelection
import com.fridge.manager.ui.main.RegenerateFromSnackbar
import com.fridge.manager.ui.main.MenuMainButtonLabel
import com.fridge.manager.ui.main.MenuResultScroll
import com.fridge.manager.ui.main.MenuResultScrollPending
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import com.fridge.manager.ui.main.ExternalLinkOpen
import com.fridge.manager.ui.main.NoFreeAiNotice
import com.fridge.manager.ui.main.Phase115LinkPolicy
import com.fridge.manager.ui.main.Phase115MenuFailure
import com.fridge.manager.ui.main.NoFreeAiReset
import com.fridge.manager.ui.main.TodayMenuHouseholdInputs
import com.fridge.manager.ui.main.AvailableIngredientOrder
import com.fridge.manager.ui.main.ExpiringStrip
import com.fridge.manager.ui.main.MenuConditionDefaults
import com.fridge.manager.ui.main.MenuStyleChips
import com.fridge.manager.ui.main.MenuStyleStorage
import com.fridge.manager.ui.main.MenuGenerateGate
import com.fridge.manager.ui.main.AvoidIngredientsConditionLine
import com.fridge.manager.ui.main.CookedMenuIndex
import com.fridge.manager.ui.main.CookedMenuRef
import com.fridge.manager.ui.main.MenuFeedbackPolicy
import com.fridge.manager.ui.main.MenuRatingOverride
import com.fridge.manager.domain.model.MenuRating
import com.fridge.manager.ui.main.CookedRecordOnly
import com.fridge.manager.ui.main.MenuCookTimeLabel
import com.fridge.manager.ui.main.MenuReasonText
import com.fridge.manager.ui.main.ReasonInventoryItem
import com.fridge.manager.ui.main.RecommendationMetaLine
import com.fridge.manager.ui.main.SavedMenuConditions
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.core.network.toSafeExternalHttpsUrl
import com.fridge.manager.domain.menu.AiProviderPreference
import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.menu.TodayMenuLogic
import com.fridge.manager.domain.model.AiUsageOverview
import com.fridge.manager.domain.model.FreeQuotaExhaustedNotice
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.model.MissingIngredient
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.ui.components.DiagnosticErrorBannerCard
import com.fridge.manager.ui.components.FreshSheetDragHandle
import com.fridge.manager.ui.main.CookedMenuUsage
import com.fridge.manager.ui.main.InsufficientIngredientLabel
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.MenuDishTypeLabel
import com.fridge.manager.ui.main.CookedUsageAction
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

/** AI 메뉴 추천 기능 임시 비활성화 플래그 (운영상 일시 중단 시 true로 변경, Phase 23 재오픈) */
private const val AI_MENU_TEMPORARILY_DISABLED = false

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TodayMenuScreen(
    household: HouseholdInfo?,
    activeItemCount: Int,
    recommendations: List<MenuRecommendation>,
    isGenerating: Boolean,
    aiMenuStatus: AiMenuStatus? = null,
    menuGenerationStage: String? = null,
    lastMenuError: DiagnosticEvent? = null,
    activeItems: List<FoodItem> = emptyList(),
    categories: List<HouseholdCategory> = emptyList(),
    menuGenerationStartedAtMs: Long? = null,
    latestCompletedRecommendationId: Long? = null,
    aiUsage: AiUsageOverview? = null,
    isAiUsageLoading: Boolean = false,
    freeQuotaNotice: FreeQuotaExhaustedNotice? = null,
    providerPreference: AiProviderPreference = AiProviderPreference.AUTO,
    onProviderPreferenceChange: (AiProviderPreference) -> Unit = {},
    onRefreshAiUsage: () -> Unit = {},
    onDismissFreeQuotaNotice: () -> Unit = {},
    onRefresh: () -> Unit = {},
    onDismissError: () -> Unit = {},
    onCopiedMessage: (String) -> Unit = {},
    onGenerate: (
        servings: Int,
        maxCookMinutes: Int?,
        stylePreference: String?,
        prioritizeExpiring: Boolean,
        // Phase 259: 위치(위도·경도)는 더 이상 읽지도 보내지도 않는다
        // Phase 261: 동네 인자도 없앴다(동네 기능 삭제)
        selectedItemIds: List<Long>,
        fridgeOnly: Boolean,
        providerPreference: AiProviderPreference?,
        // Phase 226: 이번 추천에만 뺄 재료(없으면 빈 목록)
        excludeIngredients: List<String>,
    ) -> Unit,
    // Phase 72: 성공하면 세 번째 인자(onAdded)를 불러 선택을 비운다
    // Phase 143: 두 번째 인자는 메뉴 이름(장보기 메모 `된장찌개용 · 200g` — Phase 263: 가격·구매처는 넣지 않는다)
    onAddMissingToShopping: (Long, String, List<MissingIngredient>, () -> Unit) -> Unit,
    isAddingMissing: Boolean = false,
    // Phase 84: 방금 완료된 추천으로 한 번 전환한 뒤 알린다(탭에 다시 들어와도 고른 추천을 바꾸지 않게)
    onLatestCompletedConsumed: () -> Unit = {},
    // Phase 84: 고른 추천 칩을 탭 밖(가구별)에서 기억해 탭에 다시 들어와도 유지한다
    initialSelectedRecommendationId: Long? = null,
    onSelectedRecommendationChange: (Long?) -> Unit = {},
    // Phase 84: 확인이 끊긴 진행 중 추천이 있으면 한도에 닿아도 `다시 시도`로 이어서 확인할 수 있다
    hasPendingRecommendation: Boolean = false,
    // Phase 143: 가구별로 저장한 추천 조건(인원수·조리 시간·임박 우선·냉장고 재료만)과 저장 콜백
    savedConditions: SavedMenuConditions? = null,
    onSaveConditions: (Long, MenuConditionDefaults) -> Unit = { _, _ -> },
    // Phase 143: 냉장고가 비었을 때 `식재료 등록하러 가기`
    onGoToAddItem: () -> Unit = {},
    // Phase 144: `이 메뉴로 요리했어요` — 체크한 재료를 한 번에 사용 처리(진행 중이면 버튼을 막음)
    // Phase 147: 시작했으면 `true`(그때만 시트를 닫음). 오프라인·처리 중이면 `false`(안내만, 시트 유지)
    // Phase 149: 첫 인자는 서버에 `요리했어요`로 기록할 추천·메뉴(서버 `menus` 위치)
    onApplyCookedUsage: (CookedMenuRef, List<CookedUsageAction>) -> Boolean = { _, _ -> false },
    isApplyingCookedUsage: Boolean = false,
    onRecordCookedOnly: (CookedMenuRef) -> Boolean = { false },
    // Phase 164: 메뉴 평가 — 화면에서 바꾼 값(없으면 서버 `feedback`)과 탭 콜백(현재 값, 누른 버튼)
    menuFeedback: Map<CookedMenuRef, MenuRatingOverride> = emptyMap(),
    onRateMenu: (CookedMenuRef, MenuRating?, MenuRating) -> Boolean = { _, _, _ -> false },
    // Phase 270: 메뉴 하나를 다른 요리로 바꾸기
    menuReplaceState: MenuReplaceState = MenuReplaceState(),
    onReplaceMenu: (CookedMenuRef) -> Boolean = { false },
    // Phase 270: AI 없이 요리 후보에서 골라 메뉴 만들기
    catalogPickState: CatalogPickState = CatalogPickState(),
    onLoadMenuCandidates: (fridgeOnly: Boolean, maxCookMinutes: Int?) -> Unit = { _, _ -> },
    onToggleMenuCandidate: (String) -> Unit = {},
    onCreateMenuFromCandidates: () -> Boolean = { false },
    // Phase 272: 요리 후보로 방금 만든 추천 — 그 결과를 고르고 내려가기만 한다(`이번만 뺄 재료`는 비우지 않음)
    catalogCreatedRecommendationId: Long? = null,
    onCatalogCreatedConsumed: () -> Unit = {},
    // Phase 149: 조건 창 `못 먹는 재료 N개 적용 중`(모르면 null)과 설정 하위 화면 바로가기
    avoidIngredientCount: Int? = null,
    onOpenAvoidIngredients: () -> Unit = {},
    // Phase 269: `별로예요` 알림의 `다시 추천받기` — 0보다 큰 새 번호가 오면 지금 조건으로 추천을 한 번 시작한다
    regenerateRequest: Long = 0L,
    onRegenerateRequestConsumed: (Long) -> Unit = {},
) {
    val uriHandler = LocalUriHandler.current
    // Phase 121: 외부 링크는 http를 https로 올려서 열고, 그 밖의 스킴은 열지 않는다. Phase 94: 열 앱이 없으면 안내한다
    val openExternalUrl: (String) -> Unit = { url ->
        toSafeExternalHttpsUrl(url)?.let { safe ->
            runCatching { uriHandler.openUri(safe) }
                .onFailure { onCopiedMessage(ExternalLinkOpen.NO_APP_MESSAGE) }
        }
    }

    // Phase 23: 내 냉장고 식재료 직접 선택 & 냉장고 재료 전용 추천
    // Phase 94: 조건 입력은 `rememberSaveable` 로 보존한다(탭 이동·회전·프로세스 종료). 고른 재료는 가구별.
    // Phase 98: 고른 재료·고른 추천은 저장한 가구 번호와 함께 키 없이 저장한다. 복원 직후 가구가 아직
    // 없을 때 키가 바뀌어 값이 버려지지 않게 하고, 가구가 정해졌는데 저장한 가구와 다르면 기본값으로 되돌린다.
    val currentHouseholdId = household?.id
    var savedHouseholdInputs by rememberSaveable(stateSaver = TodayMenuHouseholdInputs.Saver) {
        mutableStateOf(
            TodayMenuHouseholdInputs.initial(currentHouseholdId, initialSelectedRecommendationId),
        )
    }
    val latestHouseholdId by rememberUpdatedState(currentHouseholdId)
    val latestInitialRecommendationId by rememberUpdatedState(initialSelectedRecommendationId)
    val householdInputs = TodayMenuHouseholdInputs.reconcile(
        savedHouseholdInputs,
        currentHouseholdId,
        initialSelectedRecommendationId,
    )
    SideEffect {
        if (savedHouseholdInputs != householdInputs) savedHouseholdInputs = householdInputs
    }
    fun updateHouseholdInputs(change: (TodayMenuHouseholdInputs) -> TodayMenuHouseholdInputs) {
        val current = TodayMenuHouseholdInputs.reconcile(
            savedHouseholdInputs,
            latestHouseholdId,
            latestInitialRecommendationId,
        )
        savedHouseholdInputs = change(current)
    }
    val selectedItemIds = householdInputs.selectedItemIds
    val selectedRecommendationId = householdInputs.selectedRecommendationId
    // Phase 226: 이번만 뺄 재료(가구별 입력 — 가구를 바꾸면 비워진다)
    val excludeIngredients = householdInputs.excludeIngredients
    var fridgeOnly by rememberSaveable { mutableStateOf(false) }
    var showIngredientPicker by rememberSaveable { mutableStateOf(false) }
    var playingVideo by remember { mutableStateOf<Pair<String, String?>?>(null) }
    // Phase 24: 무료 AI 사용량 상세 바텀시트
    var showUsageSheet by remember { mutableStateOf(false) }
    val selectedItems = remember(selectedItemIds, activeItems) {
        TodayMenuLogic.resolveSelectedItems(selectedItemIds, activeItems)
    }

    var servings by rememberSaveable { mutableIntStateOf(2) }
    var maxCookMinutes by rememberSaveable { mutableStateOf<Int?>(30) }
    var stylePreference by rememberSaveable { mutableStateOf("") }
    var prioritizeExpiring by rememberSaveable { mutableStateOf(true) }
    var showConditionSheet by rememberSaveable { mutableStateOf(false) }
    // Phase 143: 임박 재료 띠로 연 재료 고르기 창의 처음 선택 (Phase 265: `고급 설정` 접기 상태는 없앴다)
    var pickerPreselectIds by remember { mutableStateOf<List<Long>?>(null) }

    // Phase 143: 저장한 추천 조건을 가구마다 한 번만 적용한다(이후 화면 안 변경은 rememberSaveable 로 유지)
    var conditionsAppliedHouseholdId by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(savedConditions, currentHouseholdId) {
        val saved = savedConditions ?: return@LaunchedEffect
        if (saved.householdId != currentHouseholdId || conditionsAppliedHouseholdId == saved.householdId) {
            return@LaunchedEffect
        }
        val defaults = saved.defaults ?: MenuConditionDefaults()
        servings = defaults.servings
        maxCookMinutes = defaults.maxCookMinutes
        prioritizeExpiring = defaults.prioritizeExpiring
        fridgeOnly = defaults.fridgeOnly
        // Phase 235: 마지막으로 쓴 스타일도 가구별로 되살린다(저장한 적 없으면 비워 다른 가구 것이 남지 않게)
        stylePreference = defaults.style
        conditionsAppliedHouseholdId = saved.householdId
    }
    // Phase 235: 스타일도 같이 저장한다(저장 모양으로 다듬은 값으로 비교)
    val styleToStore = MenuStyleStorage.normalize(stylePreference)
    LaunchedEffect(servings, maxCookMinutes, prioritizeExpiring, fridgeOnly, styleToStore, conditionsAppliedHouseholdId) {
        val hhId = conditionsAppliedHouseholdId ?: return@LaunchedEffect
        if (hhId != currentHouseholdId) return@LaunchedEffect
        val current = MenuConditionDefaults(servings, maxCookMinutes, prioritizeExpiring, fridgeOnly, styleToStore)
        val savedDefaults = savedConditions?.takeIf { it.householdId == hhId }?.defaults
        if (savedDefaults == current) return@LaunchedEffect
        // Phase 235: 글자를 칠 때마다 저장하지 않게, 스타일만 바뀐 경우에는 입력이 잠깐 멈춘 뒤 저장한다
        // (그 사이 값이 바뀌면 이 효과가 다시 시작돼 앞의 저장은 취소된다)
        if (savedDefaults != null && savedDefaults.copy(style = current.style) == current) {
            delay(MenuStyleStorage.SAVE_DEBOUNCE_MS)
        }
        onSaveConditions(hhId, current)
    }
    LaunchedEffect(selectedRecommendationId) {
        onSelectedRecommendationChange(selectedRecommendationId)
    }

    // 탭 진입 시 다른 가족 구성원이 받은 오늘 추천 결과 및 일일 잔여 횟수 최신화
    LaunchedEffect(household?.id) {
        if (household?.id != null) {
            onRefresh()
        }
    }

    LaunchedEffect(recommendations.firstOrNull()?.id) {
        val latestId = recommendations.firstOrNull()?.id
        if (latestId != null) {
            updateHouseholdInputs { current ->
                val selected = current.selectedRecommendationId
                if (selected == null || recommendations.none { it.id == selected }) {
                    current.copy(selectedRecommendationId = latestId)
                } else {
                    current
                }
            }
        }
    }

    // Phase 23: 추천 완료(SUCCEEDED) 시 방금 생성된 신규 추천 ID로 자동 전환
    // Phase 253: 방금 끝난 추천 — 그 결과가 화면에 올라오면 결과 카드까지 내린다(아래 목록 쪽에서 처리).
    // 끝난 것을 한 번만 받는 곳에서만 채우므로 탭에 다시 들어올 때는 내리지 않는다
    var pendingResultScrollId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(latestCompletedRecommendationId) {
        if (latestCompletedRecommendationId != null) {
            pendingResultScrollId = latestCompletedRecommendationId
            // Phase 227: `이번만 뺄 재료`는 추천이 끝나면 비운다(이름대로 이번 한 번만 — 다음 날 요청에 남지 않게).
            // 실패하면 남아 있어 `다시 시도`에 그대로 쓰인다.
            updateHouseholdInputs {
                it.copy(selectedRecommendationId = latestCompletedRecommendationId, excludeIngredients = emptyList())
            }
            onLatestCompletedConsumed()
        }
    }
    // Phase 272: 요리 후보로 만든 추천은 AI 조건(`이번만 뺄 재료`)을 쓰지 않았으므로 비우지 않고, 고르고 내려가기만 한다
    LaunchedEffect(catalogCreatedRecommendationId) {
        if (catalogCreatedRecommendationId != null) {
            pendingResultScrollId = catalogCreatedRecommendationId
            updateHouseholdInputs { it.copy(selectedRecommendationId = catalogCreatedRecommendationId) }
            onCatalogCreatedConsumed()
        }
    }

    val isDailyLimitReached = aiMenuStatus?.isDailyLimitReached == true
    val validRecommendations = remember(recommendations) {
        recommendations.filter { it.status == "SUCCEEDED" && it.menus.isNotEmpty() }
    }
    // Phase 218: 좋아요한 메뉴(서버 평가 + 방금 누른 평가). 고른 것은 그 추천이 보일 때 펼치고 비운다
    var likedMenuToOpen by remember { mutableStateOf<LikedMenuEntry?>(null) }
    val likedMenus = remember(validRecommendations, menuFeedback) {
        LikedMenus.pick(
            validRecommendations.map { rec ->
                rec.id to rec.menus.map { menu ->
                    val ref = CookedMenuRef(rec.id, CookedMenuIndex.serverIndexOf(rec.menus, menu) ?: -1)
                    menu.title to (MenuFeedbackPolicy.effective(menu.feedback, menuFeedback[ref]) == MenuRating.LIKE)
                }
            },
        )
    }
    val currentRecommendation = remember(validRecommendations, selectedRecommendationId) {
        validRecommendations.find { it.id == selectedRecommendationId }
            ?: validRecommendations.firstOrNull()
    }
    // Phase 24: 버킷 잔여량 (usage 우선, 없으면 status), active_providers가 비면 추천 버튼 비활성화
    val quotas = aiUsage?.quotas?.takeIf { it.isNotEmpty() } ?: aiMenuStatus?.quotas.orEmpty()
    val strictFreeTierGuard = aiUsage?.strictFreeTierGuard ?: aiMenuStatus?.strictFreeTierGuard ?: true
    val hasActiveProvider = AiUsageLogic.hasActiveProvider(aiMenuStatus)
    val isFreeQuotaFailure = freeQuotaNotice != null ||
        lastMenuError?.serverErrorCode == AiUsageLogic.ERROR_FREE_QUOTA_EXHAUSTED
    // Phase 143: 냉장고가 비었으면(보관 품목 0개) 추천 버튼을 끈다
    // Phase 272: 요리 후보로 메뉴를 만드는 중에도 AI 추천 버튼을 끈다
    val canTriggerGenerate = MenuGenerateGate.canGenerate(
        temporarilyDisabled = AI_MENU_TEMPORARILY_DISABLED,
        isGenerating = isGenerating || catalogPickState.isCreating,
        dailyLimitReached = isDailyLimitReached,
        hasActiveProvider = hasActiveProvider,
        activeItemCount = activeItemCount,
    )
    val isFridgeEmpty = activeItemCount == 0
    // Phase 270: `냉장고 재료로 만들 수 있는 요리` — AI를 쓸 수 있으면 접어 두고, 쓸 수 없으면 펼쳐 둔다(직접 접고 편 값이 먼저)
    val aiUsable = CatalogPick.isAiUsable(
        temporarilyDisabled = AI_MENU_TEMPORARILY_DISABLED,
        statusKnown = aiMenuStatus != null,
        apiKeyConfigured = aiMenuStatus?.apiKeyConfigured == true ||
            aiMenuStatus?.aiMenuMode.equals("stub", ignoreCase = true),
        dailyLimitReached = isDailyLimitReached,
        hasActiveProvider = hasActiveProvider,
        freeQuotaExhausted = isFreeQuotaFailure,
    )
    var catalogExpandedChoice by rememberSaveable(household?.id) { mutableStateOf<Boolean?>(null) }
    val catalogExpanded = CatalogPick.isExpanded(catalogExpandedChoice, aiUsable)
    // 처음 펼쳤을 때 받고, 냉장고 품목·조건(냉장고 재료만·최대 조리 시간)·가구가 바뀌면 다시 받는다
    val catalogInventoryKey = remember(activeItems) { activeItems.map { it.id to it.name }.hashCode() }
    LaunchedEffect(catalogExpanded, household?.id, catalogInventoryKey, fridgeOnly, maxCookMinutes) {
        if (catalogExpanded && household?.id != null) onLoadMenuCandidates(fridgeOnly, maxCookMinutes)
    }
    // Phase 143: 곧 먹어야 할 재료(D-3 이내, 지나지 않음) 띠
    val expiringStripItems = remember(activeItems) { ExpiringStrip.select(activeItems) }
    val isNoFridgeOnlyFailure = TodayMenuLogic.isNoFridgeOnlyMenuFound(lastMenuError?.serverErrorCode)

    // Phase 227: 입력만 하고 `추가`를 누르지 않은 이름도 추천을 시작할 때 함께 보낸다(다른 조건 칸처럼 적은 대로 적용).
    var excludeDraft by rememberSaveable(currentHouseholdId) { mutableStateOf("") }

    fun triggerGenerate(
        fridgeOnlyOverride: Boolean = fridgeOnly,
        preferenceOverride: AiProviderPreference = providerPreference,
    ) {
        val excludeNow = ExcludeOnceIngredients.add(excludeIngredients, excludeDraft)
        if (excludeDraft.isNotBlank()) {
            updateHouseholdInputs { it.copy(excludeIngredients = excludeNow) }
            excludeDraft = ""
        }
        onGenerate(
            servings,
            maxCookMinutes,
            stylePreference,
            prioritizeExpiring,
            TodayMenuLogic.sanitizeSelectedItemIds(selectedItemIds, activeItems),
            fridgeOnlyOverride,
            preferenceOverride,
            // Phase 226: 이번만 뺄 재료
            excludeNow,
        )
    }

    // Phase 269: 알림의 `다시 추천받기` — 메인 버튼과 같은 조건으로만 시작하고, 막혀 있으면 까닭을 알린다
    LaunchedEffect(regenerateRequest) {
        if (regenerateRequest > 0L) {
            onRegenerateRequestConsumed(regenerateRequest)
            val decision = RegenerateFromSnackbar.decide(
                temporarilyDisabled = AI_MENU_TEMPORARILY_DISABLED,
                isGenerating = isGenerating || catalogPickState.isCreating,
                dailyLimitReached = isDailyLimitReached,
                hasActiveProvider = hasActiveProvider,
                activeItemCount = activeItemCount,
                dailyLimit = aiMenuStatus?.dailyLimit,
            )
            when (decision) {
                RegenerateFromSnackbar.Decision.Generate -> triggerGenerate()
                RegenerateFromSnackbar.Decision.Ignore -> Unit
                is RegenerateFromSnackbar.Decision.Blocked -> onCopiedMessage(decision.message)
            }
        }
    }

    // Phase 219: `좋아요한 메뉴`를 누르면 메뉴 카드(목록의 마지막 항목)가 보이게 내린다
    val menuListState = rememberLazyListState()
    val menuListScope = rememberCoroutineScope()
    // Phase 253: 추천이 끝나 그 결과가 고른 추천이 되면 결과 카드(목록의 끝 칸)가 보이게 내린다.
    // 값은 이 구성에서 읽은 것을 쓴다(효과 안에서 상태를 다시 읽으면, 먼저 시작한 효과가 새 값을 보고 내리다가
    // 곧바로 취소된다). 결과 칸이 목록에 놓인 뒤(한 프레임 뒤)에 위치를 읽는다
    val resultScrollId = pendingResultScrollId
    val shownRecommendationId = currentRecommendation?.id
    LaunchedEffect(resultScrollId, shownRecommendationId) {
        if (MenuResultScroll.shouldScroll(resultScrollId, shownRecommendationId)) {
            try {
                withFrameNanos { }
                MenuResultScroll.resultIndex(menuListState.layoutInfo.totalItemsCount)?.let { index ->
                    menuListState.animateScrollToItem(index)
                }
            } finally {
                // 한 번만 내린다(손으로 목록을 움직여 중간에 멈춰도 다시 내리지 않음)
                if (pendingResultScrollId == resultScrollId) pendingResultScrollId = null
            }
        } else if (resultScrollId != null) {
            // Phase 254: 끝난 추천이 끝내 화면에 올라오지 않으면 기다림을 푼다(한참 뒤 그 추천을 골랐을 때
            // 갑자기 내려가지 않게)
            delay(MenuResultScrollPending.TIMEOUT_MS)
            if (pendingResultScrollId == resultScrollId) pendingResultScrollId = null
        }
    }
    LazyColumn(
        state = menuListState,
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.CanvasBackground),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Minimal Modern Top Header
        item {
            Column(modifier = Modifier.background(FreshKitchenColors.CanvasBackground)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "오늘 메뉴",
                            style = MaterialTheme.typography.titleLarge,
                            color = FreshKitchenColors.TextPrimary,
                            // Phase 130: 화면 구역 제목
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "${household?.name ?: "우리집"} · 보유 식재료 ${activeItemCount}개",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }

                    // Phase 24: 무료 AI 사용량 진입점 (상태 배지 옆)
                    AiUsageHeaderButton(onClick = {
                        showUsageSheet = true
                        onRefreshAiUsage()
                    })
                    Spacer(Modifier.width(4.dp))
                    if (AI_MENU_TEMPORARILY_DISABLED) {
                        Surface(
                            shape = FreshKitchenShapes.Pill,
                            color = FreshKitchenColors.SurfaceSubtle,
                        ) {
                            Text(
                                text = "일시 중단",
                                style = MaterialTheme.typography.labelSmall,
                                color = FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    } else {
                        // Phase 269: `AI 준비됨`은 보이지 않고, `API 키 미설정`은 `준비 중`으로 바꿨다([MenuHeaderChip])
                        aiMenuStatus?.let { MenuHeaderChip.of(it) }?.let { chip ->
                            val chipText = chip.text
                            val (chipBg, chipColor) = when (chip.tone) {
                                MenuHeaderChip.Tone.WARNING ->
                                    FreshKitchenColors.ExpiringBg to FreshKitchenColors.ExpiringText
                                MenuHeaderChip.Tone.NEUTRAL ->
                                    FreshKitchenColors.SurfaceSubtle to FreshKitchenColors.TextSecondary
                                MenuHeaderChip.Tone.OK ->
                                    FreshKitchenColors.SafeBg to FreshKitchenColors.SafeText
                            }
                            Surface(
                                shape = FreshKitchenShapes.Pill,
                                color = chipBg,
                            ) {
                                Text(
                                    text = chipText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = chipColor,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Compact 1-Line Condition Summary + Primary CTA (Form hidden in BottomSheet!)
        item {
            val conditionSummary = TodayMenuLogic.conditionSummary(
                servings = servings,
                maxCookMinutes = maxCookMinutes,
                prioritizeExpiring = prioritizeExpiring,
                stylePreference = stylePreference,
                selectedCount = selectedItems.size,
                fridgeOnly = fridgeOnly,
                // Phase 226: `N개 빼고`
                excludeCount = excludeIngredients.size,
            )
            val conditionEditable = !AI_MENU_TEMPORARILY_DISABLED && !isDailyLimitReached && !isGenerating
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceWhite,
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = conditionSummary,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextSecondary,
                            // Phase 222: 조건 요약이 한 줄에서 잘리지 않게 두 줄까지
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { showConditionSheet = true },
                            enabled = conditionEditable,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text(
                                text = "조건 변경",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (AI_MENU_TEMPORARILY_DISABLED || isDailyLimitReached) {
                                    FreshKitchenColors.TextMuted
                                } else {
                                    FreshKitchenColors.Primary
                                },
                            )
                        }
                    }

                    // Phase 143: 곧 먹어야 할 재료 띠 — 누르면 그 재료를 고른 채로 재료 고르기 창을 연다
                    ExpiringStrip.text(expiringStripItems)?.let { stripText ->
                        Surface(
                            shape = FreshKitchenShapes.Control,
                            color = FreshKitchenColors.ExpiringBg,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(FreshKitchenShapes.Control)
                                .clickable(
                                    enabled = conditionEditable,
                                    role = Role.Button,
                                    onClickLabel = "이 재료로 고르기",
                                ) {
                                    pickerPreselectIds = ExpiringStrip.preselect(selectedItemIds, expiringStripItems)
                                    showIngredientPicker = true
                                },
                        ) {
                            Text(
                                text = stripText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = FreshKitchenColors.ExpiringText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    Button(
                        onClick = { triggerGenerate() },
                        enabled = canTriggerGenerate,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.Primary,
                            contentColor = FreshKitchenColors.SurfaceWhite,
                            disabledContainerColor = FreshKitchenColors.SurfaceSubtle,
                            disabledContentColor = FreshKitchenColors.TextSecondary,
                        ),
                    ) {
                        if (AI_MENU_TEMPORARILY_DISABLED) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "AI 메뉴 추천 일시 중단",
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else if (isGenerating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = FreshKitchenColors.SurfaceWhite,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("AI가 메뉴를 추천하는 중...")
                        } else if (!hasActiveProvider) {
                            Text(
                                text = "무료 AI 사용량 소진 · 초기화 대기",
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else if (isDailyLimitReached) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "오늘 추천 완료 · 내일 0시 초기화",
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                // Phase 269: 추천 결과가 보이면 `다른 메뉴 추천받기 (오늘 N회 남음)`
                                text = MenuMainButtonLabel.text(
                                    hasRecommendation = currentRecommendation != null,
                                    dailyLimit = aiMenuStatus?.dailyLimit,
                                    remainingToday = aiMenuStatus?.remainingToday,
                                ),
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    if (!AI_MENU_TEMPORARILY_DISABLED && isFridgeEmpty && !isGenerating) {
                        // Phase 143: 냉장고가 비면 추천 대신 등록으로 안내한다
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = MenuGenerateGate.EMPTY_FRIDGE_TITLE,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = FreshKitchenColors.TextSecondary,
                            )
                            OutlinedButton(
                                onClick = onGoToAddItem,
                                shape = FreshKitchenShapes.Control,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 46.dp),
                            ) {
                                Text(MenuGenerateGate.EMPTY_FRIDGE_ACTION, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    if (AI_MENU_TEMPORARILY_DISABLED) {
                        Text(
                            text = "AI 메뉴 추천은 지금 점검 중이라 잠시 쉬고 있어요.",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextMuted,
                            // Phase 222: 상태 안내는 낭독기가 읽는다
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    } else if (!hasActiveProvider) {
                        Text(
                            // Phase 94: 초기화 시각을 함께 보여 준다(Phase 104: 설정됨·소진 칸 기준)
                            text = NoFreeAiNotice.text(
                                AiUsageLogic.formatResetKst(NoFreeAiReset.resetAt(quotas)),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.ExpiredText,
                            // Phase 222: 상태 안내는 낭독기가 읽는다
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    } else if (isDailyLimitReached) {
                        Text(
                            text = "오늘 ${aiMenuStatus?.dailyLimit ?: 0}회 추천을 모두 사용했어요. 추천 결과는 가족과 함께 볼 수 있어요.",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextMuted,
                            // Phase 222: 상태 안내는 낭독기가 읽는다
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }

        // Phase 41: 잔여 적음(LOW) 버킷이 있을 때만 한 줄 안내 (대시보드 카드 대체)
        if (TodayMenuLogic.hasLowQuota(quotas) && !isFreeQuotaFailure) {
            item(key = "ai_low_quota_notice") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "무료 AI 사용량이 얼마 남지 않았어요",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.ExpiringText,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            showUsageSheet = true
                            onRefreshAiUsage()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = "자세히",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.Primary,
                        )
                    }
                }
            }
        }

        // Phase 270: AI 없이 요리 후보에서 골라 바로 메뉴 만들기(AI를 쓸 수 없을 때도 보인다)
        item(key = "menu_catalog_pick") {
            CatalogPickSection(
                state = catalogPickState,
                expanded = catalogExpanded,
                onToggleExpanded = { catalogExpandedChoice = !catalogExpanded },
                onToggleCandidate = onToggleMenuCandidate,
                onCreate = { onCreateMenuFromCandidates() },
                onReload = { onLoadMenuCandidates(fridgeOnly, maxCookMinutes) },
                createEnabled = CatalogPick.canCreate(catalogPickState, isGenerating),
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        // Phase 23: 추천 실행 중 전용 진행 카드 (스피너·실시간 단계·경과 시간·스켈레톤)
        if (isGenerating) {
            item(key = "menu_generating_progress") {
                MenuGeneratingProgressCard(
                    stage = menuGenerationStage,
                    startedAtMs = menuGenerationStartedAtMs,
                    fridgeOnly = fridgeOnly,
                    selectedCount = selectedItems.size,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        if (isFreeQuotaFailure && !isGenerating) {
            // Phase 24: 429 AI_FREE_QUOTA_EXHAUSTED 전용 안내 (일일 한도 안내와 error.code로 구분)
            item(key = "menu_free_quota_exhausted") {
                val notice = freeQuotaNotice ?: AiUsageLogic.buildFreeQuotaNotice(
                    parsed = null,
                    fallbackMessage = lastMenuError?.summary,
                    quotas = quotas,
                )
                FreeQuotaExhaustedCard(
                    notice = notice,
                    quotas = quotas,
                    currentPreference = providerPreference,
                    actionsEnabled = canTriggerGenerate,
                    onTryWithPreference = { pref ->
                        onProviderPreferenceChange(pref)
                        onDismissFreeQuotaNotice()
                        onDismissError()
                        triggerGenerate(preferenceOverride = pref)
                    },
                    onOpenUsage = {
                        showUsageSheet = true
                        onRefreshAiUsage()
                    },
                    onDismiss = {
                        onDismissFreeQuotaNotice()
                        onDismissError()
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        } else if (lastMenuError != null && isNoFridgeOnlyFailure && !isGenerating) {
            // Phase 23: NO_FRIDGE_ONLY_MENU_FOUND 전용 폴백 가이드 (일일 횟수 미차감)
            item(key = "menu_fridge_only_fallback") {
                FridgeOnlyFallbackGuideCard(
                    message = lastMenuError.summary,
                    actionsEnabled = canTriggerGenerate,
                    onReselectIngredients = {
                        onDismissError()
                        showIngredientPicker = true
                    },
                    onSwitchToShoppingMode = {
                        fridgeOnly = false
                        onDismissError()
                        triggerGenerate(fridgeOnlyOverride = false)
                    },
                    onDismiss = onDismissError,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        } else if (lastMenuError != null) {
            item(key = "menu_error_banner") {
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    DiagnosticErrorBannerCard(
                        event = lastMenuError,
                        onRetry = if (canTriggerGenerate || (hasPendingRecommendation && !isGenerating)) {
                            { triggerGenerate() }
                        } else {
                            null
                        },
                        onDismiss = onDismissError,
                        onCopied = { onCopiedMessage("AI 오류 진단 정보를 클립보드에 복사했어요.") },
                        showBadge = Phase115MenuFailure.showBadge(lastMenuError),
                    )
                }
            }
        }

        // Phase 218: 좋아요한 메뉴 — 눌러서 그 추천의 그 메뉴를 다시 연다
        if (likedMenus.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = LikedMenus.TITLE,
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                        // Phase 222: 구역 제목으로 읽힌다
                        modifier = Modifier.semantics { heading() },
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(likedMenus, key = { "${it.recommendationId}_${it.menuIndex}" }) { liked ->
                            // Phase 220: 고르는 칩이 아니라 여는 동작이다(TalkBack 이 `선택 안 됨`으로 읽지 않게)
                            AssistChip(
                                onClick = {
                                    likedMenuToOpen = liked
                                    // Phase 254: 직접 다른 추천을 골랐으면 끝난 추천으로 내리려던 것을 푼다
                                    pendingResultScrollId =
                                        MenuResultScrollPending.afterUserSelect(pendingResultScrollId, liked.recommendationId)
                                    updateHouseholdInputs { it.copy(selectedRecommendationId = liked.recommendationId) }
                                    menuListScope.launch {
                                        // Phase 253: 결과 칸 위치는 한 곳([MenuResultScroll])에서 정한다
                                        MenuResultScroll.resultIndex(menuListState.layoutInfo.totalItemsCount)
                                            ?.let { menuListState.animateScrollToItem(it) }
                                    }
                                },
                                label = {
                                    Text(
                                        text = liked.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 200.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        // History selector strip if multiple records exist
        if (validRecommendations.size > 1) {
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "최근 추천",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                        // Phase 222: 구역 제목으로 읽힌다
                        modifier = Modifier.semantics { heading() },
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(validRecommendations, key = { it.id }) { rec ->
                            val chipLabel = TodayMenuLogic.recommendationTimeLabel(rec.createdAt)
                                ?: rec.menus.firstOrNull()?.title
                                ?: "추천 #${rec.id}"
                            FilterChip(
                                selected = rec.id == currentRecommendation?.id,
                                onClick = {
                                    // Phase 219: 처리되지 않은 `좋아요한 메뉴` 선택이 나중에 엉뚱하게 펼치지 않게 비운다
                                    likedMenuToOpen = null
                                    // Phase 254: 직접 다른 추천을 골랐으면 끝난 추천으로 내리려던 것을 푼다
                                    pendingResultScrollId =
                                        MenuResultScrollPending.afterUserSelect(pendingResultScrollId, rec.id)
                                    updateHouseholdInputs { it.copy(selectedRecommendationId = rec.id) }
                                },
                                label = {
                                    Text(
                                        text = chipLabel,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = FreshKitchenColors.PrimarySoft,
                                    selectedLabelColor = FreshKitchenColors.Primary,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // Empty state
        if (currentRecommendation == null && !isGenerating) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = FreshKitchenShapes.Card,
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RestaurantMenu,
                            contentDescription = null,
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "아직 추천받은 메뉴가 없어요",
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = if (AI_MENU_TEMPORARILY_DISABLED) {
                                "지금은 AI 메뉴 추천을 잠시 쉬고 있어요. 준비되면 다시 이용할 수 있어요."
                            } else {
                                "위 버튼을 누르면 냉장고 재료로 만들 수 있는 메뉴를 추천해 드려요."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
            }
        }

        // Recommendation Metadata Banner + Menu Cards (완료 시 신규 추천으로 즉시 전환 애니메이션)
        if (currentRecommendation != null) {
            item(key = "menu_recommendation_content") {
                AnimatedContent(
                    targetState = currentRecommendation,
                    contentKey = { it.id },
                    transitionSpec = { fadeIn(tween(280)) togetherWith fadeOut(tween(180)) },
                    label = "menu_recommendation_content",
                ) { rec ->
                    // 새 추천이 오거나 다른 추천을 고르면 첫 메뉴만 펼침 (한 번에 하나)
                    // Phase 269: 회전하거나 목록을 내렸다 올라와도 펼친 메뉴가 남게 저장한다(추천마다 따로)
                    var expandedMenuIndex by rememberSaveable(rec.id) { mutableStateOf<Int?>(0) }
                    // Phase 218: `좋아요한 메뉴`에서 고른 메뉴를 펼친다
                    val openLiked = likedMenuToOpen
                    LaunchedEffect(openLiked, rec.id) {
                        if (openLiked != null && openLiked.recommendationId == rec.id) {
                            expandedMenuIndex = openLiked.menuIndex.takeIf { it in rec.menus.indices } ?: 0
                            likedMenuToOpen = null
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        RecommendationMetaHeader(rec)
                        rec.fallbackNotice?.let { notice ->
                            FallbackNoticeBanner(
                                notice = notice,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        rec.menus.forEachIndexed { index, menu ->
                            key("${rec.id}_${index}_${menu.title}") {
                                RecommendedMenuCard(
                                    recommendationId = rec.id,
                                    // Phase 149: 화면 순서가 아니라 서버 `menus` 위치로 기록한다
                                    serverMenuIndex = CookedMenuIndex.serverIndexOf(rec.menus, menu),
                                    menu = menu,
                                    fridgeOnly = rec.fridgeOnly,
                                    // Phase 153: 이번 추천을 요청할 때의 조리 시간 조건(옛 결과는 없음)
                                    requestMaxCookMinutes = rec.requestConditions?.maxCookMinutes,
                                    expanded = expandedMenuIndex == index,
                                    onToggleExpanded = {
                                        expandedMenuIndex = TodayMenuLogic.toggleExpandedMenu(expandedMenuIndex, index)
                                    },
                                    onOpenUrl = openExternalUrl,
                                    onPlayVideo = { videoId, title -> playingVideo = videoId to title },
                                    onAddMissingToShopping = onAddMissingToShopping,
                                    isAddingMissing = isAddingMissing,
                                    activeItems = activeItems,
                                    onApplyCookedUsage = onApplyCookedUsage,
                                    isApplyingCookedUsage = isApplyingCookedUsage,
                                    onRecordCookedOnly = onRecordCookedOnly,
                                    menuFeedback = menuFeedback,
                                    onRateMenu = onRateMenu,
                                    // Phase 270: 추천 전체를 만드는 중에는 숨긴다
                                    replaceState = MenuReplace.buttonState(
                                        CookedMenuRef(rec.id, CookedMenuIndex.serverIndexOf(rec.menus, menu) ?: -1),
                                        menuReplaceState,
                                        isGenerating,
                                    ),
                                    onReplaceMenu = { ref -> onReplaceMenu(ref) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUsageSheet) {
        AiUsageDetailBottomSheet(
            usage = aiUsage,
            fallbackQuotas = aiMenuStatus?.quotas.orEmpty(),
            strictFreeTierGuard = strictFreeTierGuard,
            isLoading = isAiUsageLoading,
            onRefresh = onRefreshAiUsage,
            onDismiss = { showUsageSheet = false },
        )
    }

    if (showIngredientPicker) {
        IngredientPickerBottomSheet(
            activeItems = activeItems,
            categories = categories,
            // Phase 143: 임박 재료 띠로 열면 그 재료를 더해 고른 채로 연다
            initialSelectedIds = pickerPreselectIds ?: selectedItemIds,
            onDismiss = {
                showIngredientPicker = false
                pickerPreselectIds = null
            },
            onApply = { ids ->
                updateHouseholdInputs { it.copy(selectedItemIds = ids) }
                showIngredientPicker = false
                pickerPreselectIds = null
            },
        )
    }

    playingVideo?.let { (videoId, title) ->
        YoutubePlayerDialog(
            videoId = videoId,
            title = title,
            onOpenInYoutubeApp = {
                // Phase 94: 열 앱이 없으면 안내하고 창은 그대로 둔다
                runCatching { uriHandler.openUri(TodayMenuLogic.youtubeWatchUrl(videoId)) }
                    .onSuccess { playingVideo = null }
                    .onFailure { onCopiedMessage(ExternalLinkOpen.NO_APP_MESSAGE) }
            },
            onOpenExternalUrl = openExternalUrl,
            onDismiss = { playingVideo = null },
        )
    }

    if (showConditionSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showConditionSheet = false },
            sheetState = sheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = { FreshSheetDragHandle() },
        ) {
            // Phase 254: 조건만 스크롤하고 `추천받기` 버튼은 아래에 고정한다(큰 글씨로 조건이 길어져도
            // 끝까지 내리지 않고 누를 수 있게)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
            ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "추천 조건 설정",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 130: 화면 구역 제목
                    modifier = Modifier.semantics { heading() },
                )

                // Phase 143: 인원수 → 조리 시간 → 주재료 → 냉장고 재료만 → 임박 우선 → 스타일 → AI 엔진 (Phase 265: `고급 설정` 접기 없앰)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "인원수",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                        // Phase 222: 구역 제목으로 읽힌다
                        modifier = Modifier.semantics { heading() },
                    )
                    // Phase 221: 6인까지(부부와 부모님·손님). 큰 글씨에서 넘치면 가로로 넘긴다
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MenuServingsOptions.COUNTS.forEach { count ->
                            FilterChip(
                                selected = servings == count,
                                onClick = { servings = count },
                                label = { Text("${count}인") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = FreshKitchenColors.TextPrimary,
                                    selectedLabelColor = FreshKitchenColors.SurfaceWhite,
                                    containerColor = FreshKitchenColors.SurfaceMuted,
                                    labelColor = FreshKitchenColors.TextSecondary,
                                ),
                                border = null,
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "조리 시간",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                        // Phase 222: 구역 제목으로 읽힌다
                        modifier = Modifier.semantics { heading() },
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(null to "제한 없음", 15 to "15분", 30 to "30분", 60 to "60분").forEach { (mins, label) ->
                            FilterChip(
                                selected = maxCookMinutes == mins,
                                onClick = { maxCookMinutes = mins },
                                label = { Text(label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = FreshKitchenColors.TextPrimary,
                                    selectedLabelColor = FreshKitchenColors.SurfaceWhite,
                                    containerColor = FreshKitchenColors.SurfaceMuted,
                                    labelColor = FreshKitchenColors.TextSecondary,
                                ),
                                border = null,
                            )
                        }
                    }
                }

                HorizontalDivider(color = FreshKitchenColors.BorderSubtle)

                SelectedIngredientsPreview(
                    selectedItems = selectedItems,
                    enabled = true,
                    onOpenPicker = { showIngredientPicker = true },
                    onRemove = { id -> updateHouseholdInputs { it.copy(selectedItemIds = it.selectedItemIds - id) } },
                )

                FridgeOnlyCheckboxRow(
                    checked = fridgeOnly,
                    enabled = true,
                    onCheckedChange = { fridgeOnly = it },
                )

                // Phase 94: 행 전체를 스위치로 묶어 이름과 함께 읽히게 한다
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = prioritizeExpiring,
                            role = Role.Switch,
                            onValueChange = { prioritizeExpiring = it },
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "임박 재료 우선 활용",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = "유통기한이 가까운 식재료를 먼저 소진해요",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                    Switch(
                        checked = prioritizeExpiring,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = FreshKitchenColors.SurfaceWhite,
                            checkedTrackColor = FreshKitchenColors.Primary,
                        ),
                    )
                }

                // Phase 235: 칩을 눌렀는데 길이 한도라 못 넣었을 때 — 시트가 스낵바를 가리므로 입력칸 아래에 보여 준다
                var styleFull by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = stylePreference,
                    // Phase 235: 서버가 받는 길이(120자)까지만
                    onValueChange = {
                        stylePreference = MenuStyleChips.limit(it)
                        styleFull = false
                    },
                    label = { Text("원하는 스타일 (선택)") },
                    // 이 칸은 `이번만 뺄 재료`와 달리 다음에도 남는다는 것을 알린다
                    supportingText = {
                        Text(
                            text = if (styleFull) MenuStyleChips.FULL_MESSAGE else MenuStyleChips.REMEMBERED_HINT,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    },
                    isError = styleFull,
                    placeholder = { Text("예: 얼큰한 국물, 아이 반찬") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
                // Phase 235: 스타일 빠른 칩 — 누르면 입력칸에 쉼표로 붙이고, 다시 누르면 뺀다(좁거나 큰 글씨면 줄바꿈)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    MenuStyleChips.CHIPS.forEach { chip ->
                        key(chip) {
                            val chipSelected = MenuStyleChips.isSelected(stylePreference, chip)
                            Surface(
                                selected = chipSelected,
                                onClick = {
                                    if (MenuStyleChips.isRejected(stylePreference, chip)) {
                                        styleFull = true
                                    } else {
                                        styleFull = false
                                        stylePreference = MenuStyleChips.toggle(stylePreference, chip)
                                    }
                                },
                                shape = FreshKitchenShapes.Control,
                                color = if (chipSelected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceSubtle,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .padding(horizontal = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = chip,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (chipSelected) {
                                            FreshKitchenColors.SurfaceWhite
                                        } else {
                                            FreshKitchenColors.TextPrimary
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }

                // Phase 149: 가구 못 먹는 재료 한 줄 — 누르면 창을 닫고 설정 하위 화면으로
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(FreshKitchenShapes.Control)
                        .clickable(role = Role.Button, onClickLabel = "못 먹는 재료 설정 열기") {
                            showConditionSheet = false
                            onOpenAvoidIngredients()
                        }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val hasAvoid = (avoidIngredientCount ?: 0) > 0
                    Text(
                        text = AvoidIngredientsConditionLine.text(avoidIngredientCount),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (hasAvoid) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (hasAvoid) FreshKitchenColors.TextPrimary else FreshKitchenColors.Primary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }

                // Phase 226: 이번만 뺄 재료 — 이번 추천 요청에만 보내는 제외 재료(가구에 저장하지 않음)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val canAddExclude = ExcludeOnceIngredients.canAdd(excludeIngredients.size)
                    // Phase 269: 넣지 못한 까닭(이미 넣음·가득 참). 다음에 넣거나 고치면 지운다
                    var excludeError by remember { mutableStateOf<String?>(null) }
                    val addExcludeDraft = {
                        val typed = excludeDraft
                        val added = ExcludeOnceIngredients.add(excludeIngredients, typed)
                        if (added.size > excludeIngredients.size) {
                            updateHouseholdInputs { it.copy(excludeIngredients = added) }
                            excludeDraft = ""
                            // Phase 269: 넣었으면 앞의 안내를 지운다
                            excludeError = null
                        } else if (typed.isNotBlank()) {
                            // Phase 227: 이미 넣은 이름이거나 가득 찼으면 지우지 않고 알려 준다
                            // Phase 269: 스낵바는 시트 뒤에 가려 보이지 않는다 — 도움말 줄에 바로 보여 준다
                            excludeError = ExcludeOnceInlineError.of(excludeIngredients.size)
                        }
                    }
                    Text(
                        text = ExcludeOnceIngredients.TITLE,
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                        modifier = Modifier.semantics { heading() },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = excludeDraft,
                            onValueChange = {
                                excludeDraft = it
                                excludeError = null
                            },
                            isError = excludeError != null,
                            placeholder = { Text(ExcludeOnceIngredients.PLACEHOLDER) },
                            singleLine = true,
                            enabled = canAddExclude,
                            shape = FreshKitchenShapes.Control,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { addExcludeDraft() }),
                            modifier = Modifier
                                .weight(1f)
                                .semantics { contentDescription = ExcludeOnceIngredients.TITLE },
                        )
                        OutlinedButton(
                            onClick = { addExcludeDraft() },
                            enabled = canAddExclude && excludeDraft.isNotBlank(),
                            shape = FreshKitchenShapes.Control,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(ExcludeOnceIngredients.ADD_LABEL)
                        }
                    }
                    if (excludeIngredients.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            excludeIngredients.forEach { name ->
                                key(name) {
                                    Surface(
                                        shape = FreshKitchenShapes.Control,
                                        color = FreshKitchenColors.SurfaceSubtle,
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(start = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = FreshKitchenColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .clip(FreshKitchenShapes.Control)
                                                    .clickable(role = Role.Button) {
                                                        updateHouseholdInputs {
                                                            it.copy(
                                                                excludeIngredients =
                                                                    ExcludeOnceIngredients.remove(it.excludeIngredients, name),
                                                            )
                                                        }
                                                    }
                                                    .size(48.dp)
                                                    .semantics {
                                                        contentDescription = ExcludeOnceIngredients.removeDescription(name)
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Close,
                                                    contentDescription = null,
                                                    tint = FreshKitchenColors.TextSecondary,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        text = excludeError ?: ExcludeOnceIngredients.helperText(excludeIngredients.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (excludeError != null) MaterialTheme.colorScheme.error else FreshKitchenColors.TextMuted,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                // Phase 269: AI 엔진 선택은 조건 창에서 빼 `전체` 탭 설정(`AI 추천 방식`)으로 옮겼다
                // (저장 위치·요청 값은 그대로 — 가족이 매번 고를 조건이 아니다)
                // Phase 259: AI 에 무엇이 전달되는지 한 줄로 알린다(스크롤 구역 끝 — 아래 고정 버튼을 밀지 않는다)
                Text(
                    text = AiDataNotice.MENU_INPUTS,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }

                Button(
                    onClick = {
                        // Phase 143: 창을 닫고 바로 추천을 시작한다(메인 버튼과 같은 조건: 일일 한도·무료 AI·빈 냉장고)
                        showConditionSheet = false
                        if (canTriggerGenerate) triggerGenerate()
                    },
                    enabled = canTriggerGenerate,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = FreshKitchenColors.SurfaceWhite,
                        disabledContainerColor = FreshKitchenColors.SurfaceSubtle,
                        disabledContentColor = FreshKitchenColors.TextSecondary,
                    ),
                    modifier = Modifier
                        .padding(top = 14.dp)
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                ) {
                    Text(
                        text = MenuGenerateGate.applyButtonLabel(aiMenuStatus?.dailyLimit, aiMenuStatus?.remainingToday),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecommendationMetaHeader(rec: MenuRecommendation) {
    // Phase 261: 동네(지역) 표시를 없앴다 — 보여 줄 글이 없으면 줄 자체를 그리지 않는다
    val text = RecommendationMetaLine.text(rec.requestedByNickname, rec.fridgeOnly) ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = FreshKitchenColors.TextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
    )
}

/**
 * Phase 41: 접힌 요약 행(썸네일·제목·요약 줄)이 기본이고, 누르면 상세가 펼쳐지는 메뉴 카드.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecommendedMenuCard(
    recommendationId: Long,
    serverMenuIndex: Int?,
    menu: RecommendedMenu,
    fridgeOnly: Boolean,
    requestMaxCookMinutes: Int?,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onPlayVideo: (videoId: String, title: String?) -> Unit,
    onAddMissingToShopping: (Long, String, List<MissingIngredient>, () -> Unit) -> Unit,
    isAddingMissing: Boolean,
    activeItems: List<FoodItem>,
    onApplyCookedUsage: (CookedMenuRef, List<CookedUsageAction>) -> Boolean,
    isApplyingCookedUsage: Boolean,
    onRecordCookedOnly: (CookedMenuRef) -> Boolean,
    menuFeedback: Map<CookedMenuRef, MenuRatingOverride> = emptyMap(),
    onRateMenu: (CookedMenuRef, MenuRating?, MenuRating) -> Boolean = { _, _, _ -> false },
    // Phase 270: `이 메뉴 말고 다른 요리로` 버튼 상태(기본은 숨김)·누름
    replaceState: MenuReplace.ButtonState = MenuReplace.ButtonState.HIDDEN,
    onReplaceMenu: (CookedMenuRef) -> Unit = {},
) {
    // Phase 144: 사용 처리 시트 열림(회전 뒤에도 유지)
    var showCookedSheet by rememberSaveable(recommendationId, menu.title) { mutableStateOf(false) }
    if (showCookedSheet) {
        CookedMenuUsageSheet(
            menu = menu,
            activeItems = activeItems,
            isApplying = isApplyingCookedUsage,
            onDismiss = { showCookedSheet = false },
            onApply = { actions ->
                // Phase 147: 시작하지 못했으면(오프라인·이미 처리 중) 고른 내용이 사라지지 않게 시트를 그대로 둔다
                // Phase 149: 서버 위치를 모르면(-1) 기록은 건너뛰고 재료 처리만 한다
                val ref = CookedMenuRef(recommendationId, serverMenuIndex ?: -1)
                if (onApplyCookedUsage(ref, actions)) showCookedSheet = false
            },
            // Phase 153: 재료 처리 없이 기록만 — 추천·서버 위치를 알 때만, 시작했으면 시트를 닫는다
            canRecordOnly = CookedRecordOnly.isEnabled(
                CookedMenuRef(recommendationId, serverMenuIndex ?: -1),
                isApplying = isApplyingCookedUsage,
            ),
            onRecordOnly = {
                if (onRecordCookedOnly(CookedMenuRef(recommendationId, serverMenuIndex ?: -1))) showCookedSheet = false
            },
        )
    }
    val videoId = remember(menu.youtubeVideoId, menu.youtubeUrl) {
        TodayMenuLogic.resolveYoutubeVideoId(menu.youtubeVideoId, menu.youtubeUrl)
    }
    val youtubeLink = menu.youtubeUrl?.takeIf { TodayMenuLogic.isAllowedYoutubeUrl(it) }
    val showMissing = !fridgeOnly && menu.missingIngredients.isNotEmpty()
    // Phase 253: 실제 요리 목록에서 대신 만든 메뉴 — 양념·부재료를 적지 않아 `다 갖췄다`는 표시를 숨긴다
    val catalogFallback = remember(menu.recipeSource, menu.summary) { MenuCatalogFallback.isFallback(menu) }
    // Phase 115: 열 수 있는(안전한) 주소일 때만 링크 표시
    val recipeLink = Phase115LinkPolicy.linkOrNull(menu.recipeUrl)
    val recipeLinkLabel = MenuCatalogFallback.recipeLinkLabel(menu.recipeSource)
    // Phase 153: 요청 조건보다 긴 조리 시간이면 `40분(조건보다 김)`
    val summary = remember(menu, fridgeOnly, requestMaxCookMinutes) {
        TodayMenuLogic.menuCardSummary(
            menu = menu,
            fridgeOnly = fridgeOnly,
            cookTimeText = MenuCookTimeLabel.text(menu.cookMinutes, requestMaxCookMinutes),
            catalogFallback = catalogFallback,
        )
    }
    // Phase 143: 왜 이 메뉴인지 — `임박 재료 활용 · 두부 D-1, 우유 D-2`
    // Phase 147: 서버 이름은 냉장고 품목 이름이라 냉장고 품목 이름·D-day 로 찾는다
    // Phase 149: 서버 `reason_line`이 있으면 그 값(옛 결과는 위 규칙)
    val reasonLine = remember(menu, activeItems) { MenuReasonText.of(menu, ReasonInventoryItem.from(activeItems)) }
    val sortedAvailable = remember(menu.availableIngredients) { AvailableIngredientOrder.sort(menu.availableIngredients) }
    val dishTypeLabel = MenuDishTypeLabel.of(menu.dishType)
    // 접어도 체크 상태가 유지되도록 카드 수준에서 보관
    // Phase 269: 체크를 푼 재료 이름을 저장해 회전·스크롤 뒤에도 남긴다(추천·메뉴마다 따로, 기본은 모두 체크)
    var uncheckedMissing by rememberSaveable(recommendationId, menu.title, stateSaver = MissingSelection.Saver) {
        mutableStateOf(emptyList<String>())
    }
    val selectedMissing = MissingSelection.selected(menu.missingIngredients, uncheckedMissing) { it.name }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
    ) {
        Column {
            // 요약 행 (항상 표시)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        // Phase 222: 버튼으로 읽히게 역할을 붙인다
                        role = Role.Button,
                        onClickLabel = if (expanded) "접기" else "펼치기",
                        onClick = onToggleExpanded,
                    )
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(FreshKitchenShapes.Control)
                        .background(FreshKitchenColors.SurfaceMuted),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestaurantMenu,
                        contentDescription = null,
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(26.dp),
                    )
                    if (videoId != null) {
                        YoutubeThumbnailImage(videoId = videoId, modifier = Modifier.fillMaxSize())
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Phase 151: 제목 옆 메뉴 종류 라벨(`기타`·없음·모르는 값은 숨김)
                    // Phase 222: 큰 글씨에서는 종류 라벨을 제목 아래로 내려 제목이 폭을 다 쓴다
                    val titleStacked = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
                    val titleText: @Composable (Modifier) -> Unit = { titleModifier ->
                        Text(
                            text = menu.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                            // Phase 115: 펼치면 전체 제목
                            maxLines = if (expanded) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = titleModifier,
                        )
                    }
                    val dishTypePill: @Composable (String) -> Unit = { label ->
                        Surface(
                            shape = FreshKitchenShapes.Pill,
                            color = FreshKitchenColors.SurfaceMuted,
                            modifier = Modifier.semantics {
                                contentDescription = MenuDishTypeLabel.contentDescription(label)
                            },
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = FreshKitchenColors.TextSecondary,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    // Phase 269: 대신 고른(요리 목록) 메뉴 표시 — 종류 라벨 옆 작은 알약. 제목 폭을 줄이지 않게 제목 아래 줄에 둔다
                    val catalogPill: @Composable () -> Unit = {
                        Surface(
                            shape = FreshKitchenShapes.Pill,
                            color = FreshKitchenColors.ExpiringBg,
                            modifier = Modifier.semantics {
                                contentDescription = CatalogMenuMark.PILL_DESCRIPTION
                            },
                        ) {
                            Text(
                                text = CatalogMenuMark.PILL_LABEL,
                                style = MaterialTheme.typography.labelSmall,
                                color = FreshKitchenColors.ExpiringText,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (catalogFallback) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            titleText(Modifier)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                dishTypeLabel?.let { label -> dishTypePill(label) }
                                catalogPill()
                            }
                        }
                    } else if (titleStacked) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            titleText(Modifier)
                            dishTypeLabel?.let { label -> dishTypePill(label) }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            titleText(Modifier.weight(1f, fill = false))
                            dishTypeLabel?.let { label ->
                                Spacer(Modifier.width(6.dp))
                                dishTypePill(label)
                            }
                        }
                    }
                    Text(
                        text = summary.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                    if (reasonLine != null) {
                        Text(
                            text = reasonLine,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.ExpiringText,
                            maxLines = if (expanded) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (summary.noShoppingNeeded) {
                        Surface(shape = FreshKitchenShapes.Pill, color = FreshKitchenColors.SafeBg) {
                            Text(
                                text = "장보기 불필요",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.SafeText,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = FreshKitchenColors.TextMuted,
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (menu.summary.isNotBlank()) {
                        Text(
                            text = menu.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                    // Phase 269: 대신 고른 메뉴는 분량·만드는 법이 없다는 것을 설명 바로 아래 한 줄로 알린다
                    if (catalogFallback) {
                        Text(
                            text = CatalogMenuMark.EXPANDED_NOTE,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                    // Phase 253: 대신 만든 메뉴는 만드는 법이 레시피 링크에만 있어, 링크를 설명 바로 아래 큰 버튼으로 둔다
                    if (catalogFallback && recipeLink != null) {
                        Button(
                            onClick = { onOpenUrl(recipeLink) },
                            shape = FreshKitchenShapes.Control,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription =
                                        MenuCatalogFallback.recipeButtonDescription(menu.title, menu.recipeSource)
                                },
                        ) {
                            Text(text = recipeLinkLabel, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    // Phase 164: 메뉴 평가 (서버 위치를 알 때만)
                    // Phase 269: 카드 맨 아래에서 설명 바로 아래로 올리고, 왜 누르는지 한 줄로 알린다
                    val feedbackRef = CookedMenuRef(recommendationId, serverMenuIndex ?: -1)
                    if (MenuFeedbackPolicy.isEnabled(feedbackRef)) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MenuFeedbackRow(
                                selected = MenuFeedbackPolicy.effective(menu.feedback, menuFeedback[feedbackRef]),
                                onTap = { current, tapped -> onRateMenu(feedbackRef, current, tapped) },
                            )
                            Text(
                                text = MenuFeedbackPolicy.CAPTION,
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                        }
                    }

                    // Phase 270: 이 메뉴만 요리 목록의 다른 요리로 바꾸기(AI·하루 횟수와 무관)
                    if (replaceState != MenuReplace.ButtonState.HIDDEN) {
                        MenuReplaceSection(state = replaceState, onClick = { onReplaceMenu(feedbackRef) })
                    }

                    // 냉장고에 있는 재료 (선택 주재료 강조 칩 포함)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "냉장고에 있는 재료",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextSecondary,
                            // Phase 222: 구역 제목으로 읽힌다
                            modifier = Modifier.semantics { heading() },
                        )
                        if (menu.availableIngredients.isEmpty() && menu.usedSelectedItems.isEmpty()) {
                            Text(
                                text = "냉장고에 있는 재료를 찾지 못했어요.",
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                menu.usedSelectedItems.forEach { name ->
                                    Surface(shape = FreshKitchenShapes.Control, color = FreshKitchenColors.Primary) {
                                        Text(
                                            text = "주재료 · $name",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = FreshKitchenColors.SurfaceWhite,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                                // Phase 143: 임박 재료 먼저
                                sortedAvailable.forEach { ing ->
                                    AvailableIngredientChip(ing)
                                }
                            }
                        }
                    }

                    if (menu.pantrySeasonings.isNotEmpty()) {
                        Text(
                            text = "기본 양념: ${menu.pantrySeasonings.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }

                    if (catalogFallback) {
                        // Phase 253: 초록 `추가 장보기 없이…` 상자 대신 — 양념·부재료는 확인하지 못한 메뉴다
                        Text(
                            text = MenuCatalogFallback.SEASONING_NOTE,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    } else if (fridgeOnly) {
                        Surface(shape = FreshKitchenShapes.Control, color = FreshKitchenColors.SafeBg) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.SafeText,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "추가 장보기 없이 지금 바로 만들 수 있어요",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = FreshKitchenColors.SafeText,
                                )
                            }
                        }
                    }

                    // 부족한 재료 (냉장고 재료 전용 추천에서는 표시하지 않음)
                    if (showMissing) {
                        Column {
                            Text(
                                text = "부족한 재료",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = FreshKitchenColors.TextSecondary,
                                // Phase 222: 구역 제목으로 읽힌다
                                modifier = Modifier
                                    .padding(bottom = 4.dp)
                                    .semantics { heading() },
                            )
                            menu.missingIngredients.forEach { miss ->
                                HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                                MissingIngredientRow(
                                    ingredient = miss,
                                    checked = MissingSelection.isChecked(uncheckedMissing, miss.name),
                                    onCheckedChange = { checked ->
                                        uncheckedMissing = MissingSelection.set(uncheckedMissing, miss.name, checked)
                                    },
                                )
                            }
                            // Phase 263: 예상 금액 줄을 없앴다(마지막 구분선만 남긴다)
                            HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                        }

                        OutlinedButton(
                            onClick = {
                                val names = selectedMissing.map { it.name }
                                onAddMissingToShopping(recommendationId, menu.title, selectedMissing) {
                                    // Phase 72: 추가한 재료는 선택을 풀어 다시 눌러도 중복 추가되지 않게 한다
                                    uncheckedMissing = MissingSelection.uncheckAll(uncheckedMissing, names)
                                }
                            },
                            // Phase 72: 추가 중에는 다시 누를 수 없다
                            enabled = selectedMissing.isNotEmpty() && !isAddingMissing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 46.dp),
                            shape = FreshKitchenShapes.Control,
                            border = BorderStroke(
                                1.dp,
                                if (selectedMissing.isNotEmpty() && !isAddingMissing) {
                                    FreshKitchenColors.Primary
                                } else {
                                    FreshKitchenColors.BorderSubtle
                                },
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AddShoppingCart,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "부족 재료 ${selectedMissing.size}개 장보기에 추가",
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    // Phase 144: 요리한 뒤 쓴 재료를 한 번에 정리
                    OutlinedButton(
                        onClick = { showCookedSheet = true },
                        enabled = !isApplyingCookedUsage,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp),
                        shape = FreshKitchenShapes.Control,
                        border = BorderStroke(1.dp, FreshKitchenColors.Primary),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(text = CookedMenuUsage.BUTTON_LABEL, fontWeight = FontWeight.Bold)
                    }

                    // Phase 143: 레시피·영상은 맨 아래
                    // Phase 214: 메뉴를 글로 공유(제목·시간·부족한 재료·레시피 주소)
                    val shareContext = LocalContext.current
                    TextButton(
                        onClick = {
                            val text = MenuShareText.build(
                                title = menu.title,
                                cookMinutes = menu.cookMinutes,
                                missingNames = menu.missingIngredients.map { it.name },
                                link = recipeLink ?: Phase115LinkPolicy.linkOrNull(menu.youtubeUrl),
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            runCatching {
                                shareContext.startActivity(Intent.createChooser(send, MenuShareText.CHOOSER_TITLE))
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = null,
                            tint = FreshKitchenColors.Primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = MenuShareText.LABEL,
                            color = FreshKitchenColors.Primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    // Phase 253: 대신 만든 메뉴는 위의 큰 버튼 하나만 보인다(두 번 보이지 않게)
                    if (recipeLink != null && !catalogFallback) {
                        Row(
                            modifier = Modifier
                                // Phase 94: 링크 행 터치 영역 48dp
                                .minimumInteractiveComponentSize()
                                .clip(FreshKitchenShapes.Control)
                                .clickable(role = Role.Button) { onOpenUrl(recipeLink) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                // Phase 253: 출처가 `… 검색`이면 `…에서 레시피 찾기`
                                text = recipeLinkLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = FreshKitchenColors.Primary,
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = null,
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }

                    // Phase 143: 유튜브는 한 줄(64dp 썸네일 + `유튜브 영상 보기`) → 인앱 플레이어, ID 없으면 외부 링크
                    if (videoId != null) {
                        YoutubeCompactRow(
                            videoId = videoId,
                            title = menu.youtubeTitle,
                            onPlay = { onPlayVideo(videoId, menu.youtubeTitle) },
                        )
                    } else if (youtubeLink != null) {
                        YoutubeExternalLinkButton(onClick = { onOpenUrl(youtubeLink) })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AvailableIngredientChip(ing: AvailableIngredient) {
    val qtyText = if (ing.fridgeQuantity != null && !ing.fridgeUnit.isNullOrBlank()) {
        val formatted = if (ing.fridgeQuantity % 1.0 == 0.0) {
            ing.fridgeQuantity.toInt().toString()
        } else {
            ing.fridgeQuantity.toString()
        }
        "보유 $formatted${ing.fridgeUnit}"
    } else {
        // Phase 253: 분량을 모를 때의 기본값(`적당량`)은 보이지 않는다
        MenuCatalogFallback.visibleAmount(ing.requiredAmount)
    }
    val dDayText = ing.daysUntilExpiry?.let { d ->
        when {
            d < 0 -> "만료"
            d == 0 -> "D-Day"
            else -> "D-$d"
        }
    }
    val isUrgent = ing.daysUntilExpiry != null && ing.daysUntilExpiry <= 3
    // Phase 161: 큰 글씨(1.3배~)에서는 보유량·D-day·`양 부족 가능`을 이름 아래 줄로 내린다.
    // 한 줄에 두면 이 글자들이 먼저 자리를 차지해 이름이 한 글자 폭으로 눌려 `두…`처럼 잘렸다.
    val stacked = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
    val nameText: @Composable (Modifier) -> Unit = { nameModifier ->
        Text(
            text = ing.name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (isUrgent) FreshKitchenColors.ExpiringText else FreshKitchenColors.TextPrimary,
            // Phase 115: 긴 재료 이름이 수량·D-day 를 밀어내지 않게 말줄임
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = nameModifier,
        )
    }
    val detailTexts: @Composable () -> Unit = {
        if (qtyText != null) {
            Text(
                text = qtyText,
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextSecondary,
            )
        }
        if (dDayText != null) {
            Text(
                text = dDayText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (isUrgent) FreshKitchenColors.ExpiringText else FreshKitchenColors.TextSecondary,
            )
        }
        // Phase 151: 서버가 양이 모자랄 수 있다고 본 재료(경고 톤, 오류 빨강 아님)
        if (InsufficientIngredientLabel.isShown(ing)) {
            Text(
                text = InsufficientIngredientLabel.LABEL,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = FreshKitchenColors.ExpiringText,
            )
        }
    }

    Surface(
        shape = FreshKitchenShapes.Control,
        color = if (isUrgent) FreshKitchenColors.ExpiringBg else FreshKitchenColors.SurfaceMuted,
    ) {
        if (stacked) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                nameText(Modifier)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { detailTexts() }
            }
        } else {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                nameText(Modifier.weight(1f, fill = false))
                detailTexts()
            }
        }
    }
}

/**
 * Phase 41: 부족 재료 한 행(체크박스·이름·필요량).
 * Phase 263: 가격(최저가·매장별 목록)을 없앴다 — 행을 눌러 펼치는 것도 없다.
 */
@Composable
private fun MissingIngredientRow(
    ingredient: MissingIngredient,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = CheckboxDefaults.colors(
                checkedColor = FreshKitchenColors.Primary,
            ),
            // Phase 94: 어떤 재료의 체크박스인지 읽히게 한다
            modifier = Modifier.semantics { contentDescription = "${ingredient.name} 장보기 선택" },
        )
        Text(
            text = listOf(ingredient.name, ingredient.requiredAmount)
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
            color = FreshKitchenColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Phase 270: `냉장고 재료로 만들 수 있는 요리`. 제목 줄(48dp 이상)을 누르면 펼치고 접는다. 펼치면 설명 한 줄,
 * 후보 칩(줄바꿈, `떡국 · 20분 · +떡`), 불러오는 중·없음·오류(`다시 불러오기`) 안내, `고른 N개로 메뉴 만들기` 버튼.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CatalogPickSection(
    state: CatalogPickState,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleCandidate: (String) -> Unit,
    onCreate: () -> Unit,
    onReload: () -> Unit,
    createEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(
                        onClickLabel = if (expanded) CatalogPick.COLLAPSE_DESCRIPTION else CatalogPick.EXPAND_DESCRIPTION,
                        role = Role.Button,
                        onClick = onToggleExpanded,
                    )
                    // Phase 272: 펼침·접힘 상태를 읽어 준다
                    .semantics {
                        stateDescription = if (expanded) CatalogPick.EXPANDED_STATE else CatalogPick.COLLAPSED_STATE
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = CatalogPick.TITLE,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = FreshKitchenColors.TextSecondary,
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier.padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = CatalogPick.EXPLANATION,
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )
                    val candidates = state.candidates
                    if (state.isLoading || (candidates == null && state.loadError == null)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = FreshKitchenColors.TextMuted,
                            )
                            Text(
                                text = CatalogPick.LOADING,
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextSecondary,
                            )
                        }
                    } else if (state.loadError != null) {
                        Text(
                            text = state.loadError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(
                            onClick = onReload,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(text = CatalogPick.RELOAD_LABEL, textAlign = TextAlign.Center)
                        }
                    } else if (candidates.isNullOrEmpty()) {
                        Text(
                            text = CatalogPick.EMPTY,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                    if (!candidates.isNullOrEmpty() && state.loadError == null) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            candidates.forEach { candidate ->
                                key(candidate.title) {
                                    val chipSelected = candidate.title in state.selected
                                    // Phase 272: 여러 개를 고르는 칩 — 체크 상자로 읽히게 하고, 만드는 중·오늘 횟수 끝이면 고를 수 없다
                                    Surface(
                                        shape = FreshKitchenShapes.Control,
                                        color = if (chipSelected) FreshKitchenColors.Primary else FreshKitchenColors.SurfaceSubtle,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(FreshKitchenShapes.Control)
                                            .toggleable(
                                                value = chipSelected,
                                                enabled = CatalogPick.chipsEnabled(state),
                                                role = Role.Checkbox,
                                                onValueChange = { onToggleCandidate(candidate.title) },
                                            )
                                            .semantics { contentDescription = CatalogPick.chipDescription(candidate) },
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = CatalogPick.chipLabel(candidate),
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (chipSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (chipSelected) Color.White else FreshKitchenColors.TextPrimary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (state.limitHint) {
                        Text(
                            text = CatalogPick.LIMIT_HINT,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    state.inlineMessage?.let { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (!candidates.isNullOrEmpty() && state.loadError == null) {
                        Button(
                            onClick = onCreate,
                            enabled = createEnabled,
                            shape = FreshKitchenShapes.Control,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                                contentColor = Color.White,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            if (state.isCreating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = FreshKitchenColors.TextMuted,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                text = if (state.isCreating) CatalogPick.CREATING_LABEL else CatalogPick.buttonLabel(state.selected.size),
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Phase 270: 펼친 카드의 `이 메뉴 말고 다른 요리로` 버튼(48dp 이상, 글이 길면 줄바꿈)과 그 아래 안내 한 줄.
 * 바꾸는 중이면 버튼을 끄고 작은 진행 표시 + `바꾸는 중이에요…`, 더 바꿀 수 없으면 꺼 둔다.
 */
@Composable
internal fun MenuReplaceSection(state: MenuReplace.ButtonState, onClick: () -> Unit) {
    val busy = state == MenuReplace.ButtonState.BUSY
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(
            onClick = onClick,
            enabled = state == MenuReplace.ButtonState.ENABLED,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = FreshKitchenColors.Primary),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = FreshKitchenColors.TextMuted,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = if (busy) MenuReplace.BUSY_LABEL else MenuReplace.BUTTON_LABEL,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        Text(
            text = MenuReplace.CAPTION,
            style = MaterialTheme.typography.bodySmall,
            color = FreshKitchenColors.TextMuted,
        )
    }
}

/**
 * Phase 164: 펼친 카드의 `👍 좋아요`·`👎 별로예요` 토글(48dp, 선택 상태 색·`selected` 의미 정보).
 * 고른 버튼을 다시 누르면 취소한다. 큰 글씨(1.3배 이상)면 세로로 쌓는다.
 */
@Composable
internal fun MenuFeedbackRow(
    selected: MenuRating?,
    onTap: (current: MenuRating?, tapped: MenuRating) -> Unit,
) {
    val stacked = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
    val buttons: @Composable (Modifier) -> Unit = { mod ->
        for (rating in MenuRating.entries) {
            val isSelected = selected == rating
            val label = MenuFeedbackPolicy.label(rating)
            OutlinedButton(
                onClick = { onTap(selected, rating) },
                modifier = mod
                    .heightIn(min = MenuFeedbackPolicy.MIN_TOUCH_DP.dp)
                    .semantics {
                        this.selected = isSelected
                        stateDescription = MenuFeedbackPolicy.stateDescription(isSelected)
                    },
                colors = if (isSelected) {
                    ButtonDefaults.outlinedButtonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    )
                } else {
                    ButtonDefaults.outlinedButtonColors(contentColor = FreshKitchenColors.Primary)
                },
            ) {
                Text(
                    text = label,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
    if (stacked) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            buttons(Modifier.weight(1f))
        }
    }
}
