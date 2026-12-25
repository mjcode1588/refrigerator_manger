package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.SameItemMatcher

/**
 * Phase 231: 장보기 빠른 추가 칸에 쉼표·줄바꿈으로 여러 이름을 한 번에 넣는다(예: `우유, 계란, 두부`).
 *
 * 이름은 기존 한 개 추가 경로로 하나씩 보낸다. 화면이 남은 이름을 줄로 들고 있다가 앞의 것이 성공하면 다음 것을 보내고,
 * 실패하면 멈춰 실패한 이름과 남은 이름을 입력칸에 그대로 둔다.
 */
object ShoppingMultiAdd {
    /** 한 번에 추가하는 이름 수. 넘는 이름은 입력칸에 남는다. */
    const val MAX_BATCH = 10

    /** 구분자가 든 입력(여러 이름)의 글자 수 상한. 이름 한 개는 [ShoppingInputLimits.NAME_MAX] 그대로. */
    const val INPUT_MAX = 2000

    /** [toAdd]: 이번에 추가할 이름(최대 [MAX_BATCH]), [skippedExisting]: 이미 있어 뺀 개수, [leftover]: 다음에 추가할 이름. */
    data class Result(val toAdd: List<String>, val skippedExisting: Int, val leftover: List<String>)

    private fun isSeparator(c: Char): Boolean = c == ',' || c == '，' || Character.isISOControl(c)

    /** 쉼표(전각 포함)·줄바꿈·탭 같은 제어 문자가 들어 있는지. 없으면 지금까지와 같은 한 개 추가다. */
    fun hasSeparator(text: String): Boolean = text.any { isSeparator(it) }

    /**
     * 입력한 글을 구분자로 나눠 앞뒤 공백을 떼고, 빈 것은 버리고, 이름 한도(150자)를 넘으면 자른다.
     * 공백·대소문자만 다른 이름은 한 번만 남긴다(먼저 적은 표기 유지).
     */
    fun parse(text: String): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        val part = StringBuilder()
        fun flush() {
            val name = ShoppingInputLimits.cap(part.toString().trim(), ShoppingInputLimits.NAME_MAX).trim()
            part.setLength(0)
            if (name.isNotEmpty() && seen.add(SameItemMatcher.normalizeName(name))) result.add(name)
        }
        for (c in text) {
            if (isSeparator(c)) flush() else part.append(c)
        }
        flush()
        return result
    }

    /** [existingNames](아직 안 산 장보기 품목 이름)에 이미 있는 이름은 빼고, 앞에서 [MAX_BATCH]개까지만 이번에 추가한다. */
    fun split(text: String, existingNames: List<String>): Result {
        val names = parse(text)
        val existing = existingNames.mapTo(HashSet()) { SameItemMatcher.normalizeName(it) }
        val fresh = names.filterNot { SameItemMatcher.normalizeName(it) in existing }
        return Result(
            toAdd = fresh.take(MAX_BATCH),
            skippedExisting = names.size - fresh.size,
            leftover = fresh.drop(MAX_BATCH),
        )
    }

    /** 아직 추가하지 못한 이름을 입력칸에 되돌려 놓을 글. */
    fun remainingText(names: List<String>): String = names.joinToString(", ")

    fun skippedMessage(n: Int): String = "이미 있는 ${n}개는 건너뛰었어요"

    /** 한 번에 넣지 못해 입력칸에 남긴 이름이 있을 때의 안내(실패로 보이지 않게). */
    fun leftoverMessage(n: Int): String = "한 번에 ${MAX_BATCH}개까지 추가해요. 남은 ${n}개는 한 번 더 눌러 주세요"

    /** 건너뛴 것·남긴 것 안내를 한 줄로(둘 다 없으면 `null`). */
    fun batchNotice(skippedExisting: Int, leftover: Int): String? = listOfNotNull(
        skippedMessage(skippedExisting).takeIf { skippedExisting > 0 },
        leftoverMessage(leftover).takeIf { leftover > 0 },
    ).joinToString(" · ").ifEmpty { null }

    /** 붙여 넣은 줄바꿈·탭 같은 제어 문자를 `, ` 로 바꿔 한 줄 입력칸에서도 모든 이름이 보이게 한다. */
    fun showSeparators(text: String): String {
        if (text.none { Character.isISOControl(it) }) return text
        val out = StringBuilder(text.length + 8)
        var pendingSeparator = false
        for (ch in text) {
            if (Character.isISOControl(ch)) {
                pendingSeparator = true
            } else {
                if (pendingSeparator && out.isNotEmpty()) out.append(", ")
                pendingSeparator = false
                out.append(ch)
            }
        }
        return out.toString()
    }

    /** 입력칸 글자 수 제한: 구분자가 없으면 지금까지처럼 이름 한도, 있으면 여러 이름이 들어가게 [INPUT_MAX]. */
    fun capInput(text: String): String =
        ShoppingInputLimits.cap(text, if (hasSeparator(text)) INPUT_MAX else ShoppingInputLimits.NAME_MAX)
}
