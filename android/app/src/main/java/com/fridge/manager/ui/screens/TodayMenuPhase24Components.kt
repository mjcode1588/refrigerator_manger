package com.fridge.manager.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.menu.AiProviderPreference
import com.fridge.manager.domain.menu.AiQuotaStatus
import com.fridge.manager.domain.menu.AiUsageLogic
import com.fridge.manager.domain.model.AiQuotaBucket
import com.fridge.manager.domain.model.AiUsageOverview
import com.fridge.manager.domain.model.AiUsageRun
import com.fridge.manager.domain.model.AiUsageSummary
import com.fridge.manager.domain.model.FreeQuotaExhaustedNotice
import com.fridge.manager.ui.components.FreshSheetDragHandle
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

/** 상태 칩 색상: AVAILABLE 그린 / LOW 앰버 / EXHAUSTED 레드 / UNCONFIGURED 그레이. */
internal fun quotaStatusColors(status: AiQuotaStatus): Pair<Color, Color> = when (status) {
    AiQuotaStatus.AVAILABLE -> FreshKitchenColors.SafeBg to FreshKitchenColors.SafeText
    AiQuotaStatus.LOW -> FreshKitchenColors.ExpiringBg to FreshKitchenColors.ExpiringText
    AiQuotaStatus.EXHAUSTED -> FreshKitchenColors.ExpiredBg to FreshKitchenColors.ExpiredText
    AiQuotaStatus.UNCONFIGURED -> FreshKitchenColors.NoneBg to FreshKitchenColors.NoneText
}

@Composable
internal fun QuotaStatusChip(status: AiQuotaStatus) {
    val (bg, fg) = quotaStatusColors(status)
    Surface(shape = FreshKitchenShapes.Pill, color = bg) {
        Text(
            text = status.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun QuotaProgressBar(fraction: Float, status: AiQuotaStatus) {
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(FreshKitchenShapes.Pill),
        color = quotaStatusColors(status).second,
        trackColor = FreshKitchenColors.SurfaceMuted,
        strokeCap = StrokeCap.Round,
        drawStopIndicator = {},
    )
}

// -------------------------------------------------------------------------
// 상세 관리 바텀시트
// -------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiUsageDetailBottomSheet(
    usage: AiUsageOverview?,
    fallbackQuotas: List<AiQuotaBucket>,
    strictFreeTierGuard: Boolean,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val quotas = usage?.quotas?.takeIf { it.isNotEmpty() } ?: fallbackQuotas
    val guard = usage?.strictFreeTierGuard ?: strictFreeTierGuard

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
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "무료 AI 사용량",
                        style = MaterialTheme.typography.titleMedium,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    val earliest = AiUsageLogic.formatResetKst(usage?.resetsAt ?: AiUsageLogic.earliestResetAt(quotas))
                    if (earliest != null) {
                        Text(
                            text = "가장 빠른 초기화: $earliest",
                            style = MaterialTheme.typography.labelSmall,
                            color = FreshKitchenColors.TextMuted,
                        )
                    }
                }
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = FreshKitchenColors.Primary,
                    )
                } else {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "사용량 새로고침")
                    }
                }
            }

            if (guard) {
                Surface(shape = FreshKitchenShapes.Control, color = FreshKitchenColors.PrimarySoft) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = null,
                            tint = FreshKitchenColors.Primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "무료 한도를 넘는 호출은 자동 차단돼요. 유료 과금이 발생하지 않도록 한도의 90%에서 멈춰요.",
                            style = MaterialTheme.typography.bodySmall,
                            color = FreshKitchenColors.TextPrimary,
                        )
                    }
                }
            }

            if (quotas.isEmpty()) {
                Text(
                    text = if (isLoading) "사용량을 불러오는 중이에요..." else "서버에서 무료 AI 사용량 정보를 아직 제공하지 않아요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }

            quotas.forEach { bucket -> QuotaBucketDetailCard(bucket) }

            HorizontalDivider(color = FreshKitchenColors.BorderSubtle)

            Text(
                text = "최근 실행 내역",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
            )
            val runs = usage?.recentRuns.orEmpty()
            if (runs.isEmpty()) {
                Text(
                    text = "우리집의 AI 추천 사용 기록이 아직 없어요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            } else {
                runs.forEach { run -> RecentRunRow(run) }
            }
        }
    }
}

