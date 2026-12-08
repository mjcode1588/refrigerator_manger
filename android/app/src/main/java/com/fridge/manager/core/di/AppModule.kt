package com.fridge.manager.core.di

import android.content.Context
import androidx.room.Room
import com.fridge.manager.BuildConfig
import com.fridge.manager.core.database.AppDatabase
import com.fridge.manager.core.database.CategoryDao
import com.fridge.manager.core.database.ItemDao
import com.fridge.manager.core.database.LocationDao
import com.fridge.manager.core.database.ShoppingItemDao
import com.fridge.manager.core.network.ApiService
import com.fridge.manager.core.network.AuthInterceptor
import com.fridge.manager.core.network.DiagnosticInterceptor
import com.fridge.manager.core.network.ResilientDns
import com.fridge.manager.core.network.TokenAuthenticator
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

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
            .addInterceptor(authInterceptor)
            .addInterceptor(diagnosticInterceptor)
            .authenticator(tokenAuthenticator)
            .addInterceptor(logging)
            .build()
    }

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
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
    }

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(context, AppDatabase::class.java, "fridge_manager.db")
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideLocationDao(db: AppDatabase): LocationDao = db.locationDao()

    @Provides
    fun provideItemDao(db: AppDatabase): ItemDao = db.itemDao()

    @Provides
    fun provideShoppingItemDao(db: AppDatabase): ShoppingItemDao = db.shoppingItemDao()

    @Provides
    fun provideCategoryDao(db: AppDatabase): CategoryDao = db.categoryDao()
}
