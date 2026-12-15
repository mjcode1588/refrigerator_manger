package com.fridge.manager.ui.main

/**
 * Phase 101: 재고 화면 상단 가구 메뉴의 `냉장고 이름 수정` 항목.
 *
 * 서버는 가구 이름 변경을 방장(OWNER)에게만 허용(`403`)하므로 Phase 93 설정 화면과 같은 규칙
 * ([HouseholdRolePolicy.canRenameHousehold], 역할을 모르면 구성원)을 따른다. 구성원에게는 항목을
 * 비활성으로 보여 주고 `방장만 변경할 수 있어요` 안내를 붙이며, 이름 변경 창도 열지 않는다.
 */
object InventoryHouseholdRename {
    /** 항목 표시 상태. [hint] 가 있으면 항목 아래에 작게 보여 준다. */
    data class Entry(val enabled: Boolean, val hint: String?)

    fun entry(role: String?): Entry =
        if (HouseholdRolePolicy.canRenameHousehold(role)) {
            Entry(enabled = true, hint = null)
        } else {
            Entry(enabled = false, hint = HouseholdRolePolicy.OWNER_ONLY_HINT)
        }

    /** 창이 열린 채 역할이 바뀌면(방장 위임·가구 전환) 창을 닫는다. */
    fun canOpenDialog(role: String?): Boolean = HouseholdRolePolicy.canRenameHousehold(role)
}

/**
 * Phase 101: 관리 시트(카테고리·장소)의 위·아래 버튼. 순서 바꾸기가 진행 중이면(뷰모델 `isReordering`)
 * 뷰모델이 눌림을 무시하므로 버튼도 비활성으로 보여 준다.
 */
object ReorderButtons {
    fun canMoveUp(index: Int, isReordering: Boolean): Boolean = !isReordering && index > 0

    fun canMoveDown(index: Int, lastIndex: Int, isReordering: Boolean): Boolean =
        !isReordering && index in 0 until lastIndex
}
