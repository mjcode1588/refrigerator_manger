package com.fridge.manager.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight

/**
 * Phase 154: 버튼 두 개 알림(`장보기에 추가` · `되돌리기`). 기본 [Snackbar] 는 버튼이 하나라 [secondaryLabel] 을
 * 누르면 [onSecondary] 를 부르고 알림을 닫는다. 본 버튼([actionLabel])은 `ActionPerformed` 로 돌아간다.
 * 보이는 시간은 호출하는 쪽이 정한다(`Indefinite` + 시간 제한). Phase 158: 알림이 실제로 보일 때부터 접근성 권장 시간만큼.
 */
class TwoActionSnackbarVisuals(
    override val message: String,
    override val actionLabel: String,
    val secondaryLabel: String,
    val onSecondary: () -> Unit,
) : SnackbarVisuals {
    override val withDismissAction: Boolean = false
    override val duration: SnackbarDuration = SnackbarDuration.Indefinite
}

/** [androidx.compose.material3.SnackbarHost] 의 내용: 두 버튼 알림이면 두 버튼, 아니면 기본 알림. */
@Composable
fun AppSnackbar(data: SnackbarData) {
    val visuals = data.visuals
    if (visuals is TwoActionSnackbarVisuals) {
        val colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)
        Snackbar(
            actionOnNewLine = true,
            action = {
                Row {
                    TextButton(colors = colors, onClick = {
                        visuals.onSecondary()
                        data.dismiss()
                    }) { Text(visuals.secondaryLabel) }
                    TextButton(colors = colors, onClick = { data.performAction() }) {
                        Text(visuals.actionLabel, fontWeight = FontWeight.Bold)
                    }
                }
            },
        ) { Text(visuals.message) }
    } else {
        Snackbar(data)
    }
}
