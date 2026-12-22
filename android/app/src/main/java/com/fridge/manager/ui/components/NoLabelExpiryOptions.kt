package com.fridge.manager.ui.components

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fridge.manager.domain.item.NoLabelExpiry
import com.fridge.manager.domain.item.NoLabelExpiryMode
import com.fridge.manager.ui.theme.FreshKitchenColors
import java.time.LocalDate

/** Phase 169: 고른 방법과 일수를 기억한다(산 날짜는 매번 오늘부터). 개인 정보가 아니라 기기에만 둔다. */
object NoLabelExpiryPreferences {
    private const val FILE = "ai_item_import"
    private const val MODE = "no_label_mode"
    private const val DAYS = "no_label_days"

    fun load(context: Context, today: LocalDate): NoLabelExpiry {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val saved = prefs.getString(MODE, null)
        return NoLabelExpiry(
            mode = NoLabelExpiryMode.entries.firstOrNull { it.name == saved } ?: NoLabelExpiryMode.AI_SEARCH,
            purchaseDate = today,
            days = prefs.getInt(DAYS, NoLabelExpiry.DEFAULT_DAYS)
                .coerceIn(NoLabelExpiry.MIN_DAYS, NoLabelExpiry.MAX_DAYS),
        )
    }

    fun save(context: Context, value: NoLabelExpiry) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(MODE, value.mode.name)
            .putInt(DAYS, value.days)
            .apply()
    }
}

/** Phase 169: `AI로 자동 채우기`의 기한 표시가 없는 식재료 설정. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NoLabelExpiryOptions(
    value: NoLabelExpiry,
    today: LocalDate,
    onChange: (NoLabelExpiry) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showPurchasePicker by rememberSaveable { mutableStateOf(false) }
    var daysText by rememberSaveable { mutableStateOf(value.days.toString()) }
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = FreshKitchenColors.Primary,
        selectedLabelColor = Color.White,
    )
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "유통기한 표시가 없는 식재료(깐 양파 등)는",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = FreshKitchenColors.TextPrimary,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoLabelExpiryMode.entries.forEach { mode ->
                FilterChip(
                    selected = value.mode == mode,
                    onClick = { onChange(value.copy(mode = mode)) },
                    label = { Text(mode.label) },
                    colors = chipColors,
                )
            }
        }
        Text(
            text = when (value.mode) {
                NoLabelExpiryMode.AI_SEARCH -> "AI가 웹에서 보통 며칠까지 먹는지 찾고, 산 날짜에 더해 기한을 채워요."
                NoLabelExpiryMode.DAYS -> "산 날짜부터 ${value.days}일 뒤(${value.purchaseDate.plusDays(value.days.toLong())})로 채워요."
                NoLabelExpiryMode.NONE -> "기한 없이 등록해요."
            },
            style = MaterialTheme.typography.bodySmall,
            color = FreshKitchenColors.TextSecondary,
        )
        if (value.mode == NoLabelExpiryMode.DAYS) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NoLabelExpiry.QUICK_DAYS.forEach { days ->
                    FilterChip(
                        selected = value.days == days,
                        onClick = {
                            daysText = days.toString()
                            onChange(value.copy(days = days))
                        },
                        label = { Text("${days}일") },
                        colors = chipColors,
                    )
                }
            }
            OutlinedTextField(
                value = daysText,
                onValueChange = { text ->
                    daysText = text.filter(Char::isDigit).take(3)
                    NoLabelExpiry.parseDays(daysText)?.let { onChange(value.copy(days = it)) }
                },
                label = { Text("며칠까지 먹기") },
                suffix = { Text("일") },
                singleLine = true,
                isError = NoLabelExpiry.parseDays(daysText) == null,
                supportingText = if (NoLabelExpiry.parseDays(daysText) == null) {
                    { Text("${NoLabelExpiry.MIN_DAYS}~${NoLabelExpiry.MAX_DAYS} 사이로 적어 주세요. 지금은 ${value.days}일로 보내요.") }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.mode != NoLabelExpiryMode.NONE) {
            OutlinedButton(
                onClick = { showPurchasePicker = true },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (value.purchaseDate == today) "산 날짜: 오늘" else "산 날짜: ${value.purchaseDate}")
            }
        }
    }
    if (showPurchasePicker) {
        ExpiryDatePickerDialog(
            initialValue = value.purchaseDate.toString(),
            // 아직 사지 않은 날짜는 오늘로 본다
            onConfirm = { picked -> onChange(value.copy(purchaseDate = minOf(LocalDate.parse(picked), today))) },
            onDismiss = { showPurchasePicker = false },
        )
    }
}
