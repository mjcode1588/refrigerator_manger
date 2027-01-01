package com.fridge.manager.core.media

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Phase 265: 사진을 한 번의 변환(축소+회전)으로 만드는 경로 — 실제 비트맵으로 방향·크기·정리·메모리 부족 재시도를 본다.
 * (JPEG 를 실제로 만들고 읽어야 해서 `@GraphicsMode(NATIVE)`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase265MediaTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /** 왼쪽 위 1/4 만 빨갛고 나머지는 흰 그림. */
    private fun marked(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            Canvas(this).drawRect(0f, 0f, width / 2f, height / 2f, Paint().apply { color = Color.RED })
        }

    private fun isRed(color: Int) = Color.red(color) > 200 && Color.green(color) < 80 && Color.blue(color) < 80

    /** 빨간 칸이 어느 구석에 있는지(`TL`·`TR`·`BL`·`BR`). */
    private fun redCorner(bitmap: Bitmap): String {
        val corners = linkedMapOf(
            "TL" to bitmap.getPixel(bitmap.width / 4, bitmap.height / 4),
            "TR" to bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height / 4),
            "BL" to bitmap.getPixel(bitmap.width / 4, bitmap.height * 3 / 4),
            "BR" to bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height * 3 / 4),
        )
        val red = corners.filterValues { isRed(it) }.keys
        assertEquals("빨간 칸은 하나여야 함: $corners", 1, red.size)
        return red.single()
    }

    // EXIF 방향 값 → (가로·세로가 바뀌는지, 원래 왼쪽 위가 가는 구석)
    private val orientationCases = listOf(
        Triple(ExifInterface.ORIENTATION_NORMAL, false, "TL"),
        Triple(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, false, "TR"),
        Triple(ExifInterface.ORIENTATION_ROTATE_180, false, "BR"),
        Triple(ExifInterface.ORIENTATION_FLIP_VERTICAL, false, "BL"),
        Triple(ExifInterface.ORIENTATION_TRANSPOSE, true, "TL"),
        Triple(ExifInterface.ORIENTATION_ROTATE_90, true, "TR"),
        Triple(ExifInterface.ORIENTATION_TRANSVERSE, true, "BR"),
        Triple(ExifInterface.ORIENTATION_ROTATE_270, true, "BL"),
    )

    @Test
    fun allEightOrientations_scaleAndRotateInOnePass() {
        for ((orientation, swaps, corner) in orientationCases) {
            // 줄이는 경우(80×40 → 긴 변 40)와 줄이지 않는 경우(긴 변 이미 이하) 모두
            for (maxLongSide in listOf(40, 200)) {
                val decoded = marked(80, 40)
                val result = ImageCompressor.decodeOrientedScaled(
                    sourceWidth = 80,
                    sourceHeight = 40,
                    maxLongSide = maxLongSide,
                    transform = PhotoSizing.exifTransform(orientation),
                    retryMinLongSide = null,
                ) { decoded }
                val label = "방향 $orientation, 긴 변 $maxLongSide"
                val long = if (maxLongSide == 40) 40 else 80
                val expected = if (swaps) (long / 2) to long else long to (long / 2)
                assertEquals(label, expected, result.width to result.height)
                assertEquals(label, corner, redCorner(result))
                // 디코딩한 그림은 결과와 다르면 이미 정리됐다 — 남는 것은 결과 한 장
                if (result !== decoded) assertTrue(label, decoded.isRecycled)
                assertFalse(label, result.isRecycled)
                result.recycle()
            }
        }
    }

    @Test
    fun nothingToDo_returnsTheDecodedBitmapItself() {
        val decoded = marked(80, 40)
        val result = ImageCompressor.decodeOrientedScaled(80, 40, 2560, ExifTransform(0, false), null) { decoded }
        assertSame(decoded, result)
        assertFalse(decoded.isRecycled)
    }

    @Test
    fun outOfMemory_retriesOnceWithDoubledSampleSize() {
        // 12MP(4000×3000, 긴 변 2560): 처음은 1, 다시는 2(긴 변 2000 ≥ 1280)
        // 5200×3900: 처음 2, 다시 4(1300 ≥ 1280) / 2000×1500: 두 배면 1000 < 1280 이라 같은 크기로 한 번 더
        for ((size, expected) in listOf(
            (4000 to 3000) to listOf(1, 2),
            (5200 to 3900) to listOf(2, 4),
            (2000 to 1500) to listOf(1, 1),
        )) {
            val samples = mutableListOf<Int>()
            val result = ImageCompressor.decodeOrientedScaled(
                sourceWidth = size.first,
                sourceHeight = size.second,
                maxLongSide = 2560,
                transform = PhotoSizing.exifTransform(ExifInterface.ORIENTATION_ROTATE_90),
                retryMinLongSide = 1280,
            ) { sample ->
                samples += sample
                if (samples.size == 1) throw OutOfMemoryError("test")
                marked(80, 40)
            }
            assertEquals(expected, samples)
            assertEquals(40 to 80, result.width to result.height)
            result.recycle()
        }
    }

    @Test
    fun outOfMemoryTwice_givesUp_andWithoutRetryFailsAtOnce() {
        var calls = 0
        try {
            ImageCompressor.decodeOrientedScaled(4000, 3000, 2560, ExifTransform(0, false), 1280) {
                calls++
                throw OutOfMemoryError("test")
            }
            fail("메모리 부족이 그대로 나와야 함")
        } catch (_: OutOfMemoryError) {
        }
        assertEquals(2, calls)

        calls = 0
        try {
            ImageCompressor.decodeOrientedScaled(4000, 3000, 1280, ExifTransform(0, false), null) {
                calls++
                throw OutOfMemoryError("test")
            }
            fail("메모리 부족이 그대로 나와야 함")
        } catch (_: OutOfMemoryError) {
        }
        assertEquals(1, calls)
    }

    @Test
    fun transformFailure_stillRecyclesTheDecodedBitmap() {
        // 디코딩한 뒤 변환 단계에서 실패해도 디코딩한 그림이 남지 않는지 본다
        val decoded = mutableListOf<Bitmap>()
        try {
            ImageCompressor.decodeOrientedScaled(
                sourceWidth = 80,
                sourceHeight = 40,
                maxLongSide = 40,
                transform = ExifTransform(90, false),
                retryMinLongSide = null,
                onDecoded = { _, _ -> throw IllegalStateException("변환 직전 실패") },
            ) { marked(80, 40).also { decoded += it } }
            fail("실패가 그대로 나와야 함")
        } catch (_: IllegalStateException) {
        }
        assertEquals(1, decoded.size)
        assertTrue(decoded.single().isRecycled)
    }

    // ── 챗봇 공유 사본 ──

    private fun jpeg(width: Int, height: Int, orientation: Int): File {
        val file = tmp.newFile()
        val bitmap = marked(width, height)
        FileOutputStream(file).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        bitmap.recycle()
        ExifInterface(file).apply {
            setLatLong(37.4979, 127.0276)
            setAttribute(ExifInterface.TAG_MODEL, "TestPhone 9")
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return file
    }

    private fun register(file: File): Uri {
        val uri = Uri.fromFile(file)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { FileInputStream(file) }
        return uri
    }

    private fun shareFiles(): List<File> = AiShareFiles.dir(context.cacheDir).listFiles().orEmpty().toList()

    @Test
    fun shareCopy_everyOrientation_hasRightSizeAndNoExif() {
        for ((orientation, swaps, corner) in orientationCases) {
            // 긴 변 3000 → 2560 으로 줄인다
            val copy = AiShareFiles.createShareCopy(context, register(jpeg(3000, 1500, orientation)))
            try {
                val label = "방향 $orientation"
                val bitmap = BitmapFactory.decodeFile(copy.absolutePath)
                assertEquals(label, if (swaps) 1280 to 2560 else 2560 to 1280, bitmap.width to bitmap.height)
                assertEquals(label, corner, redCorner(bitmap))
                bitmap.recycle()
                val exif = ExifInterface(copy)
                assertNull(label, exif.latLong)
                assertNull(label, exif.getAttribute(ExifInterface.TAG_MODEL))
                assertEquals(
                    label,
                    ExifInterface.ORIENTATION_UNDEFINED,
                    exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED),
                )
            } finally {
                copy.delete()
            }
        }
    }

    @Test
    fun shareCopy_outOfMemoryOnce_retriesSmallerAndSucceeds() {
        // 6000×3000: 처음 inSampleSize 2, 메모리 부족 뒤 4(긴 변 1500 ≥ 1280)
        val uri = register(jpeg(6000, 3000, ExifInterface.ORIENTATION_ROTATE_90))
        val samples = mutableListOf<Int>()
        val copy = AiShareFiles.createShareCopy(context, uri) { open, options ->
            samples += options.inSampleSize
            if (samples.size == 1) throw OutOfMemoryError("test")
            open().use { BitmapFactory.decodeStream(it, null, options) }
        }
        try {
            assertEquals(listOf(2, 4), samples)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(copy.absolutePath, bounds)
            // 더 작게 디코딩했어도 글자를 읽을 크기(긴 변 1280 이상, 2560 이하)이고 방향은 반영됐다
            assertEquals(750 to 1500, bounds.outWidth to bounds.outHeight)
            assertNull(ExifInterface(copy).latLong)
        } finally {
            copy.delete()
        }
    }

    @Test
    fun shareCopy_outOfMemoryTwice_showsTheUserMessageAndLeavesNoFile() {
        val uri = register(jpeg(400, 200, ExifInterface.ORIENTATION_NORMAL))
        val before = shareFiles().size
        var calls = 0
        try {
            AiShareFiles.createShareCopy(context, uri) { _, _ ->
                calls++
                throw OutOfMemoryError("test")
            }
            fail("사용자 문구로 바뀌어 나와야 함")
        } catch (err: PhotoProcessingException) {
            assertEquals(ImageCompressor.MESSAGE_OUT_OF_MEMORY, err.message)
        }
        assertEquals(2, calls)
        assertEquals(before, shareFiles().size)
    }

    // ── 품목 사진(결과 크기 규칙은 그대로) ──

    @Test
    fun itemPhoto_rotatedLargePhoto_keepsDetailAndThumbSizes() {
        for ((orientation, swaps, corner) in orientationCases) {
            val photos = ImageCompressor.compressFromUri(context, register(jpeg(3000, 1500, orientation)))
            val label = "방향 $orientation"
            val detail = BitmapFactory.decodeByteArray(photos.detailBytes, 0, photos.detailBytes.size)
            val thumb = BitmapFactory.decodeByteArray(photos.thumbBytes, 0, photos.thumbBytes.size)
            assertEquals(label, if (swaps) 640 to 1280 else 1280 to 640, detail.width to detail.height)
            assertEquals(label, if (swaps) 200 to 400 else 400 to 200, thumb.width to thumb.height)
            assertEquals(label, corner, redCorner(detail))
            assertEquals(label, corner, redCorner(thumb))
            assertTrue(label, photos.detailBytes.size <= ImageCompressor.DETAIL_MAX_BYTES)
            assertTrue(label, photos.thumbBytes.size <= ImageCompressor.THUMB_MAX_BYTES)
        }
    }

    @Test
    fun itemPhoto_smallPhoto_isNotEnlarged() {
        val photos = ImageCompressor.compressFromUri(context, register(jpeg(300, 200, ExifInterface.ORIENTATION_ROTATE_270)))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photos.detailBytes, 0, photos.detailBytes.size, bounds)
        assertEquals(200 to 300, bounds.outWidth to bounds.outHeight)
        BitmapFactory.decodeByteArray(photos.thumbBytes, 0, photos.thumbBytes.size, bounds)
        assertEquals(200 to 300, bounds.outWidth to bounds.outHeight)
    }
}
