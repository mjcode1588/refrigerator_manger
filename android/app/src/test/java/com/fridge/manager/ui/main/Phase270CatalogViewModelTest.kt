package com.fridge.manager.ui.main

import android.app.Application
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Phase 270: 뷰모델의 `냉장고 재료로 만들 수 있는 요리`([MainViewModelHarness]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase270CatalogViewModelTest {

    private lateinit var h: MainViewModelHarness
    private val vm get() = h.vm

    private val listPath = "/households/1/menu-recommendations"
    private val statusPath = "/households/1/menu-recommendations/status"
    private val candidatesPath = "/households/1/menu-recommendations/candidates"
    private val createPath = "/households/1/menu-recommendations/from-catalog"

    private fun candidatesJson(vararg titles: String) = titles.joinToString(",", """{"candidates":[""", "]}") {
        """{"title":"$it","dish_type":"찌개","minutes":25,"owned_main":["김치"],"missing_main":[],"owned_optional":[]}"""
    }

    private val created =
        """{"id":31,"household_id":1,"model_name":"catalog","status":"SUCCEEDED","resolved_region":"서울",
           "menus":[{"title":"김치찌개","summary":"요약","recipe_source":"만개의레시피 검색"},
                    {"title":"계란말이","summary":"요약","recipe_source":"만개의레시피 검색"}],
           "created_at":"2026-12-18T00:00:00Z"}"""

    @Before
    fun setUp() {
        h = MainViewModelHarness()
        h.seedSession(householdId = 1, userId = 7)
        h.route("GET", statusPath) {
            h.json(
                """{"ai_menu_mode":"live","pipeline_mode":"single","openai_model":"m","api_key_configured":true,
                   "daily_limit":3,"used_today":3,"remaining_today":0}""",
            )
        }
        h.route("GET", candidatesPath) { h.json(candidatesJson("김치찌개", "계란말이", "된장찌개", "두부조림")) }
        h.onMain { vm.refreshMenuRecommendations() }
        h.awaitUntil(what = "status") { vm.aiMenuStatus.value != null }
        h.onMain { vm.clearMessage() }
    }

    @After
    fun tearDown() {
        h.close()
    }

    private val state get() = vm.catalogPickState.value

    private fun load(fridgeOnly: Boolean = false, minutes: Int? = 30) {
        val before = h.requests("GET", candidatesPath).size
        h.onMain { vm.loadMenuCandidates(fridgeOnly, minutes) }
        h.awaitUntil(what = "candidates") { h.requests("GET", candidatesPath).size > before && !state.isLoading }
    }

    @Test
    fun loadsCandidatesWithConditionSheetValues() {
        assertNull(state.candidates)
        load(fridgeOnly = true, minutes = 20)
        assertEquals(listOf("김치찌개", "계란말이", "된장찌개", "두부조림"), state.candidates?.map { it.title })
        assertEquals(CatalogPickConditions(true, 20), state.conditions)
        val req = h.requests("GET", candidatesPath).last()
        assertEquals("true", req.query["fridge_only"])
        assertEquals("20", req.query["max_cook_minutes"])

        // 조리 시간 제한이 없으면 칸을 보내지 않는다
        load(fridgeOnly = false, minutes = null)
        val second = h.requests("GET", candidatesPath).last()
        assertEquals("false", second.query["fridge_only"])
        assertFalse(second.query.containsKey("max_cook_minutes"))
    }

    @Test
    fun selectsUpToThreeAndCreatesLikeAnAiResult() {
        h.route("POST", createPath) { h.json(created, code = 201) }
        load()
        val statusBefore = vm.aiMenuStatus.value
        val statusCalls = h.requests("GET", statusPath).size

        // 고르지 않았으면 만들지 않는다
        assertFalse(h.onMain { vm.createMenuFromCandidates() })
        h.onMain {
            vm.toggleMenuCandidate("김치찌개")
            vm.toggleMenuCandidate("계란말이")
            vm.toggleMenuCandidate("된장찌개")
        }
        assertEquals(3, state.selected.size)
        assertFalse(state.limitHint)
        h.onMain { vm.toggleMenuCandidate("두부조림") }
        assertEquals(listOf("김치찌개", "계란말이", "된장찌개"), state.selected)
        assertTrue(state.limitHint)
        // 후보에 없는 이름은 무시, 다시 누르면 빠진다
        h.onMain {
            vm.toggleMenuCandidate("없는요리")
            vm.toggleMenuCandidate("된장찌개")
        }
        assertEquals(listOf("김치찌개", "계란말이"), state.selected)
        assertFalse(state.limitHint)

        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "created") { !state.isCreating && vm.menuRecommendations.value.firstOrNull()?.id == 31L }

        val body = Json.parseToJsonElement(h.requests("POST", createPath).single().body).jsonObject
        assertEquals(listOf("김치찌개", "계란말이"), body["titles"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("false", body["fridge_only"]!!.jsonPrimitive.content)
        assertEquals("30", body["max_cook_minutes"]!!.jsonPrimitive.content)
        // AI 결과처럼 지금 추천이 되고 화면이 그 결과로 내려가게 알린다
        val rec = vm.menuRecommendations.value.first()
        assertEquals("catalog", rec.modelName)
        assertTrue(rec.menus.all { it.recipeSource == MenuCatalogFallback.RECIPE_SOURCE })
        // Phase 272: AI 추천 완료 신호가 아니라 따로 알린다(`이번만 뺄 재료`를 비우지 않게)
        assertNull(vm.latestCompletedMenuRecommendationId.value)
        assertEquals(31L, vm.catalogCreatedMenuRecommendationId.value)
        assertEquals("고른 요리로 메뉴를 만들었어요", vm.message.value)
        assertTrue(state.selected.isEmpty())
        // 하루 AI 횟수 상태는 그대로(다시 받지도 않는다), AI 추천 요청도 없다
        assertSame(statusBefore, vm.aiMenuStatus.value)
        assertEquals(statusCalls, h.requests("GET", statusPath).size)
        assertTrue(h.requests("POST", listPath).isEmpty())
        assertFalse(vm.isGeneratingMenu.value)
    }

    @Test
    fun unknownTitleRefreshesCandidatesAndShowsInlineMessage() {
        h.route("POST", createPath) {
            h.json("""{"detail":[{"type":"value_error","loc":["body","titles"],"msg":"Value error, 후보에 없는 이름입니다."}]}""", code = 422)
        }
        load()
        h.onMain { vm.toggleMenuCandidate("김치찌개"); vm.toggleMenuCandidate("두부조림") }
        // 그 사이 냉장고가 바뀌어 후보가 달라졌다
        h.route("GET", candidatesPath) { h.json(candidatesJson("김치찌개", "계란말이")) }
        val loads = h.requests("GET", candidatesPath).size

        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "refreshed") {
            !state.isCreating && !state.isLoading && h.requests("GET", candidatesPath).size == loads + 1 &&
                state.candidates?.size == 2
        }
        assertEquals(CatalogPick.UNKNOWN_TITLE_MESSAGE, state.inlineMessage)
        // 새 후보에 없는 선택은 지워진다
        assertEquals(listOf("김치찌개"), state.selected)
        assertFalse(state.dailyCapReached)
        assertNull(vm.message.value)
        assertTrue(vm.menuRecommendations.value.isEmpty())
    }

    @Test
    fun dailyCapDisablesCreateForToday() {
        val message = "직접 고르기는 하루 20번까지 할 수 있어요. 내일 다시 이용해 주세요."
        h.route("POST", createPath) { h.error(429, CatalogPick.CODE_DAILY_CAP, message) }
        load()
        h.onMain { vm.toggleMenuCandidate("김치찌개") }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "cap") { !state.isCreating && state.dailyCapReached }
        assertEquals(message, state.inlineMessage)
        assertEquals(listOf("김치찌개"), state.selected)
        assertFalse(CatalogPick.canCreate(state, isGeneratingMenu = false))
        assertFalse(h.onMain { vm.createMenuFromCandidates() })
        assertEquals(1, h.requests("POST", createPath).size)
    }

    @Test
    fun otherFailureShowsMessageAndLoadFailureCanBeRetried() {
        h.route("POST", createPath) { h.error(429, "RATE_LIMITED", "요청이 너무 많아요. 잠시 후 다시 시도해 주세요.") }
        load()
        h.onMain { vm.toggleMenuCandidate("김치찌개") }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "429") { !state.isCreating && vm.message.value != null }
        assertEquals("요청이 너무 많아요. 잠시 후 다시 시도해 주세요.", vm.message.value)
        assertFalse(state.dailyCapReached)
        assertTrue(CatalogPick.canCreate(state, isGeneratingMenu = false))

        // 후보를 받지 못하면 오류 글, 다시 받으면 풀린다
        val calls = AtomicInteger()
        h.route("GET", candidatesPath) {
            if (calls.incrementAndGet() == 1) h.error(500, "INTERNAL", "") else h.json(candidatesJson("김치찌개"))
        }
        load()
        assertTrue(state.loadError, !state.loadError.isNullOrBlank())
        load()
        assertNull(state.loadError)
        assertEquals(listOf("김치찌개"), state.candidates?.map { it.title })
    }

    @Test
    fun emptyFridgeGivesEmptyCandidates() {
        h.route("GET", candidatesPath) { h.json("""{"candidates":[]}""") }
        load()
        assertEquals(emptyList<Any>(), state.candidates)
        assertFalse(h.onMain { vm.createMenuFromCandidates() })
    }
}
