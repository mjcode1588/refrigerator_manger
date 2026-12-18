package com.fridge.manager.domain.item

import com.fridge.manager.domain.model.FoodItem
import com.fridge.manager.domain.model.ItemLot
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.min

/**
 * Phase 36 품목 묶음(로트) 순수 로직. 명세: `docs/03-features/06-item-lots.md`.
 * 화면·Room·알림에서 공통으로 쓰고 단위 테스트로 검증한다.
 */
object ItemLots {
    /** 품목 생성 `lots` 최대 개수 (명세 4.3: 1~20개). */
    const val MAX_LOTS = 20

    /**
     * FIFO 정렬 비교자 (명세 2절 규칙 3):
     * 1) 개봉한 묶음 먼저 2) `expiry_date` 빠른 순(NULL 맨 뒤) 3) `id` 오름차순.
     */
    fun <T> fifoComparator(
        isOpened: (T) -> Boolean,
        expiryDate: (T) -> String?,
        id: (T) -> Long,
    ): Comparator<T> = compareBy<T> { if (isOpened(it)) 0 else 1 }
        .thenBy { if (expiryDate(it) == null) 1 else 0 }
        .thenBy { expiryDate(it).orEmpty() }
        .thenBy { id(it) }

    fun sortedFifo(lots: List<ItemLot>): List<ItemLot> =
        lots.sortedWith(fifoComparator({ it.isOpened }, { it.expiryDate }, { it.id }))

    /** 카드 배지: 묶음 2개 이상이면 `묶음 N`, 개봉 묶음이 있으면 `개봉`. */
    fun badges(item: FoodItem): LotBadges = LotBadges(
        lotCountLabel = if (item.lots.size >= 2) "묶음 ${item.lots.size}" else null,
        showOpened = item.lots.any { it.isOpened },
    )

    /** 묶음이 2개 이상이면 품목 단위 수량·기한 수정이 불가(서버 409)하므로 묶음별 수정으로 안내한다. */
    fun allowsItemLevelQuantityExpiryEdit(lotCount: Int): Boolean = lotCount <= 1

    // ---- 표시 문구 ----

    /** `~12/13 · D-3` / `~12/11 · D+2` / `~12/10 · D-Day` / 기한 없음. */
    fun expiryLabel(expiryDate: String?, dDay: Int?): String {
        val date = shortDate(expiryDate) ?: return "기한 없음"
        val d = when {
            dDay == null -> return "~$date"
            dDay < 0 -> "D+${abs(dDay)}"
            dDay == 0 -> "D-Day"
            else -> "D-$dDay"
        }
        return "~$date · $d"
    }

    /** `개봉 12/10`. 개봉하지 않았으면 null. */
    fun openedLabel(openedAt: String?): String? = shortDate(openedAt)?.let { "개봉 $it" }

    /** `2026-12-13` → `12/13`. 형식이 다르면 원문, null 이면 null. */
    fun shortDate(iso: String?): String? {
        if (iso.isNullOrBlank()) return null
        return runCatching {
            val d = LocalDate.parse(iso.trim())
            "${d.monthValue}/${d.dayOfMonth}"
        }.getOrDefault(iso)
    }

    /** `합계 3봉 · 묶음 2개`. */
    fun totalSummary(totalQuantity: Double, unit: String, lotCount: Int): String =
        "합계 ${ConsumePresets.formatQuantity(totalQuantity)}${unitLabel(unit)} · 묶음 ${lotCount}개"

    /** `1봉 · ~12/20 묶음에서` (개봉 다이얼로그 부제). */
    fun lotSourceLabel(lot: ItemLot, unit: String): String {
        val qty = "${ConsumePresets.formatQuantity(lot.quantity)}${unitLabel(unit)}"
        val expiry = shortDate(lot.expiryDate)?.let { " · ~$it" }.orEmpty()
        return "$qty$expiry 묶음에서"
    }

    fun unitLabel(unit: String): String = unit.trim().ifEmpty { "개" }

    /** Phase 113: 수량·단위 표기 `1개`·`1.5팩`(붙여 씀). 장보기 목록·합치기 행·후보 문구가 같이 쓴다. */
    fun quantityLabel(quantity: Double, unit: String): String =
        "${ConsumePresets.formatQuantity(quantity)}${unitLabel(unit)}"

    // ---- 개봉 (명세 4.9, 5절 개봉 다이얼로그) ----

    /** 개봉 수량 기본값: `min(1, 묶음 수량)`. */
    fun defaultOpenQuantity(lotQuantity: Double): Double =
        ConsumePresets.round2(min(1.0, lotQuantity.coerceAtLeast(0.0)))

