package com.fridge.manager.core.media

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.LruCache

/**
 * Phase 120 — 표시 크기에 맞춘 디코딩 배율(`BitmapFactory.Options.inSampleSize`).
 *
 * 원본 가로·세로가 모두 목표 크기 이상으로 남는 가장 큰 2의 거듭제곱을 고른다(`ContentScale.Crop` 으로 잘라도 흐려지지 않게).
 * 크기를 모르거나(0 이하) 목표가 0 이하면 1(원본).
 */
object ImageSampleSize {
    fun compute(sourceWidth: Int, sourceHeight: Int, targetWidth: Int, targetHeight: Int): Int {
        if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) return 1
        var sample = 1
        while (sourceWidth / (sample * 2) >= targetWidth && sourceHeight / (sample * 2) >= targetHeight) {
            sample *= 2
        }
        return sample
    }

    /** 같은 주소라도 표시 크기가 다르면 다른 비트맵이므로 메모리 캐시 열쇠에 크기를 넣는다. */
    fun cacheKey(url: String, targetWidth: Int, targetHeight: Int): String = "$url#${targetWidth}x$targetHeight"
}

/**
 * Phase 120 — 실패한 사진 주소를 잠시([ttlMs], 기본 5분) 기억해 행이 다시 보일 때마다 같은 403·404 를 다시 요청하지 않는다.
 * 시간이 지나면 다시 시도한다. [clear] 는 로그아웃·가구 전환 때 부른다.
 */
class FailedUrlRegistry(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val now: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val failedAt = HashMap<String, Long>()

    @Synchronized
    fun markFailed(url: String) {
        failedAt[url] = now()
        if (failedAt.size > MAX_ENTRIES) prune()
    }

    /** 기억한 지 [ttlMs] 가 지나지 않았으면 `true`(다시 요청하지 않음). 지났으면 잊고 `false`. */
    @Synchronized
    fun isRecentlyFailed(url: String): Boolean {
        val at = failedAt[url] ?: return false
        if (now() - at < ttlMs) return true
        failedAt.remove(url)
        return false
    }

    @Synchronized
    fun clear() {
        failedAt.clear()
    }

    @Synchronized
    fun size(): Int = failedAt.size

    private fun prune() {
        val current = now()
        failedAt.entries.removeAll { current - it.value >= ttlMs }
    }

    companion object {
        const val DEFAULT_TTL_MS = 5L * 60L * 1000L
        private const val MAX_ENTRIES = 512
    }
}

/**
 * Phase 120 — 사진 메모리 캐시(주소+표시 크기 열쇠)와 실패 주소 기억.
 * 로그아웃·가구 전환 때 [clear] 로 함께 비운다(`MainViewModel`).
 * 디스크 캐시는 사진 전용 OkHttp 클라이언트의 HTTP 캐시가 맡는다(서버 `Cache-Control: private, max-age=3600`).
 */
object RemoteImageCache {
    private const val MAX_CACHE_BYTES = 16 * 1024 * 1024 // 16MB

    private val memory = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    val failedUrls = FailedUrlRegistry()

    fun get(key: String): Bitmap? = memory.get(key)

    fun put(key: String, bitmap: Bitmap) {
        memory.put(key, bitmap)
    }

    fun clear() {
        memory.evictAll()
        failedUrls.clear()
    }
}
