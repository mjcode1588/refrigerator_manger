package com.fridge.manager.core.datastore

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android Keystore 기반 AES-256-GCM 토큰 암복호화 유틸리티.
 * - 암호문 포맷: "enc:v1:<base64(iv)>:<base64(ciphertext)>"
 * - 기존 평문 저장 값("enc:v1:" 접두어 없음)은 무중단 마이그레이션을 위해 그대로 반환합니다.
 */
@Singleton
class TokenCipher @Inject constructor() {

    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return plaintext
        val secretKey = getOrCreateKey() ?: return plaintext
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val ctB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            "$PREFIX$ivB64:$ctB64"
        }.getOrElse { plaintext }
    }

    fun decrypt(stored: String?): String? {
        if (stored.isNullOrBlank()) return stored
        if (!stored.startsWith(PREFIX)) {
            // 기존 평문 저장 토큰 호환
            return stored
        }
        val secretKey = getOrCreateKey() ?: return null
        return runCatching {
            val payload = stored.removePrefix(PREFIX)
            val sep = payload.indexOf(':')
            if (sep <= 0) return null
            val iv = Base64.decode(payload.substring(0, sep), Base64.NO_WRAP)
            val ciphertext = Base64.decode(payload.substring(sep + 1), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey? {
        return runCatching {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
            if (existing != null) return@runCatching existing.secretKey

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
            generator.generateKey()
        }.getOrNull()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "fridge_manager_auth_token_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFIX = "enc:v1:"
    }
}
