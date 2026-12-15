package com.fridge.manager.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.LotInputResult
import com.fridge.manager.domain.item.LotUpdateInput
import com.fridge.manager.domain.item.OpenExpiryChoice
import com.fridge.manager.domain.item.OpenLotInput
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.ItemLot
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import java.time.LocalDate

/** Phase 36: 상세 시트의 묶음 작업 콜백 묶음. */
data class ItemLotCallbacks(
    val onConsumeLot: (itemId: Long, lotId: Long, remainingQuantity: Double, note: String?) -> Unit,
    val onOpenLot: (itemId: Long, lotId: Long, input: OpenLotInput) -> Unit,
    val onUpdateLot: (itemId: Long, lotId: Long, input: LotUpdateInput) -> Unit,
    val onDiscardLot: (itemId: Long, lotId: Long) -> Unit,
    val onAddLot: (itemId: Long, input: LotInput) -> Unit,
)

private fun todayKst(): LocalDate = LocalDate.now(CalculateDDayUseCase.KST_ZONE)

/** 묶음 기한 글자색: 임박·당일·만료는 의미 색, 나머지는 보조 잉크. */
private fun lotExpiryColor(state: ExpiryState): Color = when (state) {
    ExpiryState.EXPIRED -> FreshKitchenColors.ExpiredText
    ExpiryState.TODAY -> FreshKitchenColors.TodayText
    ExpiryState.EXPIRING_SOON -> FreshKitchenColors.ExpiringText
    ExpiryState.SAFE, ExpiryState.NONE -> FreshKitchenColors.TextSecondary
}

