package com.fridge.manager.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 82 — 진단 보고를 보낸 뒤에는 보낸 기록만 지워 같은 보고를 다시 보내지 않는다. */
class DiagnosticLogStoreTest {

    private fun DiagnosticLogStore.add(path: String) =
        record(method = "GET", path = path, errorKind = DiagnosticErrorKind.TIMEOUT, summary = "지연")

    @Test
    fun removesOnlySentEvents() {
        val store = DiagnosticLogStore()
        val a = store.add("/a")
        val b = store.add("/b")
        val sent = store.events.value.map { it.id }.toSet()
        val c = store.add("/c") // 보내는 사이 새로 생긴 기록

        store.removeAll(sent)

        assertEquals(listOf(c.id), store.events.value.map { it.id })
        assertTrue(a.id in sent && b.id in sent)
    }

    @Test
    fun removingAllSentLeavesNothingToResend() {
        val store = DiagnosticLogStore()
        store.add("/a")
        store.add("/b")

        store.removeAll(store.events.value.map { it.id }.toSet())

        assertTrue(store.events.value.isEmpty())
    }

    @Test
    fun emptyIdsKeepsEvents() {
        val store = DiagnosticLogStore()
        store.add("/a")

        store.removeAll(emptySet())

        assertEquals(1, store.events.value.size)
    }
}
