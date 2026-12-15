package com.fridge.manager.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.fridge.manager.core.notification.NotificationPermissions
import com.fridge.manager.domain.notification.NotificationPermissionState
import com.fridge.manager.ui.theme.FreshKitchenColors
import com.fridge.manager.ui.theme.FreshKitchenShapes

/** Phase 52 — 알림 권한 상태와 `권한 허용`·`설정 열기` 동작. */
@Stable
class NotificationPermissionController internal constructor(
    private val stateProvider: () -> NotificationPermissionState,
    private val onRequest: () -> Unit,
    private val onOpenSettings: () -> Unit,
) {
    val state: NotificationPermissionState get() = stateProvider()

    /** 상태에 맞는 조치: 요청할 수 있으면 권한 요청, 아니면 시스템 알림 설정 열기. */
    fun resolve() {
        when (state) {
            NotificationPermissionState.REQUESTABLE -> onRequest()
            NotificationPermissionState.BLOCKED_IN_SETTINGS -> onOpenSettings()
            NotificationPermissionState.GRANTED -> Unit
        }
    }

    /** 알림을 켤 때: 요청할 수 있을 때만 바로 권한을 묻는다 (설정 화면으로 강제 이동하지 않음). */
    fun requestIfRequestable() {
        if (state == NotificationPermissionState.REQUESTABLE) onRequest()
    }
}

/** 화면이 다시 보일 때(ON_RESUME)마다 권한 상태를 다시 확인한다. */
@Composable
fun rememberNotificationPermissionController(): NotificationPermissionController {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var state by remember { mutableStateOf(NotificationPermissions.currentState(activity, context)) }
    val refresh = { state = NotificationPermissions.currentState(activity, context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Phase 88: 첫 "설명 불가 거부"(창을 그냥 닫음 포함)는 한 번 더 요청하게 두고, 연달아 거부되면 설정으로 안내
        val becameBlocked = NotificationPermissions.recordRequestResult(activity, context, granted)
        refresh()
        if (becameBlocked) NotificationPermissions.openAppNotificationSettings(context)
    }
    LifecycleResumeEffect(context) {
        refresh()
        onPauseOrDispose { }
    }
    return remember(context, launcher) {
        NotificationPermissionController(
            stateProvider = { state },
            onRequest = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    NotificationPermissions.openAppNotificationSettings(context)
                }
            },
            onOpenSettings = { NotificationPermissions.openAppNotificationSettings(context) },
        )
    }
}

/** 알림 설정 안의 한 줄 안내 (권한이 없을 때만 표시). */
@Composable
fun NotificationPermissionNotice(
    state: NotificationPermissionState,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state == NotificationPermissionState.GRANTED) return
    val (message, action) = when (state) {
        NotificationPermissionState.REQUESTABLE ->
            "알림 권한이 없어 알림이 오지 않아요." to "권한 허용"
        else ->
            "알림이 꺼져 있어요. 시스템 설정에서 켜 주세요." to "설정 열기"
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FreshKitchenShapes.Control,
        color = FreshKitchenColors.ExpiringBg,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.NotificationsOff,
                contentDescription = null,
                tint = FreshKitchenColors.ExpiringText,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = FreshKitchenColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAction) {
                Text(
                    text = action,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = FreshKitchenColors.Primary,
                )
            }
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
