package com.fridge.manager.core.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.fridge.manager.BuildConfig
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.database.CategoryDao
import com.fridge.manager.core.database.ItemDao
import com.fridge.manager.core.database.LocationDao
import com.fridge.manager.core.database.ShoppingItemDao
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.AuthInterceptor
import com.fridge.manager.core.network.DiagnosticInterceptor
import com.fridge.manager.core.network.PerCallTimeout
import com.fridge.manager.core.network.ResilientDns
import com.fridge.manager.core.network.TokenAuthenticator
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import com.fridge.manager.core.datastore.SharedPreferencesVaultStore
import com.fridge.manager.core.datastore.VaultStore
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    private const val MEDIA_HTTP_CACHE_BYTES = 50L shl 20 // 50MB
    private const val MEDIA_MAX_REQUESTS_PER_HOST = 6 // Phase 123: 사진 전용 디스패처

    /** Phase 64: 세션 만료 시 보내지 못한 장보기 체크 보관함의 저장소 */
    @Provides
    @Singleton
    fun provideVaultStore(impl: SharedPreferencesVaultStore): VaultStore = impl

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        authInterceptor: AuthInterceptor,
        diagnosticInterceptor: DiagnosticInterceptor,
        resilientDns: ResilientDns,
        tokenAuthenticator: TokenAuthenticator,
    ): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            redactHeader("Authorization")
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
        }
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .dns(resilientDns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            // Phase 138: 호출 전체 시간 제한(연결·쓰기·읽기 시간 초과가 단계마다 다시 시작돼 사진 등록이 몇 분 걸리지 않게)
            .callTimeout(MAIN_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(authInterceptor)
            .addInterceptor(diagnosticInterceptor)
            .authenticator(tokenAuthenticator)
            .addInterceptor(logging)
            .build()
    }

    /**
     * Phase 120: 사진 디스크 캐시(50MB, `cacheDir/http`). OkHttp 캐시는 기기 전용(private) 캐시라
     * 인증된 `/media` GET 응답의 `Cache-Control: private, max-age=3600` 을 그대로 지킨다.
     * 로그아웃 때 [com.fridge.manager.ui.main.MainViewModel] 이 비운다.
     */
    @Provides
    @Singleton
    fun provideMediaHttpCache(@ApplicationContext context: Context): Cache =
        Cache(File(context.cacheDir, "http"), MEDIA_HTTP_CACHE_BYTES)

    /**
     * Phase 120: 사진 전용 OkHttpClient. 메인 클라이언트에서 파생해 연결 풀·Dispatcher·인증·DNS 를 그대로 공유하고
     * HTTP 디스크 캐시만 더한다. 메인 클라이언트에 캐시를 달면 캐시 헤더가 없는 모든 JSON 응답까지 디스크에 쓰이므로 분리했다.
     */
    @Provides
    @Singleton
    @Named("media")
    fun provideMediaOkHttpClient(okHttpClient: OkHttpClient, cache: Cache): OkHttpClient =
        okHttpClient.newBuilder()
            .cache(cache)
            // Phase 138: 사진 내려받기는 메인 클라이언트의 호출 전체 시간 제한을 물려받지 않는다(큰 사진·느린 망)
            .callTimeout(0, TimeUnit.SECONDS)
            // Phase 123: 사진 내려받기가 API 요청의 호스트당 동시 슬롯을 차지하지 않도록 전용 디스패처
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = MEDIA_MAX_REQUESTS_PER_HOST })
            .build()

    /**
     * TokenAuthenticator 전용 OkHttpClient.
     * 메인 OkHttpClient의 Dispatcher와 완전히 분리해 다수의 병렬 API 요청이 동시에 401을 받아
     * 호스트 동시 요청 슬롯을 점유하더라도 /auth/refresh가 데드락에 빠지지 않도록 보장한다.
     */
    @Provides
    @Singleton
    @Named("authRefresh")
    fun provideAuthRefreshOkHttpClient(
        diagnosticInterceptor: DiagnosticInterceptor,
        resilientDns: ResilientDns,
    ): OkHttpClient {
        val logging = HttpLoggingInterceptor().apply {
            redactHeader("Authorization")
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
        }
        return OkHttpClient.Builder()
            .dispatcher(Dispatcher())
            .dns(resilientDns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .addInterceptor(diagnosticInterceptor)
            .addInterceptor(logging)
            .build()
    }

    /**
     * InAppApkUpdater 전용 OkHttpClient.
     * AuthInterceptor 및 HTTP 리다이렉트를 차단해 임의 호스트로의 JWT 유출·우회 다운로드를 방지한다.
     */
    @Provides
    @Singleton
    @Named("apkDownload")
    fun provideApkDownloadOkHttpClient(
        resilientDns: ResilientDns,
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .dispatcher(Dispatcher())
            .dns(resilientDns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    @Provides
    @Singleton
    @Named("authRefresh")
    fun provideAuthRefreshApiService(
        @Named("authRefresh") okHttpClient: OkHttpClient,
        json: Json,
    ): ApiService {
        return Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideApiService(okHttpClient: OkHttpClient, json: Json): ApiService {
        return Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            // Phase 139: `@Tag CallTimeoutTag` 가 붙은 요청(사진 올리기)만 호출 전체 시간 제한을 늘린다
            .callFactory(PerCallTimeout.callFactory(okHttpClient))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(context, AppDatabase::class.java, DATABASE_NAME)
            .applyMigrationPolicy()
            .build()
    }

    const val DATABASE_NAME = "fridge_manager.db"

    /** Phase 138: 메인 API 클라이언트의 호출 전체 시간 제한(초). */
    const val MAIN_CALL_TIMEOUT_SECONDS = 45L

    /**
     * Phase 55: 스키마 기록이 없는 v1–v5 에서 올라올 때만 캐시를 지우고 다시 만든다.
     * v6 부터는 서버에 아직 보내지 못한 장보기 체크(`shopping_items.pendingPurchased`)가 들어 있으므로,
     * 다음 버전(v7+)으로 올릴 때 `Migration` 을 추가하지 않으면 경고 없이 지우지 않고 열기에서 실패한다
     * (`MigrationTestHelper` 테스트와 실행 중 `IllegalStateException` 으로 드러남).
     * 테스트도 같은 설정을 쓰도록 빌더 확장으로 분리했다.
     */
    fun <T : RoomDatabase> RoomDatabase.Builder<T>.applyMigrationPolicy(): RoomDatabase.Builder<T> =
        fallbackToDestructiveMigrationFrom(1, 2, 3, 4, 5)

    @Provides
    fun provideLocationDao(db: AppDatabase): LocationDao = db.locationDao()

    @Provides
    fun provideItemDao(db: AppDatabase): ItemDao = db.itemDao()

    @Provides
    fun provideShoppingItemDao(db: AppDatabase): ShoppingItemDao = db.shoppingItemDao()

    @Provides
    fun provideCategoryDao(db: AppDatabase): CategoryDao = db.categoryDao()
}
