package com.fridge.manager.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fridge.manager.BuildConfig
import com.fridge.manager.core.diagnostics.DiagnosticEvent
import com.fridge.manager.core.diagnostics.ServerConnectionState
import com.fridge.manager.ui.components.DiagnosticLogBottomSheet
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenMotion
import com.fridge.manager.ui.theme.FreshKitchenShapes

/**
 * 로그인 여부와 별개로 앱 최초 진입 시 서버 연결 상태(/api/v1/health)를 확인하는 런치 게이트 화면.
 * - 연결 중: 브랜드 엠블럼 + 깔끔한 스피너 + 실시간 연결 상태 칩
 * - 연결 실패: 실패 원인 배지 + 자동 기록된 진단 로그 요약 + 다시 연결하기 + 오류 로그 상세 시트
 */
@Composable
fun LaunchConnectionGateScreen(
    state: ServerConnectionState,
    diagnosticLogs: List<DiagnosticEvent>,
    onRetry: () -> Unit,
    onClearLogs: () -> Unit,
    onCopiedLogMessage: (String) -> Unit,
    // Phase 240: 바깥 Scaffold 가 주는 시스템 바 여백. 배경은 화면 끝까지 칠하고 내용만 이만큼 안쪽에 둔다
    contentPadding: PaddingValues,
    // Phase 84: 로그인·가구 정보가 있고 강제 업데이트가 아니면 저장된 목록으로 들어갈 수 있다
    canOpenSavedList: Boolean = false,
    onOpenSavedList: () -> Unit = {},
) {
    var showDiagnosticSheet by remember { mutableStateOf(false) }

    Crossfade(
        targetState = state is ServerConnectionState.Failed,
        animationSpec = tween(
            durationMillis = FreshKitchenMotion.StandardMs,
            easing = FreshKitchenMotion.EnterEasing,
        ),
        label = "launch_gate_state_transition",
    ) { isFailed ->
        if (isFailed && state is ServerConnectionState.Failed) {
            LaunchConnectionFailedContent(
                state = state,
                contentPadding = contentPadding,
                logCount = diagnosticLogs.size,
                onRetry = onRetry,
                onOpenLogs = { showDiagnosticSheet = true },
                canOpenSavedList = canOpenSavedList,
                onOpenSavedList = onOpenSavedList,
            )
        } else {
            val checkingState = state as? ServerConnectionState.Checking
                ?: ServerConnectionState.Checking()
            LaunchConnectionCheckingContent(state = checkingState, contentPadding = contentPadding)
        }
    }

    if (showDiagnosticSheet) {
        DiagnosticLogBottomSheet(
            events = diagnosticLogs,
            isSending = false,
            onSendToServer = null,
            onDismiss = { showDiagnosticSheet = false },
            onClear = onClearLogs,
            onCopied = onCopiedLogMessage,
        )
    }
}

