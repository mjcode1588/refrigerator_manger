package com.fridge.manager.ui.main

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.datastore.AiMenuPreferences
import com.fridge.manager.core.datastore.InMemoryVaultStore
import com.fridge.manager.core.datastore.ItemRegistrationHistory
import com.fridge.manager.core.datastore.NotificationPreferences
import com.fridge.manager.core.datastore.PendingPurchaseVault
import com.fridge.manager.core.datastore.SecretKeyProvider
import com.fridge.manager.core.datastore.SessionEvents
import com.fridge.manager.core.datastore.TokenCipher
import com.fridge.manager.core.datastore.TokenStorage
import com.fridge.manager.core.di.AppModule
import com.fridge.manager.core.diagnostics.DiagnosticLogStore
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.NetworkAvailabilityMonitor
import com.fridge.manager.data.repository.FridgeRepository
import com.fridge.manager.domain.usecase.BuildLocationTreeUseCase
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.io.File
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cache
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * [MainViewModel] 을 실제 [FridgeRepository] + 메모리 Room + MockWebServer 위에 세우는 테스트 도구(테스트 클래스가 아님).
 *
 * 쓰는 법(Robolectric 테스트 안에서):
 * ```
 * val h = MainViewModelHarness()
 * h.seedSession(householdId = 1, userId = 7)      // vm 을 처음 읽기 전에 부르면 `init` 이 로그인된 상태로 돈다
 * h.route("POST", "/households/1/items/5/consume") { h.json(itemJson) }
 * h.onMain { h.vm.consumeItem(5, amount = 1.0) }  // 화면처럼 메인 스레드에서 부른다
 * h.awaitUntil { h.requests("POST", "/households/1/items/5/consume").size == 1 }
 * h.close()
 * ```
 *
 * - 뷰모델은 `Dispatchers.IO`·실제 시계를 직접 쓰므로 가상 시간을 쓰지 않는다. `Dispatchers.Main` 은 전용 스레드 하나로
 *   바꾸고(화면과 같이 한 스레드에서 차례로 실행), 결과는 [awaitUntil] 로 기다린다.
 * - 경로는 `/api/v1` 뒤 부분(쿼리 제외)을 정규식 전체 일치로 본다. 나중에 넣은 경로가 먼저 쓰인다(기본 경로를 덮어씀).
 *   어느 경로에도 맞지 않으면 `404 {}`.
 * - 뷰모델의 `WhileSubscribed` 흐름(`activeItems`·`shoppingItems` 등)은 화면이 모으고 있어야 `.value` 가 채워진다.
 *   [vm] 을 만들 때 화면 대신 모아 둔다. `MainViewModelHarness(collectFlows = false)` 면 모으지 않는다(Phase 236).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelHarness(
    /**
     * Phase 236: `false` 면 뷰모델의 `WhileSubscribed` 흐름을 모으지 않는다(화면이 그 흐름을 보고 있지 않은 상황 —
     * `.value` 가 처음 값(빈 목록·`null`)에 머문다). 동작이 `.value` 에 기대지 않는지 확인할 때 쓴다.
     */
    private val collectFlows: Boolean = true,
) {

    /** 받은 요청 하나(본문은 받은 때 읽어 둔다 — `RecordedRequest.body` 는 한 번 읽으면 비워진다). */
    data class Recorded(
        val method: String,
        /** `/api/v1` 뒤, 쿼리 제외 */
        val path: String,
        val query: Map<String, String?>,
        val headers: Map<String, String>,
        val body: String,
    ) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    private class Route(val method: String, val path: Regex, val handler: (Recorded) -> MockResponse)

    val context: Application = ApplicationProvider.getApplicationContext()
    val server = MockWebServer()

    /** 지금까지 받은 모든 요청(받은 순서). */
    val recorded = CopyOnWriteArrayList<Recorded>()

    /** 경로 표(뒤에 넣은 것이 우선). [route] 로 더한다. */
    private val routes = CopyOnWriteArrayList<Route>()

    /** 기본 `GET /households`·`GET /users/me` 가 돌려주는 가구 번호([seedSession] 이 더한다). */
    val householdIds = CopyOnWriteArrayList<Long>()

    @Volatile
    var userId: Long = 7L

    @Volatile
    private var mainThread: Thread? = null
    private val mainExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "harness-main").apply { isDaemon = true }.also { mainThread = it }
    }
    val mainDispatcher: ExecutorCoroutineDispatcher = mainExecutor.asCoroutineDispatcher()

    val db: AppDatabase
    val tokenStorage: TokenStorage
    val repository: FridgeRepository
    val notificationPreferences: NotificationPreferences
    val aiMenuPreferences: AiMenuPreferences
    val diagnosticLogStore = DiagnosticLogStore()
    val sessionEvents = SessionEvents()
    val savedStateHandle = SavedStateHandle()
    private val mediaCacheDir: File
    val mediaHttpCache: Cache

    private val collectScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var vmCreated = false

    init {
        // 시계를 일부러 앞당기지 않는다: Robolectric 의 `elapsedRealtime` 은 100ms 근처라 "기기를 막 켠" 상황이 되고,
        // 그 상황에서도 먹은 뒤 다시 받는지(Phase 234)를 확인한다
        setOnline(true)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        Dispatchers.setMain(mainDispatcher)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl
                val rec = Recorded(
                    method = request.method.orEmpty(),
                    path = (url?.encodedPath ?: request.path.orEmpty().substringBefore('?')).removePrefix("/api/v1"),
                    query = url?.queryParameterNames?.associateWith { url.queryParameter(it) }.orEmpty(),
                    headers = request.headers.toMultimap().entries.associate { it.key.lowercase() to it.value.last() },
                    body = request.body.readUtf8(),
                )
                recorded += rec
                val route = routes.lastOrNull { it.method == rec.method && it.path.matches(rec.path) }
                return route?.handler?.invoke(rec) ?: MockResponse().setResponseCode(404).setBody("{}")
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        installDefaultRoutes()

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // Robolectric 에는 Android Keystore 가 없어 메모리 AES 키를 쓴다
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        tokenStorage = TokenStorage(
            context,
            TokenCipher(object : SecretKeyProvider {
                override fun getOrCreateKey(): SecretKey = key
                override fun deleteKey() = Unit
            }),
        )
        notificationPreferences = NotificationPreferences(context)
        aiMenuPreferences = AiMenuPreferences(context)
        // DataStore 는 프로세스에 하나라 앞 테스트의 값이 남는다 — 로그인·가구·진행 중 추천 기억을 비우고 시작한다
        runBlocking {
            tokenStorage.clear()
            runCatching { aiMenuPreferences.clearPendingRecommendation() }
        }
        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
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
        )
        mediaCacheDir = File(context.cacheDir, "harness-http-${System.nanoTime()}")
        mediaHttpCache = Cache(mediaCacheDir, 1L shl 20)
    }

    /** 처음 읽을 때 만든다(그때 `init` 의 서버 확인 등이 돈다). 로그인된 상태로 시작하려면 먼저 [seedSession]. */
    val vm: MainViewModel by lazy {
        // 메인 스레드에서 만든다(이미 [onMain] 안이면 그대로 — 자기 스레드를 기다리면 멈춘다)
        val create = {
            MainViewModel(
                appContext = context,
                repository = repository,
                tokenStorage = tokenStorage,
                notificationPreferences = notificationPreferences,
                diagnosticLogStore = diagnosticLogStore,
                aiMenuPreferences = aiMenuPreferences,
                networkAvailabilityMonitor = NetworkAvailabilityMonitor(context),
                sessionEvents = sessionEvents,
                mediaHttpCache = mediaHttpCache,
                savedStateHandle = savedStateHandle,
                registrationHistory = ItemRegistrationHistory(context),
            )
        }
        val created = if (Thread.currentThread() === mainThread) create() else runBlocking(mainDispatcher) { create() }
        vmCreated = true
        // 화면 대신 `WhileSubscribed` 흐름을 모아 둔다(뷰모델이 `.value` 로 읽는 것들)
        listOf(
            created.isLoggedIn,
            created.currentHouseholdId,
            created.nickname,
            created.notificationSettings,
            created.activeItems,
            created.shoppingItems,
            created.categories,
            created.flatLocations,
            created.locationTree,
        ).forEach { flow -> if (collectFlows) collectScope.launch { flow.collect { } } }
        created
    }

    // ---- 세션 ----

    /** 토큰과 현재 가구를 저장해 뷰모델이 로그인된 것으로 보게 한다. 기본 가구 목록에도 넣는다. */
    fun seedSession(householdId: Long, userId: Long = this.userId) {
        this.userId = userId
        if (householdId !in householdIds) householdIds += householdId
        runBlocking {
            tokenStorage.saveTokens("harness-access", "harness-refresh", "tester")
            tokenStorage.saveCurrentHouseholdId(householdId)
        }
    }

    /** 사용자가 속한 가구를 하나 더 둔다(가구 전환 테스트). */
    fun addHousehold(householdId: Long) {
        if (householdId !in householdIds) householdIds += householdId
    }

    /** 기기 연결 상태(뷰모델 `isOnline`). [vm] 을 만들기 전에 정해야 처음 값으로 쓰인다. */
    fun setOnline(online: Boolean) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    // ---- 경로 ----

    /** [method] + [path](정규식, `/api/v1` 뒤 전체 일치)에 답을 정한다. 나중에 넣은 것이 먼저 쓰인다. */
    fun route(method: String, path: String, handler: (Recorded) -> MockResponse) {
        routes += Route(method, Regex(path), handler)
    }

    fun json(body: String, code: Int = 200): MockResponse = MockResponse().setResponseCode(code)
        .setHeader("Content-Type", "application/json").setBody(body)

    /** 서버 오류 본문(`{"error":{"code":…,"message":…}}`). */
    fun error(code: Int, errorCode: String, message: String = ""): MockResponse =
        json("""{"error":{"code":"$errorCode","message":"$message"}}""", code)

    /** 받은 요청 중 [method] + [path](정규식 전체 일치)에 맞는 것. */
    fun requests(method: String, path: String): List<Recorded> {
        val regex = Regex(path)
        return recorded.filter { it.method == method && regex.matches(it.path) }
    }

    private fun installDefaultRoutes() {
        route("GET", "/health") { json("""{"status":"healthy"}""") }
        route("GET", "/users/me") {
            val hh = householdIds.joinToString(",") { """{"id":$it,"name":"우리집$it","role":"OWNER"}""" }
            json("""{"id":$userId,"nickname":"tester","households":[$hh]}""")
        }
        route("GET", "/households") {
            json(
                householdIds.joinToString(",", "[", "]") {
                    """{"id":$it,"name":"우리집$it","role":"OWNER","created_at":"2026-12-01T00:00:00Z"}"""
                },
            )
        }
        route("GET", "/households/\\d+/members") {
            json("""[{"user_id":$userId,"nickname":"tester","role":"OWNER","joined_at":"2026-12-01T00:00:00Z"}]""")
        }
        route("GET", "/households/\\d+/locations") { json("[]") }
        route("GET", "/households/\\d+/categories") { json("[]") }
        route("GET", "/households/\\d+/items") { json("[]") }
        route("GET", "/households/\\d+/shopping-items") { json("[]") }
        route("GET", "/households/\\d+/activities") { json("""{"items":[],"next_cursor":null}""") }
        route("GET", "/households/\\d+/menu-recommendations") { json("[]") }
        route("POST", "/auth/logout") { json("{}") }
    }

    // ---- 실행·기다리기 ----

    /** 화면처럼 메인 스레드에서 실행한다(뷰모델 함수는 여기서 부른다). 한 블록 안의 호출은 사이에 다른 코루틴이 끼지 않는다. */
    fun <T> onMain(block: () -> T): T =
        if (Thread.currentThread() === mainThread) block() else runBlocking { withContext(mainDispatcher) { block() } }

    /** [condition] 이 참이 될 때까지 기다린다. [timeoutMs] 안에 안 되면 실패([what] 과 받은 요청 목록을 남긴다). */
    fun awaitUntil(timeoutMs: Long = 10_000L, what: String = "condition", condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            if (condition()) return
            if (System.nanoTime() > deadline) {
                throw AssertionError(
                    "Timed out after ${timeoutMs}ms waiting for $what. message=${if (vmCreated) vm.message.value else null} " +
                        "requests=${recorded.map { "${it.method} ${it.path}${if (it.query.isEmpty()) "" else it.query.toString()}" }}",
                )
            }
            Thread.sleep(10)
        }
    }

    /** 뷰모델 범위를 끝내고 서버·DB·메인 스레드를 정리한다. */
    fun close() {
        runCatching {
            runBlocking {
                collectScope.coroutineContext.job.cancelAndJoin()
                if (vmCreated) {
                    val job = vm.viewModelScope.coroutineContext.job
                    vm.viewModelScope.cancel()
                    withTimeoutOrNull(5_000L) { job.join() }
                }
            }
        }
        runCatching { server.shutdown() }
        Dispatchers.resetMain()
        mainDispatcher.close()
        runCatching { db.close() }
        runCatching { mediaHttpCache.close() }
        runCatching { mediaCacheDir.deleteRecursively() }
    }
}
