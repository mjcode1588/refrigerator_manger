package com.fridge.manager.ui.main

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Phase 93: 초대 코드 입력·붙여넣기.
 *
 * 서버(`server/src/security.rs` `INVITE_ALPHABET`, `routes/households.rs` `generate_invite_code(8)`)는
 * 헷갈리는 글자(0·1·I·L·O)를 뺀 `23456789ABCDEFGHJKMNPQRSTUVWXYZ` 로 8자리 코드를 만들고,
 * 참여할 때 앞뒤 공백을 지우고 대문자로 바꿔 비교한다.
 */
object InviteCodeInput {
    const val CODE_LENGTH = 8
    const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"

    /** 안내 예시(띄어 쓰지 않음) */
    const val PLACEHOLDER = "A7K9M2PQ"

    const val AMBIGUOUS_HINT = "초대 코드에는 0·1·I·L·O가 쓰이지 않아요. 다시 확인해 주세요."

    /** 앞뒤가 영문·숫자가 아닌 곳에 있는 8자리 코드(대소문자 무시). 한글·기호·공백과 붙어 있어도 찾는다. */
    private val CODE_IN_TEXT = Regex(
        "(?<![A-Za-z0-9])[2-9A-HJKMNP-Z]{$CODE_LENGTH}(?![A-Za-z0-9])",
        RegexOption.IGNORE_CASE,
    )

    private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'

    /** 영문·숫자만 남겨 대문자로 바꾼 전체(길이 제한 없음). */
    private fun lettersAndDigits(raw: String): String =
        raw.filter { it.isAsciiLetterOrDigit() }.uppercase()

    /** 직접 입력: 영문·숫자만 남기고 대문자, 최대 8자(띄어쓰기·`-`·한글은 버림). */
    fun normalizeTyped(raw: String): String = lettersAndDigits(raw).take(CODE_LENGTH)

    /**
     * 붙여넣은 글에서 코드를 찾는다. "우리집 냉장고 초대 코드: ABCD2345" 처럼 문장을 통째로 붙여넣어도
     * 코드만 넣는다. 여러 개면 마지막(공유 문장은 코드가 끝에 옴), 없으면 영문·숫자만 남겨 앞 8자.
     */
    fun extractFromPasted(text: String): String {
        val match = CODE_IN_TEXT.findAll(text).lastOrNull()
        return match?.value?.uppercase() ?: normalizeTyped(text)
    }

    /**
     * 입력칸 변경. 키보드의 붙여넣기로 문장이 한 번에 들어와 영문·숫자가 8자를 넘으면 [extractFromPasted],
     * 그 밖에는 [normalizeTyped].
     */
    fun onFieldChange(raw: String): String =
        if (lettersAndDigits(raw).length > CODE_LENGTH) extractFromPasted(raw) else normalizeTyped(raw)

    fun isComplete(code: String): Boolean = code.length == CODE_LENGTH

    /** 서버 코드에 쓰이지 않는 글자(0·1·I·L·O 등)가 있는지 */
    fun hasCharsOutsideAlphabet(code: String): Boolean = code.any { it !in ALPHABET }
}

/** Phase 93: 발급한 초대 코드와 서버 응답의 만료 시각·사용 횟수. */
data class InviteCodeInfo(
    val code: String,
    /** 서버 `expires_at`(UTC ISO) */
    val expiresAt: String,
    val maxUses: Int,
    val usedCount: Int,
)

/** Phase 93: 초대 코드 표시. 만료된 코드는 보여 주지 않고, 만료 시각(KST)과 남은 횟수를 함께 보여 준다. */
object InviteCodeDisplay {
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")
    private val DATE_TIME = DateTimeFormatter.ofPattern("M/d HH:mm")

    /** 서버 시각 해석. 시간대가 없으면 UTC 로 본다. 해석하지 못하면 `null`. */
    fun parseInstant(iso: String?): Instant? {
        val raw = iso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(raw) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(raw).toInstant(ZoneOffset.UTC) }.getOrNull()
    }

    /** 만료 시각이 지났으면 `true`. 시각을 해석하지 못하면 만료로 보지 않는다(서버가 참여 때 다시 확인). */
    fun isExpired(info: InviteCodeInfo, now: Instant): Boolean {
        val expiresAt = parseInstant(info.expiresAt) ?: return false
        return !now.isBefore(expiresAt)
    }

    /** 화면에 보여 줄 코드. 없거나 만료되었으면 `null`. */
    fun visible(info: InviteCodeInfo?, now: Instant): InviteCodeInfo? =
        info?.takeUnless { isExpired(it, now) }

    fun remainingUses(info: InviteCodeInfo): Int = (info.maxUses - info.usedCount).coerceAtLeast(0)

    /** 예: `12/16 14:30까지 · 5회 사용 가능`. 시각을 해석하지 못하면 횟수만. */
    fun summary(info: InviteCodeInfo): String {
        val uses = "${remainingUses(info)}회 사용 가능"
        val expiresAt = parseInstant(info.expiresAt) ?: return uses
        return "${expiresAt.atZone(KST).format(DATE_TIME)}까지 · $uses"
    }
}

