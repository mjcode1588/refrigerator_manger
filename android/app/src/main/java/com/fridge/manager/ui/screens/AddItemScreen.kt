package com.fridge.manager.ui.screens

import androidx.compose.runtime.mutableIntStateOf
import com.fridge.manager.ui.main.AfterRegisterNavigation
import com.fridge.manager.ui.main.AiDataNotice
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.LocalDrink
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SetMeal
import androidx.compose.material.icons.outlined.SoupKitchen
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TakeoutDining
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Kitchen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.withFrameNanos
import com.fridge.manager.ui.main.KeepAddingFocus
import com.fridge.manager.ui.main.KeepAddingEntry
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.fridge.manager.core.media.CameraTempFiles
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.network.CreateItemRequest
import com.fridge.manager.domain.item.CreateLotsPlan
import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.ui.main.CreateItemRequestBuilder
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.LotInputResult
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.HouseholdInfo
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.components.AiItemImportSection
import com.fridge.manager.ui.components.CalendarPickerButton
import com.fridge.manager.ui.components.ExpiryDatePickerDialog
import com.fridge.manager.ui.components.normalizeDateOnBlur
import com.fridge.manager.ui.main.ExpiryDatePicker
import com.fridge.manager.ui.components.ItemEditBottomSheet
import com.fridge.manager.ui.components.StorageLocationManagementBottomSheet
import com.fridge.manager.ui.components.effectiveCategories
import com.fridge.manager.ui.components.resolveCategoryVisual
import com.fridge.manager.ui.components.resolveLocationIconVector
import com.fridge.manager.ui.components.toVisual
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.main.BulkImportRow
import com.fridge.manager.ui.main.FrequentItem
import com.fridge.manager.ui.main.FrequentItemRanking
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import com.fridge.manager.ui.main.InputFieldLabels
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.platform.LocalDensity
import com.fridge.manager.ui.main.LargeFontRowLayout
import androidx.compose.ui.semantics.semantics
import com.fridge.manager.ui.main.PhotoErrorText
import com.fridge.manager.ui.main.AiImportPastExpiry
import com.fridge.manager.ui.main.SubmitPastDateConfirm
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenMotion
import com.fridge.manager.ui.theme.FreshKitchenShapes
import java.io.File
import java.net.URL
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.reflect.KProperty
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Phase 30: `새 품목 등록` 탭 페이지.
 *
 * 기존 바텀시트(Phase 27·28) 폼을 하단 내비게이션의 `등록` 탭 전체 페이지로 옮겼다.
 * 입력값은 `MainViewModel` 의 [AddItemDraftState] 에 있으므로 탭을 오가도 유지된다.
 */
@Composable
fun AddItemScreen(
    householdName: String,
    draft: AddItemDraftState,
    categories: List<HouseholdCategory>,
    flatLocations: List<StorageLocationNode>,
    onSubmit: (CreateItemRequest, CompressedItemPhotos?) -> Unit,
    onGoToInventory: () -> Unit,
    /** Phase 38: 같은 품목 찾기 대상(로컬 캐시의 ACTIVE 품목). */
    activeItems: List<FoodItem> = emptyList(),
    /** Phase 38: `기존 품목에 묶음 추가` — 대상 품목과 추가할 묶음들. */
    onMergeIntoItem: (FoodItem, List<LotInput>) -> Unit = { _, _ -> },
    /** Phase 108: 고른 사진(카메라 촬영본이면 임시 파일 경로 포함)을 뷰모델에서 압축한다. */
    onPhotoPicked: (Uri, String?) -> Unit = { _, _ -> },
    /** Phase 131: `사진 찍고 AI에 보내기` — 한 장으로 품목 사진과 챗봇 공유를 함께 한다. */
    onAiSharePhotoPicked: (Uri, String?) -> Unit = { _, _ -> },
    /** Phase 144: 이 가구가 최근·자주 등록한 품목(최대 8개). 비어 있으면 칩 줄을 숨긴다. */
    frequentItems: List<FrequentItem> = emptyList(),
    /** Phase 170: AI가 찾은 여러 품목 한 번에 등록. `null`이면 버튼을 숨긴다. */
    onRegisterTogether: ((List<BulkImportRow>, Set<Int>) -> Unit)? = null,
) {
    // 동기화 중 보관 장소 목록이 순간적으로 비어도 폼이 사라지지 않도록 마지막 목록을 유지
    var lastNonEmptyLocations by remember { mutableStateOf(flatLocations) }
    if (flatLocations.isNotEmpty() && lastNonEmptyLocations !== flatLocations) {
        lastNonEmptyLocations = flatLocations
    }
    val locations = flatLocations.ifEmpty { lastNonEmptyLocations }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        if (locations.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(FreshKitchenColors.SurfaceWhite),
            ) {
                AddItemPageHeader(householdName = householdName, showReset = false, onReset = {})
                NoLocationState(onGoToInventory = onGoToInventory)
            }
        } else {
            val initialLocationId = draft.defaultLocationId
                ?.takeIf { id -> locations.any { it.id == id } }
                ?: locations.first().id
            AddItemForm(
                draft = draft,
                householdName = householdName,
                flatLocations = locations,
                categories = categories,
                initialLocationId = initialLocationId,
                onSubmit = onSubmit,
                activeItems = activeItems,
                onMergeIntoItem = onMergeIntoItem,
                onPhotoPicked = onPhotoPicked,
                onAiSharePhotoPicked = onAiSharePhotoPicked,
                frequentItems = frequentItems,
                onRegisterTogether = onRegisterTogether,
            )
        }
    }
}

