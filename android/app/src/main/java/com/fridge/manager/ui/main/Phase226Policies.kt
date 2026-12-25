package com.fridge.manager.ui.main

import java.util.Locale

/**
 * Phase 226: 추천 조건 창의 `이번만 뺄 재료` — 이번 추천 요청에만 보내는 제외 재료(`exclude_ingredients`).
 *
 * 서버(`server/src/ai/schema.rs`)와 같은 한도를 쓴다 — 최대 20개, 한 개 50자 이하. 가구에 저장하는 `못 먹는 재료`와 달리
 * 서버에 저장하지 않고, 화면이 가구별 입력([TodayMenuHouseholdInputs.excludeIngredients])으로만 들고 있다.
 */
object ExcludeOnceIngredients {
    const val TITLE = "이번만 뺄 재료"
    const val PLACEHOLDER = "예: 두부, 버섯"
    const val ADD_LABEL = "추가"
    const val HELPER = "이번 추천에만 적용되고, 추천이 끝나면 비워져요. 항상 빼려면 '못 먹는 재료'에 넣어 주세요."
    const val FULL_HELPER = "20개까지 넣을 수 있어요."

    /** 한 번에 보낼 수 있는 개수(서버 `MAX_EXCLUDE_INGREDIENTS`). */
    const val MAX_ENTRIES = 20

    /** 재료 이름 한 개의 글자 수 상한(서버와 같게 글자 단위). */
    const val MAX_LENGTH = 50

    /** 입력한 글을 쉼표·줄바꿈으로 나눠 앞뒤 공백을 떼고, 빈 것은 버리고, 50자를 넘으면 자른다. */
    fun parse(text: String): List<String> =
        // Phase 227: 탭 같은 제어 문자도 구분자로 본다(메모·표에서 붙여 넣은 글). 서버는 제어 문자가 든 이름을
        // `422` 로 거절하므로 그대로 두면 지울 때까지 추천이 계속 실패한다.
        text.map { if (Character.isISOControl(it)) ',' else it }.joinToString("")
            .split(',', '，')
            .map { capLength(it.trim()) }
            .filter { it.isNotEmpty() }

    /**
     * 이미 넣은 목록([existing])에 입력한 글([typed])의 이름들을 더한다.
     * 대소문자만 다른 이름은 한 번만 넣고(먼저 넣은 표기 유지), 20개를 넘는 것은 버린다.
     */
    fun add(existing: List<String>, typed: String): List<String> = sanitize(existing + parse(typed))

    /** [name] 을 목록에서 뺀다(대소문자 무시). */
    fun remove(existing: List<String>, name: String): List<String> {
        val key = dedupKey(name)
        return existing.filterNot { dedupKey(it) == key }
    }

    /**
     * 목록 정리(저장 복원·요청 직전): 공백 제거·빈 것 버림·50자 자르기·대소문자 무시 중복 제거·최대 20개.
     * 이미 정리된 목록은 그대로 돌려준다.
     */
    fun sanitize(names: List<String>): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        for (raw in names) {
            if (result.size >= MAX_ENTRIES) break
            val name = capLength(raw.filterNot { Character.isISOControl(it) }.trim())
            if (name.isEmpty()) continue
            if (seen.add(dedupKey(name))) result.add(name)
        }
        return result
    }

    /** Phase 227: 입력했는데 하나도 더해지지 않았을 때의 안내. */
    fun notAddedMessage(count: Int): String = if (canAdd(count)) "이미 넣은 재료예요." else FULL_HELPER

    /** 더 넣을 수 있는지(20개가 차면 입력 칸을 막는다). */
    fun canAdd(count: Int): Boolean = count < MAX_ENTRIES

    /** 입력 칸 아래 안내 줄. */
    fun helperText(count: Int): String = if (canAdd(count)) HELPER else FULL_HELPER

    /** 칩의 빼기 취소 버튼 읽기 문구: `두부 빼기 취소`. */
    fun removeDescription(name: String): String = "$name 빼기 취소"

    /** 조건 요약 줄 조각: `2개 빼고`(없으면 `null`). */
    fun summaryPart(count: Int): String? = if (count > 0) "${count}개 빼고" else null

    private fun dedupKey(name: String): String = name.trim().lowercase(Locale.ROOT)

    /** 글자(코드 포인트) 기준으로 50자까지만 남긴다 — 이모지 같은 두 칸짜리 글자를 반으로 자르지 않는다. */
    private fun capLength(name: String): String {
        if (name.codePointCount(0, name.length) <= MAX_LENGTH) return name
        return name.substring(0, name.offsetByCodePoints(0, MAX_LENGTH)).trim()
    }
}
