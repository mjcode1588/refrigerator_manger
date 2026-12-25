package com.fridge.manager.ui.components

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import com.fridge.manager.ui.main.LargeFontRowLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.fridge.manager.ui.main.ImportReplaceConfirm
import com.fridge.manager.ui.main.AiAnswerClipboard
import com.fridge.manager.ui.main.BulkImport
import com.fridge.manager.ui.main.BulkImportRow
import com.fridge.manager.domain.model.FoodItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.rememberUpdatedState
import com.fridge.manager.ui.theme.FreshKitchenShapes
import kotlinx.coroutines.delay
import androidx.core.content.FileProvider
import com.fridge.manager.core.media.CameraTempFiles
import com.fridge.manager.ui.main.AiQueuePhotoReuse
import com.fridge.manager.ui.main.AiShareFlow
import com.fridge.manager.ui.main.PhotoErrorText
import java.io.File
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.item.AiItemImport
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.time.LocalDate
import com.fridge.manager.domain.item.AiItemImportException
import com.fridge.manager.domain.item.ImportCategory
import com.fridge.manager.domain.item.ImportLocation
import com.fridge.manager.domain.model.HouseholdCategory
import com.fridge.manager.domain.model.StorageLocationNode
import com.fridge.manager.ui.main.AddItemDraftState
import com.fridge.manager.ui.theme.FreshKitchenColors

/**
 * Phase 28: 외부 AI 챗봇(ChatGPT·Claude·Gemini 등)에 사진을 보여 주고 받은 JSON 을 붙여 넣어
 * 품목 등록 폼을 자동으로 채운다. 앱은 LLM 을 호출하지 않는다.
 */
