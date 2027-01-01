package com.fridge.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import java.util.Locale

@Composable
fun DiagnosticErrorBannerCard(
    event: DiagnosticEvent,
    onRetry: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onCopied: () -> Unit = {},
    showBadge: Boolean = true, // Phase 115: 정상적인 결과(메뉴 없음·한도 등)는 `HTTP 4xx` 배지 없이
) {
    val clipboard = LocalClipboardManager.current

    Surface(
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.ExpiredBg.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, FreshKitchenColors.ExpiredText.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = FreshKitchenColors.ExpiredText,
                        modifier = Modifier.size(18.dp),
                    )
                    if (showBadge) {
                        Surface(
                            shape = FreshKitchenShapes.Pill,
                            color = FreshKitchenColors.ExpiredText,
                        ) {
                            Text(
                                text = event.badgeLabel(),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                    event.elapsedMs?.let { ms ->
                        Text(
                            text = "${String.format(Locale.ROOT, "%.1f", ms / 1000.0)}초",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextSecondary,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    // Phase 269: 크기 지정(28dp)을 빼 기본 48dp 누름 영역을 쓴다(아이콘만 작게)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "닫기",
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Text(
                text = event.summary,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = FreshKitchenColors.TextPrimary,
            )

            val metaLines = buildList {
                if (!event.serverErrorCode.isNullOrBlank()) add("코드: ${event.serverErrorCode}")
                if (!event.stage.isNullOrBlank()) add("단계: ${event.stage}")
                if (!event.model.isNullOrBlank()) add("모델: ${event.model}")
                if (!event.errorType.isNullOrBlank()) add("예외: ${event.errorType}")
                if (!event.requestId.isNullOrBlank()) add("ID: ${event.requestId}")
            }
            if (metaLines.isNotEmpty() || !event.hint.isNullOrBlank()) {
                Surface(
                    shape = FreshKitchenShapes.Control,
                    color = FreshKitchenColors.SurfaceWhite,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (metaLines.isNotEmpty()) {
                            Text(
                                text = metaLines.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = FreshKitchenColors.TextSecondary,
                            )
                        }
                        if (!event.hint.isNullOrBlank()) {
                            Text(
                                text = event.hint,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = FreshKitchenColors.TextMuted,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(event.formatReport()))
                        onCopied()
                    },
                    shape = FreshKitchenShapes.Control,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("진단 정보 복사")
                }
                if (onRetry != null) {
                    Button(
                        onClick = onRetry,
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FreshKitchenColors.Primary,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("다시 시도")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticLogBottomSheet(
    events: List<DiagnosticEvent>,
    isSending: Boolean = false,
    onSendToServer: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onCopied: (String) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    // Phase 114: `비우기` 는 되돌릴 수 없어 확인 창을 먼저 띄운다(회전에도 유지)
    var showClearConfirm by rememberSaveable { mutableStateOf(false) }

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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BugReport,
                        contentDescription = null,
                        tint = FreshKitchenColors.Primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column {
                        Text(
                            text = "진단 · 오류 로그",
                            style = MaterialTheme.typography.titleLarge,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = "최근 발생한 API·AI 오류 ${events.size}건 (복사해 공유 가능)",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                }
                if (events.isNotEmpty()) {
                    TextButton(onClick = { showClearConfirm = true }) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(2.dp))
                        Text("비우기")
                    }
                }
            }

            if (events.isEmpty()) {
                Surface(
                    shape = FreshKitchenShapes.Control,
                    color = FreshKitchenColors.SurfaceMuted,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "현재 기록된 오류 로그가 없어요. AI 메뉴 추천이나 서버 요청 중 오류가 발생하면 원인·소요 시간·요청 ID가 이곳에 자동 기록돼요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (onSendToServer != null) {
                        Button(
                            onClick = onSendToServer,
                            enabled = !isSending,
                            shape = FreshKitchenShapes.Control,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = FreshKitchenColors.Primary,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudUpload,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (isSending) "전송 중..." else "서버로 전송")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val allText = events.joinToString("\n\n---\n\n") { it.formatReport() }
                            clipboard.setText(AnnotatedString(allText))
                            onCopied("전체 오류 로그 ${events.size}건을 복사했어요.")
                        },
                        shape = FreshKitchenShapes.Control,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("전체 복사")
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(events, key = { it.id }) { ev ->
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
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Surface(
                                            shape = FreshKitchenShapes.Pill,
                                            color = FreshKitchenColors.ExpiredText,
                                        ) {
                                            Text(
                                                text = ev.badgeLabel(),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                        Text(
                                            text = ev.timestamp,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = FreshKitchenColors.TextMuted,
                                        )
                                        ev.elapsedMs?.let { ms ->
                                            Text(
                                                text = "${String.format(Locale.ROOT, "%.1f", ms / 1000.0)}초",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = FreshKitchenColors.TextSecondary,
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            clipboard.setText(AnnotatedString(ev.formatReport()))
                                            onCopied("진단 로그를 클립보드에 복사했어요.")
                                        },
                                        // Phase 269: 크기 지정(28dp)을 빼 기본 48dp 누름 영역을 쓴다(아이콘만 작게)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.ContentCopy,
                                            contentDescription = "복사",
                                            tint = FreshKitchenColors.Primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = "${ev.method} ${ev.path}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = FreshKitchenColors.TextSecondary,
                                )
                                Text(
                                    text = ev.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FreshKitchenColors.TextPrimary,
                                )
                                val detailLine = listOfNotNull(
                                    ev.serverErrorCode?.let { "code=$it" },
                                    ev.stage?.let { "stage=$it" },
                                    ev.requestId?.let { "req=$it" },
                                ).joinToString(" · ")
                                if (detailLine.isNotEmpty()) {
                                    Text(
                                        text = detailLine,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = FreshKitchenColors.TextMuted,
                                    )
                                }
                                if (!ev.hint.isNullOrBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = ev.hint,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = FreshKitchenColors.TextMuted,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = FreshKitchenColors.SurfaceWhite,
            title = { Text("진단 기록을 비울까요?") },
            text = { Text("이 기기에 쌓인 오류 기록 ${events.size}건을 지울까요? 되돌릴 수 없어요.") },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        onClear()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.ExpiredText,
                    ),
                ) {
                    Text("비우기")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("취소")
                }
            },
        )
    }
}
