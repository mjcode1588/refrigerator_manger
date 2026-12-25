package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.model.FoodItem
import java.text.Collator
import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

/**
 * Phase 110: 한글 정규화. macOS·iOS 에서 붙여 넣은 이름은 자모가 나뉜 형태(NFD)일 수 있어
 * 검색·정렬 전에 합친 형태(NFC)로 맞춘다.
 */
object KoreanText {
    fun nfc(text: String): String =
        if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) text else Normalizer.normalize(text, Normalizer.Form.NFC)
}

/**
 * Phase 110: 재고 목록 정렬.
 * - 이름순: NFC 로 맞춘 이름을 한국어 정렬 규칙(`Collator`)으로 비교하고, 같으면 id 오름차순.
 * - 기한순: D-day 빠른 순(기한 없음 맨 뒤), 같으면 이름순 규칙.
 */
object InventoryItemOrder {
    /** `Collator` 는 스레드 안전하지 않으므로 비교자마다 새로 만든다. */
    fun <T> nameComparator(name: (T) -> String, id: (T) -> Long): Comparator<T> {
        val collator = Collator.getInstance(Locale.KOREAN)
        return Comparator<T> { a, b -> collator.compare(KoreanText.nfc(name(a)), KoreanText.nfc(name(b))) }
            .thenBy(id)
    }

    fun byName(): Comparator<FoodItem> = nameComparator({ it.name }, { it.id })

    fun byExpiry(): Comparator<FoodItem> =
        compareBy<FoodItem> { it.dDay ?: Int.MAX_VALUE }.then(byName())

    fun sort(items: List<FoodItem>, sortByName: Boolean): List<FoodItem> =
        items.sortedWith(if (sortByName) byName() else byExpiry())

    /** Phase 215: 최근 등록순 — id 가 클수록 나중에 등록한 것. */
    fun byRecent(): Comparator<FoodItem> = compareByDescending { it.id }

    fun sort(items: List<FoodItem>, mode: String): List<FoodItem> = items.sortedWith(
        when (mode) {
            InventorySortMode.NAME -> byName()
            InventorySortMode.RECENT -> byRecent()
            else -> byExpiry()
        },
    )
}

/** Phase 215: 재고 정렬 기준(문자열로 저장해 화면 회전·복원에도 유지). 모르는 값은 기한순. */
object InventorySortMode {
    const val EXPIRY = "EXPIRY"
    const val NAME = "NAME"
    const val RECENT = "RECENT"

    val OPTIONS: List<Pair<String, String>> = listOf(
        EXPIRY to "유통기한 임박순",
        NAME to "이름순",
        RECENT to "최근 등록순",
    )

    fun isDefault(mode: String): Boolean = mode != NAME && mode != RECENT
}

/** Phase 110: 선택한 장소·카테고리가 지워졌으면 선택을 푼다. */
object InventoryFilterSelection {
    fun <T> keepIfPresent(selected: T?, available: Collection<T>): T? =
        if (selected != null && selected in available) selected else null
}

/**
 * Phase 110: 알림으로 연 `임박` 필터를 가구가 바뀌면 끈다.
 *
 * `expiryFilter` 는 (알림 열기 요청 번호, 가구 id) 가 바뀔 때 다시 만들어진다. 이때 켤지(EXPIRING) 정한다.
 * - 새 열기 요청이면 켜고, 그때 가구를 기억한다(아직 가구를 모르면 처음 정해지는 가구를 기억).
 * - 같은 요청인데 가구가 바뀌었으면 끄고, 이 요청은 다 쓴 것으로 본다(A→B→A 로 돌아와도 다시 켜지 않음).
 */
class ExpiringOpenTracker(
    private var request: Int = 0,
    private var householdId: Long? = null,
    private var consumed: Boolean = false,
) {
    /** Phase 185: 탭을 옮겼다 돌아와도 같은 요청을 새 요청으로 보지 않도록 상태를 저장·복원한다. */
    fun snapshot(): List<Any?> = listOf(request, householdId, consumed)

    companion object {
        fun restore(saved: List<Any?>): ExpiringOpenTracker = ExpiringOpenTracker(
            request = saved.getOrNull(0) as? Int ?: 0,
            householdId = saved.getOrNull(1) as? Long,
            consumed = saved.getOrNull(2) as? Boolean ?: false,
        )

        /** Phase 185: 화면이 받은 값(알림으로 열기·요청 번호·가구)을 한 줄로. 이 값이 바뀔 때만 필터를 다시 정한다. */
        fun inputsKey(expiringOnlyInitial: Boolean, openRequest: Int, currentHouseholdId: Long?): String =
            "$expiringOnlyInitial|$openRequest|$currentHouseholdId"
    }

    fun initialExpiring(expiringOnlyInitial: Boolean, openRequest: Int, currentHouseholdId: Long?): Boolean {
        if (!expiringOnlyInitial) return false
        if (openRequest != request) {
            request = openRequest
            householdId = currentHouseholdId
            consumed = false
            return true
        }
        if (consumed) return false
        val owner = householdId
        if (owner == null || owner == currentHouseholdId) {
            householdId = owner ?: currentHouseholdId
            return true
        }
        consumed = true
        return false
    }
}

/** Phase 110: 앱을 켜 둔 채 KST 월이 바뀌었으면 월별 리포트를 다시 불러온다. */
object MonthlyStatsMonthRollover {
    /** 불러온 적이 없으면(`null`) 평소 동기화가 불러오므로 다시 부르지 않는다. */
    fun shouldReload(loadedMonth: YearMonth?, kstToday: LocalDate): Boolean =
        loadedMonth != null && loadedMonth != YearMonth.from(kstToday)
}

/** Phase 110: 폐기 확인 창 대상. id 만 기억하고 지금 목록에서 다시 찾는다(없으면 창을 닫음). */
object DiscardConfirmTarget {
    fun resolve(targetId: Long?, items: List<FoodItem>): FoodItem? =
        targetId?.let { id -> items.find { it.id == id } }
}

/** Phase 110: 목록 카드 이름 옆 묶음 표시(`묶음 N`·`개봉`). */
object InventoryLotChips {
    fun labels(item: FoodItem): List<String> {
        val badges = ItemLots.badges(item)
        return listOfNotNull(badges.lotCountLabel, if (badges.showOpened) "개봉" else null)
    }
}
