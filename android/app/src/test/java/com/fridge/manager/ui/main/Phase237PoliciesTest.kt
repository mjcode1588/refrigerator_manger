package com.fridge.manager.ui.main

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 237: 장보기 빠른 추가 줄의 상태 전이([QuickAddQueue]). */
class Phase237PoliciesTest {
    private val hh = 7L

    private fun typed(text: String) = QuickAddQueue.onInputChanged(QuickAddQueueState(), text).state

    private fun submit(
        state: QuickAddQueueState,
        existing: List<String> = emptyList(),
        householdId: Long? = hh,
        isSaving: Boolean = false,
    ) = QuickAddQueue.submit(state, state.inputText, existing, householdId, isSaving)

    private fun running(text: String = "우유, 계란, 두부"): QuickAddQueueState = submit(typed(text)).state

    // ── 추가 누름 ──

    @Test
    fun submit_singleNameWithoutSeparator_usesLegacyPath() {
        val before = typed("  우유 ").copy(error = "실패", notice = "안내")
        val step = submit(before)
        assertEquals(QuickAddEffect.Submit("우유"), step.effect)
        // 입력은 그대로 두고(성공했을 때만 비움) 줄은 만들지 않는다
        assertEquals(before.copy(sentText = "우유", error = null, notice = null), step.state)
        assertFalse(step.state.isRunning)
        assertTrue(step.state.isAwaitingResult)
    }

    @Test
    fun submit_blankInput_doesNothing() {
        val before = typed("   ").copy(error = "실패")
        val step = submit(before)
        assertNull(step.effect)
        assertEquals(before, step.state)
    }

    @Test
    fun submit_whileSaving_doesNothing_evenWithSeparators() {
        val single = typed("우유").copy(sentText = "우유")
        assertEquals(QuickAddStep(single), submit(single, isSaving = true))
        val multi = typed("우유, 계란")
        assertEquals(QuickAddStep(multi), submit(multi, isSaving = true))
    }

    @Test
    fun submit_trailingSeparator_becomesCleanedSingleName() {
        val step = submit(typed("우유,"))
        assertEquals(QuickAddEffect.Submit("우유"), step.effect)
        assertEquals("우유", step.state.inputText)
        assertEquals("우유", step.state.sentText)
        assertFalse(step.state.isRunning)
        assertNull(step.state.householdId)
    }

    @Test
    fun submit_onlySeparators_clearsInputWithoutSubmitting() {
        val step = submit(typed(", ,").copy(error = "실패"))
        assertNull(step.effect)
        assertEquals("", step.state.inputText)
        // 보내지 않았으니 오류는 지우지 않는다(지금까지와 같음)
        assertEquals("실패", step.state.error)
        assertNull(step.state.sentText)
    }

    @Test
    fun submit_multipleNames_startsQueueAndSendsFirst() {
        val step = submit(typed("우유, 계란,두부").copy(error = "실패"))
        assertEquals(QuickAddEffect.Submit("우유"), step.effect)
        assertEquals(
            QuickAddQueueState(
                inputText = "우유, 계란, 두부",
                queue = listOf("우유", "계란", "두부"),
                leftover = emptyList(),
                householdId = hh,
                notice = null,
                error = null,
                sentText = "우유",
            ),
            step.state,
        )
        assertTrue(step.state.isRunning)
    }

    @Test
    fun submit_skipsExistingNames_withNotice() {
        val step = submit(typed("우유, 계란, 두부"), existing = listOf("계란"))
        assertEquals(QuickAddEffect.Submit("우유"), step.effect)
        assertEquals(listOf("우유", "두부"), step.state.queue)
        assertEquals("우유, 두부", step.state.inputText)
        assertEquals(ShoppingMultiAdd.skippedMessage(1), step.state.notice)
    }

    @Test
    fun submit_allExisting_noSubmit_withNotice() {
        val step = submit(typed("우유, 계란").copy(error = "실패"), existing = listOf("계란", "우유"))
        assertNull(step.effect)
        assertEquals(
            QuickAddQueueState(inputText = "", notice = ShoppingMultiAdd.skippedMessage(2)),
            step.state,
        )
        assertFalse(step.state.isRunning)
        assertFalse(step.state.isAwaitingResult)
    }

