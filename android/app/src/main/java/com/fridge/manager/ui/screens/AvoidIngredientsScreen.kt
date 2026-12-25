package com.fridge.manager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.fridge.manager.ui.main.AvoidIngredients
import com.fridge.manager.ui.main.AvoidIngredientsState
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

/**
 * Phase 149: 설정 → `못 먹는 재료` 하위 화면(Stitch `30b344e24d65417dbb82d3d1a102c579`).
 * 편집 중인 목록·입력은 `rememberSaveable` 로 회전·프로세스 종료 뒤에도 남는다(저장된 값과 다르면 `저장` 켜짐).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AvoidIngredientsScreen(
    householdId: Long?,
    state: AvoidIngredientsState,
    onLoad: (force: Boolean) -> Unit,
    onSave: (List<String>) -> Unit,
    onClearError: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val saved = state.savedFor(householdId)
    val isStateForHousehold = householdId != null && state.householdId == householdId
    // 화면을 열 때마다 서버 값을 새로 받는다(다른 가족이 바꿨을 수 있음)
    LaunchedEffect(householdId) { onLoad(true) }

    // null = 아직 편집 시작 전(서버 값을 받으면 그 값으로 시작)
    var draftRaw by rememberSaveable(householdId) { mutableStateOf<String?>(null) }
    var input by rememberSaveable(householdId) { mutableStateOf("") }
    var localMessage by rememberSaveable(householdId) { mutableStateOf<String?>(null) }
    var showLeaveConfirm by rememberSaveable { mutableStateOf(false) }
    var appliedSaveSeq by rememberSaveable(householdId) { mutableLongStateOf(0L) }

    // 편집을 시작한 서버 값. 아직 고치지 않았으면(편집 = 시작 값) 새로 받은 서버 값으로 바꾼다
    var baseRaw by rememberSaveable(householdId) { mutableStateOf<String?>(null) }
    LaunchedEffect(saved) {
        if (saved != null && (draftRaw == null || draftRaw == baseRaw)) {
            val encoded = AvoidIngredients.encode(saved.avoidIngredients)
            draftRaw = encoded
            baseRaw = encoded
        }
    }
    // 저장에 성공하면 서버가 정리한 목록으로 맞춘다(회전 뒤 같은 저장을 다시 적용하지 않게 적용한 번호를 기억)
    LaunchedEffect(state.saveSeq, saved) {
        if (isStateForHousehold && state.saveSeq > 0 && state.saveSeq != appliedSaveSeq && saved != null) {
            appliedSaveSeq = state.saveSeq
            draftRaw = AvoidIngredients.encode(saved.avoidIngredients)
            baseRaw = draftRaw
            localMessage = null
        }
    }

    val draft = remember(draftRaw) { draftRaw?.let { AvoidIngredients.decode(it) } }
    val savedList = saved?.avoidIngredients
    val changed = draft != null && AvoidIngredients.isChanged(draft, savedList)
    val isSaving = isStateForHousehold && state.isSaving

    fun updateDraft(next: List<String>) {
        draftRaw = AvoidIngredients.encode(next)
        if (state.saveError != null) onClearError()
    }

    fun addInput(text: String) {
        val current = draft ?: return
        val result = AvoidIngredients.add(current, text)
        localMessage = result.message
        if (result.added) {
            updateDraft(result.list)
            input = ""
        }
    }

    fun requestClose() {
        if (changed) showLeaveConfirm = true else onClose()
    }
    BackHandler(onBack = ::requestClose)

    Surface(modifier = modifier.fillMaxSize(), color = FreshKitchenColors.CanvasBackground) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // 상단 바: 뒤로 + 제목
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = ::requestClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "뒤로",
                        tint = FreshKitchenColors.TextPrimary,
                    )
                }
                Text(
                    text = AvoidIngredients.TITLE,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            Box(modifier = Modifier.weight(1f)) {
                when {
                    draft == null && (!isStateForHousehold || state.isLoading || state.loadError == null) -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = FreshKitchenColors.Primary)
                        }
                    }
                    draft == null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = state.loadError ?: AvoidIngredients.LOAD_FAILED_MESSAGE,
                                style = MaterialTheme.typography.bodyMedium,
                                color = FreshKitchenColors.TextSecondary,
                            )
                            Spacer(Modifier.size(12.dp))
                            OutlinedButton(onClick = { onLoad(true) }, shape = FreshKitchenShapes.Control) {
                                Text("다시 시도")
                            }
                        }
                    }
                    else -> AvoidIngredientsEditor(
                        draft = draft,
                        input = input,
                        onInputChange = {
                            input = AvoidIngredients.singleLine(it)
                            localMessage = null
                        },
                        onAdd = { addInput(input) },
                        onAddExample = { addInput(it) },
                        onRemove = { updateDraft(AvoidIngredients.remove(draft, it)) },
                        message = localMessage ?: state.saveError.takeIf { isStateForHousehold },
                        lastUpdated = AvoidIngredients.lastUpdatedText(saved?.updatedAt),
                        enabled = !isSaving,
                    )
                }
            }

            if (draft != null) {
                HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
                Button(
                    onClick = { onSave(draft) },
                    enabled = AvoidIngredients.canSave(draft, savedList, isSaving),
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = FreshKitchenColors.SurfaceWhite,
                        disabledContainerColor = FreshKitchenColors.SurfaceSubtle,
                        disabledContentColor = FreshKitchenColors.TextSecondary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .heightIn(min = 52.dp),
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = FreshKitchenColors.TextSecondary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(text = "저장", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showLeaveConfirm) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text(AvoidIngredients.LEAVE_CONFIRM_TITLE, fontWeight = FontWeight.Bold) },
            text = {
                Text("바꾼 내용이 사라져요.", color = FreshKitchenColors.TextSecondary)
            },
            confirmButton = {
                TextButton(onClick = {
                    showLeaveConfirm = false
                    onClose()
                }) {
                    Text("나가기", color = FreshKitchenColors.ExpiredText)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirm = false }) {
                    Text("계속 수정", color = FreshKitchenColors.TextMuted)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AvoidIngredientsEditor(
    draft: List<String>,
    input: String,
    onInputChange: (String) -> Unit,
    onAdd: () -> Unit,
    onAddExample: (String) -> Unit,
    onRemove: (String) -> Unit,
    message: String?,
    lastUpdated: String?,
    enabled: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 안내 카드
        Surface(shape = FreshKitchenShapes.Card, color = FreshKitchenColors.PrimarySoft) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = FreshKitchenColors.Primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = AvoidIngredients.INFO_TEXT,
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
            }
        }

        Surface(shape = FreshKitchenShapes.Card, color = FreshKitchenColors.SurfaceWhite) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = onInputChange,
                        placeholder = { Text(AvoidIngredients.INPUT_PLACEHOLDER) },
                        singleLine = true,
                        enabled = enabled,
                        shape = FreshKitchenShapes.Control,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onAdd() }),
                        // Phase 222: 라벨 없는 입력란에 이름을 붙인다(화면 읽기가 `편집 상자` 대신 읽음)
                        modifier = Modifier
                            .weight(1f)
                            .semantics { contentDescription = "못 먹는 재료 이름" },
                    )
                    Button(
                        onClick = onAdd,
                        enabled = enabled && input.isNotBlank(),
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.PrimaryDark,
                            contentColor = FreshKitchenColors.SurfaceWhite,
                        ),
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        Text("추가", fontWeight = FontWeight.Bold)
                    }
                }

                if (draft.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        draft.forEach { name ->
                            InputChip(
                                selected = false,
                                onClick = { onRemove(name) },
                                enabled = enabled,
                                label = { Text(name) },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "$name 지우기",
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                colors = InputChipDefaults.inputChipColors(
                                    containerColor = FreshKitchenColors.SurfaceMuted,
                                    labelColor = FreshKitchenColors.TextPrimary,
                                ),
                                border = null,
                                shape = FreshKitchenShapes.Pill,
                            )
                        }
                    }
                }

                Text(
                    text = AvoidIngredients.countCaption(draft),
                    style = MaterialTheme.typography.labelMedium,
                    color = FreshKitchenColors.TextMuted,
                )
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.ExpiredText,
                        // Phase 222: 안내·오류 문구를 화면 읽기에 알린다
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }

        val examples = AvoidIngredients.visibleExamples(draft)
        if (examples.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = AvoidIngredients.EXAMPLES_TITLE,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = FreshKitchenColors.TextMuted,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .semantics { heading() },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    examples.forEach { name ->
                        AssistChip(
                            onClick = { onAddExample(name) },
                            enabled = enabled,
                            label = { Text(name) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = FreshKitchenColors.SurfaceWhite,
                                labelColor = FreshKitchenColors.TextSecondary,
                                leadingIconContentColor = FreshKitchenColors.Primary,
                            ),
                            shape = FreshKitchenShapes.Pill,
                        )
                    }
                }
            }
        }

        if (lastUpdated != null) {
            Text(
                text = lastUpdated,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}
