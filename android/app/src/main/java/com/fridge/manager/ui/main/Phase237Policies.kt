package com.fridge.manager.ui.main

import androidx.compose.runtime.saveable.Saver

/**
 * Phase 237: 장보기 빠른 추가(여러 이름 이어서 추가 포함)의 화면 상태. 바꾸지 않는 값이라 [QuickAddQueue] 의 함수가
 * 새 상태를 돌려준다.
 *
 * - [inputText]: 입력칸의 글. 이어서 추가하는 동안에는 아직 추가하지 못한 이름만 남긴다.
 * - [queue]: 이번에 하나씩 보낼 이름. 맨 앞이 지금 보내는 이름이고, 비어 있으면 이어서 추가하는 중이 아니다.
 * - [leftover]: 한 번에 [ShoppingMultiAdd.MAX_BATCH]개를 넘어 이번에 보내지 않는 이름.
 * - [householdId]: 줄을 시작한 가구. 결과가 왔을 때 가구가 바뀌어 있으면 더 보내지 않는다.
 * - [notice]: 건너뛴 것·남긴 것 안내(오류가 아님), [error]: 입력칸 아래에 보이는 실패 이유.
 * - [sentText]: 결과를 기다리는 중인 이름(`null` 이면 기다리지 않음).
 */
data class QuickAddQueueState(
    val inputText: String = "",
    val queue: List<String> = emptyList(),
    val leftover: List<String> = emptyList(),
    val householdId: Long? = null,
    val notice: String? = null,
    val error: String? = null,
    val sentText: String? = null,
) {
    /** 여러 이름을 이어서 추가하는 중인지. */
    val isRunning: Boolean get() = queue.isNotEmpty()

    /** 결과를 기다리는 중인지. */
    val isAwaitingResult: Boolean get() = sentText != null
}

/** Phase 237: 화면이 해야 할 일. */
sealed interface QuickAddEffect {
    /** [name] 을 기존 한 개 추가 경로로 보낸다. */
    data class Submit(val name: String) : QuickAddEffect
}

/** Phase 237: 새 상태와, 있으면 화면이 해야 할 일. */
data class QuickAddStep(val state: QuickAddQueueState, val effect: QuickAddEffect? = null)

/**
 * Phase 237: 장보기 빠른 추가의 상태 전이. 화면(`ShoppingListScreen`)에 있던 Phase 231 흐름을 그대로 옮겼다 —
 * 화면은 상태를 저장하고 [QuickAddEffect.Submit] 을 실제 추가 요청으로 보내기만 한다.
 */
object QuickAddQueue {
    /** 줄이 남았는데 진행 중인 요청도 결과도 없을 때 입력칸을 풀기까지 기다리는 시간. */
    const val WATCHDOG_MS = 2_000L

    // 줄을 멈춘다. 입력칸에는 이미 남은 이름이 들어 있어 건드리지 않는다
    private fun QuickAddQueueState.stopped(): QuickAddQueueState =
        copy(queue = emptyList(), leftover = emptyList(), householdId = null)

    /**
     * `추가` 를 눌렀을 때. [input] 은 입력칸의 글, [existingNames] 는 아직 안 산 장보기 품목 이름,
     * [isSaving] 은 뷰모델이 빠른 추가 요청을 보내는 중인지.
     *
     * 구분자(쉼표·줄바꿈)가 있고 이름이 둘 이상이면 이미 있는 이름을 빼고 최대 10개를 줄에 넣어 첫 이름을 보낸다.
     * 구분자가 없으면 지금까지와 같은 한 개 추가다.
     */
    fun submit(
        state: QuickAddQueueState,
        input: String,
        existingNames: List<String>,
        householdId: Long?,
        isSaving: Boolean = false,
    ): QuickAddStep {
        val busy = isSaving || state.isRunning
        var current = state
        var text = input
        if (!busy && ShoppingMultiAdd.hasSeparator(text)) {
            val names = ShoppingMultiAdd.parse(text)
            if (names.size >= 2) {
                // 이미 장보기에 있는 이름은 빼고(서버는 같은 이름도 그대로 또 담는다) 최대 10개를 하나씩 보낸다
                val plan = ShoppingMultiAdd.split(text, existingNames)
                val planned = state.copy(
                    error = null,
                    notice = ShoppingMultiAdd.batchNotice(plan.skippedExisting, plan.leftover.size),
                    inputText = ShoppingMultiAdd.remainingText(plan.toAdd + plan.leftover),
                )
                val first = plan.toAdd.firstOrNull() ?: return QuickAddStep(planned)
                return QuickAddStep(
                    planned.copy(
                        queue = plan.toAdd,
                        leftover = plan.leftover,
                        householdId = householdId,
                        sentText = first,
                    ),
                    QuickAddEffect.Submit(first),
                )
            }
            // 이름이 하나뿐(`우유,`)이거나 구분자만 있으면 정리한 글로 바꿔 기존 한 개 추가 경로를 탄다
            text = names.firstOrNull().orEmpty()
            current = state.copy(inputText = text)
        }
        val trimmed = text.trim()
        if (trimmed.isEmpty() || busy) return QuickAddStep(current)
        return QuickAddStep(
            current.copy(sentText = trimmed, error = null, notice = null),
            QuickAddEffect.Submit(trimmed),
        )
    }

