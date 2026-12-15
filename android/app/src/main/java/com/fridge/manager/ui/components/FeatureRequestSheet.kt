package com.fridge.manager.ui.components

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lightbulb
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.feedback.FeedbackDraft
import com.fridge.manager.domain.model.FeatureRequestItem
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

private val FeedbackCategories = listOf(
    "FEATURE" to "기능 제안",
    "UI" to "화면 개선",
    "BUG" to "불편·버그",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeatureRequestBottomSheet(
    items: List<FeatureRequestItem>,
    isSubmitting: Boolean,
    onRefresh: () -> Unit,
    /** Phase 82: 성공했을 때만 마지막 인자(onSuccess)를 불러 입력란을 비운다. */
    onSubmit: (category: String, title: String, content: String, onSuccess: () -> Unit) -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var category by remember { mutableStateOf("FEATURE") }
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        onRefresh()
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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lightbulb,
                    contentDescription = null,
                    tint = FreshKitchenColors.Primary,
                    modifier = Modifier.size(22.dp),
                )
                Column {
                    Text(
                        text = "기능 제안 · 개발 메모",
                        style = MaterialTheme.typography.titleLarge,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    Text(
                        text = "필요한 기능을 적어 올리면 PC에서 바로 확인해 개발할 수 있어요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeedbackCategories.forEach { (code, label) ->
                    val selected = category == code
                    FilterChip(
                        selected = selected,
                        onClick = { category = code },
                        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FreshKitchenColors.PrimarySoft,
                            selectedLabelColor = FreshKitchenColors.Primary,
                        ),
                    )
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { if (it.length <= 120) title = it },
                label = { Text("제목 (예: 바코드 스캔 등록)") },
                singleLine = true,
                shape = FreshKitchenShapes.Control,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = content,
                onValueChange = { if (it.length <= 2000) content = it },
                label = { Text("원하는 동작이나 불편한 점을 편하게 적어주세요") },
                minLines = 3,
                maxLines = 5,
                shape = FreshKitchenShapes.Control,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    val trimmedTitle = title.trim()
                    val trimmedContent = content.trim()
                    if (trimmedTitle.isNotEmpty() && trimmedContent.isNotEmpty()) {
                        onSubmit(category, trimmedTitle, trimmedContent) {
                            // Phase 82: 실패(429·네트워크)하면 쓴 글을 남긴다. 기다리는 사이 고친 글도 지우지 않는다.
                            if (FeedbackDraft.shouldClearAfterSuccess(title, content, trimmedTitle, trimmedContent)) {
                                title = ""
                                content = ""
                            }
                        }
                    }
                },
                enabled = !isSubmitting && title.isNotBlank() && content.isNotBlank(),
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = Color.White,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Send,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(if (isSubmitting) "올리는 중..." else "서버로 올리기")
            }

            if (items.isNotEmpty()) {
                Text(
                    text = "올린 메모 (${items.size}건)",
                    style = MaterialTheme.typography.labelLarge,
                    color = FreshKitchenColors.TextSecondary,
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        val (statusLabel, statusBg, statusFg) = when (item.status) {
                            "DONE" -> Triple("완료", FreshKitchenColors.SafeBg, FreshKitchenColors.SafeText)
                            "IN_PROGRESS" -> Triple("진행 중", FreshKitchenColors.PrimarySoft, FreshKitchenColors.Primary)
                            else -> Triple("접수됨", FreshKitchenColors.TodayBg, FreshKitchenColors.TodayText)
                        }
                        val catLabel = FeedbackCategories.firstOrNull { it.first == item.category }?.second ?: item.category

                        Surface(
                            shape = FreshKitchenShapes.Control,
                            color = FreshKitchenColors.SurfaceMuted,
                            border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Surface(shape = FreshKitchenShapes.Pill, color = statusBg) {
                                            Text(
                                                text = statusLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = statusFg,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                        Text(
                                            text = "$catLabel · #${item.id}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = FreshKitchenColors.TextMuted,
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDelete(item.id) },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = "삭제",
                                            tint = FreshKitchenColors.TextMuted,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                                Text(
                                    text = item.content,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FreshKitchenColors.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
