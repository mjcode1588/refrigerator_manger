package com.fridge.manager.core.datastore

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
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
) : SecurityException(message, cause)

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
 * - 암호화 실패 시 평문 저장으로 폴백하지 않고 키 재생성 1회 재시도 후 TokenEncryptionException을 발생시킵니다.
 * - 기존 평문 저장 값("enc:v1:" 접두어 없음)은 무중단 마이그레이션을 위해 읽기 호환을 유지합니다.
 */
@Singleton
class TokenCipher internal constructor(
    private val keyProvider: SecretKeyProvider,
) {
    @Inject
    constructor() : this(AndroidKeyStoreSecretKeyProvider())

    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return plaintext
        val firstAttempt = runCatching {
            encryptWithKey(keyProvider.getOrCreateKey(), plaintext)
        }
        if (firstAttempt.isSuccess) {
            return firstAttempt.getOrThrow()
        }
        val firstErr = firstAttempt.exceptionOrNull()
        runCatching { keyProvider.deleteKey() }
        return runCatching {
            encryptWithKey(keyProvider.getOrCreateKey(), plaintext)
        }.getOrElse { secondErr ->
            throw TokenEncryptionException(
                "보안 키 저장소 토큰 암호화에 실패했습니다.",
                secondErr ?: firstErr,
            )
        }
    }

    fun decrypt(stored: String?): String? {
        if (stored.isNullOrBlank()) return stored
        if (!stored.startsWith(PREFIX)) {
            // 기존 평문 저장 토큰 호환
            return stored
        }
        return runCatching {
            val secretKey = keyProvider.getOrCreateKey()
            val payload = stored.removePrefix(PREFIX)
            val sep = payload.indexOf(':')
            if (sep <= 0) return null
            val iv = Base64.getDecoder().decode(payload.substring(0, sep))
            val ciphertext = Base64.getDecoder().decode(payload.substring(sep + 1))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        }.getOrNull()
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
    }
}
