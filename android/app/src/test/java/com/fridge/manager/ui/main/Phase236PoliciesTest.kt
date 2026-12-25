package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ShoppingItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase236PoliciesTest {

    private fun shopping(id: Long, name: String, purchased: Boolean = false) = ShoppingItem(
        id = id, householdId = 1, name = name, category = "DAIRY", quantity = 1.0, unit = "개", memo = null,
        isPurchased = purchased, purchasedBy = null, purchasedByNickname = null, purchasedAt = null,
        createdBy = 7, createdAt = "2026-12-18T00:00:00Z", updatedAt = "2026-12-18T00:00:00Z",
    )

    // ---- 장보기 중복 확인 ----

    @Test
    fun duplicateCheck_findsUnpurchasedItemIgnoringCaseAndSpaces() {
        val items = listOf(shopping(1, " 우유 "), shopping(2, "Milk"))
        assertTrue(ShoppingDuplicateCheck.exists(items, "우유"))
        assertTrue(ShoppingDuplicateCheck.exists(items, "  우유"))
        assertTrue(ShoppingDuplicateCheck.exists(items, "milk "))
    }

    @Test
    fun duplicateCheck_ignoresPurchasedItemsAndOtherNames() {
        val items = listOf(shopping(1, "우유", purchased = true), shopping(2, "두부"))
        assertFalse("이미 산 항목은 다시 담을 수 있다", ShoppingDuplicateCheck.exists(items, "우유"))
        assertFalse(ShoppingDuplicateCheck.exists(items, "우유 1L"))
        assertFalse(ShoppingDuplicateCheck.exists(emptyList(), "우유"))
    }

    // ---- 진행 중에 또 누름 안내 ----

    @Test
    fun busyTapNotice_notifiesOncePerInFlightAction() {
        val notice = BusyTapNotice()
        assertTrue(notice.shouldNotify("item:5"))
        assertFalse("연타해도 한 번만", notice.shouldNotify("item:5"))
        assertFalse(notice.shouldNotify("item:5"))
        assertTrue("다른 품목은 따로", notice.shouldNotify("item:6"))
    }

    @Test
    fun busyTapNotice_notifiesAgainAfterTheActionFinished() {
        val notice = BusyTapNotice()
        assertTrue(notice.shouldNotify("item:5"))
        notice.clear("item:5")
        assertTrue(notice.shouldNotify("item:5"))
        // 알린 적 없는 키를 지워도 문제없다
        notice.clear("item:9")
        assertTrue(notice.shouldNotify("item:9"))
    }

    @Test
    fun busyTapNotice_message() {
        assertEquals("앞의 요청을 처리하고 있어요. 잠시만요.", BusyTapNotice.MESSAGE)
    }

    // ---- 알림 시각 ----

    @Test
    fun notificationHours_areSixChoicesInOrderWithLabels() {
        assertEquals(listOf(7, 8, 9, 12, 18, 20), NotificationHourOptions.ALL.map { it.hour })
        assertEquals(
            listOf("오전 7시", "오전 8시", "오전 9시", "정오", "오후 6시", "오후 8시"),
            NotificationHourOptions.ALL.map { it.label },
        )
        assertTrue(NotificationHourOptions.ALL.all { it.hour in 0..23 })
        assertEquals("기본값(9시)이 선택지에 있어야 한다", 1, NotificationHourOptions.ALL.count { it.hour == 9 })
    }
}