@Composable
fun AiItemImportSection(
    draft: AddItemDraftState,
    categories: List<HouseholdCategory>,
    locations: List<StorageLocationNode>,
    modifier: Modifier = Modifier,
    /** Phase 131: 찍거나 고른 사진(촬영본이면 임시 파일 경로) — 품목 사진 압축과 챗봇 공유 사본을 뷰모델이 만든다. */
    onSharePhotoPicked: (Uri, String?) -> Unit = { _, _ -> },
    /** Phase 170: 장소를 못 찾은 품목이 들어갈 장소(폼과 같음)·묶음으로 더할 기존 품목·한 번에 등록. */
    defaultLocationId: Long? = null,
    activeItems: List<FoodItem> = emptyList(),
    onRegisterTogether: ((List<BulkImportRow>, Set<Int>) -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var expandedByUser by rememberSaveable { mutableStateOf(false) }
    // Phase 140: 회전·복원에도 건너뛰기 확인 창을 유지한다
    var confirmSkip by rememberSaveable { mutableStateOf(false) }
    // Phase 143: 챗봇에서 돌아왔을 때 클립보드에서 찾은 AI 답(누르면 채움)·붙여넣기 안내
    var foundAnswerText by rememberSaveable { mutableStateOf<String?>(null) }
    var showPasteHint by rememberSaveable { mutableStateOf(false) }
    val foundAnswer = remember(foundAnswerText) { AiAnswerClipboard.detect(foundAnswerText) }
    // 붙여 넣은 내용·대기 중인 품목·안내 문구가 있으면 접혀 있지 않게 한다
    val expanded = expandedByUser ||
        draft.importText.isNotBlank() ||
        draft.importQueue.isNotEmpty() ||
        draft.importError != null
    val importCategories = categories.map { ImportCategory(it.code, it.name) }
    val importLocations = locations.map { ImportLocation(it.id, it.name, it.fullPath) }
    // Phase 169: 기한 표시가 없는 식재료 — 방법·일수는 기기에 기억하고, 산 날짜는 화면을 새로 열면 오늘부터
    val today = LocalDate.now(CalculateDDayUseCase.KST_ZONE)
    var purchaseDateText by rememberSaveable { mutableStateOf<String?>(null) }
    var noLabelSaved by remember { mutableStateOf(NoLabelExpiryPreferences.load(context, today)) }
    val noLabelExpiry = noLabelSaved.copy(purchaseDate = purchaseDateText?.let(LocalDate::parse) ?: today)

    // Phase 131: 사진 한 번으로 품목 사진 + 챗봇 공유. 카메라는 TakePicture 라 CAMERA 권한이 필요 없다.
    var pendingCameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pendingCameraFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onSharePhotoPicked(uri, null)
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = pendingCameraUri
        val tempPath = pendingCameraFilePath
        pendingCameraUri = null
        pendingCameraFilePath = null
        if (success && uri != null) {
            onSharePhotoPicked(uri, tempPath)
        } else if (!tempPath.isNullOrBlank()) {
            // 촬영을 취소하면 아무것도 바꾸지 않는다(임시 파일만 지움)
            runCatching { File(tempPath).delete() }
        }
    }
    fun showLaunchError(message: String) {
        draft.importNotice = null
        draft.importError = message
    }
    fun launchShareCamera() {
        runCatching { createCameraTarget(context) }
            .onSuccess { (uri, path) ->
                pendingCameraUri = uri
                pendingCameraFilePath = path
                CameraTempFiles.launchSafely(
                    CameraTempFiles.CAMERA_UNAVAILABLE,
                    onFailure = { message ->
                        pendingCameraUri = null
                        pendingCameraFilePath = null
                        runCatching { File(path).delete() }
                        showLaunchError(message)
                    },
                ) { cameraLauncher.launch(uri) }
            }
            .onFailure { showLaunchError(PhotoErrorText.of(it, PhotoErrorText.CAMERA_DEFAULT)) }
    }
    fun launchShareGallery() {
        CameraTempFiles.launchSafely(
            CameraTempFiles.GALLERY_UNAVAILABLE,
            onFailure = { showLaunchError(it) },
        ) { galleryLauncher.launch("image/*") }
    }

    // Phase 131: 원본 사본이 준비되면 프롬프트를 클립보드에 복사하고 공유 시트(챗봇 앱 선택)를 띄운다.
    // 요청은 띄우기 전에 비우므로 회전·탭 이동 뒤에 다시 띄우지 않는다.
    val pendingShare = draft.pendingAiShare
    LaunchedEffect(pendingShare) {
        val request = pendingShare ?: return@LaunchedEffect
        if (!draft.consumeAiShareRequest(request)) return@LaunchedEffect
        val prompt = AiItemImport.buildPrompt(importCategories, importLocations, today, noLabelExpiry)
        clipboard.setText(AnnotatedString(prompt))
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(request.filePath),
            )
            context.startActivity(AiShareFlow.buildShareIntent(uri, prompt))
            draft.importError = null
            draft.importNotice = AiShareFlow.HINT
            // Phase 143: 돌아오면 클립보드에서 AI 답을 찾는다
            draft.awaitingAiAnswer = true
        } catch (err: ActivityNotFoundException) {
            showLaunchError(AiShareFlow.NO_APP)
        } catch (err: IllegalArgumentException) {
            showLaunchError(AiShareFlow.PREPARE_FAILED)
        } catch (err: SecurityException) {
            showLaunchError(AiShareFlow.NO_APP)
        }
    }

    // Phase 143: 화면에 돌아오면(ON_RESUME) 공유를 띄운 뒤라면 클립보드를 확인한다. 앞에 있을 때만 읽을 수 있어
    // (Android 10+ 입력 포커스) 창 포커스를 잠깐 기다린 뒤 읽는다. 자동으로 채우지는 않는다.
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick += 1
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resumeTick) {
        if (resumeTick == 0 || !draft.awaitingAiAnswer) return@LaunchedEffect
        repeat(10) {
            if (view.hasWindowFocus()) return@repeat
            delay(100)
        }
        if (!draft.awaitingAiAnswer) return@LaunchedEffect
        val clip = runCatching { clipboard.getText()?.text }.getOrNull()
        when (val action = AiAnswerClipboard.onResume(draft.awaitingAiAnswer, clip)) {
            is AiAnswerClipboard.ResumeAction.Found -> {
                foundAnswerText = action.text
                showPasteHint = false
            }
            AiAnswerClipboard.ResumeAction.ExpandPaste -> {
                foundAnswerText = null
                expandedByUser = true
                showPasteHint = true
            }
            AiAnswerClipboard.ResumeAction.None -> Unit
        }
    }
    // 채우거나 초기화해서 기다림이 끝나면 카드·안내를 내린다
    LaunchedEffect(draft.awaitingAiAnswer) {
        if (!draft.awaitingAiAnswer) {
            foundAnswerText = null
            showPasteHint = false
        }
    }

    var showBulkSheet by rememberSaveable { mutableStateOf(false) }
    val bulkItems = draft.bulkImportItems()
    val bulkAvailable = onRegisterTogether != null && bulkItems.size >= BulkImport.MIN_ITEMS

    // Phase 188: 아직 등록하지 않은 대기 품목이 있으면 새 답으로 채우기 전에 확인받는다(확인을 기다리는 답)
    // Phase 189: 붙여 넣은 답은 클 수 있어 저장 상태(Bundle)에 넣지 않는다(화면이 다시 만들어지면 창만 닫힘)
    var pendingReplaceText by remember { mutableStateOf<String?>(null) }

    fun fillNow(text: String) {
        try {
            val items = AiItemImport.parse(text, purchaseDate = noLabelExpiry.purchaseDate)
                .map { AiItemImport.resolve(it, importCategories, importLocations) }
            draft.loadImports(items)
            // Phase 170: 여러 품목이면 한 번에 등록할 목록을 바로 보여 준다
            showBulkSheet = items.size >= BulkImport.MIN_ITEMS && onRegisterTogether != null
        } catch (err: AiItemImportException) {
            draft.importNotice = null
            draft.importError = err.message
        }
    }

    fun fillFrom(text: String) {
        if (ImportReplaceConfirm.needsConfirm(draft.importQueue.size)) {
            pendingReplaceText = text
        } else {
            fillNow(text)
        }
    }

    pendingReplaceText?.let { waitingText ->
        val queueSize = draft.importQueue.size
        AlertDialog(
            onDismissRequest = { pendingReplaceText = null },
            title = { Text(ImportReplaceConfirm.TITLE) },
            text = { Text(ImportReplaceConfirm.message(queueSize)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingReplaceText = null
                        fillNow(waitingText)
                    },
                ) { Text(ImportReplaceConfirm.CONFIRM) }
            },
            dismissButton = {
                TextButton(onClick = { pendingReplaceText = null }) { Text(ImportReplaceConfirm.DISMISS) }
            },
        )
    }

    if (showBulkSheet && bulkAvailable) {
        BulkImportSheet(
            draft = draft,
            rows = BulkImport.rows(
                items = bulkItems,
                locations = locations,
                defaultLocationId = defaultLocationId ?: -1L,
                categoryCodes = categories.map { it.code },
                activeItems = activeItems,
                today = today,
            ),
            onRegister = { rows, selected -> onRegisterTogether?.invoke(rows, selected) },
            onDismiss = { showBulkSheet = false },
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = FreshKitchenColors.PrimarySoft,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
    ) {
        // Phase 222: 큰 글씨(1.3배~)에서는 글 옆 버튼을 글 아래 줄로 내린다
        val stackedRow = LargeFontRowLayout.useStackedRow(LocalDensity.current.fontScale)
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Phase 222: 펼침 머리줄을 버튼으로 알린다
                    .clickable(role = Role.Button) { expandedByUser = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lightbulb,
                    contentDescription = null,
                    tint = FreshKitchenColors.Primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "AI로 자동 채우기 (선택)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    Text(
                        text = "사진을 한 번 찍어 ChatGPT·Claude·Gemini에 보내고 받은 답을 붙여 넣으세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )
                }
                Icon(
                    imageVector = if (expanded) {
                        Icons.Outlined.KeyboardArrowUp
                    } else {
                        Icons.Outlined.KeyboardArrowDown
                    },
                    contentDescription = if (expanded) "접기" else "펼치기",
                    tint = FreshKitchenColors.TextMuted,
                )
            }

            // Phase 143: 클립보드에서 찾은 AI 답 — 누를 때만 채운다
            foundAnswer?.let { found ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = FreshKitchenColors.SurfaceWhite,
                    border = BorderStroke(1.dp, FreshKitchenColors.Primary),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    // Phase 222: 큰 글씨에서는 `채우기` 버튼을 글 아래 줄로
                    val foundLabel: @Composable (Modifier) -> Unit = { labelModifier ->
                        Text(
                            text = found.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.TextPrimary,
                            modifier = labelModifier,
                        )
                    }
                    val fillButton: @Composable () -> Unit = {
                        Button(
                            onClick = {
                                foundAnswerText = null
                                fillFrom(found.text)
                            },
                            enabled = !draft.isSubmitting,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                                contentColor = Color.White,
                            ),
                        ) {
                            Text(AiAnswerClipboard.FILL_LABEL, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (stackedRow) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            foundLabel(Modifier.fillMaxWidth())
                            fillButton()
                        }
                    } else {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            foundLabel(Modifier.weight(1f))
                            fillButton()
                        }
                    }
                }
            }

            draft.importNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = FreshKitchenColors.Primary,
                    // Phase 222: 안내 문구를 화면 낭독기가 읽어 준다
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            NoLabelExpiryOptions(
                value = noLabelExpiry,
                today = today,
                onChange = { changed ->
                    purchaseDateText = changed.purchaseDate.takeIf { it != today }?.toString()
                    noLabelSaved = changed
                    NoLabelExpiryPreferences.save(context, changed)
                },
            )

            // Phase 131: 사진 한 번 찍기 — 앱에서 찍은 사진을 품목 사진으로 넣고 같은 사진을 챗봇 앱에 보낸다
            val shareBusy = draft.isSubmitting || draft.isCompressingPhoto
            Button(
                onClick = { launchShareCamera() },
                enabled = !shareBusy,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("사진 찍고 AI에 보내기", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { launchShareGallery() },
                enabled = !shareBusy,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("앨범 사진으로 AI에 보내기")
            }

            if (draft.importQueue.isNotEmpty()) {
                // Phase 88: 건너뛰기는 지금 입력 중인 품목을 버린다 → 그 품목 옆에 `이 품목 건너뛰기`로 둔다
                // Phase 222: 큰 글씨에서는 `이 품목 건너뛰기`를 글 아래 줄로
                val queueText: @Composable (Modifier) -> Unit = { textModifier ->
                    Column(textModifier) {
                        Text(
                            text = "지금 입력 중: ${draft.name.ifBlank { "이름 없음" }}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = "다음 품목: ${draft.importQueue.first().name}" +
                                " (남은 품목 ${draft.importQueue.size}개)",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
                val skipButton: @Composable () -> Unit = {
                    TextButton(
                        onClick = {
                            if (draft.hasEditsSinceImport) {
                                confirmSkip = true
                            } else {
                                draft.skipCurrentImport()
                            }
                        },
                        enabled = !draft.isSubmitting,
                    ) {
                        Text("이 품목 건너뛰기")
                    }
                }
                if (stackedRow) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        queueText(Modifier.fillMaxWidth())
                        skipButton()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        queueText(Modifier.weight(1f))
                        skipButton()
                    }
                }
            }

            if (bulkAvailable) {
                Button(
                    onClick = { showBulkSheet = true },
                    enabled = !shareBusy,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("${bulkItems.size}개 한 번에 등록하기", fontWeight = FontWeight.Bold)
                }
            }

            // Phase 131: 여러 품목이면 같은 AI 공유 사진을 대기열 품목에도 붙일지(기본 켬)
            if (AiQueuePhotoReuse.showReuseToggle(draft.importQueue.size, draft.aiSharePhotos != null)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = draft.reuseAiPhotoForQueue,
                            role = Role.Checkbox,
                            onValueChange = { draft.reuseAiPhotoForQueue = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = draft.reuseAiPhotoForQueue, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "대기열 품목에도 같은 사진 쓰기",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextPrimary,
                    )
                }
            }

            if (confirmSkip) {
                AlertDialog(
                    onDismissRequest = { confirmSkip = false },
                    title = { Text("이 품목을 건너뛸까요?") },
                    text = {
                        Text("'${draft.name.ifBlank { "이름 없음" }}'에 고친 내용이 있어요. 건너뛰면 등록하지 않고 다음 품목을 채웁니다.")
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                confirmSkip = false
                                draft.skipCurrentImport()
                            },
                        ) { Text("건너뛰기") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmSkip = false }) { Text("계속 입력") }
                    },
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "위 버튼으로 찍으면 그 사진이 품목 사진이 되고 챗봇 앱에도 보내져요.\n" +
                            "직접 보낼 때는 ① 프롬프트를 복사해 AI 앱에 붙여 넣고, 재료 사진과 유통기한 사진을 함께 보내세요.\n" +
                            "② AI의 답을 복사해 아래에 붙여 넣고 '내용 채우기'를 누르세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )
                    if (showPasteHint) {
                        Text(
                            text = AiAnswerClipboard.PASTE_HINT,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.Primary,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(
                                    AnnotatedString(
                                        AiItemImport.buildPrompt(importCategories, importLocations, today, noLabelExpiry),
                                    ),
                                )
                                draft.importError = null
                                draft.importNotice = "프롬프트를 복사했습니다. AI 앱에 사진과 함께 붙여 넣으세요."
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("프롬프트 복사")
                        }
                        OutlinedButton(
                            onClick = {
                                val pasted = clipboard.getText()?.text.orEmpty()
                                if (pasted.isBlank()) {
                                    draft.importNotice = null
                                    draft.importError = "클립보드가 비어 있습니다. AI의 답을 먼저 복사해 주세요."
                                } else {
                                    draft.importText = pasted
                                    draft.importError = null
                                    showPasteHint = false
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("붙여넣기")
                        }
                    }
                    OutlinedTextField(
                        value = draft.importText,
                        onValueChange = {
                            draft.importText = it
                            draft.importError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        // Phase 94: 입력칸 이름(라벨)
                        label = { Text("AI 답변") },
                        placeholder = { Text("AI가 준 JSON을 여기에 붙여 넣으세요") },
                        minLines = 3,
                        maxLines = 6,
                        isError = draft.importError != null,
                        shape = RoundedCornerShape(12.dp),
                    )
                    draft.importError?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            // Phase 222: 오류 문구를 화면 낭독기가 읽어 준다
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Button(
                        onClick = { fillFrom(draft.importText) },
                        enabled = draft.importText.isNotBlank() && !draft.isSubmitting,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.Primary,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("내용 채우기", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/** Phase 170: 처음에는 등록할 수 있는 품목을 모두 고른다. 등록이 끝나면(남은 품목이 있어도) 닫는다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BulkImportSheet(
    draft: AddItemDraftState,
    rows: List<BulkImportRow>,
    onRegister: (List<BulkImportRow>, Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    var unchecked by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    val selected = rows.indices.filter { rows[it].action != null && it !in unchecked }.toSet()
    val busy = draft.bulkProgress != null
    val busyNow by rememberUpdatedState(busy)
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) started = true else if (started) onDismiss()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // 등록 중에는 쓸어내려 닫지 못하게 한다
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !busyNow }),
        containerColor = FreshKitchenColors.SurfaceWhite,
        shape = FreshKitchenShapes.Sheet,
        dragHandle = { FreshSheetDragHandle() },
    ) {
        BulkImportSheetContent(
            rows = rows,
            selected = selected,
            progress = draft.bulkProgress,
            hasPhoto = draft.photos != null,
            error = draft.submitError,
            onToggle = { index -> unchecked = if (index in unchecked) unchecked - index else unchecked + index },
            onRegister = { onRegister(rows, selected) },
            onReviewOneByOne = onDismiss,
        )
    }
}
