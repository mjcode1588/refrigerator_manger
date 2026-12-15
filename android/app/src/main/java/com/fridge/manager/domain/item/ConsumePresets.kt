package com.fridge.manager.domain.item

import java.math.BigDecimal
import java.math.RoundingMode

/** 부분 소비 카드의 원터치 프리셋 1개. [consumed] 는 이 프리셋을 누르면 채워질 "먹은 양". */
data class ConsumePreset(
    val key: String,
    val title: String,
    val subtitle: String,
    val consumed: Double,
)

/**
 * 부분 소비 프리셋 묶음.
 * [perUnit] 은 "여러 개 중 1개를 일부만 먹음"용 (Phase 35) — 조건에 맞지 않으면 빈 목록.
 * [whole] 은 전체 수량 기준 비율 프리셋.
 */
data class ConsumePresetGroups(
    val unitLabel: String,
    val perUnit: List<ConsumePreset>,
    val whole: List<ConsumePreset>,
)

object ConsumePresets {
    /** 1개 단위 프리셋을 보여주지 않는 무게·부피 단위 (소문자 비교). */
    private val MEASURE_UNITS = setOf(
        "g", "kg", "mg", "ml", "l", "cc",
        "그램", "킬로그램", "리터", "밀리리터",
    )

    fun isCountableUnit(unit: String): Boolean =
        unit.trim().lowercase() !in MEASURE_UNITS

    fun build(totalQty: Double, unit: String): ConsumePresetGroups {
        val total = totalQty.coerceAtLeast(0.0)
        val unitLabel = unit.trim().ifEmpty { "개" }
        val showPerUnit = total > 1.0 && isCountableUnit(unit)

        val perUnit = if (showPerUnit) {
            listOf(
                Triple("unit_quarter", "1/4", 0.25),
                Triple("unit_half", "반", 0.5),
                Triple("unit_whole", "1$unitLabel 다", 1.0),
            )
                .filter { (_, _, eaten) -> eaten <= total }
                .map { (key, title, eaten) ->
                    ConsumePreset(
                        key = key,
                        title = title,
                        subtitle = "${formatQuantity(round2(total - eaten))}$unitLabel 남음",
                        consumed = eaten,
                    )
                }
        } else {
            emptyList()
        }

        val wholeSpecs = if (showPerUnit) {
            listOf(
                Triple("whole_quarter", "전체 1/4", "75% 남음") to 0.25,
                Triple("whole_half", "전체 절반", "50% 남음") to 0.5,
                Triple("whole_three_quarters", "전체 3/4", "25% 남음") to 0.75,
                Triple("whole_all", "전부 먹음", "소비 완료") to 1.0,
            )
        } else {
            listOf(
                Triple("whole_quarter", "1/4 먹음", "75% 남음") to 0.25,
                Triple("whole_half", "절반 먹음", "50% 남음") to 0.5,
                Triple("whole_three_quarters", "3/4 먹음", "25% 남음") to 0.75,
                Triple("whole_all", "전부 먹음", "소비 완료") to 1.0,
            )
        }
        val whole = wholeSpecs.map { (labels, ratio) ->
            ConsumePreset(
                key = labels.first,
                title = labels.second,
                subtitle = labels.third,
                consumed = round2(total * ratio),
            )
        }
        return ConsumePresetGroups(unitLabel = unitLabel, perUnit = perUnit, whole = whole)
    }

    /**
     * 소수 둘째 자리 반올림. Phase 79: 서버 `q2`(ROUND_HALF_EVEN)와 같게 [BigDecimal] 로 계산해
     * `Int` 범위(약 2,147만)를 넘는 수량도 그대로 둔다. 유한하지 않은 값(NaN·무한대)은 바꾸지 않는다.
     */
    fun round2(value: Double): Double {
        if (!value.isFinite()) return value
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_EVEN).toDouble()
    }

    fun formatQuantity(value: Double): String {
        if (!value.isFinite()) return value.toString()
        // Phase 79: 큰 수량도 지수 표기(9.99E7) 없이 보여 준다
        val plain = BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_EVEN)
            .stripTrailingZeros()
            .toPlainString()
        return if (plain == "-0") "0" else plain
    }

    /**
     * Phase 79: 사용자가 입력한 수량 문자열을 숫자로 바꾼다. 앞뒤 공백은 무시하고,
     * 쉼표 1개 뒤에 1~2자리가 오면(`1,5`) 소수점으로 본다. `1,000` 같은 천 단위 구분이나
     * `NaN`·`Infinity`·지수 표기처럼 유한한 십진수가 아닌 값은 `null`.
     */
    fun parseQuantity(text: String): Double? {
        val trimmed = text.trim()
        val normalized = if (DECIMAL_COMMA.matches(trimmed)) trimmed.replace(',', '.') else trimmed
        if (!PLAIN_DECIMAL.matches(normalized)) return null
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private val DECIMAL_COMMA = Regex("""[+-]?\d+,\d{1,2}""")
    private val PLAIN_DECIMAL = Regex("""[+-]?(\d+(\.\d*)?|\.\d+)""")
}
