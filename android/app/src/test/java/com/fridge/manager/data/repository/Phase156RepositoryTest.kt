package com.fridge.manager.data.repository

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.datastore.InMemoryVaultStore
import com.fridge.manager.core.datastore.PendingPurchaseVault
import com.fridge.manager.core.datastore.SecretKeyProvider
import com.fridge.manager.core.datastore.TokenCipher
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.TokenRefresher
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import com.fridge.manager.ui.main.HouseholdMember
import com.fridge.manager.ui.main.MemberActionMessages
import com.fridge.manager.ui.main.PasswordChangeRules
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Phase 156 — 구성원 관리(목록·내보내기·나가기·방장 넘기기) 요청과 비밀번호 바꾸기 뒤 새 토큰 저장.
 * 실제 `FridgeRepository` + 메모리 Room + MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase156RepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var tokenStorage: TokenStorage
    private lateinit var repository: FridgeRepository

    private val routes = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val requests = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.path!!.substringAfter("/api/v1").substringBefore('?')}"
                requests.add("$key ${request.body.readUtf8()}".trim())
                return routes[key]?.invoke(request) ?: MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        // 시간 초과 뒤 OkHttp가 localhost의 다른 주소(::1)로 재시도하면 CI에서 연결이 거절되므로 127.0.0.1에만 묶는다
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        tokenStorage = TokenStorage(
            context,
            TokenCipher(object : SecretKeyProvider {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() = Unit
            }),
        )
        val client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val api = Retrofit.Builder()
            .baseUrl("http://127.0.0.1:${server.port}/api/v1/")
            .client(client)
            .addConverterFactory(AppModule.provideJson().asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
        repository = FridgeRepository(
            apiService = api,
            locationDao = db.locationDao(),
            itemDao = db.itemDao(),
            shoppingItemDao = db.shoppingItemDao(),
            categoryDao = db.categoryDao(),
            appDatabase = db,
            tokenStorage = tokenStorage,
            pendingPurchaseVault = PendingPurchaseVault(InMemoryVaultStore()),
            buildLocationTreeUseCase = BuildLocationTreeUseCase(),
            calculateDDayUseCase = CalculateDDayUseCase(),
            tokenRefresher = TokenRefresher(tokenStorage, Provider { api }),
        )
        runBlocking { tokenStorage.clear() }
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code)
        .setHeader("Content-Type", "application/json").setBody(body)

    private val membersJson = """[
        {"user_id":1,"nickname":"민수","email":null,"role":"OWNER","joined_at":"2026-12-01T00:00:00Z"},
        {"user_id":2,"nickname":"엄마","email":null,"role":"MEMBER","joined_at":"2026-12-02T00:00:00Z"}
    ]"""

    @Test
    fun loadsMembersWithMyUserId(): Unit = runBlocking {
        routes["GET /households/7/members"] = { json(200, membersJson) }
        routes["GET /users/me"] = { json(200, """{"id":1,"nickname":"민수","email":null,"households":[]}""") }
        val (list, me) = repository.getMembersWithMe(7L)
        assertEquals(1L, me)
        assertEquals(
            listOf(HouseholdMember(1L, "민수", "OWNER"), HouseholdMember(2L, "엄마", "MEMBER")),
            list,
        )
    }

    @Test
    fun transferOwnerSendsOwnerRoleAndReturnsNewList(): Unit = runBlocking {
        routes["PATCH /households/7/members/2"] = {
            json(
                200,
                """[
                {"user_id":1,"nickname":"민수","role":"MEMBER","joined_at":"2026-12-01T00:00:00Z"},
                {"user_id":2,"nickname":"엄마","role":"OWNER","joined_at":"2026-12-02T00:00:00Z"}
            ]""",
            )
        }
        val list = repository.transferOwner(7L, 2L)
        assertEquals("OWNER", list.first { it.userId == 2L }.role)
        assertEquals("MEMBER", list.first { it.userId == 1L }.role)
        val sent = requests.single { it.startsWith("PATCH") }
        assertTrue(sent, sent.contains(""""role":"OWNER""""))
    }

    @Test
    fun removeMemberSendsDeleteAndSurfacesLastOwnerError(): Unit = runBlocking {
        routes["DELETE /households/7/members/2"] = { json(200, """{"status":"ok"}""") }
        repository.removeMember(7L, 2L)
        assertTrue(requests.any { it.startsWith("DELETE /households/7/members/2") })

        routes["DELETE /households/7/members/1"] = {
            json(400, """{"error":{"code":"LAST_OWNER_CANNOT_LEAVE","message":"다른 방장이 없으면 가구를 떠날 수 없습니다."}}""")
        }
        try {
            repository.removeMember(7L, 1L)
            fail("expected HttpException")
        } catch (err: HttpException) {
            val body = repository.extractErrorBody(err)
            assertEquals(
                MemberActionMessages.LAST_OWNER_CANNOT_LEAVE,
                MemberActionMessages.forError(body?.code, err.code()),
            )
        }
    }

    @Test
    fun changePasswordStoresReturnedTokens(): Unit = runBlocking {
        tokenStorage.saveTokens("OLD_A", "OLD_R", "민수")
        routes["POST /users/me/password"] = {
            json(
                200,
                """{"access_token":"NEW_A","refresh_token":"NEW_R","token_type":"bearer","expires_in":1800,
                   "user":{"id":1,"nickname":"민수","email":null}}""",
            )
        }
        repository.changePassword("OldPassword1", "NewPassword2")
        assertEquals("NEW_A", tokenStorage.getAccessToken())
        assertEquals("NEW_R", tokenStorage.getRefreshToken())
        val sent = requests.single { it.startsWith("POST /users/me/password") }
        assertTrue(sent, sent.contains(""""current_password":"OldPassword1""""))
        assertTrue(sent, sent.contains(""""new_password":"NewPassword2""""))
    }

    @Test
    fun wrongCurrentPasswordKeepsTokensAndMapsMessage(): Unit = runBlocking {
        tokenStorage.saveTokens("OLD_A", "OLD_R", "민수")
        routes["POST /users/me/password"] = {
            json(400, """{"error":{"code":"INVALID_CURRENT_PASSWORD","message":"지금 비밀번호가 맞지 않습니다."}}""")
        }
        try {
            repository.changePassword("Wrong", "NewPassword2")
            fail("expected HttpException")
        } catch (err: HttpException) {
            val body = repository.extractErrorBody(err)
            assertEquals("지금 비밀번호가 맞지 않아요", PasswordChangeRules.forError(body?.code, body?.message))
        }
        assertEquals("OLD_A", tokenStorage.getAccessToken())
        assertEquals("OLD_R", tokenStorage.getRefreshToken())
    }
}
