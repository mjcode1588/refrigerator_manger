package com.fridge.manager.core.datastore

import com.fridge.manager.core.error.UserFacingException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformLatest
import java.io.IOException
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.UnrecoverableKeyException
import javax.crypto.BadPaddingException
import javax.crypto.IllegalBlockSizeException

/** Phase 89: 키 저장소·암복호화 오류 종류 */
enum class TokenKeyErrorKind {
    /** 키 자체가 깨짐(복구 불가·영구 무효화·잘못된 키). 새 키를 만들어야 한다. */
    KEY_BROKEN,

    /** 저장된 암호문이 깨졌거나 형식이 틀림(인증 태그 불일치·Base64 오류 등). 다시 읽어도 같다. */
    CIPHERTEXT_INVALID,

    /** 키 저장소 일시 오류(`KeyStoreException`·`ProviderException` 등). 잠시 뒤 다시 하면 될 수 있다. */
    TRANSIENT,
}

/**
 * Phase 89: 키 저장소 오류를 나눈다. 원인 사슬을 바깥부터 따라가며 처음 맞는 종류를 쓰고,
 * 아무것도 맞지 않으면 일시 오류로 본다(일시 오류를 영구 오류로 오판해 키를 지우거나 로그아웃시키지 않도록).
 */
object TokenKeyErrors {
    fun classify(err: Throwable): TokenKeyErrorKind {
        val seen = HashSet<Throwable>()
        var current: Throwable? = err
        while (current != null && seen.add(current)) {
            when (current) {
                // AEADBadTagException 은 BadPaddingException 의 하위 형식
                is BadPaddingException,
                is IllegalBlockSizeException,
                is InvalidAlgorithmParameterException,
                is IllegalArgumentException,
                -> return TokenKeyErrorKind.CIPHERTEXT_INVALID
                // KeyPermanentlyInvalidatedException 은 InvalidKeyException 의 하위 형식
                is UnrecoverableKeyException,
                is InvalidKeyException,
                -> return TokenKeyErrorKind.KEY_BROKEN
            }
            current = current.cause
        }
        return TokenKeyErrorKind.TRANSIENT
    }
}

/** Phase 89: 토큰 복호화 결과(값·영구 무효·일시 오류). */
sealed interface TokenDecryptResult {
    /** 읽은 값. 저장된 값이 없으면 null, 예전 평문 저장 값은 그대로. */
    data class Value(val token: String?) : TokenDecryptResult

    /** 암호문이 깨졌거나 키가 무효화되어 다시 읽어도 못 읽는다(로그아웃 상태로 본다). */
    data object Invalid : TokenDecryptResult

    /** 키 저장소 일시 오류. 마지막 값을 유지하고 다시 시도한다. */
    data class Transient(val cause: Throwable) : TokenDecryptResult
}

/**
 * Phase 89: 일시 오류가 계속되어 토큰을 읽지 못했다. 토큰이 없는 것(로그아웃)과 구분하려고 던진다.
 * `IOException` 이라 OkHttp 요청은 연결 실패처럼 끝나고, 세션을 지우지 않는다.
 */
class TokenUnavailableException(cause: Throwable? = null) :
    IOException(MESSAGE, cause), UserFacingException {
    companion object {
        const val MESSAGE = "로그인 정보를 잠시 읽지 못했어요. 잠시 후 다시 시도해 주세요."
    }
}

object TokenReadRetry {
    /** 짧은 재시도 간격: 처음 읽기 뒤 두 번 더 시도한다. */
    val SHORT_BACKOFF_MS: List<Long> = listOf(50L, 150L)

    /** 화면 흐름에서 짧은 재시도로도 못 읽었을 때 점점 길게 기다리는 간격(마지막 값 반복). */
    val LONG_BACKOFF_MS: List<Long> = listOf(1_000L, 2_000L, 5_000L)

    /** 일시 오류면 [backoffMs] 간격으로 다시 시도하고, 값·영구 무효가 나오면 바로 돌려준다. */
    suspend fun run(
        backoffMs: List<Long> = SHORT_BACKOFF_MS,
        sleep: suspend (Long) -> Unit = { delay(it) },
        attempt: suspend () -> TokenDecryptResult,
    ): TokenDecryptResult {
        var result = attempt()
        for (wait in backoffMs) {
            if (result !is TokenDecryptResult.Transient) return result
            sleep(wait)
            result = attempt()
        }
        return result
    }
}

/**
 * Phase 89: 저장된 암호문 흐름을 토큰 흐름으로 바꾼다. 일시 오류면 아무것도 내보내지 않아(화면은 마지막 값 유지)
 * [longBackoffMs] 간격(마지막 간격 반복)으로 다시 읽고, 새 암호문이 오면 진행 중인 재시도를 버린다.
 * 영구 무효는 null(로그아웃 상태)로 내보낸다.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<String?>.decryptKeepingLast(
    longBackoffMs: List<Long> = TokenReadRetry.LONG_BACKOFF_MS,
    sleep: suspend (Long) -> Unit = { delay(it) },
    read: suspend (String?) -> TokenDecryptResult,
): Flow<String?> = transformLatest { stored ->
    var result = read(stored)
    var retry = 0
    while (result is TokenDecryptResult.Transient) {
        sleep(longBackoffMs[minOf(retry, longBackoffMs.lastIndex)])
        retry++
        result = read(stored)
    }
    emit((result as? TokenDecryptResult.Value)?.token)
}
