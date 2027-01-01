package com.fridge.manager.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 265: 올리기 전에 WebP 의 `EXIF`·`XMP ` 조각을 떼어 내는 순수 함수. */
class WebpMetadataStripperTest {

    private fun le32(value: Int) = ByteArray(4) { ((value shr (8 * it)) and 0xff).toByte() }

    /** 조각 하나(이름 4글자 + 크기 + 내용 + 홀수면 채움 1바이트). */
    private fun chunk(name: String, payload: ByteArray): ByteArray =
        name.toByteArray(Charsets.US_ASCII) + le32(payload.size) + payload +
            (if (payload.size % 2 == 1) byteArrayOf(0) else byteArrayOf())

    private fun webp(vararg chunks: ByteArray): ByteArray {
        val body = chunks.fold(byteArrayOf()) { acc, c -> acc + c }
        return "RIFF".toByteArray(Charsets.US_ASCII) + le32(4 + body.size) + "WEBP".toByteArray(Charsets.US_ASCII) + body
    }

    private fun vp8x(flags: Int) = chunk("VP8X", byteArrayOf(flags.toByte(), 0, 0, 0, 9, 0, 0, 4, 0, 0))

    /** 서버 검사(`inspect_webp`)·`Phase259PoliciesTest.webpChunks` 와 같은 방식으로 조각 이름을 걷는다. */
    private fun chunkNames(bytes: ByteArray): List<String> {
        val names = mutableListOf<String>()
        var pos = 12
        while (pos + 8 <= bytes.size) {
            names += String(bytes, pos, 4, Charsets.US_ASCII)
            val size = (bytes[pos + 4].toLong() and 0xff) or ((bytes[pos + 5].toLong() and 0xff) shl 8) or
                ((bytes[pos + 6].toLong() and 0xff) shl 16) or ((bytes[pos + 7].toLong() and 0xff) shl 24)
            pos += 8 + size.toInt() + (size % 2).toInt()
        }
        return names
    }

    private fun riffSize(bytes: ByteArray): Int =
        (bytes[4].toInt() and 0xff) or ((bytes[5].toInt() and 0xff) shl 8) or
            ((bytes[6].toInt() and 0xff) shl 16) or ((bytes[7].toInt() and 0xff) shl 24)

    private val picture = chunk("VP8 ", byteArrayOf(1, 2, 3, 4, 5)) // 홀수 길이(채움 바이트 포함)
    private val alpha = chunk("ALPH", byteArrayOf(9, 8, 7))
    private val exif = chunk("EXIF", "Exif\u0000\u0000GPS 37.4979,127.0276".toByteArray(Charsets.US_ASCII))
    private val xmp = chunk("XMP ", "<x:xmpmeta>phone</x:xmpmeta>".toByteArray(Charsets.US_ASCII))

    @Test
    fun plainLossyAndLossless_areReturnedAsTheSameBytes() {
        val lossy = webp(picture)
        val lossless = webp(chunk("VP8L", byteArrayOf(0x2f, 1, 2, 3)))
        val extendedWithoutMetadata = webp(vp8x(0x10), alpha, picture)
        for (bytes in listOf(lossy, lossless, extendedWithoutMetadata)) {
            val before = bytes.copyOf()
            assertSame(bytes, WebpMetadataStripper.strip(bytes))
            assertArrayEquals(before, bytes)
        }
    }

    @Test
    fun exifChunk_isRemovedAndFlagCleared() {
        val original = webp(vp8x(0x18), alpha, picture, exif) // 알파(0x10) + EXIF(0x08)
        val before = original.copyOf()
        val stripped = WebpMetadataStripper.strip(original)

        assertNotSame(original, stripped)
        assertArrayEquals("입력을 바꾸면 안 됨", before, original)
        assertEquals(listOf("VP8X", "ALPH", "VP8 "), chunkNames(stripped))
        assertEquals(stripped.size - 8, riffSize(stripped))
        assertEquals(original.size - exif.size, stripped.size)
        // EXIF 표시만 꺼지고 알파 표시는 그대로
        assertEquals(0x10, stripped[20].toInt() and 0xff)
        // 나머지 조각은 바이트 그대로(VP8X 는 표시 바이트만 다름)
        assertArrayEquals(webp(vp8x(0x10), alpha, picture), stripped)
        assertFalse(String(stripped, Charsets.ISO_8859_1).contains("37.4979"))
    }

