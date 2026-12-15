package com.fridge.manager.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Phase 120 — 사진 받기·크기 맞춤 디코딩.
 * - 취소 가능한 비동기 호출(`enqueue`): 화면에서 사라진 행의 내려받기는 코루틴 취소와 함께 `Call.cancel()`.
 * - 표시 크기(px)에 맞춰 `inSampleSize` 로 디코딩.
 * - 4xx 응답·디코딩 실패는 [RemoteImageCache.failedUrls] 에 5분 기억(연결 문제·5xx 는 기억하지 않음).
 */
object RemoteImageLoader {

    /** 받은 결과. [bytes] 가 null 이면 실패이고 [rememberFailure] 면 잠시 다시 요청하지 않는다. */
    private class Fetched(val bytes: ByteArray?, val rememberFailure: Boolean)

    suspend fun load(
        client: OkHttpClient?,
        url: String,
        targetWidthPx: Int,
        targetHeightPx: Int,
    ): Bitmap? {
        val key = ImageSampleSize.cacheKey(url, targetWidthPx, targetHeightPx)
        RemoteImageCache.get(key)?.let { return it }
        if (RemoteImageCache.failedUrls.isRecentlyFailed(url)) return null
        val fetched = try {
            if (client != null) fetch(client, url) else fetchWithoutClient(url)
        } catch (e: IOException) {
            // 연결 문제는 기억하지 않는다(연결이 돌아오면 바로 다시 받음). 취소도 여기로 오지 않고 CancellationException 으로 끝남.
            return null
        }
        val bytes = fetched.bytes
        if (bytes == null) {
            if (fetched.rememberFailure) RemoteImageCache.failedUrls.markFailed(url)
            return null
        }
        val bitmap = withContext(Dispatchers.Default) { decodeSampled(bytes, targetWidthPx, targetHeightPx) }
        if (bitmap == null) {
            RemoteImageCache.failedUrls.markFailed(url)
            return null
        }
        RemoteImageCache.put(key, bitmap)
        return bitmap
    }

    private suspend fun fetch(client: OkHttpClient, url: String): Fetched =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(Request.Builder().url(url).get().build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { resp ->
                            when {
                                resp.isSuccessful -> Fetched(resp.body?.bytes(), rememberFailure = true)
                                resp.code in 400..499 -> Fetched(null, rememberFailure = true)
                                else -> Fetched(null, rememberFailure = false)
                            }
                        }
                    }
                    if (!cont.isActive) return
                    result.fold(
                        onSuccess = { cont.resume(it) },
                        onFailure = { err ->
                            if (err is IOException) cont.resumeWithException(err) else cont.resume(Fetched(null, false))
                        },
                    )
                }
            })
        }

    /** 미리보기 등 OkHttp 클라이언트가 없을 때만 쓰는 경로 */
    private suspend fun fetchWithoutClient(url: String): Fetched = withContext(Dispatchers.IO) {
        Fetched(URL(url).openStream().use { it.readBytes() }, rememberFailure = true)
    }

    private fun decodeSampled(bytes: ByteArray, targetWidthPx: Int, targetHeightPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = ImageSampleSize.compute(bounds.outWidth, bounds.outHeight, targetWidthPx, targetHeightPx)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }.getOrNull()
}
