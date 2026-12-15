package com.fridge.manager.ui.main

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Phase 114: 카테고리·장소 이름 길이 상한. 서버 검사(`routes/categories.rs` 이름 1~50자,
 * `routes/locations.rs` 이름 1~100자, 코드 포인트 기준)와 같게 입력 단계에서 자른다.
 */
object SettingsNameLimits {
    const val CATEGORY_NAME_MAX = 50
    const val LOCATION_NAME_MAX = 100

    fun limitCategoryName(input: String): String =
        RegisterInputRules.limitCodePoints(input, CATEGORY_NAME_MAX)

    fun limitLocationName(input: String): String =
        RegisterInputRules.limitCodePoints(input, LOCATION_NAME_MAX)
}

/**
 * Phase 114: 시트 안 창(수정·삭제)은 회전에도 유지되도록 객체 대신 id 를 저장하고, 지금 목록에서 다시 찾는다.
 * 그사이 다른 기기에서 지워졌거나 가구가 바뀌어 목록에 없으면 `null` — 화면은 창을 닫는다.
 */
object SheetTargetLookup {
    fun <T> find(items: List<T>, id: Long?, idOf: (T) -> Long): T? {
        if (id == null) return null
        return items.firstOrNull { idOf(it) == id }
    }

    /** 저장한 id 가 있는데 목록에서 찾지 못하면 `true`(창을 닫아야 함). */
    fun <T> isGone(items: List<T>, id: Long?, idOf: (T) -> Long): Boolean =
        id != null && find(items, id, idOf) == null
}

/**
 * Phase 114: 추가·수정 창 결과 처리. 결과 콜백이 `null` 이면 성공 — 창을 닫는다. 실패 문구가 오면 창은 그대로 두고
 * 입력을 지킨 채 창 안에 문구를 보여 준다. 저장하는 사이 사용자가 다른 대상의 창을 열었으면 그 창은 닫지 않는다.
 */
object EditorDialogResult {
    fun shouldClose(error: String?): Boolean = error == null

    /** 수정 창: 결과가 성공이고 지금 열린 창이 같은 대상([savedId])일 때만 닫는다. */
    fun shouldCloseEdit(error: String?, openId: Long?, savedId: Long): Boolean =
        error == null && openId == savedId
}

/** Phase 114: 설정 화면 구성원 수·최근 활동 건수 표기. */
object SettingsCountLabels {
    /** 구성원 수를 모르면 최근 활동 작성자 수로 짐작하지 않고(나간 구성원까지 셈) `–명` 으로 둔다. */
    fun memberCount(count: Int?): String = if (count == null) "가족 –명" else "가족 ${count}명"

    /** 활동은 최근 몇 건만 받으므로(기본 20건) 전체처럼 보이지 않게 `최근 N건` 으로 쓴다. */
    fun recentActivities(count: Int): String = "최근 ${count}건"
}

/** Phase 114: 행마다 반복되는 아이콘 버튼의 화면 읽기 설명에 항목 이름을 넣는다. */
object RowActionLabels {
    fun moveUp(name: String): String = "${name} 위로 이동"
    fun moveDown(name: String): String = "${name} 아래로 이동"
    fun edit(name: String): String = "${name} 수정"
    fun delete(name: String): String = "${name} 삭제"
    fun addChild(name: String): String = "${name} 안에 하위 장소 추가"
    fun deleteMemo(title: String): String = "메모 '${title}' 삭제"

    /** 장소가 하나뿐이라 삭제할 수 없으면 이유를 함께 읽는다. */
    fun deleteLocation(name: String, canDelete: Boolean): String =
        if (canDelete) delete(name) else "${name} 삭제 불가 — 마지막 보관 장소는 삭제할 수 없어요"

    /** 색상 견본: 이름과 선택 여부는 semantics(`selected`)로도 알리지만 설명에도 색 이름을 둔다. */
    fun colorSwatch(label: String): String = "색상 ${label}"
}

/**
 * Phase 114: id 별 진행 중 표시. 같은 id 로 이미 진행 중이면 다시 시작하지 않는다(의견 메모 삭제 연타 등).
 * 다른 id 는 따로 진행할 수 있다.
 */
class InFlightIds {
    private val _ids = MutableStateFlow<Set<Long>>(emptySet())
    val ids: StateFlow<Set<Long>> = _ids.asStateFlow()

    /** 진행 중이 아니면 진행 중으로 표시하고 `true`, 이미 진행 중이면 `false`. */
    fun tryStart(id: Long): Boolean {
        var started = false
        _ids.update { current ->
            if (id in current) {
                started = false
                current
            } else {
                started = true
                current + id
            }
        }
        return started
    }

    fun finish(id: Long) {
        _ids.update { it - id }
    }

    fun isActive(id: Long): Boolean = id in _ids.value
}
