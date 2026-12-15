package com.fridge.manager.core.update

import com.fridge.manager.core.datastore.AuthTokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Phase 96: 업데이트 관리자 범위 내려받기, 취소 시 요청 취소·받던 파일 삭제, 받은 APK 버전 확인 */
class Phase96DownloadTest {

    private lateinit var server: MockWebServer
    private lateinit var tempCacheDir: File
    private lateinit var scope: CoroutineScope

    private class FakeTokenStore : AuthTokenStore {
        override suspend fun getAccessToken(): String? = "jwt"
        override suspend fun getRefreshToken(): String? = null
        override suspend fun saveTokens(accessToken: String, refreshToken: String, nickname: String) {}
        override suspend fun clear() {}
    }

    private class FixedVersionVerifier(private val versionCode: Long) : ApkArchiveVerifier {
        override fun verify(apkFile: File): Result<Long> = Result.success(versionCode)
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempCacheDir = Files.createTempDirectory("apk_p96_test").toFile()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
        tempCacheDir.deleteRecursively()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun updater(archiveVersionCode: Long, currentVersionCode: Int = 10) = InAppApkUpdater(
        context = null,
        okHttpClient = OkHttpClient.Builder().followRedirects(false).readTimeout(30, TimeUnit.SECONDS).build(),
        tokenStore = FakeTokenStore(),
        allowedOrigin = server.url("/"),
        archiveVerifier = FixedVersionVerifier(archiveVersionCode),
        cacheDirProvider = { tempCacheDir },
        canRequestInstallsProvider = { true },
        allowHttpForTesting = true,
        currentVersionCode = currentVersionCode,
        downloadScope = scope,
    )

    private val apkFile get() = File(File(tempCacheDir, "apk_updates"), "fridge-manager-update.apk")
    private val url get() = server.url("/api/v1/releases/android/fridge-manager-12.apk").toString()

    @Test
    fun `rejects archive whose version differs from expected and deletes it`() = runBlocking {
        val payload = "apk-v11".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
        val updater = updater(archiveVersionCode = 11)

        updater.downloadApk(url, sha256Hex(payload), expectedVersionCode = 12)

        val state = updater.state.value
        assertTrue(state is ApkDownloadState.Failed)
        assertTrue((state as ApkDownloadState.Failed).reason.contains("안내된 버전"))
        assertFalse(apkFile.exists())
    }

    @Test
    fun `rejects archive not newer than installed app`() = runBlocking {
        val payload = "apk-v10".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
        val updater = updater(archiveVersionCode = 10, currentVersionCode = 10)

        updater.downloadApk(url, sha256Hex(payload), expectedVersionCode = null)

        val state = updater.state.value
        assertTrue(state is ApkDownloadState.Failed)
        assertTrue((state as ApkDownloadState.Failed).reason.contains("높지 않습니다"))
        assertFalse(apkFile.exists())
    }

    @Test
    fun `start download runs in updater scope and ignores duplicate start`() = runBlocking {
        val payload = "apk-v12".toByteArray()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                .setHeadersDelay(300, TimeUnit.MILLISECONDS),
        )
        val updater = updater(archiveVersionCode = 12)

        assertTrue(updater.startDownload(url, sha256Hex(payload), 12))
        assertFalse(updater.startDownload(url, sha256Hex(payload), 12))
        withTimeout(5_000L) { updater.state.first { it is ApkDownloadState.ReadyToInstall } }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `cancelling download cancels blocked read and deletes partial file`() = runBlocking {
        // 1MB 를 아주 천천히 보내 읽기가 막혀 있게 한다(취소가 요청을 끊지 못하면 수십 초 걸림)
        val payload = ByteArray(1024 * 1024) { 7 }
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
                .throttleBody(4 * 1024, 1, TimeUnit.SECONDS),
        )
        val updater = updater(archiveVersionCode = 12)

        assertTrue(updater.startDownload(url, sha256Hex(payload), 12))
        withTimeout(5_000L) {
            while (!(apkFile.exists() && apkFile.length() > 0L)) delay(20)
        }
        assertTrue(updater.state.value is ApkDownloadState.Downloading)

        updater.cancelDownload()
        withTimeout(3_000L) { updater.state.first { it is ApkDownloadState.Idle } }
        // 진행 표시가 풀리고 받던 파일이 지워지며, 다시 시작할 수 있다
        withTimeout(3_000L) {
            while (apkFile.exists()) delay(20)
        }
        val retryPayload = "apk-v12-again".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(retryPayload)))
        withTimeout(3_000L) {
            while (!updater.startDownload(url, sha256Hex(retryPayload), 12)) delay(20)
        }
        withTimeout(5_000L) { updater.state.first { it is ApkDownloadState.ReadyToInstall } }
        Unit
    }
}
