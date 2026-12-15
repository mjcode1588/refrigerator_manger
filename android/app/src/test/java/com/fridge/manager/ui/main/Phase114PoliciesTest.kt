package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase114PoliciesTest {

    private data class Row(val id: Long, val name: String)

    @Test
    fun categoryNameIsCappedAtFiftyCodePoints() {
        val long = "가".repeat(60)
        assertEquals(50, SettingsNameLimits.limitCategoryName(long).codePointCount(0, 50))
        assertEquals("가".repeat(50), SettingsNameLimits.limitCategoryName(long))
        assertEquals("채소", SettingsNameLimits.limitCategoryName("채소"))
    }

    @Test
    fun locationNameIsCappedAtHundredCodePointsWithoutSplittingEmoji() {
        val emoji = "🥦" // 브로콜리(서로게이트 쌍)
        val input = emoji.repeat(120)
        val limited = SettingsNameLimits.limitLocationName(input)
        assertEquals(100, limited.codePointCount(0, limited.length))
        assertEquals(emoji.repeat(100), limited)
        assertEquals("a".repeat(100), SettingsNameLimits.limitLocationName("a".repeat(100)))
    }

    @Test
    fun limitsMatchServerValidation() {
        // server/src/routes/categories.rs line_text(.., 1, 50), locations.rs line_text(.., 1, 100)
        assertEquals(50, SettingsNameLimits.CATEGORY_NAME_MAX)
        assertEquals(100, SettingsNameLimits.LOCATION_NAME_MAX)
    }

    @Test
    fun sheetTargetIsLookedUpByIdInCurrentList() {
        val rows = listOf(Row(1, "냉장"), Row(2, "냉동"))
        assertEquals(Row(2, "냉동"), SheetTargetLookup.find(rows, 2L) { it.id })
        assertNull(SheetTargetLookup.find(rows, null) { it.id })
        assertNull(SheetTargetLookup.find(rows, 9L) { it.id })
        // 이름이 바뀐 새 목록에서는 새 값을 돌려준다
        val renamed = listOf(Row(1, "냉장"), Row(2, "김치냉장고"))
        assertEquals("김치냉장고", SheetTargetLookup.find(renamed, 2L) { it.id }?.name)
    }

    @Test
    fun sheetTargetGoneOnlyWhenIdSavedAndMissing() {
        val rows = listOf(Row(1, "a"))
        assertFalse(SheetTargetLookup.isGone(rows, null) { it.id })
        assertFalse(SheetTargetLookup.isGone(rows, 1L) { it.id })
        assertTrue(SheetTargetLookup.isGone(rows, 2L) { it.id })
        assertTrue(SheetTargetLookup.isGone(emptyList<Row>(), 1L) { it.id })
    }

    @Test
    fun editorClosesOnlyOnSuccessForSameTarget() {
        assertTrue(EditorDialogResult.shouldClose(null))
        assertFalse(EditorDialogResult.shouldClose("이미 있는 이름이에요."))
        assertTrue(EditorDialogResult.shouldCloseEdit(null, openId = 3L, savedId = 3L))
        assertFalse(EditorDialogResult.shouldCloseEdit("실패", openId = 3L, savedId = 3L))
        // 저장하는 사이 다른 대상 창을 열었거나 닫았으면 건드리지 않는다
        assertFalse(EditorDialogResult.shouldCloseEdit(null, openId = 4L, savedId = 3L))
        assertFalse(EditorDialogResult.shouldCloseEdit(null, openId = null, savedId = 3L))
    }

    @Test
    fun memberCountUnknownShowsDash() {
        assertEquals("가족 –명", SettingsCountLabels.memberCount(null))
        assertEquals("가족 3명", SettingsCountLabels.memberCount(3))
        assertEquals("가족 1명", SettingsCountLabels.memberCount(1))
    }

    @Test
    fun activityCountIsLabelledRecent() {
        assertEquals("최근 20건", SettingsCountLabels.recentActivities(20))
        assertEquals("최근 0건", SettingsCountLabels.recentActivities(0))
    }

    @Test
    fun rowActionLabelsIncludeItemName() {
        assertEquals("채소 위로 이동", RowActionLabels.moveUp("채소"))
        assertEquals("채소 아래로 이동", RowActionLabels.moveDown("채소"))
        assertEquals("채소 수정", RowActionLabels.edit("채소"))
        assertEquals("채소 삭제", RowActionLabels.delete("채소"))
        assertEquals("냉장고 안에 하위 장소 추가", RowActionLabels.addChild("냉장고"))
        assertEquals("메모 '바코드' 삭제", RowActionLabels.deleteMemo("바코드"))
        assertEquals("색상 초록", RowActionLabels.colorSwatch("초록"))
    }

    @Test
    fun lastLocationDeleteLabelExplainsWhy() {
        assertEquals("냉장고 삭제", RowActionLabels.deleteLocation("냉장고", canDelete = true))
        val blocked = RowActionLabels.deleteLocation("냉장고", canDelete = false)
        assertTrue(blocked.startsWith("냉장고"))
        assertTrue(blocked.contains("마지막 보관 장소"))
    }
}
