package com.fridge.manager.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.EditSheetPhotoFiles
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import java.io.File
import com.fridge.manager.ui.screens.RemoteWebpImage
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.main.AiDataNotice
import com.fridge.manager.ui.main.EditSheetPhotoSaving
import com.fridge.manager.ui.main.AddLotEntryPolicy
import com.fridge.manager.ui.main.EditSheetLotHint
import com.fridge.manager.ui.main.LotActionKeys
import com.fridge.manager.ui.main.LotAddRebase
import com.fridge.manager.ui.screens.PastDateSaveConfirmDialog
import com.fridge.manager.ui.main.PastDateChange
import com.fridge.manager.ui.main.ItemEditSaveOutcome
import com.fridge.manager.ui.main.RestoreNotices
import com.fridge.manager.ui.main.SaveKeys
import com.fridge.manager.ui.main.ItemActionKeys
import com.fridge.manager.ui.main.ItemDeleteText
import com.fridge.manager.ui.main.SaveRequestUiState
import com.fridge.manager.ui.screens.AddLotDialog
import com.fridge.manager.ui.screens.ItemLotCallbacks
import androidx.compose.material.icons.outlined.Add
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.time.LocalDate

/**
 * Phase 108: 수정 시트의 새 사진 저장기. Phase 116: 바이트는 캐시 파일([EditSheetPhotoFiles])에 쓰고 저장 상태에는
 * 파일 키(문자열)만 넣는다 — 사진이 저장 상태 한도(약 1MB)를 넘겨 백그라운드 전환 때 앱이 죽지 않게 한다.
 * 복원할 때 파일이 없으면 새 사진은 빠진다.
 */