/** 헤더용 `합계 2.5봉` 칩 (Stitch 시안). */
@Composable
internal fun LotTotalChip(item: FoodItem) {
    Surface(shape = RoundedCornerShape8, color = FreshKitchenColors.PrimarySoft) {
        Text(
            text = "합계 ${ConsumePresets.formatQuantity(item.quantity)}${ItemLots.unitLabel(item.unit)}",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = FreshKitchenColors.Primary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/** `개봉 12/10` 칩. 기한 상태 색과 구분되도록 강조(파란 계열) 토큰을 쓴다. */
@Composable
internal fun LotOpenedChip(text: String) {
    Surface(shape = FreshKitchenShapes.Pill, color = FreshKitchenColors.PrimarySoft) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = FreshKitchenColors.Primary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

private val RoundedCornerShape8 = RoundedCornerShape(8.dp)

/**
 * 품목 상세 시트의 `묶음` 섹션 (명세 5절, Stitch `3d0c40f1…`).
 * 묶음을 FIFO 순서로 나열하고, 누른 묶음만 펼쳐 그 묶음 기준 소비 카드와 개봉·수정·폐기를 보여준다.
 * 묶음이 1개뿐이면 접힌 한 줄로 시작해 기존 화면과 거의 같게 보인다.
 */
@Composable
internal fun ItemLotSection(
    item: FoodItem,
    callbacks: ItemLotCallbacks,
) {
    val lots = remember(item.lots) { ItemLots.sortedFifo(item.lots) }
    if (lots.isEmpty()) return

    var expanded by remember(item.id) { mutableStateOf(lots.size >= 2) }
    var selectedLotId by remember(item.id) { mutableStateOf<Long?>(null) }
    var openTarget by remember(item.id) { mutableStateOf<ItemLot?>(null) }
    var editTarget by remember(item.id) { mutableStateOf<ItemLot?>(null) }
    var discardTarget by remember(item.id) { mutableStateOf<ItemLot?>(null) }
    var showAddDialog by remember(item.id) { mutableStateOf(false) }
    val unit = ItemLots.unitLabel(item.unit)

    // 묶음이 2개 이상이면(묶음 추가·개봉 분할 후 포함) 항상 펼쳐 보여준다
    val showLots = expanded || lots.size >= 2

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Phase 110: 묶음 1개일 때 펼치기 줄에 버튼 역할·동작 이름을 준다
                .clickable(
                    enabled = lots.size == 1,
                    role = Role.Button,
                    onClickLabel = if (showLots) "묶음 접기" else "묶음 펼치기",
                ) { expanded = !showLots },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "묶음 ${lots.size}개",
                style = MaterialTheme.typography.titleMedium,
                color = FreshKitchenColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            if (lots.size == 1) {
                Text(
                    text = if (showLots) "접기" else "개봉·기한별 관리",
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextMuted,
                )
                Icon(
                    imageVector = if (showLots) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (showLots) "묶음 접기" else "묶음 펼치기",
                    tint = FreshKitchenColors.TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (showLots) {
            lots.forEach { lot ->
                val selected = selectedLotId == lot.id
                LotRow(
                    lot = lot,
                    unit = unit,
                    selected = selected,
                    onClick = { selectedLotId = if (selected) null else lot.id },
                ) {
                    PartialConsumeInlineCard(
                        stateKey = lot.id,
                        totalQuantity = lot.quantity,
                        unit = item.unit,
                        onRecordRemaining = { remaining, note ->
                            callbacks.onConsumeLot(item.id, lot.id, remaining, note)
                        },
                        lotMode = true,
                        lotActions = {
                            if (!lot.isOpened) {
                                LotTextAction("개봉", FreshKitchenColors.TextSecondary) { openTarget = lot }
                            }
                            LotTextAction("수정", FreshKitchenColors.TextSecondary) { editTarget = lot }
                            LotTextAction("폐기", FreshKitchenColors.ExpiredText) { discardTarget = lot }
                        },
                    )
                }
            }

            OutlinedButton(
                onClick = { showAddDialog = true },
                enabled = lots.size < ItemLots.MAX_LOTS,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = FreshKitchenShapes.Control,
                border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                    tint = FreshKitchenColors.Primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text("묶음 추가", fontWeight = FontWeight.Bold, color = FreshKitchenColors.Primary)
            }
        }
    }

    openTarget?.let { lot ->
        OpenLotDialog(
            lot = lot,
            unit = item.unit,
            expiryType = item.expiryType,
            onDismiss = { openTarget = null },
            onConfirm = { input ->
                callbacks.onOpenLot(item.id, lot.id, input)
                openTarget = null
            },
        )
    }
    editTarget?.let { lot ->
        LotEditDialog(
            lot = lot,
            unit = item.unit,
            expiryType = item.expiryType,
            onDismiss = { editTarget = null },
            onSave = { input ->
                if (!input.isEmpty) callbacks.onUpdateLot(item.id, lot.id, input)
                editTarget = null
            },
        )
    }
    discardTarget?.let { lot ->
        val isLast = lots.size == 1
        AlertDialog(
            onDismissRequest = { discardTarget = null },
            title = { Text("이 묶음을 폐기할까요?") },
            text = {
                Text(
                    buildString {
                        append("${ConsumePresets.formatQuantity(lot.quantity)}$unit")
                        ItemLots.shortDate(lot.expiryDate)?.let { append(" · ~$it") }
                        append(" 묶음을 폐기합니다.")
                        if (isLast) append("\n마지막 묶음이라 품목도 폐기 처리됩니다.")
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    callbacks.onDiscardLot(item.id, lot.id)
                    if (selectedLotId == lot.id) selectedLotId = null
                    discardTarget = null
                }) { Text("폐기", color = FreshKitchenColors.ExpiredText) }
            },
            dismissButton = { TextButton(onClick = { discardTarget = null }) { Text("취소") } },
        )
    }
    if (showAddDialog) {
        AddLotDialog(
            unit = item.unit,
            expiryType = item.expiryType,
            onDismiss = { showAddDialog = false },
            onAdd = { input ->
                callbacks.onAddLot(item.id, input)
                showAddDialog = false
            },
        )
    }
}

@Composable
private fun LotRow(
    lot: ItemLot,
    unit: String,
    selected: Boolean,
    onClick: () -> Unit,
    expandedContent: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Control,
        color = FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(
            1.dp,
            if (selected) FreshKitchenColors.Primary else FreshKitchenColors.BorderSubtle,
        ),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${ConsumePresets.formatQuantity(lot.quantity)}$unit",
                    style = MaterialTheme.typography.titleMedium,
                    color = FreshKitchenColors.TextPrimary,
                    maxLines = 1,
                )
                ItemLots.openedLabel(lot.openedAt)?.let { LotOpenedChip(it) }
                Spacer(Modifier.weight(1f))
                Text(
                    text = ItemLots.expiryLabel(lot.expiryDate, lot.dDay),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = lotExpiryColor(lot.expiryState),
                    maxLines = 1,
                )
            }
            if (!lot.memo.isNullOrBlank()) {
                Text(
                    text = lot.memo,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            }
            if (selected) {
                Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    expandedContent()
                }
            }
        }
    }
}

@Composable
private fun LotTextAction(label: String, color: Color, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        modifier = Modifier.widthIn(min = 40.dp),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold, color = color)
    }
}

