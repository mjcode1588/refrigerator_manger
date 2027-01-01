package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuPreferences
import com.fridge.manager.domain.model.RecommendedMenu
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// ---------------------------------------------------------------------------------------------
// 1) 못 먹는 재료 — 목록 정리·검증·바뀜 확인·마지막 수정 날짜
// ---------------------------------------------------------------------------------------------

/**
 * Phase 149: 설정 → `못 먹는 재료` 화면 규칙. 서버(Phase 145 `PUT /menu-preferences`)와 같게 정리한다 —
 * 앞뒤 공백 제거, 빈 값 버림, 대소문자 무시 중복 제거(처음 것 유지), 정리 뒤 최대 [MAX_ITEMS]개, 각 [MAX_LENGTH]자, 한 줄.
 */
object AvoidIngredients {
    const val MAX_ITEMS = 20
    const val MAX_LENGTH = 50

    const val TITLE = "못 먹는 재료"
    const val INFO_TEXT = "알레르기나 싫어하는 재료를 적어 두면 AI 메뉴 추천에서 빼요. 가족 모두에게 같이 적용돼요."
    const val INPUT_PLACEHOLDER = "재료 이름 (예: 새우)"
    const val EXAMPLES_TITLE = "자주 쓰는 예시"
    const val TOO_MANY_MESSAGE = "최대 20개까지 적을 수 있어요"
    const val TOO_LONG_MESSAGE = "재료 이름은 50자 이하로 적어 주세요"
    const val DUPLICATE_MESSAGE = "이미 적은 재료예요"
    const val LOAD_FAILED_MESSAGE = "못 먹는 재료를 불러오지 못했어요."
    const val SAVE_FAILED_MESSAGE = "저장하지 못했어요. 적은 내용은 그대로 있어요."
    const val SAVED_MESSAGE = "못 먹는 재료를 저장했어요"
    const val LEAVE_CONFIRM_TITLE = "저장하지 않고 나갈까요?"

    /** 예시 칩(실제 재료 이름). 이미 적은 것은 숨긴다([visibleExamples]). */
    val EXAMPLES = listOf("새우", "게", "땅콩", "호두", "우유", "밀가루", "돼지고기")

    private val KST: ZoneId = ZoneId.of("Asia/Seoul")

    /** 비교 키(대소문자 무시). */
    fun key(name: String): String = name.trim().lowercase(Locale.ROOT)

    /** 서버와 같은 정리(줄 수·길이 검사는 [validate]). */
    fun normalize(list: List<String>): List<String> {
        val seen = HashSet<String>()
        return list.map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { seen.add(key(it)) }
    }

    /** 저장 전 검사. 문제가 없으면 `null`, 있으면 화면 문구. */
    fun validate(list: List<String>): String? {
        val cleaned = normalize(list)
        return when {
            cleaned.size > MAX_ITEMS -> TOO_MANY_MESSAGE
            cleaned.any { it.length > MAX_LENGTH || it.contains('\n') || it.contains('\r') } -> TOO_LONG_MESSAGE
            else -> null
        }
    }

    /** 입력 칸 값을 한 줄로(붙여넣은 줄바꿈은 공백으로). */
    fun singleLine(input: String): String = input.replace('\r', ' ').replace('\n', ' ')

    data class AddResult(val list: List<String>, val added: Boolean, val message: String?)

    /** 입력 하나를 더한다. 비었으면 그대로(문구 없음), 이미 있으면·너무 길면·가득 찼으면 문구. */
    fun add(current: List<String>, input: String): AddResult {
        val name = singleLine(input).trim()
        if (name.isEmpty()) return AddResult(current, added = false, message = null)
        if (name.length > MAX_LENGTH) return AddResult(current, added = false, message = TOO_LONG_MESSAGE)
        if (current.any { key(it) == key(name) }) return AddResult(current, added = false, message = DUPLICATE_MESSAGE)
        if (normalize(current).size >= MAX_ITEMS) return AddResult(current, added = false, message = TOO_MANY_MESSAGE)
        return AddResult(current + name, added = true, message = null)
    }

    fun remove(current: List<String>, name: String): List<String> = current.filterNot { key(it) == key(name) }

    /** 아직 적지 않은 예시만. */
    fun visibleExamples(current: List<String>): List<String> {
        val keys = current.map { key(it) }.toSet()
        return EXAMPLES.filter { key(it) !in keys }
    }

    /** `N / 20개`. */
    fun countCaption(current: List<String>): String = "${normalize(current).size} / ${MAX_ITEMS}개"

    /** 저장된 값과 다른지(정리한 목록·순서 기준). 저장된 값을 아직 모르면 `false`. */
    fun isChanged(draft: List<String>, saved: List<String>?): Boolean =
        saved != null && normalize(draft) != normalize(saved)

    /** `저장` 버튼 — 바뀌었고 저장 중이 아닐 때만. */
    fun canSave(draft: List<String>, saved: List<String>?, isSaving: Boolean): Boolean =
        !isSaving && isChanged(draft, saved)

