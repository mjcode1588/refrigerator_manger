package com.fridge.manager.ui.main

import com.fridge.manager.domain.model.MenuCandidate
import com.fridge.manager.domain.model.MenuRecommendation

/**
 * Phase 270: 펼친 메뉴 카드의 `이 메뉴 말고 다른 요리로`. AI를 쓰지 않고 서버가 요리 목록에서 그 자리만 바꿔 준다
 * (하루 추천 횟수는 줄지 않는다. Phase 272: 서버는 바꾼 메뉴를 `별로예요`로 기록하지 않는다 — 평가는 그대로 둔다).
 */
object MenuReplace {
    const val BUTTON_LABEL = "이 메뉴 말고 다른 요리로"
    const val CAPTION = "AI를 쓰지 않고 바로 바꿔요. 오늘 횟수는 줄지 않아요."
    const val BUSY_LABEL = "바꾸는 중이에요…"
    const val FAILED_MESSAGE = "다른 요리로 바꾸지 못했어요. 잠시 후 다시 시도해 주세요."

    const val CODE_LIMIT_REACHED = "MENU_REPLACE_LIMIT_REACHED"
    const val CODE_NO_REPLACEMENT = "NO_REPLACEMENT"
    const val CODE_CONFLICT = "MENU_REPLACE_CONFLICT"
    const val CODE_NOT_SUCCEEDED = "MENU_RECOMMENDATION_NOT_SUCCEEDED"
    const val CODE_RECOMMENDATION_NOT_FOUND = "MENU_RECOMMENDATION_NOT_FOUND"
    const val CODE_MENU_NOT_FOUND = "MENU_NOT_FOUND"

    const val LIMIT_REACHED_MESSAGE = "이 추천에서는 더 바꿀 수 없어요. 새로 추천받아 주세요."
    const val NO_REPLACEMENT_MESSAGE = "바꿀 만한 다른 요리를 찾지 못했어요."
    const val CONFLICT_MESSAGE = "다른 변경과 겹쳤어요. 잠시 후 다시 시도해 주세요."
    const val GONE_MESSAGE = "이 추천을 찾지 못했어요. 목록을 새로 받아 올게요."

    /** `MENU_REPLACE_CONFLICT` 는 한 번만, 이만큼 쉬고 다시 보낸다. */
    const val CONFLICT_RETRY_DELAY_MS = 400L
    const val MAX_ATTEMPTS = 2

    fun successMessage(newTitle: String): String = "다른 요리로 바꿨어요: $newTitle"

    /** 서버 문구가 없을 때 쓰는 글(서버 문구가 있으면 그 글이 먼저). */
    fun fallbackMessage(code: String?): String = when (code) {
        CODE_LIMIT_REACHED -> LIMIT_REACHED_MESSAGE
        CODE_NO_REPLACEMENT -> NO_REPLACEMENT_MESSAGE
        CODE_CONFLICT -> CONFLICT_MESSAGE
        CODE_RECOMMENDATION_NOT_FOUND, CODE_MENU_NOT_FOUND -> GONE_MESSAGE
        else -> FAILED_MESSAGE
    }

    /** [attempt] 는 1부터. 겹침(`MENU_REPLACE_CONFLICT`)이고 첫 시도일 때만 다시 보낸다. */
    fun shouldRetry(code: String?, attempt: Int): Boolean = code == CODE_CONFLICT && attempt < MAX_ATTEMPTS

    /** 추천·메뉴가 없어졌다는 오류면 목록을 새로 받는다. */
    fun shouldRefreshList(code: String?): Boolean =
        code == CODE_RECOMMENDATION_NOT_FOUND || code == CODE_MENU_NOT_FOUND || code == CODE_NOT_SUCCEEDED

    /** 서버 위치를 아는 메뉴만 바꿀 수 있다. */
    fun isSupported(ref: CookedMenuRef): Boolean = ref.recommendationId > 0 && ref.menuIndex >= 0

    enum class ButtonState { HIDDEN, ENABLED, BUSY, DISABLED }

    /**
     * 버튼 상태. 위치를 모르는 메뉴거나 추천 전체를 만드는 중이면 숨기고, 바꾸는 중이면 진행 표시,
     * 더 바꿀 수 없다고 서버가 알린 카드는 꺼 둔다.
     */
    fun buttonState(ref: CookedMenuRef, state: MenuReplaceState, isGenerating: Boolean): ButtonState = when {
        !isSupported(ref) || isGenerating -> ButtonState.HIDDEN
        ref in state.inFlight -> ButtonState.BUSY
        state.isBlocked(ref) -> ButtonState.DISABLED
        else -> ButtonState.ENABLED
    }

    /**
     * Phase 272: 응답은 서버의 지금 값이므로 같은 번호의 추천을 응답 전체로 바꾼다(그사이 다른 사람이 바꾼 다른 자리도 함께 반영).
     * [menuIndex] 는 쓰지 않는다(예전 호출 모양 유지).
     */
    @Suppress("UNUSED_PARAMETER")
    fun swapSlot(held: List<MenuRecommendation>, response: MenuRecommendation, menuIndex: Int = -1): List<MenuRecommendation> =
        held.map { rec -> if (rec.id == response.id) response else rec }