@Composable
private fun QuotaBucketDetailCard(bucket: AiQuotaBucket) {
    val status = AiUsageLogic.resolveStatus(bucket)
    Surface(
        shape = FreshKitchenShapes.Control,
        color = FreshKitchenColors.SurfaceSubtle,
        border = BorderStroke(1.dp, FreshKitchenColors.BorderSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bucket.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                    )
                    Text(
                        text = "${bucket.modelName} · ${AiUsageLogic.bucketRoleLabel(bucket.bucket)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
                QuotaStatusChip(status)
            }

            if (status == AiQuotaStatus.UNCONFIGURED) {
                Text(
                    text = AiUsageLogic.unconfiguredGuide(bucket.bucket),
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextSecondary,
                )
                return@Column
            }

            UsageLine(
                text = AiUsageLogic.tokenProgressText(bucket),
                fraction = AiUsageLogic.progressFraction(bucket.tokensUsed, bucket.tokenLimit),
                status = status,
            )
            AiUsageLogic.requestProgressText(bucket)?.let { text ->
                UsageLine(
                    text = text,
                    fraction = AiUsageLogic.progressFraction(bucket.requestsUsed.toLong(), bucket.requestLimit?.toLong()),
                    status = status,
                )
            }
            AiUsageLogic.searchProgressText(bucket)?.let { text ->
                val searchStatus = if (bucket.searchesRemaining <= 0) AiQuotaStatus.EXHAUSTED else status
                UsageLine(
                    text = text,
                    fraction = AiUsageLogic.progressFraction(bucket.searchesUsed.toLong(), bucket.searchLimit.toLong()),
                    status = searchStatus,
                )
            }
            AiUsageLogic.formatResetKst(bucket.resetsAt)?.let { reset ->
                Text(
                    text = reset,
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }
        }
    }
}

@Composable
private fun UsageLine(text: String, fraction: Float, status: AiQuotaStatus) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = FreshKitchenColors.TextSecondary,
        )
        QuotaProgressBar(fraction = fraction, status = status)
    }
}

@Composable
private fun RecentRunRow(run: AiUsageRun) {
    val summary = run.usageSummary
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = AiUsageLogic.formatRunTimeKst(run.createdAt),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = FreshKitchenColors.TextPrimary,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = listOfNotNull(
                    run.requestedByNickname?.takeIf { it.isNotBlank() },
                    AiProviderPreference.fromWire(run.providerPreference).label,
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextMuted,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when (run.status) {
                    "SUCCEEDED" -> "완료"
                    "FAILED" -> "실패"
                    "RUNNING" -> "진행 중"
                    else -> run.status
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (run.status == "FAILED") FreshKitchenColors.ExpiredText else FreshKitchenColors.TextSecondary,
            )
        }
        Text(
            text = "${AiUsageLogic.formatNumber(summary.totalTokens)} 토큰 · 검색 ${summary.searchCalls}회" +
                summary.modelsUsed.takeIf { it.isNotEmpty() }?.let { " · ${it.joinToString(", ")}" }.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = FreshKitchenColors.TextSecondary,
        )
    }
}

// -------------------------------------------------------------------------
// 조건 카드: AI 엔진 선호 선택
// -------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiProviderPreferenceSelector(
    selected: AiProviderPreference,
    quotas: List<AiQuotaBucket>,
    enabled: Boolean,
    onSelect: (AiProviderPreference) -> Unit,
    // Phase 269: 설정 시트(`AI 추천 방식`)에서는 시트 제목이 있어 이 줄을 숨긴다(`null`)
    title: String? = "AI 엔진",
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = FreshKitchenColors.TextPrimary,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AiProviderPreference.entries.forEach { pref ->
                val optionEnabled = enabled && AiUsageLogic.isPreferenceEnabled(pref, quotas)
                FilterChip(
                    selected = pref == selected,
                    onClick = { onSelect(pref) },
                    enabled = optionEnabled,
                    label = { Text(pref.label, style = MaterialTheme.typography.labelSmall) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = FreshKitchenColors.TextPrimary,
                        selectedLabelColor = FreshKitchenColors.SurfaceWhite,
                        containerColor = FreshKitchenColors.SurfaceMuted,
                        labelColor = FreshKitchenColors.TextSecondary,
                    ),
                    border = null,
                )
            }
        }
        val selectedUsable = AiUsageLogic.isPreferenceEnabled(selected, quotas)
        Text(
            text = if (selectedUsable) {
                selected.description
            } else {
                "선택한 엔진의 무료 한도가 없어 서버가 다른 무료 엔진으로 자동 전환해요."
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (selectedUsable) FreshKitchenColors.TextMuted else FreshKitchenColors.ExpiringText,
        )
    }
}

