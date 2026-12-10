package com.fridge.manager.domain.item

import kotlin.math.roundToInt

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

    fun round2(value: Double): Double = (value * 100.0).roundToInt() / 100.0

    fun formatQuantity(value: Double): String {
        val rounded = round2(value)
        return if (rounded % 1.0 == 0.0) {
            rounded.toLong().toString()
        } else {
            rounded.toString().trimEnd('0').trimEnd('.')
        }
    }
}
