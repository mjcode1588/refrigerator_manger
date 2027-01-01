package com.fridge.manager.ui.main

/**
 * Phase 255: 재고 목록에 보이는 조건(장소·하위 장소 포함·카테고리·기한 필터·정렬·검색어)이 실제로 바뀌면 목록을
 * 맨 위로 올린다.
 *
 * 검색 줄과 장소 칩이 위에 고정된 뒤(Phase 254)로는 30번째 줄쯤에서도 칩을 누르거나 검색할 수 있는데, 목록이
 * 보던 자리에 그대로 있으면 결과의 가운데부터 보여 앞쪽 결과를 놓친다(`이것만 찾았다`고 보임).
 * 직전 조건은 탭 상태에 저장한다 — 탭에 돌아오거나 화면을 돌렸을 때는 조건이 같으므로 보던 자리를 지키고,
 * 알림으로 `임박`이 켜진 채 되살아났을 때는 조건이 달라 맨 위에서 시작한다.
 */
object InventoryQueryScroll {
    /**
     * 조건을 한 줄로. 가구가 아직 정해지지 않았으면(`null`) 비교하지 않는다 — 앱이 되살아난 첫 화면에서 저장해 둔
     * 조건과 달라 보여 보던 자리를 잃지 않게 한다.
     */
    fun key(
        householdId: Long?,
        locationId: Long?,
        includeSubLocations: Boolean,
        category: String?,
        expiryFilter: String,
        sortMode: String,
        searchQuery: String,
    ): String? {
        if (householdId == null) return null
        // 검색어는 맨 끝에 둔다(구분자가 들어 있어도 앞의 값과 섞이지 않음). 앞뒤 공백만 다른 검색어는 같은 조건이다
        return listOf(householdId, locationId, includeSubLocations, category, expiryFilter, sortMode)
            .joinToString("|") + "|" + searchQuery.trim()
    }

    /** 직전 조건이 있고(처음이 아님) 지금과 다를 때만 올린다. */
    fun shouldScrollToTop(previousKey: String?, currentKey: String?): Boolean =
        previousKey != null && currentKey != null && previousKey != currentKey
}

/**
 * Phase 255: 내가 장보기에 추가한 뒤 새 행을 기다리는 동안([ShoppingOwnAddScroll]의 시간) 목록을 올릴지.
 *
 * Phase 253 은 그 시간 안에 `살 것`에 새로 보이는 id 가 있으면 무조건 올렸다. 그래서 완료한 것을 다시 체크 해제해도
 * (`살 것`으로 옮겨 옴) 올라갔고, 여러 이름을 이어서 넣는 동안에는 목록을 둘러볼 수 없었다.
 *  - 목록 전체(살 것 + 구매 완료)에 없던 id 만 새 행으로 본다.
 *  - 사용자가 목록을 손으로 움직이거나 행을 누르면 기다림을 끝낸다([userTookOver]).
 *  - 여러 이름을 이어서 넣을 때 첫 성공에는 올리고, 그 뒤 성공은 사용자가 목록을 건드리지 않았을 때만 올린다.
 */
object ShoppingOwnAddWindow {
    /** [knownAllIds]: 지금까지 목록 전체에서 본 id. [unpurchasedIds]: 지금 `살 것`의 id. */
    fun hasNewRow(knownAllIds: Collection<Long>, unpurchasedIds: Collection<Long>): Boolean {
        if (unpurchasedIds.isEmpty()) return false
        val known = knownAllIds as? Set<Long> ?: knownAllIds.toHashSet()
        return unpurchasedIds.any { it !in known }
    }

    /** 기다림을 시작할 때 적어 둔 사용자 조작 횟수([markedInteractions])와 지금이 다르면 사용자가 목록을 넘겨받았다. */
    fun userTookOver(markedInteractions: Int, currentInteractions: Int): Boolean =
        markedInteractions != currentInteractions

