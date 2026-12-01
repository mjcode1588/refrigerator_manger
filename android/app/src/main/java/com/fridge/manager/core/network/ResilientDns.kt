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
 * 2) 시스템 DNS 실패 시 Cloudflare(1.1.1.1) / Google(8.8.8.8) DoH(HTTPS) A 레코드 폴백
 * 3) DoH까지 실패 시 최근 정상 조회된 IP 캐시(24시간 TTL) 폴백
 */
@Singleton
class ResilientDns @Inject constructor(
    @ApplicationContext private val context: Context,
) : Dns {

    private val json = Json { ignoreUnknownKeys = true }
    private val memoryCache = ConcurrentHashMap<String, CachedEntry>()
    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private data class CachedEntry(
        val addresses: List<InetAddress>,
        val savedAtMs: Long,
    )

    override fun lookup(hostname: String): List<InetAddress> {
        val systemResult = runCatching { Dns.SYSTEM.lookup(hostname) }.getOrNull()
        if (!systemResult.isNullOrEmpty()) {
            val ordered = preferIpv4(systemResult)
            cacheAddresses(hostname, ordered)
            return ordered
        }

        // System DNS failed (e.g., DuckDNS intermittent NXDOMAIN/timeout) -> try DoH over HTTPS
        val dohResult = resolveViaDoh(hostname)
        if (!dohResult.isNullOrEmpty()) {
            cacheAddresses(hostname, dohResult)
            return dohResult
        }

        // Fall back to last-known-good cached IP within TTL
        val cached = getCachedAddresses(hostname)
        if (!cached.isNullOrEmpty()) {
            return cached
        }

        throw UnknownHostException("Unable to resolve host \"$hostname\" (system DNS & DoH failed)")
    }

    private fun preferIpv4(addresses: List<InetAddress>): List<InetAddress> {
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        val others = addresses.filterNot { it is Inet4Address }
        return ipv4 + others
    }

    private fun resolveViaDoh(hostname: String): List<InetAddress>? {
        val encoded = URLEncoder.encode(hostname, "UTF-8")
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$encoded&type=A",
            "https://8.8.8.8/resolve?name=$encoded&type=A",
        )
        for (endpoint in endpoints) {
            val resolved = queryDohEndpoint(endpoint)
            if (!resolved.isNullOrEmpty()) {
                return resolved
            }
        }
        return null
    }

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

    private fun cacheAddresses(hostname: String, addresses: List<InetAddress>) {
        val now = System.currentTimeMillis()
        memoryCache[hostname] = CachedEntry(addresses, now)
        val ips = addresses.mapNotNull { it.hostAddress }.distinct().joinToString(",")
        if (ips.isNotBlank()) {
            runCatching {
                prefs.edit()
                    .putString("ip_$hostname", ips)
                    .putLong("ts_$hostname", now)
                    .apply()
            }
        }
    }

    private fun getCachedAddresses(hostname: String): List<InetAddress>? {
        val now = System.currentTimeMillis()
        memoryCache[hostname]?.let { entry ->
            if (now - entry.savedAtMs <= CACHE_TTL_MS && entry.addresses.isNotEmpty()) {
                return entry.addresses
            }
        }
        return runCatching {
            val savedAt = prefs.getLong("ts_$hostname", 0L)
            if (savedAt == 0L || now - savedAt > CACHE_TTL_MS) return@runCatching null
            val rawIps = prefs.getString("ip_$hostname", null) ?: return@runCatching null
            rawIps.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
                .takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private companion object {
        const val PREFS_NAME = "resilient_dns_cache"
        const val DOH_TIMEOUT_MS = 4_000
        const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
