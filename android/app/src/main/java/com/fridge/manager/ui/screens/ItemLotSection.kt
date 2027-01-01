package com.fridge.manager.ui.screens

import com.fridge.manager.ui.main.ExpiryQuickChips
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.selection.selectable
import com.fridge.manager.ui.main.InputFieldLabels
import androidx.compose.ui.semantics.stateDescription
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
import com.fridge.manager.ui.components.SaveResultEffect
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import com.fridge.manager.ui.components.CalendarPickerButton
import com.fridge.manager.ui.components.ExpiryDatePickerDialog
import com.fridge.manager.ui.components.normalizeDateOnBlur
import com.fridge.manager.ui.main.QuantityDirectInput
import com.fridge.manager.ui.main.LotActionKeys
import com.fridge.manager.ui.main.AddLotEntryPolicy
import com.fridge.manager.ui.main.LotRowA11y
import com.fridge.manager.ui.main.LargeFontRowLayout
import androidx.compose.ui.platform.LocalDensity
import com.fridge.manager.ui.main.LotTargetLookup
import com.fridge.manager.ui.main.PastDateChange
import com.fridge.manager.ui.main.SavePastDateConfirm
import com.fridge.manager.ui.main.SaveRequestUiState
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
    // Phase 117: 묶음별 진행 중 표시(`LotActionKeys.lot`)와 창 저장 상태(`LotActionKeys.open` 등, Phase 116 방식)
    val busyLots: Set<String> = emptySet(),
    val saveState: SaveRequestUiState = SaveRequestUiState.Empty,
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

    // Phase 117: 회전에도 남도록 저장하고, 창 대상은 묶음 id로 저장해 지금 목록에서 다시 찾는다
    var expanded by rememberSaveable(item.id) { mutableStateOf(lots.size >= 2) }
    var selectedLotId by rememberSaveable(item.id) { mutableStateOf<Long?>(null) }
    var openTargetId by rememberSaveable(item.id) { mutableStateOf<Long?>(null) }
    var editTargetId by rememberSaveable(item.id) { mutableStateOf<Long?>(null) }
    var discardTargetId by rememberSaveable(item.id) { mutableStateOf<Long?>(null) }
    var showAddDialog by rememberSaveable(item.id) { mutableStateOf(false) }
    val openTarget = LotTargetLookup.find(lots, openTargetId)
    val editTarget = LotTargetLookup.find(lots, editTargetId)
    val discardTarget = LotTargetLookup.find(lots, discardTargetId)
    // 그사이 사라진 묶음(다른 구성원이 처리·폐기)의 창은 닫는다
    LaunchedEffect(openTargetId, editTargetId, discardTargetId, selectedLotId, lots) {
        if (openTargetId != null && openTarget == null) openTargetId = null
        if (editTargetId != null && editTarget == null) editTargetId = null
        if (discardTargetId != null && discardTarget == null) discardTargetId = null
        if (selectedLotId != null && LotTargetLookup.find(lots, selectedLotId) == null) selectedLotId = null
    }
    val isBusy: (ItemLot) -> Boolean = { lot -> LotActionKeys.lot(item.id, lot.id) in callbacks.busyLots }
    val unit = ItemLots.unitLabel(item.unit)

    // 묶음이 2개 이상이면(묶음 추가·개봉 분할 후 포함) 항상 펼쳐 보여준다
    val showLots = expanded || lots.size >= 2
    // Phase 132: 보관 중 품목만, 서버 상한(50개)이면 끄고 안내. 진행 중에는 창의 `추가 중…`이 막는다
    val addEntry = AddLotEntryPolicy.state(status = item.status, lotCount = lots.size)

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
                val busy = isBusy(lot)
                LotRow(
                    lot = lot,
                    unit = unit,
                    selected = selected,
                    busy = busy,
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
                        // Phase 117: 이 묶음 동작이 진행 중이면 `남은 양 기록`·개봉·수정·폐기를 막는다
                        actionInFlight = busy,
                        lotActions = {
                            if (!lot.isOpened) {
                                LotTextAction("개봉", FreshKitchenColors.TextSecondary, enabled = !busy) {
                                    openTargetId = lot.id
                                }
                            }
                            LotTextAction("수정", FreshKitchenColors.TextSecondary, enabled = !busy) {
                                editTargetId = lot.id
                            }
                            LotTextAction("폐기", FreshKitchenColors.ExpiredText, enabled = !busy) {
                                discardTargetId = lot.id
                            }
                        },
                    )
                }
            }

            if (addEntry.visible) {
                OutlinedButton(
                    onClick = { showAddDialog = true },
                    enabled = addEntry.enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = AddLotEntryPolicy.CONTENT_DESCRIPTION },
                    shape = FreshKitchenShapes.Control,
                    border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        tint = if (addEntry.enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        AddLotEntryPolicy.LABEL,
                        fontWeight = FontWeight.Bold,
                        color = if (addEntry.enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                    )
                }
            }
        } else if (addEntry.visible) {
            // Phase 132: 묶음이 1개여서 접혀 있어도 펼치지 않고 바로 `유통기한 다른 병 추가`를 누를 수 있게 한다
            TextButton(
                onClick = { showAddDialog = true },
                enabled = addEntry.enabled,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = AddLotEntryPolicy.CONTENT_DESCRIPTION },
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                    tint = if (addEntry.enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    AddLotEntryPolicy.LABEL,
                    fontWeight = FontWeight.SemiBold,
                    color = if (addEntry.enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                )
            }
        }
        addEntry.hint?.let { hint ->
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
            )
        }
    }

    // Phase 117: 창은 성공했을 때만 닫고 실패 문구는 창 안에(저장 이름별 결과, 회전 뒤에도 같음)
    openTarget?.let { lot ->
        OpenLotDialog(
            lot = lot,
            unit = item.unit,
            expiryType = item.expiryType,
            saveKey = LotActionKeys.open(lot.id),
            saveState = callbacks.saveState,
            lotBusy = isBusy(lot),
            onDismiss = { openTargetId = null },
            onConfirm = { input -> callbacks.onOpenLot(item.id, lot.id, input) },
        )
    }
    editTarget?.let { lot ->
        LotEditDialog(
            lot = lot,
            unit = item.unit,
            expiryType = item.expiryType,
            saveKey = LotActionKeys.edit(lot.id),
            saveState = callbacks.saveState,
            lotBusy = isBusy(lot),
            onDismiss = { editTargetId = null },
            onSave = { input -> callbacks.onUpdateLot(item.id, lot.id, input) },
        )
    }
    discardTarget?.let { lot ->
        LotDiscardDialog(
            lot = lot,
            unit = unit,
            isLast = lots.size == 1,
            saveKey = LotActionKeys.discard(lot.id),
            saveState = callbacks.saveState,
            lotBusy = isBusy(lot),
            onDismiss = { discardTargetId = null },
            onDiscard = { callbacks.onDiscardLot(item.id, lot.id) },
            onDiscarded = {
                if (selectedLotId == lot.id) selectedLotId = null
                discardTargetId = null
            },
        )
    }
    if (showAddDialog) {
        AddLotDialog(
            unit = item.unit,
            expiryType = item.expiryType,
            saveKey = LotActionKeys.add(item.id),
            saveState = callbacks.saveState,
            onDismiss = { showAddDialog = false },
            onAdd = { input -> callbacks.onAddLot(item.id, input) },
        )
    }
}

