// 앱의 ApiService + DTO 로 실행 중인 fridge-server 를 호출해, 앱이 실제로 쓰는 요청·응답이
// 서버와 맞는지 확인한다. 응답이 DTO 로 디코딩되지 않으면(필수 필드 누락·타입 불일치) 실패.
//
// 사용법: gradle run --args="http://127.0.0.1:18000/api/v1/ <FAMILY_REGISTRATION_CODE>"
// 운영 서버에 실행하지 말 것(테스트 계정·가구·품목이 생성된다). AI_MENU_MODE=stub 서버 권장.

import com.fridge.manager.core.network.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import kotlin.system.exitProcess

// android/app/.../core/di/AppModule.kt provideJson() 과 같은 설정
private val appJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}
private val errorJson = Json { ignoreUnknownKeys = true }

private var token: String? = null
private val results = mutableListOf<Pair<String, Boolean>>()

private fun pass(name: String) {
    results += name to true
    println("PASS $name")
}

private fun fail(name: String, detail: String) {
    results += name to false
    println("FAIL $name  -> ${detail.take(400)}")
}

/** 호출이 성공하고 DTO 로 디코딩되면 PASS. 예외(HTTP 오류·직렬화 오류)는 FAIL. */
private suspend fun <T> step(name: String, block: suspend () -> T): T? = try {
    block().also { pass(name) }
} catch (e: HttpException) {
    fail(name, "HTTP ${e.code()} ${e.response()?.errorBody()?.string()}")
    null
} catch (e: Exception) {
    fail(name, "${e::class.simpleName}: ${e.message}")
    null
}

/** 오류 응답이 기대 코드이고 앱의 ApiErrorEnvelope 로 파싱되면 PASS. */
private suspend fun expectError(name: String, status: Int, code: String?, block: suspend () -> Any?) {
    try {
        block()
        fail(name, "expected HTTP $status but call succeeded")
    } catch (e: HttpException) {
        val raw = e.response()?.errorBody()?.string().orEmpty()
        val parsed = runCatching { errorJson.decodeFromString<ApiErrorEnvelope>(raw).error }.getOrNull()
        when {
            e.code() != status -> fail(name, "HTTP ${e.code()} $raw")
            code != null && parsed?.code != code -> fail(name, "error.code=${parsed?.code} raw=$raw")
            else -> pass(name)
        }
    } catch (e: Exception) {
        fail(name, "${e::class.simpleName}: ${e.message}")
    }
}

private fun check(name: String, cond: Boolean, detail: Any? = null) =
    if (cond) pass(name) else fail(name, detail.toString())

private fun minimalWebp(): ByteArray {
    // scripts/e2e_api.py 와 같은 최소 WebP 컨테이너 (서버는 RIFF/WEBP 시그니처만 검사)
    val b = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(4 + 18).put("WEBP".toByteArray())
    b.put("VP8L".toByteArray()).putInt(10).put(0x2f.toByte()).put(ByteArray(9))
    return b.array()
}

