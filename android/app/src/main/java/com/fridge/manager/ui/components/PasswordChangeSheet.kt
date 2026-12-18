package com.fridge.manager.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.fridge.manager.ui.main.PasswordChangeRules
import com.fridge.manager.ui.main.PasswordChangeState
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

/**
 * Phase 156: 설정 → `비밀번호 바꾸기` 바텀시트(Stitch `f9a85a9ffca4477893b1691893829d64`).
 * 입력 값은 [state](뷰모델 메모리)에 있어 회전에는 남고 프로세스가 끝나면 사라진다 — 비밀번호를 저장 상태에 넣지 않으려고
 * 이 화면에서는 입력에 `rememberSaveable` 을 쓰지 않는다. 보기 아이콘 상태만 저장한다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasswordChangeBottomSheet(
    state: PasswordChangeState,
    onChange: (current: String?, newPassword: String?, confirm: String?) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = PasswordChangeRules.TITLE,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = FreshKitchenColors.TextPrimary,
                modifier = Modifier.semantics { heading() },
            )
            val enabled = !state.isSubmitting
            PasswordField(
                value = state.current,
                label = PasswordChangeRules.CURRENT_LABEL,
                helper = null,
                enabled = enabled,
                imeAction = ImeAction.Next,
                onValueChange = { onChange(it, null, null) },
            )
            PasswordField(
                value = state.newPassword,
                label = PasswordChangeRules.NEW_LABEL,
                helper = PasswordChangeRules.NEW_HELPER,
                enabled = enabled,
                imeAction = ImeAction.Next,
                onValueChange = { onChange(null, it, null) },
            )
            PasswordField(
                value = state.confirm,
                label = PasswordChangeRules.CONFIRM_LABEL,
                helper = null,
                enabled = enabled,
                imeAction = ImeAction.Done,
                onValueChange = { onChange(null, null, it) },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = FreshKitchenColors.TextMuted,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = PasswordChangeRules.CAPTION,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.TextMuted,
                )
            }
            state.error?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = FreshKitchenColors.ExpiredText,
                )
            }
            Button(
                onClick = onSubmit,
                enabled = PasswordChangeRules.canSubmit(state),
                shape = FreshKitchenShapes.Control,
                colors = ButtonDefaults.buttonColors(
                    containerColor = FreshKitchenColors.Primary,
                    contentColor = FreshKitchenColors.SurfaceWhite,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                if (state.isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = FreshKitchenColors.SurfaceWhite,
                    )
                    Spacer(Modifier.size(8.dp))
                }
                Text(PasswordChangeRules.TITLE, fontWeight = FontWeight.SemiBold)
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("취소", color = FreshKitchenColors.TextMuted)
            }
        }
    }
}

@Composable
private fun PasswordField(
    value: String,
    label: String,
    helper: String?,
    enabled: Boolean,
    imeAction: ImeAction,
    onValueChange: (String) -> Unit,
) {
    var visible by rememberSaveable(label) { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.take(PasswordChangeRules.MAX_CHARS * 2)) },
        label = { Text(label) },
        supportingText = helper?.let { { Text(it) } },
        singleLine = true,
        enabled = enabled,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = if (visible) "$label 숨기기" else "$label 보기",
                )
            }
        },
        shape = FreshKitchenShapes.Control,
        modifier = Modifier.fillMaxWidth(),
    )
}