    /**
     * 보낸 추가 요청의 결과가 왔을 때. [success] 가 아니면 [errorText] 를 입력칸 아래에 보인다.
     * [currentHouseholdId] 는 지금 보고 있는 가구.
     */
    fun onResult(
        state: QuickAddQueueState,
        success: Boolean,
        errorText: String?,
        currentHouseholdId: Long?,
    ): QuickAddStep {
        val sent = state.sentText
        val cleared = state.copy(sentText = null)
        if (cleared.isRunning) {
            // 여러 이름 추가 중 — 성공이면 방금 것을 빼고 다음 이름을 보내고, 실패면 멈춘다
            if (!success) {
                // 실패한 이름과 남은 이름은 입력칸에 그대로 있다
                return QuickAddStep(cleared.stopped().copy(error = errorText))
            }
            val rest = cleared.queue.drop(1)
            val advanced = cleared.copy(inputText = ShoppingMultiAdd.remainingText(rest + cleared.leftover))
            if (rest.isEmpty() || currentHouseholdId != cleared.householdId) {
                // 다 보냈거나 가구가 바뀜 — 가구가 바뀌었으면 남은 이름은 입력칸에 두고 더 보내지 않는다
                return QuickAddStep(advanced.stopped())
            }
            val next = rest.first()
            return QuickAddStep(advanced.copy(queue = rest, sentText = next), QuickAddEffect.Submit(next))
        }
        if (success) {
            // 보내는 사이 새로 입력했으면 그 입력은 남긴다
            return QuickAddStep(if (cleared.inputText.trim() == sent) cleared.copy(inputText = "") else cleared)
        }
        return QuickAddStep(cleared.copy(error = errorText))
    }

    /** 결과를 기다리던 중 앱이 종료돼 저장 추적이 사라졌을 때 — 멈추고 직전 저장을 확인하라고 알린다. */
    fun onLost(state: QuickAddQueueState): QuickAddStep =
        QuickAddStep(state.copy(sentText = null).stopped().copy(error = RestoreNotices.SAVE_IN_FLIGHT))

    /** 줄이 남았는데 진행 중인 요청도 결과도 없는지([WATCHDOG_MS] 뒤에도 그러면 [onWatchdog]). */
    fun needsWatchdog(state: QuickAddQueueState, isSaving: Boolean, hasResult: Boolean): Boolean =
        state.isRunning && !isSaving && !hasResult

    /** 요청이 결과 없이 취소돼 줄만 남았을 때 — 입력칸이 잠긴 채 남지 않게 푼다(남은 이름은 입력칸에 있음). */
    fun onWatchdog(state: QuickAddQueueState): QuickAddStep =
        QuickAddStep(state.copy(sentText = null).stopped())

    /**
     * 입력칸의 글이 바뀌었을 때. 이어서 추가하는 동안에는 바꾸지 않는다(남은 이름을 화면이 고쳐 씀).
     * 붙여 넣은 줄바꿈·탭은 `, ` 로 바꾸고 글자 수를 제한한다.
     */
    fun onInputChanged(state: QuickAddQueueState, text: String): QuickAddStep {
        if (state.isRunning) return QuickAddStep(state)
        return QuickAddStep(
            state.copy(
                inputText = ShoppingMultiAdd.capInput(ShoppingMultiAdd.showSeparators(text)),
                error = null,
                notice = null,
            ),
        )
    }

    /** 회전·앱 종료 뒤 되살릴 값(문자열 목록과 기본 값만 담는다). */
    fun toSaved(state: QuickAddQueueState): ArrayList<Any?> = arrayListOf(
        state.inputText,
        ArrayList(state.queue),
        ArrayList(state.leftover),
        state.householdId,
        state.notice,
        state.error,
        state.sentText,
    )

    /** [toSaved] 로 담은 값에서 되살린다. 모양이 다르면 빈 상태. */
    fun fromSaved(saved: Any?): QuickAddQueueState {
        val list = saved as? List<*> ?: return QuickAddQueueState()
        fun strings(index: Int): List<String> =
            (list.getOrNull(index) as? List<*>)?.filterIsInstance<String>().orEmpty()
        return QuickAddQueueState(
            inputText = list.getOrNull(0) as? String ?: "",
            queue = strings(1),
            leftover = strings(2),
            householdId = list.getOrNull(3) as? Long,
            notice = list.getOrNull(4) as? String,
            error = list.getOrNull(5) as? String,
            sentText = list.getOrNull(6) as? String,
        )
    }

    /** `rememberSaveable` 용. */
    val Saver: Saver<QuickAddQueueState, Any> = Saver(
        save = { toSaved(it) },
        restore = { fromSaved(it) },
    )
}
