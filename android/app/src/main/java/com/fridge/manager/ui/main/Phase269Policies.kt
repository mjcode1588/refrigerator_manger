package com.fridge.manager.ui.main

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.fridge.manager.domain.model.AiMenuStatus
import com.fridge.manager.domain.model.MenuRating

/**
 * Phase 269: 대신 고른(요리 목록) 메뉴 표시. [MenuCatalogFallback.isFallback] 인 카드에만 붙인다.
 * 접힌 카드에는 종류 라벨 옆 알약, 펼친 카드에는 설명 바로 아래 한 줄.
 */
object CatalogMenuMark {
    const val PILL_LABEL = "레시피에서 확인"
    const val PILL_DESCRIPTION = "대신 고른 메뉴, 분량과 만드는 법은 레시피에서 확인"
    const val EXPANDED_NOTE = "분량과 만드는 법은 아래 레시피에서 확인해 주세요."
}

/**
 * Phase 269: 추천 진행 단계 글. 서버·앱이 남기는 원래 글(`AI 메뉴 생성 중 (gpt-…)...`, `딥리서치 에이전트 실행 중...`)은
 * 상태에 그대로 두고, 화면에 보일 때만 쉬운 말로 바꾼다. 모델 이름 같은 꼬리말은 보이지 않는다.
 */
object MenuStageLabel {
    const val DEFAULT = "메뉴를 준비하고 있어요"
    const val ANALYZING = "냉장고 재료를 살펴보고 있어요"
    const val PICKING = "어울리는 요리를 고르고 있어요"
    const val RESEARCHING = "레시피를 찾아보고 있어요"
    const val CHECKING_PENDING = "진행 중인 추천을 확인하고 있어요"
    const val RECONNECTING = "연결이 잠깐 끊겼어요. 다시 확인하고 있어요"

    /** 경과 시간 아래 한 줄 */
    const val USUAL_DURATION = "보통 1분 안에 끝나요"

    private val RETRY_COUNT = Regex("""\((\d+)\s*/\s*(\d+)\)""")

    fun of(raw: String?): String {
        val text = raw?.trim().orEmpty()
        return when {
            text.isEmpty() -> DEFAULT
            text.startsWith("네트워크 재연결 중") -> {
                val count = RETRY_COUNT.find(text)
                if (count != null) "$RECONNECTING (${count.groupValues[1]}/${count.groupValues[2]})" else RECONNECTING
            }
            text.startsWith("진행 중인 추천 확인 중") -> CHECKING_PENDING
            text.startsWith("냉장고 재료 분석") -> ANALYZING
            text.startsWith("딥리서치") -> RESEARCHING
            // 앱이 서버 단계를 받기 전에 넣는 글 — 서버의 `AI 메뉴 생성 중 (모델)...`보다 먼저 본다
            text.startsWith("AI가 메뉴를 생성 중") -> DEFAULT
            text.contains("메뉴 생성 중") -> PICKING
            else -> DEFAULT
        }
    }
}

/**
 * Phase 269: 오늘 메뉴 화면 제목 옆 상태 칩. `AI 준비됨`은 보이지 않고(`null`), 열쇠가 없을 때는 `준비 중`,
 * 시험용 서버일 때만 `테스트 모드`.
 */
object MenuHeaderChip {
    enum class Tone { WARNING, NEUTRAL, OK }
    data class Chip(val text: String, val tone: Tone)

    const val TEST_MODE = "테스트 모드"
    const val NOT_READY = "준비 중"
    const val DONE_TODAY = "오늘 추천 완료"

    fun of(status: AiMenuStatus): Chip? = when {
        status.aiMenuMode.equals("stub", ignoreCase = true) -> Chip(TEST_MODE, Tone.WARNING)
        !status.apiKeyConfigured -> Chip(NOT_READY, Tone.NEUTRAL)
        status.isDailyLimitReached -> Chip(DONE_TODAY, Tone.NEUTRAL)
        status.dailyLimit > 0 -> Chip("오늘 ${status.remainingToday}/${status.dailyLimit}회", Tone.OK)
        else -> null
    }
}

/**
 * Phase 269: 오늘 메뉴 화면의 큰 추천 버튼 글. 추천 결과가 보이면 `다른 메뉴 추천받기`, 남은 횟수는
 * 조건 창 버튼([MenuGenerateGate.applyButtonLabel])과 같은 모양으로 붙인다.
 */