@Composable
private fun AddItemPageHeader(
    householdName: String,
    showReset: Boolean,
    onReset: () -> Unit,
) {
    Surface(color = FreshKitchenColors.SurfaceWhite) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "새 품목 등록",
                        style = MaterialTheme.typography.titleLarge,
                        color = FreshKitchenColors.TextPrimary,
                        // Phase 130: 화면 구역 제목
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "${householdName}에 식재료를 추가해요",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (showReset) {
                    TextButton(onClick = onReset) {
                        Text(
                            text = "초기화",
                            style = MaterialTheme.typography.labelLarge,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = FreshKitchenColors.BorderSubtle)
        }
    }
}

@Composable
private fun NoLocationState(onGoToInventory: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(FreshKitchenColors.PrimarySoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Inventory2,
                contentDescription = null,
                tint = FreshKitchenColors.Primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Text(
            text = "보관 장소를 먼저 만들어 주세요",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = FreshKitchenColors.TextPrimary,
        )
        Text(
            text = "냉장실·냉동실 같은 보관 장소가 있어야 품목을 등록할 수 있어요.",
            style = MaterialTheme.typography.bodySmall,
            color = FreshKitchenColors.TextMuted,
        )
        Button(
            onClick = onGoToInventory,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = FreshKitchenColors.Primary,
                contentColor = Color.White,
            ),
        ) {
            Text("냉장고 탭으로 이동", fontWeight = FontWeight.Bold)
        }
    }
}

/** 초안 값을 읽고 쓰는 지역 위임 프로퍼티 (없는 값은 기본값으로 해석). */
private class DraftField<T>(private val get: () -> T, private val set: (T) -> Unit) {
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = get()
    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = set(value)
}

private enum class PhotoScanMode(val label: String, val hint: String) {
    INGREDIENT("식재료 사진", "실물 식재료를 찍어 2단계 WebP(1280px/400px)로 저장합니다."),
    RECEIPT("영수증", "영수증을 촬영해 구매 내역 참고용 이미지로 함께 보관합니다."),
    BARCODE("바코드", "상품 바코드 라벨을 촬영해 품목 이미지로 첨부합니다."),
}

