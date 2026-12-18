package com.fridge.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SubdirectoryArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.main.ItemActionKeys
import com.fridge.manager.ui.main.EditorDialogResult
import com.fridge.manager.ui.main.SaveKeys
import com.fridge.manager.ui.main.RestoreNotices
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.main.LocationDeleteCopy
import com.fridge.manager.ui.main.LocationDeleteFailure
import com.fridge.manager.ui.main.LocationEditChanges
import com.fridge.manager.ui.main.LocationEditFields
import com.fridge.manager.ui.main.RowActionLabels
import com.fridge.manager.ui.main.RowIconButtonSize
import com.fridge.manager.ui.main.SettingsNameLimits
import com.fridge.manager.ui.main.SheetTargetLookup
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

private fun collectLocationDescendantIds(
    rootId: Long,
    flatLocations: List<StorageLocationNode>,
): Set<Long> {
    val result = mutableSetOf(rootId)
    val queue = ArrayDeque<Long>()
    queue.add(rootId)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        flatLocations.filter { it.parentId == current }.forEach { child ->
            if (result.add(child.id)) {
                queue.add(child.id)
            }
        }
    }
    return result
}

private fun buildOrderedFlatTree(flatLocations: List<StorageLocationNode>): List<StorageLocationNode> {
    val byParent = flatLocations.groupBy { it.parentId }
    val result = mutableListOf<StorageLocationNode>()
    fun dfs(parentId: Long?) {
        val children = byParent[parentId].orEmpty()
            .sortedWith(compareBy<StorageLocationNode> { it.sortOrder }.thenBy { it.id })
        children.forEach { node ->
            result.add(node)
            dfs(node.id)
        }
    }
    dfs(null)
    // Add any orphan nodes just in case
    if (result.size < flatLocations.size) {
        val seen = result.map { it.id }.toSet()
        flatLocations.filter { it.id !in seen }.forEach { result.add(it) }
    }
    return result
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageLocationManagementBottomSheet(
    flatLocations: List<StorageLocationNode>,
    activeItems: List<FoodItem>,
    onDismiss: () -> Unit,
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
    onDeleteLocation: (locationId: Long, strategy: String, moveToLocationId: Long?, onNotEmpty: () -> Unit) -> Unit,
    // Phase 88: 순서 바꾸기 진행 중에는 위·아래 버튼을 막는다
    isReordering: Boolean = false,
    // Phase 116: 저장 진행 중 표시·결과(회전 뒤에도 저장 버튼을 막고 결과로 창을 닫음)
    saveState: SaveRequestUiState = SaveRequestUiState.Empty,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val orderedLocations = remember(flatLocations) { buildOrderedFlatTree(flatLocations) }
    val siblingsByParent = remember(flatLocations) {
        flatLocations.groupBy { it.parentId }.mapValues { (_, list) ->
            list.sortedWith(compareBy<StorageLocationNode> { it.sortOrder }.thenBy { it.id })
        }
    }

    // Phase 114: 회전에도 열린 창을 유지한다. 객체 대신 id 를 저장하고 지금 목록에서 찾는다(없으면 닫음)
    var addParentId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var editingLocationId by rememberSaveable { mutableStateOf<Long?>(null) }
    var deletingLocationId by rememberSaveable { mutableStateOf<Long?>(null) }
    // Phase 88: 서버가 `409 LOCATION_NOT_EMPTY` 로 거절해 다시 연 삭제 대화상자(옮기기·함께 삭제를 보여 줌)
    var deleteNeedsStrategy by rememberSaveable { mutableStateOf(false) }
    val editingLocation = SheetTargetLookup.find(flatLocations, editingLocationId) { it.id }
    val deletingLocation = SheetTargetLookup.find(flatLocations, deletingLocationId) { it.id }
    LaunchedEffect(flatLocations, editingLocationId, deletingLocationId, addParentId, showAddDialog) {
        if (SheetTargetLookup.isGone(flatLocations, editingLocationId) { it.id }) editingLocationId = null
        if (SheetTargetLookup.isGone(flatLocations, deletingLocationId) { it.id }) {
            deletingLocationId = null
            deleteNeedsStrategy = false
        }
        // 하위 추가 대상 상위 장소가 사라졌으면 추가 창도 닫는다
        if (showAddDialog && SheetTargetLookup.isGone(flatLocations, addParentId) { it.id }) {
            showAddDialog = false
            addParentId = null
        }
    }
    // Phase 88: 장소가 하나뿐이면 삭제를 막는다(서버도 `409 LAST_LOCATION`)
    val canDeleteAny = LocationDeleteFailure.canDelete(flatLocations.size)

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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "보관 장소 설정",
                        style = MaterialTheme.typography.titleLarge,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    Text(
                        text = "장소 추가·이름/유형 수정·상위 이동·정렬·삭제를 관리합니다",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
                Button(
                    onClick = {
                        addParentId = null
                        showAddDialog = true
                    },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text("장소 추가")
                }
            }

            if (orderedLocations.isEmpty()) {
                Surface(
                    shape = FreshKitchenShapes.Control,
                    color = FreshKitchenColors.SurfaceMuted,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "등록된 보관 장소가 없습니다. 상단 '장소 추가' 버튼으로 냉장고나 팬트리를 추가해 보세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(orderedLocations, key = { it.id }) { loc ->
                        val siblings = siblingsByParent[loc.parentId].orEmpty()
                        val siblingIdx = siblings.indexOfFirst { it.id == loc.id }
                        val itemCount = activeItems.count { it.locationId == loc.id }

                        Surface(
                            shape = FreshKitchenShapes.Control,
                            color = FreshKitchenColors.SurfaceMuted,
                            border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (loc.depth.coerceAtMost(4) * 14).dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = resolveLocationIconVector(loc),
                                    contentDescription = null,
                                    tint = FreshKitchenColors.Primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = loc.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = FreshKitchenColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${storageTypeLabel(loc.storageType)} · 품목 ${itemCount}개",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = FreshKitchenColors.TextMuted,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (siblingIdx > 0) {
                                            onSwapLocationOrder(loc, siblings[siblingIdx - 1])
                                        }
                                    },
                                    enabled = siblingIdx > 0 && !isReordering,
                                    modifier = Modifier.size(RowIconButtonSize.TOUCH_DP.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowUpward,
                                        contentDescription = RowActionLabels.moveUp(loc.name),
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (siblingIdx in 0 until siblings.lastIndex) {
                                            onSwapLocationOrder(loc, siblings[siblingIdx + 1])
                                        }
                                    },
                                    enabled = siblingIdx in 0 until siblings.lastIndex && !isReordering,
                                    modifier = Modifier.size(RowIconButtonSize.TOUCH_DP.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowDownward,
                                        contentDescription = RowActionLabels.moveDown(loc.name),
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                // Phase 158: 하위 추가·수정·삭제는 붙어 있어 잘못 누르기 쉬워 `⋮` 메뉴로 모은다
                                var menuOpen by remember(loc.id) { mutableStateOf(false) }
                                val deleteEnabled = canDeleteAny &&
                                    !saveState.isSaving(ItemActionKeys.locationDelete(loc.id))
                                Box {
                                    IconButton(
                                        onClick = { menuOpen = true },
                                        modifier = Modifier.size(RowIconButtonSize.TOUCH_DP.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.MoreVert,
                                            contentDescription = RowIconButtonSize.moreLabel(loc.name),
                                            tint = FreshKitchenColors.TextSecondary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(
                                            text = { Text(RowIconButtonSize.MENU_ADD_CHILD) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.SubdirectoryArrowRight,
                                                    contentDescription = null,
                                                    tint = FreshKitchenColors.Primary,
                                                )
                                            },
                                            modifier = Modifier.semantics {
                                                contentDescription = RowActionLabels.addChild(loc.name)
                                            },
                                            onClick = {
                                                menuOpen = false
                                                addParentId = loc.id
                                                showAddDialog = true
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(RowIconButtonSize.MENU_EDIT) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Edit,
                                                    contentDescription = null,
                                                    tint = FreshKitchenColors.TextSecondary,
                                                )
                                            },
                                            modifier = Modifier.semantics {
                                                contentDescription = RowActionLabels.edit(loc.name)
                                            },
                                            onClick = {
                                                menuOpen = false
                                                editingLocationId = loc.id
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    RowIconButtonSize.MENU_DELETE,
                                                    color = if (deleteEnabled) {
                                                        FreshKitchenColors.ExpiredText
                                                    } else {
                                                        FreshKitchenColors.TextMuted
                                                    },
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = if (deleteEnabled) {
                                                        FreshKitchenColors.ExpiredText
                                                    } else {
                                                        FreshKitchenColors.TextMuted
                                                    },
                                                )
                                            },
                                            // Phase 138: 삭제를 보내는 중이면 막는다
                                            enabled = deleteEnabled,
                                            modifier = Modifier.semantics {
                                                contentDescription = RowActionLabels.deleteLocation(loc.name, canDeleteAny)
                                            },
                                            onClick = {
                                                menuOpen = false
                                                deleteNeedsStrategy = false
                                                deletingLocationId = loc.id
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

    if (showAddDialog) {
        LocationEditorDialog(
            initial = null,
            initialParentId = addParentId,
            flatLocations = orderedLocations,
            onDismiss = { showAddDialog = false },
            saveKey = SaveKeys.LOCATION_CREATE,
            saveState = saveState,
            onConfirm = { edited, _ -> onCreateLocation(edited.parentId, edited.name, edited.storageType, edited.icon) },
            // Phase 114: 서버가 받아들였을 때만 닫는다(중복 이름·길이 초과면 입력을 지키고 창 안에 문구)
            onSaved = { showAddDialog = false },
        )
    }

    editingLocation?.let { target ->
        LocationEditorDialog(
            initial = target,
            initialParentId = target.parentId,
            flatLocations = orderedLocations,
            onDismiss = { editingLocationId = null },
            saveKey = SaveKeys.locationUpdate(target.id),
            saveState = saveState,
            onConfirm = { edited, initial ->
                // Phase 136: 창을 처음 열었을 때의 값과 다른 칸만 보낸다(다른 가족의 이름 변경·이동을 되돌리지 않음).
                // Phase 88: 아이콘도 바뀐 경우에만 보내고, 기본(유형 따라)으로 바꾸면 "" 로 지운다
                val changes = LocationEditChanges.of(initial, edited)
                onUpdateLocation(
                    target.id,
                    changes.parentId,
                    changes.changeParent,
                    changes.name,
                    changes.storageType,
                    changes.icon,
                )
            },
            onSaved = {
                if (EditorDialogResult.shouldCloseEdit(null, editingLocationId, target.id)) editingLocationId = null
            },
        )
    }

    deletingLocation?.let { target ->
        LocationDeleteDialog(
            target = target,
            flatLocations = orderedLocations,
            activeItems = activeItems,
            serverSaysNotEmpty = deleteNeedsStrategy,
            onDismiss = {
                deletingLocationId = null
                deleteNeedsStrategy = false
            },
            onConfirmDelete = { strategy, moveToId ->
                onDeleteLocation(target.id, strategy, moveToId) {
                    // Phase 88: 목록을 다시 받은 뒤 옮기기·함께 삭제를 다시 고르게 한다
                    deleteNeedsStrategy = true
                    deletingLocationId = target.id
                }
                deletingLocationId = null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocationEditorDialog(
    initial: StorageLocationNode?,
    initialParentId: Long?,
    flatLocations: List<StorageLocationNode>,
    onDismiss: () -> Unit,
    // Phase 116: 저장 진행 중 표시·결과는 뷰모델 저장 상태에서 읽는다(회전 뒤 다시 만든 창도 같은 결과를 받음)
    saveKey: String,
    saveState: SaveRequestUiState,
    /** Phase 136: [edited] 지금 입력, [initial] 창을 처음 열었을 때의 값(회전에도 유지) */
    onConfirm: (edited: LocationEditFields, initial: LocationEditFields) -> Unit,
    /** 저장 성공 — 창을 닫는다. 실패 문구는 창 안에 보여 준다. */
    onSaved: () -> Unit,
) {
    // Phase 114: 회전에도 입력을 지킨다(대상 id·상위가 바뀌면 새로 시작)
    val key = initial?.id
    var name by rememberSaveable(key) { mutableStateOf(initial?.name.orEmpty()) }
    var storageType by rememberSaveable(key) { mutableStateOf(initial?.storageType ?: "FRIDGE") }
    // Phase 88: null = 기본(유형 따라) — 아이콘이 없는 장소를 수정해도 `kitchen` 이 저장되지 않게 한다
    var iconKey by rememberSaveable(key) {
        mutableStateOf(initial?.icon?.takeIf { it.isNotBlank() })
    }
    var selectedParentId by rememberSaveable(key, initialParentId) { mutableStateOf(initialParentId) }
    // Phase 136: 처음 값(비교 기준). 열린 동안 다른 가족이 바꿔 [initial] 이 새로 와도 이 값은 그대로 둔다
    val initialName by rememberSaveable(key) { mutableStateOf(initial?.name.orEmpty()) }
    val initialType by rememberSaveable(key) { mutableStateOf(initial?.storageType ?: "FRIDGE") }
    val initialIcon by rememberSaveable(key) { mutableStateOf(initial?.icon?.takeIf { it.isNotBlank() }) }
    val initialParent by rememberSaveable(key) { mutableStateOf(initialParentId) }
    var saveError by rememberSaveable(key) { mutableStateOf<String?>(null) }
    // Phase 116: 저장을 눌러 결과를 기다리는 중(회전에 저장). 버튼은 뷰모델의 진행 중 표시로 막는다
    var awaitingResult by rememberSaveable(key) { mutableStateOf(false) }
    val saving = saveState.isSaving(saveKey)
    // Phase 139: 성공 없이 닫으면 이 창의 중복 방지 키를 버린다(다시 열어 같은 내용을 만들면 새 요청)
    val closeWithoutSave: () -> Unit = {
        saveState.dropSubmission(saveKey)
        onDismiss()
    }
    // Phase 140: 추가 창이 결과를 기다리던 중 앱이 종료됐으면 직전 저장 확인 안내
    SaveResultEffect(
        saveKey,
        awaitingResult,
        saveState,
        onLost = {
            awaitingResult = false
            if (initial == null) saveError = RestoreNotices.SAVE_IN_FLIGHT
        },
    ) { error ->
        awaitingResult = false
        if (EditorDialogResult.shouldClose(error)) onSaved() else saveError = error
    }

    val forbiddenParentIds = remember(initial, flatLocations) {
        if (initial == null) emptySet()
        else collectLocationDescendantIds(initial.id, flatLocations)
    }

    AlertDialog(
        onDismissRequest = closeWithoutSave,
        containerColor = FreshKitchenColors.SurfaceWhite,
        title = { Text(if (initial == null) "보관 장소 추가" else "보관 장소 수정") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = SettingsNameLimits.limitLocationName(it)
                        saveError = null
                    },
                    label = { Text("보관 장소 이름") },
                    placeholder = { Text("예: 주방 냉장고, 냉동실 하단 서랍") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                saveError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                Text(
                    text = "보관 유형",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    STORAGE_TYPE_CHOICES.forEach { choice ->
                        val selected = storageType.equals(choice.code, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { storageType = choice.code },
                            label = { Text(choice.label) },
                            leadingIcon = {
                                Icon(
                                    imageVector = choice.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            shape = FreshKitchenShapes.Pill,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = FreshKitchenColors.PrimarySoft,
                                selectedLabelColor = FreshKitchenColors.Primary,
                            ),
                        )
                    }
                }

                Text(
                    text = "아이콘",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val defaultSelected = iconKey == null
                    FilterChip(
                        selected = defaultSelected,
                        onClick = { iconKey = null },
                        label = { Text("기본(유형 따라)") },
                        leadingIcon = {
                            Icon(
                                imageVector = resolveLocationIconVector(
                                    StorageLocationNode(
                                        id = 0L,
                                        householdId = 0L,
                                        parentId = null,
                                        name = "",
                                        storageType = storageType,
                                        icon = null,
                                        sortOrder = 0,
                                        depth = 0,
                                        fullPath = "",
                                    ),
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        shape = FreshKitchenShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                            selectedLabelColor = FreshKitchenColors.Primary,
                        ),
                    )
                    LOCATION_ICON_CHOICES.forEach { choice ->
                        val selected = iconKey.equals(choice.key, ignoreCase = true)
                        Surface(
                            onClick = { iconKey = choice.key },
                            shape = FreshKitchenShapes.Control,
                            color = if (selected) {
                                FreshKitchenColors.PrimarySoft
                            } else {
                                FreshKitchenColors.SurfaceMuted
                            },
                            border = if (selected) {
                                BorderStroke(1.5.dp, FreshKitchenColors.Primary)
                            } else {
                                null
                            },
                        ) {
                            Box(
                                modifier = Modifier.padding(8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = choice.icon,
                                    contentDescription = choice.label,
                                    tint = if (selected) {
                                        FreshKitchenColors.Primary
                                    } else {
                                        FreshKitchenColors.TextSecondary
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "상위 보관 장소",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = selectedParentId == null,
                        onClick = { selectedParentId = null },
                        label = { Text("최상위 (루트)") },
                        shape = FreshKitchenShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                            selectedLabelColor = FreshKitchenColors.Primary,
                        ),
                    )
                    flatLocations.forEach { candidate ->
                        val disabled = candidate.id in forbiddenParentIds
                        FilterChip(
                            selected = selectedParentId == candidate.id,
                            enabled = !disabled,
                            onClick = { selectedParentId = candidate.id },
                            label = {
                                Text(
                                    text = candidate.fullPath.ifBlank { candidate.name },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            shape = FreshKitchenShapes.Pill,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = FreshKitchenColors.PrimarySoft,
                                selectedLabelColor = FreshKitchenColors.Primary,
                            ),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    awaitingResult = true
                    saveError = null
                    onConfirm(
                        LocationEditFields(name.trim(), storageType, iconKey, selectedParentId),
                        LocationEditFields(initialName, initialType, initialIcon, initialParent),
                    )
                },
                enabled = !saving && name.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                ),
            ) {
                Text(if (initial == null) "추가" else "저장")
            }
        },
        dismissButton = {
            TextButton(onClick = closeWithoutSave) {
                Text("취소")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocationDeleteDialog(
    target: StorageLocationNode,
    flatLocations: List<StorageLocationNode>,
    activeItems: List<FoodItem>,
    serverSaysNotEmpty: Boolean,
    onDismiss: () -> Unit,
    onConfirmDelete: (strategy: String, moveToLocationId: Long?) -> Unit,
) {
    val descendants = remember(target.id, flatLocations) {
        collectLocationDescendantIds(target.id, flatLocations)
    }
    val hasChildren = descendants.size > 1
    val itemCount = activeItems.count { it.locationId in descendants }
    // Phase 88: 서버가 비어 있지 않다고 거절했으면(그사이 바뀜) 앱 목록과 달라도 삭제 방식을 고르게 한다
    val isNonEmpty = hasChildren || itemCount > 0 || serverSaysNotEmpty

    val moveCandidates = remember(flatLocations, descendants) {
        flatLocations.filter { it.id !in descendants }
    }

    var selectedStrategy by remember(target.id, isNonEmpty, moveCandidates) {
        mutableStateOf(
            when {
                !isNonEmpty -> "restrict"
                moveCandidates.isNotEmpty() -> "move"
                else -> "cascade"
            },
        )
    }
    var moveTargetId by remember(target.id, moveCandidates) {
        mutableStateOf(moveCandidates.firstOrNull()?.id)
    }
    // Phase 140: 회전·복원에도 두 번째 확인 창을 유지한다
    var showCascadeSecondConfirm by rememberSaveable(target.id) { mutableStateOf(false) }

    if (showCascadeSecondConfirm) {
        AlertDialog(
            onDismissRequest = { showCascadeSecondConfirm = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text("정말 일괄 삭제할까요?") },
            text = {
                Text(
                    LocationDeleteCopy.cascadeConfirm(target.name, descendants.size - 1, itemCount),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCascadeSecondConfirm = false
                        onConfirmDelete("cascade", null)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.ExpiredText,
                    ),
                ) {
                    Text("영구 일괄 삭제")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCascadeSecondConfirm = false }) {
                    Text("돌아가기")
                }
            },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FreshKitchenColors.SurfaceWhite,
        title = { Text("'${target.name}' 보관 장소를 삭제할까요?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!isNonEmpty) {
                    Text(
                        text = "비어 있는 보관 장소입니다. 안전하게 삭제할 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )
                } else {
                    Text(
                        text = LocationDeleteCopy.strategyPrompt(descendants.size - 1, itemCount, serverSaysNotEmpty),
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )

                    if (moveCandidates.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            RadioButton(
                                selected = selectedStrategy == "move",
                                onClick = { selectedStrategy = "move" },
                            )
                            Column {
                                Text("다른 장소로 이동 후 삭제", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "하위 구역과 품목을 선택한 장소로 옮깁니다.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FreshKitchenColors.TextMuted,
                                )
                            }
                        }

                        if (selectedStrategy == "move") {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                moveCandidates.forEach { loc ->
                                    FilterChip(
                                        selected = moveTargetId == loc.id,
                                        onClick = { moveTargetId = loc.id },
                                        label = {
                                            Text(
                                                text = loc.fullPath.ifBlank { loc.name },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        shape = FreshKitchenShapes.Pill,
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                                            selectedLabelColor = FreshKitchenColors.Primary,
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RadioButton(
                            selected = selectedStrategy == "cascade",
                            onClick = { selectedStrategy = "cascade" },
                        )
                        Column {
                            Text(
                                "하위 구역 및 품목 일괄 삭제",
                                style = MaterialTheme.typography.labelLarge,
                                color = FreshKitchenColors.ExpiredText,
                            )
                            Text(
                                "하위 구역과 보관 중인 식재료가 함께 삭제됩니다. 소비·폐기 기록은 상위 장소로 옮겨 통계는 유지돼요.",
                                style = MaterialTheme.typography.bodySmall,
                                color = FreshKitchenColors.TextMuted,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val canConfirm = when (selectedStrategy) {
                "move" -> moveTargetId != null
                else -> true
            }
            Button(
                onClick = {
                    if (selectedStrategy == "cascade" && isNonEmpty) {
                        showCascadeSecondConfirm = true
                    } else {
                        onConfirmDelete(
                            selectedStrategy,
                            if (selectedStrategy == "move") moveTargetId else null,
                        )
                    }
                },
                enabled = canConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedStrategy == "move") {
                        FreshKitchenColors.Primary
                    } else {
                        FreshKitchenColors.ExpiredText
                    },
                ),
            ) {
                Text(
                    when (selectedStrategy) {
                        "move" -> "이동 후 삭제"
                        "cascade" -> "다음"
                        else -> "삭제"
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
        },
    )
}
