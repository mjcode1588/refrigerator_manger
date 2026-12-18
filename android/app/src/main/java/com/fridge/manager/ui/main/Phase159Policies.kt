package com.fridge.manager.ui.main

/**
 * Phase 159: 장보기 목록을 항목마다 지연 목록 한 칸으로 그리면서도 한 장의 카드처럼 보이게 하는 행 위치.
 * 첫 행은 위 모서리, 끝 행은 아래 모서리를 둥글게, 한 개뿐이면 네 모서리 모두. 행 사이(끝 행 제외)에 구분선.
 */
enum class ShoppingRowPosition {
    SINGLE,
    FIRST,
    MIDDLE,
    LAST,
    ;

    /** 위 모서리를 둥글게(카드 위쪽 끝). */
    val roundTop: Boolean get() = this == SINGLE || this == FIRST

    /** 아래 모서리를 둥글게(카드 아래쪽 끝). */
    val roundBottom: Boolean get() = this == SINGLE || this == LAST

    /** 이 행 아래에 구분선(다음 행이 있을 때만). */
    val showDividerBelow: Boolean get() = this == FIRST || this == MIDDLE

    companion object {
        /** [index] 번째 행(0부터)이 [count] 개 중 어디인지. 범위 밖이면 가장 가까운 끝으로 본다. */
        fun of(index: Int, count: Int): ShoppingRowPosition {
            if (count <= 1) return SINGLE
            val i = index.coerceIn(0, count - 1)
            return when (i) {
                0 -> FIRST
                count - 1 -> LAST
                else -> MIDDLE
            }
        }
    }
}

/**
 * Phase 159: 장보기 지연 목록 키. 안 산 목록과 산 목록을 다른 접두어로 나눠 같은 id 가 한 화면에 두 번 나와도
 * (체크 직후 한 프레임 등) 키가 겹치지 않게 한다.
 */
object ShoppingListKeys {
    const val CONTENT_TYPE_ROW = "shopping-row"
    const val CONTENT_TYPE_PURCHASED_HEADER = "shopping-purchased-header"
    const val CONTENT_TYPE_EMPTY = "shopping-empty"

    fun unpurchased(id: Long): String = "u-$id"

    fun purchased(id: Long): String = "p-$id"
}
