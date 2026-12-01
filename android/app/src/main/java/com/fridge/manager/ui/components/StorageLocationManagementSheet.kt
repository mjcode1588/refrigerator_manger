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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode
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
    onCreateLocation: (parentId: Long?, name: String, storageType: String, icon: String?) -> Unit,
    onUpdateLocation: (
        locationId: Long,
        parentId: Long?,
        changeParent: Boolean,
        name: String?,
        storageType: String?,
        icon: String?,
    ) -> Unit,
    onSwapLocationOrder: (StorageLocationNode, StorageLocationNode) -> Unit,
    onDeleteLocation: (locationId: Long, strategy: String, moveToLocationId: Long?) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val orderedLocations = remember(flatLocations) { buildOrderedFlatTree(flatLocations) }
    val siblingsByParent = remember(flatLocations) {
        flatLocations.groupBy { it.parentId }.mapValues { (_, list) ->
            list.sortedWith(compareBy<StorageLocationNode> { it.sortOrder }.thenBy { it.id })
        }
    }

    var addParentId by remember { mutableStateOf<Long?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingLocation by remember { mutableStateOf<StorageLocationNode?>(null) }
    var deletingLocation by remember { mutableStateOf<StorageLocationNode?>(null) }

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
                        containerColor = FreshKitchenColors.PrimaryTealDeep,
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
                                    tint = FreshKitchenColors.PrimaryTealDeep,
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
                                    enabled = siblingIdx > 0,
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowUpward,
                                        contentDescription = "위로",
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (siblingIdx in 0 until siblings.lastIndex) {
                                            onSwapLocationOrder(loc, siblings[siblingIdx + 1])
                                        }
                                    },
                                    enabled = siblingIdx in 0 until siblings.lastIndex,
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowDownward,
                                        contentDescription = "아래로",
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        addParentId = loc.id
                                        showAddDialog = true
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.SubdirectoryArrowRight,
                                        contentDescription = "하위 추가",
                                        tint = FreshKitchenColors.PrimaryTealDeep,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { editingLocation = loc },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = "수정",
                                        tint = FreshKitchenColors.TextSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { deletingLocation = loc },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = "삭제",
                                        tint = FreshKitchenColors.ExpiredText,
                                        modifier = Modifier.size(16.dp),
                                    )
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
            onConfirm = { name, storageType, icon, parentId ->
                onCreateLocation(parentId, name, storageType, icon)
                showAddDialog = false
            },
        )
    }

    editingLocation?.let { target ->
        LocationEditorDialog(
            initial = target,
            initialParentId = target.parentId,
            flatLocations = orderedLocations,
            onDismiss = { editingLocation = null },
            onConfirm = { name, storageType, icon, parentId ->
                val parentChanged = parentId != target.parentId
                onUpdateLocation(
                    target.id,
                    parentId,
                    parentChanged,
                    name,
                    storageType,
                    icon,
                )
                editingLocation = null
            },
        )
    }

    deletingLocation?.let { target ->
        LocationDeleteDialog(
            target = target,
            flatLocations = orderedLocations,
            activeItems = activeItems,
            onDismiss = { deletingLocation = null },
            onConfirmDelete = { strategy, moveToId ->
                onDeleteLocation(target.id, strategy, moveToId)
                deletingLocation = null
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
    onConfirm: (name: String, storageType: String, icon: String?, parentId: Long?) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var storageType by remember(initial) { mutableStateOf(initial?.storageType ?: "FRIDGE") }
    var iconKey by remember(initial) { mutableStateOf(initial?.icon ?: "kitchen") }
    var selectedParentId by remember(initial, initialParentId) { mutableStateOf(initialParentId) }

    val forbiddenParentIds = remember(initial, flatLocations) {
        if (initial == null) emptySet()
        else collectLocationDescendantIds(initial.id, flatLocations)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FreshKitchenColors.SurfaceWhite,
        title = { Text(if (initial == null) "보관 장소 추가" else "보관 장소 수정") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("보관 장소 이름") },
                    placeholder = { Text("예: 주방 냉장고, 냉동실 하단 서랍") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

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
                                selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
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
                                BorderStroke(1.5.dp, FreshKitchenColors.PrimaryTealDeep)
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
                                        FreshKitchenColors.PrimaryTealDeep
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
                            selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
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
                                selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
                            ),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.trim(), storageType, iconKey, selectedParentId) },
                enabled = name.trim().isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.PrimaryTealDeep,
                ),
            ) {
                Text(if (initial == null) "추가" else "저장")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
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
    onDismiss: () -> Unit,
    onConfirmDelete: (strategy: String, moveToLocationId: Long?) -> Unit,
) {
    val descendants = remember(target.id, flatLocations) {
        collectLocationDescendantIds(target.id, flatLocations)
    }
    val hasChildren = descendants.size > 1
    val itemCount = activeItems.count { it.locationId in descendants }
    val isNonEmpty = hasChildren || itemCount > 0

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
    var showCascadeSecondConfirm by remember(target.id) { mutableStateOf(false) }

    if (showCascadeSecondConfirm) {
        AlertDialog(
            onDismissRequest = { showCascadeSecondConfirm = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text("정말 일괄 삭제할까요?") },
            text = {
                Text(
                    "'${target.name}' 및 하위 구역(${descendants.size - 1}개)과 보관 중인 품목 ${itemCount}개가 모두 영구 삭제됩니다. 이 작업은 되돌릴 수 없습니다.",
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
                        text = "하위 구역 ${descendants.size - 1}개, 보관 품목 ${itemCount}개가 있습니다. 삭제 방식을 선택해 주세요.",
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
                                            selectedLabelColor = FreshKitchenColors.PrimaryTealDeep,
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
                                "소속된 모든 하위 구역과 식재료가 함께 삭제됩니다.",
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
                        FreshKitchenColors.PrimaryTealDeep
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
