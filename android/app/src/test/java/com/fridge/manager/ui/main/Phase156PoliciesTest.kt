package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 156: 가족 구성원 화면 규칙(방장·메뉴·문구)과 비밀번호 바꾸기 입력·오류 문구. */
class Phase156PoliciesTest {

    private val owner = HouseholdMember(1L, "민수", "OWNER")
    private val mom = HouseholdMember(2L, "엄마", "MEMBER")
    private val kid = HouseholdMember(3L, "아이", "MEMBER")
    private val members = listOf(owner, mom, kid)

    @Test
    fun ownerSeesMenuOnlyOnOtherMembers() {
        assertTrue(HouseholdMemberRules.viewerIsOwner(members, 1L))
        assertFalse(HouseholdMemberRules.showMenu(owner, members, 1L))
        assertTrue(HouseholdMemberRules.showMenu(mom, members, 1L))
        assertTrue(HouseholdMemberRules.showMenu(kid, members, 1L))
    }

    @Test
    fun memberSeesNoMenu() {
        assertFalse(HouseholdMemberRules.viewerIsOwner(members, 2L))
        members.forEach { assertFalse(HouseholdMemberRules.showMenu(it, members, 2L)) }
        // 내 id 를 모르면 아무 메뉴도 없다
        members.forEach { assertFalse(HouseholdMemberRules.showMenu(it, members, null)) }
    }

    @Test
    fun displayNameRoleAndInitial() {
        assertEquals("민수 (나)", HouseholdMemberRules.displayName(owner, 1L))
        assertEquals("엄마", HouseholdMemberRules.displayName(mom, 1L))
        assertEquals("방장", HouseholdMemberRules.roleLabel("OWNER"))
        assertEquals("구성원", HouseholdMemberRules.roleLabel("MEMBER"))
        assertEquals("엄", HouseholdMemberRules.initial(" 엄마"))
        assertEquals("\uD83D\uDE00", HouseholdMemberRules.initial("\uD83D\uDE00abc"))
        assertEquals("?", HouseholdMemberRules.initial("  "))
        assertEquals("우리집 · 구성원 3명", HouseholdMemberRules.headerText("우리집", 3))
    }

    @Test
    fun lastOwnerLeaveIsBlockedOnlyWithOtherMembers() {
        assertTrue(HouseholdMemberRules.leaveBlockedForLastOwner(members, 1L))
        assertFalse(HouseholdMemberRules.leaveBlockedForLastOwner(members, 2L))
        assertFalse(HouseholdMemberRules.leaveBlockedForLastOwner(listOf(owner), 1L))
        val twoOwners = members + HouseholdMember(4L, "아빠", "OWNER")
        assertFalse(HouseholdMemberRules.leaveBlockedForLastOwner(twoOwners, 1L))
    }

    @Test
    fun confirmTexts() {
        assertEquals("엄마님에게 방장을 넘길까요? 나는 구성원이 돼요.", MemberConfirmTexts.transfer("엄마"))
        assertEquals("엄마님을 이 가구에서 내보낼까요?", MemberConfirmTexts.remove("엄마"))
        assertEquals("이 가구에서 나갈까요? 냉장고 목록을 더 볼 수 없어요.", MemberConfirmTexts.LEAVE)
        assertEquals(MemberConfirmTexts.LEAVE, MemberConfirmTexts.text(MemberAction.LEAVE, "민수"))
    }

    @Test
    fun memberErrorMapping() {
        assertEquals(
            "방장을 먼저 다른 구성원에게 넘겨 주세요.",
            MemberActionMessages.forError("LAST_OWNER_CANNOT_LEAVE", 400),
        )
        assertEquals(MemberActionMessages.NOT_OWNER, MemberActionMessages.forError("FORBIDDEN", 403))
        assertEquals(MemberActionMessages.MEMBER_GONE, MemberActionMessages.forError("MEMBER_NOT_FOUND", 404))
        assertNull(MemberActionMessages.forError(null, 500))
        assertTrue(MemberActionMessages.shouldReload("FORBIDDEN", 403))
        assertFalse(MemberActionMessages.shouldReload("LAST_OWNER_CANNOT_LEAVE", 400))
    }

    @Test
    fun membersStateIsScopedToHousehold() {
        val st = HouseholdMembersState(householdId = 7L, members = members)
        assertEquals(members, st.membersFor(7L))
        assertNull(st.membersFor(8L))
        assertNull(st.membersFor(null))
        assertFalse(st.isBusy)
        assertTrue(st.copy(busyAction = MemberAction.REMOVE).isBusy)
    }

    @Test
    fun passwordValidation() {
        assertEquals(PasswordChangeRules.CURRENT_EMPTY, PasswordChangeRules.validate("", "newpass12", "newpass12"))
        assertEquals(PasswordChangeRules.TOO_SHORT, PasswordChangeRules.validate("oldpass12", "short", "short"))
        val long = "a".repeat(129)
        assertEquals(PasswordChangeRules.TOO_LONG, PasswordChangeRules.validate("oldpass12", long, long))
        assertNull(PasswordChangeRules.validate("oldpass12", "가".repeat(128), "가".repeat(128)))
        assertEquals(PasswordChangeRules.BLANK, PasswordChangeRules.validate("oldpass12", "        ", "        "))
        assertEquals(PasswordChangeRules.MISMATCH, PasswordChangeRules.validate("oldpass12", "newpass12", "newpass13"))
        assertEquals(PasswordChangeRules.SAME_AS_CURRENT, PasswordChangeRules.validate("oldpass12", "oldpass12", "oldpass12"))
        assertNull(PasswordChangeRules.validate("oldpass12", "newpass12", "newpass12"))
        // 이모지는 코드 포인트 하나로 센다(서버와 같음)
        val emoji = "\uD83D\uDE00".repeat(8)
        assertNull(PasswordChangeRules.validate("oldpass12", emoji, emoji))
    }

    @Test
    fun passwordSubmitEnabled() {
        assertFalse(PasswordChangeRules.canSubmit(PasswordChangeState(isOpen = true)))
        val filled = PasswordChangeState(isOpen = true, current = "a", newPassword = "b", confirm = "c")
        assertTrue(PasswordChangeRules.canSubmit(filled))
        assertFalse(PasswordChangeRules.canSubmit(filled.copy(isSubmitting = true)))
    }

    @Test
    fun passwordErrorMapping() {
        assertEquals("지금 비밀번호가 맞지 않아요", PasswordChangeRules.forError("INVALID_CURRENT_PASSWORD", "x"))
        assertEquals(PasswordChangeRules.SAME_AS_CURRENT, PasswordChangeRules.forError("PASSWORD_UNCHANGED", null))
        assertEquals(PasswordChangeRules.NOT_PASSWORD_ACCOUNT, PasswordChangeRules.forError("PASSWORD_NOT_SET", null))
        val locked = "로그인 시도가 너무 많습니다. 15분 후 다시 시도해 주세요."
        assertEquals(locked, PasswordChangeRules.forError("ACCOUNT_LOCKED", locked))
        assertNull(PasswordChangeRules.forError("SOMETHING_ELSE", "x"))
        assertEquals("비밀번호를 바꿨어요", PasswordChangeRules.SUCCESS)
    }
}
