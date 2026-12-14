package com.fridge.manager.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "storage_locations")
data class LocationEntity(
    @PrimaryKey val id: Long,
    val householdId: Long,
    val parentId: Long?,
    val name: String,
    val storageType: String,
    val icon: String?,
    val sortOrder: Int,
    val depth: Int,
    val fullPath: String,
)

@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey val id: Long,
    val householdId: Long,
    val locationId: Long,
    val locationPath: String,
    val name: String,
    val category: String,
    val quantity: Double,
    val initialQuantity: Double,
    val unit: String,
    val expiryDate: String?,
    val expiryType: String,
    val status: String,
    val memo: String?,
    val detailImageKey: String? = null,
    val thumbImageKey: String? = null,
    val detailImageUrl: String? = null,
    val thumbImageUrl: String? = null,
    val updatedAt: String,
    // Phase 36: ACTIVE 묶음 목록(FIFO 순서, JSON 으로 저장 — ItemLotConverters)
    val lots: List<CachedItemLot> = emptyList(),
)

@Entity(tableName = "shopping_items")
data class ShoppingItemEntity(
    @PrimaryKey val id: Long,
    val householdId: Long,
    val name: String,
    val category: String,
    val quantity: Double,
    val unit: String,
    val memo: String?,
    val isPurchased: Boolean,
    val purchasedBy: Long?,
    val purchasedByNickname: String?,
    val purchasedAt: String?,
    val createdBy: Long,
    val createdAt: String,
    val updatedAt: String,
    /** Phase 46: 오프라인에서 바꾼 구매 체크 중 아직 서버에 보내지 못한 값. null 이면 대기 없음. */
    val pendingPurchased: Boolean? = null,
)

@Entity(tableName = "household_categories")
data class CategoryEntity(
    @PrimaryKey val id: Long,
    val householdId: Long,
    val code: String,
    val name: String,
    val icon: String?,
    val colorHex: String?,
    val sortOrder: Int,
    val isDefault: Boolean,
)
