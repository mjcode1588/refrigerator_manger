package com.fridge.manager.core.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.fridge.manager.BuildConfig
import com.fridge.manager.core.datastore.AuthTokenStore
import com.fridge.manager.core.datastore.TokenStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named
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

internal interface ApkArchiveVerifier {
    fun verify(apkFile: File): Result<Unit>
}

internal class AndroidApkArchiveVerifier(
    private val context: Context,
) : ApkArchiveVerifier {

    override fun verify(apkFile: File): Result<Unit> {
        return runCatching {
            val pm = context.packageManager
            val archiveInfo = readPackageArchiveInfo(pm, apkFile)
                ?: throw SecurityException("다운로드된 APK 패키지 정보를 읽을 수 없습니다.")
            if (archiveInfo.packageName != context.packageName) {
                throw SecurityException("업데이트 APK의 패키지 이름이 일치하지 않습니다.")
            }

            val installedInfo = readInstalledPackageInfo(pm, context.packageName)
                ?: throw SecurityException("현재 설치된 앱의 서명 정보를 확인할 수 없습니다.")

            val archiveSigners = extractSignerDigests(archiveInfo)
            val installedSigners = extractSignerDigests(installedInfo)
            if (archiveSigners.isEmpty() || installedSigners.isEmpty() || archiveSigners != installedSigners) {
                throw SecurityException("업데이트 APK의 서명 인증서가 현재 앱과 일치하지 않습니다.")
            }
        }
    }

    private fun readPackageArchiveInfo(pm: PackageManager, apkFile: File): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
        }
    }

    private fun readInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
    }

    private fun extractSignerDigests(pkgInfo: PackageInfo): Set<String> {
        val signatures: Array<out Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return emptySet()
            signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() }
                ?: signingInfo.signingCertificateHistory
                ?: emptyArray()
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures ?: emptyArray()
        }
        if (signatures.isEmpty()) return emptySet()
        val digest = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig ->
            digest.reset()
            digest.digest(sig.toByteArray()).joinToString("") { b -> "%02x".format(b) }
        }.toSet()
    }
}

/**
 * 사이드로드 전용 빌드(-PENABLE_IN_APP_APK_UPDATER=true)에서
 * 호스트·경로·크기 상한·SHA-256 무결성·패키지명·서명 인증서를 검증한 뒤
 * FileProvider + 시스템 패키지 설치기를 호출하는 인앱 업데이터.
 */