fun main(args: Array<String>) = runBlocking {
    val base = args.getOrNull(0) ?: "http://127.0.0.1:18000/api/v1/"
    val reg = args.getOrNull(1) ?: error("usage: <base_url/> <registration_code>")
    val http = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val t = token
            val r = if (t != null) chain.request().newBuilder().header("Authorization", "Bearer $t").build() else chain.request()
            chain.proceed(r)
        }
        .build()
    val api = Retrofit.Builder()
        .baseUrl(if (base.endsWith("/")) base else "$base/")
        .client(http)
        .addConverterFactory(appJson.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(ApiService::class.java)

    val sfx = (System.currentTimeMillis() / 1000 % 1_000_000).toString()
    val pw = "Ct-Passw0rd!$sfx"
    val today = LocalDate.now()

    // 1. 앱 시작·인증
    step("GET health") { api.getHealth() }
    val regA = step("POST auth/register (A)") { api.register(RegisterRequest("ct_a_$sfx", pw, "엄마$sfx", reg)) } ?: return@runBlocking report()
    expectError("register wrong code → 403/400 envelope", 403, null) { api.register(RegisterRequest("ct_x_$sfx", pw, "x", "wrong-code")) }
    val loginA = step("POST auth/login (A)") { api.login(LoginRequest("ct_a_$sfx", pw)) } ?: return@runBlocking report()
    expectError("login wrong password → 401 envelope", 401, null) { api.login(LoginRequest("ct_a_$sfx", "nope-$pw")) }
    val refreshed = step("POST auth/refresh") {
        val r = api.refreshTokens(RefreshRequest(loginA.refreshToken))
        r.body() ?: error("HTTP ${r.code()} ${r.errorBody()?.string()}")
    }
    token = (refreshed ?: loginA).accessToken
    check("register/login user ids match", regA.user.id == loginA.user.id, "${regA.user} / ${loginA.user}")
    step("GET users/me") { api.getMe() }
    // 인증 필요 (InAppApkUpdater 는 로그인 후 호출)
    runCatching { api.getLatestAndroidRelease() }.fold(
        { pass("GET releases/android/latest") },
        { e -> if (e is HttpException && e.code() == 404) pass("GET releases/android/latest (no release → 404)") else fail("GET releases/android/latest", e.toString()) },
    )
    step("PATCH users/me") { api.updateMe(UpdateUserMeRequest("엄마2$sfx")) }

    // 2. 가구·초대
    val h = step("POST households") { api.createHousehold(CreateHouseholdRequest("계약테스트 $sfx")) } ?: return@runBlocking report()
    val hid = h.id
    step("GET households") { api.getHouseholds() }
    step("PATCH households/{id}") { api.updateHousehold(hid, UpdateHouseholdRequest("계약테스트집 $sfx")) }
    step("PATCH households/{id}/location-settings") { api.updateHouseholdLocationSettings(hid, UpdateHouseholdLocationRequest("서울 마포구", "이마트,홈플러스")) }
    val invite = step("POST households/{id}/invites") { api.createInvite(hid) }
    val tokenA = token
    val regB = step("POST auth/register (B)") { api.register(RegisterRequest("ct_b_$sfx", pw, "아빠$sfx", reg)) }
    if (regB != null && invite != null) {
        token = regB.accessToken
        step("POST households/join (B)") { api.joinHousehold(JoinHouseholdRequest(invite.code)) }
        token = tokenA
    }
    step("GET households/{id}/members") { api.getMembers(hid) }.also {
        check("members = 2", it?.size == 2, it)
    }

    // 3. 카테고리·보관 장소
    val cats = step("GET categories") { api.getCategories(hid) }
    val cat = step("POST categories") { api.createCategory(hid, CreateCategoryRequest("간식$sfx", "🍪", "#FFAA00")) }
    if (cat != null) {
        step("PATCH categories/{id}") { api.updateCategory(hid, cat.id, UpdateCategoryRequest(name = "과자$sfx")) }
        step("DELETE categories/{id}") { api.deleteCategory(hid, cat.id, moveToCode = "ETC").let { check("DELETE category 2xx", it.isSuccessful, it.code()) } }
    }
    val locs = step("GET locations (flat)") { api.getLocations(hid) } ?: emptyList()
    step("GET locations (tree)") { api.getLocations(hid, format = "tree") }
    val root = locs.firstOrNull() ?: return@runBlocking report().also { fail("default locations exist", "none") }
    val shelf = step("POST locations") { api.createLocation(hid, CreateLocationRequest(parentId = root.id, name = "윗칸$sfx")) }
    if (shelf != null) step("PATCH locations/{id}") { api.updateLocation(hid, shelf.id, UpdateLocationRequest(name = "맨윗칸$sfx")) }
    val tmpLoc = step("POST locations (to delete)") { api.createLocation(hid, CreateLocationRequest(name = "임시$sfx")) }
    if (tmpLoc != null) step("DELETE locations/{id}") { api.deleteLocation(hid, tmpLoc.id).let { check("DELETE location 2xx", it.isSuccessful, it.code()) } }
    val locId = shelf?.id ?: root.id

    // 4. 품목·사진·묶음
    val milk = step("POST items") {
        api.createItem(hid, CreateItemRequest(locId, "우유", "DAIRY", 2.0, "개", today.plusDays(3).toString(), memo = "1L"))
    }
    val gim = step("POST items (lots)") {
        api.createItem(
            hid,
            CreateItemRequest(
                locId, "김", "ETC", 1.0, "봉",
                lots = listOf(
                    CreateItemLotRequest(2.0, today.plusDays(10).toString()),
                    CreateItemLotRequest(1.0, today.plusDays(30).toString(), openedAt = today.toString()),
                ),
            ),
        )
    }
    check("item lots returned", (gim?.lots?.size ?: 0) == 2, gim?.lots)
    step("GET items") { api.getItems(hid) }.also { check("items contains created", it?.any { i -> i.id == milk?.id } == true, it?.map { i -> i.name }) }
    step("GET items?q=") { api.getItems(hid, query = "우유") }
    step("GET items/expiring") { api.getExpiringItems(hid) }
    step("GET items/stats") { api.getMonthlyItemStats(hid) }
    val webp = minimalWebp()
    val up = step("POST items/photo-upload-url") { api.createPhotoUploadUrl(hid, PhotoUploadUrlRequest(webp.size, webp.size)) }
    if (up != null && milk != null) {
        val t = "image/webp".toMediaType()
        step("PUT media detail") { api.uploadMediaBytes(up.detailUploadUrl, webp.toRequestBody(t)) }
        step("PUT media thumb") { api.uploadMediaBytes(up.thumbUploadUrl, webp.toRequestBody(t)) }
        step("PATCH items/{id} (photo + fields)") {
            api.updateItem(hid, milk.id, UpdateItemRequest(name = "저지방 우유", memo = "900ml", detailImageKey = up.detailImageKey, thumbImageKey = up.thumbImageKey))
        }.also { check("item has image urls", it?.thumbImageUrl != null && it.detailImageUrl != null, it) }
        step("PATCH items/{id} (clear photo/memo/expiry)") {
            api.updateItem(hid, milk.id, UpdateItemRequest(clearImages = true, clearMemo = true, clearExpiryDate = true))
        }.also { check("item cleared", it?.thumbImageKey == null && it?.memo == null && it?.expiryDate == null, it) }
    }
    if (milk != null) {
        step("POST items/{id}/consume (amount)") { api.consumeItem(hid, milk.id, ConsumeItemRequest(amount = 0.5, note = "아침")) }
        step("POST items/{id}/consume (remaining)") { api.consumeItem(hid, milk.id, ConsumeItemRequest(remainingQuantity = 1.0)) }
    }
    if (gim != null) {
        val lot1 = gim.lots.first { it.openedAt == null }
        val added = step("POST items/{id}/lots") { api.addItemLot(hid, gim.id, CreateItemLotRequest(3.0, today.plusDays(60).toString(), memo = "다시 삼")) }
        step("POST lots/{lot}/consume") { api.consumeItemLot(hid, gim.id, lot1.id, ConsumeItemRequest(amount = 0.5)) }
        step("POST lots/{lot}/open (split)") { api.openItemLot(hid, gim.id, lot1.id, OpenItemLotRequest(quantity = 1.0, expiryDate = today.plusDays(2).toString())) }
        val newLot = added?.lots?.firstOrNull { it.memo == "다시 삼" }
        if (newLot != null) {
            step("PATCH lots/{lot}") { api.updateItemLot(hid, gim.id, newLot.id, UpdateItemLotRequest(quantity = 4.0, clearMemo = true)) }
            step("POST lots/{lot}/discard") { api.discardItemLot(hid, gim.id, newLot.id) }
        } else {
            fail("added lot found", added?.lots.toString())
        }
        step("POST items/{id}/consume (FIFO)") { api.consumeItem(hid, gim.id, ConsumeItemRequest(amount = 1.0)) }
    }
    val trash = step("POST items (to discard)") { api.createItem(hid, CreateItemRequest(locId, "상한 두부", "ETC")) }
    if (trash != null) step("POST items/{id}/discard") { api.discardItem(hid, trash.id) }
    expectError("GET items of other household → 403 FORBIDDEN envelope", 403, "FORBIDDEN") { api.getItems(hid + 100_000) }
    step("GET activities") { api.getActivities(hid) }.also { check("activities not empty", (it?.items?.size ?: 0) > 0, it) }

    // 5. 장보기 → 냉장고에 넣기 (새 품목 + Phase 38 합치기)
    val s1 = step("POST shopping-items") { api.createShoppingItem(hid, CreateShoppingItemRequest("계란", "ETC", 1.0, "판", "30구")) }
    val s2 = step("POST shopping-items (merge target)") { api.createShoppingItem(hid, CreateShoppingItemRequest("김", "ETC", 2.0, "봉")) }
    val s3 = step("POST shopping-items (to delete)") { api.createShoppingItem(hid, CreateShoppingItemRequest("콜라")) }
    step("GET shopping-items") { api.getShoppingItems(hid) }
    if (s1 != null) step("PATCH shopping-items/{id}") { api.updateShoppingItem(hid, s1.id, UpdateShoppingItemRequest(quantity = 2.0, clearMemo = true)) }
    if (s3 != null) step("DELETE shopping-items/{id}") { api.deleteShoppingItem(hid, s3.id).let { check("DELETE shopping 2xx", it.isSuccessful, it.code()) } }
    if (s1 != null && s2 != null && gim != null) {
        step("POST shopping-items/move-to-inventory") {
            api.moveShoppingItemsToInventory(
                hid,
                MoveToInventoryRequestDto(
                    listOf(
                        MoveShoppingItemEntryDto(s1.id, locId, today.plusDays(14).toString()),
                        MoveShoppingItemEntryDto(s2.id, locId, today.plusDays(90).toString(), mergeIntoItemId = gim.id),
                    ),
                ),
            )
        }.also { check("moved 2, merged into 김", it?.movedCount == 2 && it.mergedItemIds == listOf(gim.id), it) }
    }
    val s4 = step("POST shopping-items (purchased)") { api.createShoppingItem(hid, CreateShoppingItemRequest("휴지")) }
    if (s4 != null) step("PATCH shopping-items/{id} (purchased)") { api.updateShoppingItem(hid, s4.id, UpdateShoppingItemRequest(isPurchased = true)) }
    step("POST shopping-items/clear-purchased") { api.clearPurchasedShoppingItems(hid) }

    // 6. AI 메뉴 추천 (서버 AI_MENU_MODE=stub 가정)
    step("GET menu-recommendations/status") { api.getAiMenuStatus(hid) }
    step("GET menu-recommendations/usage") { api.getAiMenuUsage(hid) }
    val rec0 = step("POST menu-recommendations (async)") {
        api.createMenuRecommendation(hid, MenuRecommendationRequestDto(servings = 2, maxCookMinutes = 30, stylePreference = "간단한 한식", selectedItemIds = listOfNotNull(gim?.id)))
    }
    var rec = rec0
    var polls = 0
    while (rec != null && rec.status in setOf("PENDING", "RUNNING") && polls < 30) {
        delay(1000)
        polls++
        rec = runCatching { api.getMenuRecommendation(hid, rec!!.id) }.getOrElse { fail("GET menu-recommendations/{id}", it.toString()); null }
    }
    if (rec != null) check("menu recommendation finished (${rec.status})", rec.status == "SUCCEEDED" && rec.menus.isNotEmpty(), rec)
    step("GET menu-recommendations") { api.getMenuRecommendations(hid) }
    val missing = rec?.menus?.flatMap { it.missingIngredients }?.firstOrNull()
    if (rec != null && missing != null) {
        step("POST menu-recommendations/{id}/add-to-shopping") {
            api.addMissingToShopping(hid, rec.id, AddMissingToShoppingRequestDto(listOf(MissingIngredientShoppingEntryDto(missing.name, missing.category))))
        }
    } else {
        println("SKIP add-to-shopping (stub menu has no missing ingredients)")
    }

    // 7. 진단·의견
    step("POST diagnostics/reports") { api.submitDiagnosticReport(CreateDiagnosticReportRequest("0.1.38-ct", "Pixel CT", "15", 1, "contract test", "line1\nline2")) }
    val fb = step("POST feedback") { api.createFeatureRequest(CreateFeatureRequestDto(title = "계약 테스트", content = "본문", appVersion = "0.1.38-ct")) }
    step("GET feedback") { api.getFeatureRequests() }
    if (fb != null) step("DELETE feedback/{id}") { api.deleteFeatureRequest(fb.id).let { check("DELETE feedback 2xx", it.isSuccessful, it.code()) } }

    // 8. 로그아웃 후 refresh 재사용 차단
    val rt = (refreshed ?: loginA).refreshToken
    step("POST auth/logout") { api.logout(RefreshRequest(rt)).let { check("logout 2xx", it.isSuccessful, it.code()) } }
    step("POST auth/refresh after logout → 401") {
        val r = api.refreshTokens(RefreshRequest(rt))
        check("refresh after logout rejected (${r.code()})", r.code() == 401, r.errorBody()?.string())
    }

    report()
}

private fun report() {
    val failed = results.filter { !it.second }
    println("\n${results.size - failed.size}/${results.size} passed")
    if (failed.isNotEmpty()) {
        failed.forEach { println("  FAILED: ${it.first}") }
        exitProcess(1)
    }
}