private fun newPhotosSaver(cacheDir: File): Saver<CompressedItemPhotos?, Any> = Saver(
    save = { photos ->
        if (photos != null && EditSheetPhotoSaving.shouldSave(photos)) {
            EditSheetPhotoFiles.write(cacheDir, photos)
        } else {
            null
        }
    },
    restore = { saved ->
        (saved as? String)?.let { EditSheetPhotoFiles.read(cacheDir, it) }
    },
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ItemEditBottomSheet(
    item: FoodItem,
    categories: List<HouseholdCategory>,
    flatLocations: List<StorageLocationNode>,
    onDismiss: () -> Unit,
    onSave: (UpdateItemRequest, CompressedItemPhotos?) -> Unit,
    // Phase 92: 저장 중이면 버튼을 끄고 진행 표시, 실패하면 입력을 그대로 두고 문구를 보여 준다
    // Phase 140: 진행 중 표시·결과는 뷰모델 저장 추적(`item-update:<id>`)에서 읽는다(회전 뒤에도 유지)
    saveState: SaveRequestUiState = SaveRequestUiState.Empty,
    /** Phase 140: 저장 성공 — 시트를 닫는다. 실패 문구는 시트 안에 보여 준다. */
    onSaved: () -> Unit = onDismiss,
    // Phase 132: 수정 시트에서도 유통기한이 다른 병(묶음)을 추가한다(상세 시트와 같은 창·콜백·저장 추적)
    lotCallbacks: ItemLotCallbacks? = null,
    // Phase 154: `잘못 등록했어요 · 삭제` (확인 창 뒤 호출, null 이면 버튼 숨김). 성공하면 목록에서 빠져 창이 닫힌다
    onDelete: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showDeleteConfirm by rememberSaveable(item.id) { mutableStateOf(false) }
    val isDeleting = saveState.isSaving(ItemActionKeys.item(item.id))
    val availableCategories = remember(categories) { effectiveCategories(categories) }

    // Phase 79: [item] 은 목록에서 id 로 다시 찾은 최신 품목이다. 입력값은 품목 id 기준으로만 기억해
    // 다른 가족의 변경으로 목록이 갱신되어도 작성 중인 값이 초기화되지 않게 하고,
    // 열 때의 값([initialFields])과 비교해 바뀐 필드만 보낸다.
    // Phase 132: 이 시트에서 묶음을 추가하면 수량·기한 기준만 새 값으로 바꾼다([LotAddRebase])
    // Phase 140: 기준값도 회전·복원에 저장한다(다시 만들면 다른 가족이 바꾼 칸을 예전 값으로 되돌림).
    // [LotAddRebase.rebaseInitial] 이 바꾸므로 MutableState 로 둔다
    var initialFields by rememberSaveable(item.id, stateSaver = ItemEditFieldsSaver) {
        mutableStateOf(ItemEditFields.fromItem(item))
    }
    // Phase 140: 저장 추적 — 저장을 눌러 결과를 기다리는 중(회전에 저장), 실패 문구, 진행 중 표시
    val saveKey = SaveKeys.itemUpdate(item.id)
    var awaiting by rememberSaveable(item.id) { mutableStateOf(false) }
    var saveError by rememberSaveable(item.id) { mutableStateOf<String?>(null) }
    val isSaving = saveState.isSaving(saveKey)
    SaveResultEffect(
        saveKey,
        awaiting,
        saveState,
        onLost = {
            awaiting = false
            saveError = RestoreNotices.SAVE_IN_FLIGHT
        },
    ) { error ->
        awaiting = false
        val outcome = ItemEditSaveOutcome.of(error)
        if (outcome.closeSheet) onSaved() else saveError = outcome.errorText
    }
    // Phase 92: 회전·프로세스 종료 뒤에도 작성 중인 값을 유지한다(Phase 108: 새 사진은 작을 때만 바이트 저장)
    var name by rememberSaveable(item.id) { mutableStateOf(item.name) }
    var categoryCode by rememberSaveable(item.id) { mutableStateOf(item.category) }
    var locationId by rememberSaveable(item.id) { mutableLongStateOf(item.locationId) }
    var quantityText by rememberSaveable(item.id) { mutableStateOf(ConsumePresets.formatQuantity(item.quantity)) }
    var unit by rememberSaveable(item.id) { mutableStateOf(item.unit) }
    var expiryType by rememberSaveable(item.id) { mutableStateOf(item.expiryType) }
    var expiryDateText by rememberSaveable(item.id) { mutableStateOf(item.expiryDate.orEmpty()) }
    var memo by rememberSaveable(item.id) { mutableStateOf(item.memo.orEmpty()) }

    // Phase 32: 사진 변경·삭제
    // Phase 108: 새로 고른 사진도 회전에 유지한다. Phase 116: 바이트는 캐시 파일, 저장 상태에는 파일 키만
    val context = LocalContext.current
    val cacheDir = context.cacheDir
    val photosSaver = remember(cacheDir) { newPhotosSaver(cacheDir) }
    var newPhotos by rememberSaveable(item.id, stateSaver = photosSaver) {
        mutableStateOf<CompressedItemPhotos?>(null)
    }
    // Phase 116: 사진을 바꾸거나 지웠을 때, 시트가 저장·취소로 닫혔을 때 그 사진의 캐시 파일을 지운다.
    // 회전·시스템 종료로 활동이 없어지는 중이면 복원에 쓰이므로 남긴다(남은 파일은 앱 시작 때 하루 뒤 정리)
    val activity = remember(context) { context.findActivity() }
    DisposableEffect(newPhotos) {
        val shown = newPhotos
        onDispose {
            if (shown != null &&
                EditSheetPhotoFiles.shouldDeleteOnDispose(
                    activityDestroyed = (activity?.isDestroyed ?: false) ||
                        (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState ==
                        androidx.lifecycle.Lifecycle.State.DESTROYED,
                    finishing = activity?.isFinishing ?: false,
                    changingConfigurations = activity?.isChangingConfigurations ?: false,
                )
            ) {
                EditSheetPhotoFiles.delete(cacheDir, shown)
            }
        }
    }
    var removePhoto by rememberSaveable(item.id) { mutableStateOf(false) }
    val photoPicker = rememberItemPhotoPicker { picked ->
        newPhotos = picked
        removePhoto = false
    }
    val hasExistingPhoto = !item.thumbImageUrl.isNullOrBlank() || !item.detailImageUrl.isNullOrBlank()

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = FreshKitchenColors.SurfaceMuted,
        unfocusedContainerColor = FreshKitchenColors.SurfaceMuted,
        focusedBorderColor = FreshKitchenColors.Primary,
        unfocusedBorderColor = Color.Transparent,
    )

    // Phase 36: 묶음이 2개 이상이면 수량·기한은 상세 화면의 묶음별로 수정한다 (품목 PATCH 기한 변경은 409)
    // Phase 79: 최신 품목의 묶음 수로 판단한다 (열어 둔 사이 묶음이 늘면 수량·기한 칸을 숨김)
    val itemLotLocked = !ItemLots.allowsItemLevelQuantityExpiryEdit(item.lots.size)

    // Phase 132: `유통기한 다른 병 추가` — 상세 시트와 같은 묶음 추가 창(`lot-add:<itemId>`, 성공 때만 닫힘)
    val addLotKey = LotActionKeys.add(item.id)
    val addLotSaving = lotCallbacks?.saveState?.isSaving(addLotKey) == true
    val addLotEntry = AddLotEntryPolicy.state(
        status = item.status,
        lotCount = item.lots.size,
        hasCallbacks = lotCallbacks != null,
        saving = addLotSaving,
    )
    var showAddLot by rememberSaveable(item.id) { mutableStateOf(false) }
    // 추가에 성공한 뒤 새 품목 값이 올 때까지 기다리는 중인지와, 창을 열 때의 품목 모습
    var lotRebasePending by rememberSaveable(item.id) { mutableStateOf(false) }
    var snapLotCount by rememberSaveable(item.id) { mutableIntStateOf(item.lots.size) }
    var snapQuantity by rememberSaveable(item.id) { mutableDoubleStateOf(item.quantity) }
    var snapExpiry by rememberSaveable(item.id) { mutableStateOf(item.expiryDate) }
    var snapUpdatedAt by rememberSaveable(item.id) { mutableStateOf(item.updatedAt) }
    LaunchedEffect(lotRebasePending, item) {
        if (!lotRebasePending) return@LaunchedEffect
        val snapshot = LotAddRebase.Snapshot(snapLotCount, snapQuantity, snapExpiry, snapUpdatedAt)
        if (LotAddRebase.itemRefreshed(snapshot, item)) {
            quantityText = LotAddRebase.quantityText(item)
            expiryDateText = LotAddRebase.expiryText(item)
            initialFields = LotAddRebase.rebaseInitial(initialFields, item)
            lotRebasePending = false
        }
    }
    // 묶음이 2개 이상이거나 방금 추가한 결과를 기다리는 중이면 수량·기한을 보내지 않는다
    val lotLocked = LotAddRebase.lockQuantityExpiry(itemLotLocked, lotRebasePending)
    val quantityState = validateQuantityText(quantityText)
    val parsedQty = quantityState.value
    // Phase 155: `2027.1.15`·`27.1.15`·`20270115` 같은 포장지 표기도 받는다(보낼 때 `YYYY-MM-DD`)
    val validDate = expiryDateText.isBlank() || ExpiryDateText.parse(expiryDateText) != null
    var showExpiryPicker by rememberSaveable(item.id) { mutableStateOf(false) }
    val canSave = name.trim().isNotEmpty() && (lotLocked || (parsedQty != null && validDate))
    // Phase 134: 묶음이 1개 이하라 기한을 바꿀 수 있을 때, 기한을 오늘(KST) 이전으로 바꿨으면 저장 전에 확인
    var pastConfirmDate by rememberSaveable(item.id) { mutableStateOf<String?>(null) }

    fun submit(confirmed: Boolean) {
        if (isSaving) return
        if (!lotLocked && parsedQty == null) return
        if (!confirmed && !lotLocked && PastDateChange.needsConfirm(
                original = initialFields.expiryDate,
                edited = expiryDateText,
                expiryType = expiryType,
                today = LocalDate.now(CalculateDDayUseCase.KST_ZONE),
            )
        ) {
            // 원래부터 지난 날짜였고 바꾸지 않았으면 묻지 않는다
            pastConfirmDate = PastDateChange.display(expiryDateText)
            return
        }
        val request = buildItemUpdateRequest(
            initial = initialFields,
            edited = ItemEditFields(
                name = name,
                category = categoryCode,
                locationId = locationId,
                quantity = parsedQty,
                unit = unit,
                expiryType = expiryType,
                expiryDate = expiryDateText,
                memo = memo,
            ),
            lotLocked = lotLocked,
            // 새 사진은 ViewModel 이 업로드한 뒤 키를 채운다
            clearImages = removePhoto && newPhotos == null,
        )
        if (request.hasNoChanges() && newPhotos == null) {
            onDismiss()
        } else {
            saveError = null
            awaiting = true
            onSave(request, newPhotos)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Sheet,
        dragHandle = { FreshSheetDragHandle() },
    ) {
        // Phase 254: 입력칸만 스크롤하고 오류 문구와 저장 버튼은 아래에 고정한다(긴 창을 끝까지 내리지 않고 저장).
        // `잘못 등록했어요 · 삭제` 는 지금처럼 입력칸들 맨 끝에 둔다
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "품목 정보 수정",
                style = MaterialTheme.typography.titleLarge,
                color = FreshKitchenColors.TextPrimary,
            )

            ItemPhotoEditor(
                itemName = item.name,
                existingThumbUrl = item.thumbImageUrl?.takeIf { !removePhoto },
                newPhotos = newPhotos,
                isCompressing = photoPicker.isCompressing,
                error = photoPicker.error,
                onCamera = photoPicker::launchCamera,
                onGallery = photoPicker::launchGallery,
                onRemove = {
                    newPhotos = null
                    removePhoto = hasExistingPhoto
                    // Phase 88: 압축 중이던 사진이 끝나도 되살아나지 않게 한다
                    photoPicker.discardPending()
                },
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("품목명") },
                singleLine = true,
                shape = FreshKitchenShapes.Control,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!lotLocked) {
                    OutlinedTextField(
                        value = quantityText,
                        onValueChange = { quantityText = it },
                        label = { Text("수량") },
                        // Phase 79: 저장 버튼이 꺼진 이유를 입력칸에 보여 준다
                        isError = quantityState.error != null,
                        supportingText = quantityState.error?.let { message -> { Text(message) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = FreshKitchenShapes.Control,
                        colors = fieldColors,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = unit,
                    onValueChange = { unit = it },
                    label = { Text("단위") },
                    singleLine = true,
                    shape = FreshKitchenShapes.Control,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = "카테고리",
                style = MaterialTheme.typography.labelLarge,
                color = FreshKitchenColors.TextSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                availableCategories.forEach { cat ->
                    val visual = cat.toVisual()
                    val selected = categoryCode.equals(cat.code, ignoreCase = true)
                    FilterChip(
                        selected = selected,
                        onClick = { categoryCode = cat.code },
                        label = { Text(cat.name) },
                        leadingIcon = {
                            Icon(
                                imageVector = visual.icon,
                                contentDescription = null,
                                tint = visual.accent,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        shape = FreshKitchenShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = visual.softBg,
                            // Phase 130: 옅은 같은 색 배경 위 강조색 글자는 대비가 낮아 글자는 기본·보조 글자색, 강조색은 아이콘·배경에만
                            labelColor = FreshKitchenColors.TextSecondary,
                            selectedLabelColor = FreshKitchenColors.TextPrimary,
                            selectedLeadingIconColor = visual.accent,
                        ),
                    )
                }
            }

            Text(
                text = "보관 장소",
                style = MaterialTheme.typography.labelLarge,
                color = FreshKitchenColors.TextSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                flatLocations.forEach { loc ->
                    FilterChip(
                        selected = locationId == loc.id,
                        onClick = { locationId = loc.id },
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

            Text(
                text = "기한 유형",
                style = MaterialTheme.typography.labelLarge,
                color = FreshKitchenColors.TextSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "USE_BY" to "소비기한",
                    "BEST_BEFORE" to "유통기한",
                    "NONE" to "기한 없음",
                ).forEach { (code, label) ->
                    FilterChip(
                        selected = expiryType == code,
                        onClick = {
                            expiryType = code
                            if (code == "NONE") expiryDateText = ""
                        },
                        label = { Text(label) },
                        shape = FreshKitchenShapes.Pill,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                            selectedLabelColor = FreshKitchenColors.Primary,
                        ),
                    )
                }
            }

            if (lotLocked) {
                // Phase 132: 병마다 수량·기한은 묶음별로 관리한다는 안내와 지금 합계·대표 기한(새로 받은 값)
                Text(
                    text = EditSheetLotHint.summary(item),
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextPrimary,
                )
                Text(
                    text = EditSheetLotHint.locked(item.lots.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            } else if (expiryType != "NONE") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = expiryDateText,
                        onValueChange = { expiryDateText = it },
                        label = { Text("기한 날짜 (YYYY-MM-DD)") },
                        placeholder = { Text("예: 2026-12-31 · 2026.12.31") },
                        isError = !validDate,
                        // Phase 157: `15.01.27` 처럼 두 자리 연도가 1년 넘게 지난 날짜가 되면 네 자리 연도를 안내
                        supportingText = if (ExpiryDateText.isTwoDigitYearTooOld(expiryDateText)) {
                            { Text(ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE) }
                        } else {
                            null
                        },
                        trailingIcon = {
                            CalendarPickerButton(
                                onClick = { showExpiryPicker = true },
                                tint = FreshKitchenColors.TextMuted,
                            )
                        },
                        singleLine = true,
                        shape = FreshKitchenShapes.Control,
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .normalizeDateOnBlur(expiryDateText) { expiryDateText = it },
                    )
                    if (expiryDateText.isNotBlank()) {
                        TextButton(onClick = { expiryDateText = "" }) {
                            Text("지우기")
                        }
                    }
                }
                if (showExpiryPicker) {
                    ExpiryDatePickerDialog(
                        initialValue = expiryDateText,
                        onConfirm = { expiryDateText = it },
                        onDismiss = { showExpiryPicker = false },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Phase 269: `+3일` → `3일 뒤`(오늘 + N일, 동작은 그대로)
                    listOf(3 to "3일 뒤", 7 to "1주 뒤", 14 to "2주 뒤", 30 to "1개월 뒤").forEach { (days, label) ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                expiryDateText = LocalDate.now(CalculateDDayUseCase.KST_ZONE).plusDays(days.toLong()).toString()
                            },
                            label = { Text(label) },
                            shape = FreshKitchenShapes.Pill,
                        )
                    }
                }
            }

            if (addLotEntry.visible) {
                OutlinedButton(
                    onClick = {
                        snapLotCount = item.lots.size
                        snapQuantity = item.quantity
                        snapExpiry = item.expiryDate
                        snapUpdatedAt = item.updatedAt
                        showAddLot = true
                    },
                    enabled = addLotEntry.enabled,
                    shape = FreshKitchenShapes.Control,
                    border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = AddLotEntryPolicy.CONTENT_DESCRIPTION },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        tint = if (addLotEntry.enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (addLotSaving) "추가하는 중…" else AddLotEntryPolicy.LABEL,
                        color = if (addLotEntry.enabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                    )
                }
                addLotEntry.hint?.let { hint ->
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }

            OutlinedTextField(
                value = memo,
                onValueChange = { memo = it },
                label = { Text("메모 (선택)") },
                // Phase 259: 메모가 AI 메뉴 추천에 함께 전달된다는 것을 알린다
                supportingText = { Text(AiDataNotice.MEMO_HELPER) },
                singleLine = false,
                maxLines = 3,
                shape = FreshKitchenShapes.Control,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )

            if (onDelete != null) {
                TextButton(
                    onClick = { showDeleteConfirm = true },
                    enabled = !isSaving && !isDeleting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = if (isDeleting) "지우는 중…" else ItemDeleteText.BUTTON,
                        color = if (isSaving || isDeleting) FreshKitchenColors.TextMuted else FreshKitchenColors.ExpiredText,
                    )
                }
            }
        }

            Spacer(Modifier.height(12.dp))

            val shownError = saveError
            if (shownError != null && !isSaving) {
                Text(
                    text = shownError,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.ExpiredText,
                    // Phase 254: 고정 구역이 한없이 커지지 않게 세 줄까지만
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }

            Button(
                onClick = { submit(confirmed = false) },
                enabled = canSave && !photoPicker.isCompressing && !isSaving,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Color.White,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("저장하는 중...")
                } else {
                    Text("수정 내용 저장")
                }
            }
        }
    }

    if (showDeleteConfirm && onDelete != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text(ItemDeleteText.CONFIRM_TITLE, style = MaterialTheme.typography.titleMedium) },
            text = { Text(ItemDeleteText.CONFIRM_BODY, color = FreshKitchenColors.TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDelete()
                }) { Text(ItemDeleteText.CONFIRM_ACTION, color = FreshKitchenColors.ExpiredText) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text(ItemDeleteText.CANCEL) }
            },
        )
    }

    pastConfirmDate?.let { date ->
        PastDateSaveConfirmDialog(
            date = date,
            proceedEnabled = canSave && !photoPicker.isCompressing && !isSaving,
            onFix = { pastConfirmDate = null },
            onProceed = {
                pastConfirmDate = null
                submit(confirmed = true)
            },
        )
    }

    // Phase 132: 보관 중이 아니게 되면(다른 구성원이 처리) 창을 닫는다
    if (showAddLot && lotCallbacks != null && addLotEntry.visible) {
        AddLotDialog(
            unit = item.unit,
            expiryType = item.expiryType,
            saveKey = addLotKey,
            saveState = lotCallbacks.saveState,
            onDismiss = { showAddLot = false },
            onAdd = { input -> lotCallbacks.onAddLot(item.id, input) },
            onAdded = {
                showAddLot = false
                lotRebasePending = true
            },
        )
    }
}