object MenuMainButtonLabel {
    const val FIRST = "메뉴 추천받기"
    const val AGAIN = "다른 메뉴 추천받기"

    fun text(hasRecommendation: Boolean, dailyLimit: Int?, remainingToday: Int?): String =
        if (hasRecommendation) MenuGenerateGate.applyButtonLabel(dailyLimit, remainingToday, base = AGAIN) else FIRST
}

/**
 * Phase 269: `이번만 뺄 재료`를 넣지 못했을 때 도움말 줄에 보이는 글(조건 창이 스낵바를 가려 창 안에 보여 준다).
 * 다음에 넣거나 입력을 고치면 지운다.
 */
object ExcludeOnceInlineError {
    const val DUPLICATE = "이미 넣은 재료예요"
    const val FULL = "20개까지 넣을 수 있어요"

    fun of(currentCount: Int): String = if (ExcludeOnceIngredients.canAdd(currentCount)) DUPLICATE else FULL
}

/**
 * Phase 269: 부족한 재료 체크 상태. 기본은 모두 체크이고 체크를 푼 이름만 저장한다(회전·스크롤 뒤에도 남음).
 */
object MissingSelection {
    val Saver: Saver<List<String>, Any> = listSaver(save = { ArrayList(it) }, restore = { it.toList() })

    fun isChecked(unchecked: List<String>, name: String): Boolean = name !in unchecked

    fun set(unchecked: List<String>, name: String, checked: Boolean): List<String> =
        if (checked) unchecked - name else if (name in unchecked) unchecked else unchecked + name

    fun uncheckAll(unchecked: List<String>, names: List<String>): List<String> = (unchecked + names).distinct()

    fun <T> selected(all: List<T>, unchecked: List<String>, nameOf: (T) -> String): List<T> =
        all.filter { nameOf(it) !in unchecked }
}

/**
 * Phase 269: 알림의 `다시 추천받기`를 눌렀을 때. 큰 추천 버튼과 같은 조건([MenuGenerateGate.canGenerate])일 때만
 * 시작하고, 막혀 있으면 까닭을 알린다(추천 중이면 아무것도 하지 않음).
 */
object RegenerateFromSnackbar {
    const val ACTION_LABEL = "다시 추천받기"
    const val PAUSED_MESSAGE = "지금은 AI 메뉴 추천을 잠시 쉬고 있어요."
    const val NO_PROVIDER_MESSAGE = "사용 가능한 무료 AI가 없어 추천을 시작할 수 없어요. 초기화 이후 다시 시도해 주세요."

    sealed interface Decision {
        data object Generate : Decision
        data object Ignore : Decision
        data class Blocked(val message: String) : Decision
    }

    fun dailyLimitMessage(dailyLimit: Int?): String =
        "오늘의 AI 메뉴 추천은 하루 ${dailyLimit ?: 0}회까지 이용할 수 있어요. 내일 0시에 초기화돼요."

    fun decide(
        temporarilyDisabled: Boolean,
        isGenerating: Boolean,
        dailyLimitReached: Boolean,
        hasActiveProvider: Boolean,
        activeItemCount: Int,
        dailyLimit: Int?,
    ): Decision = when {
        isGenerating -> Decision.Ignore
        temporarilyDisabled -> Decision.Blocked(PAUSED_MESSAGE)
        dailyLimitReached -> Decision.Blocked(dailyLimitMessage(dailyLimit))
        !hasActiveProvider -> Decision.Blocked(NO_PROVIDER_MESSAGE)
        activeItemCount <= 0 -> Decision.Blocked(MenuGenerateGate.EMPTY_FRIDGE_TITLE)
        else -> Decision.Generate
    }
}

/** Phase 269: 메뉴 알림에 붙는 동작. */
sealed interface MenuFollowUpAction {
    /** `다시 추천받기` — 지금 조건으로 추천을 시작한다. */
    data object Regenerate : MenuFollowUpAction

    /** `좋아요` — 그 메뉴를 좋아요로 평가한다. Phase 272: [title] 은 알림을 만들 때의 메뉴 제목(`expected_title` 로 보낸다). */
    data class Like(val ref: CookedMenuRef, val title: String? = null) : MenuFollowUpAction
}

