package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.SameItemMatcher
import com.fridge.manager.domain.model.ShoppingItem

/**
 * Phase 208: 장보기 목록을 글로 공유한다(카카오톡·문자 등). 앱을 열지 않는 가족이나 마트에 간 사람에게 보내는 용도.
 * 아직 사지 않은 것만 담는다.
 */
object ShoppingShareText {
    const val CONTENT_DESCRIPTION = "장보기 목록 공유"
    const val CHOOSER_TITLE = "장보기 목록 공유"

    fun build(items: List<ShoppingItem>): String? {
        val toBuy = items.filter { !it.isPurchased }
        if (toBuy.isEmpty()) return null
        val lines = toBuy.map { item ->
            val memo = item.memo?.trim().orEmpty()
            val base = "- ${item.name.trim()} ${ItemLots.quantityLabel(item.quantity, item.unit)}"
            if (memo.isEmpty()) base else "$base ($memo)"
        }
        return (listOf("장보기 (${toBuy.size}개)") + lines).joinToString("\n")
    }
}

/**
 * Phase 208: 장보기에 바로 추가할 때 같은 이름이 이미 장보기에 있거나 냉장고에 있으면 알려 준다(두 번 사는 일 방지).
 * 이름은 등록 탭의 같은 품목 찾기와 같은 규칙([SameItemMatcher.normalizeName])으로 정확히 같을 때만.
 */
object ShoppingAlreadyHave {
    const val ON_LIST = "이미 장보기에 있어요"

    /** [inStock]: 냉장고에 있는 품목의 (이름, `장소 · 수량` 문구). */
    fun hint(input: String, unpurchasedNames: List<String>, inStock: List<Pair<String, String>>): String? {
        val key = SameItemMatcher.normalizeName(input)
        if (key.isEmpty()) return null
        if (unpurchasedNames.any { SameItemMatcher.normalizeName(it) == key }) return ON_LIST
        val matches = inStock.filter { SameItemMatcher.normalizeName(it.first) == key }
        val first = matches.firstOrNull() ?: return null
        val more = if (matches.size > 1) " 외 ${matches.size - 1}곳" else ""
        return "냉장고에 있어요 · ${first.second}$more"
    }
}

/** Phase 208: 품목 상세 창의 `장보기에 추가`(아직 남아 있을 때도 미리 장보기에 넣는다). */
object DetailAddToShopping {
    const val LABEL = "장보기에 추가"
}

/**
 * Phase 209: 활동 이력 `더 보기`. 새로고침은 최근 20건만 다시 받으므로, 지금까지 본 기록을 따로 모아 둔다.
 * id 가 클수록 최근(서버는 `id < cursor` 로 넘긴다).
 */
object ActivityHistory {
    const val PAGE_SIZE = 30
    const val LATEST_SIZE = 20
    const val LOAD_MORE = "더 보기"
    const val LOADING = "불러오는 중..."
    const val FAILED = "이전 기록을 불러오지 못했어요."

    /** 같은 id 는 [fresh] 쪽을 쓰고, 최근 것부터 늘어놓는다. */
    fun <T> merge(fresh: List<T>, seen: List<T>, idOf: (T) -> Long): List<T> {
        val byId = LinkedHashMap<Long, T>()
        seen.forEach { byId[idOf(it)] = it }
        fresh.forEach { byId[idOf(it)] = it }
        return byId.values.sortedByDescending(idOf)
    }

    /**
     * Phase 210: 새로 받은 최근 목록이 꽉 찼고 지금까지 본 것과 겹치지 않으면(그사이 20건 넘게 생김) 사이에 받지 않은
     * 기록이 있다. 이어 붙이면 구멍이 난 채 이어진 것처럼 보이므로 본 기록을 버리고 최근 목록부터 다시 시작한다.
     */
    fun <T> hasGap(fresh: List<T>, seen: List<T>, idOf: (T) -> Long): Boolean {
        if (seen.isEmpty() || fresh.size < LATEST_SIZE) return false
        return fresh.minOf(idOf) > seen.maxOf(idOf)
    }

    /** 다음 쪽을 물을 cursor: 지금까지 본 것 중 가장 오래된 id. */
    fun <T> cursor(seen: List<T>, idOf: (T) -> Long): Long? = seen.minOfOrNull(idOf)

