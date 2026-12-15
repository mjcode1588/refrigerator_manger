package com.fridge.manager.core.datastore

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

/** Phase 89 — 토큰 암호화 키 일시 오류·복호화 결과 구분·재시도·캐시 */
class Phase89TokenTest {

    /** 다음 [failures] 번의 키 요청에서 차례로 예외를 던지는 키 제공자. */
    private class ScriptedKeyProvider : SecretKeyProvider {
        val failures = ArrayDeque<Throwable>()
        var keyRequests = 0
        var deleteCount = 0
        var key: SecretKey = newKey()

        override fun getOrCreateKey(): SecretKey {
            keyRequests++
            failures.removeFirstOrNull()?.let { throw it }
            return key
        }

        override fun deleteKey() {
            deleteCount++
            key = newKey()
        }
    }

    @Test
    fun `encryptAll uses one key for both tokens and transient failure does not delete key`() {
        val provider = ScriptedKeyProvider()
        provider.failures += KeyStoreException("일시 오류")
        val cipher = TokenCipher(provider, sleeper = {})

        val (access, refresh) = cipher.encryptAll(listOf("A1", "R1"))

        assertEquals(0, provider.deleteCount)
        // 첫 시도 실패 + 다시 시도 1번 = 키 요청 2번(토큰마다 따로 받지 않음)
        assertEquals(2, provider.keyRequests)
        val fresh = TokenCipher(provider, sleeper = {})
        assertEquals("A1", fresh.decrypt(access))
        assertEquals("R1", fresh.decrypt(refresh))
    }

    @Test
    fun `encryptAll recreates key only when broken and re-encrypts both with new key`() {
        val provider = ScriptedKeyProvider()
        val oldKey = provider.key
        provider.failures += UnrecoverableKeyException("키 복구 불가")
        val cipher = TokenCipher(provider, sleeper = {})

        val (access, refresh) = cipher.encryptAll(listOf("A1", "R1"))

        assertEquals(1, provider.deleteCount)
        assertTrue(provider.key !== oldKey)
        val fresh = TokenCipher(provider, sleeper = {})
        assertEquals("A1", fresh.decrypt(access))
        assertEquals("R1", fresh.decrypt(refresh))
    }

    @Test(expected = TokenEncryptionException::class)
    fun `encryptAll gives up after one transient retry without deleting key`() {
        val provider = ScriptedKeyProvider()
        provider.failures += ProviderException("1")
        provider.failures += ProviderException("2")
        try {
            TokenCipher(provider, sleeper = {}).encryptAll(listOf("A1", "R1"))
        } finally {
            assertEquals(0, provider.deleteCount)
        }
    }

    @Test
    fun `decryptResult separates value, invalid and transient`() {
        val provider = ScriptedKeyProvider()
        val stored = TokenCipher(provider, sleeper = {}).encrypt("A1")

        // 캐시 없는 새 인스턴스로 확인
        val cipher = TokenCipher(provider, sleeper = {})
        provider.failures += KeyStoreException("일시 오류")
        assertTrue(cipher.decryptResult(stored) is TokenDecryptResult.Transient)
        assertEquals(TokenDecryptResult.Value("A1"), cipher.decryptResult(stored))

        // 다른 키로 만든 암호문(인증 태그 불일치)·깨진 형식은 영구 무효
        val otherKeyStored = TokenCipher(ScriptedKeyProvider(), sleeper = {}).encrypt("A1")
        assertEquals(TokenDecryptResult.Invalid, cipher.decryptResult(otherKeyStored))
        assertEquals(TokenDecryptResult.Invalid, cipher.decryptResult("enc:v1:no-separator"))
        assertEquals(TokenDecryptResult.Invalid, cipher.decryptResult("enc:v1:%%%:%%%"))
        // 키 영구 무효화(KeyPermanentlyInvalidatedException 은 InvalidKeyException 하위)
        val another = TokenCipher(provider, sleeper = {})
        provider.failures += InvalidKeyException("키 무효화")
        assertEquals(TokenDecryptResult.Invalid, another.decryptResult(stored))
        // 값 없음·예전 평문
        assertEquals(TokenDecryptResult.Value(null), cipher.decryptResult(null))
        assertEquals(TokenDecryptResult.Value("plain"), cipher.decryptResult("plain"))
    }