    @Test
    fun submit_moreThanTenNames_keepsLeftoverWithNotice() {
        val names = (1..13).map { "품목$it" }
        val step = submit(typed(names.joinToString(",")), existing = listOf("품목2"))
        val fresh = names - "품목2"
        assertEquals(QuickAddEffect.Submit("품목1"), step.effect)
        assertEquals(fresh.take(10), step.state.queue)
        assertEquals(fresh.drop(10), step.state.leftover)
        assertEquals(fresh.joinToString(", "), step.state.inputText)
        assertEquals(ShoppingMultiAdd.batchNotice(1, 2), step.state.notice)
        assertEquals(
            "${ShoppingMultiAdd.skippedMessage(1)} · ${ShoppingMultiAdd.leftoverMessage(2)}",
            step.state.notice,
        )
    }

    @Test
    fun submit_whileQueueRunning_doesNothing() {
        val state = running()
        assertEquals(QuickAddStep(state), submit(state))
    }

    // ── 결과 ──

    @Test
    fun result_success_sendsNextName() {
        val step = QuickAddQueue.onResult(running(), success = true, errorText = null, currentHouseholdId = hh)
        assertEquals(QuickAddEffect.Submit("계란"), step.effect)
        assertEquals(listOf("계란", "두부"), step.state.queue)
        assertEquals("계란, 두부", step.state.inputText)
        assertEquals("계란", step.state.sentText)
        assertEquals(hh, step.state.householdId)
        assertNull(step.state.error)
    }

    @Test
    fun result_lastSuccess_finishesAndLeavesLeftoverInInput() {
        val names = (1..12).map { "품목$it" }
        var state = submit(typed(names.joinToString(","))).state
        val sent = ArrayList<String>()
        sent += state.sentText!!
        while (true) {
            val step = QuickAddQueue.onResult(state, success = true, errorText = null, currentHouseholdId = hh)
            state = step.state
            val effect = step.effect as? QuickAddEffect.Submit ?: break
            sent += effect.name
        }
        assertEquals(names.take(10), sent)
        assertEquals(
            // 남긴 이름 안내는 그대로 보인다
            QuickAddQueueState(inputText = "품목11, 품목12", notice = ShoppingMultiAdd.leftoverMessage(2)),
            state,
        )
    }

    @Test
    fun result_lastSuccessWithoutLeftover_clearsInput() {
        var state = running("우유, 계란")
        state = QuickAddQueue.onResult(state, true, null, hh).state
        val step = QuickAddQueue.onResult(state, true, null, hh)
        assertNull(step.effect)
        assertEquals(QuickAddQueueState(), step.state)
    }

    @Test
    fun result_failure_stopsAndKeepsFailedNameRestAndLeftover() {
        val names = (1..12).map { "품목$it" }
        var state = submit(typed(names.joinToString(","))).state
        state = QuickAddQueue.onResult(state, true, null, hh).state
        val step = QuickAddQueue.onResult(state, success = false, errorText = "추가하지 못했어요", currentHouseholdId = hh)
        assertNull(step.effect)
        // 실패한 품목2 부터 남은 이름·남긴 이름이 모두 입력칸에 있다
        assertEquals(names.drop(1).joinToString(", "), step.state.inputText)
        assertEquals("추가하지 못했어요", step.state.error)
        assertTrue(step.state.queue.isEmpty())
        assertTrue(step.state.leftover.isEmpty())
        assertNull(step.state.householdId)
        assertNull(step.state.sentText)
    }

    @Test
    fun result_householdChanged_stopsWithRestInInput() {
        val step = QuickAddQueue.onResult(running(), success = true, errorText = null, currentHouseholdId = 8L)
        assertNull(step.effect)
        assertEquals(QuickAddQueueState(inputText = "계란, 두부"), step.state)
    }

    @Test
    fun result_single_successClearsInputOnlyWhenUnchanged() {
        val sent = submit(typed("우유")).state
        assertEquals(QuickAddStep(QuickAddQueueState()), QuickAddQueue.onResult(sent, true, null, hh))
        // 보내는 사이 새로 입력했으면 그 입력은 남긴다
        val edited = QuickAddQueue.onInputChanged(sent, "우유 두 팩").state
        val step = QuickAddQueue.onResult(edited, true, null, hh)
        assertNull(step.effect)
        assertEquals("우유 두 팩", step.state.inputText)
        assertNull(step.state.sentText)
    }

    @Test
    fun result_single_failureKeepsInputAndShowsError() {
        val sent = submit(typed("우유")).state
        val step = QuickAddQueue.onResult(sent, false, "추가하지 못했어요", hh)
        assertNull(step.effect)
        assertEquals(QuickAddQueueState(inputText = "우유", error = "추가하지 못했어요"), step.state)
    }

    // ── 끊김 ──