    /** `마지막 수정: 12월 18일`(KST). 시각이 없거나 읽지 못하면 `null`(줄 숨김). */
    fun lastUpdatedText(updatedAt: String?): String? {
        val raw = updatedAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val instant = runCatching { Instant.parse(raw) }.getOrNull() ?: return null
        val date = instant.atZone(KST).toLocalDate()
        return "마지막 수정: ${date.monthValue}월 ${date.dayOfMonth}일"
    }

    /** 회전·프로세스 종료 저장용(재료 이름은 한 줄이라 줄바꿈으로 잇는다). */
    fun encode(list: List<String>): String = list.joinToString("\n")

    fun decode(raw: String): List<String> = if (raw.isEmpty()) emptyList() else raw.split('\n')
}

/**
 * Phase 149: 추천 조건 창의 못 먹는 재료 한 줄. 1개 이상이면 `못 먹는 재료 N개 적용 중`, 0개(또는 아직 모름)면 `못 먹는 재료 설정`.
 */
object AvoidIngredientsConditionLine {
    const val EMPTY_LABEL = "못 먹는 재료 설정"

    fun text(count: Int?): String = if (count != null && count > 0) "못 먹는 재료 ${count}개 적용 중" else EMPTY_LABEL
}

/**
 * Phase 149: 뷰모델이 가구별로 들고 있는 못 먹는 재료 상태.
 * [saved] 는 서버에서 받은(또는 저장에 성공한) 값, [saveSeq] 는 저장에 성공할 때마다 1씩 늘어 화면이 편집 내용을 서버 값으로 맞춘다.
 */
data class AvoidIngredientsState(
    val householdId: Long? = null,
    val saved: MenuPreferences? = null,
    val isLoading: Boolean = false,
    val loadError: String? = null,
    val isSaving: Boolean = false,
    val saveError: String? = null,
    val saveSeq: Long = 0,
) {
    /** 지금 가구의 값만(다른 가구 값은 보이지 않음). */
    fun savedFor(householdId: Long?): MenuPreferences? = saved?.takeIf { householdId != null && this.householdId == householdId }
}

// ---------------------------------------------------------------------------------------------
// 2) 요리했어요 서버 기록
// ---------------------------------------------------------------------------------------------

/** Phase 149: 어떤 추천의 몇 번째(서버 `menus` 위치, 0부터) 메뉴인지. */
data class CookedMenuRef(val recommendationId: Long, val menuIndex: Int)

/** Phase 149: 한 번의 `이 메뉴로 요리했어요` 처리에 쓰는 기록 요청(중복 방지 키는 처리 하나에 한 번 만든다). */
data class CookedMenuRecordRequest(
    val ref: CookedMenuRef,
    val idempotencyKey: String,
    // Phase 272: 화면에서 본 메뉴 제목(`expected_title`) — 모르면 보내지 않는다
    val expectedTitle: String? = null,
) {
    companion object {
        fun create(ref: CookedMenuRef, expectedTitle: String? = null, newKey: () -> String = IdempotencyKeys::newKey) =
            CookedMenuRecordRequest(ref, newKey(), expectedTitle)
    }
}

/**
 * Phase 149: 서버 기록은 재료 처리와 별개다. 실패해도 안내하지 않고 한 번만 다시 보낸 뒤 포기한다(기록만 남김).
 * 추천·메뉴가 없거나(`404`) 성공 추천이 아니면(`400`) 다시 보내도 같으니 바로 포기한다.
 */
object CookedMenuRecordPolicy {
    const val MAX_ATTEMPTS = 2
    const val RETRY_DELAY_MS = 1_500L

    /** [attempt](0부터) 번째 시도가 실패했을 때 한 번 더 보낼지. [httpCode] 는 HTTP 오류면 코드, 연결 오류면 `null`. */
    fun shouldRetry(attempt: Int, httpCode: Int?): Boolean {
        if (attempt + 1 >= MAX_ATTEMPTS) return false
        if (httpCode == null) return true
        return httpCode >= 500 || httpCode == 408 || httpCode == 409 || httpCode == 429
    }
}

/**
 * Phase 149: 서버 `menus` 배열 위치. 화면은 서버 순서 그대로 보이지만, 정렬된 목록을 넘겨도 서버 위치를 쓰도록
 * 같은 객체를 서버 목록에서 찾는다(없으면 `null` — 기록하지 않음).
 */
object CookedMenuIndex {
    fun serverIndexOf(serverMenus: List<RecommendedMenu>, menu: RecommendedMenu): Int? {
        val byIdentity = serverMenus.indexOfFirst { it === menu }
        if (byIdentity >= 0) return byIdentity
        val byValue = serverMenus.indexOf(menu)
        return byValue.takeIf { it >= 0 }
    }
}

// ---------------------------------------------------------------------------------------------
// 3) 서버 추천 이유 우선
// ---------------------------------------------------------------------------------------------

/** Phase 149: 메뉴 `reason_line`(Phase 145)이 있으면 그 값, 없으면(옛 결과) Phase 143·147 규칙으로 만든 줄. */
object MenuReasonText {
    fun choose(serverReason: String?, fallback: () -> String?): String? =
        serverReason?.trim()?.takeIf { it.isNotEmpty() } ?: fallback()

    fun of(menu: RecommendedMenu, inventory: List<ReasonInventoryItem>): String? =
        choose(menu.reasonLine) { MenuReasonLine.build(menu, inventory) }
}
