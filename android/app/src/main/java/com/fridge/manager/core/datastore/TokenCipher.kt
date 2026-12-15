package com.fridge.manager.core.datastore

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.fridge.manager.core.error.UserFacingException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

class TokenEncryptionException(
    message: String,
    cause: Throwable? = null,
) : SecurityException(message, cause), UserFacingException

internal interface SecretKeyProvider {
    fun getOrCreateKey(): SecretKey
    fun deleteKey()
}

internal class AndroidKeyStoreSecretKeyProvider : SecretKeyProvider {
    override fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER,
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override fun deleteKey() {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "fridge_manager_auth_token_key_v1"
    }
}

/**
 * Android Keystore 기반 AES-256-GCM 토큰 암복호화 유틸리티.
 * - 암호문 포맷: "enc:v1:<base64(iv)>:<base64(ciphertext)>"
 * - 암호화 실패 시 평문 저장으로 폴백하지 않고 [TokenEncryptionException]을 발생시킵니다.
 * - Phase 89: 여러 값(액세스·리프레시 토큰)을 키 하나로 함께 암호화합니다([encryptAll]). 실패하면 키를 지우지 않고
 *   한 번 다시 시도하고, 키가 정말 깨졌을 때([TokenKeyErrorKind.KEY_BROKEN])만 키를 새로 만들어 모든 값을 다시 암호화합니다.
 *   그래서 두 번째 값 암호화 중 일시 오류가 나도 먼저 암호화한 값을 못 읽게 되는 일이 없습니다.
 * - Phase 89: 복호화는 값·영구 무효·일시 오류 세 가지로 돌려주고([decryptResult]), 같은 암호문은 메모리에 캐시합니다.
 * - 기존 평문 저장 값("enc:v1:" 접두어 없음)은 무중단 마이그레이션을 위해 읽기 호환을 유지합니다.
 */
@Singleton
class TokenCipher internal constructor(
    private val keyProvider: SecretKeyProvider,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    @Inject
    constructor() : this(AndroidKeyStoreSecretKeyProvider())

    /** Phase 89: 암호문 → 평문 캐시(최근 몇 개만). 키 저장소를 매번 거치지 않게 한다. */
    private val plainCache = object : LinkedHashMap<String, String>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > CACHE_SIZE
    }

    fun encrypt(plaintext: String): String = encryptAll(listOf(plaintext)).single()

    /**
     * Phase 89: [plaintexts] 를 같은 키로 모두 암호화한다(빈 값은 그대로). 모두 성공하거나 예외를 던진다.
     * - 키가 깨짐: 키를 지우고 새 키로 처음부터 다시(한 번)
     * - 그 밖(일시 오류 등): 키를 지우지 않고 잠시 뒤 다시(한 번)
     */
    fun encryptAll(plaintexts: List<String>): List<String> {
        // 빈 값만 있으면 키 저장소를 거치지 않는다
        if (plaintexts.all { it.isBlank() }) return plaintexts
        var keyRecreated = false
        var retriesLeft = 1
        var lastErr: Throwable
        while (true) {
            try {
                val key = keyProvider.getOrCreateKey()
                val encrypted = plaintexts.map { if (it.isBlank()) it else encryptWithKey(key, it) }
                synchronized(plainCache) {
                    plaintexts.zip(encrypted).forEach { (plain, enc) ->
                        if (enc.startsWith(PREFIX)) plainCache[enc] = plain
                    }
                }
                return encrypted
            } catch (err: Exception) {
                lastErr = err
            }
            if (TokenKeyErrors.classify(lastErr) == TokenKeyErrorKind.KEY_BROKEN && !keyRecreated) {
                keyRecreated = true
                runCatching { keyProvider.deleteKey() }
                clearCache()
            } else if (retriesLeft > 0) {
                retriesLeft -= 1
                sleeper(ENCRYPT_RETRY_DELAY_MS)
            } else {
                throw TokenEncryptionException("보안 키 저장소 토큰 암호화에 실패했습니다.", lastErr)
            }
        }
    }

    /** 영구 무효면 null, 일시 오류면 [TokenUnavailableException]. 재시도는 호출부([TokenStorage])가 맡는다. */
    fun decrypt(stored: String?): String? = when (val result = decryptResult(stored)) {
        is TokenDecryptResult.Value -> result.token
        TokenDecryptResult.Invalid -> null
        is TokenDecryptResult.Transient -> throw TokenUnavailableException(result.cause)
    }

    /** Phase 89: 한 번 복호화해 값·영구 무효·일시 오류로 나눈다. */
    fun decryptResult(stored: String?): TokenDecryptResult {
        if (stored.isNullOrBlank()) return TokenDecryptResult.Value(stored)
        if (!stored.startsWith(PREFIX)) {
            // 기존 평문 저장 토큰 호환
            return TokenDecryptResult.Value(stored)
        }
        synchronized(plainCache) { plainCache[stored] }?.let { return TokenDecryptResult.Value(it) }
        val payload = stored.removePrefix(PREFIX)
        val sep = payload.indexOf(':')
        if (sep <= 0) return TokenDecryptResult.Invalid
        return try {
            val iv = Base64.getDecoder().decode(payload.substring(0, sep))
            val ciphertext = Base64.getDecoder().decode(payload.substring(sep + 1))
            val secretKey = keyProvider.getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
            synchronized(plainCache) { plainCache[stored] = plain }
            TokenDecryptResult.Value(plain)
        } catch (err: Exception) {
            when (TokenKeyErrors.classify(err)) {
                // 키가 깨졌으면 이 암호문은 다시 읽을 수 없다(다음 저장 때 새 키를 만든다)
                TokenKeyErrorKind.KEY_BROKEN,
                TokenKeyErrorKind.CIPHERTEXT_INVALID,
                -> TokenDecryptResult.Invalid
                TokenKeyErrorKind.TRANSIENT -> TokenDecryptResult.Transient(err)
            }
        }
    }

    /** Phase 89: 로그아웃·키 재생성 때 캐시를 비운다. */
    fun clearCache() {
        synchronized(plainCache) { plainCache.clear() }
    }

    private fun encryptWithKey(secretKey: SecretKey, plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val ivB64 = Base64.getEncoder().encodeToString(iv)
        val ctB64 = Base64.getEncoder().encodeToString(encrypted)
        return "$PREFIX$ivB64:$ctB64"
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFIX = "enc:v1:"
        private const val CACHE_SIZE = 4
        private const val ENCRYPT_RETRY_DELAY_MS = 50L
    }
}
