package com.fridge.manager.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fridge.manager.ui.theme.FreshKitchenColors

/**
 * Phase 84: `저장된 목록 보기`(오프라인·점검 중 진입) 동안 메인 화면 위에 보여 주는 연결 상태 배너.
 * 재고 화면의 동기화 실패 배너와 같은 모양(주의 색 배경 + 아이콘 + `다시 시도`)을 쓴다.
 */
@Composable
fun ConnectionStatusBanner(
    text: String,
    retryEnabled: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    // Phase 138: 사용 중 오프라인 띠는 `다시 시도` 없이 얇게
    showRetry: Boolean = true,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = FreshKitchenColors.TodayBg,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = if (showRetry) 10.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = FreshKitchenColors.TodayText,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            if (showRetry) {
                TextButton(
                    onClick = onRetry,
                    enabled = retryEnabled,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "다시 시도",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (retryEnabled) FreshKitchenColors.Primary else FreshKitchenColors.TextMuted,
                    )
                }
            }
        }
    }
}