    @Test
    fun lost_stopsQueueWithNotice() {
        val step = QuickAddQueue.onLost(running())
        assertNull(step.effect)
        assertEquals(
            QuickAddQueueState(inputText = "우유, 계란, 두부", error = RestoreNotices.SAVE_IN_FLIGHT),
            step.state,
        )
    }

    @Test
    fun lost_singleName_keepsInputWithNotice() {
        val step = QuickAddQueue.onLost(submit(typed("우유")).state)
        assertNull(step.effect)
        assertEquals(QuickAddQueueState(inputText = "우유", error = RestoreNotices.SAVE_IN_FLIGHT), step.state)
    }

    @Test
    fun watchdog_stopsQueueWithoutError() {
        val names = (1..12).map { "품목$it" }
        val state = submit(typed(names.joinToString(","))).state
        val step = QuickAddQueue.onWatchdog(state)
        assertNull(step.effect)
        assertEquals(
            QuickAddQueueState(inputText = names.joinToString(", "), notice = ShoppingMultiAdd.leftoverMessage(2)),
            step.state,
        )
    }

    @Test
    fun needsWatchdog_onlyWhenQueueLeftWithoutRequestOrResult() {
        val state = running()
        assertTrue(QuickAddQueue.needsWatchdog(state, isSaving = false, hasResult = false))
        assertFalse(QuickAddQueue.needsWatchdog(state, isSaving = true, hasResult = false))
        assertFalse(QuickAddQueue.needsWatchdog(state, isSaving = false, hasResult = true))
        // 한 개 추가는 줄이 없어 보지 않는다
        assertFalse(QuickAddQueue.needsWatchdog(submit(typed("우유")).state, isSaving = false, hasResult = false))
        assertEquals(2_000L, QuickAddQueue.WATCHDOG_MS)
    }

    // ── 입력 ──

    @Test
    fun inputChanged_ignoredWhileQueueRuns() {
        val state = running()
        val step = QuickAddQueue.onInputChanged(state, "다른 글")
        assertNull(step.effect)
        assertSame(state, step.state)
    }

    @Test
    fun inputChanged_clearsErrorAndNotice() {
        val step = QuickAddQueue.onInputChanged(QuickAddQueueState(inputText = "우", error = "실패", notice = "안내"), "우유")
        assertNull(step.effect)
        assertEquals(QuickAddQueueState(inputText = "우유"), step.state)
    }

    @Test
    fun inputChanged_showsPastedControlCharsAsCommas_andCapsLength() {
        assertEquals("우유, 계란, 두부", typed("우유\n계란\t두부\n").inputText)
        // 구분자가 없으면 이름 한도, 있으면 여러 이름 한도
        assertEquals(ShoppingInputLimits.NAME_MAX, typed("가".repeat(500)).inputText.length)
        assertEquals(ShoppingMultiAdd.INPUT_MAX, typed("가,".repeat(2000)).inputText.length)
    }

    // ── 저장·복원 ──

    @Test
    fun saver_roundTrip() {
        val scope = SaverScope { true }
        val names = (1..12).map { "품목$it" }
        val states = listOf(
            QuickAddQueueState(),
            typed("우유"),
            submit(typed("우유")).state,
            submit(typed(names.joinToString(",")), existing = listOf("품목3")).state,
            QuickAddQueue.onLost(running()).state,
        )
        for (state in states) {
            val saved = with(QuickAddQueue.Saver) { scope.save(state) }!!
            assertEquals(state, QuickAddQueue.Saver.restore(saved))
        }
    }

    @Test
    fun saver_storesOnlyStringListsAndPrimitives() {
        val state = submit(typed((1..12).joinToString(",") { "품목$it" })).state
        val saved = QuickAddQueue.toSaved(state)
        assertEquals(7, saved.size)
        assertTrue(saved[1] is ArrayList<*> && saved[2] is ArrayList<*>)
        for (value in saved) {
            when (value) {
                null, is String, is Long -> Unit
                is ArrayList<*> -> assertTrue(value.all { it is String })
                else -> throw AssertionError("저장할 수 없는 값: $value")
            }
        }
    }

    @Test
    fun saver_unknownShape_restoresEmptyState() {
        assertEquals(QuickAddQueueState(), QuickAddQueue.fromSaved("x"))
        assertEquals(QuickAddQueueState(), QuickAddQueue.fromSaved(null))
        assertEquals(QuickAddQueueState(inputText = "우유"), QuickAddQueue.fromSaved(arrayListOf<Any?>("우유")))
    }
}
