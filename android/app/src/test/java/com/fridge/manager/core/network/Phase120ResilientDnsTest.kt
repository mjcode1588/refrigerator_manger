package com.fridge.manager.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class Phase120ResilientDnsTest {

    private val host = "fridge.example.test"

    private fun ip(a: Int, b: Int, c: Int, d: Int): InetAddress =
        InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))

    private class FakeStore(var value: StoredDnsAddresses? = null) : DnsAddressStore {
        var writes = 0
        override fun read(hostname: String): StoredDnsAddresses? = value
        override fun write(hostname: String, value: StoredDnsAddresses) {
            writes++
            this.value = value
        }
    }

    /** Runs nothing until [runAll] is called, so we can check what lookup did without waiting. */
    private class QueuedExecutor : Executor {
        val queue = ArrayDeque<Runnable>()
        private var direct = false
        override fun execute(command: Runnable) {
            // while draining, nested tasks (the DoH queries of a refresh) run inline like a thread pool would
            if (direct) command.run() else queue.addLast(command)
        }
        fun runAll() {
            direct = true
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
    }

    private val directExecutor = Executor { it.run() }

    @Test
    fun systemDnsSuccessIsReturnedAndStoredOnlyWhenChanged() {
        val store = FakeStore()
        var system = listOf(ip(10, 0, 0, 1))
        var now = 0L
        val resolver = ResilientDnsResolver(
            systemLookup = { system },
            dohQueries = listOf({ _ -> fail("doh should not be used"); null }),
            store = store,
            now = { now },
            executor = directExecutor,
        )
        assertEquals(system, resolver.lookup(host))
        assertEquals(1, store.writes)
        now += 60_000L
        resolver.lookup(host)
        resolver.lookup(host)
        assertEquals(1, store.writes)
        system = listOf(ip(10, 0, 0, 2))
        resolver.lookup(host)
        assertEquals(2, store.writes)
        assertEquals(listOf("10.0.0.2"), store.value?.ips)
    }

    @Test
    fun cachedAddressIsReturnedFirstAndDohRefreshRunsInBackground() {
        val store = FakeStore(StoredDnsAddresses(listOf("10.0.0.9"), savedAtMs = 0L))
        val executor = QueuedExecutor()
        var dohCalls = 0
        val resolver = ResilientDnsResolver(
            systemLookup = { throw UnknownHostException(it) },
            dohQueries = listOf({ _ -> dohCalls++; listOf(ip(10, 0, 0, 7)) }),
            store = store,
            now = { 1_000L },
            executor = executor,
        )
        // returned without running any DoH query
        assertEquals(listOf(ip(10, 0, 0, 9)), resolver.lookup(host))
        assertEquals(0, dohCalls)
        assertEquals(1, executor.queue.size)
        // a second failure while refresh is pending does not queue another refresh
        resolver.lookup(host)
        assertEquals(1, executor.queue.size)

        executor.runAll()
        assertEquals(1, dohCalls)
        assertEquals(listOf("10.0.0.7"), store.value?.ips)
        assertEquals(listOf(ip(10, 0, 0, 7)), resolver.lookup(host))
    }

    @Test
    fun backgroundRefreshIsLimitedToOncePerInterval() {
        val store = FakeStore(StoredDnsAddresses(listOf("10.0.0.9"), savedAtMs = 0L))
        var now = 1_000L
        var dohCalls = 0
        val resolver = ResilientDnsResolver(
            systemLookup = { throw UnknownHostException(it) },
            dohQueries = listOf({ _ -> dohCalls++; null }),
            store = store,
            now = { now },
            executor = directExecutor,
        )
        resolver.lookup(host)
        resolver.lookup(host)
        assertEquals(1, dohCalls)
        now += ResilientDnsResolver.BACKGROUND_REFRESH_INTERVAL_MS
        resolver.lookup(host)
        assertEquals(2, dohCalls)
        // failed refresh keeps the old address
        assertEquals(listOf("10.0.0.9"), store.value?.ips)
    }

    @Test
    fun expiredCacheIsNotUsedAndDohIsQueried() {
        val store = FakeStore(StoredDnsAddresses(listOf("10.0.0.9"), savedAtMs = 0L))
        val resolver = ResilientDnsResolver(
            systemLookup = { throw UnknownHostException(it) },
            dohQueries = listOf({ _ -> listOf(ip(10, 0, 0, 5)) }),
            store = store,
            now = { ResilientDnsResolver.CACHE_TTL_MS + 1 },
            executor = directExecutor,
        )
        assertEquals(listOf(ip(10, 0, 0, 5)), resolver.lookup(host))
        assertEquals(listOf("10.0.0.5"), store.value?.ips)
    }

    @Test
    fun withoutCacheDohEndpointsAreQueriedInParallel() {
        val pool = Executors.newCachedThreadPool()
        try {
            val slowStarted = CountDownLatch(1)
            val release = CountDownLatch(1)
            val resolver = ResilientDnsResolver(
                systemLookup = { throw UnknownHostException(it) },
                dohQueries = listOf(
                    { _ -> slowStarted.countDown(); release.await(5, TimeUnit.SECONDS); listOf(ip(10, 0, 0, 1)) },
                    { _ -> listOf(ip(10, 0, 0, 2)) },
                ),
                store = FakeStore(),
                now = { 0L },
                executor = pool,
                parallelWaitMs = 3_000L,
            )
            val started = System.nanoTime()
            val result = resolver.lookup(host)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            // the fast endpoint wins without waiting for the slow one
            assertEquals(listOf(ip(10, 0, 0, 2)), result)
            assertTrue("took $elapsedMs ms", elapsedMs < 2_000)
            assertTrue(slowStarted.await(2, TimeUnit.SECONDS))
            release.countDown()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun allDohFailuresWithoutCacheThrowUnknownHost() {
        val resolver = ResilientDnsResolver(
            systemLookup = { emptyList() },
            dohQueries = listOf({ _ -> null }, { _ -> throw RuntimeException("boom") }),
            store = FakeStore(),
            now = { 0L },
            executor = directExecutor,
        )
        try {
            resolver.lookup(host)
            fail("expected UnknownHostException")
        } catch (e: UnknownHostException) {
            assertTrue(e.message!!.contains(host))
        }
    }

    @Test
    fun parallelWaitTimesOutWhenNoEndpointAnswers() {
        val pool = Executors.newCachedThreadPool()
        try {
            val release = CountDownLatch(1)
            val resolver = ResilientDnsResolver(
                systemLookup = { throw UnknownHostException(it) },
                dohQueries = listOf({ _ -> release.await(5, TimeUnit.SECONDS); listOf(ip(10, 0, 0, 1)) }),
                store = FakeStore(),
                now = { 0L },
                executor = pool,
                parallelWaitMs = 100L,
            )
            val started = System.nanoTime()
            try {
                resolver.lookup(host)
                fail("expected UnknownHostException")
            } catch (expected: UnknownHostException) {
            }
            assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
            release.countDown()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun persistPolicyWritesOnChangeOrWhenTimestampIsStale() {
        val ttl = ResilientDnsResolver.CACHE_TTL_MS
        assertTrue(DnsPersistPolicy.shouldWrite(null, listOf("1.1.1.1"), 0L, ttl))
        val prev = StoredDnsAddresses(listOf("1.1.1.1", "2.2.2.2"), savedAtMs = 0L)
        assertFalse(DnsPersistPolicy.shouldWrite(prev, listOf("2.2.2.2", "1.1.1.1"), 1_000L, ttl))
        assertTrue(DnsPersistPolicy.shouldWrite(prev, listOf("1.1.1.1"), 1_000L, ttl))
        assertFalse(DnsPersistPolicy.shouldWrite(prev, listOf("1.1.1.1", "2.2.2.2"), ttl / 2, ttl))
        assertTrue(DnsPersistPolicy.shouldWrite(prev, listOf("1.1.1.1", "2.2.2.2"), ttl / 2 + 1, ttl))
    }
}
