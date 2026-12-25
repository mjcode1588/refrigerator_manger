package com.fridge.manager.ui.screens

import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.fridge.manager.ui.main.DiscardedNamesSummary
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.model.MonthlyItemStats
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.main.PastMonthStatsState
import com.fridge.manager.ui.main.StatsMonthNavigation
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes
import java.time.YearMonth
import java.time.format.DateTimeParseException

/**
 * Phase 16 월간 소비 리포트 카드. Phase 155: 제목 위에 `◀ 지난 달 · 다음 달 ▶`.
 * 이번 달은 [currentStats](기존 새로고침 결과), 지난 달은 `?month=` 로 받은 [pastMonthStats] 를 보여 준다.
 * 다음 달은 이번 달에서 꺼지고, 지난 달은 24달 전까지 간다.
 */
@Composable
internal fun MonthlyReportCard(
    currentStats: MonthlyItemStats,
    selectedMonthText: String?,
    onSelectMonth: (String?) -> Unit,
    householdId: Long?,
    pastMonthStats: PastMonthStatsState,
    onLoadPastMonthStats: (YearMonth, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = try {
        YearMonth.parse(currentStats.month)
    } catch (e: DateTimeParseException) {
        YearMonth.now(CalculateDDayUseCase.KST_ZONE)
    }
    val selected = StatsMonthNavigation.restore(selectedMonthText, current)
    val isCurrent = StatsMonthNavigation.isCurrent(selected, current)
    val monthParam = StatsMonthNavigation.queryParam(selected)
    val pastState = pastMonthStats.forMonth(householdId, monthParam)
    LaunchedEffect(householdId, monthParam, isCurrent) {
        if (!isCurrent) onLoadPastMonthStats(selected, false)
    }
    val shownStats: MonthlyItemStats? = when {
        isCurrent -> currentStats
        pastState is PastMonthStatsState.Loaded -> pastState.stats
        else -> null
    }

    Surface(
        modifier = modifier,
        shape = FreshKitchenShapes.Card,
        color = FreshKitchenColors.SurfaceWhite,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        val prev = StatsMonthNavigation.prev(selected, current)
                        onSelectMonth(StatsMonthNavigation.queryParam(prev))
                    },
                    enabled = StatsMonthNavigation.canGoPrev(selected, current),
                    modifier = Modifier.semantics { contentDescription = StatsMonthNavigation.PREV_DESCRIPTION },
                ) { Text(StatsMonthNavigation.PREV_LABEL) }
                TextButton(
                    onClick = {
                        val next = StatsMonthNavigation.next(selected, current)
                        onSelectMonth(
                            if (StatsMonthNavigation.isCurrent(next, current)) null else StatsMonthNavigation.queryParam(next),
                        )
                    },
                    enabled = StatsMonthNavigation.canGoNext(selected, current),
                    modifier = Modifier.semantics { contentDescription = StatsMonthNavigation.NEXT_DESCRIPTION },
                ) { Text(StatsMonthNavigation.NEXT_LABEL) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = StatsMonthNavigation.title(shownStats?.month ?: monthParam),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = FreshKitchenColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                if (shownStats != null) ConsumptionRatePill(shownStats.consumptionRatePercent)
            }

            when {
                shownStats != null -> MonthlyCounts(shownStats)
                pastState is PastMonthStatsState.Failed -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = StatsMonthNavigation.ERROR_TEXT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onLoadPastMonthStats(selected, true) }) {
                        Text(StatsMonthNavigation.RETRY_LABEL)
                    }
                }
                else -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = FreshKitchenColors.Primary,
                    )
                    Text(
                        text = StatsMonthNavigation.LOADING_TEXT,
                        style = MaterialTheme.typography.bodySmall,
                        color = FreshKitchenColors.TextMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConsumptionRatePill(ratePercent: Int?) {
    val good = ratePercent != null && ratePercent >= 80
    Surface(
        shape = FreshKitchenShapes.Pill,
        color = if (good) FreshKitchenColors.SafeBg else FreshKitchenColors.PrimarySoft,
    ) {
        Text(
            text = ratePercent?.let { "소비율 $it%" } ?: "집계 전",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (good) FreshKitchenColors.SafeText else FreshKitchenColors.Primary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun MonthlyCounts(stats: MonthlyItemStats) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "소비 완료",
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextMuted,
            )
            Text(
                text = "${stats.consumedCount}건",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "폐기",
                style = MaterialTheme.typography.labelSmall,
                color = FreshKitchenColors.TextMuted,
            )
            Text(
                text = "${stats.discardedCount}건",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (stats.discardedCount > 0) FreshKitchenColors.ExpiredText else FreshKitchenColors.TextPrimary,
            )
        }
    }
    // Phase 212: 무엇을 버렸는지 — 달이 바뀌면 접는다
    if (DiscardedNamesSummary.canShow(stats.discardedNames)) {
        var expanded by rememberSaveable(stats.month) { mutableStateOf(false) }
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                text = if (expanded) DiscardedNamesSummary.HIDE else DiscardedNamesSummary.SHOW,
                color = FreshKitchenColors.Primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = DiscardedNamesSummary.TITLE,
                    style = MaterialTheme.typography.labelSmall,
                    color = FreshKitchenColors.TextMuted,
                )
                Text(
                    text = DiscardedNamesSummary.lines(stats.discardedNames, stats.discardedCount).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = FreshKitchenColors.TextPrimary,
                )
            }
        }
    }
}
