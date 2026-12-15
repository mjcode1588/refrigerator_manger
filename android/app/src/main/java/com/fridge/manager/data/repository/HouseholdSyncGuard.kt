package com.fridge.manager.data.repository

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Phase 69: 늦게 도착한 목록 응답이 방금 한 변경을 덮어쓰지 않게 하는 가구별 변경 번호.
 *
 * - 변경(소비·폐기·이동·등록·수정·삭제 등)은 서버가 성공한 뒤 Room 을 고치는 동작을 [write] 로 감싼다.
 *   Room 반영과 번호 증가가 같은 잠금 안에서 일어난다.
 * - 목록 동기화는 요청을 보내기 전에 [epoch] 로 번호를 읽고, 응답을 받은 뒤 [replaceIfUnchanged] 로
 *   번호가 그대로일 때만 Room 을 통째로 바꾼다. 그 사이 변경이 있었으면 바꾸지 않고 `false` 를 돌려준다.
 *
 * 품목·보관 장소·장보기 목록마다 따로 하나씩 둔다. 잠금은 Room 쓰기 동안만 잡으며 네트워크 요청 중에는 잡지 않는다.
 */
class HouseholdSyncGuard {
    private val mutex = Mutex()
    private val epochs = HashMap<Long, Long>()

    /** 목록 요청을 보내기 직전에 읽는 현재 번호 */
    suspend fun epoch(householdId: Long): Long = mutex.withLock { epochs[householdId] ?: 0L }

    /** 서버가 성공한 변경을 Room 에 반영하고 번호를 올린다 */
    suspend fun <T> write(householdId: Long, block: suspend () -> T): T = mutex.withLock {
        try {
            block()
        } finally {
            // Room 반영이 실패해도 서버는 이미 바뀌었으므로 진행 중인 오래된 응답은 버린다
            epochs[householdId] = (epochs[householdId] ?: 0L) + 1
        }
    }

    /** 서버만 바뀌고 Room 은 뒤따르는 동기화로 맞추는 변경(보관 장소 수정 등)에서 번호만 올린다 */
    suspend fun bump(householdId: Long) {
        write(householdId) { }
    }

    /**
     * [seenEpoch] 이후 변경이 없을 때만 [replace] 를 실행한다.
     * @return 실행했으면 true, 그 사이 변경이 있어 건너뛰었으면 false
     */
    suspend fun replaceIfUnchanged(
        householdId: Long,
        seenEpoch: Long,
        replace: suspend () -> Unit,
    ): Boolean = mutex.withLock {
        if ((epochs[householdId] ?: 0L) != seenEpoch) return@withLock false
        replace()
        true
    }
}