/**
 * Phase 269: 동작이 붙은 메뉴 알림.
 * - `별로예요`를 저장하면 `다음 추천부터 덜 보여 드릴게요` + `다시 추천받기`.
 * - 요리 기록을 남기면 `요리 기록을 남겼어요. 맛은 어땠나요?` + `좋아요`(이미 좋아요한 메뉴면 묻지 않는다).
 */
data class MenuFollowUpPrompt(
    val id: Long,
    val message: String,
    val actionLabel: String,
    val action: MenuFollowUpAction,
    // Phase 272: 이 알림이 나온 메뉴 자리(그 자리가 다른 요리로 바뀌면 알림을 지운다)
    val sourceRef: CookedMenuRef? = null,
) {
    /** Phase 272: 이 알림이 [ref] 자리의 메뉴에서 나왔는지. */
    fun targets(ref: CookedMenuRef): Boolean = sourceRef == ref || (action as? MenuFollowUpAction.Like)?.ref == ref

    companion object {
        const val COOKED_MESSAGE = "요리 기록을 남겼어요. 맛은 어땠나요?"
        const val COOKED_ACTION_LABEL = "좋아요"

        /** 재료 처리까지 한 경우 — `재료 3개를 정리했어요. 맛은 어땠나요?`(정리한 개수를 알림에서 빼지 않는다). */
        fun cookedUsageMessage(usageMessage: String): String = "${usageMessage.trimEnd('.', ' ')}. 맛은 어땠나요?"

        /** Phase 272: [remainingToday] 를 알면 `(오늘 N회 남음)`을 붙인다. [ref] 는 별로예요를 누른 메뉴 자리. */
        fun afterDislike(id: Long, ref: CookedMenuRef? = null, remainingToday: Int? = null): MenuFollowUpPrompt = MenuFollowUpPrompt(
            id = id,
            message = RegenerateRemaining.dislikeMessage(MenuFeedbackPolicy.DISLIKE_MESSAGE, remainingToday),
            actionLabel = RegenerateFromSnackbar.ACTION_LABEL,
            action = MenuFollowUpAction.Regenerate,
            sourceRef = ref,
        )

        /** 요리 기록 뒤 맛을 물을지 — 평가할 수 있는 메뉴이고 아직 좋아요가 아닐 때만. */
        fun shouldAskTaste(ref: CookedMenuRef?, currentRating: MenuRating?): Boolean =
            ref != null && MenuFeedbackPolicy.isEnabled(ref) && currentRating != MenuRating.LIKE

        fun afterCooked(id: Long, ref: CookedMenuRef, title: String? = null): MenuFollowUpPrompt = MenuFollowUpPrompt(
            id = id,
            message = COOKED_MESSAGE,
            actionLabel = COOKED_ACTION_LABEL,
            action = MenuFollowUpAction.Like(ref, title),
            sourceRef = ref,
        )
    }
}

/** Phase 269: `전체` 탭 설정의 `AI 추천 방식`(조건 창에 있던 AI 엔진 선택). */
object AiEngineSetting {
    const val ROW_TITLE = "AI 추천 방식"
    const val SHEET_HINT = "메뉴를 추천할 때 쓸 AI를 골라요. 잘 모르겠으면 '자동 절약'으로 두세요."
    const val CLOSE_LABEL = "닫기"
}

/** Phase 269: 유통기한 빠른 칩 — `3일 뒤`·`1주 뒤`·`1개월 뒤`(오늘 + N일). 예전 글(`+3일`)은 무엇에 더하는지 알기 어려웠다. */
object ExpiryQuickChips {
    val OPTIONS: List<Pair<Long, String>> = listOf(3L to "3일 뒤", 7L to "1주 뒤", 30L to "1개월 뒤")
}

/**
 * Phase 269: 장보기 화면 아래에 고정하는 `구매한 N개 냉장고에 넣기`.
 * 구매한 품목이 있을 때만, 화면이 충분히 높고([PinnedHeaderPolicy.MIN_HEIGHT_DP]) 키보드가 내려가 있을 때만 고정한다.
 * 목록 안 `구매 완료 N` 줄의 작은 버튼은 그대로 둔다.
 */
object ShoppingMoveBar {
    fun label(purchasedCount: Int): String = "구매한 ${purchasedCount}개 냉장고에 넣기"

    fun shouldPin(screenHeightDp: Int, purchasedCount: Int, keyboardVisible: Boolean = false): Boolean =
        purchasedCount > 0 && !keyboardVisible && screenHeightDp >= PinnedHeaderPolicy.MIN_HEIGHT_DP
}