/** 수량 스테퍼 (개봉 다이얼로그·등록 탭 묶음 행 공용). */
@Composable
internal fun LotQuantityStepper(
    value: Double,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = FreshKitchenColors.SurfaceMuted,
) {
    Surface(modifier = modifier, shape = FreshKitchenShapes.Control, color = background) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDecrease, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Outlined.Remove, contentDescription = "수량 줄이기", modifier = Modifier.size(18.dp))
            }
            Text(
                text = ConsumePresets.formatQuantity(value),
                style = MaterialTheme.typography.titleMedium,
                color = FreshKitchenColors.TextPrimary,
                modifier = Modifier.widthIn(min = 28.dp),
                textAlign = TextAlign.Center,
            )
            IconButton(onClick = onIncrease, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Outlined.Add, contentDescription = "수량 늘리기", modifier = Modifier.size(18.dp))
            }
        }
    }
}

private enum class OpenExpiryMode { KEEP, DAYS, DATE }

/**
 * 개봉 다이얼로그 (명세 4.9·5절, Stitch `1c4da1b2…` 오른쪽).
 * 개봉 수량(기본 `min(1, 묶음 수량)`), 개봉 후 기한(원래 기한 유지 / 오늘부터 N일 / 날짜 선택).
 */
@Composable
internal fun OpenLotDialog(
    lot: ItemLot,
    unit: String,
    expiryType: String,
    onDismiss: () -> Unit,
    onConfirm: (OpenLotInput) -> Unit,
) {
    val today = remember { todayKst() }
    var quantity by remember(lot.id) { mutableStateOf(ItemLots.defaultOpenQuantity(lot.quantity)) }
    var mode by remember(lot.id) { mutableStateOf(OpenExpiryMode.KEEP) }
    var daysText by remember(lot.id) { mutableStateOf("3") }
    var dateText by remember(lot.id) { mutableStateOf(lot.expiryDate.orEmpty()) }
    var error by remember(lot.id) { mutableStateOf<String?>(null) }
    val hasExpiry = expiryType != ItemLots.EXPIRY_NONE

    val choice: OpenExpiryChoice = when (mode) {
        OpenExpiryMode.KEEP -> OpenExpiryChoice.KeepOriginal
        OpenExpiryMode.DAYS -> OpenExpiryChoice.DaysFromToday(daysText.trim().toIntOrNull() ?: -1)
        OpenExpiryMode.DATE -> OpenExpiryChoice.Date(dateText)
    }
    val daysPreview = daysText.trim().toIntOrNull()
        ?.takeIf { it in 0..ItemLots.MAX_OPEN_DAYS }
        ?.let { ItemLots.shortDate(today.plusDays(it.toLong()).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Card,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("개봉하기", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = ItemLots.lotSourceLabel(lot, unit),
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextSecondary,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "개봉할 수량",
                        style = MaterialTheme.typography.titleSmall,
                        color = FreshKitchenColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    LotQuantityStepper(
                        value = quantity,
                        onDecrease = { quantity = ItemLots.stepOpenQuantity(quantity, -1.0, lot.quantity) },
                        onIncrease = { quantity = ItemLots.stepOpenQuantity(quantity, 1.0, lot.quantity) },
                    )
                }
                if (hasExpiry) {
                    HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                    Text(
                        text = "개봉 후 기한",
                        style = MaterialTheme.typography.titleSmall,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    OpenExpiryOption(
                        selected = mode == OpenExpiryMode.KEEP,
                        label = "원래 기한 유지 (${ItemLots.shortDate(lot.expiryDate) ?: "없음"})",
                        onSelect = { mode = OpenExpiryMode.KEEP },
                    )
                    OpenExpiryOption(
                        selected = mode == OpenExpiryMode.DAYS,
                        label = "오늘부터 ${daysText.trim().ifEmpty { "N" }}일" +
                            (daysPreview?.let { " ($it)" } ?: ""),
                        onSelect = { mode = OpenExpiryMode.DAYS },
                    ) {
                        Surface(
                            shape = RoundedCornerShape8,
                            color = FreshKitchenColors.SurfaceWhite,
                            border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicTextField(
                                    value = daysText,
                                    onValueChange = { raw ->
                                        daysText = raw.filter { it.isDigit() }.take(3)
                                        mode = OpenExpiryMode.DAYS
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    textStyle = MaterialTheme.typography.titleSmall.copy(
                                        color = FreshKitchenColors.Primary,
                                    ),
                                    modifier = Modifier.width(32.dp),
                                )
                                Text("일", style = MaterialTheme.typography.bodyMedium, color = FreshKitchenColors.TextSecondary)
                            }
                        }
                    }
                    OpenExpiryOption(
                        selected = mode == OpenExpiryMode.DATE,
                        label = "날짜 선택",
                        onSelect = { mode = OpenExpiryMode.DATE },
                    )
                    if (mode == OpenExpiryMode.DATE) {
                        LotDateField(
                            value = dateText,
                            onValueChange = { dateText = it },
                            label = "개봉 후 기한 (YYYY-MM-DD)",
                        )
                    }
                }
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onDismiss,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.SurfaceMuted,
                        contentColor = FreshKitchenColors.TextPrimary,
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                    modifier = Modifier.weight(1f),
                ) { Text("취소", fontWeight = FontWeight.Bold) }
                Button(
                    onClick = {
                        when (val result = ItemLots.buildOpenInput(lot, quantity, choice, expiryType, today)) {
                            is LotInputResult.Ok -> onConfirm(result.value)
                            is LotInputResult.Invalid -> error = result.message
                        }
                    },
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(containerColor = FreshKitchenColors.Primary),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                    modifier = Modifier.weight(1f),
                ) { Text("개봉", fontWeight = FontWeight.Bold) }
            }
        },
    )
}

