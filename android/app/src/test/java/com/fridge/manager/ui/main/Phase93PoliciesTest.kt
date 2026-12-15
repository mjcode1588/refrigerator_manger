package com.fridge.manager.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Phase 93: 초대 코드 붙여넣기·입력 정리, 초대 코드 만료 표시, 방장 전용 동작, 프로필 시트 저장 결과. */
class Phase93PoliciesTest {

    // ── 초대 코드 붙여넣기 ──

    @Test
    fun `공유 문장을 통째로 붙여넣으면 코드만 넣는다`() {
        assertEquals("ABCD2345", InviteCodeInput.extractFromPasted("우리집 냉장고 초대 코드: ABCD2345"))
        assertEquals("ABCD2345", InviteCodeInput.extractFromPasted("초대 코드:abcd2345입니다"))
        assertEquals("XYZW7899", InviteCodeInput.extractFromPasted("코드 XYZW7899\n"))
    }

    @Test
    fun `여러 개면 마지막, 영문 단어에 붙은 글자는 코드로 보지 않는다`() {
        assertEquals("HJKM2345", InviteCodeInput.extractFromPasted("PQRSTUVW 다음 코드: HJKM2345"))
        // 9자 이상 이어진 영문·숫자 안의 8자는 코드가 아님 → 영문·숫자만 남겨 앞 8자
        assertEquals("ABCDEFGH", InviteCodeInput.extractFromPasted("ABCDEFGHJK"))
    }

    @Test
    fun `서버 글자에 없는 코드는 영문·숫자만 남겨 앞 8자`() {
        // 예시 문구의 1 은 서버 코드에 쓰이지 않음 → 정규식에 걸리지 않고 영문·숫자 걸러내기로
        assertEquals("ABCD1234", InviteCodeInput.extractFromPasted("우리집 냉장고 초대 코드: ABCD1234"))
        assertEquals("AB12", InviteCodeInput.extractFromPasted("ab-12"))
        assertEquals("", InviteCodeInput.extractFromPasted("코드 없음"))
    }

    // ── 초대 코드 직접 입력 ──

    @Test
    fun `띄어쓰기·하이픈·한글은 버리고 대문자 8자`() {
        assertEquals("A7K9M2PQ", InviteCodeInput.normalizeTyped("a 7 k 9 m 2 p q"))
        assertEquals("ABCD2345", InviteCodeInput.normalizeTyped("ABCD-2345"))
        assertEquals("ABCD2345", InviteCodeInput.normalizeTyped("ㅁABCD2345EF"))
        assertEquals("", InviteCodeInput.normalizeTyped("한글만"))
    }

    @Test
    fun `입력칸에 문장이 한 번에 들어오면 코드를 찾고 아니면 정리만`() {
        assertEquals("HJKM2345", InviteCodeInput.onFieldChange("우리집 냉장고 초대 코드: HJKM2345"))
        assertEquals("A7K9", InviteCodeInput.onFieldChange("a7k9"))
        // 8자를 채운 뒤 한 글자 더 쳐도 앞 8자 유지
        assertEquals("A7K9M2PQ", InviteCodeInput.onFieldChange("A7K9M2PQZ"))
    }

    @Test
    fun `8자일 때만 참여할 수 있고 서버에 없는 글자는 안내`() {
        assertTrue(InviteCodeInput.isComplete("A7K9M2PQ"))
        assertFalse(InviteCodeInput.isComplete("A7K9M2P"))
        assertTrue(InviteCodeInput.hasCharsOutsideAlphabet("ABCD1234"))
        assertTrue(InviteCodeInput.hasCharsOutsideAlphabet("OILO2345"))
        assertFalse(InviteCodeInput.hasCharsOutsideAlphabet("A7K9M2PQ"))
        assertEquals(31, InviteCodeInput.ALPHABET.length)
        assertFalse(InviteCodeInput.PLACEHOLDER.contains(' '))
    }

