package com.fridge.manager.core.update

import com.fridge.manager.core.datastore.AuthTokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class InAppApkUpdaterTest {

    private lateinit var server: MockWebServer
    private lateinit var tempCacheDir: File

    private class FakeTokenStore(var token: String? = "test-jwt") : AuthTokenStore {
        override suspend fun getAccessToken(): String? = token
        override suspend fun getRefreshToken(): String? = null
        override suspend fun saveTokens(accessToken: String, refreshToken: String, nickname: String) {}
        override suspend fun clear() {
            token = null
        }
    }

    // Phase 96: 검증기가 APK versionCode 를 돌려준다(기본은 현재 앱보다 충분히 높은 값)
    private class FakeArchiveVerifier(
        var outcome: Result<Long> = Result.success(1_000_000L),
    ) : ApkArchiveVerifier {
        override fun verify(apkFile: File): Result<Long> = outcome
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempCacheDir = Files.createTempDirectory("apk_updater_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempCacheDir.deleteRecursively()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun buildClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    @Test
    fun `rejects non-https download url without hitting network`() = runBlocking {
        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore(),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = false,
        )
        val dummySha = sha256Hex("apk".toByteArray())
        updater.downloadApk(server.url("/api/v1/releases/android/latest.apk").toString(), dummySha)

        assertTrue(updater.state.value is ApkDownloadState.Failed)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `rejects untrusted host and omits bearer token`() = runBlocking {
        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore("secret-jwt"),
            allowedOrigin = "https://myfridges.duckdns.org/api/v1/".toHttpUrlOrNull(),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = true,
        )
        val dummySha = sha256Hex("apk".toByteArray())
        updater.downloadApk(server.url("/api/v1/releases/android/latest.apk").toString(), dummySha)

        assertTrue(updater.state.value is ApkDownloadState.Failed)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `rejects non-release path on allowed host`() = runBlocking {
        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore(),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = true,
        )
        val dummySha = sha256Hex("apk".toByteArray())
        updater.downloadApk(server.url("/evil/payload.apk").toString(), dummySha)

        assertTrue(updater.state.value is ApkDownloadState.Failed)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `rejects missing or malformed sha256`() = runBlocking {
        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore(),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = true,
        )
        val url = server.url("/api/v1/releases/android/latest.apk").toString()

        updater.downloadApk(url, null)
        assertTrue(updater.state.value is ApkDownloadState.Failed)

        updater.downloadApk(url, "not-a-valid-sha")
        assertTrue(updater.state.value is ApkDownloadState.Failed)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `rejects http redirect response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "https://attacker.example/evil.apk"),
        )
        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore(),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = true,
        )
        val dummySha = sha256Hex("apk".toByteArray())
        updater.downloadApk(server.url("/api/v1/releases/android/latest.apk").toString(), dummySha)

        assertTrue(updater.state.value is ApkDownloadState.Failed)
    }

    @Test
    fun `rejects oversized apk and deletes partial file`() = runBlocking {
        val payload = ByteArray(128) { 0x42 }
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(payload)))

        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore(),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = true,
            maxApkBytes = 64L,
        )
        updater.downloadApk(
            server.url("/api/v1/releases/android/latest.apk").toString(),
            sha256Hex(payload),
        )

        assertTrue(updater.state.value is ApkDownloadState.Failed)
        val updateDir = File(tempCacheDir, "apk_updates")
        assertFalse(File(updateDir, "fridge-manager-update.apk").exists())
    }

    @Test
    fun `rejects sha256 mismatch and deletes downloaded file`() = runBlocking {
        val payload = "tampered-apk-bytes".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(payload)))

        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore(),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = true,
        )
        val wrongSha = sha256Hex("expected-clean-apk".toByteArray())
        updater.downloadApk(
            server.url("/api/v1/releases/android/latest.apk").toString(),
            wrongSha,
        )

        val state = updater.state.value
        assertTrue(state is ApkDownloadState.Failed)
        assertTrue((state as ApkDownloadState.Failed).reason.contains("SHA-256"))
        assertFalse(File(File(tempCacheDir, "apk_updates"), "fridge-manager-update.apk").exists())
    }

    @Test
    fun `rejects signature or package mismatch and deletes downloaded file`() = runBlocking {
        val payload = "signed-by-attacker".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(payload)))

        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore(),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(
                Result.failure(SecurityException("업데이트 APK의 서명 인증서가 현재 앱과 일치하지 않습니다.")),
            ),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { true },
            allowHttpForTesting = true,
        )
        updater.downloadApk(
            server.url("/api/v1/releases/android/latest.apk").toString(),
            sha256Hex(payload),
        )

        val state = updater.state.value
        assertTrue(state is ApkDownloadState.Failed)
        assertTrue((state as ApkDownloadState.Failed).reason.contains("서명 인증서"))
        assertFalse(File(File(tempCacheDir, "apk_updates"), "fridge-manager-update.apk").exists())
    }

    @Test
    fun `downloads and verifies sha256 and signature then transitions permission state`() = runBlocking {
        val payload = "valid-signed-apk-content".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(payload)))

        var installAllowed = false
        val updater = InAppApkUpdater(
            context = null,
            okHttpClient = buildClient(),
            tokenStore = FakeTokenStore("jwt-for-release"),
            allowedOrigin = server.url("/"),
            archiveVerifier = FakeArchiveVerifier(),
            cacheDirProvider = { tempCacheDir },
            canRequestInstallsProvider = { installAllowed },
            allowHttpForTesting = true,
        )
        updater.downloadApk(
            server.url("/api/v1/releases/android/latest.apk").toString(),
            sha256Hex(payload),
        )

        val recorded = server.takeRequest()
        assertEquals("Bearer jwt-for-release", recorded.getHeader("Authorization"))
        assertTrue(updater.state.value is ApkDownloadState.PermissionRequired)

        installAllowed = true
        updater.refreshInstallPermissionState()
        assertTrue(updater.state.value is ApkDownloadState.ReadyToInstall)
    }

    // ---- Phase 77 ----

    private fun updaterWith(
        tokenStore: AuthTokenStore,
        refresh: (String?) -> String? = { null },
    ) = InAppApkUpdater(
        context = null,
        okHttpClient = buildClient(),
        tokenStore = tokenStore,
        allowedOrigin = server.url("/"),
        archiveVerifier = FakeArchiveVerifier(),
        cacheDirProvider = { tempCacheDir },
        canRequestInstallsProvider = { true },
        allowHttpForTesting = true,
        refreshAccessToken = refresh,
    )

    @Test
    fun `refreshes expired access token once on 401 and retries download`() = runBlocking {
        val payload = "apk-after-refresh".toByteArray()
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(payload)))
        val refreshedWith = mutableListOf<String?>()
        val updater = updaterWith(FakeTokenStore("expired-jwt")) { failed ->
            refreshedWith += failed
            "fresh-jwt"
        }

        updater.downloadApk(server.url("/api/v1/releases/android/latest.apk").toString(), sha256Hex(payload))

        assertEquals(listOf<String?>("expired-jwt"), refreshedWith)
        assertEquals("Bearer expired-jwt", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer fresh-jwt", server.takeRequest().getHeader("Authorization"))
        assertTrue(updater.state.value is ApkDownloadState.ReadyToInstall)
    }

    @Test
    fun `fails with login guidance when refresh is not possible after 401`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        val updater = updaterWith(FakeTokenStore("expired-jwt")) { null }

        updater.downloadApk(
            server.url("/api/v1/releases/android/latest.apk").toString(),
            sha256Hex("x".toByteArray()),
        )

        val state = updater.state.value
        assertTrue(state is ApkDownloadState.Failed)
        assertTrue((state as ApkDownloadState.Failed).reason.contains("다시 로그인"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `second download request while downloading is ignored`() = runBlocking {
        val payload = "slow-apk".toByteArray()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(String(payload))
                .setHeadersDelay(400, java.util.concurrent.TimeUnit.MILLISECONDS),
        )
        val updater = updaterWith(FakeTokenStore())
        val url = server.url("/api/v1/releases/android/latest.apk").toString()

        val first = launch(Dispatchers.IO) { updater.downloadApk(url, sha256Hex(payload)) }
        withTimeout(2_000L) { updater.state.first { it is ApkDownloadState.Downloading } }
        updater.downloadApk(url, sha256Hex(payload))
        first.join()

        assertEquals(1, server.requestCount)
        assertTrue(updater.state.value is ApkDownloadState.ReadyToInstall)
    }

    @Test
    fun `leftover apk is deleted at launch but kept while install is pending`() = runBlocking {
        val updateDir = File(tempCacheDir, "apk_updates").apply { mkdirs() }
        val leftover = File(updateDir, "fridge-manager-update.apk").apply { writeText("old") }
        val idle = updaterWith(FakeTokenStore())
        assertTrue(idle.cleanupLeftoverApk())
        assertFalse(leftover.exists())

        val payload = "ready-apk".toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(String(payload)))
        val ready = updaterWith(FakeTokenStore())
        ready.downloadApk(server.url("/api/v1/releases/android/latest.apk").toString(), sha256Hex(payload))
        assertTrue(ready.state.value is ApkDownloadState.ReadyToInstall)

        assertFalse(ready.cleanupLeftoverApk())
        assertTrue(File(updateDir, "fridge-manager-update.apk").exists())
    }
}
