package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ConsumePresets
import com.fridge.manager.domain.item.ExpiryDateText
import com.fridge.manager.domain.model.MonthlyItemStats
import com.fridge.manager.ui.components.QuantityFieldState
import com.fridge.manager.ui.components.validateQuantityText
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Phase 155: 유통기한 달력 창. 날짜 칸 값(포장지 표기 포함)을 해석해 달력의 처음 날짜로 쓰고,
 * 해석할 수 없거나 비었으면 오늘(KST, Phase 72)을 쓴다. 달력은 UTC 자정 밀리초로 날짜를 주고받는다.
 */
object ExpiryDatePicker {
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val CONFIRM_LABEL = "확인"
    const val CANCEL_LABEL = "취소"
    const val OPEN_DESCRIPTION = "달력에서 날짜 고르기"

    /** 달력(Material3 기본 1900~2100년)이 보여 줄 수 있는 해. 밖이면 오늘에서 연다. */
    val YEAR_RANGE: IntRange = 1900..2100

    fun initialDate(raw: String?, today: LocalDate): LocalDate =
        ExpiryDateText.parse(raw)?.takeIf { it.year in YEAR_RANGE } ?: today

    fun initialMillis(raw: String?, today: LocalDate): Long = toMillis(initialDate(raw, today))

    fun toMillis(date: LocalDate): Long = date.toEpochDay() * DAY_MS

    /** 고른 날짜를 저장 형식(`YYYY-MM-DD`)으로. */
    fun fromMillis(millis: Long): String = LocalDate.ofEpochDay(Math.floorDiv(millis, DAY_MS)).toString()

    /** 입력 칸에서 벗어날 때 표시를 `YYYY-MM-DD` 로 맞춘다. 해석할 수 없으면 그대로 둔다(오류 표시 유지). */
    fun normalizeOnBlur(raw: String): String = ExpiryDateText.parse(raw)?.toString() ?: raw
}

/** Phase 155: 등록 묶음 수량 숫자를 눌러 직접 입력. 검증은 수정 시트(Phase 79 [validateQuantityText])와 같다. */
object QuantityDirectInput {
    const val EDIT_DESCRIPTION_PREFIX = "수량 직접 입력"
    const val FIELD_DESCRIPTION = "수량 입력 칸"

    fun validate(text: String): QuantityFieldState = validateQuantityText(text)

    /** 입력 칸을 열 때 처음 글자(지금 수량). */
    fun initialText(value: Double): String = ConsumePresets.formatQuantity(value)

    /** 숫자를 누를 때 읽어 줄 설명. */
    fun editDescription(value: Double, unit: String?): String =
        "$EDIT_DESCRIPTION_PREFIX, 지금 ${ConsumePresets.formatQuantity(value)}${unit?.trim().orEmpty()}"

    /** 단위별 빠른 칩 값. `g`·`ml` 는 100·500·1000, `kg`·`L` 는 0.5·1·2, 나머지는 없음. */
    fun chips(unit: String?): List<Double> = when (unit?.trim()?.lowercase()) {
        "g", "ml" -> listOf(100.0, 500.0, 1000.0)
        "kg", "l" -> listOf(0.5, 1.0, 2.0)
        else -> emptyList()
    }

    fun chipLabel(value: Double, unit: String): String = "${ConsumePresets.formatQuantity(value)}${unit.trim()}"

    fun chipDescription(value: Double, unit: String): String = "수량을 ${chipLabel(value, unit)}로 정하기"
}

/**
 * Phase 155: 월간 소비 리포트 `◀ 지난 달 · 다음 달 ▶`. 이번 달(KST)보다 뒤로는 못 가고,
 * [MAX_MONTHS_BACK] 달 전까지만 거슬러 간다. 서버에는 `?month=YYYY-MM` 으로 묻는다.
 */
object StatsMonthNavigation {
    const val MAX_MONTHS_BACK = 24L
    const val PREV_LABEL = "◀ 지난 달"
    const val NEXT_LABEL = "다음 달 ▶"
    const val PREV_DESCRIPTION = "지난 달 리포트 보기"
    const val NEXT_DESCRIPTION = "다음 달 리포트 보기"
    const val LOADING_TEXT = "불러오는 중…"
    const val ERROR_TEXT = "리포트를 불러오지 못했어요."
    const val RETRY_LABEL = "다시 시도"

    fun earliest(current: YearMonth): YearMonth = current.minusMonths(MAX_MONTHS_BACK)

    fun canGoPrev(selected: YearMonth, current: YearMonth): Boolean = selected.isAfter(earliest(current))

    fun canGoNext(selected: YearMonth, current: YearMonth): Boolean = selected.isBefore(current)

    fun prev(selected: YearMonth, current: YearMonth): YearMonth = clamp(selected.minusMonths(1), current)

    fun next(selected: YearMonth, current: YearMonth): YearMonth = clamp(selected.plusMonths(1), current)

    fun clamp(month: YearMonth, current: YearMonth): YearMonth = when {
        month.isAfter(current) -> current
        month.isBefore(earliest(current)) -> earliest(current)
        else -> month
    }

    /** 서버 `month` 값(`YYYY-MM`, 네 자리 해). */
    // Phase 240: 기기 언어가 아랍어 등이어도 서버에는 항상 ASCII 숫자로 보낸다
    fun queryParam(month: YearMonth): String = "%04d-%02d".format(Locale.ROOT, month.year, month.monthValue)

    /** 화면 회전 뒤 되살릴 값(`YYYY-MM`)을 해석해 범위 안으로. 없거나 깨졌으면 이번 달. */
    fun restore(saved: String?, current: YearMonth): YearMonth {
        val parsed = saved?.let {
            try {
                YearMonth.parse(it)
            } catch (e: DateTimeParseException) {
                null
            }
        } ?: return current
        return clamp(parsed, current)
    }

    fun title(month: String): String = "$month 소비 리포트"

    fun isCurrent(selected: YearMonth, current: YearMonth): Boolean = selected == current
}

/** Phase 155: 지난 달 리포트 불러오기 상태. 이번 달 리포트는 기존 `monthlyStats` 를 그대로 쓴다. */
sealed interface PastMonthStatsState {
    data object Idle : PastMonthStatsState
    data class Loading(val householdId: Long, val month: String) : PastMonthStatsState
    data class Loaded(val householdId: Long, val month: String, val stats: MonthlyItemStats) : PastMonthStatsState
    data class Failed(val householdId: Long, val month: String) : PastMonthStatsState

    /** 지금 가구 [householdId] 의 [month] 상태일 때만 돌려준다(다른 달·다른 가구 결과가 섞이지 않게). */
    fun forMonth(householdId: Long?, month: String): PastMonthStatsState {
        val (hh, m) = when (this) {
            Idle -> return Idle
            is Loading -> this.householdId to this.month
            is Loaded -> this.householdId to this.month
            is Failed -> this.householdId to this.month
        }
        return if (hh == householdId && m == month) this else Idle
    }
}