    /** 개봉 수량 스테퍼: 1씩 움직이되 [기본값, 묶음 수량] 안으로 맞춘다. */
    fun stepOpenQuantity(current: Double, delta: Double, lotQuantity: Double): Double {
        val lower = defaultOpenQuantity(lotQuantity)
        return ConsumePresets.round2((current + delta).coerceIn(lower, lotQuantity.coerceAtLeast(lower)))
    }

    /**
     * 개봉 요청 값 계산. 반환값의 `expiryDate == null` 이면 원래 기한 유지(서버 기본값).
     * 기한 없는 품목(`NONE`)은 개봉 후 기한을 보내지 않는다.
     */
    fun buildOpenInput(
        lot: ItemLot,
        quantity: Double,
        choice: OpenExpiryChoice,
        expiryType: String,
        today: LocalDate,
    ): LotInputResult<OpenLotInput> {
        val qty = ConsumePresets.round2(quantity)
        if (qty <= 0.0 || qty > lot.quantity + EPSILON) {
            return LotInputResult.Invalid("개봉할 수량은 0보다 크고 ${ConsumePresets.formatQuantity(lot.quantity)} 이하여야 해요.")
        }
        if (expiryType == EXPIRY_NONE) return LotInputResult.Ok(OpenLotInput(qty, null))
        val expiry = when (choice) {
            OpenExpiryChoice.KeepOriginal -> null
            is OpenExpiryChoice.DaysFromToday -> {
                if (choice.days !in 0..MAX_OPEN_DAYS) {
                    return LotInputResult.Invalid("일수는 0~${MAX_OPEN_DAYS}일 사이로 입력해 주세요.")
                }
                today.plusDays(choice.days.toLong()).toString()
            }
            is OpenExpiryChoice.Date -> parseDate(choice.isoDate)?.toString()
                ?: return LotInputResult.Invalid(
                    dateErrorMessage(choice.isoDate, "날짜를 YYYY-MM-DD 형식으로 입력해 주세요."),
                )
        }
        return LotInputResult.Ok(OpenLotInput(qty, expiry))
    }

    // ---- 등록 탭 묶음 행 (명세 4.3, 5절 등록 탭) ----

    /**
     * 등록 탭의 수량·기한 행들을 요청 형태로 바꾼다.
     * 행이 1개면 [CreateLotsPlan.Single] (기존처럼 최상위 `quantity`·`expiry_date`),
     * 2개 이상이면 [CreateLotsPlan.Multiple] (`lots` 로 전송).
     * 기한 없음(`NONE`)이면 묶음 행을 쓰지 않으므로 첫 행만 사용한다.
     */
    fun buildCreateLots(
        rows: List<LotDraftRow>,
        expiryType: String,
        today: LocalDate = ExpiryDateText.todayKst(),
    ): CreateLotsPlan {
        val effective = if (expiryType == EXPIRY_NONE) rows.take(1) else rows
        if (effective.isEmpty()) return CreateLotsPlan.Invalid("수량을 입력해 주세요.")
        if (effective.size > MAX_LOTS) return CreateLotsPlan.Invalid("묶음은 최대 ${MAX_LOTS}개까지 등록할 수 있어요.")
        val inputs = effective.mapIndexed { index, row ->
            val qty = ConsumePresets.round2(row.quantity)
            if (qty <= 0.0) return CreateLotsPlan.Invalid("${index + 1}번째 묶음의 수량은 0보다 커야 해요.")
            val expiry = if (expiryType == EXPIRY_NONE || row.expiryDate.isBlank()) {
                null
            } else {
                parseDate(row.expiryDate, today)?.toString()
                    ?: return CreateLotsPlan.Invalid(
                        dateErrorMessage(row.expiryDate, "${index + 1}번째 묶음의 날짜를 YYYY-MM-DD 형식으로 입력해 주세요.", today)
                            .let {
                                val prefixed = it == DATE_RANGE_MESSAGE || it == ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE
                                if (prefixed) "${index + 1}번째 묶음: $it" else it
                            },
                    )
            }
            LotInput(quantity = qty, expiryDate = expiry)
        }
        return if (inputs.size == 1) CreateLotsPlan.Single(inputs.single()) else CreateLotsPlan.Multiple(inputs)
    }

    // ---- 묶음 추가·수정 ----

    /** 묶음 추가 입력 검증 (명세 4.7: 4.3 묶음 원소 규칙). */
    fun buildAddLotInput(
        quantityText: String,
        expiryText: String,
        memoText: String,
        expiryType: String,
    ): LotInputResult<LotInput> {
        val qty = ConsumePresets.parseQuantity(quantityText)?.let { ConsumePresets.round2(it) }
        if (qty == null || qty <= 0.0) return LotInputResult.Invalid("수량은 0보다 커야 해요.")
        val expiry = if (expiryType == EXPIRY_NONE || expiryText.isBlank()) {
            null
        } else {
            parseDate(expiryText)?.toString()
                ?: return LotInputResult.Invalid(dateErrorMessage(expiryText, "날짜를 YYYY-MM-DD 형식으로 입력해 주세요."))
        }
        val memo = memoText.trim().takeIf { it.isNotEmpty() }
        if (memo != null && memo.length > MAX_MEMO) return LotInputResult.Invalid("메모는 ${MAX_MEMO}자 이내로 입력해 주세요.")
        return LotInputResult.Ok(LotInput(quantity = qty, expiryDate = expiry, memo = memo))
    }

