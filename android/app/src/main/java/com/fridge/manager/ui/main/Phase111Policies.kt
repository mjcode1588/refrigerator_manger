package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.domain.model.HouseholdInfo

/**
 * Phase 111: 로그인 화면의 비밀번호·가족 등록코드·보기 상태를 비울 때.
 *
 * 로그인 폼과 가구 설정 단계는 같은 화면(같은 컴포지션)이라, 가구 설정 단계에서 로그아웃하면 이전 사용자의
 * 비밀번호·등록코드가 그대로 남아 보기 버튼으로 드러났다. 로그인 상태가 바뀔 때(로그아웃·로그인 성공)만 비우고,
 * 처음 그린 로그아웃 상태(입력 중)에는 비우지 않는다. 아이디·별명은 남겨도 된다.
 */
object AuthSecretsReset {
    fun shouldClear(wasLoggedIn: Boolean, isLoggedIn: Boolean): Boolean = wasLoggedIn != isLoggedIn
}

/**
 * Phase 111: 가입·별명·가구 이름 입력 규칙을 서버(`routes/auth.rs`·`routes/households.rs`)와 같게 미리 검사한다.
 * - 아이디: 앞뒤 공백 제거 뒤 `^[A-Za-z0-9_-]{3,32}$`
 * - 비밀번호: 8~128 코드 포인트(공백 제거 없음)
 * - 별명·가구 이름: 앞뒤 공백 제거 뒤 1~100 코드 포인트, 제어 문자(줄바꿈·탭 포함) 없음
 * - 가족 등록코드: 앞뒤 공백 제거 뒤 1~128 코드 포인트
 * 각 `…Hint` 는 문제가 없거나 아직 비어 있으면 null(빈 칸은 버튼 비활성으로 충분).
 */
object RegisterInputRules {
    const val USERNAME_MIN = 3
    const val USERNAME_MAX = 32
    const val PASSWORD_MIN = 8
    const val PASSWORD_MAX = 128
    const val LINE_TEXT_MAX = 100
    const val REGISTRATION_CODE_MAX = 128

    const val CONTROL_CHAR_HINT = "줄바꿈·제어 문자는 쓸 수 없어요."

    private val USERNAME_CHARS = Regex("^[A-Za-z0-9_-]+$")

    private fun codePoints(s: String): Int = s.codePointCount(0, s.length)

    /** 서버 `char::is_control`(Cc)과 같은 범위: U+0000~001F, U+007F~009F. */
    fun hasControlChar(s: String): Boolean = s.any { Character.isISOControl(it) }

    fun usernameHint(input: String): String? {
        val u = input.trim()
        if (u.isEmpty()) return null
        if (!USERNAME_CHARS.matches(u)) return "아이디는 영문·숫자·_·-만 쓸 수 있어요."
        if (u.length < USERNAME_MIN) return "아이디는 ${USERNAME_MIN}자 이상이어야 해요."
        if (u.length > USERNAME_MAX) return "아이디는 ${USERNAME_MAX}자 이하로 입력해 주세요."
        return null
    }

    fun passwordHint(input: String): String? {
        if (input.isEmpty()) return null
        val n = codePoints(input)
        if (n < PASSWORD_MIN) return "비밀번호는 ${PASSWORD_MIN}자 이상이어야 해요."
        if (n > PASSWORD_MAX) return "비밀번호는 ${PASSWORD_MAX}자 이하로 입력해 주세요."
        return null
    }

    /** 별명·가구 이름 같은 한 줄 텍스트. [label] 은 문구에 넣을 이름. */
    fun lineTextHint(input: String, label: String): String? {
        if (input.isEmpty()) return null
        val t = input.trim()
        if (t.isEmpty()) return "${label}${ValidationErrorMessages.josa(label, "을", "를")} 입력해 주세요."
        if (hasControlChar(t)) return CONTROL_CHAR_HINT
        if (codePoints(t) > LINE_TEXT_MAX) {
            return "${label}${ValidationErrorMessages.josa(label, "은", "는")} ${LINE_TEXT_MAX}자 이하로 입력해 주세요."
        }
        return null
    }

    fun registrationCodeHint(input: String): String? {
        if (codePoints(input.trim()) > REGISTRATION_CODE_MAX) {
            return "가족 등록코드는 ${REGISTRATION_CODE_MAX}자 이하로 입력해 주세요."
        }
        return null
    }

    /** 한 줄 텍스트가 서버에서 받아들여지는지(비어 있지 않음 포함). */
    fun isValidLineText(input: String): Boolean =
        input.trim().isNotEmpty() && lineTextHint(input, "이름") == null

    fun canRegister(username: String, password: String, nickname: String, registrationCode: String): Boolean =
        username.isNotBlank() && usernameHint(username) == null &&
            password.isNotEmpty() && passwordHint(password) == null &&
            isValidLineText(nickname) &&
            registrationCode.isNotBlank() && registrationCodeHint(registrationCode) == null

    /** 입력을 [max] 코드 포인트까지만 받는다(이모지 등 서로게이트 쌍을 자르지 않음). */
    fun limitCodePoints(input: String, max: Int = LINE_TEXT_MAX): String {
        if (codePoints(input) <= max) return input
        return input.substring(0, input.offsetByCodePoints(0, max))
    }
}

/**
 * Phase 111: 가구 만들기·참여는 성공했는데 뒤이은 사용자 정보 조회(`/users/me`)가 실패한 경우.
 * 실패 문구(`가구 생성 실패`) 대신 부드러운 안내를 보이고, 만든·참여한 가구는 선택된 채로 목록에 넣어 둔다.
 */
object HouseholdSetupFollowUp {
    const val CREATED_REFRESH_PENDING = "우리집을 만들었어요. 정보는 잠시 후 다시 불러올게요."
    const val JOINED_REFRESH_PENDING = "우리집에 참여했어요. 정보는 잠시 후 다시 불러올게요."

    fun message(isJoin: Boolean): String = if (isJoin) JOINED_REFRESH_PENDING else CREATED_REFRESH_PENDING

    /** 지금 목록에 [household] 를 넣는다(같은 id 가 있으면 새 값으로 바꿈). */
    fun withHousehold(current: List<HouseholdInfo>, household: HouseholdInfo): List<HouseholdInfo> =
        if (current.any { it.id == household.id }) {
            current.map { if (it.id == household.id) household else it }
        } else {
            current + household
        }
}
