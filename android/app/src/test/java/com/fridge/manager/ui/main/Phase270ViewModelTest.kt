package com.fridge.manager.ui.main

import android.app.Application
import com.fridge.manager.core.network.NetworkErrorMessages
import com.fridge.manager.domain.model.MenuRating
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Phase 270: 뷰모델의 `이 메뉴 말고 다른 요리로`([MainViewModelHarness]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase270ViewModelTest {

    private lateinit var h: MainViewModelHarness
    private val vm get() = h.vm

    private val listPath = "/households/1/menu-recommendations"
    private val statusPath = "/households/1/menu-recommendations/status"
    private val usagePath = "/households/1/menu-recommendations/usage"
    private val ref = CookedMenuRef(9, 1)
    private val replacePath = "/households/1/menu-recommendations/9/menus/1/replace"
    private val conflictMessage = "다른 변경과 겹쳤어요. 잠시 후 다시 시도해 주세요."

    private fun menuJson(title: String, catalog: Boolean = false, feedback: String? = null) =
        """{"title":"$title","summary":"요약","cook_minutes":15,"recipe_url":"https://www.10000recipe.com/recipe/list.html?q=a"""" +
            (if (catalog) ""","recipe_source":"만개의레시피 검색"""" else "") +
            (feedback?.let { ""","feedback":"$it"""" } ?: "") + "}"

    private fun recJson(vararg menus: String) =
        """{"id":9,"household_id":1,"model_name":"test-model","status":"SUCCEEDED","resolved_region":"서울",
           "menus":[${menus.joinToString(",")}],"created_at":"2026-12-18T00:00:00Z"}"""

    private val original = recJson(menuJson("된장찌개"), menuJson("김치찌개"), menuJson("두부조림"))
    private val replaced = recJson(menuJson("된장찌개", feedback = "LIKE"), menuJson("계란말이", catalog = true), menuJson("두부조림"))

    @Before
    fun setUp() {
        h = MainViewModelHarness()
        h.seedSession(householdId = 1, userId = 7)
        h.route("GET", listPath) { h.json("[$original]") }
        h.route("GET", statusPath) {
            h.json(
                """{"ai_menu_mode":"live","pipeline_mode":"single","openai_model":"m","api_key_configured":true,
                   "daily_limit":3,"used_today":1,"remaining_today":2}""",
            )
        }
        h.onMain { vm.refreshMenuRecommendations() }
        h.awaitUntil(what = "list + status") {
            vm.menuRecommendations.value.firstOrNull()?.menus?.size == 3 && vm.aiMenuStatus.value != null
        }
        h.onMain { vm.clearMessage() }
    }

    @After
    fun tearDown() {
        h.close()
    }

    private fun replaceRequests() = h.requests("POST", replacePath)
    private fun idle() = vm.menuReplaceState.value.inFlight.isEmpty()
    private fun titles() = vm.menuRecommendations.value.first().menus.map { it.title }

    @Test
    fun successSwapsOnlyThatSlotAndKeepsDailyCount() {
        h.route("PUT", "/households/1/menu-recommendations/9/menus/1/feedback") { h.json("""{"menu_title":"김치찌개","rating":"LIKE"}""") }
        h.route("POST", replacePath) { h.json(replaced) }
        // 예전 메뉴에 남긴 평가 표시
        assertTrue(h.onMain { vm.rateMenu(ref, null, MenuRating.LIKE) })
        h.awaitUntil(what = "like saved") { vm.menuFeedback.value[ref]?.rating == MenuRating.LIKE }
        val before = vm.menuRecommendations.value.first()
        val statusBefore = vm.aiMenuStatus.value
        val statusCalls = h.requests("GET", statusPath).size
        val usageCalls = h.requests("GET", usagePath).size

        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "replaced") { replaceRequests().size == 1 && idle() && titles()[1] == "계란말이" }

        val after = vm.menuRecommendations.value.first()
        assertEquals(listOf("된장찌개", "계란말이", "두부조림"), titles())
        // Phase 272: 응답 전체로 바꾼다(서버의 지금 값 — 다른 자리의 서버 평가도 반영)
        assertEquals(before.menus[2], after.menus[2])
        assertEquals(MenuRating.LIKE, after.menus[0].feedback)
        assertTrue(MenuCatalogFallback.isFallback(after.menus[1]) || after.menus[1].recipeSource == MenuCatalogFallback.RECIPE_SOURCE)
        assertEquals("다른 요리로 바꿨어요: 계란말이", vm.message.value)
        // 새 카드에 예전 메뉴의 평가가 남지 않고, `다시 추천받기` 알림도 없다
        assertNull(vm.menuFeedback.value[ref])
        assertNull(vm.menuFollowUpPrompt.value)
        // Phase 272: 화면에서 본 제목(`expected_title`)과 중복 방지 키를 함께 보낸다
        val req = replaceRequests().single()
        assertEquals("""{"expected_title":"김치찌개"}""", req.body)
        assertTrue(IdempotencyKeys.isValid(req.header("Idempotency-Key").orEmpty()))
        // 하루 횟수 상태는 그대로(다시 받지도 않는다), 새 추천 요청도 없다
        assertSame(statusBefore, vm.aiMenuStatus.value)
        assertEquals(statusCalls, h.requests("GET", statusPath).size)
        assertEquals(usageCalls, h.requests("GET", usagePath).size)
        assertTrue(h.requests("POST", listPath).isEmpty())
        assertFalse(vm.isGeneratingMenu.value)
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))

        // 다시 누르면 새 키로 또 보낸다
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "second replace") { replaceRequests().size == 2 && idle() }
        assertNotEquals(replaceRequests()[0].header("Idempotency-Key"), replaceRequests()[1].header("Idempotency-Key"))
    }

    @Test
    fun doubleTapSendsOneRequest() {
        val release = java.util.concurrent.CountDownLatch(1)
        h.route("POST", replacePath) {
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            h.json(replaced)
        }
        try {
            val results = h.onMain { listOf(vm.replaceMenu(ref), vm.replaceMenu(ref)) }
            assertEquals(listOf(true, false), results)
            assertEquals(MenuReplace.ButtonState.BUSY, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))
            // 다른 카드는 그대로 누를 수 있다
            assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(CookedMenuRef(9, 0), vm.menuReplaceState.value, false))
        } finally {
            release.countDown()
        }
        h.awaitUntil(what = "done") { idle() && titles()[1] == "계란말이" }
        assertEquals(1, replaceRequests().size)
    }

    @Test
    fun conflictIsRetriedOnceThenSucceeds() {
        val calls = AtomicInteger()
        h.route("POST", replacePath) {
            if (calls.incrementAndGet() == 1) h.error(409, MenuReplace.CODE_CONFLICT, conflictMessage) else h.json(replaced)
        }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "retried") { idle() && titles()[1] == "계란말이" }
        assertEquals(2, replaceRequests().size)
        assertNotEquals(replaceRequests()[0].header("Idempotency-Key"), replaceRequests()[1].header("Idempotency-Key"))
        assertEquals("다른 요리로 바꿨어요: 계란말이", vm.message.value)
    }

    @Test
    fun conflictTwiceShowsServerMessageAndKeepsButtonEnabled() {
        h.route("POST", replacePath) { h.error(409, MenuReplace.CODE_CONFLICT, conflictMessage) }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "gave up") { idle() && vm.message.value != null }
        assertEquals(2, replaceRequests().size)
        assertEquals(conflictMessage, vm.message.value)
        assertEquals("김치찌개", titles()[1])
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))
    }

    @Test
    fun limitReachedDisablesEveryCardOfThatRecommendation() {
        val message = "이 추천에서는 더 바꿀 수 없어요. 새로 추천받아 주세요."
        h.route("POST", replacePath) { h.error(409, MenuReplace.CODE_LIMIT_REACHED, message) }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "limit") { idle() && vm.message.value != null }
        assertEquals(message, vm.message.value)
        assertEquals(1, replaceRequests().size)
        assertEquals(setOf(9L), vm.menuReplaceState.value.limitReached)
        assertEquals(MenuReplace.ButtonState.DISABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))
        assertEquals(MenuReplace.ButtonState.DISABLED, MenuReplace.buttonState(CookedMenuRef(9, 0), vm.menuReplaceState.value, false))
        // 꺼진 뒤에는 보내지 않는다
        assertFalse(h.onMain { vm.replaceMenu(ref) })
        assertFalse(h.onMain { vm.replaceMenu(CookedMenuRef(9, 0)) })
        assertEquals(1, replaceRequests().size)
        // 새 추천은 켜져 있다
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(CookedMenuRef(10, 0), vm.menuReplaceState.value, false))
    }

    @Test
    fun noReplacementDisablesOnlyThatCard() {
        val message = "바꿀 만한 다른 요리를 찾지 못했어요."
        h.route("POST", replacePath) { h.error(409, MenuReplace.CODE_NO_REPLACEMENT, message) }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "none") { idle() && vm.message.value != null }
        assertEquals(message, vm.message.value)
        assertEquals(setOf(ref), vm.menuReplaceState.value.noReplacement)
        assertFalse(h.onMain { vm.replaceMenu(ref) })
        assertEquals(1, replaceRequests().size)
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(CookedMenuRef(9, 0), vm.menuReplaceState.value, false))
    }

    @Test
    fun rateLimitedShowsServerMessageAndNetworkFailureReenablesButton() {
        h.route("POST", replacePath) { h.error(429, "RATE_LIMITED", "요청이 너무 많아요. 잠시 후 다시 시도해 주세요.") }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "429") { idle() && vm.message.value != null }
        assertEquals("요청이 너무 많아요. 잠시 후 다시 시도해 주세요.", vm.message.value)
        assertEquals(1, replaceRequests().size)
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))
        h.onMain { vm.clearMessage() }

        // 연결이 끊기면 지금까지의 네트워크 안내, 버튼은 다시 켜진다
        h.route("POST", replacePath) { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "network failure") { idle() && vm.message.value != null }
        assertTrue(vm.message.value, vm.message.value in setOf(NetworkErrorMessages.OFFLINE, NetworkErrorMessages.TIMEOUT))
        assertEquals("김치찌개", titles()[1])
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))
        assertEquals(MenuReplaceState(), vm.menuReplaceState.value)
    }

    @Test
    fun unknownPositionIsIgnored() {
        assertFalse(h.onMain { vm.replaceMenu(CookedMenuRef(9, -1)) })
        assertTrue(h.requests("POST", "/households/1/menu-recommendations/9/menus/.*").isEmpty())
    }
}
