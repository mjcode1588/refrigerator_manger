package com.fridge.manager.ui.screens

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.runtime.key
import com.fridge.manager.ui.main.ItemHistoryState
import com.fridge.manager.ui.main.ItemHistory
import com.fridge.manager.ui.main.InventorySortMode
import com.fridge.manager.ui.main.DetailAddToShopping
import androidx.compose.material.icons.outlined.ShoppingCart
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import com.fridge.manager.ui.components.InitialListLoadingRow
import com.fridge.manager.ui.main.InitialListLoading
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.KeyboardType
import kotlin.math.roundToInt
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.LocalDrink
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SetMeal
import androidx.compose.material.icons.outlined.SoupKitchen
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TakeoutDining
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Kitchen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.activity.compose.BackHandler
import com.fridge.manager.ui.main.RestoredFilterGuard
import com.fridge.manager.ui.main.HouseholdScopedFilters
import com.fridge.manager.ui.main.InventoryQueryScroll
import com.fridge.manager.ui.main.PinnedHeaderPolicy
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.ImageCompressor
import com.fridge.manager.core.media.ImageSampleSize
import com.fridge.manager.core.media.RemoteImageCache
import com.fridge.manager.core.media.RemoteImageLoader
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.item.ConsumePreset
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.AiItemImportSection
import com.fridge.manager.ui.components.ItemEditBottomSheet
import com.fridge.manager.ui.components.StorageLocationManagementBottomSheet
import com.fridge.manager.ui.components.effectiveCategories
import com.fridge.manager.ui.components.resolveCategoryVisual
import com.fridge.manager.ui.components.resolveLocationIconVector
import com.fridge.manager.ui.components.toVisual
import com.fridge.manager.ui.main.SingleLotConsume
import com.fridge.manager.ui.main.UrgentChipCount
import com.fridge.manager.ui.main.LotActionKeys
import com.fridge.manager.ui.main.RegisterInputRules
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.main.ItemActionKeys
import com.fridge.manager.ui.main.ConsumeAmountPlan
import com.fridge.manager.ui.main.InventoryHouseholdRename
import com.fridge.manager.ui.main.InventorySearch
import com.fridge.manager.ui.main.DiscardConfirmTarget
import com.fridge.manager.ui.main.ExpiringOpenTracker
import com.fridge.manager.ui.main.InventoryFilterSelection
import com.fridge.manager.ui.main.InventoryItemOrder
import com.fridge.manager.ui.main.InventoryLotChips
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.ConsumePresetChipLayout
import com.fridge.manager.ui.main.ExpiryBadgeSpeech
import com.fridge.manager.ui.main.Phase130A11y
import com.fridge.manager.ui.main.ZoneTabScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import com.fridge.manager.ui.main.QuantityStepDecision
import com.fridge.manager.ui.main.MinusConsumeAmount
import com.fridge.manager.ui.main.RestoredSheetTarget
import com.fridge.manager.ui.main.InventorySection
import com.fridge.manager.ui.main.InventorySectionFolding
import com.fridge.manager.ui.main.InventorySections
import com.fridge.manager.ui.main.SheetTargetPresence
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenMotion
import com.fridge.manager.ui.theme.FreshKitchenShapes
import okhttp3.OkHttpClient
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.reflect.KProperty

val LocalOkHttpClient = staticCompositionLocalOf<OkHttpClient?> { null }

private enum class ExpiryQuickFilter(val label: String) {
    ALL("보관 상태"),
    EXPIRING("임박 품목"),
    EXPIRED("만료 품목"),
}

