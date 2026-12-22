package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ExpiryState
import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.StorageLocationNode

/** Phase 167: 재고 목록 한 묶음. [location]이 `null`이면 장소를 찾지 못한 품목. */
data class InventorySection(
    val location: StorageLocationNode?,
    /** 상위 장소 이름(`김치냉장고`). 같은 이름의 장소가 또 있어 구분이 필요할 때만 있다. */
    val parentPath: String?,
    val items: List<FoodItem>,
) {
    val key: String get() = "section-${location?.id ?: "none"}"
    val title: String get() = location?.name ?: UNKNOWN_TITLE

    /** Phase 172: 오늘까지·임박·만료 품목 수(접혀 있어도 놓치지 않게 머리글에 보인다). */
    val urgentCount: Int get() = items.count { it.expiryState in URGENT_STATES }

    /** 화면 읽기: `냉장실, 품목 3개, 임박·만료 1개`. */
    val speech: String
        get() = listOfNotNull(
            listOfNotNull(parentPath, title).joinToString(" "),
            "품목 ${items.size}개",
            urgentCount.takeIf { it > 0 }?.let { "임박·만료 ${it}개" },
        ).joinToString(", ")

    companion object {
        const val UNKNOWN_TITLE = "장소 없음"
        private val URGENT_STATES = setOf(ExpiryState.EXPIRED, ExpiryState.TODAY, ExpiryState.EXPIRING_SOON)
    }
}

/** Phase 167: `전체`에서 품목을 실제로 들어 있는 보관 장소별로 나눈다. */
object InventorySections {
    /**
     * 장소 순서는 보관 장소 관리의 순서(상위 → 그 하위)와 같다. 기본 구조가 `주방 냉장고 > 냉장실·냉동실`이라
     * 최상위로 묶으면 냉장과 냉동이 섞이므로, 품목의 장소 그대로 나눈다.
     * 품목 없는 장소는 빼고, 장소를 찾지 못한 품목은 맨 뒤에 둔다. 묶음 안 순서는 [items] 그대로다.
     */
    fun group(items: List<FoodItem>, locations: List<StorageLocationNode>): List<InventorySection> {
        val byId = locations.associateBy { it.id }
        val byLocation = items.groupBy { byId[it.locationId]?.id }
        val shown = inTreeOrder(locations, byId).filter { it.id in byLocation }
        val nameCounts = shown.groupingBy { it.name }.eachCount()
        val known = shown.map { location ->
            val parent = if (nameCounts.getValue(location.name) > 1) parentPath(location, byId) else null
            InventorySection(location, parent, byLocation.getValue(location.id))
        }
        val unknown = byLocation[null]?.let { listOf(InventorySection(null, null, it)) }.orEmpty()
        return known + unknown
    }

    private fun inTreeOrder(
        locations: List<StorageLocationNode>,
        byId: Map<Long, StorageLocationNode>,
    ): List<StorageLocationNode> {
        val order = compareBy<StorageLocationNode>({ it.sortOrder }, { it.id })
        val children = locations.filter { hasParent(it, byId) }.groupBy { it.parentId }
        val result = LinkedHashMap<Long, StorageLocationNode>()
        fun visit(node: StorageLocationNode) {
            // 잘못된 데이터로 부모가 돌고 돌아도 끝나게 한 번만 넣는다
            if (result.putIfAbsent(node.id, node) != null) return
            children[node.id].orEmpty().sortedWith(order).forEach(::visit)
        }
        locations.filterNot { hasParent(it, byId) }.sortedWith(order).forEach(::visit)
        locations.sortedWith(order).forEach(::visit)
        return result.values.toList()
    }

    private fun hasParent(node: StorageLocationNode, byId: Map<Long, StorageLocationNode>): Boolean =
        node.parentId?.let(byId::containsKey) == true

    private fun parentPath(location: StorageLocationNode, byId: Map<Long, StorageLocationNode>): String? {
        val names = ArrayDeque<String>()
        val visited = hashSetOf(location.id)
        var parent = location.parentId?.let(byId::get)
        while (parent != null && visited.add(parent.id)) {
            names.addFirst(parent.name)
            parent = parent.parentId?.let(byId::get)
        }
        return names.joinToString(" > ").ifEmpty { null }
    }
}

/** Phase 172: 장소 머리글을 눌러 접고 펼치기. */
object InventorySectionFolding {
    /** 검색·필터 중에는 찾은 품목이 숨지 않게 접힘을 무시한다. */
    fun isCollapsed(section: InventorySection, collapsedKeys: Collection<String>, filtering: Boolean): Boolean =
        !filtering && section.key in collapsedKeys

    fun toggle(collapsedKeys: List<String>, key: String): List<String> =
        if (key in collapsedKeys) collapsedKeys - key else collapsedKeys + key
}
