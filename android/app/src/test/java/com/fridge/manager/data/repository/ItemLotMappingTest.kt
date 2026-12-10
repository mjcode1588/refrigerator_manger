package com.fridge.manager.data.repository

import com.fridge.manager.core.database.CachedItemLot
import com.fridge.manager.core.database.ItemLotConverters
import com.fridge.manager.core.network.ItemDto
import com.fridge.manager.core.network.ItemLotDto
import com.fridge.manager.domain.item.LotInput
import com.fridge.manager.domain.item.LotUpdateInput
import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 36: ItemResponse → Room 캐시(묶음 JSON) → 화면 모델 변환. */
class ItemLotMappingTest {
    private fun lotDto(id: Long, qty: Double, expiry: String?, opened: String? = null, status: String = "ACTIVE") =
        ItemLotDto(id = id, itemId = 17, quantity = qty, expiryDate = expiry, openedAt = opened, status = status)

    private fun itemDto(lots: List<ItemLotDto>) = ItemDto(
        id = 17, householdId = 1, locationId = 3, locationPath = "냉장고 > 위칸", name = "김",
        category = "ETC", quantity = lots.sumOf { it.quantity }, unit = "봉", expiryDate = "2026-12-13",
        expiryType = "BEST_BEFORE", expiryState = "SOON", status = "ACTIVE",
        updatedAt = "2026-12-10T11:05:00Z", lots = lots, lotCount = lots.size,
    )

    @Test
    fun `캐시 행은 ACTIVE 묶음만 FIFO 순서로 보관`() {
        val entity = itemDto(
            listOf(
                lotDto(1, 1.0, "2026-12-31"),
                lotDto(2, 1.0, "2026-12-20"),
                lotDto(3, 0.5, "2026-12-13", opened = "2026-12-10"),
                lotDto(4, 1.0, "2026-12-01", status = "CONSUMED"),
            ),
        ).toItemEntity()
        assertEquals(listOf(3L, 2L, 1L), entity.lots.map { it.id })
        assertEquals(0.5, entity.lots[0].initialQuantity, 0.0)
    }

    @Test
    fun `TypeConverter 왕복과 손상된 JSON 은 빈 목록`() {
        val converters = ItemLotConverters()
        val lots = listOf(
            CachedItemLot(41, 0.5, 1.0, "2026-12-13", "2026-12-10", null),
            CachedItemLot(40, 2.0, 3.0, null, null, "마트"),
        )
        assertEquals(lots, converters.toLots(converters.fromLots(lots)))
        assertTrue(converters.toLots("not json").isEmpty())
        assertTrue(converters.toLots(null).isEmpty())
        assertTrue(converters.toLots("").isEmpty())
    }

    @Test
    fun `캐시 묶음은 오늘 기준 D-day 로 다시 계산`() {
        val calc = CalculateDDayUseCase()
        val lot = CachedItemLot(41, 0.5, 1.0, null, "2026-12-10", null).toDomain(calc, alertDays = 3)
        assertEquals(ExpiryState.NONE, lot.expiryState)
        assertTrue(lot.isOpened)
    }

    @Test
    fun `도메인 입력을 요청 DTO 로`() {
        val create = LotInput(1.0, "2026-12-31", "마트 행사분").toRequest()
        assertEquals(1.0, create.quantity, 0.0)
        assertEquals("2026-12-31", create.expiryDate)
        assertEquals("마트 행사분", create.memo)
        val update = LotUpdateInput(clearExpiryDate = true, memo = "반 남음").toRequest()
        assertTrue(update.clearExpiryDate)
        assertEquals("반 남음", update.memo)
    }
}
