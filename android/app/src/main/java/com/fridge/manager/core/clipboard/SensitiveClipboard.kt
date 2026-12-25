package com.fridge.manager.core.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import com.fridge.manager.ui.main.SensitiveClipPolicy

/**
 * Phase 121: 민감 표시를 붙여 클립보드에 복사한다(Android 13+ 복사 미리보기에서 내용을 가림).
 * @return 복사에 성공했으면 `true`.
 */
fun copySensitiveText(context: Context, label: String, text: String): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    val clip = ClipData.newPlainText(label, text)
    // Phase 240: 두 키는 값이 같다. lint 가 버전 확인을 알아보도록 SDK_INT 를 직접 비교한다
    // (기준은 SensitiveClipPolicy.PLATFORM_EXTRA_MIN_SDK = 33 과 같다)
    val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ClipDescription.EXTRA_IS_SENSITIVE
    } else {
        SensitiveClipPolicy.EXTRA_IS_SENSITIVE_KEY
    }
    clip.description.extras = PersistableBundle().apply { putBoolean(key, true) }
    return runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
}
