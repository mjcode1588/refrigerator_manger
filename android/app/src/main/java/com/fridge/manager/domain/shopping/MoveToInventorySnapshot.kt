package com.fridge.manager.domain.shopping

import com.fridge.manager.domain.model.ShoppingItem

/**
 * Phase 82 — `냉장고에 넣기` 시트에 보일·보낼 항목.
 *
 * 시트를 열 때 본 구매 완료 항목 id([snapshotIds])만 대상으로 한다. 시트를 연 뒤 새로고침으로 들어온
 * 다른 사람의 구매 완료 항목은 넣지 않는다. 그사이 지워졌거나 체크를 푼 항목은 빼서 보내지 않는다.
 * 순서는 시트를 열 때 순서를 따른다.
 */
object MoveToInventorySnapshot {
    fun take(purchasedItems: List<ShoppingItem>): List<Long> =
        purchasedItems.filter { it.isPurchased }.map { it.id }

    fun itemsToMove(snapshotIds: List<Long>, currentItems: List<ShoppingItem>): List<ShoppingItem> {
        val byId = currentItems.associateBy { it.id }
        return snapshotIds.distinct().mapNotNull { id -> byId[id]?.takeIf { it.isPurchased } }
    }
}