    /** Phase 272: 들고 있던 추천과 응답을 견줘 제목이 달라진(또는 없어진) 자리들 — 그 자리의 화면 평가 값을 버린다. */
    fun changedSlots(held: List<MenuRecommendation>, response: MenuRecommendation): List<Int> {
        val before = held.firstOrNull { it.id == response.id }?.menus ?: return emptyList()
        return before.indices.filter { i -> before[i].title != response.menus.getOrNull(i)?.title }
    }
}

/**
 * Phase 270: 메뉴 바꾸기 상태(뷰모델이 들고 있다).
 * - [inFlight]: 지금 바꾸는 중인 카드(추천 번호 + 서버 위치). 같은 카드를 또 누르면 무시한다.
 * - [limitReached]: `MENU_REPLACE_LIMIT_REACHED` 를 받은 추천 번호 — 그 추천의 모든 카드 버튼을 끈다.
 * - [noReplacement]: `NO_REPLACEMENT` 를 받은 카드(추천 번호 + 서버 위치).
 * 새 추천은 번호가 달라 자연히 다시 켜진다. 가구 전환·로그아웃 때 비운다.
 */
data class MenuReplaceState(
    val inFlight: Set<CookedMenuRef> = emptySet(),
    val limitReached: Set<Long> = emptySet(),
    val noReplacement: Set<CookedMenuRef> = emptySet(),
) {
    fun isBlocked(ref: CookedMenuRef): Boolean = ref.recommendationId in limitReached || ref in noReplacement

    /** 시작할 수 있으면 [inFlight] 에 넣은 새 상태, 아니면(이미 진행 중·막힘·위치 모름) `null`. */
    fun start(ref: CookedMenuRef): MenuReplaceState? =
        if (!MenuReplace.isSupported(ref) || ref in inFlight || isBlocked(ref)) null else copy(inFlight = inFlight + ref)

    /** 성공: 진행 표시만 내린다. */
    fun succeeded(ref: CookedMenuRef): MenuReplaceState = copy(inFlight = inFlight - ref)

    /** 실패: 진행 표시를 내리고, 더 바꿀 수 없다는 코드면 그 카드(또는 추천)를 꺼 둔다. */
    fun failed(ref: CookedMenuRef, code: String?): MenuReplaceState = when (code) {
        MenuReplace.CODE_LIMIT_REACHED -> copy(inFlight = inFlight - ref, limitReached = limitReached + ref.recommendationId)
        MenuReplace.CODE_NO_REPLACEMENT -> copy(inFlight = inFlight - ref, noReplacement = noReplacement + ref)
        else -> copy(inFlight = inFlight - ref)
    }
}

/**
 * Phase 270: `냉장고 재료로 만들 수 있는 요리` — AI 없이 요리 후보에서 최대 3개를 골라 바로 메뉴를 만든다
 * (하루 AI 횟수와 무관, AI를 쓸 수 없을 때도 된다).
 */
object CatalogPick {
    const val TITLE = "냉장고 재료로 만들 수 있는 요리"
    const val EXPLANATION = "AI 없이 바로 고를 수 있어요. 최대 3개까지 골라 주세요."
    const val LOADING = "불러오는 중이에요…"
    const val EMPTY = "지금 재료로 바로 만들 만한 요리를 찾지 못했어요."
    const val LOAD_FAILED = "요리 후보를 불러오지 못했어요."
    const val RELOAD_LABEL = "다시 불러오기"
    const val LIMIT_HINT = "3개까지 고를 수 있어요"
    const val CREATING_LABEL = "메뉴를 만들고 있어요…"
    const val SUCCESS_MESSAGE = "고른 요리로 메뉴를 만들었어요"
    const val CREATE_FAILED = "메뉴를 만들지 못했어요. 잠시 후 다시 시도해 주세요."
    const val UNKNOWN_TITLE_MESSAGE = "고른 요리가 지금 후보에 없어요. 후보를 새로 불러왔으니 다시 골라 주세요."
    const val DAILY_CAP_MESSAGE = "직접 고르기는 하루 20번까지 할 수 있어요. 내일 다시 이용해 주세요."
    const val EXPAND_DESCRIPTION = "펼치기"
    const val COLLAPSE_DESCRIPTION = "접기"

    const val CODE_DAILY_CAP = "CATALOG_DAILY_LIMIT_REACHED"
    const val MAX_SELECTED = 3

    const val NONE_SELECTED_LABEL = "요리를 골라 주세요"
    const val EXPANDED_STATE = "펼침"
    const val COLLAPSED_STATE = "접힘"
    const val TITLES_FIELD = "titles"

    /** Phase 272: 고른 것이 없으면 `요리를 골라 주세요`(꺼진 버튼). */
    fun buttonLabel(selectedCount: Int): String =
        if (selectedCount <= 0) NONE_SELECTED_LABEL else "고른 ${selectedCount}개로 메뉴 만들기"

