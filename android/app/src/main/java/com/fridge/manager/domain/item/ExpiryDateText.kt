package com.fridge.manager.domain.item

import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId

/**
 * Phase 155: 포장지 표기 그대로 쓴 유통기한 날짜를 받아 들인다.
 *
 * 받는 형식: `yyyy-MM-dd`, `yyyy.MM.dd`, `yyyy.M.d`, `yyyy/M/d`, `yy.M.d`(→ `20yy`), `yyyyMMdd`,
 * 끝의 점·구분자 앞뒤 공백(`2027. 1. 15.`). 달력에 없는 날짜(2월 30일 등)는 `null`.
 * 저장·화면 표시는 [normalize] 로 `YYYY-MM-DD`(ISO)에 맞춘다. 범위(1900~9999)는 [ItemLots.parseDate] 가 본다.
 *
 * Phase 157: 두 자리 연도(`yy.M.d`)를 `20yy` 로 읽은 날짜가 오늘(KST)보다 [TWO_DIGIT_YEAR_MAX_PAST_DAYS]일 넘게
 * 지났으면(유럽식 `15.01.27` 이 2015-01-27 로 조용히 바뀌는 것) 받지 않고 [TWO_DIGIT_YEAR_MESSAGE] 로 안내한다.
 * 네 자리 연도는 그대로.
 */
object ExpiryDateText {
    private val SEPARATED = Regex("""^(\d{4}|\d{2})\s*([-./])\s*(\d{1,2})\s*([-./])\s*(\d{1,2})\s*\.?$""")
    private val COMPACT = Regex("""^(\d{4})(\d{2})(\d{2})$""")

    const val TWO_DIGIT_YEAR_MAX_PAST_DAYS = 365L
    const val TWO_DIGIT_YEAR_MESSAGE = "연도는 네 자리로 적어 주세요 (예: 2027.01.15)"
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")

    fun todayKst(): LocalDate = LocalDate.now(KST)

    /** 위 형식이면 날짜, 아니면 `null`. 두 자리 연도가 1년 넘게 지난 날짜가 되면 `null`(Phase 157). */
    fun parse(raw: String?, today: LocalDate = todayKst()): LocalDate? {
        val (date, twoDigitYear) = parseRaw(raw) ?: return null
        return date.takeUnless { twoDigitYear && isTooOld(it, today) }
    }

    /** Phase 157: 두 자리 연도라서 받지 않은 입력인지(달력에는 있는 날짜). 오류 문구를 고를 때 쓴다. */
    fun isTwoDigitYearTooOld(raw: String?, today: LocalDate = todayKst()): Boolean {
        val (date, twoDigitYear) = parseRaw(raw) ?: return false
        return twoDigitYear && isTooOld(date, today)
    }

    /** 해석되면 `YYYY-MM-DD`, 아니면 앞뒤 공백만 뗀 원문. */
    fun normalize(raw: String, today: LocalDate = todayKst()): String = parse(raw, today)?.toString() ?: raw.trim()

    private fun isTooOld(date: LocalDate, today: LocalDate): Boolean =
        date.isBefore(today.minusDays(TWO_DIGIT_YEAR_MAX_PAST_DAYS))

    /** 날짜와 두 자리 연도였는지. */
    private fun parseRaw(raw: String?): Pair<LocalDate, Boolean>? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        COMPACT.matchEntire(text)?.let { m ->
            val (y, mo, d) = m.destructured
            return dateOrNull(y.toInt(), mo.toInt(), d.toInt())?.let { it to false }
        }
        val m = SEPARATED.matchEntire(text) ?: return null
        val (y, _, mo, _, d) = m.destructured
        val twoDigit = y.length == 2
        val year = if (twoDigit) 2000 + y.toInt() else y.toInt()
        return dateOrNull(year, mo.toInt(), d.toInt())?.let { it to twoDigit }
    }

    private fun dateOrNull(year: Int, month: Int, day: Int): LocalDate? = try {
        LocalDate.of(year, month, day)
    } catch (e: DateTimeException) {
        null
    }
}