    /** [serverHasMore]: 마지막으로 받은 쪽이 알려 준 값(아직 받은 적 없으면 `null` → 최근 목록이 꽉 찼으면 더 있다고 본다). */
    fun canLoadMore(seenCount: Int, serverHasMore: Boolean?): Boolean =
        serverHasMore ?: (seenCount >= LATEST_SIZE)
}

/** Phase 211: 다 먹은 품목 하나(장보기에 다시 담을 때 쓰는 이름·카테고리·단위). */
data class BuyAgainEntry(val name: String, val category: String, val unit: String)

/**
 * Phase 211: 장보기 탭의 `최근 다 먹은 것` — 최근에 다 먹은 품목을 눌러 장보기에 다시 담는다.
 * 지금 냉장고에 있거나 이미 장보기(살 것)에 있는 이름은 빼고, 같은 이름은 가장 최근 것 하나만, 최대 [MAX]개.
 */
object BuyAgainChips {
    const val TITLE = "최근 다 먹은 것"
    const val MAX = 8

    /** Phase 213: 서버 정렬 — 수정 시각 최근 순(다 먹은 시각과 거의 같다). */
    const val SERVER_SORT = "recent"

    /** Phase 213: 탭을 오갈 때마다 500개를 다시 받지 않게, 같은 가구 것을 받은 지 이만큼 안 됐으면 건너뛴다. */
    const val RELOAD_AFTER_MS = 5 * 60 * 1000L

    /** [loadedAtMs] 가 `null` 이면 아직 안 받았거나 다시 받아야 하는 상태(Phase 234: 0 과 구분). */
    fun shouldReload(loadedHouseholdId: Long?, loadedAtMs: Long?, householdId: Long, nowMs: Long): Boolean =
        loadedAtMs == null || loadedHouseholdId != householdId ||
            nowMs - loadedAtMs >= RELOAD_AFTER_MS || nowMs < loadedAtMs

    /** [consumed]: 최근에 끝난 순서. */
    fun pick(
        consumed: List<BuyAgainEntry>,
        inStockNames: List<String>,
        unpurchasedNames: List<String>,
    ): List<BuyAgainEntry> {
        val excluded = (inStockNames + unpurchasedNames).map(SameItemMatcher::normalizeName).toSet()
        val seen = HashSet<String>()
        val out = ArrayList<BuyAgainEntry>()
        for (entry in consumed) {
            val key = SameItemMatcher.normalizeName(entry.name)
            if (key.isEmpty() || key in excluded || !seen.add(key)) continue
            out.add(entry)
            if (out.size == MAX) break
        }
        return out
    }

    const val CLICK_LABEL = "장보기에 추가"
}

/**
 * Phase 212: 월간 통계 카드의 `폐기 N건`을 누르면 무엇을 버렸는지 보여 준다.
 * 같은 이름은 `이름 ×N` 으로 묶고(처음 나온 순서 = 최근 순), 서버가 준 것보다 건수가 많으면 `외 N건`.
 */
object DiscardedNamesSummary {
    const val SHOW = "무엇을 버렸는지 보기"
    const val HIDE = "접기"
    const val TITLE = "폐기한 품목"

    fun canShow(names: List<String>): Boolean = names.any { it.isNotBlank() }

    fun lines(names: List<String>, discardedCount: Int): List<String> {
        val counts = LinkedHashMap<String, Int>()
        names.map { it.trim() }.filter { it.isNotEmpty() }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        val out = counts.map { (name, n) -> if (n > 1) "$name ×$n" else name }.toMutableList()
        val missing = discardedCount - counts.values.sum()
        if (out.isNotEmpty() && missing > 0) out.add("외 ${missing}건")
        return out
    }
}

/**
 * Phase 214: 추천받은 메뉴를 글로 공유한다("오늘 저녁 이거 어때?"). 제목·조리 시간·부족한 재료·레시피 주소.
 * 주소는 열 수 있는(안전한) 것만 넣는다 — 호출하는 쪽이 걸러서 넘긴다.
 */
object MenuShareText {
    const val LABEL = "메뉴 공유"
    const val CHOOSER_TITLE = "메뉴 공유"