    @Test
    fun xmpChunk_isRemovedAndFlagCleared() {
        val original = webp(vp8x(0x04), picture, xmp)
        val stripped = WebpMetadataStripper.strip(original)
        assertEquals(listOf("VP8X", "VP8 "), chunkNames(stripped))
        assertEquals(stripped.size - 8, riffSize(stripped))
        assertEquals(0x00, stripped[20].toInt() and 0xff)
        assertArrayEquals(webp(vp8x(0x00), picture), stripped)
    }

    @Test
    fun exifAndXmpTogether_bothRemovedWhereverTheySit() {
        // 그림 앞뒤 어디에 있어도, 여러 개여도 모두 뗀다. ICC(0x20)·알파(0x10) 표시는 남긴다
        val icc = chunk("ICCP", byteArrayOf(1, 2, 3, 4))
        val original = webp(vp8x(0x3c), icc, exif, alpha, picture, xmp, exif)
        val stripped = WebpMetadataStripper.strip(original)
        assertEquals(listOf("VP8X", "ICCP", "ALPH", "VP8 "), chunkNames(stripped))
        assertArrayEquals(webp(vp8x(0x30), icc, alpha, picture), stripped)
        // 한 번 더 돌려도 그대로(같은 객체)
        assertSame(stripped, WebpMetadataStripper.strip(stripped))
    }

    @Test
    fun exifWithoutVp8xHeader_isStillRemoved() {
        val stripped = WebpMetadataStripper.strip(webp(picture, exif))
        assertArrayEquals(webp(picture), stripped)
    }

    @Test
    fun onlyTheFlagIsSet_nothingChanges() {
        // 조각이 없으면 표시가 켜져 있어도 손대지 않는다(서버는 조각만 본다)
        val bytes = webp(vp8x(0x0c), picture)
        assertSame(bytes, WebpMetadataStripper.strip(bytes))
    }

    @Test
    fun bytesAfterTheRiffEnd_areKept() {
        val tail = byteArrayOf(7, 7, 7)
        val original = webp(vp8x(0x08), picture, exif) + tail
        val stripped = WebpMetadataStripper.strip(original)
        assertArrayEquals(webp(vp8x(0x00), picture) + tail, stripped)
    }

    @Test
    fun malformedInput_isReturnedUnchangedAndNeverThrows() {
        val good = webp(vp8x(0x08), picture, exif)
        val truncated = good.copyOf(good.size - 5) // 마지막 조각이 잘림
        val sizeFieldTooBig = good.copyOf().also { le32(good.size + 100).copyInto(it, 4) }
        val chunkOverruns = webp(picture, "EXIF".toByteArray(Charsets.US_ASCII) + le32(0x7fffffff) + byteArrayOf(1, 2))
        val hugeChunk = webp(picture, "EXIF".toByteArray(Charsets.US_ASCII) + le32(-1) + byteArrayOf(1, 2))
        val danglingHeader = webp(picture, exif).let { it + byteArrayOf(1, 2, 3) }
            .also { le32(it.size - 8).copyInto(it, 4) } // 조각 머리(8바이트)가 안 되는 찌꺼기
        val inputs = listOf(
            byteArrayOf(),
            byteArrayOf(1, 2, 3),
            "RIFF".toByteArray(Charsets.US_ASCII),
            "RIFFxxxxWAVEfmt ".toByteArray(Charsets.US_ASCII),
            "\u00ff\u00d8\u00ff\u00e1 EXIF jpeg".toByteArray(Charsets.ISO_8859_1),
            truncated,
            sizeFieldTooBig,
            chunkOverruns,
            hugeChunk,
            danglingHeader,
        )
        for (bytes in inputs) {
            val before = bytes.copyOf()
            assertSame(bytes, WebpMetadataStripper.strip(bytes))
            assertArrayEquals(before, bytes)
        }
        // 잘린 위치를 하나씩 옮겨 봐도 예외가 없다
        for (cut in 0..good.size) {
            val piece = good.copyOf(cut)
            val result = WebpMetadataStripper.strip(piece)
            assertTrue(cut == good.size || result === piece)
        }
    }
}
