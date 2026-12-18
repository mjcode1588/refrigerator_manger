package com.fridge.manager.ui.main

/** Phase 156: 가족 구성원 한 줄(서버 `GET /households/{id}/members` 순서 = 들어온 순서). */
data class HouseholdMember(
    val userId: Long,
    val nickname: String,
    val role: String,
)

/** Phase 156: 구성원 동작 종류(확인 창·진행 중 표시). */
enum class MemberAction { TRANSFER_OWNER, REMOVE, LEAVE }

/**
 * Phase 156: 가족 구성원 화면 상태. [householdId] 가 지금 가구와 다르면 쓰지 않는다.
 * [busyAction] 이 있으면 다른 동작을 막는다(연타·동시 요청 방지). [actionError] 는 화면 안 문구.
 */
data class HouseholdMembersState(
    val householdId: Long? = null,
    val members: List<HouseholdMember>? = null,
    val myUserId: Long? = null,
    val isLoading: Boolean = false,
    val loadError: String? = null,
    val busyAction: MemberAction? = null,
    val busyTargetUserId: Long? = null,
    val actionError: String? = null,
) {
    fun membersFor(householdId: Long?): List<HouseholdMember>? =
        members.takeIf { householdId != null && this.householdId == householdId }

    val isBusy: Boolean get() = busyAction != null
}

/** Phase 156: 구성원 화면 규칙 — 방장 판단·메뉴 보이기·표시 문구. */
object HouseholdMemberRules {
    const val TITLE = "가족 구성원"
    const val OWNER_LABEL = "방장"
    const val MEMBER_LABEL = "구성원"
    const val MENU_TRANSFER = "방장 넘기기"
    const val MENU_REMOVE = "내보내기"
    const val INVITE_BUTTON = "초대 코드 만들기"
    const val LEAVE_BUTTON = "이 가구에서 나가기"
    const val LEAVE_CAPTION = "방장은 다른 구성원에게 방장을 넘긴 뒤 나갈 수 있어요."
    const val LOAD_FAILED_MESSAGE = "구성원 목록을 불러오지 못했어요."

    fun isOwner(role: String?): Boolean = HouseholdRolePolicy.isOwner(role)

    /** 보는 사람이 방장인지 — 목록에서 내 줄의 역할로 판단(설정 화면 역할이 늦게 바뀌어도 서버 목록 기준). */
    fun viewerIsOwner(members: List<HouseholdMember>, myUserId: Long?): Boolean =
        myUserId != null && members.any { it.userId == myUserId && isOwner(it.role) }

    /** `⋮` 메뉴는 방장에게만, 내 줄이 아닌 다른 구성원 줄에만. */
    fun showMenu(member: HouseholdMember, members: List<HouseholdMember>, myUserId: Long?): Boolean =
        member.userId != myUserId && viewerIsOwner(members, myUserId)

    fun displayName(member: HouseholdMember, myUserId: Long?): String {
        val name = member.nickname.ifBlank { "이름 없음" }
        return if (member.userId == myUserId) "$name (나)" else name
    }

    fun roleLabel(role: String?): String = if (isOwner(role)) OWNER_LABEL else MEMBER_LABEL

    /** 아바타 글자 — 별명 첫 글자(이모지·한글 결합 문자도 깨지지 않게 코드 포인트 단위). */
    fun initial(nickname: String): String {
        val trimmed = nickname.trim()
        if (trimmed.isEmpty()) return "?"
        val end = trimmed.offsetByCodePoints(0, 1)
        return trimmed.substring(0, end)
    }

    fun headerText(householdName: String, count: Int): String = "$householdName · 구성원 ${count}명"

    /** 방장이 혼자 남지 않은 가구에서 나가려 하면 서버가 거절한다 — 앱에서도 미리 알 수 있으면 안내한다. */
    fun leaveBlockedForLastOwner(members: List<HouseholdMember>, myUserId: Long?): Boolean {
        if (!viewerIsOwner(members, myUserId)) return false
        val otherOwners = members.count { it.userId != myUserId && isOwner(it.role) }
        val others = members.count { it.userId != myUserId }
        return otherOwners == 0 && others > 0
    }
}

/** Phase 156: 확인 창 문구. */
object MemberConfirmTexts {
    fun transfer(nickname: String): String = "${nickname}님에게 방장을 넘길까요? 나는 구성원이 돼요."
    fun remove(nickname: String): String = "${nickname}님을 이 가구에서 내보낼까요?"
    const val LEAVE = "이 가구에서 나갈까요? 냉장고 목록을 더 볼 수 없어요."

    fun confirmLabel(action: MemberAction): String = when (action) {
        MemberAction.TRANSFER_OWNER -> "넘기기"
        MemberAction.REMOVE -> "내보내기"
        MemberAction.LEAVE -> "나가기"
    }

    fun text(action: MemberAction, nickname: String): String = when (action) {
        MemberAction.TRANSFER_OWNER -> transfer(nickname)
        MemberAction.REMOVE -> remove(nickname)
        MemberAction.LEAVE -> LEAVE
    }
}

/** Phase 156: 구성원 동작 결과·오류 문구. */
object MemberActionMessages {
    const val LAST_OWNER_CANNOT_LEAVE = "방장을 먼저 다른 구성원에게 넘겨 주세요."
    const val NOT_OWNER = "방장만 할 수 있어요. 목록을 새로 받았어요."
    const val MEMBER_GONE = "이미 가구에 없는 구성원이에요. 목록을 새로 받았어요."
    const val TRANSFERRED = "방장을 넘겼어요."
    const val LEFT_SWITCHED = "이 가구에서 나갔어요. 다른 가구로 바꿨어요."
    const val LEFT_NO_HOUSEHOLD = "이 가구에서 나갔어요."

