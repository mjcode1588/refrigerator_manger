package com.fridge.manager.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ApkDownloadState {
    data object Idle : ApkDownloadState
    data class Downloading(
        val progressPercent: Int?,
        val downloadedMb: String,
        val totalMb: String?,
    ) : ApkDownloadState

    data class ReadyToInstall(val apkFile: File) : ApkDownloadState
    data class PermissionRequired(val apkFile: File) : ApkDownloadState
    data class Failed(val reason: String) : ApkDownloadState
}

/**
 * 외부 브라우저를 거치지 않고 앱 내부에서 서명된 APK를 직접 다운로드하고
 * FileProvider + 시스템 패키지 설치기를 즉시 호출하는 인앱 업데이터.
 */
@Singleton
class InAppApkUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
) {
    private val _state = MutableStateFlow<ApkDownloadState>(ApkDownloadState.Idle)
    val state: StateFlow<ApkDownloadState> = _state.asStateFlow()

    fun reset() {
        _state.value = ApkDownloadState.Idle
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    suspend fun downloadApk(downloadUrl: String) {
        if (!downloadUrl.startsWith("https://")) {
            _state.value = ApkDownloadState.Failed("안전한 HTTPS 다운로드 주소가 아닙니다.")
            return
        }
        _state.value = ApkDownloadState.Downloading(progressPercent = 0, downloadedMb = "0.0", totalMb = null)

        try {
            val targetFile = withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "apk_updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val outFile = File(dir, "fridge-manager-update.apk")

                val request = Request.Builder()
                    .url(downloadUrl)
                    .header("Cache-Control", "no-cache")
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("APK 다운로드 실패 (HTTP ${response.code})")
                    }
                    val body = response.body ?: throw IllegalStateException("다운로드 응답이 비어 있습니다.")
                    val totalBytes = body.contentLength().takeIf { it > 0L }
                    val totalMbStr = totalBytes?.let { formatMb(it) }

                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastPercent = -1
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                val percent = totalBytes?.let {
                                    ((downloaded * 100L) / it).toInt().coerceIn(0, 100)
                                }
                                val shouldEmit = percent == null || percent != lastPercent
                                if (shouldEmit) {
                                    lastPercent = percent ?: -1
                                    _state.value = ApkDownloadState.Downloading(
                                        progressPercent = percent,
                                        downloadedMb = formatMb(downloaded),
                                        totalMb = totalMbStr,
                                    )
                                }
                            }
                            output.flush()
                        }
                    }
                }
                if (!outFile.exists() || outFile.length() <= 0L) {
                    throw IllegalStateException("다운로드된 APK 파일이 비어 있습니다.")
                }
                outFile
            }

            _state.value = if (canRequestPackageInstalls()) {
                ApkDownloadState.ReadyToInstall(targetFile)
            } else {
                ApkDownloadState.PermissionRequired(targetFile)
            }
        } catch (err: CancellationException) {
            _state.value = ApkDownloadState.Idle
            throw err
        } catch (err: Throwable) {
            _state.value = ApkDownloadState.Failed(
                err.message?.takeIf { it.isNotBlank() } ?: "APK 다운로드 중 오류가 발생했습니다.",
            )
        }
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val contentUri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun refreshInstallPermissionState() {
        val current = _state.value
        if (current is ApkDownloadState.PermissionRequired && canRequestPackageInstalls()) {
            _state.value = ApkDownloadState.ReadyToInstall(current.apkFile)
        }
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.US, "%.1f", bytes.toDouble() / (1024.0 * 1024.0))
}
