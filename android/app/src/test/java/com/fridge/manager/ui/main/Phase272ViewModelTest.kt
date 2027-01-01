package com.fridge.manager.ui.main

import android.app.Application
import com.fridge.manager.domain.model.MenuRating
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 272: 메뉴 자리가 바뀔 수 있으므로 평가·요리 기록·바꾸기에 화면에서 본 제목(`expected_title`)을 보내고,
 * `409 MENU_CHANGED` 면 목록을 새로 받는다. 바꾸기 응답은 추천 전체로 반영하고, 응답을 잃으면 목록을 새로 받으며,
 * 다시 눌러도 같은 중복 방지 키를 쓴다([MainViewModelHarness]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase272ViewModelTest {

    private lateinit var h: MainViewModelHarness
    private val vm get() = h.vm

    private val listPath = "/households/1/menu-recommendations"
    private val statusPath = "/households/1/menu-recommendations/status"
    private val ref = CookedMenuRef(9, 1)
    private val replacePath = "/households/1/menu-recommendations/9/menus/1/replace"
    private val feedbackPath = "/households/1/menu-recommendations/9/menus/1/feedback"
    private val cookedPath = "/households/1/menu-recommendations/9/menus/1/cooked"
    private val candidatesPath = "/households/1/menu-recommendations/candidates"
    private val createPath = "/households/1/menu-recommendations/from-catalog"
    private val changedMessage = "메뉴가 바뀌었어요. 화면을 새로 불러올게요."

    private fun menuJson(title: String, feedback: String? = null) =
        """{"title":"$title","summary":"요약","cook_minutes":15""" + (feedback?.let { ""","feedback":"$it"""" } ?: "") + "}"

    private fun recJson(vararg menus: String, id: Long = 9) =
        """{"id":$id,"household_id":1,"model_name":"test-model","status":"SUCCEEDED","resolved_region":"서울",
           "menus":[${menus.joinToString(",")}],"created_at":"2026-12-18T00:00:00Z"}"""

    private val original = recJson(menuJson("된장찌개"), menuJson("김치찌개"), menuJson("두부조림"))

    /** 다른 기기가 1번 자리를 이미 바꾼 서버 목록 */
    private val changedElsewhere = recJson(menuJson("된장찌개"), menuJson("잡채"), menuJson("두부조림"))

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

    private fun titles() = vm.menuRecommendations.value.first { it.id == 9L }.menus.map { it.title }
    private fun idle() = vm.menuReplaceState.value.inFlight.isEmpty()
    private fun key(req: MainViewModelHarness.Recorded) = req.header("Idempotency-Key")

    // ---- 1. MENU_CHANGED ----

    @Test
    fun feedbackMenuChangedRefreshesAndDropsOptimisticRating() {
        h.route("PUT", feedbackPath) { h.error(409, MenuChanged.CODE, changedMessage) }
        h.route("GET", listPath) { h.json("[$changedElsewhere]") }
        val lists = h.requests("GET", listPath).size

        assertTrue(h.onMain { vm.rateMenu(ref, null, MenuRating.LIKE) })
        h.awaitUntil(what = "refreshed") { h.requests("GET", listPath).size > lists && titles()[1] == "잡채" }

        val req = h.requests("PUT", feedbackPath).single()
        assertEquals("""{"rating":"LIKE","expected_title":"김치찌개"}""", req.body)
        assertEquals(changedMessage, vm.message.value)
        // 화면 평가 값은 남지 않는다(새 요리에 예전 평가가 붙지 않게)
        assertNull(vm.menuFeedback.value[ref])
        assertNull(vm.menuFollowUpPrompt.value)

        // 다시 누르면 새 제목으로 보낸다
        h.route("PUT", feedbackPath) { h.json("""{"menu_title":"잡채","rating":"LIKE"}""") }
        assertTrue(h.onMain { vm.rateMenu(ref, null, MenuRating.LIKE) })
        h.awaitUntil(what = "saved") { h.requests("PUT", feedbackPath).size == 2 && vm.menuFeedback.value[ref]?.rating == MenuRating.LIKE }
        assertEquals("""{"rating":"LIKE","expected_title":"잡채"}""", h.requests("PUT", feedbackPath).last().body)
    }

    @Test
    fun feedbackMenuChangedWithoutServerMessageUsesFallback() {
        h.route("PUT", feedbackPath) { h.error(409, MenuChanged.CODE) }
        assertTrue(h.onMain { vm.rateMenu(ref, null, MenuRating.DISLIKE) })
        h.awaitUntil(what = "message") { vm.message.value != null }
        assertEquals(MenuChanged.MESSAGE, vm.message.value)
        assertEquals(changedMessage, MenuChanged.MESSAGE)
        assertNull(vm.menuFeedback.value[ref])
    }

    @Test
    fun cookedMenuChangedRefreshesWithoutRetryOrTastePrompt() {
        h.route("POST", cookedPath) { h.error(409, MenuChanged.CODE, changedMessage) }
        h.route("GET", listPath) { h.json("[$changedElsewhere]") }
        val lists = h.requests("GET", listPath).size

        assertTrue(h.onMain { vm.recordCookedOnly(ref) })
        h.awaitUntil(what = "refreshed") {
            h.requests("GET", listPath).size > lists && titles()[1] == "잡채" && !vm.isApplyingCookedUsage.value
        }
        assertEquals("""{"expected_title":"김치찌개"}""", h.requests("POST", cookedPath).single().body)
        assertEquals(changedMessage, vm.message.value)
        // `다시 시도`도, 맛을 묻는 알림도 없다
        assertNull(vm.retryPrompt.value)
        assertNull(vm.menuFollowUpPrompt.value)
    }

    @Test
    fun replaceMenuChangedRefreshesAndReenablesButton() {
        h.route("POST", replacePath) { h.error(409, MenuChanged.CODE, changedMessage) }
        h.route("PUT", feedbackPath) { h.json("""{"menu_title":"김치찌개","rating":"LIKE"}""") }
        assertTrue(h.onMain { vm.rateMenu(ref, null, MenuRating.LIKE) })
        h.awaitUntil(what = "like saved") { vm.menuFeedback.value[ref]?.rating == MenuRating.LIKE }
        h.route("GET", listPath) { h.json("[$changedElsewhere]") }
        val lists = h.requests("GET", listPath).size

        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "refreshed") { idle() && h.requests("GET", listPath).size > lists && titles()[1] == "잡채" }

        // 겹침이 아니므로 다시 보내지 않는다
        assertEquals(1, h.requests("POST", replacePath).size)
        assertEquals("""{"expected_title":"김치찌개"}""", h.requests("POST", replacePath).single().body)
        assertEquals(changedMessage, vm.message.value)
        assertNull(vm.menuFeedback.value[ref])
        assertEquals(MenuReplaceState(), vm.menuReplaceState.value)
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))
    }

    // ---- 2. 응답 전체로 반영 ----

    @Test
    fun replaceUsesWholeResponseAndForgetsRatingsOfEveryChangedSlot() {
        val other = CookedMenuRef(9, 0)
        h.route("PUT", "/households/1/menu-recommendations/9/menus/0/feedback") { h.json("""{"menu_title":"된장찌개","rating":"DISLIKE"}""") }
        assertTrue(h.onMain { vm.rateMenu(other, null, MenuRating.DISLIKE) })
        h.awaitUntil(what = "dislike saved") { vm.menuFeedback.value[other]?.rating == MenuRating.DISLIKE && vm.menuFollowUpPrompt.value != null }
        // Phase 272: 남은 횟수를 알면 함께 알린다
        assertEquals("다음 추천부터 덜 보여 드릴게요 (오늘 2회 남음)", vm.menuFollowUpPrompt.value?.message)
        h.onMain { vm.clearMenuFollowUpPrompt(vm.menuFollowUpPrompt.value!!.id) }

        // 그사이 다른 사람이 0번 자리를 바꿨다 — 응답에 함께 온다
        h.route("POST", replacePath) { h.json(recJson(menuJson("콩나물국"), menuJson("계란말이"), menuJson("두부조림", feedback = "LIKE"))) }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "replaced") { idle() && titles()[1] == "계란말이" }

        assertEquals(listOf("콩나물국", "계란말이", "두부조림"), titles())
        assertEquals(MenuRating.LIKE, vm.menuRecommendations.value.first().menus[2].feedback)
        // 제목이 달라진 0번 자리의 화면 평가도 버린다
        assertNull(vm.menuFeedback.value[other])
        assertNull(vm.menuFeedback.value[ref])
        assertEquals("다른 요리로 바꿨어요: 계란말이", vm.message.value)
    }

    // ---- 3. 응답을 잃은 바꾸기·늦게 온 목록 ----

    @Test
    fun lostReplaceResponseRefreshesListAndKeepsButtonEnabled() {
        h.route("POST", replacePath) { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        // 서버에는 반영됐다
        h.route("GET", listPath) { h.json("[${recJson(menuJson("된장찌개"), menuJson("계란말이"), menuJson("두부조림"))}]") }
        val lists = h.requests("GET", listPath).size

        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "refreshed") { idle() && h.requests("GET", listPath).size > lists && titles()[1] == "계란말이" }
        assertNotNull(vm.message.value)
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))
    }

    @Test
    fun serverErrorOnReplaceAlsoRefreshesButClientErrorDoesNot() {
        h.route("POST", replacePath) { h.error(500, "INTERNAL", "") }
        var lists = h.requests("GET", listPath).size
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "refreshed after 5xx") { idle() && h.requests("GET", listPath).size > lists }
        assertEquals(MenuReplace.ButtonState.ENABLED, MenuReplace.buttonState(ref, vm.menuReplaceState.value, false))

        h.onMain { vm.clearMessage() }
        h.route("POST", replacePath) { h.error(429, "RATE_LIMITED", "요청이 너무 많아요. 잠시 후 다시 시도해 주세요.") }
        lists = h.requests("GET", listPath).size
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "429") { idle() && vm.message.value != null }
        Thread.sleep(300)
        assertEquals(lists, h.requests("GET", listPath).size)
    }

    @Test
    fun listThatStartedBeforeReplaceDoesNotOverwriteTheResult() {
        val listStarted = CountDownLatch(1)
        val releaseList = CountDownLatch(1)
        h.route("GET", listPath) {
            listStarted.countDown()
            releaseList.await(5, TimeUnit.SECONDS)
            h.json("[$original]") // 바꾸기 전의 값
        }
        h.route("POST", replacePath) { h.json(recJson(menuJson("된장찌개"), menuJson("계란말이"), menuJson("두부조림"))) }
        val lists = h.requests("GET", listPath).size
        try {
            h.onMain { vm.refreshMenuRecommendations() }
            assertTrue(listStarted.await(5, TimeUnit.SECONDS))
            assertTrue(h.onMain { vm.replaceMenu(ref) })
            h.awaitUntil(what = "replaced") { idle() && titles()[1] == "계란말이" }
        } finally {
            releaseList.countDown()
        }
        h.awaitUntil(what = "list done") { h.requests("GET", listPath).size > lists && h.requests("GET", statusPath).size >= 2 }
        Thread.sleep(300)
        assertEquals("계란말이", titles()[1])

        // 그 뒤에 시작한 목록은 서버 값을 그대로 쓴다
        h.route("GET", listPath) { h.json("[$changedElsewhere]") }
        h.onMain { vm.refreshMenuRecommendations() }
        h.awaitUntil(what = "later list applied") { titles()[1] == "잡채" }
    }

    // ---- 4. 알림 ----

    @Test
    fun cookedPromptCarriesTitleAndLikeSendsItAndPromptIsClearedWhenSlotIsReplaced() {
        h.route("POST", cookedPath) {
            h.json("""{"id":3,"household_id":1,"recommendation_id":9,"menu_index":1,"menu_title":"김치찌개"}""")
        }
        assertTrue(h.onMain { vm.recordCookedOnly(ref) })
        h.awaitUntil(what = "cooked prompt") { vm.menuFollowUpPrompt.value != null && !vm.isApplyingCookedUsage.value }
        val prompt = vm.menuFollowUpPrompt.value!!
        assertEquals(MenuFollowUpAction.Like(ref, "김치찌개"), prompt.action)
        assertTrue(prompt.targets(ref))

        // 그 자리를 바꾸면 알림이 사라진다
        h.route("POST", replacePath) { h.json(recJson(menuJson("된장찌개"), menuJson("계란말이"), menuJson("두부조림"))) }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "replaced") { idle() && titles()[1] == "계란말이" }
        assertNull(vm.menuFollowUpPrompt.value)

        // 이미 떠 있던 알림의 `좋아요`를 눌러도 알림을 만들 때의 제목을 보내므로 서버가 거절한다
        h.route("PUT", feedbackPath) { h.error(409, MenuChanged.CODE, changedMessage) }
        val action = prompt.action as MenuFollowUpAction.Like
        assertTrue(h.onMain { vm.rateMenu(action.ref, null, MenuRating.LIKE, expectedTitle = action.title) })
        h.awaitUntil(what = "rejected") { vm.message.value == changedMessage }
        assertEquals("""{"rating":"LIKE","expected_title":"김치찌개"}""", h.requests("PUT", feedbackPath).single().body)
        assertNull(vm.menuFeedback.value[ref])
    }

    @Test
    fun promptIsClearedOnHouseholdSwitchAndLogout() {
        h.addHousehold(2)
        h.route("POST", cookedPath) {
            h.json("""{"id":3,"household_id":1,"recommendation_id":9,"menu_index":1,"menu_title":"김치찌개"}""")
        }
        assertTrue(h.onMain { vm.recordCookedOnly(ref) })
        h.awaitUntil(what = "cooked prompt") { vm.menuFollowUpPrompt.value != null && !vm.isApplyingCookedUsage.value }

        h.onMain { vm.switchHousehold(2) }
        h.awaitUntil(what = "switched") { vm.currentHouseholdId.value == 2L && vm.menuFollowUpPrompt.value == null }
        assertNull(vm.menuFollowUpPrompt.value)
    }

    @Test
    fun promptIsClearedOnLogout() {
        h.route("POST", cookedPath) {
            h.json("""{"id":3,"household_id":1,"recommendation_id":9,"menu_index":1,"menu_title":"김치찌개"}""")
        }
        assertTrue(h.onMain { vm.recordCookedOnly(ref) })
        h.awaitUntil(what = "cooked prompt") { vm.menuFollowUpPrompt.value != null && !vm.isApplyingCookedUsage.value }
        h.onMain { vm.logout() }
        h.awaitUntil(what = "logged out") { !vm.isLoggingOut.value && vm.currentHouseholdId.value == null }
        assertNull(vm.menuFollowUpPrompt.value)
    }

    // ---- 5. 중복 방지 키 ----

    @Test
    fun replaceReusesKeyAfterLostResponseAndUsesNewKeyAfterRejectionOrNewInput() {
        // 서버 오류(반영 여부를 모름) 뒤 목록이 그대로면 같은 내용 → 같은 키
        h.route("POST", replacePath) { h.error(503, "UNAVAILABLE", "") }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "first failed") { idle() && vm.message.value != null }
        h.onMain { vm.clearMessage() }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "second failed") { idle() && vm.message.value != null && h.requests("POST", replacePath).size == 2 }
        val lost = h.requests("POST", replacePath)
        assertTrue(IdempotencyKeys.isValid(key(lost[0]).orEmpty()))
        assertEquals(key(lost[0]), key(lost[1]))

        // 서버가 분명히 거절하면(4xx) 키를 버린다 → 다음에는 새 키
        h.onMain { vm.clearMessage() }
        h.route("POST", replacePath) { h.error(429, "RATE_LIMITED", "잠시 후 다시 시도해 주세요.") }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "rejected") { idle() && vm.message.value != null && h.requests("POST", replacePath).size == 3 }
        assertEquals(key(lost[0]), key(h.requests("POST", replacePath)[2]))
        h.onMain { vm.clearMessage() }
        h.route("POST", replacePath) { h.json(recJson(menuJson("된장찌개"), menuJson("계란말이"), menuJson("두부조림"))) }
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "replaced") { idle() && titles()[1] == "계란말이" }
        val afterReject = h.requests("POST", replacePath)[3]
        assertNotEquals(key(lost[0]), key(afterReject))

        // 성공 뒤(제목도 바뀜) 다시 누르면 새 키
        assertTrue(h.onMain { vm.replaceMenu(ref) })
        h.awaitUntil(what = "again") { idle() && h.requests("POST", replacePath).size == 5 }
        val again = h.requests("POST", replacePath)[4]
        assertNotEquals(key(afterReject), key(again))
        assertEquals("""{"expected_title":"계란말이"}""", again.body)
    }

    private fun candidatesJson(vararg titles: String) = titles.joinToString(",", """{"candidates":[""", "]}") {
        """{"title":"$it","dish_type":"찌개","minutes":25,"owned_main":["김치"],"missing_main":[],"owned_optional":[]}"""
    }

    private val state get() = vm.catalogPickState.value

    private fun loadCandidates() {
        h.route("GET", candidatesPath) { h.json(candidatesJson("김치찌개", "계란말이", "된장찌개")) }
        val before = h.requests("GET", candidatesPath).size
        h.onMain { vm.loadMenuCandidates(false, 30) }
        h.awaitUntil(what = "candidates") { h.requests("GET", candidatesPath).size > before && !state.isLoading }
    }

    private val created = recJson(menuJson("김치찌개"), menuJson("계란말이"), id = 31)

    @Test
    fun catalogCreateReusesKeyForSameInputAndNewKeyForDifferentInput() {
        loadCandidates()
        h.route("POST", createPath) { h.error(503, "UNAVAILABLE", "") }
        h.onMain { vm.toggleMenuCandidate("김치찌개"); vm.toggleMenuCandidate("계란말이") }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "first failed") { !state.isCreating && vm.message.value != null }
        h.onMain { vm.clearMessage() }
        // 같은 요리·조건으로 다시 누르면 같은 키
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "second failed") { !state.isCreating && vm.message.value != null && h.requests("POST", createPath).size == 2 }
        val first = h.requests("POST", createPath)
        assertTrue(IdempotencyKeys.isValid(key(first[0]).orEmpty()))
        assertEquals(key(first[0]), key(first[1]))

        // 고른 요리가 달라지면 새 키
        h.onMain { vm.clearMessage(); vm.toggleMenuCandidate("된장찌개") }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "third failed") { !state.isCreating && vm.message.value != null && h.requests("POST", createPath).size == 3 }
        val third = h.requests("POST", createPath)[2]
        assertNotEquals(key(first[0]), key(third))

        // 성공하면 키를 버린다 — 같은 요리를 일부러 다시 만들면 새 키
        h.onMain { vm.clearMessage() }
        h.route("POST", createPath) { h.json(created, code = 201) }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "created") { !state.isCreating && vm.menuRecommendations.value.firstOrNull()?.id == 31L }
        assertEquals(key(third), key(h.requests("POST", createPath)[3]))
        h.onMain { vm.toggleMenuCandidate("김치찌개"); vm.toggleMenuCandidate("계란말이"); vm.toggleMenuCandidate("된장찌개") }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "created again") { !state.isCreating && h.requests("POST", createPath).size == 5 }
        assertNotEquals(key(third), key(h.requests("POST", createPath)[4]))
    }

    // ---- 6. 422 갈래 ----

    @Test
    fun catalog422WithoutTitlesLocIsAnOrdinaryError() {
        loadCandidates()
        val message = "같은 요청 키가 다른 내용에 쓰였어요. 다시 시도해 주세요."
        h.route("POST", createPath) { h.error(422, "IDEMPOTENCY_KEY_REUSED", message) }
        h.onMain { vm.toggleMenuCandidate("김치찌개") }
        val loads = h.requests("GET", candidatesPath).size
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "failed") { !state.isCreating && vm.message.value != null }
        assertEquals(message, vm.message.value)
        assertNull(state.inlineMessage)
        assertEquals(listOf("김치찌개"), state.selected)
        Thread.sleep(200)
        assertEquals(loads, h.requests("GET", candidatesPath).size)

        // 다른 칸의 검증 오류도 후보 문제가 아니다
        h.onMain { vm.clearMessage() }
        h.route("POST", createPath) {
            h.json("""{"detail":[{"type":"less_than_equal","loc":["body","max_cook_minutes"],"msg":"Input should be less than or equal to 600"}]}""", code = 422)
        }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "failed again") { !state.isCreating && vm.message.value != null }
        assertNull(state.inlineMessage)
        assertEquals(loads, h.requests("GET", candidatesPath).size)
    }

    // ---- 7. 요리 후보로 만들기와 AI 추천 ----

    @Test
    fun catalogCreateDoesNotRaiseTheAiCompletedSignalAndBlocksAiGenerateWhileRunning() {
        loadCandidates()
        val release = CountDownLatch(1)
        h.route("POST", createPath) {
            release.await(5, TimeUnit.SECONDS)
            h.json(created, code = 201)
        }
        h.onMain { vm.toggleMenuCandidate("김치찌개"); vm.toggleMenuCandidate("계란말이") }
        try {
            assertTrue(h.onMain { vm.createMenuFromCandidates() })
            assertTrue(state.isCreating)
            // 만드는 중에는 AI 추천을 시작하지 않는다
            h.onMain {
                vm.generateMenuRecommendation(
                    servings = 2,
                    maxCookMinutes = 30,
                    stylePreference = null,
                    prioritizeExpiring = true,
                    excludeIngredients = listOf("오이"),
                )
            }
            Thread.sleep(200)
            assertFalse(vm.isGeneratingMenu.value)
            assertTrue(h.requests("POST", listPath).isEmpty())
            // 만드는 중에는 후보도 바꿀 수 없다
            assertFalse(CatalogPick.chipsEnabled(state))
        } finally {
            release.countDown()
        }
        h.awaitUntil(what = "created") { !state.isCreating && vm.menuRecommendations.value.firstOrNull()?.id == 31L }
        // 화면은 AI 추천 완료 신호에서만 `이번만 뺄 재료`를 비운다 — 요리 후보 결과는 따로 알린다
        assertNull(vm.latestCompletedMenuRecommendationId.value)
        assertEquals(31L, vm.catalogCreatedMenuRecommendationId.value)
        h.onMain { vm.consumeCatalogCreatedMenuRecommendation() }
        assertNull(vm.catalogCreatedMenuRecommendationId.value)
    }

    @Test
    fun dailyCapMakesChipsNonSelectable() {
        loadCandidates()
        h.route("POST", createPath) { h.error(429, CatalogPick.CODE_DAILY_CAP, "") }
        h.onMain { vm.toggleMenuCandidate("김치찌개") }
        assertTrue(h.onMain { vm.createMenuFromCandidates() })
        h.awaitUntil(what = "cap") { !state.isCreating && state.dailyCapReached }
        h.onMain { vm.toggleMenuCandidate("계란말이") }
        assertEquals(listOf("김치찌개"), state.selected)
        assertFalse(CatalogPick.chipsEnabled(state))
    }
}