/** Phase 117: 묶음 폐기 확인 창. 성공했을 때만 닫고([onDiscarded]) 실패 문구는 창 안에 보여 준다. */
@Composable
private fun LotDiscardDialog(
    lot: ItemLot,
    unit: String,
    isLast: Boolean,
    saveKey: String,
    saveState: SaveRequestUiState,
    lotBusy: Boolean,
    onDismiss: () -> Unit,
    onDiscard: () -> Unit,
    onDiscarded: () -> Unit,
) {
    var awaiting by rememberSaveable(saveKey) { mutableStateOf(false) }
    var error by rememberSaveable(saveKey) { mutableStateOf<String?>(null) }
    SaveResultEffect(saveKey, awaiting, saveState) { err ->
        awaiting = false
        if (err == null) onDiscarded() else error = err
    }
    val saving = saveState.isSaving(saveKey)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("이 묶음을 폐기할까요?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    buildString {
                        append("${ConsumePresets.formatQuantity(lot.quantity)}$unit")
                        ItemLots.shortDate(lot.expiryDate)?.let { append(" · ~$it") }
                        append(" 묶음을 폐기할까요?")
                        if (isLast) append("\n마지막 묶음이라 품목도 함께 폐기돼요.")
                    },
                )
                LotDialogError(error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    error = null
                    awaiting = true
                    onDiscard()
                },
                enabled = !saving && !lotBusy,
            ) { Text(if (saving) "폐기 중…" else "폐기", color = FreshKitchenColors.ExpiredText) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

/** Phase 117: 창 안 실패 문구(읽기 화면이 바로 읽도록 `liveRegion`). */
@Composable
private fun LotDialogError(error: String?) {
    error?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun LotRow(
    lot: ItemLot,
    unit: String,
    selected: Boolean,
    busy: Boolean,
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
            // Phase 117: 행과 메모를 한 버튼으로 묶어 역할·동작 이름·펼침 상태를 알린다
            val rowState = LotRowA11y.stateDescription(selected, busy)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { stateDescription = rowState }
                    .clickable(
                        role = Role.Button,
                        onClickLabel = LotRowA11y.clickLabel(selected),
                        onClick = onClick,
                    ),
            ) {
                // Phase 158: 큰 글씨(1.3배~)에서는 유통기한을 수량 아래 줄로 내려 잘리지 않게 한다
                val stackedRow = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
                val expiryText: @Composable () -> Unit = {
                    Text(
                        text = ItemLots.expiryLabel(lot.expiryDate, lot.dDay),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = lotExpiryColor(lot.expiryState),
                        maxLines = if (stackedRow) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${ConsumePresets.formatQuantity(lot.quantity)}$unit",
                            style = MaterialTheme.typography.titleMedium,
                            color = FreshKitchenColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        ItemLots.openedLabel(lot.openedAt)?.let { LotOpenedChip(it) }
                        if (!stackedRow) {
                            Spacer(Modifier.weight(1f))
                            expiryText()
                        }
                    }
                    if (stackedRow) expiryText()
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
private fun LotTextAction(label: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        modifier = Modifier.widthIn(min = 40.dp),
    ) {
        Text(
            label,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) color else FreshKitchenColors.TextMuted,
        )
    }
}

/**
 * 수량 스테퍼 (개봉 다이얼로그·등록 탭 묶음 행 공용).
 * Phase 155: [onValueSet] 을 주면 숫자를 눌러 소수 키보드로 직접 입력한다(검증은 수정 시트와 같음).
 * 올바른 값이면 완료·포커스가 빠질 때 반영하고, 틀린 값이면 오류를 보이다가 포커스가 빠지면 원래 값으로 둔다.
 */
@Composable
internal fun LotQuantityStepper(
    value: Double,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = FreshKitchenColors.SurfaceMuted,
    unit: String? = null,
    onValueSet: ((Double) -> Unit)? = null,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var editText by rememberSaveable { mutableStateOf("") }
    val editState = QuantityDirectInput.validate(editText)
    val focusRequester = remember { FocusRequester() }
    var fieldHadFocus by remember { mutableStateOf(false) }
    fun commit() {
        editState.value?.let { onValueSet?.invoke(it) }
        editing = false
    }
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = FreshKitchenShapes.Control, color = background) {
            // Phase 222: 큰 글씨(줄을 나눠 쌓는 배치)에서는 버튼 누름 영역을 48dp로 넓힌다
            val stepButtonSize =
                if (LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)) 48.dp else 40.dp
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDecrease, modifier = Modifier.size(stepButtonSize)) {
                    Icon(Icons.Outlined.Remove, contentDescription = "수량 줄이기", modifier = Modifier.size(18.dp))
                }
                if (editing && onValueSet != null) {
                    BasicTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(
                            color = if (editState.error == null) {
                                FreshKitchenColors.TextPrimary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            textAlign = TextAlign.Center,
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { commit() }),
                        cursorBrush = SolidColor(FreshKitchenColors.Primary),
                        modifier = Modifier
                            .widthIn(min = 56.dp, max = 88.dp)
                            .focusRequester(focusRequester)
                            .onFocusChanged { state ->
                                // 처음 그려질 때(아직 포커스 전)의 알림은 무시한다
                                if (state.isFocused) {
                                    fieldHadFocus = true
                                } else if (fieldHadFocus && editing) {
                                    fieldHadFocus = false
                                    commit()
                                }
                            }
                            .semantics { contentDescription = QuantityDirectInput.FIELD_DESCRIPTION },
                    )
                    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
                } else {
                    Text(
                        text = ConsumePresets.formatQuantity(value),
                        style = MaterialTheme.typography.titleMedium,
                        color = FreshKitchenColors.TextPrimary,
                        modifier = Modifier
                            .widthIn(min = 28.dp)
                            .then(
                                if (onValueSet != null) {
                                    Modifier
                                        .clickable(
                                            onClickLabel = QuantityDirectInput.EDIT_DESCRIPTION_PREFIX,
                                            role = Role.Button,
                                        ) {
                                            editText = QuantityDirectInput.initialText(value)
                                            editing = true
                                        }
                                        .semantics {
                                            contentDescription = QuantityDirectInput.editDescription(value, unit)
                                        }
                                        .padding(vertical = 8.dp)
                                } else {
                                    Modifier
                                },
                            ),
                        textAlign = TextAlign.Center,
                    )
                }
                IconButton(onClick = onIncrease, modifier = Modifier.size(stepButtonSize)) {
                    Icon(Icons.Outlined.Add, contentDescription = "수량 늘리기", modifier = Modifier.size(18.dp))
                }
            }
        }
        if (editing && editState.error != null) {
            Text(
                text = editState.error,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .widthIn(max = 160.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** Phase 155: 단위가 `g`·`ml`(100·500·1000)·`kg`·`L`(0.5·1·2)일 때 수량 빠른 칩. 다른 단위면 아무것도 그리지 않는다. */
@Composable
internal fun QuantityQuickChips(unit: String, selected: Double, onPick: (Double) -> Unit) {
    val chips = QuantityDirectInput.chips(unit)
    if (chips.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { amount ->
            FilterChip(
                selected = kotlin.math.abs(selected - amount) < 0.000_001,
                onClick = { onPick(amount) },
                label = { Text(QuantityDirectInput.chipLabel(amount, unit)) },
                shape = FreshKitchenShapes.Pill,
                modifier = Modifier.semantics {
                    contentDescription = QuantityDirectInput.chipDescription(amount, unit)
                },
            )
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
    saveKey: String,
    saveState: SaveRequestUiState,
    lotBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (OpenLotInput) -> Unit,
) {
    val today = remember { todayKst() }
    // Phase 117: 입력·실패 문구·결과 기다림을 회전에도 남긴다
    var quantity by rememberSaveable(lot.id) { mutableDoubleStateOf(ItemLots.defaultOpenQuantity(lot.quantity)) }
    var mode by rememberSaveable(lot.id) { mutableStateOf(OpenExpiryMode.KEEP) }
    var daysText by rememberSaveable(lot.id) { mutableStateOf("3") }
    var dateText by rememberSaveable(lot.id) { mutableStateOf(lot.expiryDate.orEmpty()) }
    var error by rememberSaveable(lot.id) { mutableStateOf<String?>(null) }
    var awaiting by rememberSaveable(lot.id) { mutableStateOf(false) }
    SaveResultEffect(saveKey, awaiting, saveState) { err ->
        awaiting = false
        if (err == null) onDismiss() else error = err
    }
    val saving = saveState.isSaving(saveKey)
    val hasExpiry = expiryType != ItemLots.EXPIRY_NONE
    // Phase 139: 성공 없이 닫으면 이 창의 중복 방지 키를 버린다(다시 열어 같은 내용을 만들면 새 요청)
    val closeWithoutSave: () -> Unit = {
        saveState.dropSubmission(saveKey)
        onDismiss()
    }

    val choice: OpenExpiryChoice = when (mode) {
        OpenExpiryMode.KEEP -> OpenExpiryChoice.KeepOriginal
        OpenExpiryMode.DAYS -> OpenExpiryChoice.DaysFromToday(daysText.trim().toIntOrNull() ?: -1)
        OpenExpiryMode.DATE -> OpenExpiryChoice.Date(dateText)
    }
    val daysPreview = daysText.trim().toIntOrNull()
        ?.takeIf { it in 0..ItemLots.MAX_OPEN_DAYS }
        ?.let { ItemLots.shortDate(today.plusDays(it.toLong()).toString()) }

    AlertDialog(
        onDismissRequest = closeWithoutSave,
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
                                    // Phase 130: 입력란 이름
                                    modifier = Modifier
                                        .width(32.dp)
                                        .semantics { contentDescription = InputFieldLabels.OPEN_DAYS },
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
                LotDialogError(error)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = closeWithoutSave,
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
                            is LotInputResult.Ok -> {
                                error = null
                                awaiting = true
                                onConfirm(result.value)
                            }
                            is LotInputResult.Invalid -> error = result.message
                        }
                    },
                    enabled = !saving && !lotBusy,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(containerColor = FreshKitchenColors.Primary),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                    modifier = Modifier.weight(1f),
                ) { Text(if (saving) "개봉 중…" else "개봉", fontWeight = FontWeight.Bold) }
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
            // Phase 130: 행 전체가 라디오 버튼 역할(선택 상태 읽힘), 안쪽 라디오는 눌림 없음
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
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
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                RadioButton(
                    selected = selected,
                    onClick = null,
                    colors = RadioButtonDefaults.colors(selectedColor = FreshKitchenColors.Primary),
                )
            }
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
    // Phase 155: 달력 버튼으로 고르거나, `2027.1.15` 같은 포장지 표기를 그대로 쳐도 된다
    var showPicker by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text("예: 2026-12-31 · 2026.12.31") },
        isError = !valid,
        // Phase 117: 형식은 맞지만 1900~9999 밖이면 범위를 안내한다
        supportingText = if (!valid) {
            { Text(ItemLots.dateErrorMessage(value, "YYYY-MM-DD 형식으로 입력해 주세요.")) }
        } else {
            null
        },
        trailingIcon = {
            CalendarPickerButton(onClick = { showPicker = true }, tint = FreshKitchenColors.TextMuted)
        },
        singleLine = true,
        shape = FreshKitchenShapes.Control,
        colors = lotFieldColors(),
        modifier = modifier
            .fillMaxWidth()
            .normalizeDateOnBlur(value, onValueChange),
    )
    if (showPicker) {
        ExpiryDatePickerDialog(
            initialValue = value,
            onConfirm = onValueChange,
            onDismiss = { showPicker = false },
        )
    }
}

