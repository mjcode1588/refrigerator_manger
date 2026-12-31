package com.fridge.manager.ui.main

/**
 * Phase 254: 되살린 재고 필터(장소·카테고리)를 목록을 읽기 전에 풀지 않는다.
 *
 * 앱이 종료됐다가 되살아나면 첫 화면에서는 장소·카테고리 목록이 아직 비어 있다. 이때 `선택한 것이 지워졌다`고
 * 보고 풀면(Phase 110) 되살린 필터가 사라진다. 한 번이라도 읽은 뒤([loadedOnce])에만 지워졌는지 본다.
 * 읽기 전이라도 지금 목록에 있는 선택은 당연히 그대로다.
 */
object RestoredFilterGuard {
    fun <T> resolve(selected: T?, available: Collection<T>, loadedOnce: Boolean): T? =
        if (loadedOnce) InventoryFilterSelection.keepIfPresent(selected, available) else selected
}

/**
 * Phase 254: 재고 화면 위쪽에 고정하는 구역(제목·검색 줄 + 장소 칩)이 화면을 너무 많이 가리지 않는지 보는 기준.
 * 큰 글씨(2배)에서도 높이 640dp 화면의 [MAX_SCREEN_FRACTION] 아래여야 한다(화면 테스트가 실제로 재서 확인).
 */
object InventoryPinnedHeader {
    const val REFERENCE_SCREEN_HEIGHT_DP = 640
    const val MAX_SCREEN_FRACTION = 0.45f

    fun fits(pinnedHeightDp: Float): Boolean = pinnedHeightDp < REFERENCE_SCREEN_HEIGHT_DP * MAX_SCREEN_FRACTION
}

/** Phase 254: `등록한 뒤 계속 입력`으로 폼을 비운 뒤 이름 칸이 화면 위쪽에 오게 내릴 위치. */
object KeepAddingFocus {
    /** [nameBlockTopPx]: 폼(스크롤되는 내용) 안에서 `품목명` 구역의 위쪽 위치. 폼의 위 여백만큼 띄워져 보인다. */
    fun scrollTarget(nameBlockTopPx: Int): Int = nameBlockTopPx.coerceAtLeast(0)
}

/**
 * Phase 254: 방금 끝난 추천으로 내리려고 기다리는 것([MenuResultScroll])을 푸는 때.
 * 그 추천이 화면에 올라오지 않은 채 남아 있으면, 한참 뒤에 그 추천을 골랐을 때 갑자기 내려간다.
 */
object MenuResultScrollPending {
    /** 끝난 추천이 이 시간 안에 화면에 올라오지 않으면 기다림을 푼다. */
    const val TIMEOUT_MS = 5_000L

    /** 사용자가 직접 추천을 골랐을 때: 기다리던 그 추천이면 그대로(곧 내려감), 다른 추천이면 푼다. */
    fun afterUserSelect(pendingId: Long?, selectedId: Long?): Long? = pendingId?.takeIf { it == selectedId }
}
