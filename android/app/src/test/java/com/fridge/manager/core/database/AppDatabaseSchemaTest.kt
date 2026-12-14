package com.fridge.manager.core.database

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.fridge.manager.core.di.AppModule.applyMigrationPolicy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 55 — Room 스키마 보존 검증.
 *
 * 저장소에 보관한 `android/app/schemas/.../6.json` 으로 v6 DB 를 만들고, 앱과 같은 빌더 설정
 * ([applyMigrationPolicy])으로 열었을 때 보내지 못한 장보기 체크가 그대로 남는지 확인한다.
 * 엔티티를 바꾸고 버전·스키마 JSON 을 그대로 두면 Room 이 식별 해시 불일치로 열기를 거부해 이 테스트가 실패한다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppDatabaseSchemaTest {

    private val dbName = "phase55-schema-test.db"
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
    )

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun openWithAppConfig(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .applyMigrationPolicy()
            .allowMainThreadQueries()
            .build()

    /** 보관한 v6 스키마로 만든 DB 를 앱 설정으로 열면 대기 체크가 유지된다 */
    @Test
    fun v6SchemaOpensWithAppConfigAndKeepsPendingPurchases(): Unit = runBlocking {
        helper.createDatabase(dbName, 6).apply {
            execSQL(
                """
                INSERT INTO shopping_items (id, householdId, name, category, quantity, unit, memo,
                    isPurchased, purchasedBy, purchasedByNickname, purchasedAt, createdBy, createdAt, updatedAt,
                    pendingPurchased)
                VALUES (5, 1, '우유', 'DAIRY', 1.0, '개', NULL, 1, NULL, NULL, '2026-12-14T01:00:00Z', 1,
                    '2026-12-14T00:00:00Z', '2026-12-14T00:00:00Z', 1)
                """.trimIndent(),
            )
            close()
        }

        val db = openWithAppConfig()
        try {
            val pending = db.shoppingItemDao().getAllPendingPurchases()
            assertEquals(listOf(5L), pending.map { it.id })
            assertEquals(true, pending.single().pendingPurchased)
        } finally {
            db.close()
        }
    }

    /** 스키마 기록이 없는 v5 캐시는 지우고 v6 으로 다시 만든다 (fallbackToDestructiveMigrationFrom) */
    @Test
    fun v5CacheIsRecreatedDestructively(): Unit = runBlocking {
        val file = context.getDatabasePath(dbName).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { raw ->
            raw.execSQL("CREATE TABLE shopping_items (id INTEGER PRIMARY KEY NOT NULL, name TEXT NOT NULL)")
            raw.execSQL("INSERT INTO shopping_items (id, name) VALUES (1, '옛 캐시')")
            raw.version = 5
        }

        val db = openWithAppConfig()
        try {
            assertTrue(db.shoppingItemDao().getAllPendingPurchases().isEmpty())
            assertEquals(6, db.openHelper.readableDatabase.version)
        } finally {
            db.close()
        }
    }
}
