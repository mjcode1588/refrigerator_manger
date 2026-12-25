package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.ShoppingItem

/**
 * Phase 236: `장보기에 추가`의 중복 확인. 화면이 모으고 있을 때만 채워지는 `StateFlow.value` 가 아니라
 * 저장소에서 방금 읽은 목록을 넘겨받아 판단한다(모으는 곳이 없으면 빈 목록이라 확인이 그냥 통과하던 문제).
 * 아직 사지 않은 항목 중 앞뒤 공백·대소문자를 무시하고 이름이 같은 것이 있으면 `true`.
 */
object ShoppingDuplicateCheck {
    fun exists(items: List<ShoppingItem>, name: String): Boolean {
        val normalized = name.trim()
        return items.any { !it.isPurchased && it.name.trim().equals(normalized, ignoreCase = true) }
    }
}

/**
 * Phase 236: 앞의 `먹었어요` 가 처리되는 동안 또 누르면 아무 반응 없이 무시되던 것을 한 번만 알린다.
 * 진행 중인 동작(키) 하나에 안내는 한 번 — 여러 번 눌러도 다시 띄우지 않고, 그 동작이 끝나면([clear]) 다시 알릴 수 있다.
 */
class BusyTapNotice {
    private val noticed = HashSet<String>()

    /** [key] 의 진행 중 동작에 아직 알리지 않았으면 `true`(이제 알렸다고 기억한다). */
    @Synchronized
    fun shouldNotify(key: String): Boolean = noticed.add(key)

    /** [key] 의 동작이 끝났다 — 다음 진행 중 동작에서는 다시 알릴 수 있다. */
    @Synchronized
    fun clear(key: String) {
        noticed.remove(key)
    }

    companion object {
        const val MESSAGE = "앞의 요청을 처리하고 있어요. 잠시만요."
    }
}

/**
 * Phase 236: 유통기한 알림 시각 칩. 이른 아침(7시)·저녁(20시)을 더했다. 분은 항상 0.
 * 시각은 기기에만 저장되고(서버로 보내지 않음) 예약은 0~23시 어느 값이든 받는다.
 */
object NotificationHourOptions {
    data class Option(val hour: Int, val label: String)

    val ALL: List<Option> = listOf(
        Option(7, "오전 7시"),
        Option(8, "오전 8시"),
        Option(9, "오전 9시"),
        Option(12, "정오"),
        Option(18, "오후 6시"),
        Option(20, "오후 8시"),
    )
}