@Composable
private fun OpenExpiryOption(
    selected: Boolean,
    label: String,
    onSelect: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        shape = FreshKitchenShapes.Control,
        color = if (selected) FreshKitchenColors.AccentSurface else FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(
            1.dp,
            if (selected) FreshKitchenColors.Primary else FreshKitchenColors.BorderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = onSelect,
                colors = RadioButtonDefaults.colors(selectedColor = FreshKitchenColors.Primary),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = FreshKitchenColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            trailing()
            Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
private fun lotFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = FreshKitchenColors.SurfaceMuted,
    unfocusedContainerColor = FreshKitchenColors.SurfaceMuted,
    focusedBorderColor = FreshKitchenColors.Primary,
    unfocusedBorderColor = Color.Transparent,
)

@Composable
private fun LotDateField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val valid = value.isBlank() || ItemLots.parseDate(value) != null
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text("예: 2026-12-31") },
        isError = !valid,
        singleLine = true,
        shape = FreshKitchenShapes.Control,
        colors = lotFieldColors(),
        modifier = modifier.fillMaxWidth(),
    )
}

/** `+3일` 같은 빠른 날짜 칩. */
@Composable
private fun QuickDateChips(today: LocalDate, onPick: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(3L to "+3일", 7L to "+1주", 30L to "+1개월").forEach { (days, label) ->
            FilterChip(
                selected = false,
                onClick = { onPick(today.plusDays(days).toString()) },
                label = { Text(label) },
                shape = FreshKitchenShapes.Pill,
            )
        }
    }
}

