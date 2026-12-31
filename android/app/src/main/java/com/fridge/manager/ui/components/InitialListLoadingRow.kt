package com.fridge.manager.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fridge.manager.ui.main.InitialListLoading
import com.fridge.manager.ui.theme.FreshKitchenColors

/**
 * Phase 253: 목록을 아직 한 번도 읽지 않았을 때 `비어 있어요` 대신 보이는 조용한 안내(작은 진행 표시 + 글).
 * 읽기 전에 빈 화면 안내가 잠깐 보였다가 목록으로 바뀌던 깜빡임을 없앤다.
 */
@Composable
fun InitialListLoadingRow(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 40.dp)
            // 상태 글이라 화면 낭독기가 바뀔 때 읽는다(진행 표시는 장식)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = FreshKitchenColors.TextMuted,
        )
        Text(
            text = InitialListLoading.TEXT,
            style = MaterialTheme.typography.bodyMedium,
            color = FreshKitchenColors.TextSecondary,
        )
    }
}
