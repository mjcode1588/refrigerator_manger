package com.fridge.manager.ui.main

import com.fridge.manager.core.datastore.AiMenuPreferences
import com.fridge.manager.core.media.AiShareFiles
import com.fridge.manager.core.media.CameraTempFiles
import com.fridge.manager.core.media.EditSheetPhotoFiles
import com.fridge.manager.core.network.AiMenuStatusDto
import com.fridge.manager.core.network.HouseholdDto
import com.fridge.manager.core.network.MenuRecommendationDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Phase 265: 세션 만료 때 쓰는 중인 사진 파일 남기기, 저장소 키 이름 위치, 지운 DTO 칸이 없어도 옛·새 서버 응답 읽기. */
class Phase265PoliciesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val grace = LogoutLeftovers.IN_USE_GRACE_MS

    @Test
    fun graceIsTwoMinutes() {
        assertEquals(120_000L, grace)
    }

    @Test
    fun explicitLogout_deletesEvenFilesTouchedJustNow() {
        assertTrue(LogoutLeftovers.shouldDeletePhotoCacheFile(lastModifiedMs = now, nowMs = now, keepRecent = false))
        assertTrue(LogoutLeftovers.shouldDeletePhotoCacheFile(now - 1, now, keepRecent = false))
        assertTrue(LogoutLeftovers.shouldDeletePhotoCacheFile(now + 60_000, now, keepRecent = false))
        assertTrue(LogoutLeftovers.shouldDeletePhotoCacheFile(0, now, keepRecent = false))
    }

    @Test
    fun sessionExpiry_keepsFilesModifiedInTheLastTwoMinutes() {
        assertFalse(LogoutLeftovers.shouldDeletePhotoCacheFile(now, now, keepRecent = true))
        assertFalse(LogoutLeftovers.shouldDeletePhotoCacheFile(now - grace + 1, now, keepRecent = true))
        // 딱 2분이 지나면 지운다
        assertTrue(LogoutLeftovers.shouldDeletePhotoCacheFile(now - grace, now, keepRecent = true))
        assertTrue(LogoutLeftovers.shouldDeletePhotoCacheFile(now - 24 * 60 * 60 * 1000L, now, keepRecent = true))
        // 기기 시각이 뒤로 돌아가 파일이 `미래`에 바뀐 것으로 보여도 쓰는 중으로 본다
        assertFalse(LogoutLeftovers.shouldDeletePhotoCacheFile(now + 5_000, now, keepRecent = true))
        // 바뀐 시각을 읽지 못한 파일(0)은 오래된 것으로 보고 지운다
        assertTrue(LogoutLeftovers.shouldDeletePhotoCacheFile(0, now, keepRecent = true))
    }

    private fun file(dir: File, name: String, modifiedMs: Long): File =
        File(dir.apply { mkdirs() }, name).apply {
            writeText("x")
            assertTrue(setLastModified(modifiedMs))
        }

    @Test
    fun clearPhotoCaches_sessionExpiryKeepsRecentFiles_logoutDeletesAll() {
        val cache = tmp.newFolder("cache")
        // (파일 시각은 초 단위로만 남는 파일 시스템도 있어 경계에서 넉넉히 떨어뜨린다)
        val shooting = file(CameraTempFiles.dir(cache), "item_now.jpg", now - 5_000)
        val sharing = file(AiShareFiles.dir(cache), "ai_share_now.jpg", now - 60_000)
        val editing = file(EditSheetPhotoFiles.dir(cache), "k-detail.webp", now - 110_000)
        val oldShot = file(CameraTempFiles.dir(cache), "item_old.jpg", now - 130_000)
        val oldShare = file(AiShareFiles.dir(cache), "ai_share_old.jpg", now - 3_600_000)
        val other = file(File(cache, "http"), "entry.0", now - 3_600_000)

        // 세션 만료: 2분이 지난 것만 지운다
        assertEquals(2, LogoutLeftovers.clearPhotoCaches(cache, keepRecent = true, nowMs = now))
        assertTrue(shooting.exists())
        assertTrue(sharing.exists())
        assertTrue(editing.exists())
        assertFalse(oldShot.exists())
        assertFalse(oldShare.exists())
        assertTrue(other.exists())

        // 시간이 지나 다시 만료 정리를 하면(또는 다음 정리 때) 남겼던 것도 지운다
        assertEquals(1, LogoutLeftovers.clearPhotoCaches(cache, keepRecent = true, nowMs = now + 15_000))
        assertFalse(editing.exists())

        // 직접 로그아웃: 방금 바뀐 것까지 모두 지운다
        assertEquals(2, LogoutLeftovers.clearPhotoCaches(cache, keepRecent = false, nowMs = now))
        assertFalse(shooting.exists())
        assertFalse(sharing.exists())
        assertTrue(other.exists())
    }

    @Test
    fun clearPhotoCaches_defaultIsExplicitLogout() {
        val cache = tmp.newFolder("cache2")
        val fresh = file(AiShareFiles.dir(cache), "ai_share_now.jpg", System.currentTimeMillis())
        assertEquals(1, LogoutLeftovers.clearPhotoCaches(cache))
        assertFalse(fresh.exists())
    }

    // ── 저장소 키 이름 ──

    @Test
    fun menuConditionsKeyPrefix_livesInTheDataStoreClass() {
        assertEquals("menu_conditions_", AiMenuPreferences.MENU_CONDITIONS_KEY_PREFIX)
        assertTrue(AiMenuPreferences.isMenuConditionsKey("menu_conditions_12"))
        assertFalse(AiMenuPreferences.isMenuConditionsKey("provider_preference"))
        // 화면 정책 쪽 이름은 저장소 것을 그대로 쓴다
        assertTrue(LogoutLeftovers.isMenuConditionsKey("menu_conditions_12"))
        assertFalse(LogoutLeftovers.isMenuConditionsKey("pending_menu_household_id"))
    }

    // ── 지운 DTO 칸: 옛 서버(키 있음)·새 서버(키 없음) 모두 읽는다 ──

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun household_parsesWithAndWithoutRemovedKeys() {
        val old = """{"id":1,"name":"우리집","role":"OWNER","region_name":"서울","preferred_marts":"쿠팡","created_at":"2026-12-15T00:00:00Z"}"""
        val new = """{"id":1,"name":"우리집","role":"OWNER","created_at":"2026-12-15T00:00:00Z"}"""
        assertEquals(
            json.decodeFromString(HouseholdDto.serializer(), new),
            json.decodeFromString(HouseholdDto.serializer(), old),
        )
    }

    @Test
    fun aiMenuStatus_parsesWithAndWithoutRemovedKeys() {
        fun status(extra: String) =
            """{"ai_menu_mode":"live","pipeline_mode":"single","openai_model":"m","api_key_configured":true$extra,"daily_limit":3}"""
        val new = json.decodeFromString(AiMenuStatusDto.serializer(), status(""))
        assertEquals(3, new.dailyLimit)
        for (value in listOf("true", "false", "null", "\"on\"", "{\"a\":1}")) {
            assertEquals(new, json.decodeFromString(AiMenuStatusDto.serializer(), status(""","daiso_mcp_enabled":$value""")))
        }
    }

    @Test
    fun recommendation_parsesWithAndWithoutRemovedKeys() {
        fun rec(top: String, menu: String, missing: String) = """
            {"id":7,"household_id":1,"model_name":"m"$top,"created_at":"2026-12-31T00:00:00Z","menus":[
              {"title":"두부김치","summary":"간단"$menu,
               "missing_ingredients":[{"name":"두부","required_amount":"1모","category":"ETC"$missing}]}]}
        """.trimIndent()
        val new = json.decodeFromString(MenuRecommendationDto.serializer(), rec("", "", ""))
        val old = json.decodeFromString(
            MenuRecommendationDto.serializer(),
            rec(
                ""","resolved_region":"서울 강남구 역삼동"""",
                ""","estimated_missing_cost_nearby_krw":6200,"estimated_missing_cost_online_krw":{"min":1}""",
                ""","nearby_mart_options":[{"mart":"이마트","price_krw":3000}],"online_shopping_options":null""",
            ),
        )
        assertEquals(new, old)
        assertEquals("두부", old.menus.single().missingIngredients.single().name)
        assertFalse(old.toString(), old.toString().contains("역삼동"))
        assertFalse(old.toString(), old.toString().contains("이마트"))
    }
}
