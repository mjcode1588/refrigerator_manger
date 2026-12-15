package com.fridge.manager.core.network

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection

@Serializable
private data class DohAnswer(
    val type: Int = 0,
    val data: String = "",
)

@Serializable
private data class DohResponse(
    @SerialName("Status") val status: Int = -1,
    @SerialName("Answer") val answer: List<DohAnswer> = emptyList(),
)

/**
 * DuckDNS 등 무료 DDNS의 간헐적 DNS 타임아웃/UnknownHostException을 완화하는 복원력 있는 DNS 리졸버.
 * 1) 시스템 DNS 우선 조회 + IPv4 우선 정렬 + 성공 결과 메모리/SharedPreferences 캐시
 * 2) Phase 120: 시스템 DNS 실패 시 최근 정상 조회된 IP 캐시(24시간 TTL)를 먼저 돌려주고, DoH 는 백그라운드 갱신에만 씀
 * 3) 캐시가 없을 때만 Cloudflare(1.1.1.1) / Google(8.8.8.8) DoH(HTTPS) A 레코드를 동시에 조회(각 2초)
 * 4) Phase 120: SharedPreferences 는 IP 묶음이 바뀌었을 때(또는 저장 시각이 TTL 절반보다 오래됐을 때)만 씀
 */
@Singleton
class ResilientDns @Inject constructor(
    @ApplicationContext private val context: Context,
) : Dns {

    private val json = Json { ignoreUnknownKeys = true }

    private val resolver by lazy {
        ResilientDnsResolver(
            systemLookup = { Dns.SYSTEM.lookup(it) },
            dohQueries = listOf(
                { host -> queryDohEndpoint("https://1.1.1.1/dns-query?name=${URLEncoder.encode(host, "UTF-8")}&type=A") },
                { host -> queryDohEndpoint("https://8.8.8.8/resolve?name=${URLEncoder.encode(host, "UTF-8")}&type=A") },
            ),
            store = SharedPreferencesDnsAddressStore(context),
            now = { System.currentTimeMillis() },
            executor = DOH_EXECUTOR,
        )
    }

    override fun lookup(hostname: String): List<InetAddress> = resolver.lookup(hostname)

    private fun queryDohEndpoint(urlStr: String): List<InetAddress>? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = DOH_TIMEOUT_MS
                readTimeout = DOH_TIMEOUT_MS
                setRequestProperty("Accept", "application/dns-json")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val parsed = json.decodeFromString<DohResponse>(body)
                if (parsed.status != 0) return@runCatching null
                parsed.answer
                    .filter { it.type == 1 && it.data.isNotBlank() }
                    .mapNotNull { runCatching { InetAddress.getByName(it.data.trim()) }.getOrNull() }
                    .takeIf { it.isNotEmpty() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private companion object {
        /** Phase 120: 4초 → 2초. 두 곳을 동시에 묻는다. */
        const val DOH_TIMEOUT_MS = 2_000

        /** DoH 조회·백그라운드 갱신용 데몬 스레드(필요할 때만 만들고 쉬면 정리). */
        val DOH_EXECUTOR: Executor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "resilient-dns-doh").apply { isDaemon = true }
        }
    }
}

/** Phase 120: 마지막 정상 IP 저장소(시험에서 바꿔 끼움) */
interface DnsAddressStore {
    fun read(hostname: String): StoredDnsAddresses?
    fun write(hostname: String, value: StoredDnsAddresses)
}

data class StoredDnsAddresses(val ips: List<String>, val savedAtMs: Long)

private class SharedPreferencesDnsAddressStore(context: Context) : DnsAddressStore {
    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun read(hostname: String): StoredDnsAddresses? = runCatching {
        val savedAt = prefs.getLong("ts_$hostname", 0L)
        val rawIps = prefs.getString("ip_$hostname", null) ?: return@runCatching null
        if (savedAt == 0L) return@runCatching null
        val ips = rawIps.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (ips.isEmpty()) null else StoredDnsAddresses(ips, savedAt)
    }.getOrNull()

    override fun write(hostname: String, value: StoredDnsAddresses) {
        runCatching {
            prefs.edit()
                .putString("ip_$hostname", value.ips.joinToString(","))
                .putLong("ts_$hostname", value.savedAtMs)
                .apply()
        }
    }

    private companion object {
        const val PREFS_NAME = "resilient_dns_cache"
    }
}

/**
 * Phase 120 — [ResilientDns] 의 조회 순서(시험 가능하도록 분리).
 *
 * 1. 시스템 DNS 성공 → IPv4 우선 정렬, 캐시(바뀌었을 때만 저장)
 * 2. 실패 + 유효한(24시간) 캐시 있음 → 캐시를 바로 돌려주고 DoH 갱신은 [executor] 에서(호스트별 1분에 한 번, 겹치지 않게)
 * 3. 실패 + 캐시 없음 → DoH [dohQueries] 를 동시에 묻고 처음 성공한 결과(최대 [parallelWaitMs])
 * 4. 모두 실패 → [UnknownHostException]
 */