    /**
     * 추가 성공을 확인했을 때 바로 올릴지. 내가 방금 시작한 추가([continuation] = false)는 늘 올리고,
     * 이어서 넣는 줄의 두 번째부터는 사용자가 그 사이 목록을 건드리지 않았을 때만 올린다.
     */
    fun scrollOnConfirmed(continuation: Boolean, markedInteractions: Int, currentInteractions: Int): Boolean =
        !continuation || !userTookOver(markedInteractions, currentInteractions)

    /** 기다림을 시작할 때 적어 둘 조작 횟수: 이어서 넣는 중이면 줄을 시작했을 때의 값을 그대로 둔다. */
    fun mark(continuation: Boolean, previousMark: Int, currentInteractions: Int): Int =
        if (continuation) previousMark else currentInteractions
}

/**
 * Phase 255: 화면 위쪽에 고정하는 구역(재고: 제목·검색 줄 + 장소 칩, 장보기: 제목 + 바로 추가 칸)을 고정할지.
 *
 * 가로 화면이나 창을 나눠 쓸 때처럼 높이가 낮으면 고정 구역이 화면을 거의 다 차지해 목록이 남지 않는다.
 * 그럴 때는 예전처럼 목록의 첫 칸으로 넣어 함께 움직이게 한다. 높이는 키보드에 따라 바뀌지 않는 화면 높이
 * (`Configuration.screenHeightDp`)로 본다 — 키보드가 올라온다고 입력칸이 목록 안으로 옮겨 가면 안 된다.
 */
object PinnedHeaderPolicy {
    const val MIN_HEIGHT_DP = 480

    /** 큰 글씨에서는 고정 구역이 더 커서(Phase 254 에서 잰 값: 640dp 화면의 45% 미만) 조금 더 높아야 고정한다. */
    const val LARGE_FONT_MIN_HEIGHT_DP = 560

    fun shouldPin(availableHeightDp: Int, fontScale: Float): Boolean {
        val min = if (LargeFontRowLayout.useStackedRow(fontScale)) LARGE_FONT_MIN_HEIGHT_DP else MIN_HEIGHT_DP
        return availableHeightDp >= min
    }
}

/**
 * Phase 255: `등록한 뒤 계속 입력`으로 폼을 비운 횟수가 바뀌었을 때 이름 칸으로 내리고 초점(키보드)을 줄지.
 *
 * 처리한 횟수는 탭 상태에 저장되고 실제 횟수는 뷰모델의 입력 상태에 있다. 등록을 보낸 뒤 결과가 오기 전에 다른
 * 탭으로 갔다가 돌아오거나, 앱이 종료됐다 되살아나면(횟수는 0 으로 돌아가고 저장한 값만 되살아남) 둘이 달라
 * 탭에 들어오자마자 키보드가 떴다. 화면이 떠 있는 동안 바뀐 것만 따라가고, 화면을 처음 그릴 때는 값만 맞춘다.
 */
object KeepAddingEntry {
    fun shouldFocus(firstComposition: Boolean, clearedCount: Int, handledCount: Int): Boolean =
        !firstComposition && clearedCount != handledCount
}

/**
 * Phase 255: 가구마다 따로 두는 재고 필터를 언제 초기화할지.
 *
 * 예전에는 가구 id 를 저장 키로 써서(`rememberSaveable(가구 id)`), 앱이 종료됐다 되살아난 첫 화면에서 가구 id 가
 * 아직 없으면(`null`) 되살린 필터가 버려졌다. 이제 필터를 고른 가구 id 를 함께 저장해 두고, 가구가 아직 없는
 * 동안에는 그 가구를 키로 쓴다. 다른 가구로 정해지면 지금처럼 초기화된다.
 */
object HouseholdScopedFilters {
    /** 필터의 주인으로 쓸 가구. 가구가 아직 없으면 저장해 둔 가구([ownerId])를 그대로 쓴다(되살린 필터를 지키려고). */
    fun owner(ownerId: Long?, currentHouseholdId: Long?): Long? = currentHouseholdId ?: ownerId
}