    fun build(title: String, cookMinutes: Int?, missingNames: List<String>, link: String?): String {
        val lines = ArrayList<String>()
        val time = cookMinutes?.takeIf { it > 0 }?.let { " (약 ${it}분)" }.orEmpty()
        lines.add("오늘 메뉴: ${title.trim()}$time")
        val missing = missingNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (missing.isNotEmpty()) lines.add("사야 할 것: ${missing.joinToString(", ")}")
        link?.trim()?.takeIf { it.isNotEmpty() }?.let { lines.add(it) }
        return lines.joinToString("\n")
    }
}

/** Phase 217: 품목 상세 창의 `이 품목 기록` — 누가 언제 등록했고 무엇을 바꿨는지. */
object ItemHistory {
    const val LIMIT = 20
    const val SHOW = "이 품목 기록 보기"
    const val HIDE = "기록 접기"
    const val LOADING = "기록을 불러오는 중..."
    const val EMPTY = "남아 있는 기록이 없어요."
    const val FAILED = "기록을 불러오지 못했어요."

    /** 품목 기록만 남긴다(`entity_type` 이 `ITEM` 이고 id 가 같은 것). */
    fun onlyFor(
        logs: List<com.fridge.manager.domain.model.ActivityLogItem>,
        itemId: Long,
    ): List<com.fridge.manager.domain.model.ActivityLogItem> =
        logs.filter { it.entityId == itemId && it.entityType.equals("ITEM", ignoreCase = true) }
}

/** Phase 217: 한 품목의 기록 상태([itemId] 의 것만 화면에 쓴다). `logs == null` 은 불러오는 중. */
data class ItemHistoryState(
    val itemId: Long,
    val logs: List<com.fridge.manager.domain.model.ActivityLogItem>?,
    val failed: Boolean = false,
)

/** Phase 218: 좋아요한 메뉴 하나 — 어느 추천의 몇 번째 메뉴인지([menuIndex] 는 그 추천의 화면 순서). */
data class LikedMenuEntry(val recommendationId: Long, val menuIndex: Int, val title: String)

/**
 * Phase 218: 오늘 메뉴 탭의 `좋아요한 메뉴`. 불러온 최근 추천 안에서 👍 한 메뉴를 모아, 눌러서 다시 연다.
 * 지금까지는 👍 가 AI 에만 쓰이고, 그 메뉴를 다시 찾으려면 언제 추천받았는지 기억해야 했다.
 * 같은 이름은 가장 최근 것 하나, 최대 [MAX]개. 추천은 최근 것부터 넘긴다.
 */
object LikedMenus {
    const val TITLE = "좋아요한 메뉴"
    const val MAX = 8

    /** [recommendations]: (추천 id, 그 추천의 메뉴별 (제목, 좋아요 여부)) — 최근 추천부터. */
    fun pick(recommendations: List<Pair<Long, List<Pair<String, Boolean>>>>): List<LikedMenuEntry> {
        val seen = HashSet<String>()
        val out = ArrayList<LikedMenuEntry>()
        for ((recId, menus) in recommendations) {
            menus.forEachIndexed { index, (title, liked) ->
                val key = title.trim().lowercase()
                if (liked && key.isNotEmpty() && out.size < MAX && seen.add(key)) {
                    out.add(LikedMenuEntry(recId, index, title.trim()))
                }
            }
        }
        return out
    }
}

/** Phase 221: AI 메뉴 조건의 인원수 선택지. 서버는 1~10인을 받는다. */
object MenuServingsOptions {
    val COUNTS: List<Int> = listOf(1, 2, 3, 4, 5, 6)
}

/**
 * Phase 221: 장보기 → 냉장고 옮기기 창의 기한 빠른 입력. 등록 화면·묶음 편집과 같은 `+3일`·`+1주`·`+1개월`.
 * 열 개를 사 와도 달력을 열 번 열지 않게 한다. 기본값으로 넣지 않고 눌렀을 때만 넣는다.
 */
object MoveQuickExpiry {
    val OPTIONS: List<Pair<Long, String>> = listOf(3L to "+3일", 7L to "+1주", 30L to "+1개월")

    fun dateAfter(
        days: Long,
        today: java.time.LocalDate = java.time.LocalDate.now(com.fridge.manager.domain.usecase.CalculateDDayUseCase.KST_ZONE),
    ): String = today.plusDays(days).toString()

    fun description(itemName: String, label: String): String = "$itemName 유통기한 $label"
}
