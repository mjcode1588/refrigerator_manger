package com.fridge.manager.domain.item

/** 유통기한 알림에 올릴 품목 1개. [earliestLotQuantity] 는 묶음 2개 이상일 때만 값이 있다 (Phase 36). */
data class ExpiryAlertEntry(
    val name: String,
    val unit: String,
    val locationPath: String,
    val expiryDate: String?,
    val dDay: Int?,
    val earliestLotQuantity: Double? = null,
)

/** [lines]: Phase 214 — 알림을 펼쳤을 때 보일 품목별 줄(품목이 둘 이상일 때만). */
data class ExpiryNotificationContent(val title: String, val body: String, val lines: List<String> = emptyList())

/**
 * 하루 1회 유통기한 요약 알림 문구.
 * 기존 문구를 유지하되, 묶음이 2개 이상인 품목은 가장 빠른 기한 묶음의 수량을 붙인다
 * (예: `김 1봉이 내일까지예요`). 명세: `06-item-lots.md` 5절 알림.
 */
object ExpiryNotificationText {
    fun build(alerts: List<ExpiryAlertEntry>): ExpiryNotificationContent? {
        val first = alerts.firstOrNull() ?: return null
        val label = ItemLots.notificationLabel(first.name, first.unit, first.earliestLotQuantity)
        if (alerts.size > 1) {
            return ExpiryNotificationContent(
                title = "⏰ 유통기한 확인 필요 (${alerts.size}건)",
                body = "$label 외 ${alerts.size - 1}개 품목의 기한을 확인하세요.",
                lines = lines(alerts),
            )
        }
        val body = if (first.earliestLotQuantity != null && first.dDay != null) {
            "${ItemLots.expiryPhrase(label, first.dDay)} · ${first.locationPath}"
        } else {
            "${first.locationPath} · 기한 ${first.expiryDate}"
        }
        // Phase 184: 이미 지난 품목 하나만 알릴 때는 `임박`이라고 하지 않는다
        val heading = if (first.dDay != null && first.dDay < 0) "유통기한 지남" else "유통기한 임박"
        return ExpiryNotificationContent(title = "⏰ $heading: $label", body = body)
    }

    /** Phase 214: 펼친 알림의 줄 — 기한이 빠른 것부터 [MAX_LINES]개, 넘으면 마지막에 `외 N개`. */
    const val MAX_LINES = 5

    fun lines(alerts: List<ExpiryAlertEntry>): List<String> {
        val sorted = alerts.sortedBy { it.dDay ?: Int.MAX_VALUE }
        val shown = sorted.take(MAX_LINES).map { entry ->
            val label = ItemLots.notificationLabel(entry.name, entry.unit, entry.earliestLotQuantity)
            "$label · ${dDayText(entry.dDay, entry.expiryDate)}"
        }
        val rest = sorted.size - shown.size
        return if (rest > 0) shown + "외 ${rest}개" else shown
    }

    private fun dDayText(dDay: Int?, expiryDate: String?): String = when {
        dDay == null -> "기한 ${expiryDate.orEmpty()}".trim()
        dDay < 0 -> "${-dDay}일 지남"
        dDay == 0 -> "오늘까지"
        dDay == 1 -> "내일까지"
        else -> "${dDay}일 남음"
    }
}