@Singleton
class InAppApkUpdater internal constructor(
    private val context: Context?,
    private val okHttpClient: OkHttpClient,
    private val tokenStore: AuthTokenStore,
    private val allowedOrigin: HttpUrl?,
    private val archiveVerifier: ApkArchiveVerifier,
    private val cacheDirProvider: () -> File,
    private val canRequestInstallsProvider: () -> Boolean,
    private val allowHttpForTesting: Boolean = false,
    private val maxApkBytes: Long = MAX_APK_BYTES,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @Named("apkDownload") okHttpClient: OkHttpClient,
        tokenStorage: TokenStorage,
    ) : this(
        context = context,
        okHttpClient = okHttpClient,
        tokenStore = tokenStorage,
        allowedOrigin = BuildConfig.API_BASE_URL.toHttpUrlOrNull(),
        archiveVerifier = AndroidApkArchiveVerifier(context),
        cacheDirProvider = { context.cacheDir },
        canRequestInstallsProvider = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                true
            }
        },
    )

    private val _state = MutableStateFlow<ApkDownloadState>(ApkDownloadState.Idle)
    val state: StateFlow<ApkDownloadState> = _state.asStateFlow()

    fun reset() {
        _state.value = ApkDownloadState.Idle
    }

    fun canRequestPackageInstalls(): Boolean = canRequestInstallsProvider()

    suspend fun downloadApk(downloadUrl: String, expectedSha256: String?) {
        val normalizedSha = expectedSha256?.trim()?.lowercase(Locale.US)
        if (normalizedSha == null || !SHA256_REGEX.matches(normalizedSha)) {
            _state.value = ApkDownloadState.Failed(
                "업데이트 파일의 무결성 정보(SHA-256)가 없어 설치를 진행할 수 없습니다.",
            )
            return
        }

        val parsedUrl = downloadUrl.trim().toHttpUrlOrNull()
        if (parsedUrl == null || (!allowHttpForTesting && parsedUrl.scheme != "https")) {
            _state.value = ApkDownloadState.Failed("안전한 HTTPS 다운로드 주소가 아닙니다.")
            return
        }
        val origin = allowedOrigin
        if (
            origin == null ||
            !parsedUrl.host.equals(origin.host, ignoreCase = true) ||
            parsedUrl.port != origin.port
        ) {
            _state.value = ApkDownloadState.Failed("허용되지 않은 다운로드 호스트입니다.")
            return
        }
        if (!parsedUrl.encodedPath.startsWith(ALLOWED_RELEASE_PATH_PREFIX)) {
            _state.value = ApkDownloadState.Failed("허용되지 않은 업데이트 경로입니다.")
            return
        }

        _state.value = ApkDownloadState.Downloading(progressPercent = 0, downloadedMb = "0.0", totalMb = null)

        var outFile: File? = null
        try {
            val accessToken = tokenStore.getAccessToken()
            val expectedHashBytes = hexToBytes(normalizedSha)

            val verifiedFile = withContext(Dispatchers.IO) {
                val dir = File(cacheDirProvider(), "apk_updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val target = File(dir, "fridge-manager-update.apk")
                outFile = target

                val reqBuilder = Request.Builder()
                    .url(parsedUrl)
                    .header("Cache-Control", "no-cache")
                if (!accessToken.isNullOrBlank()) {
                    reqBuilder.header("Authorization", "Bearer $accessToken")
                }

                val digest = MessageDigest.getInstance("SHA-256")
                okHttpClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (response.isRedirect) {
                        throw SecurityException("업데이트 다운로드 리다이렉트는 허용되지 않습니다.")
                    }
                    if (!response.isSuccessful) {
                        throw IllegalStateException("APK 다운로드 실패 (HTTP ${response.code})")
                    }
                    val body = response.body ?: throw IllegalStateException("다운로드 응답이 비어 있습니다.")
                    val contentLength = body.contentLength()
                    if (contentLength > maxApkBytes) {
                        throw IllegalStateException("APK 파일 크기가 허용 상한을 초과했습니다.")
                    }
                    val totalBytes = contentLength.takeIf { it > 0L }
                    val totalMbStr = totalBytes?.let { formatMb(it) }

                    body.byteStream().use { input ->
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastPercent = -1
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                downloaded += read
                                if (downloaded > maxApkBytes) {
                                    throw IllegalStateException("APK 파일 크기가 허용 상한을 초과했습니다.")
                                }
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)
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
                if (!target.exists() || target.length() <= 0L) {
                    throw IllegalStateException("다운로드된 APK 파일이 비어 있습니다.")
                }

                val actualHashBytes = digest.digest()
                if (!MessageDigest.isEqual(actualHashBytes, expectedHashBytes)) {
                    target.delete()
                    throw SecurityException("다운로드된 APK 무결성(SHA-256) 검증에 실패했습니다.")
                }

                archiveVerifier.verify(target).getOrElse { err ->
                    target.delete()
                    throw SecurityException(err.message ?: "APK 서명 또는 패키지 검증에 실패했습니다.", err)
                }
                target
            }

            _state.value = if (canRequestPackageInstalls()) {
                ApkDownloadState.ReadyToInstall(verifiedFile)
            } else {
                ApkDownloadState.PermissionRequired(verifiedFile)
            }
        } catch (err: CancellationException) {
            outFile?.delete()
            _state.value = ApkDownloadState.Idle
            throw err
        } catch (err: Throwable) {
            outFile?.delete()
            _state.value = ApkDownloadState.Failed(
                err.message?.takeIf { it.isNotBlank() } ?: "APK 다운로드 중 오류가 발생했습니다.",
            )
        }
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val ctx = requireNotNull(context) { "Android Context가 필요합니다." }
        val contentUri: Uri = FileProvider.getUriForFile(
            ctx,
            "${ctx.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        val ctx = requireNotNull(context) { "Android Context가 필요합니다." }
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${ctx.packageName}"),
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

    private fun hexToBytes(hex: String): ByteArray {
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.US, "%.1f", bytes.toDouble() / (1024.0 * 1024.0))

    companion object {
        const val MAX_APK_BYTES: Long = 100L * 1024L * 1024L
        private const val ALLOWED_RELEASE_PATH_PREFIX = "/api/v1/releases/"
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    }
}