    // ── 초대 코드 만료 ──

    private val invite = InviteCodeInfo(
        code = "A7K9M2PQ",
        expiresAt = "2026-12-16T05:30:00Z",
        maxUses = 5,
        usedCount = 1,
    )

    @Test
    fun `만료 시각과 남은 횟수를 KST로 보여 준다`() {
        assertEquals("12/16 14:30까지 · 4회 사용 가능", InviteCodeDisplay.summary(invite))
        assertEquals(
            "12/16 14:30까지 · 5회 사용 가능",
            InviteCodeDisplay.summary(invite.copy(expiresAt = "2026-12-16T05:30:00", usedCount = 0)),
        )
        assertEquals("0회 사용 가능", InviteCodeDisplay.summary(invite.copy(expiresAt = "?", usedCount = 9)))
    }

    @Test
    fun `만료되면 지우고 시각을 못 읽으면 그대로 둔다`() {
        val before = Instant.parse("2026-12-16T05:29:59Z")
        val at = Instant.parse("2026-12-16T05:30:00Z")
        assertEquals(invite, InviteCodeDisplay.visible(invite, before))
        assertNull(InviteCodeDisplay.visible(invite, at))
        assertNull(InviteCodeDisplay.visible(null, before))
        assertFalse(InviteCodeDisplay.isExpired(invite.copy(expiresAt = "잘못된 값"), at))
        assertTrue(InviteCodeDisplay.isExpired(invite.copy(expiresAt = "2026-12-16T14:00:00+09:00"), at))
    }

    // ── 방장 전용 ──

    @Test
    fun `방장만 초대 코드 발급·이름 변경`() {
        assertTrue(HouseholdRolePolicy.canIssueInvite("OWNER"))
        assertTrue(HouseholdRolePolicy.canRenameHousehold("owner"))
        assertFalse(HouseholdRolePolicy.canIssueInvite("MEMBER"))
        assertFalse(HouseholdRolePolicy.canRenameHousehold(null))
        assertEquals("방장만 변경할 수 있어요", HouseholdRolePolicy.OWNER_ONLY_HINT)
    }

    // ── 프로필 시트 ──

    @Test
    fun `바뀐 값만 보내고 구성원은 냉장고 이름을 보내지 않는다`() {
        val both = ProfileSaveRequest.plan(" 아내 ", " 새집 ", "남편", "우리집", canRenameHousehold = true)
        assertEquals(ProfileSaveRequest("아내", "새집"), both)
        val member = ProfileSaveRequest.plan("남편", "새집", "남편", "우리집", canRenameHousehold = false)
        assertTrue(member.isEmpty)
        val blank = ProfileSaveRequest.plan("  ", "우리집", "남편", "우리집", canRenameHousehold = true)
        assertTrue(blank.isEmpty)
    }

    @Test
    fun `둘 다 바꾸면 안내를 합치고 실패가 있으면 시트를 닫지 않는다`() {
        val ok = ProfileSaveOutcome.combine(ProfileStepResult.Success, ProfileStepResult.Success)
        assertEquals(ProfileSaveOutcome("닉네임과 냉장고 이름을 변경했습니다.", null), ok)

        val partial = ProfileSaveOutcome.combine(
            ProfileStepResult.Success,
            ProfileStepResult.Failure("방장만 할 수 있습니다."),
        )
        assertEquals("냉장고 이름: 방장만 할 수 있습니다.", partial.error)
        assertEquals("닉네임을 변경했습니다.\n냉장고 이름: 방장만 할 수 있습니다.", partial.message)

        val onlyNickFail = ProfileSaveOutcome.combine(ProfileStepResult.Failure("네트워크 오류"), null)
        assertEquals(ProfileSaveOutcome("네트워크 오류", "네트워크 오류"), onlyNickFail)

        assertEquals(ProfileSaveOutcome(null, null), ProfileSaveOutcome.combine(null, null))
    }
}
