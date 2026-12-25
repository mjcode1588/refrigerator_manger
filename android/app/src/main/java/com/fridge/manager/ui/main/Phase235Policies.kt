package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.model.ActivityLogItem
import java.time.LocalDate
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Phase 235: 활동 기록 한 줄에 "무엇이 바뀌었는지"를 짧게 붙인다(`2개 추가 · 유통기한 12/30`, `3개 → 1개`, `1개 버림`).
 *
 * 서버가 기록에 남기는 `detail`(JSON 객체)을 읽는다. 예전 기록·앞으로 바뀔 서버를 생각해 값이 없거나
 * 형식이 달라도 죽지 않고, 쓸 만한 내용이 없으면 `null` 을 돌려준다(그러면 지금처럼 이름만 보인다).
 * 품목(`ITEM`) 기록만 본다 — 장보기·보관 장소 기록의 `detail` 은 모양이 다르다.
 */
object ActivityDetailText {
    private const val SEP = " · "
    private const val UNIT_MAX = 10
    private const val NOTE_MAX = 40

    fun of(action: String?, detail: Map<String, JsonElement>?, entityType: String? = "ITEM"): String? {
        if (detail.isNullOrEmpty()) return null
        if (entityType != null && !entityType.trim().equals("ITEM", ignoreCase = true)) return null
        return runCatching { build(action?.trim()?.uppercase().orEmpty(), detail) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    private fun build(action: String, detail: Map<String, JsonElement>): String? {
        val unit = text(detail["unit"])?.take(UNIT_MAX).orEmpty()
        fun qty(value: Double): String = ItemLots.quantityLabel(value, unit)
        val quantity = number(detail["quantity"])
        return when (action) {
            "CREATED" -> when {
                text(detail["source"]) == "shopping_list" -> "장보기 목록에서 넣음"
                quantity != null && quantity > 0.0 -> {
                    val lotCount = number(detail["lot_count"])?.toInt() ?: 0
                    join("${qty(quantity)} 등록", if (lotCount > 1) "묶음 ${lotCount}개" else null)
                }
                else -> null
            }
            // 수량을 줄여 묶음에서 차감했을 때만 서버가 `lots` 를 남긴다(그 밖의 수정은 무엇이 바뀌었는지 알 수 없다)
            "UPDATED" -> if (quantity != null && hasEntries(detail["lots"])) "${qty(quantity)}로 줄임" else null
            "CONSUMED" -> consumed(detail, ::qty)
            "DISCARDED" -> {
                val amount = quantity?.takeIf { it > 0.0 } ?: lotsTotal(detail["lots"])
                amount?.let { "${qty(it)} 버림" }
            }
            "LOT_ADDED" -> join(
                quantity?.takeIf { it > 0.0 }?.let { "${qty(it)} 추가" },
                shortDate(detail["expiry_date"])?.let { "유통기한 $it" },
            )
            "LOT_UPDATED" -> lotUpdated(detail, ::qty)
            "LOT_OPENED" -> quantity?.takeIf { it > 0.0 }?.let { "${qty(it)} 개봉" } ?: "개봉"
            "LOT_DISCARDED" -> quantity?.takeIf { it > 0.0 }?.let { "${qty(it)} 버림" }
            "RESTORED" -> quantity?.takeIf { it > 0.0 }?.let { "${qty(it)}로 되돌림" }
            else -> null
        }
    }

    private fun consumed(detail: Map<String, JsonElement>, qty: (Double) -> String): String? {
        val consumed = number(detail["consumed"]) ?: return null
        val remaining = number(detail["remaining"])
        val amount = when {
            remaining != null && remaining > 0.0 -> "${qty(consumed)} 소비 (남음: ${qty(remaining)})"
            remaining == 0.0 -> "${qty(consumed)} 전량 소비"
            else -> "${qty(consumed)} 소비"
        }
        val note = text(detail["note"])?.trim()?.takeIf { it.isNotEmpty() }?.let(::clip)
        return join(amount, note)
    }

    /** `before`·`after` 에는 바뀐 항목만 들어 있다(`quantity`·`expiry_date`·`opened_at`·`memo`). */
    private fun lotUpdated(detail: Map<String, JsonElement>, qty: (Double) -> String): String? {
        val after = detail["after"] as? JsonObject ?: return null
        val before = detail["before"] as? JsonObject
        val parts = mutableListOf<String?>()
        if ("quantity" in after) {
            val to = number(after["quantity"])
            val from = number(before?.get("quantity"))
            parts += when {
                to != null && from != null -> "${qty(from)} → ${qty(to)}"
                to != null -> "수량 ${qty(to)}"
                else -> null
            }
        }
        if ("expiry_date" in after) {
            parts += when {
                after["expiry_date"] is JsonNull -> "유통기한 지움"
                else -> shortDate(after["expiry_date"])?.let { "유통기한 $it" }
            }
        }
        if ("opened_at" in after) {
            parts += when {
                after["opened_at"] is JsonNull -> "개봉 취소"
                else -> shortDate(after["opened_at"])?.let { "개봉 $it" }
            }
        }
        if ("memo" in after) {
            parts += if (text(after["memo"]).isNullOrBlank()) "메모 지움" else "메모 수정"
        }
        return join(*parts.toTypedArray())
    }

    private fun join(vararg parts: String?): String? =
        parts.filterNot { it.isNullOrBlank() }.takeIf { it.isNotEmpty() }?.joinToString(SEP)

    private fun clip(value: String): String {
        val oneLine = value.replace(Regex("\\s+"), " ")
        return if (oneLine.length > NOTE_MAX) oneLine.take(NOTE_MAX) + "…" else oneLine
    }

    /** 유한하고 0 이상인 수만(문자열 `"3"` 도 받는다). 참·거짓·객체·배열·null 은 `null`. */
    private fun number(element: JsonElement?): Double? {
        val primitive = element as? JsonPrimitive ?: return null
        if (primitive is JsonNull || primitive.booleanOrNull != null && !primitive.isString) return null
        return primitive.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 }
    }

    /** JSON 문자열만(숫자·객체는 `null`). */
    private fun text(element: JsonElement?): String? =
        (element as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

    private fun hasEntries(element: JsonElement?): Boolean = (element as? JsonArray)?.isNotEmpty() == true

    private fun lotsTotal(element: JsonElement?): Double? {
        val lots = element as? JsonArray ?: return null
        val total = lots.sumOf { number((it as? JsonObject)?.get("quantity")) ?: 0.0 }
        return total.takeIf { it > 0.0 && it.isFinite() }
    }

    /** `2026-12-30`·`2026-12-30T09:00:00Z` → `12/30`. 날짜로 읽지 못하면 `null`(원문을 그대로 보이지 않는다). */
    private fun shortDate(element: JsonElement?): String? {
        val raw = text(element)?.trim()?.take(10) ?: return null
        if (runCatching { LocalDate.parse(raw) }.isFailure) return null
        return ItemLots.shortDate(raw)
    }
}

/** Phase 235: 활동 기록 줄 본문. 전체 기록은 `닉네임 · 이름 · 바뀐 내용`, 품목 기록 창은 이름 대신 `닉네임 · 바뀐 내용`. */
object ActivityRowText {
    /** 전체 활동 기록. 소비(`CONSUMED`)는 이름 뒤에 이미 양이 붙어 있어 그대로 둔다. */
    fun general(log: ActivityLogItem): String {
        val base = ActivityActionLabel.rowText(log)
        val detail = detailOf(log) ?: return base
        if (log.actionType.trim().equals("CONSUMED", ignoreCase = true)) return base
        return "$base · $detail"
    }

    /** 품목 상세 창의 `이 품목 기록` — 줄마다 같은 품목 이름 대신 바뀐 내용을 보인다. 내용이 없으면 지금 문구. */
    fun itemHistory(log: ActivityLogItem): String {
        val detail = detailOf(log) ?: return ActivityActionLabel.rowText(log)
        return "${log.actorNickname} · $detail"
    }

    /** 바뀐 내용이 붙으면 줄이 길어지므로 두 줄까지 쓴다. */
    fun hasDetail(log: ActivityLogItem): Boolean = detailOf(log) != null

    private fun detailOf(log: ActivityLogItem): String? = log.detailText?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Phase 235: 추천 조건의 `원하는 스타일` 빠른 칩. 누르면 입력칸에 쉼표로 이어 붙이고, 이미 있으면 뺀다.
 * 서버는 스타일을 120자까지 받는다(`style_preference`) — 넘으면 붙이지 않는다.
 */
object MenuStyleChips {
    const val MAX_LENGTH = 120
    const val FULL_MESSAGE = "스타일은 ${MAX_LENGTH}자까지 쓸 수 있어요."

    /** 입력칸 아래 안내: 스타일은 `이번만 뺄 재료`와 달리 다음 추천에도 남는다. */
    const val REMEMBERED_HINT = "다음 추천에도 기억해요. 지우면 적용하지 않아요."
    val CHIPS = listOf("국물 요리", "아이 반찬", "간단하게", "매콤하게", "담백하게")

    private val SEPARATORS = charArrayOf(',', '，', '、')

    private fun tokens(current: String): List<String> =
        current.split(*SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }

    fun isSelected(current: String, chip: String): Boolean {
        val target = chip.trim()
        return target.isNotEmpty() && tokens(current).any { it == target }
    }

    /** 있으면 빼고 없으면 끝에 붙인다. 붙였을 때 [MAX_LENGTH] 를 넘으면 그대로 돌려준다. */
    fun toggle(current: String, chip: String): String {
        val target = chip.trim()
        if (target.isEmpty()) return current
        val existing = tokens(current)
        if (target in existing) return existing.filter { it != target }.joinToString(", ")
        val added = (existing + target).joinToString(", ")
        return if (length(added) > MAX_LENGTH) current else added
    }

    /** 누른 칩이 길이 때문에 붙지 않았는지(안내 문구를 보일 때 쓴다). */
    fun isRejected(current: String, chip: String): Boolean =
        !isSelected(current, chip) && toggle(current, chip) == current && chip.isNotBlank()

    /** 입력칸에 직접 쓸 때도 [MAX_LENGTH] 글자(코드 포인트)까지만. */
    fun limit(text: String): String =
        if (length(text) <= MAX_LENGTH) text else text.substring(0, text.offsetByCodePoints(0, MAX_LENGTH))

    private fun length(text: String): Int = text.codePointCount(0, text.length)
}

/**
 * Phase 235: 가구별로 기억하는 `원하는 스타일`을 저장 문자열([MenuConditionDefaults.encode])에 넣는 방법.
 * 사용자가 쓴 글에는 `|`·`=`·줄바꿈이 들어갈 수 있어, UTF-8 → URL-safe Base64(패딩 없음, `A-Za-z0-9-_` 만)로 바꿔
 * `style=...` 한 칸으로 넣는다. 예전 앱은 모르는 키를 건너뛰므로 그대로 읽힌다.
 */
object MenuStyleStorage {
    const val KEY = "style"

    /** 스타일만 바뀌었을 때 저장을 미루는 시간(글자를 칠 때마다 저장하지 않게). */
    const val SAVE_DEBOUNCE_MS = 600L

    /** 저장할 모양: 줄바꿈 등은 빈칸으로, 앞뒤 공백 제거, [MenuStyleChips.MAX_LENGTH] 까지. */
    fun normalize(style: String?): String =
        MenuStyleChips.limit(style.orEmpty().replace(Regex("[\\r\\n\\t\\u0000-\\u001F]+"), " ").trim()).trim()

    /** 비어 있으면 `null`(칸 자체를 쓰지 않는다 — 예전 저장 문자열과 똑같다). */
    fun encode(style: String?): String? {
        val normalized = normalize(style)
        if (normalized.isEmpty()) return null
        return Base64.getUrlEncoder().withoutPadding().encodeToString(normalized.toByteArray(Charsets.UTF_8))
    }

    /** 깨졌거나 없으면 빈 문자열. */
    fun decode(raw: String?): String {
        if (raw.isNullOrBlank() || raw.length > MenuStyleChips.MAX_LENGTH * 8) return ""
        return runCatching { normalize(String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)) }.getOrDefault("")
    }
}

/** Phase 235: 가구 참여 단계의 초대 코드 안내 — 가입할 때 쓴 `가족 등록코드`와 다른 코드라는 것과 받는 곳. */
object InviteCodeHelp {
    const val DIFFERENT_FROM_REGISTRATION =
        "가입할 때 쓴 등록코드와는 다른 코드예요. 우리집을 먼저 만든 가족의 전체 탭 > 가족 초대 코드에서 받을 수 있어요."
}
