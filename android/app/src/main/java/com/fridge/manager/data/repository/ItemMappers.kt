package com.fridge.manager.data.repository

import com.fridge.manager.core.database.CachedItemLot
import com.fridge.manager.core.database.ItemEntity
import com.fridge.manager.core.network.CreateItemLotRequest
import com.fridge.manager.core.network.ItemDto
import com.fridge.manager.core.network.ItemLotDto
import com.fridge.manager.core.network.OpenItemLotRequest
import com.fridge.manager.core.network.UpdateItemLotRequest
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.LotUpdateInput
import com.fridge.manager.domain.item.OpenLotInput
import com.fridge.manager.domain.model.ItemLot
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.time.LocalDate

/** `ItemResponse` → Room 캐시 행. 리포지토리와 알림 워커가 같이 쓴다. */
internal fun ItemDto.toItemEntity() = ItemEntity(
    id = id,
    householdId = householdId,
    locationId = locationId,
    locationPath = locationPath,
    name = name,
    category = category,
    quantity = quantity,
    initialQuantity = initialQuantity ?: quantity,
    unit = unit,
    expiryDate = expiryDate,
    expiryType = expiryType,
    status = status,
    memo = memo,
    detailImageKey = detailImageKey,
    thumbImageKey = thumbImageKey,
    detailImageUrl = detailImageUrl,
    thumbImageUrl = thumbImageUrl,
    updatedAt = updatedAt,
    lots = lots.filter { it.status == "ACTIVE" }
        .map { it.toCachedLot() }
        .sortedWith(cachedLotFifo),
)

internal fun ItemLotDto.toCachedLot() = CachedItemLot(
    id = id,
    quantity = quantity,
    initialQuantity = initialQuantity ?: quantity,
    expiryDate = expiryDate,
    openedAt = openedAt,
    memo = memo,
    status = status,
)

/** 캐시 묶음 → 화면 모델. D-day·상태는 품목과 같은 규칙으로 오늘 기준 재계산. */
internal fun CachedItemLot.toDomain(
    calculateDDay: CalculateDDayUseCase,
    alertDays: Int,
    today: LocalDate = LocalDate.now(CalculateDDayUseCase.KST_ZONE),
): ItemLot {
    val (dDay, state) = calculateDDay(expiryDate, alertDays, today)
    return ItemLot(
        id = id,
        quantity = quantity,
        initialQuantity = initialQuantity,
        expiryDate = expiryDate,
        dDay = dDay,
        expiryState = state,
        openedAt = openedAt,
        memo = memo,
    )
}

internal val cachedLotFifo: Comparator<CachedItemLot> =
    ItemLots.fifoComparator({ it.openedAt != null }, { it.expiryDate }, { it.id })

internal fun LotInput.toRequest() = CreateItemLotRequest(
    quantity = quantity,
    expiryDate = expiryDate,
    memo = memo,
)

internal fun OpenLotInput.toRequest() = OpenItemLotRequest(
    quantity = quantity,
    expiryDate = expiryDate,
)

internal fun LotUpdateInput.toRequest() = UpdateItemLotRequest(
    quantity = quantity,
    expiryDate = expiryDate,
    clearExpiryDate = clearExpiryDate,
    openedAt = openedAt,
    clearOpenedAt = clearOpenedAt,
    memo = memo,
    clearMemo = clearMemo,
)
