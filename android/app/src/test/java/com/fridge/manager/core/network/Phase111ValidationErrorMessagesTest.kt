package com.fridge.manager.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Phase111ValidationErrorMessagesTest {

    private fun detail(type: String, loc: String, msg: String) =
        """{"detail":[{"type":"$type","loc":$loc,"msg":"$msg"}]}"""

    private fun messageOf(raw: String) = ValidationErrorMessages.fromRawBody(raw)?.message

    @Test
    fun registerFieldErrorsBecomeKorean() {
        assertEquals(
            "아이디는 3자 이상이어야 해요.",
            messageOf(detail("string_too_short", """["body","username"]""", "String should have at least 3 characters")),
        )
        assertEquals(
            "아이디는 영문·숫자·_·-만 쓸 수 있어요.",
            messageOf(detail("string_pattern_mismatch", """["body","username"]""", "String should match pattern '^[a-zA-Z0-9_-]+$'")),
        )
        assertEquals(
            "비밀번호는 128자 이하로 입력해 주세요.",
            messageOf(detail("string_too_long", """["body","password"]""", "String should have at most 128 characters")),
        )
        assertEquals(
            "별명을 입력해 주세요.",
            messageOf(detail("string_too_short", """["body","nickname"]""", "String should have at least 1 character")),
        )
        assertEquals(
            "별명에 쓸 수 없는 문자(줄바꿈·제어 문자)가 있어요.",
            messageOf(detail("string_pattern_mismatch", """["body","nickname"]""", "String should match pattern")),
        )
        assertEquals(
            "이름은 100자 이하로 입력해 주세요.",
            messageOf(detail("string_too_long", """["body","name"]""", "String should have at most 100 characters")),
        )
    }

    @Test
    fun rangeMissingAndJsonErrors() {
        assertEquals(
            "수량은 0보다 커야 해요.",
            messageOf(detail("greater_than", """["body","items",0,"quantity"]""", "Input should be greater than 0")),
        )
        assertEquals(
            "사용 횟수는 50 이하여야 해요.",
            messageOf(detail("less_than_equal", """["body","max_uses"]""", "Input should be less than or equal to 50")),
        )
        assertEquals(
            "유통기한은 1900-01-01 이상이어야 해요.",
            messageOf(detail("greater_than_equal", """["body","expiry_date"]""", "Input should be greater than or equal to 1900-01-01")),
        )
        assertEquals(
            "아이디를 입력해 주세요.",
            messageOf(detail("missing", """["body","username"]""", "missing field `username`")),
        )
        assertEquals(
            ValidationErrorMessages.JSON_INVALID,
            messageOf(detail("json_invalid", """["body"]""", "expected value at line 1")),
        )
        assertEquals(
            "입력값이 올바르지 않아요.",
            messageOf(detail("int_parsing", """["body","unknown_field"]""", "Input should be a valid integer")),
        )
        assertEquals(ValidationErrorMessages.GENERIC, messageOf("""{"detail":[]}"""))
    }

    @Test
    fun nonValidationBodiesAreIgnored() {
        assertNull(ValidationErrorMessages.fromRawBody("""{"error":{"code":"X","message":"m"}}"""))
        assertNull(ValidationErrorMessages.fromRawBody("""{"detail":"Not Found"}"""))
        assertNull(ValidationErrorMessages.fromRawBody("not json"))
        assertNull(ValidationErrorMessages.fromRawBody(""))
        assertNull(ValidationErrorMessages.fromRawBody("[1,2]"))
    }

    @Test
    fun josaFollowsFinalConsonant() {
        assertEquals("을", ValidationErrorMessages.josa("별명", "을", "를"))
        assertEquals("를", ValidationErrorMessages.josa("아이디", "을", "를"))
        assertEquals("은", ValidationErrorMessages.josa("이름", "은", "는"))
        assertEquals("는", ValidationErrorMessages.josa("비밀번호", "은", "는"))
    }

    // Phase 232: 이름·번호·날짜 뒤 조사 — 따옴표·기호는 건너뛰고, 숫자는 읽는 소리로 고른다
    @Test
    fun josaForNameSkipsSymbolsAndReadsDigits() {
        assertEquals("을", ValidationErrorMessages.josaForName("대파 한 단", "을", "를"))
        assertEquals("를", ValidationErrorMessages.josaForName("우유", "을", "를"))
        assertEquals("는", ValidationErrorMessages.josaForName("'두부'", "은", "는"))
        // 괄호 안까지 읽는 대로: `계란(30구)를`, `달걀(10개입)을`
        assertEquals("를", ValidationErrorMessages.josaForName("계란(30구) ", "을", "를"))
        assertEquals("을", ValidationErrorMessages.josaForName("달걀(10개입)", "을", "를"))
        assertEquals("은", ValidationErrorMessages.josaForName("2024-08-28", "은", "는"))
        assertEquals("는", ValidationErrorMessages.josaForName("2024-08-29", "은", "는"))
        assertEquals("을", ValidationErrorMessages.josaForName("10", "을", "를"))
        assertEquals("를", ValidationErrorMessages.josaForName("12", "을", "를"))
        assertEquals("은", ValidationErrorMessages.josaForName("이름 없음", "은", "는"))
        // 영문·빈 값·기호뿐이면 josa 와 같이 받침 있는 쪽
        assertEquals("을", ValidationErrorMessages.josaForName("Cola", "을", "를"))
        assertEquals("을", ValidationErrorMessages.josaForName("", "을", "를"))
        assertEquals("을", ValidationErrorMessages.josaForName("'!'", "을", "를"))
    }
}