    /** Phase 272: 칩을 누를 수 있는지 — 만드는 중이거나 오늘 횟수를 다 썼으면 고를 수 없다. */
    fun chipsEnabled(state: CatalogPickState): Boolean = !state.isCreating && !state.dailyCapReached

    /** 칩 글: `떡국 · 20분 · +떡`(시간을 모르면 빼고, 없는 주재료마다 `+이름`). */
    fun chipLabel(candidate: MenuCandidate): String = buildList {
        add(candidate.title)
        candidate.minutes?.let { add("${it}분") }
        if (candidate.missingMain.isNotEmpty()) add(candidate.missingMain.joinToString(" ") { "+$it" })
    }.joinToString(" · ")

    /** 읽어 주는 글: `떡국, 20분, 떡 필요`. */
    fun chipDescription(candidate: MenuCandidate): String = buildList {
        add(candidate.title)
        candidate.minutes?.let { add("${it}분") }
        if (candidate.missingMain.isNotEmpty()) add("${candidate.missingMain.joinToString(", ")} 필요")
    }.joinToString(", ")

    data class Toggle(val selected: List<String>, val limitHit: Boolean)

    /** 칩을 눌렀을 때: 고른 것이면 빼고, 아니면 넣는다. 이미 3개면 넣지 않고 [Toggle.limitHit]. */
    fun toggle(selected: List<String>, title: String): Toggle = when {
        title in selected -> Toggle(selected - title, limitHit = false)
        selected.size >= MAX_SELECTED -> Toggle(selected, limitHit = true)
        else -> Toggle(selected + title, limitHit = false)
    }

    /** 후보를 새로 받았으면 후보에 없는 선택은 버린다. */
    fun prune(selected: List<String>, candidates: List<MenuCandidate>): List<String> {
        val titles = candidates.mapTo(HashSet()) { it.title }
        return selected.filter { it in titles }
    }

    /**
     * AI 추천을 지금 쓸 수 있는지 — 쓸 수 있으면 이 구역은 접어 두고, 쓸 수 없으면(잠시 쉼·하루 횟수 끝·무료 한도 소진·
     * 준비 안 됨) 펼쳐 둔다. 상태를 아직 모르면([statusKnown] 이 `false`) 쓸 수 있다고 본다.
     */
    fun isAiUsable(
        temporarilyDisabled: Boolean,
        statusKnown: Boolean,
        apiKeyConfigured: Boolean,
        dailyLimitReached: Boolean,
        hasActiveProvider: Boolean,
        freeQuotaExhausted: Boolean,
    ): Boolean = !temporarilyDisabled && !freeQuotaExhausted &&
        (!statusKnown || (apiKeyConfigured && !dailyLimitReached && hasActiveProvider))

    /** 펼침: 사용자가 직접 접거나 편 값이 먼저, 없으면 AI를 쓸 수 없을 때만 펼친다. */
    fun isExpanded(userChoice: Boolean?, aiUsable: Boolean): Boolean = userChoice ?: !aiUsable

    fun canCreate(state: CatalogPickState, isGeneratingMenu: Boolean): Boolean =
        state.selected.isNotEmpty() && !state.isCreating && !state.isLoading && !state.dailyCapReached && !isGeneratingMenu

    /** 만들기 실패 뒤 할 일. */
    sealed interface CreateFailure {
        /** `422` 이고 검증 오류가 `titles` 를 가리킨다 — 후보가 바뀌었다: 후보를 새로 받고 구역 안에 알린다. */
        data object RefreshCandidates : CreateFailure

        /** `429 CATALOG_DAILY_LIMIT_REACHED` — 오늘은 버튼을 끈다. */
        data object DailyCap : CreateFailure

        /** 그 밖 — 알림으로 알린다. */
        data object Other : CreateFailure
    }

    /**
     * Phase 272: [titlesInvalid] 는 검증 오류 본문의 `loc` 에 `titles` 가 있는지. 그 밖의 `422`
     * (`IDEMPOTENCY_KEY_REUSED` 등)는 후보 문제가 아니므로 보통 오류로 알린다.
     */
    fun createFailure(httpCode: Int?, errorCode: String?, titlesInvalid: Boolean = false): CreateFailure = when {
        errorCode == CODE_DAILY_CAP -> CreateFailure.DailyCap
        httpCode == 422 && titlesInvalid -> CreateFailure.RefreshCandidates
        else -> CreateFailure.Other
    }
}

/**
 * Phase 270: 요리 후보 고르기 상태(뷰모델). [candidates] 가 `null` 이면 아직 받지 않았다.
 * [conditions] 는 후보를 받을 때 쓴 조건(냉장고 재료만·최대 조리 시간) — 만들기 요청에 같은 값을 보낸다.
 */
data class CatalogPickState(
    val candidates: List<MenuCandidate>? = null,
    val conditions: CatalogPickConditions? = null,
    val isLoading: Boolean = false,
    val loadError: String? = null,
    val selected: List<String> = emptyList(),
    val limitHint: Boolean = false,
    val isCreating: Boolean = false,
    val inlineMessage: String? = null,
    val dailyCapReached: Boolean = false,
)

data class CatalogPickConditions(val fridgeOnly: Boolean, val maxCookMinutes: Int?)
