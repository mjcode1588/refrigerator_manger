package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ValidationErrorMessages

/**
 * Phase 88: 같은 상위(카테고리는 가구 전체) 안에서 두 항목의 순서를 바꾼다.
 *
 * 정렬 순서가 같은 항목(예: 정렬 순서를 보내지 않고 만든 새 장소는 모두 `0`)끼리 값만 맞바꾸면
 * 화면 순서(정렬 순서, id)가 그대로이거나 반대로 움직인다. 그래서 화면 순서대로 0부터 다시 매기면서
 * 두 항목의 자리를 바꾸고, 정렬 순서가 실제로 달라지는 항목만 돌려준다(그만큼만 수정 요청을 보냄).
 */
object SiblingReorder {
    data class Entry(val id: Long, val sortOrder: Int)

    /**
     * @param siblings 같은 형제 목록(순서 무관 — 정렬 순서, id 순으로 다시 정렬한다)
     * @return 바뀌는 항목 id → 새 정렬 순서. 두 id 중 하나라도 목록에 없거나 같으면 빈 맵.
     */
    fun swapAndRenumber(siblings: List<Entry>, firstId: Long, secondId: Long): Map<Long, Int> {
        if (firstId == secondId) return emptyMap()
        val ordered = siblings.sortedWith(compareBy<Entry> { it.sortOrder }.thenBy { it.id }).toMutableList()
        val a = ordered.indexOfFirst { it.id == firstId }
        val b = ordered.indexOfFirst { it.id == secondId }
        if (a < 0 || b < 0) return emptyMap()
        val tmp = ordered[a]
        ordered[a] = ordered[b]
        ordered[b] = tmp
        val changes = LinkedHashMap<Long, Int>()
        ordered.forEachIndexed { index, entry ->
            if (entry.sortOrder != index) changes[entry.id] = index
        }
        return changes
    }
}

/** Phase 88: 보관 장소 삭제 실패(`409`) 종류. */
enum class LocationDeleteFailure {
    /** 그사이 하위 장소·품목이 생겼음 — 목록을 다시 받고 옮기기·함께 삭제를 다시 고르게 한다 */
    NOT_EMPTY,

    /** 마지막 남은 보관 장소 — 지울 수 없다 */
    LAST_LOCATION,

    /** 그 밖의 오류 */
    OTHER,
    ;

    companion object {
        const val LAST_LOCATION_MESSAGE = "마지막 보관 장소는 삭제할 수 없어요."
        const val NOT_EMPTY_MESSAGE = "그사이 하위 장소나 품목이 생겼어요. 삭제 방식을 다시 선택해 주세요."

        fun classify(httpStatus: Int?, errorCode: String?): LocationDeleteFailure = when {
            httpStatus != 409 -> OTHER
            errorCode == "LAST_LOCATION" -> LAST_LOCATION
            errorCode == "LOCATION_NOT_EMPTY" -> NOT_EMPTY
            else -> OTHER
        }

        /** 장소가 하나뿐이면 앱에서 삭제 버튼을 막는다(서버도 `409 LAST_LOCATION`). */
        fun canDelete(locationCount: Int): Boolean = locationCount > 1
    }
}

/**
 * Phase 88: 보관 장소 수정 때 보낼 아이콘 값.
 *
 * `null` = 보내지 않음(그대로), `""` = 지움(서버는 `null`·`""` 모두 지움으로 받음 — 앱 JSON 은 기본값을
 * 싣지 않으므로 빈 문자열로 보낸다), 그 밖 = 새 아이콘 키. 선택한 값이 `null` 이면 `기본(유형 따라)`.
 */
object LocationIconChange {
    fun requestValue(initialIcon: String?, selectedIcon: String?): String? {
        val before = initialIcon?.trim()?.takeIf { it.isNotEmpty() }
        val after = selectedIcon?.trim()?.takeIf { it.isNotEmpty() }
        if (before.equals(after, ignoreCase = true)) return null
        return after ?: ""
    }
}

/** Phase 88: 보관 장소 삭제 대화상자 문구. 함께 삭제해도 소비·폐기 기록은 상위 장소로 옮겨 통계를 지킨다(Phase 86). */
object LocationDeleteCopy {
    fun cascadeConfirm(name: String, childCount: Int, activeItemCount: Int): String {
        val parts = buildList {
            if (activeItemCount > 0) add("보관 중 품목 ${activeItemCount}개")
            if (childCount > 0) add("하위 장소 ${childCount}개")
        }
        // '장소'·'개'로 끝나 '와'는 늘 맞고, 이/가는 Phase 272: 마지막 낱말의 받침으로 고른다
        val what = (listOf("'$name' 장소") + parts).joinToString("와 ")
        val subject = ValidationErrorMessages.josaForName(what, "이", "가")
        return "${what}${subject} 삭제되고, 소비·폐기 기록은 상위 장소로 옮겨 통계는 유지돼요. 이 작업은 되돌릴 수 없어요."
    }

    fun strategyPrompt(childCount: Int, activeItemCount: Int, serverSaysNotEmpty: Boolean): String =
        if (serverSaysNotEmpty && childCount == 0 && activeItemCount == 0) {
            "그사이 이 장소에 하위 장소나 품목이 생겼어요. 삭제 방식을 선택해 주세요."
        } else {
            "하위 구역 ${childCount}개, 보관 품목 ${activeItemCount}개가 있어요. 삭제 방식을 선택해 주세요."
        }
}
