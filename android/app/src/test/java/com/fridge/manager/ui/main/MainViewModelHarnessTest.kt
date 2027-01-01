package com.fridge.manager.ui.main

import android.app.Application
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import java.io.File
import com.fridge.manager.domain.menu.AiProviderPreference
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * [MainViewModel] 을 실제 저장소·Room·MockWebServer 위에서 돌려 보는 테스트([MainViewModelHarness]).
 * 정책 객체 단위 테스트로는 잡히지 않는 "뷰모델이 그 정책을 실제로 부르는지"(한 줄을 지워도 테스트가 통과하던 곳)를 본다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainViewModelHarnessTest {

    private val hh = 1L
    private lateinit var h: MainViewModelHarness
    private val vm get() = h.vm

    @Before
    fun setUp() {
        h = MainViewModelHarness()
        h.seedSession(householdId = hh, userId = 7)
    }

    @After
    fun tearDown() {
        h.close()
    }

    // ---- JSON ----

    private fun itemJson(id: Long, name: String, quantity: Double, status: String = "ACTIVE", household: Long = hh) =
        """{"id":$id,"household_id":$household,"location_id":10,"location_path":"냉장고","name":"$name",
           "category":"DAIRY","quantity":$quantity,"unit":"개","expiry_date":null,"expiry_type":"USE_BY",
           "expiry_state":"NONE","status":"$status","updated_at":"2026-12-18T00:00:00Z"}"""

    private fun activityJson(id: Long, household: Long = hh, entityId: Long = 5) =
        """{"id":$id,"household_id":$household,"actor_user_id":7,"actor_nickname":"tester","entity_type":"ITEM",
           "entity_id":$entityId,"action_type":"CREATED","detail":{"name":"우유"},"created_at":"2026-12-18T00:00:00Z"}"""

    private fun activitiesJson(ids: Iterable<Long>, nextCursor: Long?, household: Long = hh) =
        """{"items":[${ids.joinToString(",") { activityJson(it, household) }}],"next_cursor":$nextCursor}"""

    private fun shoppingJson(id: Long, name: String) =
        """{"id":$id,"household_id":$hh,"name":"$name","category":"DAIRY","quantity":1.0,"unit":"개",
           "is_purchased":false,"created_by":7,"created_at":"2026-12-18T00:00:00Z","updated_at":"2026-12-18T00:00:00Z"}"""

    private fun menuJson(id: Long) =
        """{"id":$id,"household_id":$hh,"model_name":"test-model","status":"SUCCEEDED","resolved_region":"서울",
           "menus":[],"created_at":"2026-12-18T00:00:00Z"}"""

    private fun milk() = FoodItem(
        id = 5, householdId = hh, locationId = 10, locationPath = "냉장고", name = "우유", category = "DAIRY",
        quantity = 3.0, unit = "개", expiryDate = null, expiryType = "USE_BY", dDay = null,
        expiryState = ExpiryState.NONE, status = "ACTIVE", memo = null,
    )

    private val consumePath = "/households/1/items/5/consume"
    private val itemsPath = "/households/1/items"
    private val shoppingPath = "/households/1/shopping-items"
    private val activitiesPath = "/households/1/activities"
    private val menuPath = "/households/1/menu-recommendations"

    private fun consumeRequests() = h.requests("POST", consumePath)

    private fun recentlyConsumedRequests() = h.requests("GET", itemsPath).filter { it.query["status"] == "CONSUMED" }

    /** 서버에 우유 3개가 있고, 소비하면 남은 양을 돌려준다(부분 소비). */
    private fun serveMilkWithPartialConsume() {
        val quantity = AtomicInteger(3)
        h.route("GET", itemsPath) { req ->
            if (req.query["status"] == "CONSUMED") h.json("[${itemJson(9, "두부", 0.0, "CONSUMED")}]")
            else h.json("[${itemJson(5, "우유", quantity.get().toDouble())}]")
        }
        h.route("POST", consumePath) { h.json(itemJson(5, "우유", quantity.decrementAndGet().toDouble())) }
    }

    private fun noItemActionInFlight() = vm.inFlightItemActions.value.isEmpty()

    // ---- a. 소비 중복 방지 키 ----

    @Test
    fun consumeItemSendsAFreshIdempotencyKeyForEveryTap() {
        serveMilkWithPartialConsume()

        h.onMain { vm.consumeItem(5, amount = 1.0) }
        h.awaitUntil(what = "first consume") { consumeRequests().size == 1 && noItemActionInFlight() }
        h.onMain { vm.consumeItem(5, amount = 1.0) }
        h.awaitUntil(what = "second consume") { consumeRequests().size == 2 && noItemActionInFlight() }

        val keys = consumeRequests().map { it.header("Idempotency-Key") }
        assertEquals(2, keys.size)
        assertFalse("첫 요청에 키가 없다", keys[0].isNullOrBlank())
        assertFalse("둘째 요청에 키가 없다", keys[1].isNullOrBlank())
        assertNotEquals("누를 때마다 새 키여야 한다", keys[0], keys[1])
        // 보낸 내용도 그대로(차감량 1)
        consumeRequests().forEach { req ->
            assertEquals(1.0, Json.parseToJsonElement(req.body).jsonObject["amount"]!!.jsonPrimitive.content.toDouble(), 0.0)
        }
    }

    // ---- b. 소비 `처리 중`(409) ----

    @Test
    fun consumeInProgressShowsCheckMessageAndResyncsItemsWithoutResending() {
        h.route("GET", itemsPath) { h.json("[${itemJson(5, "우유", 3.0)}]") }
        h.route("POST", consumePath) { h.error(409, "IDEMPOTENCY_IN_PROGRESS", "앞선 요청을 처리하고 있어요.") }

        h.onMain { vm.consumeItem(5, amount = 1.0) }
        h.awaitUntil(what = "in-progress message") { vm.message.value == ConsumeInProgress.MESSAGE && noItemActionInFlight() }

        assertEquals(ConsumeInProgress.MESSAGE, vm.message.value)
        val consumeIndex = h.recorded.indexOfFirst { it.method == "POST" && it.path == consumePath }
        val syncAfter = h.recorded.drop(consumeIndex + 1)
            .any { it.method == "GET" && it.path == itemsPath && it.query["status"] == "ACTIVE" }
        assertTrue("소비 요청 뒤에 품목 목록을 다시 받아야 한다", syncAfter)
        assertEquals("소비 요청을 다시 보내면 안 된다", 1, consumeRequests().size)
        assertNull("`다시 시도` 스낵바를 띄우면 안 된다", vm.retryPrompt.value)
    }

    // ---- c. 장보기에 추가: 차례로 처리 ----

    @Test
    fun addingTheSameItemToShoppingTwiceInARowCreatesOnlyOne() {
        val serverList = CopyOnWriteArrayList<String>()
        val nextId = AtomicInteger(100)
        h.route("GET", shoppingPath) { h.json(serverList.joinToString(",", "[", "]")) }
        h.route("POST", shoppingPath) { req ->
            val name = Json.parseToJsonElement(req.body).jsonObject["name"]!!.jsonPrimitive.content
            val created = shoppingJson(nextId.getAndIncrement().toLong(), name)
            serverList += created
            h.json(created, code = 201)
        }
        val item = milk()

        // 한 번에 두 번 누른다(둘 다 첫 요청이 나가기 전에 시작)
        h.onMain {
            vm.addFoodItemToShopping(item)
            vm.addFoodItemToShopping(item)
        }
        val alreadyThere = "'우유'는 이미 장보기 목록에 있어요."
        h.awaitUntil(what = "second tap reports already there") { vm.message.value == alreadyThere }

        assertEquals("같은 이름을 두 번 만들면 안 된다", 1, h.requests("POST", shoppingPath).size)
        assertEquals(listOf("우유"), vm.shoppingItems.value.map { it.name })
        assertEquals("우유" to alreadyThere, vm.addToShoppingNote.value)
    }

    // Phase 236: 장보기 목록을 보고 있는 화면이 없어도(`shoppingItems.value` 가 빈 목록) 같은 이름을 두 번 만들지 않는다
    @Test
    fun addingTheSameItemToShoppingAgainWithoutAnyCollectorCreatesOnlyOne() {
        // 흐름을 모으지 않는 도구로 바꾼다(뷰모델은 아직 만들지 않았다)
        h.close()
        h = MainViewModelHarness(collectFlows = false)
        h.seedSession(householdId = hh, userId = 7)
        val serverList = CopyOnWriteArrayList<String>()
        val nextId = AtomicInteger(100)
        h.route("GET", shoppingPath) { h.json(serverList.joinToString(",", "[", "]")) }
        h.route("POST", shoppingPath) { req ->
            val name = Json.parseToJsonElement(req.body).jsonObject["name"]!!.jsonPrimitive.content
            val created = shoppingJson(nextId.getAndIncrement().toLong(), name)
            serverList += created
            h.json(created, code = 201)
        }
        val item = milk()

        h.onMain { vm.addFoodItemToShopping(item) }
        h.awaitUntil(what = "first add done") { vm.message.value == "'우유'를 장보기 목록에 추가했어요." }
        assertEquals(1, h.requests("POST", shoppingPath).size)
        // 모으는 곳이 없으니 `.value` 는 여전히 비어 있다 — 중복 확인이 이 값에 기대면 둘째도 만들어진다
        assertEquals(emptyList<Any>(), vm.shoppingItems.value)

        h.onMain { vm.addFoodItemToShopping(item) }
        val alreadyThere = "'우유'는 이미 장보기 목록에 있어요."
        h.awaitUntil(what = "second add reports already there") { vm.message.value == alreadyThere }

        assertEquals("같은 이름을 두 번 만들면 안 된다", 1, h.requests("POST", shoppingPath).size)
        assertEquals("우유" to alreadyThere, vm.addToShoppingNote.value)
    }

    // Phase 236: 앞의 `먹었어요` 가 처리되는 동안 또 누르면 요청은 하나만 나가고, 안내는 한 번만 뜬다
    @Test
    fun secondConsumeTapWhileFirstIsInFlightSendsOnePostAndTellsTheUserOnce() {
        val release = CountDownLatch(1)
        h.route("GET", itemsPath) { h.json("[${itemJson(5, "우유", 3.0)}]") }
        h.route("POST", consumePath) {
            // 첫 요청이 진행 중인 동안의 화면을 보려고 응답을 붙잡아 둔다
            release.await(10, TimeUnit.SECONDS)
            h.json(itemJson(5, "우유", 2.0))
        }
        try {
            h.onMain {
                vm.consumeItem(5, amount = 1.0)
                vm.consumeItem(5, amount = 1.0)
            }
            h.awaitUntil(what = "busy notice") { vm.message.value == BusyTapNotice.MESSAGE }
            assertEquals("앞의 요청을 처리하고 있어요. 잠시만요.", vm.message.value)
            h.awaitUntil(what = "first consume sent") { consumeRequests().size == 1 }

            // 안내를 닫은 뒤 더 눌러도 같은 진행 중 동작에는 다시 띄우지 않는다
            h.onMain {
                vm.clearMessage()
                vm.consumeItem(5, amount = 1.0)
                vm.consumeItem(5, amount = 1.0)
            }
            assertNull("진행 중 동작 하나에 안내는 한 번만", h.onMain { vm.message.value })
            // 다른 동작(폐기)은 진행 중이어도 안내하지 않는다
            h.onMain { vm.discardItem(5) }
            assertNull(h.onMain { vm.message.value })
        } finally {
            release.countDown()
        }
        h.awaitUntil(what = "first consume done") {
            vm.message.value == "먹고 남은 양을 기록했어요." && noItemActionInFlight()
        }
        assertEquals("진행 중에 누른 것은 보내지 않는다", 1, consumeRequests().size)

        // 앞 동작이 끝난 뒤의 새 진행 중 동작에서는 다시 알린다
        val release2 = CountDownLatch(1)
        h.route("POST", consumePath) {
            release2.await(10, TimeUnit.SECONDS)
            h.json(itemJson(5, "우유", 1.0))
        }
        try {
            h.onMain {
                vm.consumeItem(5, amount = 1.0)
                vm.consumeItem(5, amount = 1.0)
            }
            h.awaitUntil(what = "busy notice again") { vm.message.value == BusyTapNotice.MESSAGE }
        } finally {
            release2.countDown()
        }
        h.awaitUntil(what = "second consume done") { consumeRequests().size == 2 && noItemActionInFlight() }
    }

    // ---- d. AI 메뉴 추천: 이번만 뺄 재료 ----

    private fun generateMenu(exclude: List<String>) = h.onMain {
        vm.generateMenuRecommendation(
            // 기본값(2)은 본문에 실리지 않으므로 다른 값을 쓴다
            servings = 3,
            maxCookMinutes = null,
            stylePreference = null,
            prioritizeExpiring = true,
            excludeIngredients = exclude,
        )
    }

    @Test
    fun menuRequestCarriesSanitizedExcludeIngredients() {
        h.route("POST", menuPath) { h.json(menuJson(77)) }

        generateMenu(listOf("  두부 ", "버섯", "두부", "", "  "))
        h.awaitUntil(what = "menu request") { h.requests("POST", menuPath).size == 1 && !vm.isGeneratingMenu.value }

        val body = Json.parseToJsonElement(h.requests("POST", menuPath).single().body).jsonObject
        val sent = body["exclude_ingredients"]?.jsonArray?.map { it.jsonPrimitive.content }
        assertEquals(listOf("두부", "버섯"), sent)
        assertEquals(sent, ExcludeOnceIngredients.sanitize(listOf("  두부 ", "버섯", "두부", "", "  ")))
        assertEquals("true", h.requests("POST", menuPath).single().query["async_mode"])
    }

    @Test
    fun menuRequestOmitsExcludeIngredientsWhenNothingToExclude() {
        h.route("POST", menuPath) { h.json(menuJson(78)) }

        // 공백뿐인 이름은 정리하면 빈 목록이다
        generateMenu(listOf("   "))
        h.awaitUntil(what = "menu request") { h.requests("POST", menuPath).size == 1 && !vm.isGeneratingMenu.value }
        generateMenu(emptyList())
        h.awaitUntil(what = "second menu request") { h.requests("POST", menuPath).size == 2 && !vm.isGeneratingMenu.value }

        h.requests("POST", menuPath).forEach { req ->
            val body = Json.parseToJsonElement(req.body).jsonObject
            assertFalse("빈 목록이면 칸을 보내지 않는다: ${req.body}", body.containsKey("exclude_ingredients"))
            assertEquals(3, body["servings"]!!.jsonPrimitive.content.toInt())
        }
    }

    // ---- Phase 269: 메뉴 평가·요리 기록 뒤 동작이 붙은 알림 ----

    @Test
    fun dislikeShowsRegeneratePromptAndCookedRecordAsksTaste() {
        val feedbackPath = "/households/1/menu-recommendations/9/menus/1/feedback"
        val cookedPath = "/households/1/menu-recommendations/9/menus/1/cooked"
        val ref = CookedMenuRef(9, 1)
        h.route("PUT", feedbackPath) { req ->
            val rating = Json.parseToJsonElement(req.body).jsonObject["rating"]?.jsonPrimitive?.content
            h.json("""{"menu_title":"김치찌개","rating":"$rating"}""")
        }
        h.route("POST", cookedPath) {
            h.json("""{"id":3,"household_id":1,"recommendation_id":9,"menu_index":1,"menu_title":"김치찌개"}""")
        }

        // 별로예요 → `다음 추천부터 덜 보여 드릴게요` + `다시 추천받기`(일반 알림으로는 띄우지 않는다)
        assertTrue(h.onMain { vm.rateMenu(ref, null, com.fridge.manager.domain.model.MenuRating.DISLIKE) })
        h.awaitUntil(what = "dislike prompt") { vm.menuFollowUpPrompt.value != null }
        val dislike = vm.menuFollowUpPrompt.value!!
        assertEquals(MenuFeedbackPolicy.DISLIKE_MESSAGE, dislike.message)
        assertEquals("다시 추천받기", dislike.actionLabel)
        assertEquals(MenuFollowUpAction.Regenerate, dislike.action)
        assertNull(vm.message.value)
        h.onMain { vm.clearMenuFollowUpPrompt(dislike.id) }
        assertNull(vm.menuFollowUpPrompt.value)

        // 요리 기록만 → `요리 기록을 남겼어요. 맛은 어땠나요?` + `좋아요`(그 메뉴)
        assertTrue(h.onMain { vm.recordCookedOnly(ref) })
        h.awaitUntil(what = "cooked prompt") { vm.menuFollowUpPrompt.value != null }
        val cooked = vm.menuFollowUpPrompt.value!!
        assertEquals("요리 기록을 남겼어요. 맛은 어땠나요?", cooked.message)
        assertEquals("좋아요", cooked.actionLabel)
        assertEquals(MenuFollowUpAction.Like(ref), cooked.action)
        h.onMain { vm.clearMenuFollowUpPrompt(cooked.id) }

        // `좋아요`를 누르면 그 메뉴가 좋아요로 저장되고, 좋아요에는 알림이 없다
        assertTrue(h.onMain { vm.rateMenu(ref, null, com.fridge.manager.domain.model.MenuRating.LIKE) })
        h.awaitUntil(what = "like saved") {
            h.requests("PUT", feedbackPath).size == 2 &&
                vm.menuFeedback.value[ref]?.rating == com.fridge.manager.domain.model.MenuRating.LIKE
        }
        assertNull(vm.menuFollowUpPrompt.value)

        // 이미 좋아요한 메뉴는 다시 묻지 않고 지금까지의 알림만 보인다
        h.awaitUntil(what = "cooked idle") { !vm.isApplyingCookedUsage.value }
        assertTrue(h.onMain { vm.recordCookedOnly(ref) })
        h.awaitUntil(what = "plain cooked message") { vm.message.value == CookedRecordOnly.SUCCESS_MESSAGE }
        assertNull(vm.menuFollowUpPrompt.value)
    }

    // ---- e. 최근 다 먹은 것: 잦은 요청 막기 + 품목이 바뀌면 다시 받기 ----

    @Test
    fun recentlyConsumedIsThrottledAndReloadedAfterAConsume() {
        serveMilkWithPartialConsume()

        h.onMain { vm.loadRecentlyConsumed() }
        h.awaitUntil(what = "first recently-consumed load") { vm.recentlyConsumed.value != null }
        assertEquals(hh to listOf(BuyAgainEntry("두부", "DAIRY", "개")), vm.recentlyConsumed.value)
        assertEquals(1, recentlyConsumedRequests().size)
        assertEquals("recent", recentlyConsumedRequests().single().query["sort"])

        // 바로 다시 열면 받지 않는다(요청이 나갔다면 로컬 서버에는 수 ms 안에 닿는다)
        h.onMain { vm.loadRecentlyConsumed() }
        Thread.sleep(400)
        assertEquals("5분 안에 다시 열면 받지 않는다", 1, recentlyConsumedRequests().size)

        // 품목을 소비한 뒤에는 다음에 열 때 다시 받는다
        h.onMain { vm.consumeItem(5, amount = 1.0) }
        h.awaitUntil(what = "consume done") { vm.message.value == "먹고 남은 양을 기록했어요." && noItemActionInFlight() }
        assertEquals("소비만으로는 받지 않는다(다음에 열 때)", 1, recentlyConsumedRequests().size)
        h.onMain { vm.loadRecentlyConsumed() }
        h.awaitUntil(what = "reload after consume") { recentlyConsumedRequests().size == 2 }
    }

    // ---- f. 활동 이력 더 보기 ----

    @Test
    fun loadMoreActivitiesUsesOldestShownIdAsCursorAndStopsAtTheEnd() {
        h.route("GET", activitiesPath) { req ->
            when (req.query["cursor"]) {
                null -> h.json(activitiesJson((30L downTo 11L), nextCursor = 11))
                "11" -> h.json(activitiesJson((10L downTo 6L), nextCursor = 6))
                "6" -> h.json(activitiesJson((5L downTo 1L), nextCursor = null))
                else -> h.json("{}", code = 400)
            }
        }
        h.onMain { vm.refreshAll() }
        h.awaitUntil(what = "latest 20 activities") { vm.activityHistory.value.size == 20 }
        assertNull(vm.activityHasMore.value)

        h.onMain { vm.loadMoreActivities() }
        h.awaitUntil(what = "second page") { vm.activityHistory.value.size == 25 && !vm.isLoadingMoreActivities.value }
        val cursorRequests = { h.requests("GET", activitiesPath).filter { it.query["cursor"] != null } }
        assertEquals(listOf("11"), cursorRequests().map { it.query["cursor"] })
        assertEquals("30", cursorRequests().single().query["limit"])
        assertEquals((30L downTo 6L).toList(), vm.activityHistory.value.map { it.id })
        assertEquals(true, vm.activityHasMore.value)

        h.onMain { vm.loadMoreActivities() }
        h.awaitUntil(what = "last page") { vm.activityHistory.value.size == 30 && !vm.isLoadingMoreActivities.value }
        assertEquals(listOf("11", "6"), cursorRequests().map { it.query["cursor"] })
        assertEquals((30L downTo 1L).toList(), vm.activityHistory.value.map { it.id })
        assertEquals(false, vm.activityHasMore.value)
        assertNull(vm.activityLoadMoreError.value)
    }

    // ---- g. 가구 전환·로그아웃 때 화면 상태 비우기 ----

    /** 품목 기록·장보기 추가 결과·최근 다 먹은 것·활동 이력을 모두 채운다. */
    private fun fillHouseholdScopedState() {
        h.route("GET", itemsPath) { req ->
            if (req.query["status"] == "CONSUMED") h.json("[${itemJson(9, "두부", 0.0, "CONSUMED")}]")
            else h.json("[${itemJson(5, "우유", 3.0)}]")
        }
        h.route("GET", activitiesPath) { h.json(activitiesJson((30L downTo 11L), nextCursor = 11)) }
        val serverList = CopyOnWriteArrayList<String>()
        h.route("GET", shoppingPath) { h.json(serverList.joinToString(",", "[", "]")) }
        h.route("POST", shoppingPath) {
            val created = shoppingJson(100, "우유")
            serverList += created
            h.json(created, code = 201)
        }

        h.onMain { vm.refreshAll() }
        h.awaitUntil(what = "activities") { vm.activityHistory.value.size == 20 }
        h.onMain { vm.loadMoreActivities() }
        h.awaitUntil(what = "has-more known") { vm.activityHasMore.value != null }
        h.onMain { vm.loadItemHistory(5) }
        h.awaitUntil(what = "item history") { vm.itemHistory.value?.logs?.isNotEmpty() == true }
        h.onMain { vm.loadRecentlyConsumed() }
        h.awaitUntil(what = "recently consumed") { vm.recentlyConsumed.value != null }
        h.onMain { vm.addFoodItemToShopping(milk()) }
        h.awaitUntil(what = "add-to-shopping note") { vm.addToShoppingNote.value != null }
    }

    private fun householdScopedStateIsEmpty() = vm.itemHistory.value == null &&
        vm.addToShoppingNote.value == null &&
        vm.recentlyConsumed.value == null &&
        vm.activityHistory.value.isEmpty() &&
        vm.activityHasMore.value == null

    private fun assertHouseholdScopedStateIsEmpty() {
        assertNull(vm.itemHistory.value)
        assertNull(vm.addToShoppingNote.value)
        assertNull(vm.recentlyConsumed.value)
        assertEquals(emptyList<Any>(), vm.activityHistory.value)
        assertNull(vm.activityHasMore.value)
    }

    @Test
    fun switchingHouseholdClearsHouseholdScopedState() {
        h.addHousehold(2)
        fillHouseholdScopedState()

        h.onMain { vm.switchHousehold(2) }
        // 새 가구(기록 없음)의 새로고침까지 끝난 뒤에 본다
        h.awaitUntil(what = "household 2 refreshed") {
            vm.currentHouseholdId.value == 2L && h.requests("GET", "/households/2/activities").isNotEmpty()
        }
        h.awaitUntil(what = "state cleared after switch") { householdScopedStateIsEmpty() }

        assertHouseholdScopedStateIsEmpty()
        // 이전 가구 것을 새 가구에서 다시 받지도 않는다(화면이 열 때만 받음)
        assertTrue(h.requests("GET", "/households/2/items").none { it.query["status"] == "CONSUMED" })
    }

    @Test
    fun logoutClearsHouseholdScopedState() {
        fillHouseholdScopedState()

        h.onMain { vm.logout() }
        h.awaitUntil(what = "logged out") {
            !vm.isLoggingOut.value && vm.currentHouseholdId.value == null && vm.isLoggedIn.value == null
        }
        h.awaitUntil(what = "state cleared after logout") { householdScopedStateIsEmpty() }

        assertHouseholdScopedStateIsEmpty()
        assertEquals(1, h.requests("POST", "/auth/logout").size)
        assertEquals(emptyList<Any>(), vm.shoppingItems.value)
    }

    // Phase 259: 로그아웃하면 기기에 남은 사진 임시 파일과 가구별 추천 조건(직접 적은 스타일)을 지운다
    @Test
    fun logoutClearsPhotoCachesAndSavedMenuConditions() {
        val cache = ApplicationProvider.getApplicationContext<Application>().cacheDir
        val leftovers = LogoutLeftovers.PHOTO_CACHE_DIR_NAMES.map { name ->
            File(File(cache, name).apply { mkdirs() }, "leftover.jpg").apply { writeText("x") }
        }
        val unrelated = File(File(cache, "phase259-other").apply { mkdirs() }, "keep.bin").apply { writeText("x") }
        runBlocking {
            h.aiMenuPreferences.setMenuConditions(hh, MenuConditionDefaults(style = "아이 반찬, 덜 맵게").encode())
            h.aiMenuPreferences.setMenuConditions(2, MenuConditionDefaults(servings = 4).encode())
            h.aiMenuPreferences.setProviderPreference(AiProviderPreference.GEMINI_FREE)
        }
        try {
            // 화면이 쓰는 값도 저장한 조건을 보고 있다
            h.awaitUntil(what = "saved conditions loaded") { vm.savedMenuConditions.value?.defaults?.style == "아이 반찬, 덜 맵게" }

            h.onMain { vm.logout() }
            h.awaitUntil(what = "logged out") {
                !vm.isLoggingOut.value && vm.currentHouseholdId.value == null && vm.isLoggedIn.value == null
            }
            h.awaitUntil(what = "leftovers cleared") { leftovers.none { it.exists() } }

            runBlocking {
                assertNull(h.aiMenuPreferences.menuConditionsFlow(hh).first())
                assertNull(h.aiMenuPreferences.menuConditionsFlow(2).first())
                // 개인 자료가 아닌 AI 엔진 선호와 다른 캐시는 그대로다
                assertEquals(AiProviderPreference.GEMINI_FREE, h.aiMenuPreferences.providerPreferenceFlow.first())
            }
            assertTrue(unrelated.exists())
        } finally {
            unrelated.parentFile?.deleteRecursively()
            runBlocking {
                h.aiMenuPreferences.clearAllMenuConditions()
                h.aiMenuPreferences.setProviderPreference(AiProviderPreference.AUTO)
            }
        }
    }

    // ---- h. 다른 가구 참여 실패 ----

    @Test
    fun joinOtherHouseholdFailureReportsTheReasonAndReleasesTheButton() {
        h.route("POST", "/households/join") { h.error(404, "INVITE_NOT_FOUND", "초대 코드를 찾을 수 없어요.") }
        val results = CopyOnWriteArrayList<AtomicReference<String?>>()

        h.onMain { vm.joinOtherHousehold("NOPE1234") { results += AtomicReference(it) } }
        h.awaitUntil(what = "join result") { results.isNotEmpty() && !vm.isSettingUpHousehold.value }

        assertEquals(1, results.size)
        val text = results.single().get()
        assertNotNull("실패면 창에 보일 문구가 와야 한다", text)
        assertEquals("초대 코드를 찾을 수 없어요.", text)
        assertEquals(text, vm.message.value)
        assertFalse(vm.isSettingUpHousehold.value)
        assertEquals("""{"code":"NOPE1234"}""", h.requests("POST", "/households/join").single().body)
        // 가구는 그대로
        assertEquals(hh, vm.currentHouseholdId.value)
    }
}
