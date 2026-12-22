package com.fridge.manager.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fridge.manager.ui.main.BulkImport
import com.fridge.manager.ui.main.BulkImportRow
import com.fridge.manager.ui.theme.FreshKitchenColors

/** Phase 170: `AI가 찾은 N개 한 번에 등록` 바텀시트 내용. */
@Composable
fun BulkImportSheetContent(
    rows: List<BulkImportRow>,
    selected: Set<Int>,
    progress: Pair<Int, Int>?,
    hasPhoto: Boolean,
    error: String?,
    onToggle: (Int) -> Unit,
    onRegister: () -> Unit,
    onReviewOneByOne: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = progress != null
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "AI가 찾은 ${rows.size}개 한 번에 등록",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = FreshKitchenColors.TextPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "체크한 품목만 등록해요. 고칠 품목은 체크를 풀면 하나씩 입력할 수 있어요.",
            style = MaterialTheme.typography.bodySmall,
            color = FreshKitchenColors.TextSecondary,
        )
        // 품목이 많거나 글씨가 커도 아래 버튼이 항상 보이게 목록만 스크롤한다
        LazyColumn(Modifier.weight(1f, fill = false)) {
            itemsIndexed(rows) { index, row ->
                val enabled = row.action != null && !busy
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .toggleable(
                            value = index in selected,
                            enabled = enabled,
                            role = Role.Checkbox,
                            onValueChange = { onToggle(index) },
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(
                        checked = index in selected,
                        onCheckedChange = null,
                        enabled = enabled,
                        colors = CheckboxDefaults.colors(checkedColor = FreshKitchenColors.Primary),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = row.item.name.ifBlank { "이름 없음" },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = FreshKitchenColors.TextPrimary,
                        )
                        Text(
                            text = row.problem ?: "${row.detail} · ${row.expiryText}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (row.problem != null) {
                                FreshKitchenColors.ExpiringText
                            } else {
                                FreshKitchenColors.TextSecondary
                            },
                        )
                    }
                }
                if (index < rows.lastIndex) HorizontalDivider(color = FreshKitchenColors.BorderSubtle)
            }
        }
        if (hasPhoto && !BulkImport.attachesPhoto(selected.size)) {
            Text(
                text = "${BulkImport.MAX_WITH_PHOTO}개가 넘으면 사진 없이 등록해요.",
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextSecondary,
            )
        }
        error?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Button(
            onClick = onRegister,
            enabled = selected.isNotEmpty() && !busy,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = FreshKitchenColors.Primary,
                contentColor = Color.White,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(
                text = progress?.let { (done, total) -> "등록 중 $done/$total" } ?: "${selected.size}개 등록하기",
                fontWeight = FontWeight.Bold,
            )
        }
        TextButton(
            onClick = onReviewOneByOne,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("하나씩 확인하기")
        }
    }
}