/**
 * Phase 269: 큰 글씨(위아래로 쌓는 배치)의 장보기 행 — 이름은 두 줄까지, 메모는 분류와 따로 한 줄,
 * 수정·삭제 버튼은 위아래로 놓는다(수정 창에 삭제가 없어 삭제 버튼은 남긴다).
 */
object ShoppingStackedRow {
    fun nameMaxLines(stacked: Boolean): Int = if (stacked) 2 else 1

    fun memoOnOwnLine(stacked: Boolean, memo: String?): Boolean = stacked && !memo.isNullOrBlank()
}

/**
 * Phase 269: 화면에 보이는 안내 글은 `~어요` 말씨로 맞춘다(`~습니다`·`~됩니다`는 쓰지 않음).
 * [SAMPLES] 는 오늘 메뉴·재고·장보기에서 뜨는 안내 글을 모은 것으로, 테스트가 `니다`로 끝나는 글이 없는지 본다.
 */
object UserMessageTone {
    private val FORMAL_ENDING = Regex("""니다(?![가-힣])""")

    /** `~습니다`·`~됩니다`처럼 딱딱한 말씨가 들어 있는지. */
    fun isFormal(text: String): Boolean = FORMAL_ENDING.containsMatchIn(text)

    /** 시간대 표기(`(KST)`)처럼 쓰는 사람에게 필요 없는 말이 들어 있는지. */
    fun hasJargon(text: String): Boolean = text.contains("(KST)") || text.contains("WebP", ignoreCase = true)

    val SAMPLES: List<String>
        get() = listOf(
            CatalogMenuMark.PILL_LABEL,
            CatalogMenuMark.PILL_DESCRIPTION,
            CatalogMenuMark.EXPANDED_NOTE,
            MenuCatalogFallback.SEASONING_NOTE,
            MenuStageLabel.DEFAULT,
            MenuStageLabel.ANALYZING,
            MenuStageLabel.PICKING,
            MenuStageLabel.RESEARCHING,
            MenuStageLabel.CHECKING_PENDING,
            MenuStageLabel.RECONNECTING,
            MenuStageLabel.USUAL_DURATION,
            MenuFeedbackPolicy.FAILED_MESSAGE,
            MenuFeedbackPolicy.DISLIKE_MESSAGE,
            MenuFeedbackPolicy.CAPTION,
            MenuFollowUpPrompt.COOKED_MESSAGE,
            MenuFollowUpPrompt.cookedUsageMessage(CookedMenuUsage.resultMessage(3, 0)),
            CookedMenuUsage.resultMessage(3, 1),
            CookedRecordOnly.SUCCESS_MESSAGE,
            CookedRecordOnly.FAILED_MESSAGE,
            RegenerateFromSnackbar.PAUSED_MESSAGE,
            RegenerateFromSnackbar.NO_PROVIDER_MESSAGE,
            RegenerateFromSnackbar.dailyLimitMessage(3),
            MenuGenerateGate.EMPTY_FRIDGE_TITLE,
            MenuGenerateGate.applyButtonLabel(3, 2),
            MenuMainButtonLabel.text(hasRecommendation = true, dailyLimit = 3, remainingToday = 2),
            ExcludeOnceInlineError.DUPLICATE,
            ExcludeOnceInlineError.FULL,
            ExcludeOnceIngredients.HELPER,
            ExcludeOnceIngredients.FULL_HELPER,
            NoFreeAiNotice.text(null),
            SharedMenuRecommendation.MESSAGE,
            SharedMenuRecommendation.successMessage(shared = false, menuCount = 3),
            AiEngineSetting.SHEET_HINT,
            ShoppingMoveBar.label(2),
            ShoppingMoveChunks.successMessage(2, 0),
            ShoppingMoveChunks.successMessage(2, 1),
            ConsumeAmountPlan.PARTIAL_MESSAGE,
            ConsumeAmountPlan.ALL_EATEN_MESSAGE,
            PhotoErrorText.DEFAULT,
            PhotoErrorText.CAMERA_DEFAULT,
            AddLotEntryPolicy.LABEL,
            AddLotEntryPolicy.LIMIT_HINT,
        ) + Phase115MenuFailure.ALL_CODES.mapNotNull { Phase115MenuFailure.userMessage(it) } +
            ExpiryQuickChips.OPTIONS.map { it.second }
}
