package com.fridge.manager.core.coroutines

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Phase 79: 같은 키(품목 id)의 동작을 한 번에 하나씩 차례로 실행한다. 수량 −/+ 를 빠르게 연달아 눌러도
 * 앞 요청이 끝나 최신 수량이 저장된 뒤에 다음 요청이 그 값을 읽어 계산하므로 누른 횟수만큼 반영된다.
 * 다른 키의 동작은 서로 기다리지 않는다. 쓰지 않는 키의 잠금은 실행이 끝나면 지운다.
 *
 * 같은 키를 이미 잡은 [run] 안에서 같은 키로 다시 [run] 하면 영원히 기다리므로 중첩해 부르지 않는다.
 * Phase 107: `ui.main` 에서 옮김(저장소의 장보기 체크 보내기·대기 체크 보내기 공용).
 */
class KeyedSerialRunner<K> {
    private val guard = Mutex()
    private val locks = HashMap<K, Entry>()

    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    suspend fun <T> run(key: K, block: suspend () -> T): T {
        val entry = guard.withLock {
            locks.getOrPut(key) { Entry() }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock { block() }
        } finally {
            withContext(NonCancellable) {
                guard.withLock {
                    entry.users--
                    if (entry.users == 0) locks.remove(key)
                }
            }
        }
    }

    /** 테스트용: 잠금이 남아 있는 키 수. */
    internal suspend fun activeKeyCount(): Int = guard.withLock { locks.size }
}
