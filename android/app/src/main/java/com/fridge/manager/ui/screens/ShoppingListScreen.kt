package com.fridge.manager.ui.screens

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.ShoppingItem
import com.fridge.manager.ui.components.validateQuantityText
import com.fridge.manager.ui.main.MoveLocationSelection
import com.fridge.manager.ui.main.ShoppingEditFields
import com.fridge.manager.ui.main.RestoredSheetTarget
import com.fridge.manager.ui.main.SheetTargetPresence
import com.fridge.manager.ui.main.ShoppingPurchasedTime
import com.fridge.manager.ui.main.ShoppingQuantityText
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    onCreateItem: (name: String, category: String, quantity: Double, unit: String, memo: String?) -> Unit,
    /** Phase 92: 시트를 열 때 값과 편집한 값 — 바뀐 필드만 보내도록 뷰모델이 비교한다. */
    onUpdateItem: (itemId: Long, initial: ShoppingEditFields, edited: ShoppingEditFields) -> Unit,
    onDeleteItem: (Long) -> Unit,
    onClearPurchased: () -> Unit,
    onMoveToInventory: (List<MoveShoppingItemEntryDto>) -> Unit = {},
    /** Phase 38: 같은 품목 찾기 대상(로컬 캐시의 ACTIVE 품목). */
    activeItems: List<FoodItem> = emptyList(),
    /** Phase 82: `냉장고에 넣기` 요청 진행 중이면 버튼을 막는다. */
    isMovingToInventory: Boolean = false,
) {
    val unpurchasedItems = remember(items) { items.filter { !it.isPurchased } }
    val purchasedItems = remember(items) { items.filter { it.isPurchased } }
    val pendingSyncCount = remember(items) { items.count { it.isPendingSync } }
    val defaultCategoryCode = remember(categories) {
        effectiveCategories(categories).firstOrNull()?.code ?: "ETC"
    }

    // Phase 92: 회전·프로세스 종료 뒤에도 입력·편집 시트를 유지한다. 편집 대상은 id 만 저장하고 최신 목록에서 찾는다
    var quickInput by rememberSaveable { mutableStateOf("") }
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
    var confirmClearPurchased by remember { mutableStateOf(false) }
    // Phase 82: 시트를 열 때 본 구매 완료 항목 id. null 이면 시트가 닫힌 상태.
    var moveSnapshotIds by remember { mutableStateOf<List<Long>?>(null) }
    val itemsToMove = remember(moveSnapshotIds, items) {
        moveSnapshotIds?.let { MoveToInventorySnapshot.itemsToMove(it, items) }.orEmpty()
    }
    LaunchedEffect(moveSnapshotIds, itemsToMove.isEmpty()) {
        // 시트를 연 뒤 대상이 모두 사라지면(다른 기기에서 입고·삭제) 닫는다
        if (moveSnapshotIds != null && itemsToMove.isEmpty()) moveSnapshotIds = null
    }
    var pendingDeleteItem by remember { mutableStateOf<ShoppingItem?>(null) }

    fun submitQuickAdd() {
        val trimmed = quickInput.trim()
        if (trimmed.isNotEmpty()) {
            onCreateItem(trimmed, defaultCategoryCode, 1.0, "개", null)
            quickInput = ""
        }
    }

    val pullToRefreshState = rememberPullToRefreshState()
    LaunchedEffect(isRefreshing) {
        if (!isRefreshing) {
            pullToRefreshState.snapTo(0f)
        }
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
            .fillMaxSize()
            .background(FreshKitchenColors.CanvasBackground),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        // 1. Minimal Header (Title + Count + Actions)
        item {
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
                    if (purchasedItems.isNotEmpty()) {
                        TextButton(onClick = { confirmClearPurchased = true }) {
                            Text(
                                text = "완료 비우기",
                                style = MaterialTheme.typography.labelLarge,
                                color = FreshKitchenColors.TextSecondary,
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

        // 1.5. Phase 46: 오프라인에서 한 체크가 아직 서버에 반영되지 않았을 때 안내 (냉장고 탭 동기화 배너와 같은 모양)
        if (pendingSyncCount > 0) {
            item(key = "pending-sync-banner") {
                Surface(
                    modifier = Modifier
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
                            text = "체크 ${pendingSyncCount}건을 기기에 저장했어요. 연결되면 자동으로 반영됩니다.",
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

        // 2. Inline 1-Second Quick-Add Bar
        item {
            Surface(
                modifier = Modifier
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
                                text = "$householdName 살 것을 입력하고 바로 추가...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = FreshKitchenColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = quickInput,
                            onValueChange = { quickInput = it },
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
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text("추가", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        IconButton(
                            onClick = {
                                editingItemId = null
                                showEditorSheet = true
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = "상세 입력으로 추가",
                                tint = FreshKitchenColors.Primary,
                            )
                        }
                    }
                }
            }
        }

        // 3. Pending Grouped Checklist Card
        item {
            if (items.isEmpty()) {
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
                            text = "장보기 리스트가 비어 있어요",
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
            } else if (unpurchasedItems.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = FreshKitchenShapes.Card,
                    color = FreshKitchenColors.SurfaceWhite,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        unpurchasedItems.forEachIndexed { index, item ->
                            ShoppingChecklistRow(
                                item = item,
                                categories = categories,
                                onTogglePurchased = { onTogglePurchased(item) },
                                onEdit = {
                                    editingItemId = item.id
                                    showEditorSheet = true
                                },
                                onDelete = { pendingDeleteItem = item },
                            )
                            if (index < unpurchasedItems.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 52.dp, end = 16.dp),
                                    thickness = 0.5.dp,
                                    color = FreshKitchenColors.CanvasBackground,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Purchased Section (Clean Muted Card)
        if (purchasedItems.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "구매 완료 ${purchasedItems.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = FreshKitchenColors.TextMuted,
                        )
                        if (flatLocations.isNotEmpty()) {
                            TextButton(
                                onClick = { moveSnapshotIds = MoveToInventorySnapshot.take(purchasedItems) },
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
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = FreshKitchenShapes.Card,
                        color = FreshKitchenColors.SurfaceWhite.copy(alpha = 0.78f),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            purchasedItems.forEachIndexed { index, item ->
                                ShoppingChecklistRow(
                                    item = item,
                                    categories = categories,
                                    onTogglePurchased = { onTogglePurchased(item) },
                                    onEdit = {
                                        editingItemId = item.id
                                        showEditorSheet = true
                                    },
                                    onDelete = { pendingDeleteItem = item },
                                )
                                if (index < purchasedItems.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 52.dp, end = 16.dp),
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

    if (moveSnapshotIds != null && itemsToMove.isNotEmpty() && flatLocations.isNotEmpty()) {
        MovePurchasedToInventoryBottomSheet(
            purchasedItems = itemsToMove,
            flatLocations = flatLocations,
            activeItems = activeItems,
            isMoving = isMovingToInventory,
            onDismiss = { moveSnapshotIds = null },
            onConfirm = { entries ->
                moveSnapshotIds = null
                onMoveToInventory(entries)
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
            onSave = { initial, edited ->
                val target = editingItem
                if (target == null) {
                    val fields = edited.normalized()
                    onCreateItem(fields.name, fields.category, fields.quantity, fields.unit, fields.memo.takeIf { it.isNotEmpty() })
                } else {
                    onUpdateItem(target.id, initial, edited)
                }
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
            onDismissRequest = { pendingDeleteItem = null },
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
                        pendingDeleteItem = null
                        onDeleteItem(target.id)
                    },
                ) {
                    Text("삭제", color = FreshKitchenColors.ExpiredText, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItem = null }) {
                    Text("취소", color = FreshKitchenColors.TextMuted)
                }
            },
        )
    }
}

@Composable
private fun ShoppingChecklistRow(
    item: ShoppingItem,
    categories: List<HouseholdCategory>,
    onTogglePurchased: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTogglePurchased)
            .padding(start = 10.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onTogglePurchased,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                imageVector = if (purchased) Icons.Rounded.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = if (purchased) "구매 완료 해제" else "구매 완료 표시",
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
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = buildString {
                append(categoryVisual.label)
                if (!item.memo.isNullOrBlank()) {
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
        }

        Spacer(Modifier.width(8.dp))

        Surface(
            shape = FreshKitchenShapes.Pill,
            color = FreshKitchenColors.SurfaceMuted,
        ) {
            Text(
                text = formattedQty,
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextSecondary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }

        // Phase 92: 터치 영역 48dp
        IconButton(
            onClick = onEdit,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Edit,
                contentDescription = "${item.name} 수정",
                tint = FreshKitchenColors.TextMuted,
                modifier = Modifier.size(17.dp),
            )
        }
        IconButton(
            onClick = onDelete,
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
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ShoppingItemEditorBottomSheet(
    initialItem: ShoppingItem?,
    categories: List<HouseholdCategory>,
    onDismiss: () -> Unit,
    /** Phase 92: 시트를 열 때 값([initial])과 편집한 값([edited]). */
    onSave: (initial: ShoppingEditFields, edited: ShoppingEditFields) -> Unit,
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

    // Phase 92: 품목 수정과 같은 수량 검사(0 이하·상한 초과·형식 오류)와 입력칸 아래 오류 문구
    val quantityState = validateQuantityText(quantityText)
    val parsedQty = quantityState.value
    val canSave = name.trim().isNotEmpty() && parsedQty != null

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
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = if (initialItem == null) "장보기 품목 추가" else "장보기 품목 수정",
                style = MaterialTheme.typography.titleMedium,
                color = FreshKitchenColors.TextPrimary,
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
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
                    onValueChange = { quantityText = it },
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
                    onValueChange = { unit = it },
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
                onValueChange = { memo = it },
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

            Button(
                onClick = {
                    val qty = parsedQty ?: return@Button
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
                    .height(50.dp),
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
private fun MovePurchasedToInventoryBottomSheet(
    purchasedItems: List<ShoppingItem>,
    flatLocations: List<StorageLocationNode>,
    activeItems: List<FoodItem>,
    isMoving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (List<MoveShoppingItemEntryDto>) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Phase 92: 목록이 갱신되어도 고른 장소가 남아 있으면 유지하고, 사라졌을 때만 첫 장소로 바꾼다
    var chosenLocationId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selectedLocationId = remember(chosenLocationId, flatLocations) {
        MoveLocationSelection.resolve(chosenLocationId, flatLocations.map { it.id }) ?: flatLocations.first().id
    }
    var expiryOffsetDays by remember { mutableStateOf<Int?>(7) }

    // Phase 38: 구매 완료 항목별 같은 품목 후보 (명세 5.3 찾기 규칙)
    val candidatesByShoppingId = remember(purchasedItems, activeItems) {
        purchasedItems.associate { it.id to SameItemMatcher.findCandidates(it.name, it.unit, activeItems) }
            .filterValues { it.isNotEmpty() }
    }
    // 스위치 기본 켬. 끈 항목만 기억한다.
    var mergeOffIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    // 사용자가 고른 후보 (없으면 첫 후보)
    var chosenTargetIds by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }

    fun mergeTargetOf(shoppingId: Long): FoodItem? {
        if (shoppingId in mergeOffIds) return null
        val candidates = candidatesByShoppingId[shoppingId] ?: return null
        return candidates.firstOrNull { it.id == chosenTargetIds[shoppingId] } ?: candidates.first()
    }

    val targets = purchasedItems.associate { it.id to mergeTargetOf(it.id) }
    // 새 품목으로 넣는 항목이 하나도 없으면 장소 선택을 숨긴다
    val needsLocation = targets.values.any { it == null }
    // 기한을 쓰는 항목(새 품목, 또는 기한 있는 품목에 합치기)이 없으면 기한 선택을 숨긴다
    val needsExpiry = targets.values.any { it == null || !SameItemMatcher.isNoExpiry(it) }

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
                    text = "구매 완료 품목 냉장고 입고",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                )
                Text(
                    text = "${purchasedItems.size}개 품목을 냉장고에 한 번에 등록하고 장보기 리스트에서 정리합니다.",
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
                    )
                    purchasedItems.forEach { shopping ->
                        val candidates = candidatesByShoppingId[shopping.id] ?: return@forEach
                        MergeCandidateRow(
                            shopping = shopping,
                            candidates = candidates,
                            mergeEnabled = shopping.id !in mergeOffIds,
                            target = mergeTargetOf(shopping.id) ?: candidates.first(),
                            onToggle = { on ->
                                mergeOffIds = if (on) mergeOffIds - shopping.id else mergeOffIds + shopping.id
                            },
                            onChooseTarget = { item ->
                                chosenTargetIds = chosenTargetIds + (shopping.id to item.id)
                            },
                        )
                    }
                }
            }

            if (needsLocation) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "입고할 보관 장소",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(flatLocations, key = { it.id }) { loc ->
                            FilterChip(
                                selected = selectedLocationId == loc.id,
                                onClick = { chosenLocationId = loc.id },
                                label = { Text(loc.name) },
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
            }

            if (needsExpiry) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "기본 유통기한",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val presets = listOf(
                            null to "기한 없음",
                            3 to "+3일",
                            7 to "+7일",
                            14 to "+14일",
                            30 to "+30일",
                        )
                        items(presets, key = { it.second }) { (days, label) ->
                            FilterChip(
                                selected = expiryOffsetDays == days,
                                onClick = { expiryOffsetDays = days },
                                label = { Text(label) },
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
            }

            Button(
                onClick = {
                    val expiryIso = expiryOffsetDays?.let { LocalDate.now(CalculateDDayUseCase.KST_ZONE).plusDays(it.toLong()).toString() }
                    val entries = purchasedItems.map { item ->
                        SameItemMatcher.buildMoveEntry(
                            shoppingItemId = item.id,
                            locationId = selectedLocationId,
                            expiryDate = expiryIso,
                            mergeTarget = targets[item.id],
                        ).toDto()
                    }
                    onConfirm(entries)
                },
                enabled = !isMoving,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text(
                    text = "${purchasedItems.size}개 냉장고에 입고하기",
                    fontWeight = FontWeight.Bold,
                )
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${shopping.name} ${ConsumePresets.formatQuantity(shopping.quantity)}${shopping.unit.trim()}",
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
                    onCheckedChange = onToggle,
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
                            .clip(FreshKitchenShapes.Pill)
                            .then(if (canChoose) Modifier.clickable { showChooser = true } else Modifier)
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