    fun removed(nickname: String): String = "${nickname}님을 내보냈어요."

    fun failedFallback(action: MemberAction): String = when (action) {
        MemberAction.TRANSFER_OWNER -> "방장을 넘기지 못했어요."
        MemberAction.REMOVE -> "구성원을 내보내지 못했어요."
        MemberAction.LEAVE -> "가구에서 나가지 못했어요."
    }

    /** 서버 오류 코드·상태를 앱 문구로. `null` 이면 공통 오류 문구([NetworkErrorMessages])를 쓴다. */
    fun forError(code: String?, httpStatus: Int?): String? = when {
        code == "LAST_OWNER_CANNOT_LEAVE" -> LAST_OWNER_CANNOT_LEAVE
        code == "MEMBER_NOT_FOUND" || httpStatus == 404 -> MEMBER_GONE
        httpStatus == 403 -> NOT_OWNER
        else -> null
    }

    /** 오류 뒤 목록을 다시 받아야 하는지(권한·구성원이 바뀌었을 수 있음). */
    fun shouldReload(code: String?, httpStatus: Int?): Boolean =
        code == "MEMBER_NOT_FOUND" || httpStatus == 404 || httpStatus == 403
}

/**
 * Phase 156: 비밀번호 바꾸기 시트 상태. 입력은 뷰모델이 메모리에만 들고 있어 회전에는 남고, 프로세스가 끝나면
 * 사라진다(비밀번호를 저장 상태 `Bundle` 에 넣지 않으려고 `rememberSaveable` 을 쓰지 않음).
 */
data class PasswordChangeState(
    val isOpen: Boolean = false,
    val current: String = "",
    val newPassword: String = "",
    val confirm: String = "",
    val isSubmitting: Boolean = false,
    val error: String? = null,
)

/** Phase 156: 비밀번호 바꾸기 입력 규칙·오류 문구(서버 가입 규칙과 같음: 8~128자, 공백만은 안 됨). */
object PasswordChangeRules {
    const val MIN_CHARS = 8
    const val MAX_CHARS = 128
    const val TITLE = "비밀번호 바꾸기"
    const val CURRENT_LABEL = "지금 비밀번호"
    const val NEW_LABEL = "새 비밀번호"
    const val NEW_HELPER = "8자 이상"
    const val CONFIRM_LABEL = "새 비밀번호 한 번 더"
    const val CAPTION = "바꾸면 다른 기기에서는 다시 로그인해야 해요."
    const val SUCCESS = "비밀번호를 바꿨어요"

    const val CURRENT_EMPTY = "지금 비밀번호를 입력해 주세요"
    const val TOO_SHORT = "새 비밀번호는 8자 이상이어야 해요"
    const val TOO_LONG = "새 비밀번호는 128자 이하여야 해요"
    const val BLANK = "공백만으로는 비밀번호를 만들 수 없어요"
    const val MISMATCH = "새 비밀번호가 서로 달라요"
    const val SAME_AS_CURRENT = "지금 비밀번호와 다른 비밀번호를 써 주세요"
    const val WRONG_CURRENT = "지금 비밀번호가 맞지 않아요"
    const val NOT_PASSWORD_ACCOUNT = "이 계정은 비밀번호로 로그인하지 않아요"
    const val FAILED = "비밀번호를 바꾸지 못했어요"

    private fun length(text: String): Int = text.codePointCount(0, text.length)

    /** 보내기 전 검사. 문제가 없으면 `null`. */
    fun validate(current: String, newPassword: String, confirm: String): String? = when {
        current.isEmpty() -> CURRENT_EMPTY
        length(current) > MAX_CHARS -> WRONG_CURRENT
        length(newPassword) < MIN_CHARS -> TOO_SHORT
        length(newPassword) > MAX_CHARS -> TOO_LONG
        newPassword.isBlank() -> BLANK
        newPassword != confirm -> MISMATCH
        newPassword == current -> SAME_AS_CURRENT
        else -> null
    }

    fun canSubmit(state: PasswordChangeState): Boolean =
        !state.isSubmitting && state.current.isNotEmpty() && state.newPassword.isNotEmpty() && state.confirm.isNotEmpty()

    /** 서버 오류를 화면 문구로. 모르는 오류는 `null`(공통 문구 사용). */
    fun forError(code: String?, serverMessage: String?): String? = when (code) {
        "INVALID_CURRENT_PASSWORD" -> WRONG_CURRENT
        "PASSWORD_UNCHANGED" -> SAME_AS_CURRENT
        "PASSWORD_NOT_SET" -> NOT_PASSWORD_ACCOUNT
        "INVALID_PASSWORD" -> BLANK
        // Phase 157: 동시에 바뀌어 반영되지 않음 — 다시 시도하면 된다
        PasswordChangeErrors.CONFLICT_CODE -> PasswordChangeErrors.CONFLICT_MESSAGE
        // 잠금 문구에는 남은 분이 들어 있다(`로그인 시도가 너무 많습니다. N분 후…`)
        "ACCOUNT_LOCKED" -> serverMessage?.takeIf { it.isNotBlank() }
        else -> null
    }
}
