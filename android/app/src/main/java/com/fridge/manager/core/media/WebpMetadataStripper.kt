package com.fridge.manager.core.media

/**
 * Phase 265: 올리기 전에 WebP 에서 부가 정보 조각(`EXIF`·`XMP `)을 떼어 낸다.
 *
 * 서버는 이 조각이 든 WebP 를 `INVALID_MEDIA_FORMAT` 으로 거부하는데, 사용자가 직접 지울 방법이 없다.
 * Android 기본 인코더는 이 조각을 쓰지 않지만 제조사 인코더는 확인할 수 없어, 압축한 바이트를 한 번 훑어 있으면 지운다.
 * (Android 의존성 없음 → JVM 단위 테스트 대상)
 */
object WebpMetadataStripper {
    private const val HEADER_SIZE = 12
    private const val CHUNK_HEADER_SIZE = 8
    private const val VP8X_FLAG_EXIF = 0x08
    private const val VP8X_FLAG_XMP = 0x04

    /**
     * [bytes] 가 `EXIF`·`XMP ` 조각이 든 WebP 면 그 조각을 뺀 새 바이트를, 아니면 [bytes] 를 그대로 돌려준다.
     *
     * - 나머지 조각은 바이트 그대로 두고, RIFF 크기 칸과 `VP8X` 머리의 EXIF(0x08)·XMP(0x04) 표시만 고친다.
     * - WebP 가 아니거나 구조가 어긋난 입력은 손대지 않고 그대로 돌려준다(예외를 내지 않는다).
     */
    fun strip(bytes: ByteArray): ByteArray = try {
        stripOrNull(bytes) ?: bytes
    } catch (_: Exception) {
        bytes
    }

    private fun stripOrNull(bytes: ByteArray): ByteArray? {
        if (bytes.size < HEADER_SIZE || !hasTag(bytes, 0, "RIFF") || !hasTag(bytes, 8, "WEBP")) return null
        val riffSize = readUInt32(bytes, 4)
        // RIFF 크기 칸이 가리키는 끝(그 뒤에 붙은 바이트는 건드리지 않는다)
        val end = riffSize + 8
        if (riffSize < 4 || end > bytes.size) return null

        // 남길 구간(시작, 끝)과 VP8X 조각의 표시 바이트 위치를 모은다
        val kept = ArrayList<IntArray>()
        var vp8xFlagsAt = -1
        var strippedExif = false
        var strippedXmp = false
        var pos = HEADER_SIZE.toLong()
        while (pos < end) {
            if (pos + CHUNK_HEADER_SIZE > end) return null
            val at = pos.toInt()
            val size = readUInt32(bytes, at + 4)
            val next = pos + CHUNK_HEADER_SIZE + size + (size and 1L)
            if (next > end) return null
            when {
                hasTag(bytes, at, "EXIF") -> strippedExif = true
                hasTag(bytes, at, "XMP ") -> strippedXmp = true
                else -> {
                    if (vp8xFlagsAt < 0 && size >= 1 && hasTag(bytes, at, "VP8X")) vp8xFlagsAt = at + CHUNK_HEADER_SIZE
                    kept += intArrayOf(at, next.toInt())
                }
            }
            pos = next
        }
        if (!strippedExif && !strippedXmp) return null

        val keptBytes = kept.sumOf { it[1] - it[0] }
        val tail = bytes.size - end.toInt()
        val out = ByteArray(HEADER_SIZE + keptBytes + tail)
        System.arraycopy(bytes, 0, out, 0, HEADER_SIZE)
        writeUInt32(out, 4, (4 + keptBytes).toLong())
        var dst = HEADER_SIZE
        for ((from, to) in kept.map { it[0] to it[1] }) {
            System.arraycopy(bytes, from, out, dst, to - from)
            if (vp8xFlagsAt in from until to) {
                val flagsAt = dst + (vp8xFlagsAt - from)
                var flags = out[flagsAt].toInt()
                if (strippedExif) flags = flags and VP8X_FLAG_EXIF.inv()
                if (strippedXmp) flags = flags and VP8X_FLAG_XMP.inv()
                out[flagsAt] = flags.toByte()
            }
            dst += to - from
        }
        System.arraycopy(bytes, end.toInt(), out, dst, tail)
        return out
    }

    private fun hasTag(bytes: ByteArray, at: Int, tag: String): Boolean =
        at + 4 <= bytes.size && (0 until 4).all { bytes[at + it] == tag[it].code.toByte() }

    private fun readUInt32(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xff) or
            ((bytes[at + 1].toLong() and 0xff) shl 8) or
            ((bytes[at + 2].toLong() and 0xff) shl 16) or
            ((bytes[at + 3].toLong() and 0xff) shl 24)

    private fun writeUInt32(bytes: ByteArray, at: Int, value: Long) {
        for (i in 0 until 4) bytes[at + i] = ((value shr (8 * i)) and 0xff).toByte()
    }
}
