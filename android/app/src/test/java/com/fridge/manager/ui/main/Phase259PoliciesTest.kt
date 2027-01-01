package com.fridge.manager.ui.main

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.core.datastore.AiMenuPreferences
import com.fridge.manager.core.media.AiShareFiles
import com.fridge.manager.core.media.CameraTempFiles
import com.fridge.manager.core.media.EditSheetPhotoFiles
import com.fridge.manager.core.network.MenuRecommendationRequestDto
import com.fridge.manager.domain.menu.AiProviderPreference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
 * Phase 259: 위치를 보내지 않는 추천 요청, EXIF 없는 챗봇 공유 사본, 로그아웃 뒤 남는 파일·추천 조건 정리.
 * (JPEG 를 실제로 만들고 읽어야 해서 `@GraphicsMode(NATIVE)` 로 돌린다.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase259PoliciesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    // ── 위치 ──

    @Test
    fun `추천 요청 본문에 위도 경도가 없다`() {
        val body = Json.encodeToString(
            MenuRecommendationRequestDto(servings = 3, stylePreference = "얼큰하게", regionOverride = "서울 강남구"),
        )
        assertFalse(body, body.contains("latitude"))
        assertFalse(body, body.contains("longitude"))
        assertTrue(body, body.contains("\"region_override\":\"서울 강남구\""))
    }

    @Test
    fun `앱이 위치 권한을 요청하지 않는다`() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS,
        )
        val requested = info.requestedPermissions.orEmpty().toList()
        // 매니페스트를 실제로 읽었는지부터 본다(빈 목록이라 통과하는 일이 없게)
        assertTrue(requested.toString(), requested.contains(android.Manifest.permission.INTERNET))
        assertTrue(requested.toString(), requested.none { it.contains("LOCATION") })
    }

    // ── 챗봇 공유 사본의 EXIF ──

    /** 촬영 위치·기기·시각·방향(90도)이 들어 있는 작은 JPEG 원본(가로 40 × 세로 20). */
    private fun jpegWithExif(): File {
        val file = tmp.newFile("original.jpg")
        val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        FileOutputStream(file).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        ExifInterface(file).apply {
            setLatLong(37.4979, 127.0276)
            setAttribute(ExifInterface.TAG_MAKE, "TestMaker")
            setAttribute(ExifInterface.TAG_MODEL, "TestPhone 9")
            setAttribute(ExifInterface.TAG_DATETIME, "2026:12:31 09:30:00")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:12:31 09:30:00")
            setAttribute(ExifInterface.TAG_SOFTWARE, "TestCamera 1.0")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        return file
    }

    private val personalTags = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_SOFTWARE,
    )

    /** WebP(RIFF) 조각 이름들 — 서버의 검사(`inspect_webp`)와 같은 방식으로 걷는다. */
    private fun webpChunks(bytes: ByteArray): List<String> {
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WEBP", String(bytes, 8, 4, Charsets.US_ASCII))
        val names = mutableListOf<String>()
        var pos = 12
        while (pos + 8 <= bytes.size) {
            names += String(bytes, pos, 4, Charsets.US_ASCII)
            val size = (bytes[pos + 4].toLong() and 0xff) or
                ((bytes[pos + 5].toLong() and 0xff) shl 8) or
                ((bytes[pos + 6].toLong() and 0xff) shl 16) or
                ((bytes[pos + 7].toLong() and 0xff) shl 24)
            pos += 8 + size.toInt() + (size % 2).toInt()
        }
        return names
    }

    // Phase 259: 서버가 EXIF·XMP 조각이 든 WebP 를 거부한다 — 앱이 올리는 사진은 걸리지 않아야 한다.
    @Test
    fun uploadedItemPhoto_hasNoMetadataChunk() {
        val original = jpegWithExif()
        val uri = Uri.fromFile(original)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { FileInputStream(original) }
        val photos = com.fridge.manager.core.media.ImageCompressor.compressFromUri(context, uri)
        for (bytes in listOf(photos.detailBytes, photos.thumbBytes)) {
            val chunks = webpChunks(bytes)
            assertTrue("첫 조각: $chunks", chunks.first() in setOf("VP8 ", "VP8L", "VP8X"))
            assertFalse("EXIF 조각이 있음: $chunks", "EXIF" in chunks)
            assertFalse("XMP 조각이 있음: $chunks", "XMP " in chunks)
        }
    }

    @Test
    fun shareCopy_smallJpegIsReencodedWithoutExif() {
        val original = jpegWithExif()
        // 원본에는 정말로 들어 있다(테스트가 빈 것을 확인하는 데 그치지 않게)
        val before = ExifInterface(original)
        assertNotNull(before.latLong)
        assertEquals("TestPhone 9", before.getAttribute(ExifInterface.TAG_MODEL))
        // Phase 259 전에는 JPEG·4MB 이하라 그대로 복사하던 크기다
        assertTrue(original.length() < 4L * 1024 * 1024)

        val uri = Uri.fromFile(original)
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { FileInputStream(original) }
        val copy = AiShareFiles.createShareCopy(context, uri)
        try {
            assertEquals(AiShareFiles.dir(context.cacheDir).canonicalPath, copy.parentFile!!.canonicalPath)
            assertFalse("원본 바이트를 그대로 복사함", original.readBytes().contentEquals(copy.readBytes()))

            val after = ExifInterface(copy)
            assertNull(after.latLong)
            personalTags.forEach { tag -> assertNull("$tag 가 남음", after.getAttribute(tag)) }
            // 방향은 화소에 반영하고(가로 40×세로 20 → 세로로 선 20×40) 방향 표시는 남기지 않는다
            assertEquals(
                ExifInterface.ORIENTATION_UNDEFINED,
                after.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED),
            )
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(copy.absolutePath, bounds)
            assertEquals(20 to 40, bounds.outWidth to bounds.outHeight)
            assertEquals("image/jpeg", bounds.outMimeType)
        } finally {
            copy.delete()
        }
    }

    // ── 로그아웃 뒤 남는 것 ──

    @Test
    fun `사진 임시 폴더만 비우고 다른 캐시는 남긴다`() {
        val cache = tmp.newFolder("cache")
        val share = File(AiShareFiles.dir(cache).apply { mkdirs() }, "ai_share_1.jpg").apply { writeText("x") }
        val camera = File(CameraTempFiles.dir(cache).apply { mkdirs() }, "item_1.jpg").apply { writeText("x") }
        val edit = File(EditSheetPhotoFiles.dir(cache).apply { mkdirs() }, "k-detail.webp").apply { writeText("x") }
        val nested = File(File(AiShareFiles.dir(cache), "sub").apply { mkdirs() }, "a.jpg").apply { writeText("x") }
        val other = File(File(cache, "http").apply { mkdirs() }, "entry.0").apply { writeText("x") }
        val topLevel = File(cache, "keep.txt").apply { writeText("x") }

        assertEquals(4, LogoutLeftovers.clearPhotoCaches(cache))

        assertFalse(share.exists())
        assertFalse(camera.exists())
        assertFalse(edit.exists())
        assertFalse(nested.exists())
        assertTrue(other.exists())
        assertTrue(topLevel.exists())
        // 폴더는 남아 다음 촬영에 다시 쓴다. 이미 비었거나 폴더가 없어도 조용히 0 을 돌려준다
        assertTrue(AiShareFiles.dir(cache).isDirectory)
        assertEquals(0, LogoutLeftovers.clearPhotoCaches(cache))
        assertEquals(0, LogoutLeftovers.clearPhotoCaches(tmp.newFolder("empty")))
    }

    @Test
    fun `추천 조건 키만 가려낸다`() {
        assertTrue(LogoutLeftovers.isMenuConditionsKey("menu_conditions_12"))
        assertFalse(LogoutLeftovers.isMenuConditionsKey("provider_preference"))
        assertFalse(LogoutLeftovers.isMenuConditionsKey("pending_menu_household_id"))
    }

    // (함수 이름은 영문 — 안쪽 클래스 파일 이름에 한글이 들어가면 이 빌드 환경에서 만들지 못한다)
    @Test
    fun clearAllMenuConditions_removesEveryHouseholdAndKeepsProviderPreference() = runBlocking {
        val prefs = AiMenuPreferences(context)
        prefs.setMenuConditions(1, MenuConditionDefaults(style = "얼큰하게").encode())
        prefs.setMenuConditions(2, MenuConditionDefaults(servings = 4).encode())
        prefs.setProviderPreference(AiProviderPreference.GEMINI_FREE)
        try {
            assertEquals(2, prefs.clearAllMenuConditions())
            assertNull(prefs.menuConditionsFlow(1).first())
            assertNull(prefs.menuConditionsFlow(2).first())
            assertEquals(AiProviderPreference.GEMINI_FREE, prefs.providerPreferenceFlow.first())
            assertEquals(0, prefs.clearAllMenuConditions())
        } finally {
            prefs.setProviderPreference(AiProviderPreference.AUTO)
        }
    }

    // ── 안내 문구 ──

    @Test
    fun `AI 전달 안내 문구`() {
        assertEquals("메모는 AI 메뉴 추천에 함께 전달돼요.", AiDataNotice.MEMO_HELPER)
        assertEquals("냉장고 재료 이름·수량·유통기한과 메모가 AI 추천에 쓰여요.", AiDataNotice.MENU_INPUTS)
    }
}