/**
 * Phase 93: 방장(OWNER) 전용 동작. 서버는 초대 코드 발급·가구 이름 변경을 방장에게만 허용(`403`)하므로
 * 구성원에게는 발급 버튼을 숨기고 냉장고 이름을 읽기 전용으로 보여 준다. 역할을 모르면(`null`) 구성원으로 본다.
 */
object HouseholdRolePolicy {
    const val OWNER_ONLY_HINT = "방장만 변경할 수 있어요"
    const val INVITE_OWNER_ONLY_HINT = "초대 코드는 방장만 발급할 수 있어요"
    const val INVITE_OWNER_ONLY_META = "방장만 발급"

    fun isOwner(role: String?): Boolean = role.equals("OWNER", ignoreCase = true)

    fun canIssueInvite(role: String?): Boolean = isOwner(role)

    fun canRenameHousehold(role: String?): Boolean = isOwner(role)
}

/** Phase 93: 프로필 시트에서 보낼 변경. `null` 은 바꾸지 않음. */
data class ProfileSaveRequest(val nickname: String?, val householdName: String?) {
    val isEmpty: Boolean get() = nickname == null && householdName == null

    companion object {
        /** 앞뒤 공백을 지우고, 비었거나 지금 값과 같으면 보내지 않는다. 방장이 아니면 냉장고 이름은 보내지 않는다. */
        fun plan(
            nicknameInput: String,
            householdInput: String,
            currentNickname: String,
            currentHouseholdName: String,
            canRenameHousehold: Boolean,
        ): ProfileSaveRequest {
            val nick = nicknameInput.trim().takeIf { it.isNotEmpty() && it != currentNickname }
            val hh = householdInput.trim()
                .takeIf { canRenameHousehold && it.isNotEmpty() && it != currentHouseholdName }
            return ProfileSaveRequest(nickname = nick, householdName = hh)
        }
    }
}

/** Phase 93: 프로필 시트 저장의 각 단계 결과(`null` 이면 그 단계는 요청하지 않음). */
sealed interface ProfileStepResult {
    data object Success : ProfileStepResult
    data class Failure(val message: String) : ProfileStepResult
}

/**
 * Phase 93: 닉네임·냉장고 이름 저장 결과를 한 안내로 합친다(한쪽 안내가 다른 쪽에 가려지지 않게).
 * [error] 가 `null` 이면 시트를 닫고, 아니면 입력을 둔 채 시트 안에 보여 준다.
 */
data class ProfileSaveOutcome(val message: String?, val error: String?) {
    companion object {
        const val NO_HOUSEHOLD_MESSAGE = "가구 정보를 확인할 수 없어요. 다시 시도해 주세요."

        fun combine(nickname: ProfileStepResult?, household: ProfileStepResult?): ProfileSaveOutcome {
            val nickOk = nickname is ProfileStepResult.Success
            val hhOk = household is ProfileStepResult.Success
            // 둘 다 요청했을 때만 어느 쪽 실패인지 앞에 붙인다
            val both = nickname != null && household != null
            val failures = listOfNotNull(
                (nickname as? ProfileStepResult.Failure)?.let { if (both) "닉네임: ${it.message}" else it.message },
                (household as? ProfileStepResult.Failure)?.let { if (both) "냉장고 이름: ${it.message}" else it.message },
            )
            val successText = when {
                nickOk && hhOk -> "닉네임과 냉장고 이름을 변경했습니다."
                nickOk -> "닉네임을 변경했습니다."
                hhOk -> "냉장고 이름을 변경했습니다."
                else -> null
            }
            if (failures.isEmpty()) return ProfileSaveOutcome(message = successText, error = null)
            val error = failures.joinToString("\n")
            val message = listOfNotNull(successText, error).joinToString("\n")
            return ProfileSaveOutcome(message = message, error = error)
        }
    }
}