    /**
     * 묶음 수정 입력을 바뀐 필드만 담은 [LotUpdateInput] 으로 만든다 (명세 4.10).
     * 비운 칸은 `clear_*` 로 보낸다. 바뀐 것이 없으면 [LotUpdateInput.isEmpty].
     */
    fun buildLotUpdate(
        original: ItemLot,
        quantityText: String,
        expiryText: String,
        openedText: String,
        memoText: String,
        expiryType: String,
        today: LocalDate,
    ): LotInputResult<LotUpdateInput> {
        val qty = ConsumePresets.parseQuantity(quantityText)?.let { ConsumePresets.round2(it) }
        if (qty == null || qty <= 0.0) return LotInputResult.Invalid("수량은 0보다 커야 해요.")

        val newExpiry = if (expiryType == EXPIRY_NONE || expiryText.isBlank()) {
            null
        } else {
            parseDate(expiryText, today)?.toString()
                ?: return LotInputResult.Invalid(dateErrorMessage(expiryText, "기한 날짜를 YYYY-MM-DD 형식으로 입력해 주세요.", today))
        }
        val newOpened = if (openedText.isBlank()) {
            null
        } else {
            val d = parseDate(openedText, today)
                ?: return LotInputResult.Invalid(dateErrorMessage(openedText, "개봉일을 YYYY-MM-DD 형식으로 입력해 주세요.", today))
            if (d.isAfter(today)) return LotInputResult.Invalid("개봉일은 오늘 이후로 정할 수 없어요.")
            d.toString()
        }
        val newMemo = memoText.trim().takeIf { it.isNotEmpty() }
        if (newMemo != null && newMemo.length > MAX_MEMO) return LotInputResult.Invalid("메모는 ${MAX_MEMO}자 이내로 입력해 주세요.")

        val qtyChanged = abs(qty - original.quantity) > EPSILON
        val expiryChanged = expiryType != EXPIRY_NONE && newExpiry != original.expiryDate
        val openedChanged = newOpened != original.openedAt
        val memoChanged = newMemo != original.memo
        return LotInputResult.Ok(
            LotUpdateInput(
                quantity = qty.takeIf { qtyChanged },
                expiryDate = newExpiry.takeIf { expiryChanged },
                clearExpiryDate = expiryChanged && newExpiry == null,
                openedAt = newOpened.takeIf { openedChanged },
                clearOpenedAt = openedChanged && newOpened == null,
                memo = newMemo.takeIf { memoChanged },
                clearMemo = memoChanged && newMemo == null,
            ),
        )
    }

    // ---- 알림 문구 (명세 5절 알림) ----

    /**
     * 가장 빠른 기한(= 품목 `expiry_date`)을 가진 ACTIVE 묶음들의 수량 합.
     * 묶음이 2개 미만이거나 기한이 없으면 null (기존 문구 유지).
     */
    fun <T> earliestLotQuantity(
        lots: List<T>,
        itemExpiryDate: String?,
        quantity: (T) -> Double,
        expiryDate: (T) -> String?,
    ): Double? {
        if (lots.size < 2 || itemExpiryDate == null) return null
        val matching = lots.filter { expiryDate(it) == itemExpiryDate }
        if (matching.isEmpty()) return null
        return ConsumePresets.round2(matching.sumOf(quantity))
    }

    /** 알림에 쓰는 품목 이름: 묶음이 2개 이상이면 `김 1봉`, 아니면 `김`. */
    fun notificationLabel(name: String, unit: String, earliestLotQuantity: Double?): String =
        if (earliestLotQuantity == null) {
            name
        } else {
            "$name ${ConsumePresets.formatQuantity(earliestLotQuantity)}${unitLabel(unit)}"
        }

    /** `김 1봉이 내일까지예요` 같은 한 줄 문구. */
    fun expiryPhrase(label: String, dDay: Int): String {
        if (dDay < 0) return "${label}의 기한이 ${abs(dDay)}일 지났어요"
        val subject = label + subjectParticle(label)
        return when {
            dDay == 0 -> "$subject 오늘까지예요"
            dDay == 1 -> "$subject 내일까지예요"
            else -> "$subject ${dDay}일 남았어요"
        }
    }

