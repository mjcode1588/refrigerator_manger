package com.fridge.manager.ui.screens

import com.fridge.manager.ui.main.ShoppingStackedRow
import com.fridge.manager.ui.main.ShoppingMoveBar
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.horizontalScroll
import com.fridge.manager.ui.main.MoveQuickExpiry
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import com.fridge.manager.ui.main.BuyAgainEntry
import com.fridge.manager.ui.main.BuyAgainChips
import com.fridge.manager.ui.main.ShoppingAlreadyHave
import com.fridge.manager.ui.main.ShoppingShareText
import androidx.compose.material.icons.outlined.Share
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.OutlinedButton
import com.fridge.manager.ui.main.PurchasedMoveSheet
import com.fridge.manager.ui.main.RegistrationRecord
import com.fridge.manager.ui.main.SubmitPastDateConfirm
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fridge.manager.ui.main.ShoppingListKeys
import com.fridge.manager.ui.main.ShoppingRowPosition
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.ui.components.ExpiryDatePickerDialog
import com.fridge.manager.ui.components.validateQuantityText
import com.fridge.manager.ui.main.ItemActionKeys
import com.fridge.manager.ui.main.LargeFontRowLayout
import com.fridge.manager.ui.main.Phase130A11y
import androidx.compose.ui.platform.LocalDensity
import com.fridge.manager.ui.main.ShoppingEditFields
import com.fridge.manager.ui.main.RestoredSheetTarget
import com.fridge.manager.ui.main.SheetTargetPresence
import com.fridge.manager.ui.main.ShoppingPurchasedTime
import com.fridge.manager.ui.main.ShoppingQuantityText
import com.fridge.manager.ui.main.ItemEditSaveOutcome
import com.fridge.manager.ui.main.MoveSheetStateCodec
import com.fridge.manager.ui.main.MoveToInventoryEntry
import com.fridge.manager.ui.main.ShoppingInputLimits
// Phase 231: 여러 이름 한 번에 추가
import com.fridge.manager.ui.main.ShoppingMultiAdd
import com.fridge.manager.ui.main.QuickAddEffect
import com.fridge.manager.ui.main.QuickAddQueue
import com.fridge.manager.ui.main.QuickAddQueueState
import com.fridge.manager.ui.main.QuickAddStep
import kotlinx.coroutines.delay
import com.fridge.manager.ui.main.ShoppingMoveOutcome
import com.fridge.manager.ui.main.RestoreNotices
import com.fridge.manager.ui.main.SaveKeys
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.components.SaveResultEffect
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import com.fridge.manager.ui.components.FreshSheetDragHandle
import com.fridge.manager.ui.components.effectiveCategories
import com.fridge.manager.ui.components.resolveCategoryVisual
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.rememberLazyListState
import com.fridge.manager.ui.components.InitialListLoadingRow
import com.fridge.manager.ui.main.InitialListLoading
import com.fridge.manager.ui.main.ShoppingOwnAddScroll
import com.fridge.manager.ui.main.ShoppingOwnAddWindow
import com.fridge.manager.ui.main.PinnedHeaderPolicy
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.flow.takeWhile
import com.fridge.manager.ui.main.ShoppingQuickAddPlaceholder
import kotlinx.coroutines.withTimeoutOrNull
import com.fridge.manager.core.network.MoveShoppingItemEntryDto
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.MoveEntryPlan
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.domain.shopping.MoveToInventorySnapshot
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppingListScreen(
    householdName: String,
    items: List<ShoppingItem>,
    /** Phase 98: 지금 가구의 목록을 로컬 DB에서 읽었으면 그 id들, 아직이면 `null`(복원된 편집 대상 정리용). */
    loadedItemIds: Set<Long>? = null,
    categories: List<HouseholdCategory>,
    flatLocations: List<StorageLocationNode> = emptyList(),
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit,
    onTogglePurchased: (ShoppingItem) -> Unit,
    /**
     * Phase 113: 성공했을 때만 입력을 비운다. Phase 116: 결과는 콜백 대신 [saveState] 에서 [saveKey] 로 받는다
     * (빠른 추가 `SaveKeys.SHOPPING_QUICK_ADD`, 편집 시트 `SaveKeys.SHOPPING_CREATE`).
     */
    onCreateItem: (
        name: String,
        category: String,
        quantity: Double,
        unit: String,
        memo: String?,
        saveKey: String,
    ) -> Unit,
    /** Phase 92: 시트를 열 때 값과 편집한 값 — 바뀐 필드만 보내도록 뷰모델이 비교한다. Phase 116: 결과는 [saveState]. */
    onUpdateItem: (
        itemId: Long,
        initial: ShoppingEditFields,
        edited: ShoppingEditFields,
    ) -> Unit,
    onDeleteItem: (Long) -> Unit,
    onClearPurchased: () -> Unit,
    /** Phase 113: 결과를 받아 모두 성공했을 때만 시트를 닫는다. */
    onMoveToInventory: (List<MoveShoppingItemEntryDto>, (ShoppingMoveOutcome) -> Unit) -> Unit = { _, _ -> },
    /** Phase 38: 같은 품목 찾기 대상(로컬 캐시의 ACTIVE 품목). */
    activeItems: List<FoodItem> = emptyList(),
    // Phase 211: `최근 다 먹은 것` — 눌러서 장보기에 다시 담는다([onLoadBuyAgain] 은 탭을 열 때 한 번)
    recentlyConsumed: List<BuyAgainEntry> = emptyList(),
    onLoadBuyAgain: () -> Unit = {},
    onBuyAgain: (BuyAgainEntry) -> Unit = {},
    /** Phase 82: `냉장고에 넣기` 요청 진행 중이면 버튼을 막는다. */
    isMovingToInventory: Boolean = false,
    /** Phase 116: 저장 진행 중 표시·결과(뷰모델에 있어 회전 뒤에도 저장 버튼을 막고 결과로 입력을 비우거나 시트를 닫음). */
    saveState: SaveRequestUiState = SaveRequestUiState.Empty,
    /** Phase 144: 이 가구 등록 기록(냉장고에 넣기 품목별 지난번 장소). */
    registrationRecords: List<RegistrationRecord> = emptyList(),
    // Phase 231: 여러 이름을 이어서 추가하는 중에 가구가 바뀌면 멈추려고 받는다(새 가구에 남은 이름이 들어가지 않게)
    householdId: Long? = null,
    // Phase 253: 이 가구의 목록을 아직 한 번도 읽지 않았으면 `비어 있어요` 대신 `불러오는 중` 을 보인다.
    // ([loadedItemIds] 는 기본값이 `null` 이라 따로 받는다 — 기본값은 `다 읽음`)
    isInitialLoading: Boolean = false,
) {
    val unpurchasedItems = remember(items) { items.filter { !it.isPurchased } }
    // Phase 253: 내가 방금 추가한 품목이 보이게 목록을 맨 위로 올린다. 새 품목은 맨 앞에 들어가는데 키가 있는
    // 지연 목록은 보이던 첫 칸을 붙잡아 둬 새 행이 화면 위쪽 밖에 생겼다(수정·다른 가족의 변경·새로고침은 그대로).
    val listState = rememberLazyListState()
    // (요청 번호, 새 행을 기다리는 시간, 저장 성공을 이미 확인했는지, 이어서 넣는 줄의 두 번째부터인지)
    var ownAddRequest by remember { mutableStateOf(OwnAddRequest()) }
    // Phase 255: 사용자가 목록을 손으로 움직이거나 행을 누른 횟수. 기다리는 동안 이 값이 바뀌면 사용자가 목록을
    // 넘겨받은 것이므로 더는 올리지 않는다([ShoppingOwnAddWindow])
    var userListInteractions by remember { mutableIntStateOf(0) }
    var ownAddInteractionMark by remember { mutableIntStateOf(0) }
    LaunchedEffect(listState) {
        // 손으로 끄는 것만 센다(이 화면이 스스로 올리는 것은 끌기가 아니라 세지 않음)
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) userListInteractions++
        }
    }
    fun noteOwnAdd(windowMs: Long, confirmed: Boolean, continuation: Boolean = false) {
        ownAddInteractionMark = ShoppingOwnAddWindow.mark(continuation, ownAddInteractionMark, userListInteractions)
        ownAddRequest = OwnAddRequest(ownAddRequest.number + 1, windowMs, confirmed, continuation)
    }
    val currentUnpurchasedIds by rememberUpdatedState(remember(unpurchasedItems) { unpurchasedItems.map { it.id } })
    // Phase 255: 목록 전체(살 것 + 구매 완료)의 id. 체크를 풀어 `살 것`으로 돌아온 행은 새 행이 아니다
    val currentAllIds by rememberUpdatedState(remember(items) { items.mapTo(HashSet()) { it.id } })
    LaunchedEffect(ownAddRequest.number) {
        val request = ownAddRequest
        if (request.number == 0) return@LaunchedEffect
        val mark = ownAddInteractionMark
        if (
            request.confirmed &&
            ShoppingOwnAddWindow.scrollOnConfirmed(request.continuation, mark, userListInteractions)
        ) {
            listState.requestScrollToItem(0)
        }
        // 저장 성공 알림이 목록 갱신보다 먼저 올 수 있어, 잠깐 동안 새 id 가 나타나면 다시 올린다
        // Phase 255: 사용자가 목록을 움직이거나 행을 누르면 그때 기다림을 끝낸다
        val known = HashSet(currentAllIds)
        withTimeoutOrNull(request.windowMs) {
            snapshotFlow { Triple(userListInteractions, currentUnpurchasedIds, currentAllIds) }
                .takeWhile { (interactions, _, _) -> !ShoppingOwnAddWindow.userTookOver(mark, interactions) }
                .collect { (_, unpurchasedIds, allIds) ->
                    if (ShoppingOwnAddWindow.hasNewRow(known, unpurchasedIds)) listState.requestScrollToItem(0)
                    known.addAll(allIds)
                }
        }
    }
    val purchasedItems = remember(items) { items.filter { it.isPurchased } }
    val pendingSyncCount = remember(items) { items.count { it.isPendingSync } }
    val defaultCategoryCode = remember(categories) {
        effectiveCategories(categories).firstOrNull()?.code ?: "ETC"
    }

    // Phase 92: 회전·프로세스 종료 뒤에도 입력·편집 시트를 유지한다. 편집 대상은 id 만 저장하고 최신 목록에서 찾는다
    // Phase 237: 빠른 추가의 입력·줄·안내·오류를 한 상태로 두고, 전이는 [QuickAddQueue] 가 계산한다
    var quickAdd by rememberSaveable(stateSaver = QuickAddQueue.Saver) { mutableStateOf(QuickAddQueueState()) }
    val quickInput = quickAdd.inputText
    var showEditorSheet by rememberSaveable { mutableStateOf(false) }
    var editingItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editingItem = remember(items, editingItemId) {
        editingItemId?.let { id -> items.find { it.id == id } }
    }
    // 수정 중인 항목이 목록에서 사라지면(다른 가족이 삭제·입고) 시트를 닫는다. 복원 직후 목록이 비어 있는 동안은 기다린다
    var editingItemSeen by remember(editingItemId) { mutableStateOf(false) }
    // Phase 98: 한 번도 나타나지 않은 복원 대상(프로세스 종료 중 삭제)도 목록을 읽은 뒤 없으면 지운다
    LaunchedEffect(editingItemId, editingItem, loadedItemIds) {
        if (editingItem != null) {
            editingItemSeen = true
        } else if (
            SheetTargetPresence.shouldClose(editingItemId, editingItemSeen, foundNow = false) ||
            RestoredSheetTarget.shouldClear(editingItemId, loadedItemIds)
        ) {
            showEditorSheet = false
            editingItemId = null
        }
    }
    // Phase 113: 확인 창·이동 시트·삭제 대상도 회전 뒤에 남긴다(삭제 대상은 id 로 저장하고 최신 목록에서 찾음)
    var confirmClearPurchased by rememberSaveable { mutableStateOf(false) }
    // Phase 82: 시트를 열 때 본 구매 완료 항목 id. null 이면 시트가 닫힌 상태.
    var moveSnapshotRaw by rememberSaveable { mutableStateOf<LongArray?>(null) }
    val moveSnapshotIds: List<Long>? = moveSnapshotRaw?.toList()
    // Phase 113: 장소가 하나도 없을 때 `냉장고에 넣기` 를 누르면 시트 대신 안내
    var showNoLocationNotice by rememberSaveable { mutableStateOf(false) }
    val itemsToMove = remember(moveSnapshotRaw, items) {
        moveSnapshotIds?.let { MoveToInventorySnapshot.itemsToMove(it, items) }.orEmpty()
    }
    LaunchedEffect(moveSnapshotRaw, itemsToMove.isEmpty()) {
        // 시트를 연 뒤 대상이 모두 사라지면(다른 기기에서 입고·삭제) 닫는다
        if (moveSnapshotRaw != null && itemsToMove.isEmpty()) moveSnapshotRaw = null
    }
    var pendingDeleteItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    val pendingDeleteItem = remember(items, pendingDeleteItemId) {
        pendingDeleteItemId?.let { id -> items.find { it.id == id } }
    }

    // Phase 113: 빠른 추가는 성공했을 때만 입력을 비운다. 실패하면 입력을 두고 입력칸 아래에 이유를 보여 준다
    val quickAddError = quickAdd.error
    val headerStacked = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
    // Phase 211
    LaunchedEffect(householdName, loadedItemIds != null) { onLoadBuyAgain() }
    val buyAgainChips = remember(recentlyConsumed, activeItems, items) {
        BuyAgainChips.pick(
            consumed = recentlyConsumed,
            inStockNames = activeItems.map { it.name },
            unpurchasedNames = items.filter { !it.isPurchased }.map { it.name },
        )
    }
    // Phase 116: 진행 중 표시는 뷰모델에 둬 회전 뒤에도 다시 보내지 않는다. 보낸 입력은 회전에 저장해 두고
    // 결과가 오면(회전 뒤라도) 그 입력과 같을 때만 비운다
    val quickAddSaving = saveState.isSaving(SaveKeys.SHOPPING_QUICK_ADD)
    // Phase 231: 쉼표·줄바꿈으로 여러 이름을 넣으면 기존 한 개 추가 경로로 하나씩 보낸다. 줄의 맨 앞이
    // 지금 보내는 이름이고, 성공 결과가 오면 빼고 다음 이름을 보낸다. 입력칸에는 아직 추가하지 못한 이름만 남긴다
    // (회전·앱 종료 뒤에도 입력한 것을 잃지 않음).
    // Phase 231: 이미 있어 건너뛴 개수 안내(오류가 아니라 보통 색으로 보여 준다)
    val quickAddNotice = quickAdd.notice
    val quickAddQueueRunning = quickAdd.isRunning
    // Phase 231: 줄이 도는 동안은 요청 사이의 짧은 틈에도 한 개 추가 진행 중과 똑같이 막는다
    val quickAddBusy = quickAddSaving || quickAddQueueRunning

    // Phase 237: 새 상태를 담고, 보낼 이름이 있으면 기존 한 개 추가 경로로 보낸다
    fun applyQuickAdd(step: QuickAddStep) {
        quickAdd = step.state
        when (val effect = step.effect) {
            is QuickAddEffect.Submit ->
                onCreateItem(effect.name, defaultCategoryCode, 1.0, "개", null, SaveKeys.SHOPPING_QUICK_ADD)
            null -> Unit
        }
    }
    // Phase 231: 줄이 남았는데 진행 중인 요청도 결과도 없으면(요청이 결과 없이 취소됨) 입력칸이 잠긴 채 남지 않게 푼다
    val quickAddHasResult = saveState.results[SaveKeys.SHOPPING_QUICK_ADD] != null
    LaunchedEffect(quickAddQueueRunning, quickAddSaving, quickAddHasResult) {
        if (QuickAddQueue.needsWatchdog(quickAdd, quickAddSaving, quickAddHasResult)) {
            delay(QuickAddQueue.WATCHDOG_MS)
            applyQuickAdd(QuickAddQueue.onWatchdog(quickAdd))
        }
    }
    // Phase 255: 지금 넣는 묶음(한 번의 추가 누름)에서 이미 한 번 올렸는지
    var quickAddBatchScrolled by remember { mutableStateOf(false) }
    SaveResultEffect(
        SaveKeys.SHOPPING_QUICK_ADD,
        quickAdd.isAwaitingResult,
        saveState,
        // Phase 140: 빠른 추가 결과를 기다리던 중 앱이 종료됐으면 직전 저장 확인 안내
        // Phase 231: 이어서 추가하던 중이었으면 멈춘다(남은 이름은 입력칸에 있음)
        onLost = { applyQuickAdd(QuickAddQueue.onLost(quickAdd)) },
    ) { error ->
        // Phase 231: 여러 이름 추가 중 — 성공이면 방금 것을 빼고 다음 이름을 보내고, 실패면 멈춘다
        applyQuickAdd(QuickAddQueue.onResult(quickAdd, error == null, error, householdId))
        // Phase 253: 추가에 성공할 때마다(여러 이름이면 하나씩) 방금 넣은 행이 보이게 올린다
        // Phase 255: 여러 이름을 이어서 넣을 때 두 번째부터는 사용자가 목록을 건드리지 않았을 때만 올린다
        if (error == null) {
            noteOwnAdd(
                ShoppingOwnAddScroll.AFTER_SUCCESS_WINDOW_MS,
                confirmed = true,
                continuation = quickAddBatchScrolled,
            )
            quickAddBatchScrolled = true
        }
    }

    fun submitQuickAdd() {
        quickAddBatchScrolled = false
        // Phase 231: 구분자(쉼표·줄바꿈)가 있으면 이름을 나눈다. 구분자가 없으면 기존 한 개 추가 경로 그대로다
        applyQuickAdd(
            QuickAddQueue.submit(
                state = quickAdd,
                input = quickAdd.inputText,
                existingNames = unpurchasedItems.map { it.name },
                householdId = householdId,
                isSaving = quickAddSaving,
            ),
        )
    }

    // Phase 159: 행 콜백을 한 번만 만들어 모든 행이 같은 인스턴스를 받는다(행마다 id 를 잡은 새 람다를 만들지 않음).
    // Phase 255: 행을 누르면(체크·수정·삭제) 사용자가 목록을 넘겨받은 것으로 센다
    val toggleRow: (ShoppingItem) -> Unit = remember(onTogglePurchased) {
        { item ->
            userListInteractions++
            onTogglePurchased(item)
        }
    }
    val editRow: (Long) -> Unit = remember {
        { id ->
            userListInteractions++
            editingItemId = id
            showEditorSheet = true
        }
    }
    // Phase 138: 삭제를 보내는 중이면 다시 묻지 않는다
    val deleteRow: (Long) -> Unit = remember(saveState) {
        { id ->
            userListInteractions++
            if (!saveState.isSaving(ItemActionKeys.shoppingDelete(id))) pendingDeleteItemId = id
        }
    }

    val pullToRefreshState = rememberPullToRefreshState()
    LaunchedEffect(isRefreshing) {
        if (!isRefreshing) {
            pullToRefreshState.snapTo(0f)
        }
    }

    // Phase 248: 제목·바로 추가 칸·그 안내는 목록 밖에 고정한다. 목록 안의 한 칸일 때는 위에 배너가 생기거나
    // 목록을 내리면 입력칸이 밀려 내려가거나 화면 밖으로 나가, 이어서 등록하기 불편했다.
    // Phase 255: 고정 구역의 내용은 한 번만 적고, 화면이 충분히 높으면 목록 위에 고정하고 낮으면(가로 화면 등)
    // 예전처럼 목록의 첫 칸으로 넣어 함께 움직이게 한다([PinnedHeaderPolicy])
    val pinHeader = PinnedHeaderPolicy.shouldPin(LocalConfiguration.current.screenHeightDp, LocalDensity.current.fontScale)
    val pinnedHeader: @Composable () -> Unit = {
      Column(modifier = Modifier.fillMaxWidth()) {
        run {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "장보기",
                        style = MaterialTheme.typography.titleLarge,
                        color = FreshKitchenColors.TextPrimary,
                        // Phase 130: 화면 구역 제목
                        modifier = Modifier.semantics { heading() },
                    )
                    if (unpurchasedItems.isNotEmpty()) {
                        Text(
                            text = "${unpurchasedItems.size}",
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.Primary,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Phase 220: 큰 글씨에서는 아래 줄로 내린다(공유 버튼이 생긴 뒤 한 줄에 다 들어가지 않아
                    // 맨 끝의 새로고침이 잘렸다)
                    if (purchasedItems.isNotEmpty() && !headerStacked) {
                        TextButton(onClick = { confirmClearPurchased = true }) {
                            Text(
                                text = "완료 비우기",
                                style = MaterialTheme.typography.labelLarge,
                                color = FreshKitchenColors.TextSecondary,
                            )
                        }
                    }
                    // Phase 208: 살 것을 글로 공유(카카오톡·문자 등). 살 것이 있을 때만 보인다
                    val shareText = remember(items) { ShoppingShareText.build(items) }
                    if (shareText != null) {
                        val shareContext = LocalContext.current
                        IconButton(
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, shareText)
                                }
                                runCatching {
                                    shareContext.startActivity(
                                        Intent.createChooser(send, ShoppingShareText.CHOOSER_TITLE),
                                    )
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Share,
                                contentDescription = ShoppingShareText.CONTENT_DESCRIPTION,
                                tint = FreshKitchenColors.TextSecondary,
                            )
                        }
                    }
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "새로고침",
                            tint = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
            }
        }
        // 2. Inline 1-Second Quick-Add Bar
        run {
            Surface(
                modifier = Modifier
                    .padding(top = SectionGap)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                shape = RoundedCornerShape(16.dp),
                color = FreshKitchenColors.SurfaceWhite,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (quickInput.isEmpty()) {
                            Text(
                                // Phase 253: 큰 글씨에서는 긴 안내가 잘려 짧은 글로 바꾼다
                                text = ShoppingQuickAddPlaceholder.text(householdName, LocalDensity.current.fontScale),
                                style = MaterialTheme.typography.bodyMedium,
                                color = FreshKitchenColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = quickInput,
                            onValueChange = {
                                // Phase 231: 여러 이름을 이어서 추가하는 동안에는 입력을 바꾸지 않는다(남은 이름을 화면이
                                // 고쳐 씀). `readOnly` 로 잠그면 키보드가 내려갔다 올라올 수 있어 입력만 무시한다.
                                // 구분자가 없으면 지금까지처럼 이름 한도, 있으면 여러 이름이 들어가게 더 길게.
                                // 붙여 넣은 줄바꿈·탭은 쉼표로 바꿔 한 줄에서도 모두 보이게 한다
                                applyQuickAdd(QuickAddQueue.onInputChanged(quickAdd, it))
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = FreshKitchenColors.TextPrimary,
                            ),
                            cursorBrush = SolidColor(FreshKitchenColors.Primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitQuickAdd() }),
                            // Phase 92: 라벨 없는 입력칸에 이름을 붙인다
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "장보기 품목 바로 추가" },
                        )
                    }

                    if (quickInput.isNotBlank()) {
                        Button(
                            onClick = { submitQuickAdd() },
                            enabled = !quickAddBusy,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 36.dp),
                        ) {
                            Text("추가", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        // Phase 130: 버튼은 기본 48dp 누름 영역, 아이콘 크기만 지정
                        IconButton(
                            onClick = {
                                editingItemId = null
                                showEditorSheet = true
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "상세 입력으로 추가",
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }
        }
        // Phase 208: 입력한 이름이 이미 장보기·냉장고에 있으면 알려 준다(추가는 그대로 할 수 있음)
        // Phase 231: 여러 이름(구분자 있음)을 넣는 중이거나 이어서 추가하는 중에는 안내를 숨긴다(이미 있는 이름은 건너뜀)
        val alreadyHaveHint = if (
            quickAddError == null && !quickAddQueueRunning && !ShoppingMultiAdd.hasSeparator(quickInput)
        ) {
            ShoppingAlreadyHave.hint(
                input = quickInput,
                unpurchasedNames = unpurchasedItems.map { it.name },
                inStock = activeItems.map { it.name to SameItemMatcher.candidateLabel(it) },
            )
        } else {
            null
        }
        if (alreadyHaveHint != null) {
            run {
                Text(
                    text = alreadyHaveHint,
                    style = MaterialTheme.typography.bodySmall,
                    // Phase 253: 고정된 입력 구역이 한없이 커지지 않게 두 줄까지만
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = FreshKitchenColors.TextSecondary,
                    modifier = Modifier
                        .padding(top = SectionGap)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        // Phase 231: 이미 있어 건너뛴 개수 안내
        if (quickAddNotice != null) {
            run {
                Text(
                    text = quickAddNotice.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    // Phase 253: 고정된 입력 구역이 한없이 커지지 않게 두 줄까지만
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = FreshKitchenColors.TextSecondary,
                    modifier = Modifier
                        .padding(top = SectionGap)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        if (quickAddError != null) {
            run {
                Text(
                    text = quickAddError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    // Phase 253: 고정된 입력 구역이 한없이 커지지 않게 두 줄까지만
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(top = SectionGap)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
      }
    }
    // Phase 269: `냉장고에 넣기` — 목록 안 작은 버튼과 아래 고정 버튼이 같은 동작을 쓴다
    val openMoveSheet: () -> Unit = {
        if (MoveToInventoryEntry.canOpenSheet(flatLocations.size)) {
            moveSnapshotRaw = MoveSheetStateCodec.encodeIds(MoveToInventorySnapshot.take(purchasedItems))
        } else {
            showNoLocationNotice = true
        }
    }
    // Phase 269: 구매한 품목이 있으면 화면 아래에 `구매한 N개 냉장고에 넣기`를 고정한다(살 것이 많으면 목록 끝의
    // 작은 버튼까지 내려야 했다). 낮은 화면이거나 키보드가 올라와 있으면 고정하지 않는다(목록 자리를 남김)
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val pinMoveBar = ShoppingMoveBar.shouldPin(
        screenHeightDp = LocalConfiguration.current.screenHeightDp,
        purchasedCount = purchasedItems.size,
        keyboardVisible = imeVisible,
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.CanvasBackground),
    ) {
        if (pinHeader) pinnedHeader()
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
            .background(FreshKitchenColors.CanvasBackground)
            // Phase 253: 키보드가 올라오면 목록만 그만큼 줄여 마지막 행까지 키보드 위로 올릴 수 있게 한다
            // (위에 고정한 제목·입력칸은 움직이지 않는다. 하단 바 높이는 바깥에서 이미 소비해 겹쳐 더해지지 않음)
            .imePadding(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
            // Phase 159: 행마다 한 칸이라 칸 사이 간격 대신 구역 첫 칸 위에 [SectionGap] 을 둔다
        ) {
        // 1. Minimal Header (Title + Count + Actions)
        // Phase 255: 낮은 화면에서는 제목·바로 추가 칸이 목록의 첫 칸이다(Phase 248 이전과 같이 함께 움직임)
        if (!pinHeader) {
            item(key = "header-pinned-block", contentType = "header-pinned-block") { pinnedHeader() }
        }

        if (headerStacked && purchasedItems.isNotEmpty()) {
            item(key = "header-clear-purchased") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = { confirmClearPurchased = true }) {
                        Text(
                            text = "완료 비우기",
                            style = MaterialTheme.typography.labelLarge,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
            }
        }

        // 1.5. Phase 46: 오프라인에서 한 체크가 아직 서버에 반영되지 않았을 때 안내 (냉장고 탭 동기화 배너와 같은 모양)
        if (pendingSyncCount > 0) {
            item(key = "pending-sync-banner") {
                Surface(
                    modifier = Modifier
                        .padding(top = SectionGap)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = FreshKitchenColors.TodayBg,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudOff,
                            contentDescription = null,
                            tint = FreshKitchenColors.TodayText,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "체크 ${pendingSyncCount}건을 기기에 저장했어요. 연결되면 자동으로 반영돼요.",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRefresh) {
                            Text(
                                text = "지금 반영",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.Primary,
                            )
                        }
                    }
                }
            }
        }


        // Phase 211: 최근 다 먹은 것 가운데 지금 냉장고에도 장보기에도 없는 것을 칩으로 보여 준다
        if (buyAgainChips.isNotEmpty()) {
            item(key = "buy-again") {
                Column(
                    modifier = Modifier
                        .padding(top = SectionGap)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = BuyAgainChips.TITLE,
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(buyAgainChips, key = { it.name }) { entry ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = FreshKitchenColors.SurfaceWhite,
                                border = BorderStroke(1.dp, FreshKitchenColors.Primary.copy(alpha = 0.25f)),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = BuyAgainChips.CLICK_LABEL,
                                    ) {
                                        onBuyAgain(entry)
                                        // Phase 253: 결과를 화면이 받지 않아, 누른 뒤 새 행이 생기면 올린다
                                        noteOwnAdd(ShoppingOwnAddScroll.AFTER_TAP_WINDOW_MS, confirmed = false)
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Add,
                                        contentDescription = null,
                                        tint = FreshKitchenColors.Primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = FreshKitchenColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        // 가로 목록은 폭 제한이 없어 긴 이름이 줄어들지 않는다
                                        modifier = Modifier.widthIn(max = 200.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }


        // 3. Pending Grouped Checklist
        // Phase 159: 최대 500개라 항목마다 지연 목록 한 칸(키 = 구역 접두어 + id). 첫·끝 행 모서리와 행 사이 구분선으로
        // 한 장의 카드처럼 보이게 하고, 체크 하나에 목록 전체를 다시 배치하지 않으며 톡백이 행마다 넘어간다.
        if (InitialListLoading.showPlaceholder(isInitialLoading, items.isEmpty())) {
            // Phase 253: 아직 읽지 않았는데 `비어 있어요` 가 잠깐 보였다가 목록으로 바뀌지 않게 한다
            item(key = "shopping-loading", contentType = ShoppingListKeys.CONTENT_TYPE_EMPTY) {
                InitialListLoadingRow(modifier = Modifier.padding(top = SectionGap))
            }
        } else if (items.isEmpty()) {
            item(key = "shopping-empty", contentType = ShoppingListKeys.CONTENT_TYPE_EMPTY) {
                Surface(
                    modifier = Modifier
                        .padding(top = SectionGap)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = FreshKitchenShapes.Card,
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(FreshKitchenColors.SurfaceMuted),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ShoppingCart,
                                contentDescription = null,
                                tint = FreshKitchenColors.TextMuted,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "장보기 목록이 비어 있어요",
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "위 입력창에 바로 적거나 + 버튼으로 추가해 보세요.",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                }
            }
        } else {
            itemsIndexed(
                items = unpurchasedItems,
                key = { _, item -> ShoppingListKeys.unpurchased(item.id) },
                contentType = { _, _ -> ShoppingListKeys.CONTENT_TYPE_ROW },
            ) { index, item ->
                ShoppingCardRow(
                    item = item,
                    position = ShoppingRowPosition.of(index, unpurchasedItems.size),
                    topGap = SectionGap,
                    containerColor = FreshKitchenColors.SurfaceWhite,
                    categories = categories,
                    onTogglePurchased = toggleRow,
                    onEdit = editRow,
                    onDelete = deleteRow,
                )
            }
        }

        // 4. Purchased Section (Clean Muted Card)
        if (purchasedItems.isNotEmpty()) {
            item(key = "purchased-header", contentType = ShoppingListKeys.CONTENT_TYPE_PURCHASED_HEADER) {
                Row(
                    modifier = Modifier
                        .padding(top = SectionGap)
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 16.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "구매 완료 ${purchasedItems.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    // Phase 113: 장소가 없어도 버튼은 보이고, 누르면 장소를 먼저 추가하라고 안내한다
                    Box {
                        TextButton(
                            onClick = openMoveSheet,
                            enabled = !isMovingToInventory,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Kitchen,
                                contentDescription = null,
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "냉장고에 넣기",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.Primary,
                            )
                        }
                    }
                }
            }
            itemsIndexed(
                items = purchasedItems,
                key = { _, item -> ShoppingListKeys.purchased(item.id) },
                contentType = { _, _ -> ShoppingListKeys.CONTENT_TYPE_ROW },
            ) { index, item ->
                ShoppingCardRow(
                    item = item,
                    position = ShoppingRowPosition.of(index, purchasedItems.size),
                    topGap = 8.dp,
                    containerColor = PurchasedCardColor,
                    categories = categories,
                    onTogglePurchased = toggleRow,
                    onEdit = editRow,
                    onDelete = deleteRow,
                )
            }
        }
    }
    }
        // Phase 269: 아래 고정 버튼 — 목록(weight 1) 아래라 마지막 행을 가리지 않는다
        if (pinMoveBar) {
            Surface(color = FreshKitchenColors.SurfaceWhite, shadowElevation = 6.dp) {
                Button(
                    onClick = openMoveSheet,
                    enabled = !isMovingToInventory,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .heightIn(min = 50.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Kitchen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = ShoppingMoveBar.label(purchasedItems.size),
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    if (moveSnapshotIds != null && itemsToMove.isNotEmpty() && flatLocations.isNotEmpty()) {
        MovePurchasedToInventoryBottomSheet(
            purchasedItems = itemsToMove,
            flatLocations = flatLocations,
            activeItems = activeItems,
            isMoving = isMovingToInventory,
            registrationRecords = registrationRecords,
            onDismiss = { moveSnapshotRaw = null },
            onConfirm = { entries, report ->
                // Phase 113: 모두 성공했을 때만 닫는다(실패하면 선택을 두고 시트 안에 이유를 보여 줌)
                onMoveToInventory(entries) { outcome ->
                    if (outcome.closeSheet) moveSnapshotRaw = null
                    report(outcome)
                }
            },
        )
    }

    if (showNoLocationNotice) {
        AlertDialog(
            onDismissRequest = { showNoLocationNotice = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = {
                Text(
                    text = "보관 장소가 없어요",
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
            },
            text = {
                Text(
                    text = MoveToInventoryEntry.NO_LOCATION_MESSAGE,
                    color = FreshKitchenColors.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { showNoLocationNotice = false }) {
                    Text("확인", color = FreshKitchenColors.Primary, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    if (showEditorSheet && (editingItemId == null || editingItem != null)) {
        ShoppingItemEditorBottomSheet(
            initialItem = editingItem,
            categories = categories,
            onDismiss = {
                showEditorSheet = false
                editingItemId = null
            },
            saveKey = editingItem?.let { SaveKeys.shoppingUpdate(it.id) } ?: SaveKeys.SHOPPING_CREATE,
            saveState = saveState,
            onSave = { initial, edited ->
                val target = editingItem
                if (target == null) {
                    val fields = edited.normalized()
                    onCreateItem(
                        fields.name,
                        fields.category,
                        fields.quantity,
                        fields.unit,
                        fields.memo.takeIf { it.isNotEmpty() },
                        SaveKeys.SHOPPING_CREATE,
                    )
                } else {
                    onUpdateItem(target.id, initial, edited)
                }
            },
            // Phase 113: 성공했을 때만 시트를 닫고, 실패하면 입력을 두고 시트 안에 이유를 보여 준다
            onSaved = {
                // Phase 253: 새로 추가했을 때만 방금 넣은 행이 보이게 올린다(수정은 그 자리 그대로)
                if (editingItem == null) noteOwnAdd(ShoppingOwnAddScroll.AFTER_SUCCESS_WINDOW_MS, confirmed = true)
                showEditorSheet = false
                editingItemId = null
            },
        )
    }

    if (confirmClearPurchased) {
        AlertDialog(
            onDismissRequest = { confirmClearPurchased = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = {
                Text(
                    text = "구매 완료 항목 비우기",
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
            },
            text = {
                Text(
                    text = "구매 완료로 표시된 ${purchasedItems.size}개 품목을 리스트에서 삭제할까요?",
                    color = FreshKitchenColors.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearPurchased = false
                        onClearPurchased()
                    },
                ) {
                    Text("비우기", color = FreshKitchenColors.ExpiredText, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPurchased = false }) {
                    Text("취소", color = FreshKitchenColors.TextMuted)
                }
            },
        )
    }

    pendingDeleteItem?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteItemId = null },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = {
                Text(
                    text = "장보기 품목 삭제",
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
            },
            text = {
                Text(
                    text = "'${target.name}' 항목을 삭제할까요?",
                    color = FreshKitchenColors.TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteItemId = null
                        onDeleteItem(target.id)
                    },
                ) {
                    Text("삭제", color = FreshKitchenColors.ExpiredText, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItemId = null }) {
                    Text("취소", color = FreshKitchenColors.TextMuted)
                }
            },
        )
    }
}

/** Phase 159: 구역 사이 간격(예전 목록 칸 사이 12dp). */
private val SectionGap = 12.dp

/** Phase 159: 구매 완료 카드 바탕(예전 한 장 카드와 같은 반투명 흰색). */
private val PurchasedCardColor = FreshKitchenColors.SurfaceWhite.copy(alpha = 0.78f)

private val RowCornerRadius = 20.dp
private val RowShapeSingle = RoundedCornerShape(RowCornerRadius)
private val RowShapeFirst = RoundedCornerShape(topStart = RowCornerRadius, topEnd = RowCornerRadius)
private val RowShapeLast = RoundedCornerShape(bottomStart = RowCornerRadius, bottomEnd = RowCornerRadius)
private val RowShapeMiddle = RoundedCornerShape(0.dp)

private fun ShoppingRowPosition.shape(): RoundedCornerShape = when (this) {
    ShoppingRowPosition.SINGLE -> RowShapeSingle
    ShoppingRowPosition.FIRST -> RowShapeFirst
    ShoppingRowPosition.MIDDLE -> RowShapeMiddle
    ShoppingRowPosition.LAST -> RowShapeLast
}

/**
 * Phase 159: 지연 목록 한 칸 = 장보기 한 행. 첫 행 위에만 [topGap], 위치에 맞는 모서리, 끝 행이 아니면 아래 구분선.
 * 콜백은 화면에서 한 번 만든 것을 받아 행이 다시 그려질 때 새 람다가 생기지 않는다.
 */
@Composable
private fun ShoppingCardRow(
    item: ShoppingItem,
    position: ShoppingRowPosition,
    topGap: Dp,
    containerColor: Color,
    categories: List<HouseholdCategory>,
    onTogglePurchased: (ShoppingItem) -> Unit,
    onEdit: (Long) -> Unit,
    onDelete: (Long) -> Unit,
) {
    Surface(
        modifier = Modifier
            .padding(top = if (position.roundTop) topGap else 0.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = position.shape(),
        color = containerColor,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ShoppingChecklistRow(
                item = item,
                categories = categories,
                onTogglePurchased = onTogglePurchased,
                onEdit = onEdit,
                onDelete = onDelete,
            )
            if (position.showDividerBelow) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = 52.dp, end = 16.dp),
                    thickness = 0.5.dp,
                    color = FreshKitchenColors.CanvasBackground,
                )
            }
        }
    }
}

@Composable
private fun ShoppingChecklistRow(
    item: ShoppingItem,
    categories: List<HouseholdCategory>,
    onTogglePurchased: (ShoppingItem) -> Unit,
    onEdit: (Long) -> Unit,
    onDelete: (Long) -> Unit,
) {
    val purchased = item.isPurchased
    val categoryVisual = remember(item.category, categories) {
        resolveCategoryVisual(item.category, categories)
    }
    // Phase 92: 재고와 같은 수량 표기(큰 수량도 지수 표기 없음)
    val formattedQty = remember(item.quantity, item.unit) {
        ShoppingQuantityText.format(item.quantity, item.unit)
    }
    val purchasedSummary = remember(item.purchasedByNickname, item.purchasedAt) {
        val who = item.purchasedByNickname?.takeIf { it.isNotBlank() }?.let { "${it}님 구매" }
            ?: "구매 완료"
        val timeText = ShoppingPurchasedTime.format(item.purchasedAt)
        if (timeText != null) "$who · $timeText" else who
    }

    val stackedRow = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)

    // Phase 113: 행 전체가 체크 상자 역할(상태 읽힘). 앞의 동그라미는 장식이라 따로 초점을 받지 않는다.
    // 행 높이(위아래 12dp + 내용)·전체 폭이 누르는 영역이라 48dp 이상을 유지한다.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = purchased,
                role = Role.Checkbox,
                onValueChange = { onTogglePurchased(item) },
            )
            .padding(start = 10.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(36.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (purchased) Icons.Rounded.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (purchased) FreshKitchenColors.Primary else FreshKitchenColors.NeutralTrack,
                modifier = Modifier.size(22.dp),
            )
        }

        Spacer(Modifier.width(4.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.titleSmall,
                color = if (purchased) FreshKitchenColors.TextMuted else FreshKitchenColors.TextPrimary,
                textDecoration = if (purchased) TextDecoration.LineThrough else TextDecoration.None,
                // Phase 269: 큰 글씨에서는 이름을 두 줄까지(한 줄이면 서너 글자에서 잘렸다)
                maxLines = ShoppingStackedRow.nameMaxLines(stackedRow),
                overflow = TextOverflow.Ellipsis,
            )
            // Phase 269: 큰 글씨에서는 메모(`된장찌개용 · 200g`)를 분류와 한 줄에 넣지 않고 따로 한 줄로 둔다
            val memoOwnLine = ShoppingStackedRow.memoOnOwnLine(stackedRow, item.memo)
            val subtitle = buildString {
                append(categoryVisual.label)
                if (!item.memo.isNullOrBlank() && !memoOwnLine) {
                    append(" · ")
                    append(item.memo)
                }
                if (item.isPendingSync) {
                    append(" · 반영 대기")
                } else if (purchased) {
                    append(" · ")
                    append(purchasedSummary)
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (memoOwnLine) {
                Text(
                    text = item.memo.orEmpty().trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Phase 130: 큰 글꼴(1.3배 이상)에서는 수량 칩을 이름 아래 줄로
            if (stackedRow) {
                ShoppingQuantityChip(formattedQty)
            }
        }

        Spacer(Modifier.width(8.dp))

        // Phase 113: 긴 단위가 이름을 밀어내지 않게 폭 제한·한 줄 말줄임
        if (!stackedRow) {
            ShoppingQuantityChip(formattedQty)
        }

        // Phase 92: 터치 영역 48dp
        val editButton: @Composable () -> Unit = {
            IconButton(
                onClick = { onEdit(item.id) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = "${item.name} 수정",
                    tint = FreshKitchenColors.TextMuted,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        val deleteButton: @Composable () -> Unit = {
            IconButton(
                onClick = { onDelete(item.id) },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "${item.name} 삭제",
                    tint = FreshKitchenColors.TextMuted,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        // Phase 269: 큰 글씨에서는 수정·삭제 버튼을 위아래로 놓아 이름 칸이 48dp 더 넓어진다
        // (수정 창에는 삭제가 없어 행의 삭제 버튼은 남긴다 — 행은 이미 두 버튼 높이보다 크다)
        if (stackedRow) {
            Column {
                editButton()
                deleteButton()
            }
        } else {
            editButton()
            deleteButton()
        }
    }
}

/** Phase 113·130: 장보기 행 수량 칩(폭 제한·한 줄 말줄임). */
@Composable
private fun ShoppingQuantityChip(formattedQty: String) {
    Surface(
        shape = FreshKitchenShapes.Pill,
        color = FreshKitchenColors.SurfaceMuted,
        modifier = Modifier.widthIn(max = 96.dp),
    ) {
        Text(
            text = formattedQty,
            style = MaterialTheme.typography.labelSmall,
            color = FreshKitchenColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ShoppingItemEditorBottomSheet(
    initialItem: ShoppingItem?,
    categories: List<HouseholdCategory>,
    onDismiss: () -> Unit,
    /** Phase 116: 저장 진행 중 표시·결과 이름과 상태(회전 뒤 다시 만든 시트도 같은 결과를 받음). */
    saveKey: String,
    saveState: SaveRequestUiState,
    /** Phase 92: 시트를 열 때 값([initial])과 편집한 값([edited]). */
    onSave: (initial: ShoppingEditFields, edited: ShoppingEditFields) -> Unit,
    /** Phase 113: 저장 성공 — 시트를 닫는다. 실패 문구는 시트 안에 보여 준다. */
    onSaved: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val availableCategories = remember(categories) { effectiveCategories(categories) }
    // Phase 92: 입력값은 항목 id 기준으로 저장해 회전·프로세스 종료·목록 갱신에도 유지한다.
    // 열 때 값([initialFields])도 저장해 두고 바뀐 필드만 보내는 데 쓴다.
    val itemKey = initialItem?.id
    val initialFields = rememberSaveable(itemKey, saver = ShoppingEditFieldsSaver) {
        initialItem?.let(ShoppingEditFields::fromItem) ?: ShoppingEditFields(
            name = "",
            category = availableCategories.firstOrNull()?.code ?: "ETC",
            quantity = 1.0,
            unit = "개",
            memo = "",
        )
    }
    var name by rememberSaveable(itemKey) { mutableStateOf(initialFields.name) }
    var category by rememberSaveable(itemKey) { mutableStateOf(initialFields.category) }
    var quantityText by rememberSaveable(itemKey) {
        mutableStateOf(ConsumePresets.formatQuantity(initialFields.quantity))
    }
    var unit by rememberSaveable(itemKey) { mutableStateOf(initialFields.unit) }
    var memo by rememberSaveable(itemKey) { mutableStateOf(initialFields.memo) }
    // Phase 113: 저장 실패 문구(입력은 그대로). 저장 중에는 버튼을 막아 두 번 보내지 않는다
    var saveError by rememberSaveable(itemKey) { mutableStateOf<String?>(null) }
    // Phase 116: 저장을 눌러 결과를 기다리는 중(회전에 저장). 버튼은 뷰모델의 진행 중 표시로 막는다
    var awaitingResult by rememberSaveable(itemKey) { mutableStateOf(false) }
    val saving = saveState.isSaving(saveKey)
    // Phase 139: 성공 없이 닫으면 이 창의 중복 방지 키를 버린다(다시 열어 같은 내용을 만들면 새 요청)
    val closeWithoutSave: () -> Unit = {
        saveState.dropSubmission(saveKey)
        onDismiss()
    }
    // Phase 140: 추가 시트가 결과를 기다리던 중 앱이 종료됐으면 직전 저장 확인 안내
    SaveResultEffect(
        saveKey,
        awaitingResult,
        saveState,
        onLost = {
            awaitingResult = false
            if (initialItem == null) saveError = RestoreNotices.SAVE_IN_FLIGHT
        },
    ) { error ->
        awaitingResult = false
        val outcome = ItemEditSaveOutcome.of(error)
        if (outcome.closeSheet) onSaved() else saveError = outcome.errorText
    }

    // Phase 92: 품목 수정과 같은 수량 검사(0 이하·상한 초과·형식 오류)와 입력칸 아래 오류 문구
    val quantityState = validateQuantityText(quantityText)
    val parsedQty = quantityState.value
    val canSave = name.trim().isNotEmpty() && parsedQty != null && !saving

    ModalBottomSheet(
        onDismissRequest = closeWithoutSave,
        sheetState = sheetState,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Sheet,
        dragHandle = { FreshSheetDragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Phase 253: 입력칸만 스크롤하고 오류 문구와 저장 버튼은 아래에 고정한다
            // (큰 글씨·키보드로 시트가 화면보다 길어지면 저장 버튼에 닿을 수 없었다)
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            Text(
                text = if (initialItem == null) "장보기 품목 추가" else "장보기 품목 수정",
                style = MaterialTheme.typography.titleMedium,
                color = FreshKitchenColors.TextPrimary,
                // Phase 130: 화면 구역 제목
                modifier = Modifier.semantics { heading() },
            )

            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = ShoppingInputLimits.cap(it, ShoppingInputLimits.NAME_MAX)
                    saveError = null
                },
                label = { Text("품목명") },
                placeholder = { Text("예: 서울우유 1L, 양파") },
                singleLine = true,
                shape = FreshKitchenShapes.Control,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = FreshKitchenColors.Primary,
                    unfocusedBorderColor = FreshKitchenColors.BorderSubtle,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "카테고리",
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextMuted,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    availableCategories.forEach { cat ->
                        val selected = category.equals(cat.code, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { category = cat.code },
                            label = { Text(cat.name, style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = FreshKitchenColors.TextPrimary,
                                selectedLabelColor = Color.White,
                                containerColor = FreshKitchenColors.SurfaceMuted,
                                labelColor = FreshKitchenColors.TextSecondary,
                            ),
                            border = null,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = quantityText,
                    onValueChange = {
                        quantityText = it
                        saveError = null
                    },
                    label = { Text("수량") },
                    isError = quantityState.error != null,
                    supportingText = quantityState.error?.let { message -> { Text(message) } },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    shape = FreshKitchenShapes.Control,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FreshKitchenColors.Primary,
                        unfocusedBorderColor = FreshKitchenColors.BorderSubtle,
                    ),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = unit,
                    onValueChange = {
                        unit = ShoppingInputLimits.cap(it, ShoppingInputLimits.UNIT_MAX)
                        saveError = null
                    },
                    label = { Text("단위") },
                    placeholder = { Text("개, 팩, 봉") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FreshKitchenColors.Primary,
                        unfocusedBorderColor = FreshKitchenColors.BorderSubtle,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = memo,
                onValueChange = {
                    memo = ShoppingInputLimits.cap(it, ShoppingInputLimits.MEMO_MAX)
                    saveError = null
                },
                label = { Text("메모 (선택)") },
                placeholder = { Text("예: 1+1 행사 제품") },
                singleLine = true,
                shape = FreshKitchenShapes.Control,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = FreshKitchenColors.Primary,
                    unfocusedBorderColor = FreshKitchenColors.BorderSubtle,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            }

            saveError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Button(
                onClick = {
                    val qty = parsedQty ?: return@Button
                    awaitingResult = true
                    saveError = null
                    onSave(
                        initialFields,
                        ShoppingEditFields(
                            name = name,
                            category = category,
                            quantity = qty,
                            unit = unit,
                            memo = memo,
                        ).normalized(),
                    )
                },
                enabled = canSave,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
            ) {
                Text(
                    text = if (initialItem == null) "리스트에 추가" else "수정 저장",
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MovePurchasedToInventoryBottomSheet(
    purchasedItems: List<ShoppingItem>,
    flatLocations: List<StorageLocationNode>,
    activeItems: List<FoodItem>,
    isMoving: Boolean,
    /** Phase 144: 이 가구 등록 기록(같은 이름을 지난번에 넣은 장소를 기본으로). */
    registrationRecords: List<RegistrationRecord>,
    onDismiss: () -> Unit,
    /** Phase 113: [report] 로 결과를 받아 실패 문구를 보여 주고, 단위 불일치 품목의 합치기를 끈다. */
    onConfirm: (entries: List<MoveShoppingItemEntryDto>, report: (ShoppingMoveOutcome) -> Unit) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val locationIds = remember(flatLocations) { flatLocations.map { it.id } }
    val fallbackLocationId = flatLocations.first().id
    // Phase 144: 품목마다 고른 장소·유통기한(고르지 않은 품목은 지난번 장소·기한 없음). 회전 뒤에도 남긴다.
    var chosenLocationRaw by rememberSaveable { mutableStateOf(LongArray(0)) }
    val chosenLocations: Map<Long, Long> = MoveSheetStateCodec.decodeMap(chosenLocationRaw)
    var chosenExpiryRaw by rememberSaveable { mutableStateOf(LongArray(0)) }
    val chosenExpiry: Map<Long, String> = PurchasedMoveSheet.decodeExpiry(chosenExpiryRaw)
    var datePickerForId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pastConfirmDate by rememberSaveable { mutableStateOf<String?>(null) }
    var moveError by rememberSaveable { mutableStateOf<String?>(null) }

    fun defaultLocationOf(item: ShoppingItem): Long =
        PurchasedMoveSheet.defaultLocation(item.name, registrationRecords, locationIds, fallbackLocationId)

    fun locationOf(item: ShoppingItem): Long =
        chosenLocations[item.id]?.takeIf { it in locationIds } ?: defaultLocationOf(item)

    // Phase 38: 구매 완료 항목별 같은 품목 후보 (명세 5.3 찾기 규칙)
    val candidatesByShoppingId = remember(purchasedItems, activeItems) {
        purchasedItems.associate { it.id to SameItemMatcher.findCandidates(it.name, it.unit, activeItems) }
            .filterValues { it.isNotEmpty() }
    }
    // 스위치 기본 켬. 끈 항목만 기억한다.
    var mergeOffRaw by rememberSaveable { mutableStateOf(LongArray(0)) }
    val mergeOffIds: Set<Long> = MoveSheetStateCodec.decodeIds(mergeOffRaw)
    // 사용자가 고른 후보 (없으면 첫 후보)
    var chosenTargetRaw by rememberSaveable { mutableStateOf(LongArray(0)) }
    val chosenTargetIds: Map<Long, Long> = MoveSheetStateCodec.decodeMap(chosenTargetRaw)

    fun mergeTargetOf(shoppingId: Long): FoodItem? {
        if (shoppingId in mergeOffIds) return null
        val candidates = candidatesByShoppingId[shoppingId] ?: return null
        return candidates.firstOrNull { it.id == chosenTargetIds[shoppingId] } ?: candidates.first()
    }

    val targets = purchasedItems.associate { it.id to mergeTargetOf(it.id) }

    fun buildEntries(): List<MoveShoppingItemEntryDto> = PurchasedMoveSheet.buildEntries(
        items = purchasedItems,
        chosenLocations = chosenLocations,
        chosenExpiry = chosenExpiry,
        mergeTargets = targets,
        validLocationIds = locationIds,
        defaultLocationOf = ::defaultLocationOf,
    ).map { it.toDto() }

    fun send() {
        moveError = null
        onConfirm(buildEntries()) { outcome ->
            moveError = outcome.errorText
            // 단위 불일치 품목은 합치기를 꺼서 다시 누르면 새 품목으로 넣는다
            outcome.mergeOffShoppingItemId?.let { id ->
                mergeOffRaw = MoveSheetStateCodec.encodeIds(MoveSheetStateCodec.decodeIds(mergeOffRaw) + id)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Sheet,
        dragHandle = { FreshSheetDragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = PurchasedMoveSheet.title(purchasedItems.size),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 130: 화면 구역 제목
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = PurchasedMoveSheet.CAPTION,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }

            if (candidatesByShoppingId.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "이미 냉장고에 있는 품목",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                        // Phase 222: 구역 제목으로 읽히게
                        modifier = Modifier.semantics { heading() },
                    )
                    purchasedItems.forEach { shopping ->
                        val candidates = candidatesByShoppingId[shopping.id] ?: return@forEach
                        MergeCandidateRow(
                            shopping = shopping,
                            candidates = candidates,
                            mergeEnabled = shopping.id !in mergeOffIds,
                            target = mergeTargetOf(shopping.id) ?: candidates.first(),
                            onToggle = { on ->
                                val current = MoveSheetStateCodec.decodeIds(mergeOffRaw)
                                mergeOffRaw = MoveSheetStateCodec.encodeIds(
                                    if (on) current - shopping.id else current + shopping.id,
                                )
                            },
                            onChooseTarget = { item ->
                                chosenTargetRaw = MoveSheetStateCodec.encodeMap(
                                    MoveSheetStateCodec.decodeMap(chosenTargetRaw) + (shopping.id to item.id),
                                )
                            },
                        )
                    }
                }
            }

            // Phase 144: 품목마다 장소·유통기한
            Column {
                purchasedItems.forEach { item ->
                    HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                    val target = targets[item.id]
                    PurchasedMoveRow(
                        item = item,
                        mergeTarget = target,
                        flatLocations = flatLocations,
                        locationId = locationOf(item),
                        expiryDate = chosenExpiry[item.id],
                        showExpiry = target == null || !SameItemMatcher.isNoExpiry(target),
                        enabled = !isMoving,
                        onChooseLocation = { locId ->
                            chosenLocationRaw = MoveSheetStateCodec.encodeMap(chosenLocations + (item.id to locId))
                        },
                        onPickExpiry = { datePickerForId = item.id },
                        onQuickExpiry = { days ->
                            chosenExpiryRaw = PurchasedMoveSheet.encodeExpiry(
                                chosenExpiry + (item.id to MoveQuickExpiry.dateAfter(days)),
                            )
                        },
                        onClearExpiry = {
                            chosenExpiryRaw = PurchasedMoveSheet.encodeExpiry(chosenExpiry - item.id)
                        },
                    )
                }
                HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
            }

            moveError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Button(
                onClick = {
                    // Phase 133: 지난 날짜가 있으면 먼저 확인
                    val today = LocalDate.now(CalculateDDayUseCase.KST_ZONE)
                    val past = PurchasedMoveSheet.earliestPastExpiry(
                        PurchasedMoveSheet.buildEntries(
                            purchasedItems, chosenLocations, chosenExpiry, targets, locationIds, ::defaultLocationOf,
                        ),
                        today,
                    )
                    if (past != null) pastConfirmDate = past else send()
                },
                enabled = !isMoving,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
            ) {
                Text(
                    text = PurchasedMoveSheet.buttonLabel(purchasedItems.size),
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }

    datePickerForId?.let { forId ->
        // Phase 155: 유통기한 입력 칸과 같은 공용 달력 창
        ExpiryDatePickerDialog(
            initialValue = chosenExpiry[forId],
            onConfirm = { date ->
                chosenExpiryRaw = PurchasedMoveSheet.encodeExpiry(chosenExpiry + (forId to date))
            },
            onDismiss = { datePickerForId = null },
        )
    }

    pastConfirmDate?.let { date ->
        AlertDialog(
            onDismissRequest = { pastConfirmDate = null },
            title = { Text(SubmitPastDateConfirm.TITLE) },
            text = { Text(PurchasedMoveSheet.pastDateMessage(date)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pastConfirmDate = null
                        send()
                    },
                ) { Text(PurchasedMoveSheet.PAST_PROCEED_LABEL) }
            },
            dismissButton = {
                TextButton(onClick = { pastConfirmDate = null }) { Text(SubmitPastDateConfirm.FIX_LABEL) }
            },
        )
    }
}

/** Phase 144: `냉장고에 넣기` 시트의 품목 한 줄 — 이름·수량, 장소(합치면 대상 품목), 유통기한(선택). */
@Composable
private fun PurchasedMoveRow(
    item: ShoppingItem,
    mergeTarget: FoodItem?,
    flatLocations: List<StorageLocationNode>,
    locationId: Long,
    expiryDate: String?,
    showExpiry: Boolean,
    enabled: Boolean,
    onChooseLocation: (Long) -> Unit,
    onPickExpiry: () -> Unit,
    onClearExpiry: () -> Unit,
    // Phase 221: `+3일`·`+1주`·`+1개월` — 달력을 열지 않고 기한을 넣는다(오늘부터 며칠)
    onQuickExpiry: (Long) -> Unit = {},
) {
    var showLocations by remember { mutableStateOf(false) }
    val location = flatLocations.firstOrNull { it.id == locationId }
    Column(
        modifier = Modifier.padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "${item.name} · ${ShoppingQuantityText.format(item.quantity, item.unit)}",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = FreshKitchenColors.TextPrimary,
            // Phase 222: 큰 글씨에서 수량이 먼저 잘리지 않게 두 줄까지
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // Phase 222: 큰 글씨에서는 장소를 한 줄 전체에, 유통기한·지우기를 다음 줄에 둔다
        val stacked = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
        val locationPart: @Composable (Modifier) -> Unit = { partModifier ->
            if (mergeTarget != null) {
                Text(
                    text = "${PurchasedMoveSheet.MERGE_NOTE} · ${SameItemMatcher.candidateLabel(mergeTarget)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextSecondary,
                    maxLines = if (stacked) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = partModifier,
                )
            } else {
                Box(modifier = partModifier) {
                    OutlinedButton(
                        onClick = { showLocations = true },
                        enabled = enabled,
                        shape = FreshKitchenShapes.Control,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = Phase130A11y.MIN_TOUCH_TARGET_DP.dp)
                            .semantics { contentDescription = "${item.name} 보관 장소 ${location?.name.orEmpty()}" },
                    ) {
                        Text(
                            text = location?.name ?: "장소 선택",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = FreshKitchenColors.TextPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Rounded.ArrowDropDown,
                            contentDescription = null,
                            tint = FreshKitchenColors.TextMuted,
                        )
                    }
                    DropdownMenu(
                        expanded = showLocations,
                        onDismissRequest = { showLocations = false },
                        containerColor = FreshKitchenColors.SurfaceWhite,
                    ) {
                        flatLocations.forEach { loc ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = loc.fullPath.ifBlank { loc.name },
                                        fontWeight = if (loc.id == locationId) FontWeight.Bold else FontWeight.Normal,
                                        color = FreshKitchenColors.TextPrimary,
                                    )
                                },
                                onClick = {
                                    onChooseLocation(loc.id)
                                    showLocations = false
                                },
                                // Phase 222: 굵기만으로 표시하던 선택 항목을 TalkBack에도 알린다
                                modifier = Modifier.semantics { selected = loc.id == locationId },
                            )
                        }
                    }
                }
            }
        }
        val expiryPart: @Composable () -> Unit = {
            if (showExpiry) {
                OutlinedButton(
                    onClick = onPickExpiry,
                    enabled = enabled,
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.heightIn(min = Phase130A11y.MIN_TOUCH_TARGET_DP.dp),
                ) {
                    Text(
                        text = expiryDate ?: PurchasedMoveSheet.EXPIRY_PLACEHOLDER,
                        color = if (expiryDate != null) FreshKitchenColors.TextPrimary else FreshKitchenColors.TextMuted,
                        maxLines = 1,
                    )
                }
                if (expiryDate != null) {
                    IconButton(onClick = onClearExpiry, enabled = enabled) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "${item.name} 유통기한 지우기",
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (stacked) {
            locationPart(Modifier.fillMaxWidth())
            if (showExpiry) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    expiryPart()
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                locationPart(Modifier.weight(1f))
                expiryPart()
            }
        }
        if (showExpiry) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MoveQuickExpiry.OPTIONS.forEach { (days, label) ->
                    Surface(
                        onClick = { onQuickExpiry(days) },
                        enabled = enabled,
                        shape = RoundedCornerShape(999.dp),
                        color = FreshKitchenColors.SurfaceWhite,
                        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                        modifier = Modifier.semantics {
                            contentDescription = MoveQuickExpiry.description(item.name, label)
                        },
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Phase 38: 같은 품목이 이미 있는 구매 완료 항목 한 줄.
 * 스위치 `기존 품목에 묶음으로 추가`(기본 켬) + 보조 문구 `{장소} · {합계 수량}{단위}`.
 * 후보가 2개 이상이면 보조 문구를 눌러 다른 후보를 고른다.
 */
@Composable
private fun MergeCandidateRow(
    shopping: ShoppingItem,
    candidates: List<FoodItem>,
    mergeEnabled: Boolean,
    target: FoodItem,
    onToggle: (Boolean) -> Unit,
    onChooseTarget: (FoodItem) -> Unit,
) {
    var showChooser by remember { mutableStateOf(false) }
    val canChoose = candidates.size >= 2
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Control,
        color = if (mergeEnabled) FreshKitchenColors.AccentSurface else FreshKitchenColors.SurfaceSubtle,
        border = BorderStroke(1.dp, if (mergeEnabled) FreshKitchenColors.AccentBorder else FreshKitchenColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Phase 222: 스위치를 이름표와 한 덩어리로 읽고 누르게 한다
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Phase130A11y.MIN_TOUCH_TARGET_DP.dp)
                    .toggleable(
                        value = mergeEnabled,
                        role = Role.Switch,
                        onValueChange = onToggle,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${shopping.name} ${ShoppingQuantityText.format(shopping.quantity, shopping.unit)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "기존 품목에 묶음으로 추가",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                    )
                }
                Switch(
                    checked = mergeEnabled,
                    // Phase 222: 줄 전체가 토글을 맡는다
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = FreshKitchenColors.Primary,
                    ),
                )
            }
            if (mergeEnabled) {
                Box {
                    Row(
                        modifier = Modifier
                            // Phase 130: 고를 수 있을 때 48dp 누름 영역·버튼 역할·누름 안내
                            .then(
                                if (canChoose) {
                                    Modifier.heightIn(min = Phase130A11y.MIN_TOUCH_TARGET_DP.dp)
                                } else {
                                    Modifier
                                },
                            )
                            .clip(FreshKitchenShapes.Pill)
                            .then(
                                if (canChoose) {
                                    Modifier.clickable(
                                        role = Role.Button,
                                        onClickLabel = Phase130A11y.MERGE_TARGET_CLICK_LABEL,
                                    ) { showChooser = true }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = SameItemMatcher.candidateLabel(target) + if (canChoose) " ›" else "",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (canChoose) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DropdownMenu(
                        expanded = showChooser,
                        onDismissRequest = { showChooser = false },
                        containerColor = FreshKitchenColors.SurfaceWhite,
                    ) {
                        candidates.forEach { candidate ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = SameItemMatcher.candidateLabel(candidate),
                                        fontWeight = if (candidate.id == target.id) FontWeight.Bold else FontWeight.Normal,
                                        color = FreshKitchenColors.TextPrimary,
                                    )
                                },
                                onClick = {
                                    onChooseTarget(candidate)
                                    showChooser = false
                                },
                                // Phase 222: 굵기만으로 표시하던 선택 후보를 TalkBack에도 알린다
                                modifier = Modifier.semantics { selected = candidate.id == target.id },
                            )
                        }
                    }
                }
                if (SameItemMatcher.isNoExpiry(target)) {
                    Text(
                        text = "기한 없는 품목이라 기한은 저장되지 않아요",
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }
        }
    }
}

private fun MoveEntryPlan.toDto() = MoveShoppingItemEntryDto(
    shoppingItemId = shoppingItemId,
    locationId = locationId,
    expiryDate = expiryDate,
    expiryType = expiryType,
    mergeIntoItemId = mergeIntoItemId,
)

/** Phase 92: 장보기 편집 시트를 열 때 값 저장용. */
private val ShoppingEditFieldsSaver = listSaver<ShoppingEditFields, Any>(
    save = { listOf(it.name, it.category, it.quantity, it.unit, it.memo) },
    restore = {
        ShoppingEditFields(
            name = it[0] as String,
            category = it[1] as String,
            quantity = it[2] as Double,
            unit = it[3] as String,
            memo = it[4] as String,
        )
    },
)

/** Phase 255: 내가 한 추가 하나(번호, 새 행을 기다리는 시간, 성공을 이미 확인했는지, 이어서 넣는 줄의 두 번째부터인지). */
private data class OwnAddRequest(
    val number: Int = 0,
    val windowMs: Long = 0L,
    val confirmed: Boolean = false,
    val continuation: Boolean = false,
)
