package com.fridge.manager.ui.main

import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 102 — 같은 장보기 품목의 체크·해제 연타는 누른 순서대로 보낸다(Phase 79 [KeyedSerialRunner] 재사용).
 * 첫 요청이 늦게 끝나도 두 번째 요청이 먼저 서버에 닿지 않는다.
 */
class Phase102PurchaseToggleOrderTest {

    @Test
    fun togglesOfSameItemAreSentInTapOrder(): Unit = runBlocking {
        val runner = KeyedSerialRunner<Long>()
        val sent = Collections.synchronizedList(mutableListOf<Boolean>())
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()

        val check = async(Dispatchers.Default) {
            runner.run(5L) {
                firstStarted.complete(Unit)
                releaseFirst.await() // 느린 첫 요청
                sent += true
            }
        }
        withTimeout(5_000) { firstStarted.await() }
        val uncheck = async(Dispatchers.Default) { runner.run(5L) { sent += false } }
        delay(100)
        assertEquals("앞선 체크가 끝나기 전에 해제를 보내지 않는다", emptyList<Boolean>(), sent.toList())

        releaseFirst.complete(Unit)
        withTimeout(5_000) { check.await(); uncheck.await() }

        assertEquals(listOf(true, false), sent.toList())
        assertEquals(0, runner.activeKeyCount())
    }

    @Test
    fun differentItemsAreNotBlockedByEachOther(): Unit = runBlocking {
        val runner = KeyedSerialRunner<Long>()
        val releaseFirst = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()

        val slow = async(Dispatchers.Default) {
            runner.run(5L) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
        }
        withTimeout(5_000) { firstStarted.await() }
        val other = withTimeout(5_000) { runner.run(6L) { "sent" } }

        assertEquals("sent", other)
        releaseFirst.complete(Unit)
        withTimeout(5_000) { slow.await() }
    }
}