    /** 주격 조사 `이`/`가`. 마지막 글자가 한글이 아니면 숫자 읽기 기준으로 고른다. */
    fun subjectParticle(word: String): String {
        val last = word.trimEnd().lastOrNull() ?: return "이"
        if (last in '가'..'힣') return if ((last - '가') % 28 != 0) "이" else "가"
        // 0 영 1 일 3 삼 6 육 7 칠 8 팔 → 받침 있음 / 2 이 4 사 5 오 9 구 → 받침 없음
        if (last.isDigit()) return if (last in "013678") "이" else "가"
        return "이"
    }

    /** Phase 117: 서버가 받는 날짜 범위(1900-01-01~9999-12-31). 밖이면 [parseDate] 가 `null`. */
    val MIN_DATE: LocalDate = LocalDate.of(1900, 1, 1)
    val MAX_DATE: LocalDate = LocalDate.of(9999, 12, 31)
    const val DATE_RANGE_MESSAGE = "1900-01-01~9999-12-31 사이 날짜를 입력해 주세요."

    /** `YYYY-MM-DD`(Phase 155: 점·빗금·8자리 표기 포함)이고 [MIN_DATE]~[MAX_DATE] 안일 때만 날짜. */
    fun parseDate(raw: String, today: LocalDate = ExpiryDateText.todayKst()): LocalDate? =
        parseDateFormat(raw, today)?.takeIf { !it.isBefore(MIN_DATE) && !it.isAfter(MAX_DATE) }

    /** Phase 157: 보낼 값. 해석되면 `YYYY-MM-DD`, 아니면 `null`(포장지 표기를 그대로 보내 422 가 나지 않게). */
    fun isoDateOrNull(raw: String?, today: LocalDate = ExpiryDateText.todayKst()): String? =
        raw?.takeIf { it.isNotBlank() }?.let { parseDate(it, today)?.toString() }

    /**
     * Phase 117: [parseDate] 가 `null` 인 이유 문구. 형식은 맞지만 범위 밖이면 [DATE_RANGE_MESSAGE], 아니면 [formatMessage].
     * Phase 157: 두 자리 연도가 1년 넘게 지난 날짜면 [ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE].
     */
    fun dateErrorMessage(raw: String, formatMessage: String, today: LocalDate = ExpiryDateText.todayKst()): String =
        when {
            ExpiryDateText.isTwoDigitYearTooOld(raw, today) -> ExpiryDateText.TWO_DIGIT_YEAR_MESSAGE
            parseDateFormat(raw, today) != null -> DATE_RANGE_MESSAGE
            else -> formatMessage
        }

    /** Phase 155: `2027.01.15`·`27.1.15`·`20270115` 같은 포장지 표기도 받는다([ExpiryDateText]). */
    private fun parseDateFormat(raw: String, today: LocalDate): LocalDate? = ExpiryDateText.parse(raw, today)

    const val EXPIRY_NONE = "NONE"
    const val MAX_OPEN_DAYS = 365
    const val MAX_MEMO = 200
    private const val EPSILON = 0.000_001
}

data class LotBadges(val lotCountLabel: String?, val showOpened: Boolean)

/** 등록 탭의 수량+기한 한 행. */
data class LotDraftRow(val quantity: Double, val expiryDate: String)

/** 생성·추가할 묶음 1개 (네트워크 DTO 로 바꾸기 전 형태). */
data class LotInput(val quantity: Double, val expiryDate: String?, val memo: String? = null)

sealed interface CreateLotsPlan {
    data class Single(val lot: LotInput) : CreateLotsPlan
    data class Multiple(val lots: List<LotInput>) : CreateLotsPlan {
        val totalQuantity: Double get() = ConsumePresets.round2(lots.sumOf { it.quantity })
    }
    data class Invalid(val message: String) : CreateLotsPlan
}

sealed interface LotInputResult<out T> {
    data class Ok<T>(val value: T) : LotInputResult<T>
    data class Invalid(val message: String) : LotInputResult<Nothing>
}

/** 개봉 후 기한 선택지. */
sealed interface OpenExpiryChoice {
    data object KeepOriginal : OpenExpiryChoice
    data class DaysFromToday(val days: Int) : OpenExpiryChoice
    data class Date(val isoDate: String) : OpenExpiryChoice
}

/** 개봉 요청 값. [expiryDate] 가 null 이면 원래 기한 유지. */
data class OpenLotInput(val quantity: Double, val expiryDate: String?)

data class LotUpdateInput(
    val quantity: Double? = null,
    val expiryDate: String? = null,
    val clearExpiryDate: Boolean = false,
    val openedAt: String? = null,
    val clearOpenedAt: Boolean = false,
    val memo: String? = null,
    val clearMemo: Boolean = false,
) {
    val isEmpty: Boolean
        get() = quantity == null && expiryDate == null && !clearExpiryDate &&
            openedAt == null && !clearOpenedAt && memo == null && !clearMemo
}
