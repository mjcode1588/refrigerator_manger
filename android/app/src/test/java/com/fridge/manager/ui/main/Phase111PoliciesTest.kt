package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.HouseholdInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase111PoliciesTest {

    @Test
    fun secretsClearOnlyWhenLoginStateChanges() {
        // 처음 그린 로그아웃 상태(입력 중)에는 비우지 않음
        assertFalse(AuthSecretsReset.shouldClear(wasLoggedIn = false, isLoggedIn = false))
        assertFalse(AuthSecretsReset.shouldClear(wasLoggedIn = true, isLoggedIn = true))
        // 가구 설정 단계에서 로그아웃
        assertTrue(AuthSecretsReset.shouldClear(wasLoggedIn = true, isLoggedIn = false))
        // 로그인 성공
        assertTrue(AuthSecretsReset.shouldClear(wasLoggedIn = false, isLoggedIn = true))
    }

    @Test
    fun usernameMatchesServerPattern() {
        assertNull(RegisterInputRules.usernameHint(""))
        assertNull(RegisterInputRules.usernameHint("abc"))
        assertNull(RegisterInputRules.usernameHint("  mj_code-1  "))
        assertNull(RegisterInputRules.usernameHint("a".repeat(32)))
        assertEquals("아이디는 3자 이상이어야 해요.", RegisterInputRules.usernameHint("ab"))
        assertEquals("아이디는 32자 이하로 입력해 주세요.", RegisterInputRules.usernameHint("a".repeat(33)))
        assertEquals("아이디는 영문·숫자·_·-만 쓸 수 있어요.", RegisterInputRules.usernameHint("민수abc"))
        assertNotNull(RegisterInputRules.usernameHint("a b c"))
        assertNotNull(RegisterInputRules.usernameHint("abc.def"))
    }

    @Test
    fun passwordCountsCodePoints() {
        assertNull(RegisterInputRules.passwordHint(""))
        assertNull(RegisterInputRules.passwordHint("12345678"))
        assertEquals("비밀번호는 8자 이상이어야 해요.", RegisterInputRules.passwordHint("1234567"))
        // 이모지 4개 = 8 UTF-16 단위지만 서버는 4자로 센다
        val emoji = "😀"
        assertEquals("비밀번호는 8자 이상이어야 해요.", RegisterInputRules.passwordHint(emoji.repeat(4)))
        assertNull(RegisterInputRules.passwordHint(emoji.repeat(8)))
        assertNull(RegisterInputRules.passwordHint("a".repeat(128)))
        assertEquals("비밀번호는 128자 이하로 입력해 주세요.", RegisterInputRules.passwordHint("a".repeat(129)))
        // 공백은 지우지 않고 센다
        assertNull(RegisterInputRules.passwordHint("   pass  "))
    }

    @Test
    fun lineTextRejectsControlCharsAndLongText() {
        assertNull(RegisterInputRules.lineTextHint("", "닉네임"))
        assertNull(RegisterInputRules.lineTextHint("  남편  ", "닉네임"))
        assertEquals("닉네임을 입력해 주세요.", RegisterInputRules.lineTextHint("   ", "닉네임"))
        assertEquals(RegisterInputRules.CONTROL_CHAR_HINT, RegisterInputRules.lineTextHint("남\u0007편", "닉네임"))
        assertEquals(RegisterInputRules.CONTROL_CHAR_HINT, RegisterInputRules.lineTextHint("남\t편", "닉네임"))
        // 앞뒤 공백(줄바꿈 포함)은 서버도 지우므로 허용
        assertNull(RegisterInputRules.lineTextHint("남편\n", "닉네임"))
        assertNull(RegisterInputRules.lineTextHint("가".repeat(100), "우리집 별칭"))
        assertEquals(
            "우리집 별칭은 100자 이하로 입력해 주세요.",
            RegisterInputRules.lineTextHint("가".repeat(101), "우리집 별칭"),
        )
        assertTrue(RegisterInputRules.isValidLineText(" 행복한 우리집 "))
        assertFalse(RegisterInputRules.isValidLineText(""))
        assertFalse(RegisterInputRules.isValidLineText("우리\u0000집"))
    }

    @Test
    fun canRegisterRequiresAllServerRules() {
        assertTrue(RegisterInputRules.canRegister("mjcode", "password1", "남편", "family"))
        assertFalse(RegisterInputRules.canRegister("mj", "password1", "남편", "family"))
        assertFalse(RegisterInputRules.canRegister("mj code", "password1", "남편", "family"))
        assertFalse(RegisterInputRules.canRegister("mjcode", "short", "남편", "family"))
        assertFalse(RegisterInputRules.canRegister("mjcode", "password1", "  ", "family"))
        assertFalse(RegisterInputRules.canRegister("mjcode", "password1", "남\u0001편", "family"))
        assertFalse(RegisterInputRules.canRegister("mjcode", "password1", "남편", " "))
        assertFalse(RegisterInputRules.canRegister("mjcode", "password1", "남편", "c".repeat(129)))
    }

    @Test
    fun limitCodePointsKeepsSurrogatePairs() {
        assertEquals("abc", RegisterInputRules.limitCodePoints("abc", 5))
        assertEquals("가".repeat(100), RegisterInputRules.limitCodePoints("가".repeat(150)))
        val emoji = "😀"
        val capped = RegisterInputRules.limitCodePoints("a" + emoji.repeat(3), 3)
        assertEquals("a" + emoji.repeat(2), capped)
        assertEquals(3, capped.codePointCount(0, capped.length))
    }

    @Test
    fun followUpFailureKeepsHouseholdAndUsesSoftMessage() {
        val existing = listOf(HouseholdInfo(1, "본가", "MEMBER"))
        val created = HouseholdInfo(2, "우리집", "OWNER")
        assertEquals(existing + created, HouseholdSetupFollowUp.withHousehold(existing, created))
        val renamed = HouseholdInfo(1, "새 이름", "OWNER")
        assertEquals(listOf(renamed), HouseholdSetupFollowUp.withHousehold(existing, renamed))
        assertFalse(HouseholdSetupFollowUp.message(isJoin = false).contains("실패"))
        assertFalse(HouseholdSetupFollowUp.message(isJoin = true).contains("실패"))
        assertTrue(HouseholdSetupFollowUp.message(isJoin = true).contains("참여"))
    }
}