@Composable
private fun AddItemForm(
    draft: AddItemDraftState,
    householdName: String,
    flatLocations: List<StorageLocationNode>,
    categories: List<HouseholdCategory>,
    initialLocationId: Long,
    onSubmit: (CreateItemRequest, CompressedItemPhotos?) -> Unit,
    activeItems: List<FoodItem>,
    onMergeIntoItem: (FoodItem, List<LotInput>) -> Unit,
    onPhotoPicked: (Uri, String?) -> Unit,
    onAiSharePhotoPicked: (Uri, String?) -> Unit,
    frequentItems: List<FrequentItem>,
    onRegisterTogether: ((List<BulkImportRow>, Set<Int>) -> Unit)?,
) {
    val context = LocalContext.current
    val availableCategories = remember(categories) { effectiveCategories(categories) }
    // Phase 27: 입력값은 ViewModel 초안(draft)에 저장한다. 이 시트가 다시 구성되어도 유지된다.
    var name by draft::name
    var locationId by DraftField(
        get = { draft.resolveLocationId(flatLocations.map { it.id }, initialLocationId) },
        set = { draft.locationId = it },
    )
    var category by DraftField(
        get = { draft.resolveCategory(availableCategories.map { it.code }) },
        set = { draft.category = it },
    )
    var qty by draft::quantity
    var unit by DraftField(
        get = { draft.unit },
        set = { draft.updateUnit(it) },
    )
    var expiryType by draft::expiryType
    var expiryDate by draft::expiryDate
    var memo by draft::memo
    var scanMode by DraftField(
        get = {
            PhotoScanMode.entries.firstOrNull { it.name == draft.scanModeName }
                ?: PhotoScanMode.INGREDIENT
        },
        set = { draft.scanModeName = it.name },
    )
    var compressedPhotos by draft::photos
    // Phase 108: 압축이 뷰모델 범위에서 끝나므로 오류 문구도 초안에 둔다(화면이 다시 만들어져도 보임)
    var photoError by draft::photoError
    // Phase 88: 최신 선택이 압축 중일 때만 (사진을 지우거나 비우면 바로 내림)
    val isCompressingPhoto = draft.isCompressingPhoto
    var pendingCameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pendingCameraFilePath by rememberSaveable { mutableStateOf<String?>(null) }

    // Phase 108: 압축은 화면이 아닌 뷰모델 범위에서 돌린다. 회전·탭 전환으로 화면이 사라져도
    // 압축이 끝나 초안에 반영되고, 어느 길이든 `압축 중` 표시를 내리고 임시 파일을 지운다.
    val handlePickedUri: (Uri, String?) -> Unit = { uri, tempFilePath ->
        onPhotoPicked(uri, tempFilePath)
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            handlePickedUri(uri, null)
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        val tempPath = pendingCameraFilePath
        pendingCameraUri = null
        pendingCameraFilePath = null
        if (success && uri != null) {
            handlePickedUri(uri, tempPath)
        } else if (!tempPath.isNullOrBlank()) {
            runCatching { File(tempPath).delete() }
        }
    }

    val selectedLoc = flatLocations.find { it.id == locationId } ?: flatLocations.first()

    // Phase 38: 이름이 기존 품목과 같은 후보. 단위를 직접 바꾸지 않았으면 이름만으로 찾는다 (리드 결정, 계약 질문 2)
    val matchUnit = draft.unitForMatching
    val sameItem = remember(name, matchUnit, activeItems) {
        SameItemMatcher.findCandidates(name, matchUnit, activeItems).firstOrNull()
    }

    // Phase 133: 지난 날짜 확인 창(회전 유지). 날짜가 있으면 열림, 묶음 추가에서 열었는지 함께 저장
    var pastDateConfirmDate by rememberSaveable { mutableStateOf<String?>(null) }
    var pastDateConfirmForMerge by rememberSaveable { mutableStateOf(false) }

    val mergeNow: () -> Unit = {
        val target = sameItem
        if (target != null && !draft.isSubmitting) {
            when (val result = SameItemMatcher.buildMergeLots(draft.lotRows, expiryType, target)) {
                is LotInputResult.Invalid -> draft.submitError = result.message
                is LotInputResult.Ok -> onMergeIntoItem(target, result.value)
            }
        }
    }

    val submitNow: () -> Unit = {
        if (name.isNotBlank() && !draft.isSubmitting) {
            val base = CreateItemRequest(
                locationId = locationId,
                name = name.trim(),
                category = category,
                quantity = qty,
                unit = unit.ifBlank { "개" },
                expiryDate = if (expiryType == "NONE") null else expiryDate.trim().ifBlank { null },
                expiryType = expiryType,
                memo = memo.trim().ifBlank { null },
            )
            // Phase 36: 행이 2개 이상이면 `lots` 로 보내고, 1개면 기존 요청 그대로
            // Phase 157: 한 줄이어도 계획이 `YYYY-MM-DD` 로 바꾼 날짜를 보낸다(칸에서 나가기 전 `2027.1.15` → 422 방지)
            val plan = ItemLots.buildCreateLots(draft.lotRows, expiryType)
            when (val request = CreateItemRequestBuilder.build(base, plan)) {
                null -> draft.submitError = (plan as? CreateLotsPlan.Invalid)?.message
                else -> onSubmit(request, compressedPhotos)
            }
        }
    }

    pastDateConfirmDate?.let { date ->
        val dismiss = {
            pastDateConfirmDate = null
            pastDateConfirmForMerge = false
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(SubmitPastDateConfirm.TITLE) },
            text = { Text(SubmitPastDateConfirm.message(date)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val forMerge = pastDateConfirmForMerge
                        dismiss()
                        if (forMerge) mergeNow() else submitNow()
                    },
                ) { Text(SubmitPastDateConfirm.PROCEED_LABEL) }
            },
            dismissButton = {
                TextButton(onClick = dismiss) { Text(SubmitPastDateConfirm.FIX_LABEL) }
            },
        )
    }

    // 입력칸(SurfaceMuted)이 캔버스 배경과 같은 색이라 페이지 배경은 흰색으로 둔다
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.SurfaceWhite),
    ) {
        AddItemPageHeader(
            householdName = householdName,
            showReset = draft.hasContent && !draft.isSubmitting,
            onReset = { draft.clearFields() },
        )
        // Phase 216: `등록한 뒤 계속 입력`으로 폼을 비웠으면 맨 위(이름 칸)로 올린다 — 등록 버튼은 맨 아래라
        // 그대로 두면 품목마다 위로 올려야 한다
        val formScroll = rememberScrollState()
        val keepAddingCleared = draft.keepAddingClearedCount
        // Phase 219: 처리한 횟수를 기억한다. 횟수는 뷰모델에 남아 있어, 기억하지 않으면 탭에 돌아오거나 화면을
        // 돌릴 때마다(이 효과가 다시 시작될 때마다) 입력하던 자리에서 맨 위로 올라갔다.
        var handledCleared by rememberSaveable { mutableIntStateOf(draft.keepAddingClearedCount) }
        // Phase 254: 맨 위는 AI 등록·사진 구역이라 이름 칸이 보이지 않았다. 이어서 등록할 때는 이름 칸이 화면 위쪽에
        // 오게 내리고 초점을 줘, 내리고 누르지 않아도 바로 다음 이름을 적을 수 있게 한다(처음 들어올 때는 그대로)
        var nameBlockTopPx by remember { mutableIntStateOf(0) }
        val nameFocusRequester = remember { FocusRequester() }
        val nameKeyboard = LocalSoftwareKeyboardController.current
        // Phase 255: 처리한 횟수는 탭 상태에 저장되지만 실제 횟수는 입력 상태(뷰모델)에 있다. 등록을 보내고 결과가
        // 오기 전에 다른 탭에 다녀오거나 앱이 종료됐다 되살아나면 둘이 달라, 탭에 들어오자마자 화면이 내려가고
        // 키보드가 떴다. 화면이 떠 있는 동안 바뀐 것만 따라가고, 처음 그릴 때는 값만 맞춘다(저장하지 않는 표시)
        val keepAddingSeen = remember { booleanArrayOf(false) }
        LaunchedEffect(keepAddingCleared) {
            val focus = KeepAddingEntry.shouldFocus(!keepAddingSeen[0], keepAddingCleared, handledCleared)
            keepAddingSeen[0] = true
            handledCleared = keepAddingCleared
            if (focus) {
                // 비운 뒤의 배치(AI 결과·합치기 안내가 사라진 뒤)를 한 프레임 기다려 읽는다
                withFrameNanos { }
                formScroll.animateScrollTo(KeepAddingFocus.scrollTarget(nameBlockTopPx))
                // 다 내린 뒤에 초점을 준다. 먼저 주면 초점 받은 칸을 보이게 하려는 움직임이 위의 이동을 끊어
                // 제목(`품목명`)이 화면 밖으로 밀렸다. 손으로 목록을 움직여 이동이 끊기면 초점도 주지 않는다
                runCatching { nameFocusRequester.requestFocus() }
                nameKeyboard?.show()
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(formScroll)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Phase 28: AI 챗봇 사진 인식 결과(JSON) 붙여넣기
            AiItemImportSection(
                draft = draft,
                categories = availableCategories,
                locations = flatLocations,
                onSharePhotoPicked = onAiSharePhotoPicked,
                defaultLocationId = initialLocationId,
                activeItems = activeItems,
                onRegisterTogether = onRegisterTogether,
            )

            // Photo Registration Section (Optional)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = FreshKitchenColors.SurfaceMuted,
                border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "사진으로 등록 (선택)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                            // Phase 130: 화면 구역 제목
                            modifier = Modifier.semantics { heading() },
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = FreshKitchenColors.PrimarySoft,
                        ) {
                            Text(
                                text = "WebP 자동 압축",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.Primary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    // Scan Mode Chips
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PhotoScanMode.entries.forEach { mode ->
                            val selected = scanMode == mode
                            // Phase 222: 선택 상태를 색뿐 아니라 화면 낭독기에도 알린다
                            Surface(
                                selected = selected,
                                onClick = { scanMode = mode },
                                shape = RoundedCornerShape(999.dp),
                                color = if (selected) FreshKitchenColors.Primary else FreshKitchenColors.SurfaceWhite,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) FreshKitchenColors.Primary else FreshKitchenColors.BorderSubtle,
                                ),
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) Color.White else FreshKitchenColors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }

                    Text(
                        text = scanMode.hint,
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )

                    // Camera / Gallery Buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            onClick = {
                                runCatching {
                                    val photoDir = CameraTempFiles.dir(context.cacheDir).apply { mkdirs() }
                                    val photoFile = File.createTempFile("item_", ".jpg", photoDir)
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        photoFile,
                                    )
                                    uri to photoFile.absolutePath
                                }.onSuccess { (uri, path) ->
                                    pendingCameraUri = uri
                                    pendingCameraFilePath = path
                                    // Phase 88: 카메라 앱이 없거나 막혀 있으면 종료하지 않고 안내, 임시 파일 삭제
                                    CameraTempFiles.launchSafely(
                                        CameraTempFiles.CAMERA_UNAVAILABLE,
                                        onFailure = { message ->
                                            pendingCameraUri = null
                                            pendingCameraFilePath = null
                                            runCatching { File(path).delete() }
                                            photoError = message
                                        },
                                    ) { cameraLauncher.launch(uri) }
                                }.onFailure { err ->
                                    // Phase 108: 시스템 예외 원문(영문·경로)은 보여 주지 않는다
                                    photoError = PhotoErrorText.of(err, PhotoErrorText.CAMERA_DEFAULT)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = FreshKitchenColors.SurfaceWhite,
                            border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 11.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CameraAlt,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.Primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "카메라 촬영",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                CameraTempFiles.launchSafely(
                                    CameraTempFiles.GALLERY_UNAVAILABLE,
                                    onFailure = { photoError = it },
                                ) { galleryLauncher.launch("image/*") }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = FreshKitchenColors.SurfaceWhite,
                            border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 11.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PhotoLibrary,
                                    contentDescription = null,
                                    tint = FreshKitchenColors.Primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "앨범에서 선택",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                            }
                        }
                    }

                    if (isCompressingPhoto) {
                        Text(
                            text = "사진을 최적화(WebP 압축)하는 중...",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.Primary,
                            // Phase 222: 상태 문구를 화면 낭독기가 읽어 준다
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    // Preview Card
                    val previewPhotos = compressedPhotos
                    if (previewPhotos != null) {
                        val thumbBitmap = remember(previewPhotos) {
                            BitmapFactory.decodeByteArray(
                                previewPhotos.thumbBytes,
                                0,
                                previewPhotos.thumbBytes.size,
                            )?.asImageBitmap()
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = FreshKitchenColors.SurfaceWhite,
                            border = BorderStroke(1.dp, FreshKitchenColors.Primary.copy(alpha = 0.25f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (thumbBitmap != null) {
                                    Image(
                                        bitmap = thumbBitmap,
                                        contentDescription = "선택된 사진 미리보기",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(10.dp)),
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = "${scanMode.label} 첨부 준비 완료",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = FreshKitchenColors.Primary,
                                    )
                                    Text(
                                        text = "상세 ${(previewPhotos.detailBytes.size / 1024).coerceAtLeast(1)}KB · 썸네일 ${(previewPhotos.thumbBytes.size / 1024).coerceAtLeast(1)}KB (WebP)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = FreshKitchenColors.TextMuted,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        // Phase 88: 압축 중이던 사진도 버린다
                                        draft.removePhoto()
                                        photoError = null
                                    },
                                    // Phase 222: 크기 지정을 빼 기본 48dp 누름 영역을 쓴다(아이콘만 작게)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "사진 제거",
                                        tint = FreshKitchenColors.TextMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    } else if (photoError != null) {
                        Text(
                            text = photoError!!,
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.ExpiredText,
                            // Phase 222: 오류 문구를 화면 낭독기가 읽어 준다
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }

            // Phase 144: 자주 등록한 품목 칩(누르면 이름·분류·장소·단위·수량을 지난번 값으로, 유통기한·사진은 그대로)
            if (frequentItems.isNotEmpty()) {
                FrequentItemChipRow(
                    items = frequentItems,
                    enabled = !draft.isSubmitting,
                    onPick = { item -> draft.applyFrequentItem(item, flatLocations.map { it.id }) },
                )
            }

            // Item Name
            Column(
                // Phase 254: 이어서 등록할 때 이 칸으로 내리려고 폼 안에서의 위치를 기억한다
                modifier = Modifier.onGloballyPositioned { nameBlockTopPx = it.positionInParent().y.toInt() },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "품목명 *",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 130: 화면 구역 제목
                    modifier = Modifier.semantics { heading() },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(FreshKitchenColors.SurfaceMuted)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (name.isEmpty()) {
                            Text(
                                text = "예: 서울우유 1L, 대파 1단",
                                color = FreshKitchenColors.TextMuted,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = name,
                            onValueChange = { name = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = FreshKitchenColors.TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            cursorBrush = SolidColor(FreshKitchenColors.Primary),
                            // Phase 130: 입력 후에도 `편집 상자`가 아니라 칸 이름으로 읽힌다
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(nameFocusRequester)
                                .semantics { contentDescription = InputFieldLabels.ITEM_NAME },
                        )
                    }
                    if (name.isNotEmpty()) {
                        // Phase 130: 버튼 크기를 줄이지 않고(48dp 누름 영역) 아이콘만 작게, offset으로 아이콘 위치 유지
                        IconButton(onClick = { name = "" }, modifier = Modifier.offset(x = 11.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Cancel,
                                contentDescription = "지우기",
                                tint = FreshKitchenColors.TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // Phase 38: 이름이 기존 품목과 같으면 묶음으로 합치기 안내 (명세 5.3)
                if (sameItem != null) {
                    SameItemMergeCard(
                        target = sameItem,
                        enabled = !draft.isSubmitting && !isCompressingPhoto,
                        onMerge = {
                            // Phase 133: 지난 날짜가 있으면 먼저 확인
                            when (
                                val decision = SubmitPastDateConfirm.decide(draft.lotRows, expiryType, draft.todayKst)
                            ) {
                                SubmitPastDateConfirm.Decision.Proceed -> mergeNow()
                                is SubmitPastDateConfirm.Decision.Confirm -> {
                                    pastDateConfirmForMerge = true
                                    pastDateConfirmDate = decision.date
                                }
                            }
                        },
                    )
                }
            }

            // Storage Location (Mint-tinted Card with Grid Chips)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "보관 장소 *",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                        // Phase 130: 화면 구역 제목
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "장소 선택 가능",
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = FreshKitchenColors.AccentSurface,
                    border = BorderStroke(1.dp, FreshKitchenColors.AccentBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Breadcrumb pill
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = resolveLocationVector(selectedLoc),
                                contentDescription = null,
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = FreshKitchenColors.PrimarySoft,
                            ) {
                                Text(
                                    text = selectedLoc.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = FreshKitchenColors.PrimaryDark,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }

                        Text(
                            text = "빠른 위치 변경",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextMuted,
                        )

                        // 2-column grid of locations
                        val rows = flatLocations.chunked(2)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            rows.forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    pair.forEach { loc ->
                                        val isSel = loc.id == locationId
                                        // Phase 222: 선택 상태를 색뿐 아니라 화면 낭독기에도 알린다
                                        Surface(
                                            selected = isSel,
                                            onClick = { locationId = loc.id },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isSel) FreshKitchenColors.Primary else FreshKitchenColors.SurfaceWhite,
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSel) FreshKitchenColors.Primary else FreshKitchenColors.BorderSubtle,
                                            ),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center,
                                            ) {
                                                if (isSel) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Check,
                                                        contentDescription = null,
                                                        tint = Color.White,
                                                        modifier = Modifier.size(14.dp),
                                                    )
                                                    Spacer(Modifier.width(4.dp))
                                                }
                                                Text(
                                                    text = loc.name,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = if (isSel) Color.White else FreshKitchenColors.TextPrimary,
                                                    // Phase 222: 큰 글씨에서 장소 이름이 잘리지 않게 두 줄까지
                                                    // Phase 224: 평소 글씨에서는 한 줄(한 줄의 두 칸 높이가 달라지지 않게)
                                                    maxLines = if (
                                                        LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
                                                    ) {
                                                        2
                                                    } else {
                                                        1
                                                    },
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                    if (pair.size == 1) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Category Chips
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "카테고리",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 130: 화면 구역 제목
                    modifier = Modifier.semantics { heading() },
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    availableCategories.forEach { cat ->
                        val visual = cat.toVisual()
                        LocationPillChip(
                            label = visual.label,
                            leadingIcon = visual.icon,
                            leadingIconTint = visual.accent,
                            selected = category.equals(cat.code, ignoreCase = true),
                            onClick = { category = cat.code },
                        )
                    }
                }
            }

            // Unit (Phase 36: 수량은 아래 `수량 · 유통기한` 행으로 이동)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "단위",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    // Phase 130: 화면 구역 제목
                    modifier = Modifier.semantics { heading() },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(FreshKitchenColors.SurfaceMuted)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "단위:",
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextMuted,
                    )
                    Spacer(Modifier.width(6.dp))
                    BasicTextField(
                        value = unit,
                        onValueChange = { unit = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = FreshKitchenColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        cursorBrush = SolidColor(FreshKitchenColors.Primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = InputFieldLabels.UNIT },
                    )
                }

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "자주 쓰는 단위:",
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                    listOf("개", "단", "봉", "팩", "병", "g", "kg", "ml").forEach { preset ->
                        val isSel = unit == preset
                        // Phase 222: 선택 상태를 색뿐 아니라 화면 낭독기에도 알린다
                        Surface(
                            selected = isSel,
                            onClick = { unit = preset },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSel) FreshKitchenColors.PrimarySoft else FreshKitchenColors.SurfaceMuted,
                        ) {
                            Text(
                                text = preset,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSel) FreshKitchenColors.PrimaryDark else FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            // Expiry Type Segmented Pill & Date
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = FreshKitchenColors.CanvasBackground,
                border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = FreshKitchenColors.Primary,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = "기한 관리",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = FreshKitchenColors.TextPrimary,
                                // Phase 222: 섹션 제목
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        Text(
                            text = if (expiryType == "NONE") "기한 없음" else "D-7 기본 추천",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.Primary,
                        )
                    }

                    // 3-tab Segmented Track
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(FreshKitchenColors.SurfaceMuted)
                            .padding(4.dp)
                            // Phase 222: 하나만 고르는 묶음임을 화면 낭독기에 알린다
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf("USE_BY" to "소비기한", "BEST_BEFORE" to "유통기한", "NONE" to "기한 없음").forEach { (code, label) ->
                            val isSel = expiryType == code
                            // Phase 222: 선택 상태를 색뿐 아니라 화면 낭독기에도 알린다
                            Surface(
                                selected = isSel,
                                onClick = { expiryType = code },
                                shape = RoundedCornerShape(9.dp),
                                color = if (isSel) FreshKitchenColors.SurfaceWhite else Color.Transparent,
                                shadowElevation = if (isSel) 1.dp else 0.dp,
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSel) FreshKitchenColors.TextPrimary else FreshKitchenColors.TextMuted,
                                    )
                                }
                            }
                        }
                    }

                    // Phase 133: AI가 읽은 지난 날짜(제조일자일 수 있음)는 채우지 않고 안내
                    val pastImportDate = draft.importPastExpiryDate
                    if (pastImportDate != null && draft.showPastImportNotice) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = AiImportPastExpiry.notice(pastImportDate),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { draft.usePastImportDate() }) {
                                Text(AiImportPastExpiry.USE_ANYWAY_LABEL)
                            }
                        }
                    }
                }
            }

            // Phase 36: 수량 · 유통기한 행 (2개 이상이면 `lots` 로 등록) — Stitch `1c4da1b2…`
            LotRowsSection(
                draft = draft,
                quantity = qty,
                onQuantityChange = { qty = it },
                expiryDate = expiryDate,
                onExpiryDateChange = { expiryDate = it },
                unit = unit,
                hasExpiry = expiryType != "NONE",
            )

            // Memo (optional)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(FreshKitchenColors.SurfaceMuted)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (memo.isEmpty()) {
                        Text(
                            text = "메모 (선택, 예: 소분 밀폐 포장)",
                            color = FreshKitchenColors.TextMuted,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = memo,
                        onValueChange = { memo = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = FreshKitchenColors.TextPrimary,
                            fontSize = 14.sp,
                        ),
                        cursorBrush = SolidColor(FreshKitchenColors.Primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = InputFieldLabels.MEMO },
                    )
                }
            }
            // Phase 259: 메모가 AI 메뉴 추천에 함께 전달된다는 것을 알린다
            Text(
                text = AiDataNotice.MEMO_HELPER,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            // Phase 222: 체크박스·안내 문구는 스크롤 영역 끝으로 옮겨, 키보드가 올라와도 입력란이 가려지지 않게 한다
            // Phase 215: 켜 두면 등록 뒤에도 이 탭에 머물고 장소·카테고리를 남긴다
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = draft.keepAdding,
                        role = Role.Checkbox,
                        onValueChange = { draft.keepAdding = it },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = draft.keepAdding, onCheckedChange = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = AfterRegisterNavigation.KEEP_ADDING_LABEL,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = FreshKitchenColors.TextMuted,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    // Phase 214: 등록 알림은 보내지 않는다(활동 이력에 남을 뿐) — 사실과 다른 문구를 고침
                    text = "등록하면 가족 활동 기록에 남아요.",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }
            Spacer(Modifier.height(4.dp))
        }

        // Phase 30: 하단 고정 등록 영역 (키보드가 올라오면 함께 올라감)
        Surface(color = FreshKitchenColors.SurfaceWhite) {
            Column {
                HorizontalDivider(thickness = 0.5.dp, color = FreshKitchenColors.BorderSubtle)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    draft.submitError?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            // Phase 222: 오류 문구를 화면 낭독기가 읽어 준다
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    Button(
                        onClick = {
                            if (name.isNotBlank() && !draft.isSubmitting) {
                                // Phase 133: 기한(첫 행·추가 묶음)이 오늘(KST)보다 이전이면 먼저 확인
                                when (
                                    val decision = SubmitPastDateConfirm.decide(
                                        draft.lotRows,
                                        expiryType,
                                        draft.todayKst,
                                    )
                                ) {
                                    SubmitPastDateConfirm.Decision.Proceed -> submitNow()
                                    is SubmitPastDateConfirm.Decision.Confirm -> {
                                        pastDateConfirmForMerge = false
                                        pastDateConfirmDate = decision.date
                                    }
                                }
                            }
                        },
                        enabled = name.isNotBlank() && !draft.isSubmitting && !isCompressingPhoto,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.Primary,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (draft.isSubmitting) "등록 중..." else "등록하기",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Phase 36: `수량 · 유통기한` 섹션. 행마다 수량 스테퍼 + 날짜 칸, 2번째 행부터 삭제 버튼,
 * 아래 `유통기한이 다른 묶음 추가`. 행이 2개 이상이면 `합계 3봉 · 묶음 2개` 요약을 보여준다.
 * 첫 행은 기존 초안 필드([quantity]·[expiryDate])이고 나머지는 [AddItemDraftState.extraLots].
 * 기한 없음이면 묶음 행을 쓰지 않는다 (첫 행 수량만).
 */
@Composable
private fun LotRowsSection(
    draft: AddItemDraftState,
    quantity: Double,
    onQuantityChange: (Double) -> Unit,
    expiryDate: String,
    onExpiryDateChange: (String) -> Unit,
    unit: String,
    hasExpiry: Boolean,
) {
    val extras = if (hasExpiry) draft.extraLots else emptyList()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (hasExpiry) "수량 · 유통기한" else "수량",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
                // Phase 222: 섹션 제목
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            if (extras.isNotEmpty()) {
                Text(
                    text = ItemLots.totalSummary(
                        totalQuantity = quantity + extras.sumOf { it.quantity },
                        unit = unit,
                        lotCount = 1 + extras.size,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextMuted,
                )
            }
        }

        LotDraftRowCard(
            quantity = quantity,
            onQuantityChange = onQuantityChange,
            expiryDate = expiryDate,
            onExpiryDateChange = onExpiryDateChange,
            hasExpiry = hasExpiry,
            unit = unit,
            onRemove = null,
        )
        if (hasExpiry) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(3L to "+3일", 7L to "+1주", 30L to "+1개월").forEach { (days, label) ->
                    Surface(
                        onClick = { onExpiryDateChange(LocalDate.now(CalculateDDayUseCase.KST_ZONE).plusDays(days).toString()) },
                        shape = RoundedCornerShape(999.dp),
                        color = FreshKitchenColors.SurfaceWhite,
                        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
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

        extras.forEachIndexed { index, row ->
            LotDraftRowCard(
                quantity = row.quantity,
                onQuantityChange = { draft.updateExtraLot(index, row.copy(quantity = it)) },
                expiryDate = row.expiryDate,
                onExpiryDateChange = { draft.updateExtraLot(index, row.copy(expiryDate = it)) },
                hasExpiry = true,
                unit = unit,
                onRemove = { draft.removeExtraLot(index) },
            )
        }

        if (hasExpiry && draft.canAddLotRow) {
            Surface(
                onClick = { draft.addLotRow() },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = FreshKitchenColors.AccentSurface,
                border = BorderStroke(1.dp, FreshKitchenColors.AccentBorder),
            ) {
                Row(
                    modifier = Modifier.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = FreshKitchenColors.Primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "유통기한 다른 병 추가",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.Primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LotDraftRowCard(
    quantity: Double,
    onQuantityChange: (Double) -> Unit,
    expiryDate: String,
    onExpiryDateChange: (String) -> Unit,
    hasExpiry: Boolean,
    unit: String,
    onRemove: (() -> Unit)?,
) {
    val validDate = expiryDate.isBlank() || ItemLots.parseDate(expiryDate) != null
    // Phase 155: 날짜 칸 빈 곳·달력 버튼을 누르면 달력 창(글자 입력도 그대로 가능)
    var showPicker by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Phase 222: 큰 글씨(1.3배~)에서는 날짜 칸을 스테퍼 아래 줄로 내려 잘리지 않게 한다
            val stackedRow = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
            val stepper: @Composable () -> Unit = {
                LotQuantityStepper(
                    value = quantity,
                    onDecrease = { if (quantity > 1.0) onQuantityChange(quantity - 1.0) },
                    onIncrease = { onQuantityChange(quantity + 1.0) },
                    unit = unit,
                    // Phase 155: 숫자를 눌러 500·1.5 같은 값을 직접 입력
                    onValueSet = onQuantityChange,
                )
            }
            val dateField: @Composable (Modifier) -> Unit = { rowModifier ->
                Row(
                    modifier = rowModifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(FreshKitchenColors.SurfaceMuted)
                        .clickable(onClickLabel = ExpiryDatePicker.OPEN_DESCRIPTION) { showPicker = true }
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = expiryDate,
                        onValueChange = onExpiryDateChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = if (validDate) FreshKitchenColors.TextPrimary else MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        cursorBrush = SolidColor(FreshKitchenColors.Primary),
                        modifier = Modifier
                            .weight(1f)
                            .normalizeDateOnBlur(expiryDate, onExpiryDateChange)
                            .semantics { contentDescription = InputFieldLabels.EXPIRY_DATE },
                    )
                    CalendarPickerButton(
                        onClick = { showPicker = true },
                        tint = FreshKitchenColors.TextMuted,
                        iconSize = 16,
                    )
                }
            }
            val removeButton: @Composable () -> Unit = {
                if (onRemove != null) {
                    // Phase 130: 버튼은 기본 48dp 누름 영역, 아이콘만 작게
                    IconButton(onClick = onRemove) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "묶음 삭제",
                            tint = FreshKitchenColors.TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (stackedRow) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    stepper()
                    Spacer(Modifier.weight(1f))
                    removeButton()
                }
                if (hasExpiry) dateField(Modifier.fillMaxWidth())
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    stepper()
                    if (hasExpiry) {
                        dateField(Modifier.weight(1f))
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    removeButton()
                }
            }
            // Phase 157: 두 자리 연도가 1년 넘게 지난 날짜가 되면 네 자리 연도를 안내
            if (hasExpiry && ExpiryDateText.isTwoDigitYearTooOld(expiryDate)) {
                Text(
                    text = ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // Phase 155: g·ml 는 100·500·1000, kg·L 는 0.5·1·2 빠른 칩
            QuantityQuickChips(unit = unit, selected = quantity, onPick = onQuantityChange)
        }
    }
    if (showPicker) {
        ExpiryDatePickerDialog(
            initialValue = expiryDate,
            onConfirm = onExpiryDateChange,
            onDismiss = { showPicker = false },
        )
    }
}

/**
 * Phase 38: 등록 탭 이름 칸 아래 같은 품목 안내 카드.
 * `이미 '{이름}'이 있어요` + `{장소} · {합계 수량}{단위}` + 안내 + 토널 버튼 `기존 품목에 묶음 추가`.
 */
@Composable
private fun SameItemMergeCard(
    target: FoodItem,
    enabled: Boolean,
    onMerge: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = FreshKitchenColors.AccentSurface,
        border = BorderStroke(1.dp, FreshKitchenColors.AccentBorder),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "이미 '${target.name}'이 있어요",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
            )
            Text(
                text = SameItemMatcher.candidateLabel(target),
                style = MaterialTheme.typography.labelMedium,
                color = FreshKitchenColors.TextSecondary,
            )
            Text(
                text = "사진·카테고리·장소는 기존 품목 그대로예요",
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextMuted,
            )
            if (SameItemMatcher.isNoExpiry(target)) {
                Text(
                    text = "기한 없는 품목이라 기한은 저장되지 않아요",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }
            Spacer(Modifier.height(4.dp))
            FilledTonalButton(
                onClick = onMerge,
                enabled = enabled,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = FreshKitchenColors.PrimarySoft,
                    contentColor = FreshKitchenColors.PrimaryPressed,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp),
            ) {
                Text(text = "기존 품목에 묶음 추가", fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Phase 144: 이름 칸 위 `자주 등록한 품목` 가로 칩 줄. */
@Composable
private fun FrequentItemChipRow(
    items: List<FrequentItem>,
    enabled: Boolean,
    onPick: (FrequentItem) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = FrequentItemRanking.TITLE,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = FreshKitchenColors.TextPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items.forEach { item ->
                AssistChip(
                    onClick = { onPick(item) },
                    enabled = enabled,
                    label = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = FreshKitchenShapes.Pill,
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = FreshKitchenColors.SurfaceMuted,
                        labelColor = FreshKitchenColors.TextPrimary,
                    ),
                    border = null,
                )
            }
        }
    }
}
