package com.fridge.manager.core.datastore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class TokenCipherTest {

    private class FakeKeyProvider(
        private var failFirstCalls: Int = 0,
        private val permanentFailure: Boolean = false,
    ) : SecretKeyProvider {
        var deleteCount = 0
        private var currentKey: SecretKey = generateAesKey()

        override fun getOrCreateKey(): SecretKey {
            if (permanentFailure) {
                throw IllegalStateException("Keystore permanently unavailable")
            }
            if (failFirstCalls > 0) {
                failFirstCalls -= 1
                throw IllegalStateException("Key invalidated")
            }
            return currentKey
        }

        override fun deleteKey() {
            deleteCount += 1
            currentKey = generateAesKey()
        }

        private fun generateAesKey(): SecretKey {
            return KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }

    @Test
    fun `encrypts with enc_v1 prefix and decrypts round trip`() {
        val cipher = TokenCipher(FakeKeyProvider())
        val encrypted = cipher.encrypt("my-super-secret-jwt")

        assertTrue(encrypted.startsWith("enc:v1:"))
        assertFalse(encrypted.contains("my-super-secret-jwt"))
        assertEquals("my-super-secret-jwt", cipher.decrypt(encrypted))
    }

    @Test
    fun `decrypt keeps legacy plaintext compatibility and returns null for malformed payload`() {
        val cipher = TokenCipher(FakeKeyProvider())
        assertEquals("legacy-plain-token", cipher.decrypt("legacy-plain-token"))
        assertNull(cipher.decrypt("enc:v1:invalid-payload-without-colon"))
        assertNull(cipher.decrypt("enc:v1:bad_iv:bad_ct"))
    }

    @Test
    fun `encrypt retries once without deleting key on transient keystore failure`() {
        // Phase 89: 일시 오류(키 깨짐 아님)에서는 키를 지우지 않고 같은 키로 한 번 더 시도한다
        val provider = FakeKeyProvider(failFirstCalls = 1)
        val cipher = TokenCipher(provider, sleeper = {})

        val encrypted = cipher.encrypt("recovered-token")
        assertEquals(0, provider.deleteCount)
        assertTrue(encrypted.startsWith("enc:v1:"))
        assertNotNull(cipher.decrypt(encrypted))
        assertEquals("recovered-token", cipher.decrypt(encrypted))
    }

    @Test(expected = TokenEncryptionException::class)
    fun `encrypt throws TokenEncryptionException instead of returning plaintext when keystore fails permanently`() {
        val cipher = TokenCipher(FakeKeyProvider(permanentFailure = true), sleeper = {})
        cipher.encrypt("must-not-be-stored-as-plaintext")
    }

    @Test
    fun `blank plaintext returns as is`() {
        val cipher = TokenCipher(FakeKeyProvider(permanentFailure = true))
        assertEquals("", cipher.encrypt(""))
        assertEquals("   ", cipher.encrypt("   "))
    }
}