    @Test
    fun `same ciphertext is served from memory cache until cleared`() {
        val provider = ScriptedKeyProvider()
        val cipher = TokenCipher(provider, sleeper = {})
        val stored = cipher.encrypt("A1")
        val requestsAfterSave = provider.keyRequests

        // 저장하며 캐시에 넣었으므로 키 저장소가 실패해도 읽힌다
        provider.failures += KeyStoreException("일시 오류")
        assertEquals(TokenDecryptResult.Value("A1"), cipher.decryptResult(stored))
        assertEquals(requestsAfterSave, provider.keyRequests)

        cipher.clearCache()
        assertTrue(cipher.decryptResult(stored) is TokenDecryptResult.Transient)
    }

    @Test
    fun `classify follows cause chain`() {
        assertEquals(TokenKeyErrorKind.CIPHERTEXT_INVALID, TokenKeyErrors.classify(AEADBadTagException()))
        assertEquals(TokenKeyErrorKind.CIPHERTEXT_INVALID, TokenKeyErrors.classify(IllegalArgumentException("base64")))
        assertEquals(
            TokenKeyErrorKind.KEY_BROKEN,
            TokenKeyErrors.classify(KeyStoreException("감쌈", UnrecoverableKeyException("깨짐"))),
        )
        assertEquals(TokenKeyErrorKind.TRANSIENT, TokenKeyErrors.classify(KeyStoreException("일시")))
        assertEquals(TokenKeyErrorKind.TRANSIENT, TokenKeyErrors.classify(ProviderException("일시")))
        assertEquals(TokenKeyErrorKind.TRANSIENT, TokenKeyErrors.classify(IllegalStateException("모름")))
    }

    @Test
    fun `read retry stops on value or invalid and gives up after short backoff`() = runBlocking {
        val sleeps = mutableListOf<Long>()
        val script = ArrayDeque(
            listOf(
                TokenDecryptResult.Transient(KeyStoreException()),
                TokenDecryptResult.Transient(KeyStoreException()),
                TokenDecryptResult.Value("A1"),
            ),
        )
        val ok = TokenReadRetry.run(sleep = { sleeps += it }) { script.removeFirst() }
        assertEquals(TokenDecryptResult.Value("A1"), ok)
        assertEquals(TokenReadRetry.SHORT_BACKOFF_MS, sleeps)

        sleeps.clear()
        val invalid = TokenReadRetry.run(sleep = { sleeps += it }) { TokenDecryptResult.Invalid }
        assertEquals(TokenDecryptResult.Invalid, invalid)
        assertTrue(sleeps.isEmpty())

        var attempts = 0
        val failed = TokenReadRetry.run(sleep = {}) {
            attempts++
            TokenDecryptResult.Transient(KeyStoreException())
        }
        assertTrue(failed is TokenDecryptResult.Transient)
        assertEquals(3, attempts)
    }

    @Test
    fun `token flow keeps last value on transient error and emits null only when invalid`() = runBlocking {
        val bTries = ArrayDeque(
            listOf<TokenDecryptResult>(
                TokenDecryptResult.Transient(KeyStoreException()),
                TokenDecryptResult.Transient(KeyStoreException()),
                TokenDecryptResult.Value("b"),
            ),
        )
        val sleeps = mutableListOf<Long>()
        val emitted = flowOf("A", "B", "C")
            .decryptKeepingLast(longBackoffMs = listOf(10L, 20L), sleep = { sleeps += it }) { stored ->
                when (stored) {
                    "A" -> TokenDecryptResult.Value("a")
                    "B" -> bTries.removeFirst()
                    else -> TokenDecryptResult.Invalid
                }
            }
            .toList()

        // 일시 오류 동안 null 을 내보내지 않는다(화면은 "a" 유지)
        assertEquals(listOf("a", "b", null), emitted)
        assertEquals(listOf(10L, 20L), sleeps)
    }
}