// -------------------------------------------------------------------------
// 429 AI_FREE_QUOTA_EXHAUSTED 전용 안내 카드
// -------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FreeQuotaExhaustedCard(
    notice: FreeQuotaExhaustedNotice,
    quotas: List<AiQuotaBucket>,
    currentPreference: AiProviderPreference,
    actionsEnabled: Boolean,
    onTryWithPreference: (AiProviderPreference) -> Unit,
    onOpenUsage: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val alternatives = AiUsageLogic.alternativePreferences(currentPreference, quotas)
    val labelByBucket = quotas.associate { it.bucket to it.label }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
        border = BorderStroke(1.dp, FreshKitchenColors.ExpiredBg),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Outlined.HourglassEmpty,
                    contentDescription = null,
                    tint = FreshKitchenColors.ExpiredText,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "무료 AI 사용량이 모두 소진되었어요",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = FreshKitchenColors.TextPrimary,
                        // Phase 222: 안내가 뜨면 낭독기가 읽는다
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    AiUsageLogic.formatResetKst(notice.resetsAt)?.let { reset ->
                        Text(
                            text = "다음 이용 가능: $reset",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = FreshKitchenColors.ExpiredText,
                        )
                    }
                }
                // Phase 130: 버튼은 기본 48dp 누름 영역, 아이콘만 작게
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "닫기",
                        tint = FreshKitchenColors.TextMuted,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Surface(shape = FreshKitchenShapes.Control, color = FreshKitchenColors.SafeBg) {
                Text(
                    text = "오늘 추천 횟수는 차감되지 않았어요.",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = FreshKitchenColors.SafeText,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }

            Text(
                text = "유료 과금을 막기 위해 무료 한도를 넘는 AI 호출은 자동으로 차단돼요. 초기화 이후 다시 시도해 주세요.",
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextSecondary,
            )

            if (notice.exhaustedBuckets.isNotEmpty()) {
                Text(
                    text = "소진된 버킷: " + notice.exhaustedBuckets.joinToString(", ") { labelByBucket[it] ?: it },
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }

            if (alternatives.isNotEmpty()) {
                Text(
                    text = "아직 남아 있는 다른 AI 엔진으로 시도해 볼 수 있어요",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = FreshKitchenColors.TextPrimary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    alternatives.forEach { pref ->
                        OutlinedButton(
                            onClick = { onTryWithPreference(pref) },
                            enabled = actionsEnabled,
                            shape = FreshKitchenShapes.Pill,
                            border = BorderStroke(1.dp, FreshKitchenColors.Primary),
                        ) {
                            Text("${pref.label}로 다시 추천", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            } else {
                Text(
                    text = "지금은 사용할 수 있는 무료 AI 엔진이 없어요. 서버 관리자는 무료 한도·API 키 설정을 확인해 주세요.",
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }

            Button(
                onClick = onOpenUsage,
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.PrimarySoft,
                    contentColor = FreshKitchenColors.Primary,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.DataUsage, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("무료 AI 사용량 자세히 보기")
            }
        }
    }
}

@Composable
internal fun AiUsageHeaderButton(onClick: () -> Unit) {
    Box {
        // Phase 94: 터치 영역 48dp
        IconButton(onClick = onClick, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(
                imageVector = Icons.Outlined.DataUsage,
                contentDescription = "무료 AI 사용량",
                tint = FreshKitchenColors.TextSecondary,
            )
        }
    }
}