@Composable
private fun LaunchConnectionCheckingContent(
    state: ServerConnectionState.Checking,
    contentPadding: PaddingValues,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "launch_dot_pulse")
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "launch_dot_alpha",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.SurfaceWhite)
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            .padding(horizontal = 24.dp, vertical = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = FreshKitchenColors.PrimarySoft,
                modifier = Modifier.size(76.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Kitchen,
                        contentDescription = null,
                        tint = FreshKitchenColors.Primary,
                        modifier = Modifier.size(38.dp),
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Text(
                text = "우리집 냉장고",
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                ),
                color = FreshKitchenColors.TextPrimary,
            )

            Spacer(Modifier.height(6.dp))

            Text(
                text = "우리 가족 식재료 관리",
                style = MaterialTheme.typography.bodyMedium,
                color = FreshKitchenColors.TextMuted,
            )

            Spacer(Modifier.height(48.dp))

            CircularProgressIndicator(
                modifier = Modifier.size(34.dp),
                color = FreshKitchenColors.Primary,
                trackColor = FreshKitchenColors.PrimarySoft,
                strokeWidth = 3.dp,
            )

            Spacer(Modifier.height(20.dp))

            Text(
                text = "서버와 연결하고 있어요...",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = FreshKitchenColors.TextPrimary,
            )

            Spacer(Modifier.height(6.dp))

            Text(
                text = "잠시만 기다려 주세요",
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextMuted,
            )

            Spacer(Modifier.height(20.dp))

            Surface(
                shape = FreshKitchenShapes.Pill,
                color = FreshKitchenColors.SurfaceMuted,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .alpha(dotAlpha)
                            .clip(CircleShape)
                            .background(FreshKitchenColors.Primary),
                    )
                    Text(
                        text = state.stepLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = FreshKitchenColors.TextSecondary,
                    )
                }
            }
        }

        Text(
            text = "v${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.labelSmall,
            color = FreshKitchenColors.TextMuted,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun LaunchConnectionFailedContent(
    state: ServerConnectionState.Failed,
    contentPadding: PaddingValues,
    logCount: Int,
    onRetry: () -> Unit,
    onOpenLogs: () -> Unit,
    canOpenSavedList: Boolean,
    onOpenSavedList: () -> Unit,
) {
    val badgeBg = if (state.isMaintenance) FreshKitchenColors.TodayBg else FreshKitchenColors.ExpiredBg
    val badgeText = if (state.isMaintenance) FreshKitchenColors.TodayText else FreshKitchenColors.ExpiredText

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FreshKitchenColors.CanvasBackground)
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = badgeBg,
                    modifier = Modifier.size(64.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.CloudOff,
                            contentDescription = null,
                            tint = badgeText,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }

                Spacer(Modifier.height(18.dp))

                Text(
                    text = state.title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.3).sp,
                    ),
                    color = FreshKitchenColors.TextPrimary,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(6.dp))

                Text(
                    text = if (canOpenSavedList) {
                        "연결되면 자동으로 다시 확인해요. 그동안 기기에 저장된 목록을 볼 수 있어요."
                    } else {
                        "우리집 냉장고 서버 연결을 확인한 뒤 시작할 수 있어요."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextSecondary,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(24.dp))

                Surface(
                    shape = FreshKitchenShapes.Card,
                    color = FreshKitchenColors.SurfaceWhite,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = FreshKitchenShapes.Pill,
                                color = badgeBg,
                            ) {
                                Text(
                                    text = state.badge,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = badgeText,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }

                            Surface(
                                shape = FreshKitchenShapes.Pill,
                                color = FreshKitchenColors.SurfaceMuted,
                            ) {
                                Text(
                                    text = "자동 기록됨",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FreshKitchenColors.TextMuted,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }

                        Text(
                            text = state.detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = FreshKitchenColors.TextPrimary,
                        )

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = FreshKitchenColors.SurfaceSubtle,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = state.logPreview,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 16.sp,
                                ),
                                color = FreshKitchenColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onRetry,
                    shape = FreshKitchenShapes.Control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FreshKitchenColors.Primary,
                        contentColor = FreshKitchenColors.SurfaceWhite,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "다시 연결하기",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }

                if (canOpenSavedList) {
                    // Phase 84: 오프라인·점검 중에도 저장된 목록으로 들어간다(연결 상태는 상단 배너로 안내)
                    OutlinedButton(
                        onClick = onOpenSavedList,
                        shape = FreshKitchenShapes.Control,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = FreshKitchenColors.Primary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Inventory2,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "저장된 목록 보기",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }

                TextButton(
                    onClick = onOpenLogs,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BugReport,
                        contentDescription = null,
                        tint = FreshKitchenColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (logCount > 0) "오류 로그 자세히 보기 ($logCount)" else "오류 로그 자세히 보기",
                        style = MaterialTheme.typography.labelLarge,
                        color = FreshKitchenColors.TextSecondary,
                    )
                }

                Text(
                    text = "v${BuildConfig.VERSION_NAME} · 시도 ${state.attempt}회",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }
        }
    }
}