/** 묶음 수정 (명세 4.10): 수량·기한·개봉일·메모. 바뀐 값만 보낸다. */
@Composable
internal fun LotEditDialog(
    lot: ItemLot,
    unit: String,
    expiryType: String,
    onDismiss: () -> Unit,
    onSave: (LotUpdateInput) -> Unit,
) {
    val today = remember { todayKst() }
    var quantityText by remember(lot.id) { mutableStateOf(ConsumePresets.formatQuantity(lot.quantity)) }
    var expiryText by remember(lot.id) { mutableStateOf(lot.expiryDate.orEmpty()) }
    var openedText by remember(lot.id) { mutableStateOf(lot.openedAt.orEmpty()) }
    var memoText by remember(lot.id) { mutableStateOf(lot.memo.orEmpty()) }
    var error by remember(lot.id) { mutableStateOf<String?>(null) }
    val hasExpiry = expiryType != ItemLots.EXPIRY_NONE

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Card,
        title = { Text("묶음 수정", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = quantityText,
                    onValueChange = { quantityText = it },
                    label = { Text("수량 (${ItemLots.unitLabel(unit)})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = lotFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasExpiry) {
                    LotDateField(value = expiryText, onValueChange = { expiryText = it }, label = "기한 (비우면 없음)")
                    QuickDateChips(today) { expiryText = it }
                }
                LotDateField(value = openedText, onValueChange = { openedText = it }, label = "개봉일 (비우면 미개봉)")
                OutlinedTextField(
                    value = memoText,
                    onValueChange = { memoText = it.take(ItemLots.MAX_MEMO) },
                    label = { Text("메모 (선택)") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = lotFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (
                    val result = ItemLots.buildLotUpdate(
                        original = lot,
                        quantityText = quantityText,
                        expiryText = expiryText,
                        openedText = openedText,
                        memoText = memoText,
                        expiryType = expiryType,
                        today = today,
                    )
                ) {
                    is LotInputResult.Ok -> onSave(result.value)
                    is LotInputResult.Invalid -> error = result.message
                }
            }) { Text("저장", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

/** 묶음 추가 (명세 4.7): 같은 품목을 더 사 왔을 때. */
@Composable
internal fun AddLotDialog(
    unit: String,
    expiryType: String,
    onDismiss: () -> Unit,
    onAdd: (LotInput) -> Unit,
) {
    val today = remember { todayKst() }
    var quantityText by remember { mutableStateOf("1") }
    var expiryText by remember { mutableStateOf(today.plusDays(7).toString()) }
    var memoText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val hasExpiry = expiryType != ItemLots.EXPIRY_NONE

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Card,
        title = { Text("묶음 추가", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = quantityText,
                    onValueChange = { quantityText = it },
                    label = { Text("수량 (${ItemLots.unitLabel(unit)})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = lotFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasExpiry) {
                    LotDateField(value = expiryText, onValueChange = { expiryText = it }, label = "기한 (YYYY-MM-DD)")
                    QuickDateChips(today) { expiryText = it }
                }
                OutlinedTextField(
                    value = memoText,
                    onValueChange = { memoText = it.take(ItemLots.MAX_MEMO) },
                    label = { Text("메모 (선택, 예: 마트 행사분)") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = lotFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (val result = ItemLots.buildAddLotInput(quantityText, expiryText, memoText, expiryType)) {
                    is LotInputResult.Ok -> onAdd(result.value)
                    is LotInputResult.Invalid -> error = result.message
                }
            }) { Text("추가", fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}
