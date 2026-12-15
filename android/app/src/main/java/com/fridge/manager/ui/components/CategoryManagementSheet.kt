package com.fridge.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import com.fridge.manager.ui.main.ReorderButtons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryManagementBottomSheet(
    categories: List<HouseholdCategory>,
    onDismiss: () -> Unit,
    onCreateCategory: (name: String, icon: String?, colorHex: String?) -> Unit,
    onUpdateCategory: (categoryId: Long, name: String?, icon: String?, colorHex: String?) -> Unit,
    onSwapOrder: (HouseholdCategory, HouseholdCategory) -> Unit,
    onDeleteCategory: (categoryId: Long, moveToCode: String?) -> Unit,
    // Phase 101: 순서 바꾸기 진행 중이면 위·아래 버튼 비활성(뷰모델 `isReordering`, 장소와 공용)
    isReordering: Boolean = false,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAddDialog by remember { mutableStateOf(false) }
    var editingCategory by remember { mutableStateOf<HouseholdCategory?>(null) }
    var deletingCategory by remember { mutableStateOf<HouseholdCategory?>(null) }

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
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowUpward,
                                    contentDescription = "위로 이동",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (index < categories.lastIndex) {
                                        onSwapOrder(category, categories[index + 1])
                                    }
                                },
                                enabled = ReorderButtons.canMoveDown(index, categories.lastIndex, isReordering),
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowDownward,
                                    contentDescription = "아래로 이동",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = { editingCategory = category },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = "수정",
                                    tint = FreshKitchenColors.Primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = { deletingCategory = category },
                                enabled = categories.size > 1,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "삭제",
                                    tint = if (categories.size > 1) {
                                        FreshKitchenColors.ExpiredText
                                    } else {
                                        FreshKitchenColors.BorderSubtle
                                    },
                                    modifier = Modifier.size(18.dp),
                                )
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
            onConfirm = { name, icon, colorHex ->
                onCreateCategory(name, icon, colorHex)
                showAddDialog = false
            },
        )
    }

    editingCategory?.let { target ->
        CategoryEditorDialog(
            initial = target,
            onDismiss = { editingCategory = null },
            onConfirm = { name, icon, colorHex ->
                onUpdateCategory(target.id, name, icon, colorHex)
                editingCategory = null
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
            onDismissRequest = { deletingCategory = null },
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
                        deletingCategory = null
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
                TextButton(onClick = { deletingCategory = null }) {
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
    onConfirm: (name: String, icon: String?, colorHex: String?) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var selectedIcon by remember(initial) { mutableStateOf(initial?.icon ?: "label") }
    var selectedColor by remember(initial) { mutableStateOf(initial?.colorHex ?: "#00685F") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FreshKitchenColors.SurfaceWhite,
        title = { Text(if (initial == null) "새 카테고리 추가" else "카테고리 수정") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("카테고리 이름") },
                    placeholder = { Text("예: 채소/과일, 반찬, 밀키트") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = "색상 선택",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
                FlowRow(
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
                                .clickable { selectedColor = choice.hex },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = choice.label,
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
                onClick = { onConfirm(name.trim(), selectedIcon, selectedColor) },
                enabled = name.trim().isNotEmpty(),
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
