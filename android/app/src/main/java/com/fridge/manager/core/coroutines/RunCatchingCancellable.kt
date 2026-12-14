package com.fridge.manager.core.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * Phase 53: 코루틴 취소를 실패로 삼키지 않는 `runCatching`.
 *
 * 표준 `runCatching` 은 `CancellationException` 까지 잡아, 가구 전환·로그아웃으로 작업을 취소해도
 * `onFailure` 가 실행되어 새 화면에 오류 카드·안내가 뜨는 문제가 있었다. 취소는 그대로 다시 던지고,
 * 블록 안 `withTimeout` 이 낸 [TimeoutCancellationException] 만은 일반 실패로 돌려준다.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (err: TimeoutCancellationException) {
        Result.failure(err)
    } catch (err: CancellationException) {
        throw err
    } catch (err: Throwable) {
        Result.failure(err)
    }
}
