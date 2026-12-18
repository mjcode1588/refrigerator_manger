package com.fridge.manager.domain.item

import java.time.DateTimeException
import java.time.LocalDate

/**
 * Phase 155: 포장지 표기 그대로 쓴 유통기한 날짜를 받아 들인다.
 *
 * 받는 형식: `yyyy-MM-dd`, `yyyy.MM.dd`, `yyyy.M.d`, `yyyy/M/d`, `yy.M.d`(→ `20yy`), `yyyyMMdd`,
 * 끝의 점·구분자 앞뒤 공백(`2027. 1. 15.`). 달력에 없는 날짜(2월 30일 등)는 `null`.
 * 저장·화면 표시는 [normalize] 로 `YYYY-MM-DD`(ISO)에 맞춘다. 범위(1900~9999)는 [ItemLots.parseDate] 가 본다.
 */
object ExpiryDateText {
    private val SEPARATED = Regex("""^(\d{4}|\d{2})\s*([-./])\s*(\d{1,2})\s*([-./])\s*(\d{1,2})\s*\.?$""")
    private val COMPACT = Regex("""^(\d{4})(\d{2})(\d{2})$""")

    /** 위 형식이면 날짜, 아니면 `null`. */
    fun parse(raw: String?): LocalDate? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        COMPACT.matchEntire(text)?.let { m ->
            val (y, mo, d) = m.destructured
            return dateOrNull(y.toInt(), mo.toInt(), d.toInt())
        }
        val m = SEPARATED.matchEntire(text) ?: return null
        val (y, _, mo, _, d) = m.destructured
        val year = if (y.length == 2) 2000 + y.toInt() else y.toInt()
        return dateOrNull(year, mo.toInt(), d.toInt())
    }

    /** 해석되면 `YYYY-MM-DD`, 아니면 앞뒤 공백만 뗀 원문. */
    fun normalize(raw: String): String = parse(raw)?.toString() ?: raw.trim()

    private fun dateOrNull(year: Int, month: Int, day: Int): LocalDate? = try {
        LocalDate.of(year, month, day)
    } catch (e: DateTimeException) {
        null
    }
}
