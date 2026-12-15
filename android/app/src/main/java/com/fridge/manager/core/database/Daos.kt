package com.fridge.manager.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationDao {
    @Query("SELECT * FROM storage_locations WHERE householdId = :householdId ORDER BY sortOrder, id")
    fun observeByHousehold(householdId: Long): Flow<List<LocationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(locations: List<LocationEntity>)

    @Query("DELETE FROM storage_locations WHERE householdId = :householdId")
    suspend fun deleteByHousehold(householdId: Long)

    @Transaction
    suspend fun replaceHouseholdLocations(householdId: Long, locations: List<LocationEntity>) {
        deleteByHousehold(householdId)
        insertAll(locations)
    }
}

@Dao
interface ItemDao {
    @Query(
        "SELECT * FROM items WHERE householdId = :householdId AND status = :status " +
            "ORDER BY CASE WHEN expiryDate IS NULL THEN 1 ELSE 0 END, expiryDate ASC, id ASC"
    )
    fun observeItems(householdId: Long, status: String = "ACTIVE"): Flow<List<ItemEntity>>

    @Query(
        "SELECT * FROM items WHERE householdId = :householdId AND status = 'ACTIVE' " +
            "AND expiryDate IS NOT NULL AND expiryDate <= :cutoffDateIso " +
            "ORDER BY expiryDate ASC, id ASC"
    )
    suspend fun getExpiringItems(householdId: Long, cutoffDateIso: String): List<ItemEntity>

    /** Phase 79: 수량 −/+ 가 실행 시점의 최신 수량으로 계산하도록 품목 1개를 읽는다. */
    @Query("SELECT * FROM items WHERE householdId = :householdId AND id = :itemId LIMIT 1")
    suspend fun getItem(householdId: Long, itemId: Long): ItemEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<ItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: ItemEntity)

    /** Phase 84: 내보내진 가구의 저장된 품목을 지운다. */
    @Query("DELETE FROM items WHERE householdId = :householdId")
    suspend fun deleteByHousehold(householdId: Long)

    /** Phase 102: 소비·폐기로 끝난 품목은 기기 품목 표에 남기지 않는다. */
    @Query("DELETE FROM items WHERE householdId = :householdId AND id = :itemId")
    suspend fun deleteItem(householdId: Long, itemId: Long)

    @Query("DELETE FROM items WHERE householdId = :householdId AND status = :status")
    suspend fun deleteByHouseholdAndStatus(householdId: Long, status: String)

    @Transaction
    suspend fun replaceHouseholdItems(
        householdId: Long,
        status: String,
        items: List<ItemEntity>,
    ) {
        deleteByHouseholdAndStatus(householdId, status)
        insertAll(items)
    }
}

@Dao
interface ShoppingItemDao {
    @Query(
        "SELECT * FROM shopping_items WHERE householdId = :householdId " +
            "ORDER BY isPurchased ASC, CASE WHEN isPurchased = 1 THEN purchasedAt ELSE createdAt END DESC, id DESC"
    )
    fun observeByHousehold(householdId: Long): Flow<List<ShoppingItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<ShoppingItemEntity>)

    @Query("DELETE FROM shopping_items WHERE householdId = :householdId")
    suspend fun deleteByHousehold(householdId: Long)

    @Query("SELECT * FROM shopping_items WHERE id = :id")
    suspend fun getById(id: Long): ShoppingItemEntity?

    @Query("SELECT * FROM shopping_items WHERE householdId = :householdId AND pendingPurchased IS NOT NULL ORDER BY id ASC")
    suspend fun getPendingPurchases(householdId: Long): List<ShoppingItemEntity>

    /** Phase 55: 모든 가구의 보내지 못한 구매 체크 (로그아웃 전 전송·남은 건수 확인) */
    @Query("SELECT * FROM shopping_items WHERE pendingPurchased IS NOT NULL ORDER BY householdId ASC, id ASC")
    suspend fun getAllPendingPurchases(): List<ShoppingItemEntity>

    /** Phase 46: 구매 체크를 기기에 먼저 반영한다. [pending] 이 null 이 아니면 서버 반영 대기 상태. */
    @Query(
        "UPDATE shopping_items SET isPurchased = :isPurchased, purchasedAt = :purchasedAt, " +
            "pendingPurchased = :pending WHERE id = :id"
    )
    suspend fun setPurchasedLocally(id: Long, isPurchased: Boolean, purchasedAt: String?, pending: Boolean?)

    /** 보낸 값과 대기 값이 같을 때만 지운다 (보내는 사이 다시 바꾼 체크는 남긴다). */
    @Query("UPDATE shopping_items SET pendingPurchased = NULL WHERE id = :id AND pendingPurchased = :sent")
    suspend fun clearPendingPurchase(id: Long, sent: Boolean)

    @Query("DELETE FROM shopping_items WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 서버 목록으로 교체하되, 아직 보내지 못한 구매 체크는 그대로 둔다 (Phase 46). */
    @Transaction
    suspend fun replaceHouseholdShoppingItems(
        householdId: Long,
        items: List<ShoppingItemEntity>,
    ) {
        val pending = getPendingPurchases(householdId)
        deleteByHousehold(householdId)
        insertAll(items)
        val ids = items.mapTo(HashSet()) { it.id }
        pending.filter { it.id in ids }.forEach {
            val desired = it.pendingPurchased ?: return@forEach
            setPurchasedLocally(it.id, desired, it.purchasedAt, desired)
        }
    }
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM household_categories WHERE householdId = :householdId ORDER BY sortOrder ASC, id ASC")
    fun observeByHousehold(householdId: Long): Flow<List<CategoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(categories: List<CategoryEntity>)

    @Query("DELETE FROM household_categories WHERE householdId = :householdId")
    suspend fun deleteByHousehold(householdId: Long)

    @Transaction
    suspend fun replaceHouseholdCategories(
        householdId: Long,
        categories: List<CategoryEntity>,
    ) {
        deleteByHousehold(householdId)
        insertAll(categories)
    }
}
