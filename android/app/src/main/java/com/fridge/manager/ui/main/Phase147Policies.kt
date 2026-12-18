package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.AvailableIngredient
import com.fridge.manager.domain.model.FoodItem
import java.util.Locale

// ---------------------------------------------------------------------------------------------
// 1) 요리했어요 다시 시도 — 동기화 먼저
// ---------------------------------------------------------------------------------------------

/**
 * Phase 147: `이 메뉴로 요리했어요` 다시 시도 전 목록 동기화.
 * 수량 변경 응답만 끊기고(서버엔 저장됨) 뒤이은 목록 동기화도 실패하면 기기 수량이 옛 값이라, 그대로 차이를 다시 계산하면
 * 같은 양이 두 번 빠진다. 다시 시도이거나 앞선 시도가 연결 오류 뒤 동기화하지 못했으면 먼저 목록을 받고,
 * 받지 못하면 보내지 않는다.
 */
object CookedUsageRetryPolicy {
    const val SYNC_FAILED_MESSAGE = "연결을 확인한 뒤 다시 시도해 주세요."
    const val BUSY_MESSAGE = "이미 처리 중이에요."

    /** 보내기 전에 목록을 먼저 받아야 하는지. */
    fun mustSyncFirst(isRetry: Boolean, unsyncedAfterConnectionLoss: Boolean): Boolean =
        isRetry || unsyncedAfterConnectionLoss

    /**
     * 시도가 끝난 뒤 `동기화 안 된 상태` 표시. 연결 오류가 있었는데 뒤이은 동기화가 실패하면 `true`,
     * 연결 오류가 없었거나 동기화에 성공했으면 `false`.
     */
    fun unsyncedAfter(connectionLost: Boolean, syncSucceeded: Boolean): Boolean = connectionLost && !syncSucceeded
}

// ---------------------------------------------------------------------------------------------
// 2) 추천 이유 D-day — 냉장고 품목 이름·matched_item_id 로 찾기
// ---------------------------------------------------------------------------------------------

/** Phase 147: 추천 이유 줄 계산에 쓰는 냉장고 품목(화면 모델과 분리한 순수 데이터). */
data class ReasonInventoryItem(val id: Long, val name: String, val dDay: Int?) {
    companion object {
        fun from(items: List<FoodItem>): List<ReasonInventoryItem> = items.map { ReasonInventoryItem(it.id, it.name, it.dDay) }
    }
}

/** Phase 147: 임박 재료 한 개의 표시 이름과 D-day. */
data class ResolvedExpiring(val label: String, val dDay: Int?)

/**
 * Phase 147: 서버 `used_expiring_items`(냉장고 품목 이름, 예: `국산 두부 1모`)를 표시 이름·D-day 로 바꾼다.
 * 1. 같은 이름(공백·대소문자 무시)의 냉장고 품목 → 가장 이른 D-day. 그 품목에 맞춰진 AI 재료가 있으면 짧은 이름(`두부`).
 * 2. 품목 D-day 가 없으면 그 품목에 맞춰진 AI 재료(`matched_item_id`)의 D-day.
 * 3. 냉장고에 그 이름이 없으면 예전처럼 AI 재료 이름으로 찾는다.
 */
object ExpiringNameResolver {
    fun resolve(
        name: String,
        availableIngredients: List<AvailableIngredient>,
        inventory: List<ReasonInventoryItem>,
    ): ResolvedExpiring {
        val key = normalize(name)
        val matchedItems = inventory.filter { normalize(it.name) == key }
        if (matchedItems.isNotEmpty()) {
            val ids = matchedItems.map { it.id }.toSet()
            val linked = availableIngredients.filter { it.matchedItemId != null && it.matchedItemId in ids }
            val dDay = matchedItems.mapNotNull { it.dDay }.minOrNull()
                ?: linked.mapNotNull { it.daysUntilExpiry }.minOrNull()
            val label = linked.map { it.name.trim() }.firstOrNull { it.isNotEmpty() } ?: name
            return ResolvedExpiring(label, dDay)
        }
        val dDay = availableIngredients
            .filter { normalize(it.name) == key }
            .mapNotNull { it.daysUntilExpiry }
            .minOrNull()
        return ResolvedExpiring(name, dDay)
    }

    fun normalize(name: String): String = name.replace(" ", "").lowercase(Locale.ROOT)
}

// ---------------------------------------------------------------------------------------------
// 3) 로그아웃 뒤 등록 기록 — 세션 세대
// ---------------------------------------------------------------------------------------------

/**
 * Phase 147: 로그아웃(모두 지우기)마다 세대를 올린다. 쓰기는 시작할 때 세대를 받아 두고, 쓰는 순간 세대가 바뀌었으면
 * (그사이 지움) 쓰지 않는다. 확인과 쓰기·지우기는 같은 잠금 안에서 한다.
 */
class SessionGeneration {
    private val lock = Any()
    private var value = 0L

    fun current(): Long = synchronized(lock) { value }

    /** 세대가 [token] 그대로일 때만 [block] 을 실행한다. 실행했으면 `true`. */
    fun runIfCurrent(token: Long, block: () -> Unit): Boolean = synchronized(lock) {
        if (value != token) return false
        block()
        true
    }

    /** 세대를 올리고 같은 잠금 안에서 [block](지우기)을 실행한다. */
    fun advance(block: () -> Unit = {}) {
        synchronized(lock) {
            value += 1
            block()
        }
    }
}
