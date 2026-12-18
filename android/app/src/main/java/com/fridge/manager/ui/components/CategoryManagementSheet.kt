package com.fridge.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import com.fridge.manager.ui.main.ItemActionKeys
import com.fridge.manager.ui.main.CategoryEditChanges
import com.fridge.manager.ui.main.CategoryEditFields
import com.fridge.manager.ui.main.EditorDialogResult
import com.fridge.manager.ui.main.SaveKeys
import com.fridge.manager.ui.main.RestoreNotices
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.main.ReorderButtons
import com.fridge.manager.ui.main.RowActionLabels
import com.fridge.manager.ui.main.RowIconButtonSize
import com.fridge.manager.ui.main.SettingsNameLimits
import com.fridge.manager.ui.main.SheetTargetLookup

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryManagementBottomSheet(
    categories: List<HouseholdCategory>,
    onDismiss: () -> Unit,
    // Phase 114: 성공했을 때만 창을 닫는다. Phase 116: 결과는 콜백 대신 뷰모델의 저장 상태([saveState])로 받는다
    onCreateCategory: (name: String, icon: String?, colorHex: String?) -> Unit,
    onUpdateCategory: (
        categoryId: Long,
        name: String?,
        icon: String?,
        colorHex: String?,
    ) -> Unit,
    onSwapOrder: (HouseholdCategory, HouseholdCategory) -> Unit,
    onDeleteCategory: (categoryId: Long, moveToCode: String?) -> Unit,
    // Phase 101: 순서 바꾸기 진행 중이면 위·아래 버튼 비활성(뷰모델 `isReordering`, 장소와 공용)
    isReordering: Boolean = false,
    // Phase 116: 저장 진행 중 표시·결과(회전 뒤에도 저장 버튼을 막고 결과로 창을 닫음)
    saveState: SaveRequestUiState = SaveRequestUiState.Empty,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Phase 114: 회전에도 열린 창을 유지한다. 객체 대신 id 를 저장하고 지금 목록에서 찾는다(없으면 닫음)
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var editingCategoryId by rememberSaveable { mutableStateOf<Long?>(null) }
    var deletingCategoryId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editingCategory = SheetTargetLookup.find(categories, editingCategoryId) { it.id }
    val deletingCategory = SheetTargetLookup.find(categories, deletingCategoryId) { it.id }
    LaunchedEffect(categories, editingCategoryId, deletingCategoryId) {
        if (SheetTargetLookup.isGone(categories, editingCategoryId) { it.id }) editingCategoryId = null
        if (SheetTargetLookup.isGone(categories, deletingCategoryId) { it.id }) deletingCategoryId = null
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
                        text = "카테고리 관리",
                        style = MaterialTheme.typography.titleLarge,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    Text(
                        text = "우리집 재고·장보기 카테고리를 자유롭게 추가하고 수정하세요",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
                Button(
                    onClick = { showAddDialog = true },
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
                    Text("추가")
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(categories, key = { _, cat -> cat.id }) { index, category ->
                    val visual = category.toVisual()
                    Surface(
                        shape = FreshKitchenShapes.Control,
                        color = FreshKitchenColors.SurfaceMuted,
                        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(visual.softBg),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = visual.icon,
                                    contentDescription = null,
                                    tint = visual.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = category.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                                Text(
                                    text = if (category.isDefault) "기본 카테고리" else "사용자 추가",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FreshKitchenColors.TextMuted,
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (index > 0) onSwapOrder(category, categories[index - 1])
                                },
                                enabled = ReorderButtons.canMoveUp(index, isReordering),
                                modifier = Modifier.size(RowIconButtonSize.TOUCH_DP.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowUpward,
                                    contentDescription = RowActionLabels.moveUp(category.name),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (index < categories.lastIndex) {
                                        onSwapOrder(category, categories[index + 1])
                                    }
                                },
                                enabled = ReorderButtons.canMoveDown(index, categories.lastIndex, isReordering),
                                modifier = Modifier.size(RowIconButtonSize.TOUCH_DP.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowDownward,
                                    contentDescription = RowActionLabels.moveDown(category.name),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            // Phase 158: 수정·삭제는 붙어 있어 잘못 누르기 쉬워 `⋮` 메뉴로 모은다
                            var menuOpen by remember(category.id) { mutableStateOf(false) }
                            val deleteEnabled = categories.size > 1 &&
                                !saveState.isSaving(ItemActionKeys.categoryDelete(category.id))
                            Box {
                                IconButton(
                                    onClick = { menuOpen = true },
                                    modifier = Modifier.size(RowIconButtonSize.TOUCH_DP.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.MoreVert,
                                        contentDescription = RowIconButtonSize.moreLabel(category.name),
                                        tint = FreshKitchenColors.TextSecondary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(RowIconButtonSize.MENU_EDIT) },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.Edit,
                                                contentDescription = null,
                                                tint = FreshKitchenColors.Primary,
                                            )
                                        },
                                        modifier = Modifier.semantics {
                                            contentDescription = RowActionLabels.edit(category.name)
                                        },
                                        onClick = {
                                            menuOpen = false
                                            editingCategoryId = category.id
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
                                            contentDescription = RowActionLabels.delete(category.name)
                                        },
                                        onClick = {
                                            menuOpen = false
                                            deletingCategoryId = category.id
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

    if (showAddDialog) {
        CategoryEditorDialog(
            initial = null,
            onDismiss = { showAddDialog = false },
            saveKey = SaveKeys.CATEGORY_CREATE,
            saveState = saveState,
            onConfirm = { edited, _ -> onCreateCategory(edited.name, edited.icon, edited.colorHex) },
            // Phase 114: 서버가 받아들였을 때만 닫는다(중복 이름·길이 초과면 입력을 지키고 창 안에 문구)
            onSaved = { showAddDialog = false },
        )
    }

    editingCategory?.let { target ->
        CategoryEditorDialog(
            initial = target,
            onDismiss = { editingCategoryId = null },
            saveKey = SaveKeys.categoryUpdate(target.id),
            saveState = saveState,
            onConfirm = { edited, initial ->
                // Phase 136: 창을 처음 열었을 때의 값과 다른 칸만 보낸다(다른 가족의 이름·아이콘·색 변경을 되돌리지 않음)
                val changes = CategoryEditChanges.of(initial, edited)
                onUpdateCategory(target.id, changes.name, changes.icon, changes.colorHex)
            },
            onSaved = {
                if (EditorDialogResult.shouldCloseEdit(null, editingCategoryId, target.id)) editingCategoryId = null
            },
        )
    }

    deletingCategory?.let { target ->
        val candidates = remember(categories, target.id) {
            categories.filter { it.id != target.id }
        }
        var selectedMoveCode by remember(target.id, candidates) {
            mutableStateOf(
                candidates.find { it.code == "ETC" }?.code ?: candidates.firstOrNull()?.code,
            )
        }

        AlertDialog(
            onDismissRequest = { deletingCategoryId = null },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text("'${target.name}' 카테고리를 삭제할까요?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "이 카테고리에 속한 재고·장보기 품목은 선택한 카테고리로 자동 이동됩니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )
                    Text(
                        text = "품목 이동 대상 카테고리",
                        style = MaterialTheme.typography.labelLarge,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    CategoryMigrationChips(
                        candidates = candidates,
                        selectedCode = selectedMoveCode,
                        onSelect = { selectedMoveCode = it },
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteCategory(target.id, selectedMoveCode)
                        deletingCategoryId = null
                    },
                    enabled = selectedMoveCode != null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.ExpiredText,
                    ),
                ) {
                    Text("이관 후 삭제")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingCategoryId = null }) {
                    Text("취소")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryMigrationChips(
    candidates: List<HouseholdCategory>,
    selectedCode: String?,
    onSelect: (String) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        candidates.forEach { cat ->
            FilterChip(
                selected = selectedCode == cat.code,
                onClick = { onSelect(cat.code) },
                label = { Text(cat.name) },
                shape = FreshKitchenShapes.Pill,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = FreshKitchenColors.PrimarySoft,
                    selectedLabelColor = FreshKitchenColors.Primary,
                ),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryEditorDialog(
    initial: HouseholdCategory?,
    onDismiss: () -> Unit,
    // Phase 116: 저장 진행 중 표시·결과는 뷰모델 저장 상태에서 읽는다(회전 뒤 다시 만든 창도 같은 결과를 받음)
    saveKey: String,
    saveState: SaveRequestUiState,
    /** Phase 136: [edited] 지금 입력, [initial] 창을 처음 열었을 때의 값(회전에도 유지) */
    onConfirm: (edited: CategoryEditFields, initial: CategoryEditFields) -> Unit,
    /** 저장 성공 — 창을 닫는다. 실패 문구는 창 안에 보여 준다. */
    onSaved: () -> Unit,
) {
    // Phase 114: 회전에도 입력을 지킨다(대상 id 가 바뀌면 새로 시작)
    val key = initial?.id
    var name by rememberSaveable(key) { mutableStateOf(initial?.name.orEmpty()) }
    var selectedIcon by rememberSaveable(key) { mutableStateOf(initial?.icon ?: "label") }
    var selectedColor by rememberSaveable(key) { mutableStateOf(initial?.colorHex ?: "#00685F") }
    // Phase 136: 처음 값(비교 기준). 열린 동안 다른 가족이 바꿔 [initial] 이 새로 와도 이 값은 그대로 둔다
    val initialName by rememberSaveable(key) { mutableStateOf(initial?.name.orEmpty()) }
    val initialIcon by rememberSaveable(key) { mutableStateOf(initial?.icon ?: "label") }
    val initialColor by rememberSaveable(key) { mutableStateOf(initial?.colorHex ?: "#00685F") }
    var saveError by rememberSaveable(key) { mutableStateOf<String?>(null) }
    // Phase 116: 저장을 눌러 결과를 기다리는 중(회전에 저장). 버튼은 뷰모델의 진행 중 표시로 막는다
    var awaitingResult by rememberSaveable(key) { mutableStateOf(false) }
    val saving = saveState.isSaving(saveKey)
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

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FreshKitchenColors.SurfaceWhite,
        title = { Text(if (initial == null) "새 카테고리 추가" else "카테고리 수정") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = SettingsNameLimits.limitCategoryName(it)
                        saveError = null
                    },
                    label = { Text("카테고리 이름") },
                    placeholder = { Text("예: 채소/과일, 반찬, 밀키트") },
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
                    text = "색상 선택",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CATEGORY_COLOR_CHOICES.forEach { choice ->
                        val isSelected = selectedColor.equals(choice.hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(choice.color)
                                .then(
                                    if (isSelected) {
                                        Modifier.border(2.dp, FreshKitchenColors.TextPrimary, CircleShape)
                                    } else {
                                        Modifier
                                    },
                                )
                                // Phase 114: 견본을 라디오 버튼처럼 읽는다(색 이름·선택 상태)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = { selectedColor = choice.hex },
                                )
                                .semantics { contentDescription = RowActionLabels.colorSwatch(choice.label) },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "아이콘 선택",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CATEGORY_ICON_CHOICES.forEach { choice ->
                        val isSelected = selectedIcon.equals(choice.key, ignoreCase = true)
                        val accent = parseHexColor(selectedColor)
                        Surface(
                            onClick = { selectedIcon = choice.key },
                            shape = FreshKitchenShapes.Control,
                            color = if (isSelected) accent.copy(alpha = 0.14f) else FreshKitchenColors.SurfaceMuted,
                            border = if (isSelected) BorderStroke(1.5.dp, accent) else null,
                        ) {
                            Box(
                                modifier = Modifier.padding(8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = choice.icon,
                                    contentDescription = choice.label,
                                    tint = if (isSelected) accent else FreshKitchenColors.TextSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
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
                        CategoryEditFields(name.trim(), selectedIcon, selectedColor),
                        CategoryEditFields(initialName, initialIcon, initialColor),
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
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
        },
    )
}