class ResilientDnsResolver(
    private val systemLookup: (String) -> List<InetAddress>,
    private val dohQueries: List<(String) -> List<InetAddress>?>,
    private val store: DnsAddressStore,
    private val now: () -> Long,
    private val executor: Executor,
    private val parallelWaitMs: Long = DEFAULT_PARALLEL_WAIT_MS,
    private val cacheTtlMs: Long = CACHE_TTL_MS,
    private val refreshIntervalMs: Long = BACKGROUND_REFRESH_INTERVAL_MS,
) {
    private data class CachedEntry(val addresses: List<InetAddress>, val savedAtMs: Long)

    private val memoryCache = ConcurrentHashMap<String, CachedEntry>()

    /** 저장소에 마지막으로 쓴(또는 읽은) 값. 같은 IP 묶음이면 다시 쓰지 않는다. */
    private val persisted = ConcurrentHashMap<String, StoredDnsAddresses>()
    private val refreshInFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lastRefreshAtMs = ConcurrentHashMap<String, Long>()

    fun lookup(hostname: String): List<InetAddress> {
        val systemResult = runCatching { systemLookup(hostname) }.getOrNull()
        if (!systemResult.isNullOrEmpty()) {
            val ordered = preferIpv4(systemResult)
            cacheAddresses(hostname, ordered)
            return ordered
        }

        // 기억해 둔 주소를 먼저 쓴다(시작 연결 확인이 DoH 를 기다리다 실패하지 않게). DoH 는 갱신용.
        val cached = getCachedAddresses(hostname)
        if (!cached.isNullOrEmpty()) {
            scheduleBackgroundRefresh(hostname)
            return cached
        }

        val dohResult = resolveViaDohParallel(hostname)
        if (!dohResult.isNullOrEmpty()) {
            cacheAddresses(hostname, dohResult)
            return dohResult
        }

        throw UnknownHostException("Unable to resolve host \"$hostname\" (system DNS & DoH failed)")
    }

    private fun scheduleBackgroundRefresh(hostname: String) {
        val current = now()
        val last = lastRefreshAtMs[hostname]
        if (last != null && current - last < refreshIntervalMs) return
        if (!refreshInFlight.add(hostname)) return
        lastRefreshAtMs[hostname] = current
        try {
            executor.execute {
                try {
                    val refreshed = resolveViaDohParallel(hostname)
                    if (!refreshed.isNullOrEmpty()) cacheAddresses(hostname, refreshed)
                } finally {
                    refreshInFlight.remove(hostname)
                }
            }
        } catch (e: Exception) {
            refreshInFlight.remove(hostname)
        }
    }

    /** DoH 를 동시에 묻고 처음 성공한 결과. 모두 실패하거나 [parallelWaitMs] 가 지나면 `null`. */
    private fun resolveViaDohParallel(hostname: String): List<InetAddress>? {
        if (dohQueries.isEmpty()) return null
        val result = AtomicReference<List<InetAddress>?>(null)
        val remaining = AtomicInteger(dohQueries.size)
        val done = CountDownLatch(1)
        for (query in dohQueries) {
            try {
                executor.execute {
                    val resolved = runCatching { query(hostname) }.getOrNull()
                    if (!resolved.isNullOrEmpty() && result.compareAndSet(null, resolved)) done.countDown()
                    if (remaining.decrementAndGet() == 0) done.countDown()
                }
            } catch (e: Exception) {
                if (remaining.decrementAndGet() == 0) done.countDown()
            }
        }
        runCatching { done.await(parallelWaitMs, TimeUnit.MILLISECONDS) }
        return result.get()
    }

    private fun preferIpv4(addresses: List<InetAddress>): List<InetAddress> {
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        val others = addresses.filterNot { it is Inet4Address }
        return ipv4 + others
    }

    private fun cacheAddresses(hostname: String, addresses: List<InetAddress>) {
        val current = now()
        memoryCache[hostname] = CachedEntry(addresses, current)
        val ips = addresses.mapNotNull { it.hostAddress }.distinct()
        if (ips.isEmpty()) return
        val previous = persisted[hostname] ?: runCatching { store.read(hostname) }.getOrNull()
        if (!DnsPersistPolicy.shouldWrite(previous, ips, current, cacheTtlMs)) {
            if (previous != null) persisted[hostname] = previous
            return
        }
        val value = StoredDnsAddresses(ips, current)
        runCatching { store.write(hostname, value) }
        persisted[hostname] = value
    }

    private fun getCachedAddresses(hostname: String): List<InetAddress>? {
        val current = now()
        memoryCache[hostname]?.let { entry ->
            if (current - entry.savedAtMs <= cacheTtlMs && entry.addresses.isNotEmpty()) {
                return entry.addresses
            }
        }
        val stored = persisted[hostname] ?: runCatching { store.read(hostname) }.getOrNull() ?: return null
        persisted[hostname] = stored
        if (current - stored.savedAtMs > cacheTtlMs) return null
        return stored.ips
            .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
            .takeIf { it.isNotEmpty() }
    }

    companion object {
        const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        const val DEFAULT_PARALLEL_WAIT_MS = 2_500L
        const val BACKGROUND_REFRESH_INTERVAL_MS = 60_000L
    }
}

/**
 * Phase 120 — 마지막 정상 IP 저장 여부. IP 묶음(순서 무시)이 바뀌었을 때만 쓴다.
 * 같은 묶음이어도 저장 시각이 TTL 의 절반보다 오래됐으면 시각만 새로 써서, 주소가 그대로인 서버의 캐시가 24시간 뒤 사라지지 않게 한다.
 */
object DnsPersistPolicy {
    fun shouldWrite(previous: StoredDnsAddresses?, ips: List<String>, nowMs: Long, ttlMs: Long): Boolean {
        if (previous == null) return true
        if (previous.ips.toSet() != ips.toSet()) return true
        return nowMs - previous.savedAtMs > ttlMs / 2
    }
}