/** `+3일` 같은 빠른 날짜 칩. */
@Composable
private fun QuickDateChips(today: LocalDate, onPick: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ExpiryQuickChips.OPTIONS.forEach { (days, label) ->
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
    saveKey: String,
    saveState: SaveRequestUiState,
    lotBusy: Boolean,
    onDismiss: () -> Unit,
    onSave: (LotUpdateInput) -> Unit,
) {
    val today = remember { todayKst() }
    // Phase 117: 입력·실패 문구·결과 기다림을 회전에도 남긴다
    var quantityText by rememberSaveable(lot.id) { mutableStateOf(ConsumePresets.formatQuantity(lot.quantity)) }
    var expiryText by rememberSaveable(lot.id) { mutableStateOf(lot.expiryDate.orEmpty()) }
    var openedText by rememberSaveable(lot.id) { mutableStateOf(lot.openedAt.orEmpty()) }
    var memoText by rememberSaveable(lot.id) { mutableStateOf(lot.memo.orEmpty()) }
    var error by rememberSaveable(lot.id) { mutableStateOf<String?>(null) }
    var awaiting by rememberSaveable(lot.id) { mutableStateOf(false) }
    // Phase 134: 기한을 오늘(KST) 이전으로 바꿨으면 저장 전에 확인한다(확인 중인 날짜)
    var pastConfirmDate by rememberSaveable(lot.id) { mutableStateOf<String?>(null) }
    // Phase 185: 창을 열 때의 값. 열어 둔 사이 다른 가족이 바꾼 값(목록이 새로 받아짐)을 `내가 고친 것`으로 보고
    // 되돌려 보내지 않도록, 손댄 필드는 이 값과 비교해 정한다.
    val openedQuantity by rememberSaveable(lot.id) { mutableDoubleStateOf(lot.quantity) }
    val openedExpiry by rememberSaveable(lot.id) { mutableStateOf(lot.expiryDate) }
    val openedOpenedAt by rememberSaveable(lot.id) { mutableStateOf(lot.openedAt) }
    val openedMemo by rememberSaveable(lot.id) { mutableStateOf(lot.memo) }
    val baseline = lot.copy(
        quantity = openedQuantity,
        expiryDate = openedExpiry,
        openedAt = openedOpenedAt,
        memo = openedMemo,
    )
    SaveResultEffect(saveKey, awaiting, saveState) { err ->
        awaiting = false
        if (err == null) onDismiss() else error = err
    }
    val saving = saveState.isSaving(saveKey)
    val hasExpiry = expiryType != ItemLots.EXPIRY_NONE

    fun submit(confirmed: Boolean) {
        when (
            val result = ItemLots.buildLotUpdate(
                original = baseline,
                quantityText = quantityText,
                expiryText = expiryText,
                openedText = openedText,
                memoText = memoText,
                expiryType = expiryType,
                today = today,
            )
        ) {
            is LotInputResult.Ok -> {
                val input = result.value
                val edited = input.expiryDate
                if (input.isEmpty) {
                    // 바뀐 것이 없으면 보내지 않고 닫는다
                    onDismiss()
                } else if (!confirmed && edited != null &&
                    PastDateChange.needsConfirm(baseline.expiryDate, edited, expiryType, today)
                ) {
                    // 원래부터 지난 날짜였고 바꾸지 않았으면(edited == null) 묻지 않는다
                    pastConfirmDate = PastDateChange.display(edited)
                } else {
                    error = null
                    awaiting = true
                    onSave(input)
                }
            }
            is LotInputResult.Invalid -> error = result.message
        }
    }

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
                LotDialogError(error)
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && !lotBusy, onClick = { submit(confirmed = false) }) {
                Text(if (saving) "저장 중…" else "저장", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )

    pastConfirmDate?.let { date ->
        PastDateSaveConfirmDialog(
            date = date,
            proceedEnabled = !saving && !lotBusy,
            onFix = { pastConfirmDate = null },
            onProceed = {
                pastConfirmDate = null
                submit(confirmed = true)
            },
        )
    }
}

/**
 * Phase 134: 묶음 창·품목 수정 시트에서 기한을 오늘(KST) 이전으로 정했을 때 저장 전 확인 창.
 * `날짜 고치기`는 창만 닫아 입력으로 돌아가고, `그대로 저장`은 원래 저장 경로를 부른다.
 */
@Composable
internal fun PastDateSaveConfirmDialog(
    date: String,
    proceedEnabled: Boolean,
    onFix: () -> Unit,
    onProceed: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onFix,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Card,
        title = { Text(SavePastDateConfirm.TITLE, style = MaterialTheme.typography.titleLarge) },
        text = { Text(SavePastDateConfirm.message(date)) },
        confirmButton = {
            TextButton(enabled = proceedEnabled, onClick = onProceed) {
                Text(SavePastDateConfirm.PROCEED_LABEL, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = onFix) { Text(SavePastDateConfirm.FIX_LABEL) } },
    )
}

/**
 * 묶음 추가 (명세 4.7): 같은 품목을 더 사 왔을 때.
 * Phase 132: 제목·버튼은 `유통기한 다른 병 추가`. 상세 시트의 묶음 영역과 품목 수정 시트가 함께 쓴다.
 * 성공하면 [onAdded](기본은 [onDismiss])를 부른다.
 */
@Composable
internal fun AddLotDialog(
    unit: String,
    expiryType: String,
    saveKey: String,
    saveState: SaveRequestUiState,
    onDismiss: () -> Unit,
    onAdd: (LotInput) -> Unit,
    onAdded: () -> Unit = onDismiss,
) {
    val today = remember { todayKst() }
    // Phase 117: 입력·실패 문구·결과 기다림을 회전에도 남긴다
    var quantityText by rememberSaveable { mutableStateOf("1") }
    var expiryText by rememberSaveable { mutableStateOf(today.plusDays(7).toString()) }
    var memoText by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var awaiting by rememberSaveable { mutableStateOf(false) }
    // Phase 134: 기한이 오늘(KST) 이전이면 추가 전에 확인한다(확인 중인 날짜)
    var pastConfirmDate by rememberSaveable { mutableStateOf<String?>(null) }
    SaveResultEffect(saveKey, awaiting, saveState) { err ->
        awaiting = false
        if (err == null) onAdded() else error = err
    }
    val saving = saveState.isSaving(saveKey)
    val hasExpiry = expiryType != ItemLots.EXPIRY_NONE
    // Phase 139: 성공 없이 닫으면 이 창의 중복 방지 키를 버린다(다시 열어 같은 내용을 만들면 새 요청)
    val closeWithoutSave: () -> Unit = {
        saveState.dropSubmission(saveKey)
        onDismiss()
    }

    fun submit(confirmed: Boolean) {
        when (val result = ItemLots.buildAddLotInput(quantityText, expiryText, memoText, expiryType)) {
            is LotInputResult.Ok -> {
                val edited = result.value.expiryDate
                if (!confirmed && edited != null &&
                    PastDateChange.needsConfirm(null, edited, expiryType, today)
                ) {
                    pastConfirmDate = PastDateChange.display(edited)
                } else {
                    error = null
                    awaiting = true
                    onAdd(result.value)
                }
            }
            is LotInputResult.Invalid -> error = result.message
        }
    }

    AlertDialog(
        onDismissRequest = closeWithoutSave,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Card,
        title = { Text(AddLotEntryPolicy.LABEL, style = MaterialTheme.typography.titleLarge) },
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
                LotDialogError(error)
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = { submit(confirmed = false) }) {
                Text(if (saving) "추가 중…" else "추가", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = closeWithoutSave) { Text("취소") } },
    )

    pastConfirmDate?.let { date ->
        PastDateSaveConfirmDialog(
            date = date,
            proceedEnabled = !saving,
            onFix = { pastConfirmDate = null },
            onProceed = {
                pastConfirmDate = null
                submit(confirmed = true)
            },
        )
    }
}