internal fun resolveLocationVector(loc: StorageLocationNode): ImageVector =
    resolveLocationIconVector(loc)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun InventoryScreen(
    households: List<HouseholdInfo>,
    currentHouseholdId: Long?,
    categories: List<HouseholdCategory>,
    locationsTree: List<StorageLocationNode>,
    flatLocations: List<StorageLocationNode>,
    items: List<FoodItem>,
    /** Phase 98: 지금 가구의 목록을 로컬 DB에서 읽었으면 그 id들, 아직이면 `null`(복원된 시트 대상 정리용). */
    loadedItemIds: Set<Long>? = null,
    expiringOnlyInitial: Boolean,
    /** Phase 100: 알림을 다시 눌러 연 요청 번호. 바뀌면 `임박` 필터를 다시 켠다. */
    expiringOpenRequest: Int = 0,
    isRefreshing: Boolean = false,
    syncError: String? = null,
    onRefresh: () -> Unit = {},
    onSwitchHousehold: (Long) -> Unit,
    onUpdateHouseholdName: (String) -> Unit,
    // Phase 114: 성공했을 때만 창을 닫는다. Phase 116: 결과는 콜백 대신 뷰모델의 저장 상태([saveState])로 받는다
    onCreateLocation: (
        parentId: Long?,
        name: String,
        storageType: String,
        icon: String?,
    ) -> Unit,
    onUpdateLocation: (
        locationId: Long,
        parentId: Long?,
        changeParent: Boolean,
        name: String?,
        storageType: String?,
        icon: String?,
    ) -> Unit,
    onSwapLocationOrder: (StorageLocationNode, StorageLocationNode) -> Unit,
    // Phase 88: 마지막 인자는 `409 LOCATION_NOT_EMPTY` 때 삭제 방식을 다시 고르게 하는 콜백
    onDeleteLocation: (locationId: Long, strategy: String, moveToLocationId: Long?, onNotEmpty: () -> Unit) -> Unit,
    isReorderingLocations: Boolean = false,
    // Phase 116: 저장 진행 중 표시·결과(회전 뒤에도 저장 버튼을 막고 결과로 창을 닫음)
    saveState: SaveRequestUiState = SaveRequestUiState.Empty,
    // Phase 30: 품목 등록은 `등록` 탭 페이지에서 한다. 인자는 현재 선택된 보관 장소(기본값 전달용).
    onOpenAddItem: (Long?) -> Unit,
    // Phase 92: 결과 콜백 — 성공이면 `null`, 실패면 사용자 문구
    onUpdateItem: (
        itemId: Long,
        request: UpdateItemRequest,
        newPhotos: CompressedItemPhotos?,
        onResult: (error: String?) -> Unit,
    ) -> Unit,
    onAdjustQuantity: (FoodItem, Double) -> Unit,
    onMoveItem: (itemId: Long, newLocationId: Long) -> Unit,
    onConsumeItem: (itemId: Long, amount: Double?, remainingQuantity: Double?, note: String?) -> Unit,
    onDiscardItem: (Long) -> Unit,
    // Phase 208: 상세 창 `장보기에 추가`(남아 있는 품목도 미리 장보기에 넣는다)
    onAddItemToShopping: ((FoodItem) -> Unit)? = null,
    // Phase 217: 상세 창 `이 품목 기록`
    itemHistory: ItemHistoryState? = null,
    onLoadItemHistory: ((Long) -> Unit)? = null,
    onClearItemHistory: () -> Unit = {},
    // Phase 220: 상세 창 `장보기에 추가`의 결과(품목 이름, 문구) — 창이 스낵바를 가려 창 안에 보인다
    addToShoppingNote: Pair<String, String>? = null,
    // Phase 154: 수정 창 `잘못 등록했어요 · 삭제`
    onDeleteItem: ((Long) -> Unit)? = null,
    // Phase 36: 상세 시트 묶음 작업 (null 이면 묶음 섹션 숨김)
    lotCallbacks: ItemLotCallbacks? = null,
    onOpenProfile: () -> Unit = {},
    // Phase 253: 이 가구의 목록을 아직 한 번도 읽지 않았으면 `비어 있어요` 대신 `불러오는 중` 을 보인다.
    // ([loadedItemIds] 는 기본값이 `null` 이라 따로 받는다 — 기본값은 `다 읽음`)
    isInitialLoading: Boolean = false,
) {
    val availableCategories = remember(categories) { effectiveCategories(categories) }
    // Phase 53: 가구를 바꾸면 이전 가구의 보관 장소·카테고리·검색 필터를 초기화한다
    // Phase 253: 다른 탭에 다녀오거나 화면을 돌려도 고른 필터를 유지한다(가구를 바꾸면 지금처럼 초기화).
    // 장소·카테고리가 지워졌으면 아래(Phase 110)에서 `전체`로 푼다
    // Phase 255: 앱이 종료됐다 되살아난 첫 화면에서는 가구 id 가 아직 없다(`null`). 그 값을 키로 쓰면 가구가 정해지는
    // 순간 키가 바뀌어 되살린 필터가 버려지므로, 필터를 고른 가구를 함께 저장해 두고 그동안에는 그 가구를 키로 쓴다
    var filterOwnerId by rememberSaveable { mutableStateOf<Long?>(null) }
    val filterHouseholdId = HouseholdScopedFilters.owner(filterOwnerId, currentHouseholdId)
    if (filterOwnerId != filterHouseholdId) filterOwnerId = filterHouseholdId
    var selectedLocationId by rememberSaveable(filterHouseholdId) { mutableStateOf<Long?>(null) }
    var includeSubLocations by rememberSaveable(filterHouseholdId) { mutableStateOf(true) }
    var searchQuery by rememberSaveable(filterHouseholdId) { mutableStateOf("") }
    // Phase 110: 가구가 바뀌면 `임박`도 해제한다. 알림으로 연 요청은 그 가구에서만 켠다(Phase 100 흐름 유지)
    // Phase 185: 다른 탭에 다녀오면 이 화면이 다시 만들어진다. 이미 처리한 알림 열기 요청을 새 요청으로 보고 `임박`을
    // 다시 켜지 않도록, 처리한 요청(추적기)과 마지막으로 반영한 입력 값을 탭 상태에 저장한다.
    val expiringOpenTracker = rememberSaveable(
        saver = listSaver(save = { it.snapshot() }, restore = { ExpiringOpenTracker.restore(it) }),
    ) { ExpiringOpenTracker() }
    var appliedExpiringInputs by rememberSaveable { mutableStateOf<String?>(null) }
    // Phase 253: 저장해 둔 값보다 아래의 새 알림 열기 요청이 먼저다(요청이 바뀌었을 때만 덮어씀)
    var expiryFilter by rememberSaveable(filterHouseholdId) { mutableStateOf(ExpiryQuickFilter.ALL) }
    val expiringInputs = ExpiringOpenTracker.inputsKey(expiringOnlyInitial, expiringOpenRequest, currentHouseholdId)
    // Phase 255: 가구가 아직 없으면 기다린다(되살아난 첫 화면에서 저장해 둔 `임박` 필터를 풀지 않게)
    if (currentHouseholdId != null && appliedExpiringInputs != expiringInputs) {
        appliedExpiringInputs = expiringInputs
        val expiring = expiringOpenTracker.initialExpiring(expiringOnlyInitial, expiringOpenRequest, currentHouseholdId)
        expiryFilter = if (expiring) ExpiryQuickFilter.EXPIRING else ExpiryQuickFilter.ALL
    }
    var selectedCategory by rememberSaveable(filterHouseholdId) { mutableStateOf<String?>(null) }
    // Phase 110: 선택한 장소·카테고리가 지워졌으면 선택을 푼다(목록이 비고 아무 칩도 선택 안 된 상태 방지)
    // Phase 254: 앱이 종료됐다가 되살아나면 첫 화면에서는 장소·카테고리를 아직 읽지 못해 비어 있다. 이때 풀면
    // 되살린 필터가 사라지므로, 한 번이라도 읽은 뒤에만 지워졌는지 본다([RestoredFilterGuard]).
    var locationsLoadedOnce by remember(currentHouseholdId) { mutableStateOf(false) }
    if (!locationsLoadedOnce && flatLocations.isNotEmpty()) locationsLoadedOnce = true
    var categoriesLoadedOnce by remember(currentHouseholdId) { mutableStateOf(false) }
    if (!categoriesLoadedOnce && categories.isNotEmpty()) categoriesLoadedOnce = true
    LaunchedEffect(selectedLocationId, flatLocations, locationsLoadedOnce) {
        val kept = RestoredFilterGuard.resolve(selectedLocationId, flatLocations.map { it.id }, locationsLoadedOnce)
        if (kept != selectedLocationId) selectedLocationId = kept
    }
    LaunchedEffect(selectedCategory, availableCategories, categoriesLoadedOnce) {
        // 기본 카테고리(가구가 따로 만들지 않았을 때 쓰는 목록)에 있는 선택은 읽기 전에도 그대로 둔다
        val kept = RestoredFilterGuard.resolve(selectedCategory, availableCategories.map { it.code }, categoriesLoadedOnce)
        if (kept != selectedCategory) selectedCategory = kept
    }
    // Phase 215: 기한순·이름순·최근 등록순
    var sortMode by rememberSaveable { mutableStateOf(InventorySortMode.EXPIRY) }
    var showTreeManager by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var searchOpen by rememberSaveable(filterHouseholdId) { mutableStateOf(false) }
    // Phase 254: 검색 아이콘을 눌러 열었을 때만 입력칸에 초점을 주고 키보드를 연다. 저장하지 않는 값이라
    // 회전·탭 복귀로 되살아난 검색칸은 키보드를 갑자기 띄우지 않는다
    var focusSearchOnOpen by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    val searchKeyboard = LocalSoftwareKeyboardController.current
    // Phase 254: 뒤로 가기로 검색을 닫는다(`닫기` 버튼과 같게 검색어도 비움). 키보드가 떠 있으면 시스템이 먼저
    // 키보드를 내리고, 그다음 뒤로 가기에 닫힌다
    BackHandler(enabled = searchOpen) {
        searchOpen = false
        searchQuery = ""
    }
    // Phase 140: 회전·복원에도 이름 변경 창과 입력을 유지한다
    var showEditHouseholdNameDialog by rememberSaveable { mutableStateOf(false) }
    var showHouseholdMenu by remember { mutableStateOf(false) }
    var moveTargetItem by remember { mutableStateOf<FoodItem?>(null) }
    // Phase 79: 수정 시트도 상세 시트처럼 id 만 기억하고 최신 목록에서 품목을 다시 찾는다
    // Phase 92: 회전·프로세스 종료 뒤에도 열린 수정·상세 시트를 유지한다(id 만 저장)
    var editTargetItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editTargetItem = remember(items, editTargetItemId) {
        editTargetItemId?.let { id -> items.find { it.id == id } }
    }
    // Phase 110: 폐기 확인 창은 id 만 기억하고 지금 목록에서 다시 찾는다(그사이 다른 구성원이 처리하면 닫음)
    // Phase 140: id 라 회전·복원에도 저장한다
    var discardTargetItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    val discardTargetItem = remember(items, discardTargetItemId) {
        DiscardConfirmTarget.resolve(discardTargetItemId, items)
    }
    // Phase 92: 상세 시트 `−`로 수량이 0 이하가 될 때 먼저 묻는다
    var consumeAllConfirmItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    // Phase 136: `−`를 눌렀을 때 화면에 보이던 수량 — 확인하면 이만큼만 소비한다(그사이 더해진 묶음은 남김)
    var consumeAllConfirmAmount by rememberSaveable { mutableStateOf<Double?>(null) }
    // Phase 92: 수정 시트 저장 중 표시·실패 문구(성공했을 때만 시트를 닫는다)
    // Phase 140: 화면 상태 대신 뷰모델 저장 추적(`item-update:<id>`)을 시트가 직접 읽는다([saveState])
    var detailTargetItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    val detailTargetItem = remember(items, detailTargetItemId) {
        detailTargetItemId?.let { id -> items.find { it.id == id } }
    }
    val currentHouseholdName = households.find { it.id == currentHouseholdId }?.name ?: "우리집 냉장고"
    // Phase 101: 이름 변경은 방장만(서버 `403`). 역할을 모르면 구성원으로 본다(Phase 93 규칙)
    val currentHouseholdRole = households.find { it.id == currentHouseholdId }?.role
    val renameEntry = InventoryHouseholdRename.entry(currentHouseholdRole)
    val hasActiveFilters = selectedLocationId != null ||
        selectedCategory != null ||
        expiryFilter != ExpiryQuickFilter.ALL ||
        searchQuery.isNotBlank()

    val totalCount = items.size
    val rootLocations = remember(locationsTree, flatLocations) {
        if (locationsTree.isNotEmpty()) locationsTree else flatLocations.filter { it.parentId == null }
    }
    val locationNameMap = remember(flatLocations) {
        flatLocations.associate { it.id to it.name }
    }

    val allowedLocationIds = remember(selectedLocationId, includeSubLocations, flatLocations) {
        if (selectedLocationId == null) {
            null
        } else if (!includeSubLocations) {
            setOf(selectedLocationId!!)
        } else {
            collectDescendantIds(selectedLocationId!!, flatLocations)
        }
    }

    val filteredItems = remember(
        items,
        searchQuery,
        expiryFilter,
        selectedCategory,
        allowedLocationIds,
        sortMode,
    ) {
        items.filter { item ->
            // Phase 92: 검색어 앞뒤 공백은 무시한다
            val matchesQuery = InventorySearch.matches(searchQuery, item.name, item.memo)
            val matchesExpiry = when (expiryFilter) {
                ExpiryQuickFilter.ALL -> true
                ExpiryQuickFilter.EXPIRING -> item.expiryState in listOf(
                    ExpiryState.EXPIRED,
                    ExpiryState.TODAY,
                    ExpiryState.EXPIRING_SOON,
                )
                ExpiryQuickFilter.EXPIRED -> item.expiryState == ExpiryState.EXPIRED
            }
            val matchesCat = selectedCategory == null || item.category == selectedCategory
            val matchesLoc = allowedLocationIds == null || item.locationId in allowedLocationIds
            matchesQuery && matchesExpiry && matchesCat && matchesLoc
        }.let { list ->
            // Phase 110: 이름순은 NFC + 한국어 정렬 규칙, 같으면 id. 기한순의 같은 기한도 같은 규칙
            InventoryItemOrder.sort(list, sortMode)
        }
    }
    // Phase 200: `임박·만료 N` 은 지금 고른 장소·카테고리·검색 안에서 센다(칩을 눌렀을 때 보이는 줄 수와 같게).
    // 예전에는 전체 기준이라 장소를 고른 채 누르면 숫자와 목록이 달랐다.
    val urgentCount = remember(items, searchQuery, selectedCategory, allowedLocationIds) {
        UrgentChipCount.count(
            items = items,
            inScope = { item ->
                InventorySearch.matches(searchQuery, item.name, item.memo) &&
                    (selectedCategory == null || item.category == selectedCategory) &&
                    (allowedLocationIds == null || item.locationId in allowedLocationIds)
            },
            stateOf = { it.expiryState },
        )
    }
    // Phase 255: 보이는 조건(장소·카테고리·기한·정렬·검색어)이 실제로 바뀌면 목록을 맨 위로 올린다. 검색 줄과 칩이
    // 고정돼 있어 아래쪽을 보다가도 바꿀 수 있는데, 보던 자리에 그대로 있으면 결과의 가운데부터 보였다.
    // 직전 조건을 탭 상태에 저장해 비교하므로 탭 복귀·회전(조건 같음)에는 보던 자리를 지키고, 알림으로 `임박`이
    // 켜진 채 되살아나면(조건 다름) 맨 위에서 시작한다. 목록 상태도 지금까지처럼 탭 상태에 저장된다
    val inventoryListState = rememberLazyListState()
    var lastQueryKey by rememberSaveable { mutableStateOf<String?>(null) }
    val queryKey = InventoryQueryScroll.key(
        householdId = currentHouseholdId,
        locationId = selectedLocationId,
        includeSubLocations = includeSubLocations,
        category = selectedCategory,
        expiryFilter = expiryFilter.name,
        sortMode = sortMode,
        searchQuery = searchQuery,
    )
    LaunchedEffect(queryKey) {
        if (queryKey == null) return@LaunchedEffect
        val scroll = InventoryQueryScroll.shouldScrollToTop(lastQueryKey, queryKey)
        lastQueryKey = queryKey
        if (scroll) inventoryListState.requestScrollToItem(0)
    }
    // Phase 255: 화면이 낮으면(가로 화면·창 나눠 쓰기) 제목·검색 줄과 장소 칩을 고정하지 않고 목록의 첫 칸으로 넣는다
    val pinHeader = PinnedHeaderPolicy.shouldPin(LocalConfiguration.current.screenHeightDp, LocalDensity.current.fontScale)
    // Phase 172: 접은 장소(가구를 바꾸면 모두 펼침). 회전·복원에도 유지한다
    var collapsedSections by rememberSaveable(filterHouseholdId) { mutableStateOf(emptyList<String>()) }
    // Phase 167: `전체`에서는 품목이 든 장소별로 머리글과 카드를 나눈다. 장소를 고르면 한 묶음(머리글 없음)
    val showSectionHeaders = selectedLocationId == null
    val sections = remember(filteredItems, showSectionHeaders, flatLocations) {
        if (showSectionHeaders) {
            InventorySections.group(filteredItems, flatLocations)
        } else {
            listOf(InventorySection(null, null, filteredItems))
        }
    }

    Scaffold(
        containerColor = FreshKitchenColors.CanvasBackground,
        floatingActionButton = {
            if (flatLocations.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { onOpenAddItem(selectedLocationId) },
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                    shape = FreshKitchenShapes.Pill,
                    icon = {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                        )
                    },
                    text = {
                        Text("품목 추가", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    },
                )
            }
        },
    ) { padding ->
        val pullToRefreshState = rememberPullToRefreshState()
        LaunchedEffect(isRefreshing) {
            if (!isRefreshing) {
                pullToRefreshState.snapTo(0f)
            }
        }
        // Phase 254: 제목·검색 줄과 장소 칩은 목록 밖에 고정한다(장보기 Phase 248 과 같은 구조). 목록 안의 칸일 때는
        // 내리면 검색·장소 칩이 화면 밖으로 나가고, 동기화 배너가 사이에 끼어들면 칩과 품목 줄이 아래로 밀렸다.
        // 배너·품목은 목록 안에 그대로 둔다(배너가 생겨도 칩은 움직이지 않음, 장소 머리글은 고정 구역 바로 아래에 붙음).
        // Phase 255: 고정 구역의 내용은 한 번만 적고, 화면이 충분히 높으면 목록 위에 고정하고 낮으면(가로 화면 등)
        // 목록의 첫 칸으로 넣어 함께 움직이게 한다([PinnedHeaderPolicy])
        val headerTopBar: @Composable () -> Unit = {
                // 1. Ultra-Simple Single-Line Top Bar (Household Switcher + Search + Filter/Manage)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (searchOpen) {
                        // Phase 254: 방금 아이콘으로 열었으면 바로 입력할 수 있게 초점을 준다(한 번만)
                        LaunchedEffect(Unit) {
                            if (focusSearchOnOpen) {
                                focusSearchOnOpen = false
                                searchFocusRequester.requestFocus()
                                searchKeyboard?.show()
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 8.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = FreshKitchenColors.SurfaceWhite,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.TextMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                                Box(modifier = Modifier.weight(1f)) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = "식재료 이름 검색",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = FreshKitchenColors.TextMuted,
                                        )
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                            color = FreshKitchenColors.TextPrimary,
                                        ),
                                        cursorBrush = SolidColor(FreshKitchenColors.Primary),
                                        // Phase 92: 라벨 없는 입력칸에 이름을 붙인다
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(searchFocusRequester)
                                            .semantics { contentDescription = "식재료 이름 검색" },
                                    )
                                }
                                // Phase 110: 버튼 역할·48dp 누름 영역
                                TextButton(
                                    onClick = {
                                        searchOpen = false
                                        searchQuery = ""
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                    modifier = Modifier.minimumInteractiveComponentSize(),
                                ) {
                                    Text(
                                        text = "닫기",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = FreshKitchenColors.TextSecondary,
                                    )
                                }
                            }
                        }
                    } else {
                        Box(modifier = Modifier.weight(1f)) {
                            Row(
                                // Phase 130: 48dp 누름 영역·버튼 역할·누름 안내
                                modifier = Modifier
                                    .heightIn(min = Phase130A11y.MIN_TOUCH_TARGET_DP.dp)
                                    .clip(FreshKitchenShapes.Control)
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = Phase130A11y.HOUSEHOLD_MENU_CLICK_LABEL,
                                    ) { showHouseholdMenu = true }
                                    .padding(vertical = 4.dp, horizontal = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = currentHouseholdName,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = FreshKitchenColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = "냉장고 전환 또는 이름 수정",
                                    tint = FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = showHouseholdMenu,
                                onDismissRequest = { showHouseholdMenu = false },
                            ) {
                                households.forEach { hh ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = hh.name,
                                                fontWeight = if (hh.id == currentHouseholdId) FontWeight.Bold else FontWeight.Normal,
                                            )
                                        },
                                        // Phase 31: 문자 기호(✓) 대신 체크 아이콘으로 현재 가구 표시
                                        trailingIcon = if (hh.id == currentHouseholdId) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Outlined.Check,
                                                    contentDescription = "현재 가구",
                                                    tint = FreshKitchenColors.Primary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            showHouseholdMenu = false
                                            if (hh.id != currentHouseholdId) {
                                                onSwitchHousehold(hh.id)
                                            }
                                        },
                                    )
                                }
                                HorizontalDivider(thickness = 0.5.dp, color = FreshKitchenColors.BorderSubtle)
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.Edit,
                                            contentDescription = null,
                                            tint = if (renameEntry.enabled) {
                                                FreshKitchenColors.Primary
                                            } else {
                                                FreshKitchenColors.TextMuted
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    text = {
                                        Column {
                                            Text("냉장고 이름 수정")
                                            renameEntry.hint?.let { hint ->
                                                Text(
                                                    text = hint,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = FreshKitchenColors.TextMuted,
                                                )
                                            }
                                        }
                                    },
                                    // Phase 101: 구성원에게는 비활성 + `방장만 변경할 수 있어요`
                                    enabled = renameEntry.enabled,
                                    onClick = {
                                        showHouseholdMenu = false
                                        if (renameEntry.enabled) showEditHouseholdNameDialog = true
                                    },
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            // Phase 110: 누름 영역 48dp(아이콘 크기는 그대로)
                            IconButton(
                                onClick = {
                                    focusSearchOnOpen = true
                                    searchOpen = true
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = "검색",
                                    tint = FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            IconButton(
                                onClick = { showFilterSheet = true },
                                modifier = Modifier.size(48.dp),
                            ) {
                                // Phase 110: 누름 영역은 48dp, 강조 배경은 기존 38dp 원 그대로
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (selectedCategory != null || !InventorySortMode.isDefault(sortMode)) {
                                                FreshKitchenColors.PrimarySoft
                                            } else {
                                                Color.Transparent
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = "필터 및 장소 관리",
                                    tint = if (selectedCategory != null || !InventorySortMode.isDefault(sortMode)) {
                                        FreshKitchenColors.Primary
                                    } else {
                                        FreshKitchenColors.TextSecondary
                                    },
                                    modifier = Modifier.size(21.dp),
                                )
                                }
                            }
                        }
                    }
                }

        }
        val headerZoneRow: @Composable () -> Unit = {
            // 2. Single-Row Zone Tabs (전체 · 냉장 · 냉동 · 실온...) + Urgent Chip
            run {
                // Phase 131: 맨 끝 `전체`가 선택돼 있는데 줄이 넘쳐 안 보이면 처음 표시 때 한 번만 그쪽으로 바로 이동한다
                // (애니메이션 없이 흔들림 없게, 사용자가 옮긴 스크롤은 그 뒤로 건드리지 않음)
                val zoneRowState = rememberLazyListState()
                var zoneRowRevealedOnce by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    if (zoneRowRevealedOnce) return@LaunchedEffect
                    val info = snapshotFlow { zoneRowState.layoutInfo }.first { it.totalItemsCount > 0 }
                    val lastFullyVisible = info.visibleItemsInfo.lastOrNull { item ->
                        item.offset + item.size <= info.viewportEndOffset
                    }?.index ?: -1
                    if (ZoneTabScroll.shouldRevealAll(selectedLocationId == null, info.totalItemsCount, lastFullyVisible)) {
                        zoneRowState.scrollToItem(info.totalItemsCount - 1)
                    }
                    zoneRowRevealedOnce = true
                }
                LazyRow(
                    state = zoneRowState,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(rootLocations, key = { "zone-${it.id}" }) { loc ->
                        val selected = selectedLocationId == loc.id
                        Surface(
                            selected = selected,
                            onClick = {
                                selectedLocationId = if (selected) null else loc.id
                            },
                            shape = FreshKitchenShapes.Pill,
                            color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceWhite,
                        ) {
                            Text(
                                text = loc.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (urgentCount > 0 || expiryFilter != ExpiryQuickFilter.ALL) {
                        item(key = "zone-urgent") {
                            val urgentSelected = expiryFilter != ExpiryQuickFilter.ALL
                            Surface(
                                selected = urgentSelected,
                                onClick = {
                                    expiryFilter = if (urgentSelected) {
                                        ExpiryQuickFilter.ALL
                                    } else {
                                        ExpiryQuickFilter.EXPIRING
                                    }
                                },
                                shape = FreshKitchenShapes.Pill,
                                color = if (urgentSelected) FreshKitchenColors.ExpiredText else FreshKitchenColors.ExpiredBg,
                            ) {
                                Text(
                                    text = "임박·만료 $urgentCount",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (urgentSelected) Color.White else FreshKitchenColors.ExpiredText,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                    // Phase 131: `전체`는 장소·`임박` 뒤 맨 끝(선택 기본값은 그대로 전체)
                    item(key = "zone-all") {
                        val selected = selectedLocationId == null
                        // Phase 130: 선택이 색뿐이지 않도록 선택 상태 의미를 준다
                        Surface(
                            selected = selected,
                            onClick = { selectedLocationId = null },
                            shape = FreshKitchenShapes.Pill,
                            color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceWhite,
                        ) {
                            Text(
                                text = "전체 $totalCount",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (pinHeader) {
                headerTopBar()
                headerZoneRow()
            }
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            state = pullToRefreshState,
            indicator = {
                if (isRefreshing || pullToRefreshState.distanceFraction > 0.05f) {
                    PullToRefreshDefaults.Indicator(
                        state = pullToRefreshState,
                        isRefreshing = isRefreshing,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                // Phase 254: 검색 키보드가 올라오면 목록만 그만큼 줄여 마지막 줄까지 키보드 위로 올릴 수 있게 한다
                // (위에 고정한 검색·칩은 움직이지 않는다. 하단 바 높이는 바깥에서 이미 소비해 겹쳐 더해지지 않음)
                .imePadding(),
        ) {
            LazyColumn(
                state = inventoryListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 88.dp),
            ) {
            // Phase 255: 낮은 화면에서는 제목·검색 줄과 장소 칩이 목록의 첫 칸이다(Phase 254 이전과 같이 함께 움직임)
            if (!pinHeader) {
                item(key = "header-top-bar", contentType = "header-top-bar") { headerTopBar() }
                item(key = "header-zone-row", contentType = "header-zone-row") { headerZoneRow() }
            }
            // Phase 254: 늘 있는 맨 앞 칸(칩 줄과 목록 사이 여백). 예전에는 제목 줄이 이 자리였다 — 키가 있는 목록은
            // 보이던 첫 칸을 붙잡으므로, 이 칸이 없으면 맨 위를 보고 있어도 새로 끼어든 배너·장소가 화면 위쪽 밖에 생긴다
            item(key = "list-top") {
                Spacer(Modifier.height(6.dp))
            }

            // 1.5. Sync Delay / Offline Error Banner (무한 로딩 대신 원인 표시 + 1탭 재시도)
            if (!syncError.isNullOrBlank()) {
                item(key = "sync-error-banner") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = FreshKitchenColors.TodayBg,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = FreshKitchenColors.TodayText,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = syncError,
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = onRefresh,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "다시 시도",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.Primary,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Main Grouped White List Card (Virtualized LazyColumn itemsIndexed)
            if (InitialListLoading.showPlaceholder(isInitialLoading, items.isEmpty())) {
                // Phase 253: 아직 읽지 않았는데 `냉장고가 비어 있어요` 가 잠깐 보였다가 목록으로 바뀌지 않게 한다
                item(key = "inventory_loading") {
                    InitialListLoadingRow()
                }
            } else if (filteredItems.isEmpty()) {
                item(key = "inventory_empty") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        shape = FreshKitchenShapes.Card,
                        color = FreshKitchenColors.SurfaceWhite,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 44.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(FreshKitchenColors.SurfaceMuted),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Kitchen,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.TextMuted,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (hasActiveFilters) "조건에 맞는 식재료가 없어요" else "냉장고가 비어 있어요",
                                style = MaterialTheme.typography.titleMedium,
                                color = FreshKitchenColors.TextPrimary,
                            )
                            Text(
                                text = if (hasActiveFilters) {
                                    "필터를 초기화해 전체 목록을 확인해 보세요."
                                } else {
                                    "오른쪽 아래 버튼으로 식재료를 추가해 보세요."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                            if (hasActiveFilters) {
                                Spacer(Modifier.height(6.dp))
                                Button(
                                    onClick = {
                                        selectedLocationId = null
                                        selectedCategory = null
                                        expiryFilter = ExpiryQuickFilter.ALL
                                        searchQuery = ""
                                        searchOpen = false
                                    },
                                    shape = FreshKitchenShapes.Control,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = FreshKitchenColors.Primary,
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Text("필터 초기화", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            } else {
                sections.forEach { section ->
                    if (showSectionHeaders) {
                        stickyHeader(key = section.key, contentType = "section-header") {
                            InventorySectionHeader(
                                section = section,
                                collapsed = InventorySectionFolding.isCollapsed(section, collapsedSections, hasActiveFilters),
                                // 검색·필터 중에는 접을 수 없다
                                onToggle = if (hasActiveFilters) {
                                    null
                                } else {
                                    { collapsedSections = InventorySectionFolding.toggle(collapsedSections, section.key) }
                                },
                            )
                        }
                        if (InventorySectionFolding.isCollapsed(section, collapsedSections, hasActiveFilters)) {
                            return@forEach
                        }
                    }
                    itemsIndexed(
                        items = section.items,
                        key = { _, item -> item.id },
                    ) { index, item ->
                        val isFirst = index == 0
                        val isLast = index == section.items.lastIndex
                        val cardShape = RoundedCornerShape(
                            topStart = if (isFirst) 20.dp else 0.dp,
                            topEnd = if (isFirst) 20.dp else 0.dp,
                            bottomStart = if (isLast) 20.dp else 0.dp,
                            bottomEnd = if (isLast) 20.dp else 0.dp,
                        )
                        val locLabel = locationNameMap[item.locationId] ?: "보관 중"

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                                .padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = if (isFirst && !showSectionHeaders) 10.dp else 0.dp,
                                ),
                            shape = cardShape,
                            color = FreshKitchenColors.SurfaceWhite,
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                InventoryItemRow(
                                    item = item,
                                    // 머리글에 장소가 있으면 줄에서는 되풀이하지 않는다
                                    locationLabel = locLabel.takeUnless { showSectionHeaders },
                                    availableCategories = availableCategories,
                                    onClick = { detailTargetItemId = item.id },
                                )

                                if (!isLast) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 78.dp, end = 16.dp),
                                        thickness = 0.5.dp,
                                        color = FreshKitchenColors.CanvasBackground,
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
    }

    if (showFilterSheet) {
        val filterSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            sheetState = filterSheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = { com.fridge.manager.ui.components.FreshSheetDragHandle() },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "필터 · 정렬 · 장소",
                        style = MaterialTheme.typography.titleMedium,
                        color = FreshKitchenColors.TextPrimary,
                        // Phase 130: 화면 구역 제목
                        modifier = Modifier.semantics { heading() },
                    )
                    if (hasActiveFilters || !InventorySortMode.isDefault(sortMode)) {
                        TextButton(
                            onClick = {
                                selectedLocationId = null
                                selectedCategory = null
                                expiryFilter = ExpiryQuickFilter.ALL
                                sortMode = InventorySortMode.EXPIRY
                                // Phase 84: `초기화`가 검색어도 지운다(검색어만 남아 목록이 비어 보이지 않게)
                                searchQuery = ""
                                searchOpen = false
                            },
                        ) {
                            Text("초기화", color = FreshKitchenColors.Primary)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("정렬 기준", style = MaterialTheme.typography.labelMedium, color = FreshKitchenColors.TextMuted)
                    // 세 개가 좁은 화면·큰 글자에서 넘치면 가로로 넘긴다
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        InventorySortMode.OPTIONS.forEach { (mode, label) ->
                            val selected = if (mode == InventorySortMode.EXPIRY) {
                                InventorySortMode.isDefault(sortMode)
                            } else {
                                sortMode == mode
                            }
                            Surface(
                                onClick = { sortMode = mode },
                                shape = FreshKitchenShapes.Control,
                                color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceMuted,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("카테고리", style = MaterialTheme.typography.labelMedium, color = FreshKitchenColors.TextMuted)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            val selected = selectedCategory == null
                            Surface(
                                onClick = { selectedCategory = null },
                                shape = FreshKitchenShapes.Pill,
                                color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceMuted,
                            ) {
                                Text(
                                    text = "전체",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                        }
                        items(availableCategories, key = { it.code }) { cat ->
                            val selected = selectedCategory == cat.code
                            Surface(
                                onClick = { selectedCategory = if (selected) null else cat.code },
                                shape = FreshKitchenShapes.Pill,
                                color = if (selected) FreshKitchenColors.TextPrimary else FreshKitchenColors.SurfaceMuted,
                            ) {
                                Text(
                                    text = cat.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) Color.White else FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        showFilterSheet = false
                        showTreeManager = true
                    },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.SurfaceMuted,
                        contentColor = FreshKitchenColors.TextPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("보관 장소 추가 · 편집하기", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showTreeManager) {
        StorageLocationManagementBottomSheet(
            flatLocations = flatLocations,
            activeItems = items,
            onDismiss = { showTreeManager = false },
            onCreateLocation = onCreateLocation,
            onUpdateLocation = onUpdateLocation,
            onSwapLocationOrder = onSwapLocationOrder,
            onDeleteLocation = onDeleteLocation,
            isReordering = isReorderingLocations,
            saveState = saveState,
        )
    }

    // Phase 101: 창이 열린 채 역할이 바뀌면(방장 위임·가구 전환) 닫는다
    LaunchedEffect(currentHouseholdRole, showEditHouseholdNameDialog) {
        if (showEditHouseholdNameDialog && !InventoryHouseholdRename.canOpenDialog(currentHouseholdRole)) {
            showEditHouseholdNameDialog = false
        }
    }

    if (showEditHouseholdNameDialog) {
        var hhNameInput by rememberSaveable(currentHouseholdName) { mutableStateOf(currentHouseholdName) }
        val hhNameHint = RegisterInputRules.lineTextHint(hhNameInput, "냉장고 이름")
        AlertDialog(
            onDismissRequest = { showEditHouseholdNameDialog = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text("냉장고(가구) 이름 수정") },
            text = {
                OutlinedTextField(
                    value = hhNameInput,
                    // Phase 111: 서버 한도(100자)까지만 받고, 제어 문자는 안내
                    onValueChange = { hhNameInput = RegisterInputRules.limitCodePoints(it) },
                    label = { Text("냉장고 이름") },
                    singleLine = true,
                    isError = hhNameHint != null,
                    supportingText = hhNameHint?.let { hint -> { Text(hint) } },
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateHouseholdName(hhNameInput.trim())
                        showEditHouseholdNameDialog = false
                    },
                    enabled = RegisterInputRules.isValidLineText(hhNameInput),
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(containerColor = FreshKitchenColors.Primary),
                ) { Text("저장") }
            },
            dismissButton = {
                TextButton(onClick = { showEditHouseholdNameDialog = false }) { Text("취소") }
            },
        )
    }

    // Phase 110: 그사이 다른 구성원이 처리해 목록에서 빠졌으면 확인 창을 닫는다
    // Phase 140: 복원 직후 목록을 아직 읽지 않았으면(Phase 98 `loadedItemIds == null`) 기다린다
    LaunchedEffect(discardTargetItemId, discardTargetItem, loadedItemIds) {
        if (discardTargetItemId != null && discardTargetItem == null &&
            (loadedItemIds != null || items.isNotEmpty())
        ) {
            discardTargetItemId = null
        }
    }
    discardTargetItem?.let { target ->
        AlertDialog(
            onDismissRequest = { discardTargetItemId = null },
            title = { Text("식재료를 폐기할까요?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    text = "'${target.name}' 품목을 폐기 처리하면 보관 목록에서 제거되고 활동 기록에 남아요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.id
                        discardTargetItemId = null
                        if (detailTargetItemId == id) {
                            detailTargetItemId = null
                        }
                        onDiscardItem(id)
                    },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.ExpiredText,
                        contentColor = Color.White,
                    ),
                ) { Text("폐기") }
            },
            dismissButton = {
                TextButton(onClick = { discardTargetItemId = null }) {
                    Text("취소", color = FreshKitchenColors.TextSecondary)
                }
            },
        )
    }

    if (moveTargetItem != null && flatLocations.isNotEmpty()) {
        val target = moveTargetItem!!
        AlertDialog(
            onDismissRequest = { moveTargetItem = null },
            title = { Text("보관 장소 이동: ${target.name}", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    flatLocations.forEach { loc ->
                        val isCurrent = loc.id == target.locationId
                        Surface(
                            shape = FreshKitchenShapes.Control,
                            color = if (isCurrent) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isCurrent) {
                                    onMoveItem(target.id, loc.id)
                                    moveTargetItem = null
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(start = (12 + loc.depth * 12).dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = resolveLocationVector(loc),
                                    contentDescription = null,
                                    tint = if (isCurrent) FreshKitchenColors.PrimaryDark else FreshKitchenColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = loc.name + if (isCurrent) " (현재)" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isCurrent) FreshKitchenColors.PrimaryDark else FreshKitchenColors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { moveTargetItem = null }) { Text("닫기") }
            },
        )
    }

    if (detailTargetItem != null) {
        val detailSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { detailTargetItemId = null },
            sheetState = detailSheetState,
            containerColor = FreshKitchenColors.SurfaceWhite,
            shape = FreshKitchenShapes.Sheet,
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 4.dp)
                        .width(40.dp)
                        .height(4.dp)
                        .clip(FreshKitchenShapes.Pill)
                        .background(FreshKitchenColors.NeutralTrack),
                )
            },
        ) {
            FoodItemDetailSheetContent(
                item = detailTargetItem,
                categories = availableCategories,
                onDismiss = { detailTargetItemId = null },
                onEditClick = {
                    editTargetItemId = detailTargetItem.id
                    detailTargetItemId = null
                },
                onAdjustQuantity = { target, delta ->
                    // Phase 92: 결과가 0 이하이면 바로 다 먹음 처리하지 않고 확인 창을 띄운다
                    when (QuantityStepDecision.decide(target.quantity, delta)) {
                        QuantityStepDecision.CONFIRM_CONSUME_ALL -> {
                            consumeAllConfirmAmount = MinusConsumeAmount.of(target.quantity)
                            consumeAllConfirmItemId = target.id
                        }
                        QuantityStepDecision.ADJUST -> onAdjustQuantity(target, delta)
                    }
                },
                onMoveClick = { moveTargetItem = detailTargetItem },
                onRecordRemaining = { id, remainingQuantity, note ->
                    if (remainingQuantity <= 0.0) {
                        detailTargetItemId = null
                    }
                    // Phase 185: 병이 하나로 보이는 화면에서 적은 남은 양은 그 병에만 적용한다. 품목 전체로 보내면
                    // 다른 가족이 방금 추가한 병(이 기기는 아직 모름)까지 먹은 것으로 처리된다.
                    val onlyLot = SingleLotConsume.lotId(detailTargetItem.lots.map { it.id })
                    if (lotCallbacks != null && onlyLot != null) {
                        lotCallbacks.onConsumeLot(id, onlyLot, remainingQuantity, note)
                    } else {
                        onConsumeItem(id, null, remainingQuantity, note)
                    }
                },
                onConsumeItem = { id ->
                    detailTargetItemId = null
                    onConsumeItem(id, null, null, null)
                },
                onDiscardItem = { _ ->
                    discardTargetItemId = detailTargetItem?.id
                },
                onAddToShopping = onAddItemToShopping?.let { add -> { add(detailTargetItem) } },
                history = itemHistory?.takeIf { it.itemId == detailTargetItem.id },
                onLoadHistory = onLoadItemHistory?.let { load -> { load(detailTargetItem.id) } },
                onClearHistory = onClearItemHistory,
                addToShoppingNote = addToShoppingNote?.takeIf { it.first == detailTargetItem.name.trim() }?.second,
                lotCallbacks = lotCallbacks,
                // Phase 138: 소비·폐기·이동·수량 변경이 진행 중이면 버튼을 막고 수량 옆에 진행 표시
                // Phase 188: 병이 하나일 때 `남은 양 기록`은 병 단위로 보내므로 그 진행 중 표시도 함께 본다
                actionBusy = ItemActionKeys.isItemBusy(saveState.inFlight, detailTargetItem.id) ||
                    detailTargetItem.lots.any {
                        LotActionKeys.lot(detailTargetItem.id, it.id) in lotCallbacks?.busyLots.orEmpty()
                    },
                quantityBusy = ItemActionKeys.quantity(detailTargetItem.id) in saveState.inFlight,
            )
        }
    }

    // Phase 79: 수정 중인 품목이 목록에서 사라지면(다른 가족이 소비·폐기) 시트를 닫는다
    // Phase 92: 복원 직후 목록이 비어 있는 동안에는 닫지 않고, 한 번 찾은 뒤 사라졌을 때만 닫는다
    // Phase 98: 복원된 대상이 한 번도 나타나지 않아도(프로세스 종료 중 지워짐) 목록을 읽은 뒤 없으면 지운다
    var editTargetSeen by remember(editTargetItemId) { mutableStateOf(false) }
    LaunchedEffect(editTargetItemId, editTargetItem, loadedItemIds) {
        if (editTargetItem != null) {
            editTargetSeen = true
        } else if (
            SheetTargetPresence.shouldClose(editTargetItemId, editTargetSeen, foundNow = false) ||
            RestoredSheetTarget.shouldClear(editTargetItemId, loadedItemIds)
        ) {
            editTargetItemId = null
        }
    }
    LaunchedEffect(detailTargetItemId, loadedItemIds) {
        if (RestoredSheetTarget.shouldClear(detailTargetItemId, loadedItemIds)) {
            detailTargetItemId = null
        }
    }
    editTargetItem?.let { editing ->
        ItemEditBottomSheet(
            item = editing,
            categories = availableCategories,
            flatLocations = flatLocations,
            saveState = saveState,
            // Phase 132: 수정 시트에서도 `유통기한 다른 병 추가`(상세 시트와 같은 콜백·저장 추적)
            lotCallbacks = lotCallbacks,
            onDismiss = { editTargetItemId = null },
            // Phase 140: 성공 결과를 시트가 저장 추적에서 받아 닫는다(회전 뒤 다시 만든 시트도 같음)
            onSaved = { if (editTargetItemId == editing.id) editTargetItemId = null },
            onSave = { req, newPhotos ->
                // Phase 92: 저장 중 연타는 뷰모델이 무시한다(같은 저장 이름이 진행 중이면 두 번째 요청 무시)
                onUpdateItem(editing.id, req, newPhotos) { }
            },
            // Phase 154: 지우면 기기 목록에서 빠져 이 창이 닫힌다(실패하면 창을 남기고 알림)
            onDelete = onDeleteItem?.let { delete -> { delete(editing.id) } },
        )
    }

    consumeAllConfirmItemId?.let { confirmId ->
        // 그사이 다른 가족이 정리해 목록에서 빠졌으면 확인 창을 보여 주지 않는다
        val target = items.find { it.id == confirmId }
        if (target != null) {
            AlertDialog(
                onDismissRequest = {
                    consumeAllConfirmItemId = null
                    consumeAllConfirmAmount = null
                },
                title = { Text(QuantityStepDecision.CONFIRM_TITLE, style = MaterialTheme.typography.titleMedium) },
                text = {
                    Text(
                        text = QuantityStepDecision.confirmMessage(target.name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = FreshKitchenColors.TextSecondary,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            consumeAllConfirmItemId = null
                            if (detailTargetItemId == confirmId) detailTargetItemId = null
                            val amount = consumeAllConfirmAmount
                            consumeAllConfirmAmount = null
                            onConsumeItem(confirmId, amount, null, null)
                        },
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(containerColor = FreshKitchenColors.Primary),
                    ) { Text("다 먹었어요") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            consumeAllConfirmItemId = null
                            consumeAllConfirmAmount = null
                        },
                    ) {
                        Text("취소", color = FreshKitchenColors.TextSecondary)
                    }
                },
            )
        }
    }
}

@Composable
private fun SummaryStatCard(
    label: String,
    count: Int,
    icon: ImageVector,
    bgColor: Color,
    accentColor: Color,
    iconTint: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor by animateColorAsState(
        targetValue = if (selected) FreshKitchenColors.Primary else Color.Transparent,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "stat_border",
    )
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = FreshKitchenShapes.Card,
        color = bgColor,
        border = if (selected) BorderStroke(1.5.dp, borderColor) else null,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextSecondary,
                    maxLines = 1,
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = accentColor)) {
                        append(count.toString())
                    }
                    withStyle(SpanStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = accentColor.copy(alpha = 0.75f))) {
                        append(" 개")
                    }
                },
            )
        }
    }
}

@Composable
internal fun LocationPillChip(
    label: String,
    leadingIcon: ImageVector? = null,
    leadingIconTint: Color? = null,
    count: Int? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) FreshKitchenColors.Primary else FreshKitchenColors.SurfaceWhite,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "chip_bg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) FreshKitchenColors.Primary else FreshKitchenColors.BorderSubtle,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "chip_border",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) Color.White else FreshKitchenColors.TextPrimary,
        animationSpec = tween(durationMillis = FreshKitchenMotion.FastMs),
        label = "chip_content",
    )
    // Phase 130: 선택 상태를 색뿐 아니라 의미로도 준다
    Surface(
        selected = selected,
        onClick = onClick,
        shape = FreshKitchenShapes.Pill,
        color = containerColor,
        border = BorderStroke(width = 1.dp, color = borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = if (selected) Color.White else (leadingIconTint ?: FreshKitchenColors.TextMuted),
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
            )
            if (count != null) {
                Surface(
                    shape = FreshKitchenShapes.Pill,
                    color = if (selected) Color.White.copy(alpha = 0.22f) else FreshKitchenColors.SurfaceMuted,
                ) {
                    Text(
                        text = count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) Color.White else FreshKitchenColors.TextMuted,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
}

/** Phase 167: `전체` 목록의 장소 머리글(스크롤하면 위에 붙어 지금 어느 장소인지 보인다). Phase 172: 누르면 접고 펼친다. */
@Composable
internal fun InventorySectionHeader(
    section: InventorySection,
    collapsed: Boolean = false,
    onToggle: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(FreshKitchenColors.CanvasBackground)
            .then(if (onToggle == null) Modifier else Modifier.clickable(onClick = onToggle))
            .heightIn(min = 48.dp)
            .padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 8.dp)
            .clearAndSetSemantics {
                heading()
                contentDescription = section.speech
                if (onToggle != null) {
                    role = Role.Button
                    stateDescription = if (collapsed) "접힘" else "펼침"
                    onClick(label = if (collapsed) "펼치기" else "접기") {
                        onToggle()
                        true
                    }
                }
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = section.location?.let(::resolveLocationVector) ?: Icons.Outlined.Kitchen,
            contentDescription = null,
            tint = FreshKitchenColors.Primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = listOfNotNull(section.title, section.parentPath?.let { "($it)" }).joinToString(" "),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = FreshKitchenColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = "${section.items.size}개",
            style = MaterialTheme.typography.labelLarge,
            color = FreshKitchenColors.TextSecondary,
        )
        if (section.urgentCount > 0) {
            Text(
                text = "임박 ${section.urgentCount}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.ExpiredText,
            )
        }
        if (onToggle != null) {
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = if (collapsed) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.KeyboardArrowUp,
                contentDescription = null,
                tint = FreshKitchenColors.TextMuted,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * 재고 목록 한 줄(썸네일·이름·묶음 칩·장소·수량·D-day 배지). 누르면 [onClick](상세 열기).
 * Phase 161: 화면 테스트에서 바로 부를 수 있게 목록에서 꺼냈다(동작 그대로).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InventoryItemRow(
    item: FoodItem,
    locationLabel: String?,
    availableCategories: List<HouseholdCategory>,
    onClick: () -> Unit,
) {
    val catMeta = remember(item.category, availableCategories) {
        resolveCategoryVisual(item.category, availableCategories)
    }
    val badgeStyle = resolveExpiryBadgeStyle(item)
    val stackedRow = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
    val qtyText = "${formatQuantity(item.quantity)}${item.unit}"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Phase 158: 화면 읽기가 누르면 무엇을 하는지(`상세 보기`) 알 수 있게
            .clickable(
                onClickLabel = ExpiryBadgeSpeech.ROW_CLICK_LABEL,
                role = Role.Button,
            ) { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Real Photo Thumbnail (fallback to clean monoline vector icon)
        Surface(
            modifier = Modifier.size(48.dp),
            shape = RoundedCornerShape(14.dp),
            color = catMeta.softBg,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (!item.thumbImageUrl.isNullOrBlank()) {
                    val thumbPx = with(LocalDensity.current) { 48.dp.roundToPx() }
                    RemoteWebpImage(
                        imageUrl = item.thumbImageUrl,
                        // Phase 158: 옆 이름과 겹쳐 두 번 읽지 않게 썸네일은 설명하지 않는다
                        contentDescription = null,
                        targetWidthPx = thumbPx,
                        targetHeightPx = thumbPx,
                        modifier = Modifier.fillMaxSize(),
                        fallback = {
                            Icon(
                                imageVector = catMeta.icon,
                                contentDescription = null,
                                tint = catMeta.accent,
                                modifier = Modifier.size(22.dp),
                            )
                        },
                    )
                } else {
                    Icon(
                        imageVector = catMeta.icon,
                        contentDescription = null,
                        tint = catMeta.accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        // Center 2-line hierarchy
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Phase 110: 이름 옆에 묶음 여러 개(`묶음 N`)·개봉 표시
            val lotChips = remember(item.lots) { InventoryLotChips.labels(item) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!stackedRow) {
                    lotChips.forEach { label -> InventoryLotChip(label) }
                }
            }
            // Phase 130: 큰 글꼴(1.3배 이상)에서는 배지·묶음 칩을 이름 아래 줄로
            if (stackedRow) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    InventoryDDayBadge(badgeStyle)
                    lotChips.forEach { label -> InventoryLotChip(label) }
                }
            }
            Text(
                text = listOfNotNull(locationLabel, qtyText).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Right D-Day Badge
        if (!stackedRow) {
            InventoryDDayBadge(badgeStyle)
        }
    }
}

/** Phase 110·130: 목록 행 묶음 칩(한 줄 말줄임). */
@Composable
private fun InventoryLotChip(label: String) {
    Surface(
        shape = FreshKitchenShapes.Pill,
        color = FreshKitchenColors.SurfaceMuted,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = FreshKitchenColors.TextSecondary,
            maxLines = LargeFontRowLayout.CHIP_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

/** Phase 130: 목록 행 D-day 배지(넓은 배치는 오른쪽, 큰 글꼴은 이름 아래 줄). */
@Composable
private fun InventoryDDayBadge(badgeStyle: ExpiryBadgeStyle) {
    Surface(
        shape = FreshKitchenShapes.Pill,
        color = badgeStyle.bgColor,
        // Phase 158: `D-3` 대신 `유통기한 3일 남음`·`오늘까지`·`2일 지남`으로 읽는다
        modifier = Modifier.clearAndSetSemantics { contentDescription = badgeStyle.spoken },
    ) {
        Text(
            text = badgeStyle.text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = badgeStyle.textColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

private data class ExpiryBadgeStyle(
    val text: String,
    val bgColor: Color,
    val textColor: Color,
    val typeLabel: String,
    // Phase 158: 화면 읽기 문구
    val spoken: String = "",
)

private fun resolveExpiryBadgeStyle(item: FoodItem): ExpiryBadgeStyle {
    val expiryTypeLabel = when (item.expiryType) {
        "BEST_BEFORE" -> "유통기한"
        "USE_BY" -> "소비기한"
        else -> ""
    }
    val spoken = ExpiryBadgeSpeech.of(item.expiryState, item.dDay, expiryTypeLabel)
    return when (item.expiryState) {
        ExpiryState.EXPIRED -> ExpiryBadgeStyle(
            text = "D+${abs(item.dDay ?: 0)} 만료",
            bgColor = FreshKitchenColors.ExpiredBg,
            textColor = FreshKitchenColors.ExpiredText,
            typeLabel = expiryTypeLabel,
            spoken = spoken,
        )
        ExpiryState.TODAY -> ExpiryBadgeStyle(
            text = "D-Day",
            bgColor = FreshKitchenColors.TodayBg,
            textColor = FreshKitchenColors.TodayText,
            typeLabel = expiryTypeLabel,
            spoken = spoken,
        )
        ExpiryState.EXPIRING_SOON -> ExpiryBadgeStyle(
            text = "D-${item.dDay} $expiryTypeLabel".trim(),
            bgColor = FreshKitchenColors.ExpiringBg,
            textColor = FreshKitchenColors.ExpiringText,
            typeLabel = expiryTypeLabel,
            spoken = spoken,
        )
        ExpiryState.SAFE -> ExpiryBadgeStyle(
            text = "D-${item.dDay} $expiryTypeLabel".trim(),
            bgColor = FreshKitchenColors.SafeBg,
            textColor = FreshKitchenColors.SafeText,
            typeLabel = expiryTypeLabel,
            spoken = spoken,
        )
        ExpiryState.NONE -> ExpiryBadgeStyle(
            text = "기한 없음",
            bgColor = FreshKitchenColors.NoneBg,
            textColor = FreshKitchenColors.NoneText,
            typeLabel = expiryTypeLabel,
            spoken = spoken,
        )
    }
}

// Phase 79: `Int` 범위를 넘는 수량·지수 표기 없이 공통 수량 표기 함수를 쓴다
private fun formatQuantity(quantity: Double): String = ConsumePresets.formatQuantity(quantity)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FoodItemDetailSheetContent(
    item: FoodItem,
    categories: List<HouseholdCategory>,
    onDismiss: () -> Unit,
    onEditClick: () -> Unit,
    onAdjustQuantity: (FoodItem, Double) -> Unit,
    onMoveClick: () -> Unit,
    onRecordRemaining: (itemId: Long, remainingQuantity: Double, note: String?) -> Unit,
    onConsumeItem: (Long) -> Unit,
    onDiscardItem: (Long) -> Unit,
    onAddToShopping: (() -> Unit)? = null,
    history: ItemHistoryState? = null,
    onLoadHistory: (() -> Unit)? = null,
    onClearHistory: () -> Unit = {},
    addToShoppingNote: String? = null,
    lotCallbacks: ItemLotCallbacks? = null,
    actionBusy: Boolean = false,
    quantityBusy: Boolean = false,
) {
    val catMeta = remember(item.category, categories) {
        resolveCategoryVisual(item.category, categories)
    }
    val badgeStyle = resolveExpiryBadgeStyle(item)
    val qtyDisplay = formatQuantity(item.quantity)
    // Phase 36: 묶음 2개 이상이면 합계 칩 + 묶음 섹션이 수량·부분 소비 카드를 대신한다
    val showLotSection = lotCallbacks != null && item.lots.isNotEmpty() && item.status == "ACTIVE"
    val multiLot = showLotSection && item.lots.size >= 2

    val statusLabel = when (item.status) {
        "CONSUMED" -> "다 먹음"
        "DISCARDED" -> "폐기됨"
        else -> "보관 중"
    }

    val (urgencyHint, progressRatio, progressColor) = when (item.expiryState) {
        ExpiryState.EXPIRED -> Triple(
            "${abs(item.dDay ?: 0)}일 경과 (확인 필요)",
            1f,
            FreshKitchenColors.ExpiredText,
        )
        ExpiryState.TODAY -> Triple(
            "오늘 마감",
            0.95f,
            FreshKitchenColors.TodayText,
        )
        ExpiryState.EXPIRING_SOON -> Triple(
            "${item.dDay ?: 0}일 후 마감 예정",
            0.78f,
            FreshKitchenColors.ExpiringText,
        )
        ExpiryState.SAFE -> Triple(
            "${item.dDay ?: 0}일 남음 (여유)",
            0.32f,
            FreshKitchenColors.SafeText,
        )
        ExpiryState.NONE -> Triple(
            "기한 미설정",
            0f,
            FreshKitchenColors.NoneText,
        )
    }

    val expiryTypeTitle = when (item.expiryType) {
        "BEST_BEFORE" -> "유통기한 기준"
        "USE_BY" -> "소비기한 기준"
        else -> "기한 없음"
    }

    val locationSegments = remember(item.locationPath) {
        item.locationPath.split(">").map { it.trim() }.filter { it.isNotEmpty() }
    }

    // Phase 269: 내용만 스크롤하고 `폐기`·`다 먹었어요`는 아래에 고정한다(묶음·기록이 길면 끝까지 내려야 했다 —
    // 품목 수정 창(Phase 254)과 같은 방식)
    Column(modifier = Modifier.fillMaxWidth()) {
    Column(
        modifier = Modifier
            .weight(1f, fill = false)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header: Category Icon + Badges + Name + Edit & Close Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(52.dp),
                shape = FreshKitchenShapes.Card,
                color = catMeta.softBg,
                border = BorderStroke(1.dp, catMeta.accent.copy(alpha = 0.14f)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = catMeta.icon,
                        contentDescription = catMeta.label,
                        tint = catMeta.accent,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Phase 130: 큰 글꼴에서 칩이 넘치면 다음 줄로
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = catMeta.softBg,
                    ) {
                        // Phase 130: 같은 색 옅은 배경 위 강조색 글자는 대비가 낮아 글자는 기본 글자색
                        Text(
                            text = catMeta.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (multiLot) LotTotalChip(item)
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeStyle.bgColor,
                    ) {
                        Text(
                            text = badgeStyle.text,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeStyle.textColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 130: 상세 시트 제목
                    modifier = Modifier.semantics { heading() },
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                // Phase 130: 버튼은 기본 48dp 누름 영역, 36dp 원 배경은 안쪽에 그린다
                IconButton(onClick = onEditClick) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(FreshKitchenColors.PrimarySoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "정보 수정",
                            tint = FreshKitchenColors.Primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                // Phase 130: 버튼은 기본 48dp 누름 영역, 36dp 원 배경은 안쪽에 그린다
                IconButton(onClick = onDismiss) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(FreshKitchenColors.SurfaceMuted),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "닫기",
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        val highResUrl = item.detailImageUrl ?: item.thumbImageUrl
        if (!highResUrl.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp),
                shape = FreshKitchenShapes.Card,
                color = FreshKitchenColors.SurfaceMuted,
                border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
            ) {
                // Phase 120: 상세 사진은 화면 너비 × 190dp 크기로 디코딩
                val density = LocalDensity.current
                val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
                val detailHeightPx = with(density) { 190.dp.roundToPx() }
                RemoteWebpImage(
                    imageUrl = highResUrl,
                    contentDescription = item.name,
                    targetWidthPx = screenWidthPx,
                    targetHeightPx = detailHeightPx,
                    modifier = Modifier.fillMaxSize(),
                    fallback = {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = catMeta.icon,
                                contentDescription = catMeta.label,
                                tint = catMeta.accent,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                    },
                )
            }
        }

        if (multiLot) {
            ItemLotSection(item = item, callbacks = lotCallbacks)
        }

        // 1. Current Quantity Card (묶음 2개 이상이면 묶음 섹션이 대신함)
        if (!multiLot) Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "현재 보유 수량",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Text(
                        text = "$qtyDisplay ${item.unit}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                    border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Phase 92: 터치 영역 48dp·버튼 역할·이름(화면 읽기)
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "${item.name} 1 줄이기",
                                ) { onAdjustQuantity(item, -1.0) }
                                .semantics { contentDescription = "${item.name} 1 줄이기" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(FreshKitchenColors.SurfaceMuted)
                                    .clearAndSetSemantics { },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "−",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                            }
                        }
                        if (quantityBusy) {
                            // Phase 138: 수량 변경을 보내는 중
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(16.dp)
                                    .semantics { contentDescription = "수량 변경 중" },
                                strokeWidth = 2.dp,
                                color = FreshKitchenColors.Primary,
                            )
                        } else {
                            Text(
                                text = qtyDisplay,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "${item.name} 1 늘리기",
                                ) { onAdjustQuantity(item, 1.0) }
                                .semantics { contentDescription = "${item.name} 1 늘리기" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(FreshKitchenColors.PrimarySoft)
                                    .clearAndSetSemantics { },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "+",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.Primary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1.5 Inline Partial Consumption & Remaining Quantity Card
        // (묶음 1개면 그 묶음 = 품목이라 기존 카드가 그대로 동작, 2개 이상이면 묶음별 카드 사용)
        if (!multiLot && item.status == "ACTIVE" && item.quantity > 0.0) {
            PartialConsumeInlineCard(
                stateKey = item.id,
                totalQuantity = item.quantity,
                unit = item.unit,
                onRecordRemaining = { remaining, note ->
                    onRecordRemaining(item.id, remaining, note)
                },
            )
        }

        // Phase 36: 묶음 1개 — 접힌 한 줄로 시작 (펼치면 개봉·수정·폐기). Phase 132: `유통기한 다른 병 추가`는 접혀 있어도 바로 보임
        if (showLotSection && !multiLot) {
            ItemLotSection(item = item, callbacks = lotCallbacks)
        }

        // 2. Storage Location Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Place,
                            contentDescription = null,
                            tint = FreshKitchenColors.Primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "보관 장소",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = FreshKitchenColors.SurfaceWhite,
                        border = BorderStroke(1.dp, FreshKitchenColors.Primary.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !actionBusy, onClick = onMoveClick),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.DriveFileMove,
                                contentDescription = null,
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "장소 이동",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.Primary,
                            )
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Text(
                        text = buildAnnotatedString {
                            if (locationSegments.isEmpty()) {
                                append(item.locationPath)
                            } else {
                                locationSegments.forEachIndexed { idx, segment ->
                                    val isLast = idx == locationSegments.lastIndex
                                    withStyle(
                                        SpanStyle(
                                            color = if (isLast) {
                                                FreshKitchenColors.Primary
                                            } else {
                                                FreshKitchenColors.TextSecondary
                                            },
                                            fontWeight = if (isLast) FontWeight.Bold else FontWeight.Medium,
                                        ),
                                    ) {
                                        append(segment)
                                    }
                                    if (!isLast) {
                                        withStyle(SpanStyle(color = FreshKitchenColors.TextMuted)) {
                                            append("  ›  ")
                                        }
                                    }
                                }
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // 3. Expiry Info Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CalendarToday,
                            contentDescription = null,
                            tint = badgeStyle.textColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "기한 정보",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = FreshKitchenColors.PrimarySoft,
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.Primary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = expiryTypeTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = FreshKitchenColors.TextMuted,
                            )
                            Text(
                                text = urgencyHint,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = badgeStyle.textColor,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.expiryDate ?: "날짜 미지정",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                            Text(
                                text = badgeStyle.text,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextSecondary,
                            )
                        }

                        if (item.expiryState != ExpiryState.NONE) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(FreshKitchenColors.SurfaceMuted),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progressRatio)
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(progressColor),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Memo Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = FreshKitchenColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "메모",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Text(
                        text = item.memo?.takeIf { it.isNotBlank() } ?: "등록된 메모가 없어요.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (item.memo.isNullOrBlank()) {
                            FreshKitchenColors.TextMuted
                        } else {
                            FreshKitchenColors.TextPrimary
                        },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // Phase 217: 이 품목 기록(누가 언제 등록·소비·이동했는지). 누를 때만 받는다
        if (onLoadHistory != null) {
            // 창을 닫거나 다른 품목으로 바뀌면 비운다(다시 열었을 때 예전 기록이 펼쳐져 있지 않게)
            DisposableEffect(item.id) { onDispose { onClearHistory() } }
            TextButton(
                onClick = { if (history == null) onLoadHistory() else onClearHistory() },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = if (history == null) ItemHistory.SHOW else ItemHistory.HIDE,
                    color = FreshKitchenColors.Primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (history != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val logs = history.logs
                    // Phase 220: 상태 문구만 읽어 준다(목록 전체를 바뀔 때마다 읽지 않게)
                    when {
                        logs == null -> Text(
                            text = ItemHistory.LOADING,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        logs.isEmpty() -> Text(
                            text = if (history.failed) ItemHistory.FAILED else ItemHistory.EMPTY,
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        // Phase 235: 줄마다 같은 품목 이름 대신 바뀐 내용을 보인다
                        else -> logs.forEach { log -> key(log.id) { ActivityCompactRow(log = log, itemHistory = true) } }
                    }
                }
            }
        }

        // Phase 208: 다 먹기 전에도 장보기에 미리 넣는다(같은 이름이 이미 있으면 뷰모델이 알려 줌)
        if (onAddToShopping != null) {
            TextButton(
                onClick = onAddToShopping,
                enabled = !actionBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ShoppingCart,
                    contentDescription = null,
                    tint = FreshKitchenColors.Primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = DetailAddToShopping.LABEL,
                    color = FreshKitchenColors.Primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Phase 220: `장보기에 추가`의 결과를 창 안에 보인다(스낵바는 창에 가려 보이지 않는다)
        if (onAddToShopping != null && addToShoppingNote != null) {
            Text(
                text = addToShoppingNote,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

    }

        // 5. Bottom Action Bar (Discard / Consume Complete) — Phase 269: 스크롤 구역 밖(아래 고정)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = { onDiscardItem(item.id) },
                enabled = !actionBusy,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.ExpiredBg,
                    contentColor = FreshKitchenColors.ExpiredText,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("폐기", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            Button(
                onClick = { onConsumeItem(item.id) },
                enabled = !actionBusy,
                modifier = Modifier
                    .weight(1.3f)
                    .heightIn(min = 50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircleOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("다 먹었어요", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun ConsumePresetSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = FreshKitchenColors.TextMuted,
    )
}

@Composable
private fun ConsumePresetChip(
    preset: ConsumePreset,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) FreshKitchenColors.Primary else FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(
            1.dp,
            if (isSelected) FreshKitchenColors.Primary else FreshKitchenColors.BorderSubtle,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = preset.title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (isSelected) Color.White else FreshKitchenColors.TextPrimary,
                // Phase 158: 큰 글씨에서 잘리지 않게 두 줄까지, 넘치면 말줄임
                maxLines = ConsumePresetChipLayout.MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                text = preset.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (isSelected) Color.White.copy(alpha = 0.85f) else FreshKitchenColors.TextMuted,
                maxLines = ConsumePresetChipLayout.MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun formatQuantityValue(value: Double): String = ConsumePresets.formatQuantity(value)

/**
 * 먹고 남긴 양 기록 카드. 품목 전체(기존) 또는 묶음 1개(Phase 36, [lotMode]) 기준으로 동작한다.
 * [lotMode] 이면 Stitch 시안대로 제목 `이 묶음에서 먹은 양`, 미리보기·메모 없이
 * 하단에 [lotActions](개봉·수정·폐기)와 `남은 양 기록` 버튼을 둔다.
 */
@Composable
internal fun PartialConsumeInlineCard(
    stateKey: Any,
    totalQuantity: Double,
    unit: String,
    onRecordRemaining: (remainingQuantity: Double, note: String?) -> Unit,
    lotMode: Boolean = false,
    // Phase 117: 이 묶음 동작이 진행 중이면 `남은 양 기록`을 막는다
    actionInFlight: Boolean = false,
    lotActions: @Composable RowScope.() -> Unit = {},
) {
    val totalQty = totalQuantity.coerceAtLeast(0.0)
    // Phase 33: 기본값은 "아직 안 먹음" — 먹은 양 0 / 남은 양 100%, 프리셋 미선택
    val initialConsumed = 0.0
    val initialRemaining = ConsumePresets.round2(totalQty)

    // Phase 117: 회전에도 입력이 남도록 저장한다
    var selectedPresetKey by rememberSaveable(stateKey, totalQuantity) { mutableStateOf<String?>(null) }
    var consumedText by rememberSaveable(stateKey, totalQuantity) { mutableStateOf(formatQuantityValue(initialConsumed)) }
    var remainingText by rememberSaveable(stateKey, totalQuantity) { mutableStateOf(formatQuantityValue(initialRemaining)) }
    var noteText by rememberSaveable(stateKey) { mutableStateOf("") }

    // Phase 117: 남은 양은 소수 2자리로 반올림하고, 반올림한 먹은 양이 0보다 클 때만 기록(보내는 값도 반올림)
    val amountPlan = ConsumeAmountPlan.plan(totalQty, remainingText, consumedText)
    val effectiveRemaining = amountPlan.remaining
    val effectiveConsumed = amountPlan.consumed
    val remainingRatio = if (totalQty > 0.0) (effectiveRemaining / totalQty).toFloat().coerceIn(0f, 1f) else 0f
    val remainingPercent = (remainingRatio * 100f).roundToInt()
    val isValid = amountPlan.isValid

    // Phase 35: 여러 개 중 1개를 일부만 먹은 경우용 "1{단위} 기준" 줄 + 전체 기준 비율 프리셋
    val presetGroups = remember(totalQty, unit) { ConsumePresets.build(totalQty, unit) }
    val applyPreset: (ConsumePreset) -> Unit = { preset ->
        selectedPresetKey = preset.key
        val c = ConsumePresets.round2(preset.consumed.coerceIn(0.0, totalQty))
        consumedText = formatQuantityValue(c)
        remainingText = formatQuantityValue((totalQty - c).coerceAtLeast(0.0))
    }

    val inputFill = if (lotMode) FreshKitchenColors.SurfaceWhite else FreshKitchenColors.SurfaceMuted
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (lotMode) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceWhite,
        border = if (lotMode) null else BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (lotMode) {
                Text(
                    text = "이 묶음에서 먹은 양",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
            } else Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Timer,
                    contentDescription = null,
                    tint = FreshKitchenColors.Primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "먹고 남긴 양 기록 (일부 먹음)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
            }

            if (presetGroups.perUnit.isNotEmpty()) {
                ConsumePresetSectionLabel("1${presetGroups.unitLabel} 기준 (여러 개 중 하나만 먹었을 때)")
                // Phase 158: 큰 글씨(1.3배~)에서는 한 줄 3개 대신 2개씩
                val perUnitColumns = ConsumePresetChipLayout.columns(
                    count = presetGroups.perUnit.size,
                    stacked = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale),
                )
                presetGroups.perUnit.chunked(perUnitColumns).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowItems.forEach { preset ->
                            ConsumePresetChip(
                                preset = preset,
                                isSelected = selectedPresetKey == preset.key,
                                onClick = { applyPreset(preset) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(perUnitColumns - rowItems.size) { Spacer(modifier = Modifier.weight(1f)) }
                    }
                }
                ConsumePresetSectionLabel("전체 기준")
            }

            // Quick Ratio Chips (2x2)
            presetGroups.whole.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowItems.forEach { preset ->
                        ConsumePresetChip(
                            preset = preset,
                            isSelected = selectedPresetKey == preset.key,
                            onClick = { applyPreset(preset) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 2-column synced inputs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "먹은 양 ($unit)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = inputFill,
                        border = if (lotMode) BorderStroke(1.dp, FreshKitchenColors.BorderSubtle) else null,
                    ) {
                        BasicTextField(
                            value = consumedText,
                            onValueChange = { raw ->
                                selectedPresetKey = null
                                consumedText = raw
                                val num = ConsumePresets.parseQuantity(raw)
                                if (num != null && num >= 0.0) {
                                    val rem = (totalQty - num).coerceIn(0.0, totalQty)
                                    remainingText = formatQuantityValue(rem)
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                color = FreshKitchenColors.TextPrimary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "먹은 양 ($unit)" }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "남은 양 ($unit)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.Primary,
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = inputFill,
                        border = if (lotMode) BorderStroke(1.dp, FreshKitchenColors.BorderSubtle) else null,
                    ) {
                        BasicTextField(
                            value = remainingText,
                            onValueChange = { raw ->
                                selectedPresetKey = null
                                remainingText = raw
                                val num = ConsumePresets.parseQuantity(raw)
                                if (num != null && num >= 0.0) {
                                    val cons = (totalQty - num).coerceIn(0.0, totalQty)
                                    consumedText = formatQuantityValue(cons)
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.ExtraBold,
                                color = FreshKitchenColors.Primary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "남은 양 ($unit)" }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
            }

            if (lotMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    lotActions()
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { onRecordRemaining(effectiveRemaining, null) },
                        enabled = isValid && !actionInFlight,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.Primary,
                            contentColor = Color.White,
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text("남은 양 기록", fontWeight = FontWeight.Bold)
                    }
                }
                return@Column
            }

            // Mint preview banner
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = FreshKitchenColors.PrimarySoft,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (effectiveRemaining <= 0.0) {
                            "다 먹음으로 처리돼요"
                        } else if (effectiveConsumed <= 0.0) {
                            "먹은 양을 고르거나 입력해 주세요 (현재 ${formatQuantityValue(effectiveRemaining)} $unit, 100%)"
                        } else {
                            "기록 후 남은 양: ${formatQuantityValue(effectiveRemaining)} $unit ($remainingPercent% 남음)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.Primary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.7f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(remainingRatio)
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(FreshKitchenColors.Primary),
                        )
                    }
                }
            }

            // Optional note + inline Record button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceMuted,
                ) {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
                        if (noteText.isEmpty()) {
                            Text(
                                text = "예: 반만 먹고 냉장 보관",
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                        }
                        BasicTextField(
                            value = noteText,
                            onValueChange = { noteText = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = FreshKitchenColors.TextPrimary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "소비 메모 (선택)" },
                        )
                    }
                }

                Button(
                    onClick = {
                        val note = noteText.trim().takeIf { it.isNotEmpty() }
                        onRecordRemaining(effectiveRemaining, note)
                        noteText = ""
                    },
                    enabled = isValid,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text("남은 양 기록", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

/**
 * 서버 사진 표시. Phase 120: [targetWidthPx]·[targetHeightPx](표시 크기)에 맞춰 디코딩하고,
 * 메모리 캐시는 주소+크기로, 디스크 캐시는 사진 전용 OkHttp HTTP 캐시가 맡는다.
 * 화면에서 사라지면 요청을 취소하고, 실패한 주소는 5분 동안 다시 요청하지 않는다([RemoteImageLoader]).
 */
@Composable
internal fun RemoteWebpImage(
    imageUrl: String,
    contentDescription: String?,
    targetWidthPx: Int,
    targetHeightPx: Int,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit = {},
) {
    val okHttpClient = LocalOkHttpClient.current
    val cacheKey = ImageSampleSize.cacheKey(imageUrl, targetWidthPx, targetHeightPx)
    var loadedBitmap by remember(cacheKey) {
        mutableStateOf(RemoteImageCache.get(cacheKey)?.asImageBitmap())
    }

    LaunchedEffect(cacheKey, okHttpClient) {
        if (loadedBitmap != null) return@LaunchedEffect
        val fetched = RemoteImageLoader.load(okHttpClient, imageUrl, targetWidthPx, targetHeightPx)
        if (fetched != null) {
            loadedBitmap = fetched.asImageBitmap()
        }
    }

    val bmp = loadedBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        fallback()
    }
}

private fun collectDescendantIds(
    rootId: Long,
    flatLocations: List<StorageLocationNode>,
): Set<Long> {
    val result = mutableSetOf(rootId)
    val childrenByParent = flatLocations.groupBy { it.parentId }
    val queue = ArrayDeque<Long>()
    queue.add(rootId)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        childrenByParent[current].orEmpty().forEach { child ->
            if (result.add(child.id)) {
                queue.add(child.id)
            }
        }
    }
    return result
}
