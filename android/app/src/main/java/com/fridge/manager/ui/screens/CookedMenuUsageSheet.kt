package com.fridge.manager.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.RecommendedMenu
import com.fridge.manager.ui.components.FreshSheetDragHandle
import com.fridge.manager.ui.main.CookedMenuUsage
import com.fridge.manager.ui.main.CookedRecordOnly
import com.fridge.manager.ui.main.CookedUsageAction
import com.fridge.manager.ui.main.CookedUsageChoice
import com.fridge.manager.ui.main.CookedUsageMode
import com.fridge.manager.ui.main.CookedUsageRow
import com.fridge.manager.ui.main.CookedUsageStepper
import com.fridge.manager.ui.main.DDayLabel
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

/**
 * Phase 144: `이 메뉴로 요리했어요` 바텀시트 — `<메뉴명> 재료 사용 처리`.
 * 맞춰진 냉장고 재료(임박 먼저, 기본 양념 제외)를 체크·`다 씀 | 일부 씀`(남은 양 스테퍼)으로 고르고 한 번에 처리한다.
 * 고른 값은 `rememberSaveable` 로 회전·프로세스 종료 뒤에도 남는다.
 * Phase 153: `재료 처리 없이 기록만`([canRecordOnly] 일 때) — 재료는 건드리지 않고 요리 기록만 남긴다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CookedMenuUsageSheet(
    menu: RecommendedMenu,
    activeItems: List<FoodItem>,
    isApplying: Boolean,
    onDismiss: () -> Unit,
    onApply: (List<CookedUsageAction>) -> Unit,
    canRecordOnly: Boolean = false,
    onRecordOnly: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val rows = remember(menu, activeItems) { CookedMenuUsage.buildRows(menu, activeItems) }
    var choicesRaw by rememberSaveable(menu.title) { mutableStateOf("") }
    val choices = remember(choicesRaw) { CookedMenuUsage.decodeChoices(choicesRaw) }
    fun update(row: CookedUsageRow, change: (CookedUsageChoice) -> CookedUsageChoice) {
        val next = choices + (row.itemId to change(CookedMenuUsage.choiceOf(row, choices)))
        choicesRaw = CookedMenuUsage.encodeChoices(next)
    }
    val count = CookedMenuUsage.checkedCount(rows, choices)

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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = CookedMenuUsage.title(menu.title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = CookedMenuUsage.CAPTION,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }

            if (rows.isEmpty()) {
                Text(
                    text = CookedMenuUsage.EMPTY_TEXT,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextSecondary,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                Column {
                    rows.forEach { row ->
                        HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                        CookedUsageRowView(
                            row = row,
                            choice = CookedMenuUsage.choiceOf(row, choices),
                            enabled = !isApplying,
                            onChange = { change -> update(row, change) },
                        )
                    }
                    HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                }
            }

            Text(
                text = CookedMenuUsage.FOOTER,
                style = MaterialTheme.typography.labelMedium,
                color = FreshKitchenColors.TextMuted,
            )
            Button(
                onClick = { onApply(CookedMenuUsage.buildActions(rows, choices)) },
                enabled = count > 0 && !isApplying,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp),
            ) {
                Text(text = CookedMenuUsage.applyLabel(count), fontWeight = FontWeight.Bold)
            }
            // Phase 153: 재료가 없거나 모두 체크를 풀어도 요리 기록만 남길 수 있게 한다
            TextButton(
                onClick = onRecordOnly,
                enabled = canRecordOnly,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(text = CookedRecordOnly.BUTTON_LABEL, color = FreshKitchenColors.Primary, fontWeight = FontWeight.SemiBold)
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(text = CookedMenuUsage.CANCEL_LABEL, color = FreshKitchenColors.TextSecondary)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CookedUsageRowView(
    row: CookedUsageRow,
    choice: CookedUsageChoice,
    enabled: Boolean,
    onChange: ((CookedUsageChoice) -> CookedUsageChoice) -> Unit,
) {
    val canPartial = CookedUsageStepper.canPartial(row.quantity, row.unit)
    Column(
        modifier = Modifier.padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = choice.checked,
                onCheckedChange = { checked -> onChange { it.copy(checked = checked) } },
                enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = FreshKitchenColors.Primary),
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = row.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = FreshKitchenColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    row.dDay?.let { days ->
                        Spacer(Modifier.width(6.dp))
                        CookedUsageDDayBadge(days)
                    }
                }
                Text(
                    text = row.stockLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (choice.checked) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 48.dp),
            ) {
                SegmentedButton(
                    selected = choice.mode == CookedUsageMode.ALL || !canPartial,
                    onClick = { onChange { it.copy(mode = CookedUsageMode.ALL) } },
                    enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text(CookedMenuUsage.ALL_LABEL) }
                SegmentedButton(
                    selected = choice.mode == CookedUsageMode.PARTIAL && canPartial,
                    onClick = { onChange { it.copy(mode = CookedUsageMode.PARTIAL) } },
                    enabled = enabled && canPartial,
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text(CookedMenuUsage.PARTIAL_LABEL) }
            }
            if (choice.mode == CookedUsageMode.PARTIAL && canPartial) {
                val remaining = CookedUsageStepper.clamp(choice.remaining, row.quantity, row.unit)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = CookedMenuUsage.REMAINING_LABEL,
                        style = MaterialTheme.typography.labelLarge,
                        color = FreshKitchenColors.TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = FreshKitchenShapes.Control,
                        color = FreshKitchenColors.SurfaceMuted,
                        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    onChange { it.copy(remaining = CookedUsageStepper.decrease(remaining, row.quantity, row.unit)) }
                                },
                                enabled = enabled && CookedUsageStepper.canDecrease(remaining, row.quantity, row.unit),
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = "남은 양 줄이기", modifier = Modifier.size(18.dp))
                            }
                            Text(
                                text = "${ConsumePresets.formatQuantity(remaining)}${row.unit}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextPrimary,
                            )
                            IconButton(
                                onClick = {
                                    onChange { it.copy(remaining = CookedUsageStepper.increase(remaining, row.quantity, row.unit)) }
                                },
                                enabled = enabled && CookedUsageStepper.canIncrease(remaining, row.quantity, row.unit),
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = "남은 양 늘리기", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CookedUsageDDayBadge(days: Int) {
    val (bg, fg) = when {
        days < 0 -> FreshKitchenColors.ExpiredBg to FreshKitchenColors.ExpiredText
        days == 0 -> FreshKitchenColors.TodayBg to FreshKitchenColors.TodayText
        days <= 3 -> FreshKitchenColors.ExpiringBg to FreshKitchenColors.ExpiringText
        else -> FreshKitchenColors.NoneBg to FreshKitchenColors.NoneText
    }
    Surface(shape = FreshKitchenShapes.Pill, color = bg) {
        Text(
            text = DDayLabel.of(days),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = fg,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
