package com.fridge.manager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lightbulb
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
) {
    val clipboard = LocalClipboardManager.current
    var expandedByUser by rememberSaveable { mutableStateOf(false) }
    var confirmSkip by remember { mutableStateOf(false) }
    // 붙여 넣은 내용·대기 중인 품목·안내 문구가 있으면 접혀 있지 않게 한다
    val expanded = expandedByUser ||
        draft.importText.isNotBlank() ||
        draft.importQueue.isNotEmpty() ||
        draft.importError != null
    val importCategories = categories.map { ImportCategory(it.code, it.name) }
    val importLocations = locations.map { ImportLocation(it.id, it.name, it.fullPath) }

    fun fillFrom(text: String) {
        try {
            val items = AiItemImport.parse(text)
                .map { AiItemImport.resolve(it, importCategories, importLocations) }
            draft.loadImports(items)
        } catch (err: AiItemImportException) {
            draft.importNotice = null
            draft.importError = err.message
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = FreshKitchenColors.PrimarySoft,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expandedByUser = !expanded },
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
                        text = "ChatGPT·Claude·Gemini에 사진을 보여 주고 받은 답을 붙여 넣으세요.",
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

            draft.importNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = FreshKitchenColors.Primary,
                )
            }

            if (draft.importQueue.isNotEmpty()) {
                // Phase 88: 건너뛰기는 지금 입력 중인 품목을 버린다 → 그 품목 옆에 `이 품목 건너뛰기`로 둔다
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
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
                        text = "① 프롬프트를 복사해 AI 앱에 붙여 넣고, 재료 사진과 유통기한 사진을 함께 보내세요.\n" +
                            "② AI의 답을 복사해 아래에 붙여 넣고 '내용 채우기'를 누르세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextSecondary,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(
                                    AnnotatedString(
                                        AiItemImport.buildPrompt(importCategories, importLocations),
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