/** Phase 32: 수정 시트 상단 사진 영역 — 현재/새 사진 미리보기, 촬영·앨범 교체, 삭제. */
@Composable
private fun ItemPhotoEditor(
    itemName: String,
    existingThumbUrl: String?,
    newPhotos: CompressedItemPhotos?,
    isCompressing: Boolean,
    error: String?,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onRemove: () -> Unit,
) {
    val hasPhoto = newPhotos != null || !existingThumbUrl.isNullOrBlank()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "사진",
            style = MaterialTheme.typography.labelLarge,
            color = FreshKitchenColors.TextSecondary,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(FreshKitchenColors.SurfaceMuted),
                contentAlignment = Alignment.Center,
            ) {
                val newThumb = remember(newPhotos) {
                    newPhotos?.let {
                        BitmapFactory.decodeByteArray(it.thumbBytes, 0, it.thumbBytes.size)?.asImageBitmap()
                    }
                }
                when {
                    newThumb != null -> Image(
                        bitmap = newThumb,
                        contentDescription = "새 사진 미리보기",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    !existingThumbUrl.isNullOrBlank() -> RemoteWebpImage(
                        imageUrl = existingThumbUrl,
                        contentDescription = itemName,
                        targetWidthPx = with(LocalDensity.current) { 72.dp.roundToPx() },
                        targetHeightPx = with(LocalDensity.current) { 72.dp.roundToPx() },
                        modifier = Modifier.fillMaxSize(),
                        fallback = { PhotoPlaceholderIcon() },
                    )
                    else -> PhotoPlaceholderIcon()
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PhotoActionButton(
                        label = if (hasPhoto) "다시 촬영" else "카메라",
                        icon = Icons.Rounded.CameraAlt,
                        onClick = onCamera,
                        modifier = Modifier.weight(1f),
                    )
                    PhotoActionButton(
                        label = "앨범",
                        icon = Icons.Rounded.PhotoLibrary,
                        onClick = onGallery,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (hasPhoto) {
                    TextButton(onClick = onRemove) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            tint = FreshKitchenColors.ExpiredText,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "사진 삭제",
                            style = MaterialTheme.typography.labelMedium,
                            color = FreshKitchenColors.ExpiredText,
                        )
                    }
                }
            }
        }
        when {
            isCompressing -> Text(
                text = "사진을 최적화(WebP 압축)하는 중...",
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.Primary,
            )
            error != null -> Text(
                text = error,
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.ExpiredText,
            )
            newPhotos != null -> Text(
                text = "저장하면 새 사진으로 바뀌어요.",
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextMuted,
            )
        }
    }
}

@Composable
private fun PhotoPlaceholderIcon() {
    Icon(
        imageVector = Icons.Outlined.Image,
        contentDescription = null,
        tint = FreshKitchenColors.TextMuted,
        modifier = Modifier.size(26.dp),
    )
}

@Composable
private fun PhotoActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        shape = FreshKitchenShapes.Control,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = modifier,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = FreshKitchenColors.Primary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = FreshKitchenColors.TextPrimary,
        )
    }
}
