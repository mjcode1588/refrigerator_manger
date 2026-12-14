package com.fridge.manager.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        LocationEntity::class,
        ItemEntity::class,
        ShoppingItemEntity::class,
        CategoryEntity::class,
    ],
    // Phase 36: 품목 묶음 JSON 컬럼 추가 (캐시이므로 파괴적 마이그레이션)
    // Phase 46: 장보기 구매 체크 대기 컬럼 추가
    // Phase 55: 스키마를 android/app/schemas/ 에 내보내 보관한다. v7 부터는 실제 Migration 을 작성해야 한다.
    version = 6,
    exportSchema = true,
)
@TypeConverters(ItemLotConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun locationDao(): LocationDao
    abstract fun itemDao(): ItemDao
    abstract fun shoppingItemDao(): ShoppingItemDao
    abstract fun categoryDao(): CategoryDao
}
