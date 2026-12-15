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
import com.fridge.manager.core.network.TokenRefresher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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
    /** 패키지 이름·서명을 확인하고, 통과하면 APK 의 versionCode(longVersionCode)를 돌려준다(Phase 96). */
    fun verify(apkFile: File): Result<Long>
}

internal class AndroidApkArchiveVerifier(
    private val context: Context,
) : ApkArchiveVerifier {

    override fun verify(apkFile: File): Result<Long> {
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
            archiveVersionCode(archiveInfo)
        }
    }

    private fun archiveVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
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
    // Phase 77: 401 이면 API 클라이언트와 같은 갱신 경로(TokenRefresher, 같은 잠금)로 한 번 갱신해 새 토큰을 받는다
    private val refreshAccessToken: (failedAccessToken: String?) -> String? = { null },
    // Phase 96: 받은 APK 가 이 버전보다 높아야 설치로 넘어간다
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    // Phase 96: 내려받기는 화면(컴포지션)이 아니라 업데이트 관리자 범위에서 실행해 회전에도 이어진다
    private val downloadScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @Named("apkDownload") okHttpClient: OkHttpClient,
        tokenStorage: TokenStorage,
        tokenRefresher: TokenRefresher,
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
        refreshAccessToken = tokenRefresher::refreshBlocking,
    )

    private val _state = MutableStateFlow<ApkDownloadState>(ApkDownloadState.Idle)
    val state: StateFlow<ApkDownloadState> = _state.asStateFlow()

    fun reset() {
        _state.value = ApkDownloadState.Idle
    }

    fun canRequestPackageInstalls(): Boolean = canRequestInstallsProvider()

    // Phase 77: 다운로드 중 다시 눌러도 같은 파일을 동시에 지우고 쓰지 않도록 하나만 진행한다
    private val downloadInProgress = AtomicBoolean(false)

    @Volatile
    private var downloadJob: Job? = null

    /**
     * Phase 96: 업데이트 관리자 범위에서 내려받기를 시작한다(화면 회전·재구성에도 끊기지 않음). 진행 상황은 [state].
     * 이미 진행 중이면 무시하고 false.
     */
    fun startDownload(downloadUrl: String, expectedSha256: String?, expectedVersionCode: Int? = null): Boolean {
        if (!downloadInProgress.compareAndSet(false, true)) return false
        downloadJob = downloadScope.launch {
            try {
                downloadApkExclusive(downloadUrl, expectedSha256, expectedVersionCode)
            } finally {
                downloadInProgress.set(false)
            }
        }
        return true
    }

    /** Phase 96: 진행 중인 내려받기를 멈춘다(요청 취소·받던 파일 삭제, 상태는 Idle). */
    fun cancelDownload() {
        downloadJob?.cancel()
    }

    /**
     * Phase 77: 앞선 실행에서 받아 두고 남은 APK 를 지운다(앱 시작 때 호출). 이번 실행에서 다운로드 중이거나
     * 설치 대기(설치기가 읽고 있을 수 있음)이면 지우지 않는다. 지웠으면 true.
     */
    fun cleanupLeftoverApk(): Boolean {
        if (_state.value !is ApkDownloadState.Idle && _state.value !is ApkDownloadState.Failed) return false
        if (!downloadInProgress.compareAndSet(false, true)) return false
        try {
            val dir = File(cacheDirProvider(), APK_DIR_NAME)
            val files = dir.listFiles().orEmpty()
            files.forEach { it.delete() }
            return files.isNotEmpty()
        } finally {
            downloadInProgress.set(false)
        }
    }

    suspend fun downloadApk(downloadUrl: String, expectedSha256: String?, expectedVersionCode: Int? = null) {
        if (!downloadInProgress.compareAndSet(false, true)) return
        try {
            downloadApkExclusive(downloadUrl, expectedSha256, expectedVersionCode)
        } finally {
            downloadInProgress.set(false)
        }
    }

    private suspend fun downloadApkExclusive(downloadUrl: String, expectedSha256: String?, expectedVersionCode: Int?) {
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
                val dir = File(cacheDirProvider(), APK_DIR_NAME).apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val target = File(dir, "fridge-manager-update.apk")
                outFile = target

                // Phase 96: 막혀 있는 읽기도 풀리도록, 작업이 취소되면 진행 중인 요청을 취소한다
                val currentCall = AtomicReference<Call?>(null)
                val cancelWatcher = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        currentCall.get()?.cancel()
                    }
                }

                fun execute(token: String?): okhttp3.Response {
                    ensureActive()
                    val reqBuilder = Request.Builder()
                        .url(parsedUrl)
                        .header("Cache-Control", "no-cache")
                    if (!token.isNullOrBlank()) {
                        reqBuilder.header("Authorization", "Bearer $token")
                    }
                    val call = okHttpClient.newCall(reqBuilder.build())
                    currentCall.set(call)
                    if (!isActive) call.cancel()
                    return call.execute()
                }
                try {
                    var firstResponse = execute(accessToken)
                    if (firstResponse.code == 401) {
                        // 마지막 API 호출 뒤 액세스 토큰이 만료됐을 수 있다: 공용 갱신 경로로 한 번 갱신 후 재시도
                        firstResponse.close()
                        val refreshed = refreshAccessToken(accessToken)
                            ?: throw IllegalStateException(
                                "로그인 정보가 만료되어 다운로드할 수 없습니다. 다시 로그인한 뒤 시도해 주세요. (HTTP 401)",
                            )
                        firstResponse = execute(refreshed)
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    firstResponse.use { response ->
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
                                // Phase 120: 크기를 모를 때 버퍼(16KB)마다 내보내지 않게 줄인다
                                val throttle = DownloadProgressThrottle()
                                while (true) {
                                    ensureActive()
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
                                    val shouldEmit = if (percent == null) {
                                        throttle.shouldEmit(downloaded, android.os.SystemClock.elapsedRealtime())
                                    } else {
                                        percent != lastPercent
                                    }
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

                    val archiveVersionCode = archiveVerifier.verify(target).getOrElse { err ->
                        target.delete()
                        throw SecurityException(err.message ?: "APK 서명 또는 패키지 검증에 실패했습니다.", err)
                    }
                    // Phase 96: 안내된 버전과 같고 지금보다 높은 APK 만 설치로 넘긴다
                    ApkVersionCheck.rejectReason(archiveVersionCode, expectedVersionCode, currentVersionCode)?.let { reason ->
                        target.delete()
                        throw SecurityException(reason)
                    }
                    target
                } finally {
                    cancelWatcher.cancel()
                }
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
            if (!currentCoroutineContext().isActive) {
                // Phase 96: 취소로 요청을 끊어 생긴 입출력 오류는 실패가 아니라 취소로 처리한다
                _state.value = ApkDownloadState.Idle
                throw CancellationException("APK 다운로드가 취소되었습니다.").apply { initCause(err) }
            }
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
        private const val APK_DIR_NAME = "apk_updates"
        private const val ALLOWED_RELEASE_PATH_PREFIX = "/api/v1/releases/"
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    }
}

/**
 * Phase 120 — 크기(`Content-Length`)를 모르는 APK 내려받기의 진행 상태 내보내기 간격.
 * 마지막으로 내보낸 뒤 [minIntervalMs](200ms)가 지났고, 그 사이 [minBytes](256KB)를 더 받았거나 [maxSilentMs](1초)가 지났을 때만 내보낸다.
 * 첫 호출은 바로 내보낸다. 크기를 알 때는 지금처럼 백분율이 바뀔 때만 내보낸다(최대 100번).
 */
class DownloadProgressThrottle(
    private val minBytes: Long = 256L * 1024L,
    private val minIntervalMs: Long = 200L,
    private val maxSilentMs: Long = 1_000L,
) {
    private var lastBytes = -1L
    private var lastAtMs = 0L

    fun shouldEmit(downloadedBytes: Long, nowMs: Long): Boolean {
        if (lastBytes < 0) return mark(downloadedBytes, nowMs)
        val elapsed = nowMs - lastAtMs
        if (elapsed < minIntervalMs) return false
        if (downloadedBytes - lastBytes >= minBytes || elapsed >= maxSilentMs) return mark(downloadedBytes, nowMs)
        return false
    }

    private fun mark(downloadedBytes: Long, nowMs: Long): Boolean {
        lastBytes = downloadedBytes
        lastAtMs = nowMs
        return true
    }
}
