package com.fridge.manager.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.main.ExpiryDatePicker
import java.time.LocalDate

/**
 * Phase 144·155: 날짜 고르기 달력 창(장보기 `냉장고에 넣기`·유통기한 입력 칸 공용).
 * [initialValue] 가 해석되면 그 날짜, 아니면 오늘(KST)에서 연다. `확인` 때 `YYYY-MM-DD` 를 넘긴다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpiryDatePickerDialog(
    initialValue: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val pickerState = rememberDatePickerState(
        initialSelectedDateMillis = ExpiryDatePicker.initialMillis(
            initialValue,
            LocalDate.now(CalculateDDayUseCase.KST_ZONE),
        ),
        yearRange = ExpiryDatePicker.YEAR_RANGE,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    pickerState.selectedDateMillis?.let { onConfirm(ExpiryDatePicker.fromMillis(it)) }
                    onDismiss()
                },
            ) { Text(ExpiryDatePicker.CONFIRM_LABEL) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(ExpiryDatePicker.CANCEL_LABEL) }
        },
    ) {
        DatePicker(state = pickerState)
    }
}

/** Phase 155: 날짜 칸 옆 달력 버튼(48dp 누름 영역). 누르면 [ExpiryDatePickerDialog] 를 연다. */
@Composable
fun CalendarPickerButton(
    onClick: () -> Unit,
    tint: Color,
    modifier: Modifier = Modifier,
    iconSize: Int = 18,
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            imageVector = Icons.Rounded.CalendarToday,
            contentDescription = ExpiryDatePicker.OPEN_DESCRIPTION,
            tint = tint,
            modifier = Modifier.size(iconSize.dp),
        )
    }
}

/**
 * Phase 155: 날짜 칸에서 포커스가 빠질 때 `2027. 1. 15.` 같은 표기를 `2027-01-15` 로 바꿔 보여 준다.
 * 처음 그려질 때(포커스를 가진 적 없음)는 건드리지 않는다.
 */
@Composable
fun Modifier.normalizeDateOnBlur(value: String, onValueChange: (String) -> Unit): Modifier {
    var hadFocus by remember { mutableStateOf(false) }
    return this.onFocusChanged { state ->
        if (state.isFocused) {
            hadFocus = true
        } else if (hadFocus) {
            hadFocus = false
            val normalized = ExpiryDatePicker.normalizeOnBlur(value)
            if (normalized != value) onValueChange(normalized)
        }
    }
}
