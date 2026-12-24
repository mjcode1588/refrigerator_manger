package com.fridge.manager.domain.item

import com.fridge.manager.core.error.UserFacingException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.time.LocalDate

/** 외부 AI 챗봇이 돌려준 JSON 의 품목 1개 (아직 가구 카테고리·보관 장소와 매칭하지 않은 원본). */
data class AiImportedItem(
    val name: String,
    val category: String? = null,
    val location: String? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    val expiryType: String = AiItemImport.EXPIRY_NONE,
    val expiryDate: String? = null,
    val memo: String? = null,
)

/** 가구 카테고리 코드·보관 장소 ID 로 매칭을 끝낸 품목. `null` 은 "기본값 유지". */
data class ResolvedItemImport(
    val name: String,
    val categoryCode: String?,
    val locationId: Long?,
    val quantity: Double?,
    val unit: String?,
    val expiryType: String,
    val expiryDate: String?,
    val memo: String?,
    /** Phase 175: 한 번에 등록으로 보냈지만 결과를 모르는 품목의 보낸 방법. 다시 보낼 때 그대로 쓴다. */
    val attempt: ImportAttempt? = null,
)

/**
 * Phase 175: 서버가 같은 품목을 두 번 만들지 않게 고정한 중복 방지 키와 방식.
 * [lotTargetId]가 있으면 그 품목에 묶음으로 더하기, 없으면 새 품목 등록이다. 그사이 목록이 바뀌어도 방식을 바꾸지 않는다.
 */
data class ImportAttempt(val key: String, val lotTargetId: Long?, val atMs: Long)

data class ImportCategory(val code: String, val name: String)

data class ImportLocation(val id: Long, val name: String, val fullPath: String)

class AiItemImportException(message: String) : Exception(message), UserFacingException

/**
 * Phase 28: 외부 AI 챗봇(ChatGPT·Claude·Gemini 등) 사진 인식 결과를 품목 등록 폼으로 가져온다.
 * 앱은 LLM 을 호출하지 않는다 — 프롬프트를 만들어 주고, 챗봇이 돌려준 JSON 을 해석할 뿐이다.
 */
object AiItemImport {
    const val MAX_ITEMS = 30
    const val EXPIRY_USE_BY = "USE_BY"
    const val EXPIRY_BEST_BEFORE = "BEST_BEFORE"
    const val EXPIRY_NONE = "NONE"

    private const val MAX_NAME_LENGTH = 100
    private const val MAX_UNIT_LENGTH = 20
    private const val MAX_MEMO_LENGTH = 500
    private val EXPIRY_TYPES = setOf(EXPIRY_USE_BY, EXPIRY_BEST_BEFORE, EXPIRY_NONE)
    private val json = Json { isLenient = true }

    /** 챗봇에 사진과 함께 붙여 넣을 안내 프롬프트. */
    fun buildPrompt(
        categories: List<ImportCategory>,
        locations: List<ImportLocation>,
        today: LocalDate = LocalDate.now(CalculateDDayUseCase.KST_ZONE),
        noLabelExpiry: NoLabelExpiry = NoLabelExpiry(NoLabelExpiryMode.NONE, today),
    ): String {
        // Phase 169: 기한 표시가 없는 식재료의 보관 기간
        val noLabelRules = noLabelExpiry.promptRules()
        val shelfLifeFields = if (noLabelRules == null) "" else ", \"shelf_life_days\": null, \"purchase_date\": null"
        // 검색으로 알아낸 기간까지 `지어낸 값`으로 보고 비우지 않게 한다
        val guessException = if (noLabelRules == null) "" else " 단, shelf_life_days와 purchase_date, 그 근거를 적은 memo는 예외입니다."
        val shelfLifeLines = noLabelRules.orEmpty().joinToString("") { "\n- $it" }
        val categoryLines = categories.joinToString("\n") { "- ${it.code}: ${it.name}" }
            .ifBlank { "- ETC: 기타" }
        // Phase 88: 이름이 같은 장소(예: 두 냉장고의 `냉장실`)를 구분하도록 전체 경로를 보여 준다
        val locationNames = locations.map { it.displayPath() }.distinct()
        val locationLine = if (locationNames.isEmpty()) {
            "null"
        } else {
            locationNames.joinToString(", ") { "\"$it\"" }
        }
        return """
            |첨부한 사진(식재료·제품 사진, 유통기한/소비기한 표시 사진)을 보고 냉장고 관리 앱에 등록할 품목 정보를 JSON으로 만들어 주세요.
            |
            |오늘 날짜: $today
            |
            |[출력 형식] 아래 형식의 JSON만 출력하세요. 설명 문장이나 코드 블록 표시(```)는 넣지 마세요.
            |{"items": [
            |  {"name": "품목 이름", "category": "카테고리 코드", "location": "보관 장소 이름", "quantity": 1, "unit": "개", "expiry_type": "BEST_BEFORE", "expiry_date": "YYYY-MM-DD"$shelfLifeFields, "memo": null}
            |]}
            |
            |[규칙]
            |- 사진에 보이는 품목마다 items 배열에 하나씩 넣습니다. (최대 ${MAX_ITEMS}개)
            |- name: 한국어로 간단히 씁니다. (예: "우유", "닭가슴살", "대파")
            |- category: 아래 [카테고리]의 코드 중 가장 알맞은 것 하나를 씁니다.
            |- location: 아래 [보관 장소] 중 가장 알맞은 것 하나를 경로 그대로 쓰고, 판단하기 어려우면 null로 둡니다.
            |- quantity: 숫자만 씁니다. 알 수 없으면 1.
            |- unit: 개, 팩, 봉, 병, g, kg, ml, L 처럼 짧게 씁니다. 알 수 없으면 "개".
            |- expiry_type: 포장에 "소비기한"이면 "USE_BY", "유통기한"이면 "BEST_BEFORE", 기한 표시가 없으면 "NONE".
            |- expiry_date: 사진에서 읽은 날짜를 YYYY-MM-DD로 씁니다. 연도가 없으면 오늘 날짜 기준으로 가장 가까운 미래 날짜로 정합니다. 날짜를 읽을 수 없으면 null로 두고 추측하지 않습니다.
            |- 제조일자·제조일·생산일·포장일·LOT/로트 번호는 유통기한·소비기한이 아닙니다. 이 날짜는 절대 expiry_date에 넣지 않습니다.
            |- 포장에 "제조일로부터 N개월까지"·"제조일로부터 N년까지"처럼 적혀 있으면 제조일자에 그 기간을 더한 날짜를 expiry_date로 씁니다.
            |- 읽은 기한 날짜가 오늘 날짜보다 이전이면 제조일자를 잘못 읽은 것이 아닌지 다시 확인합니다. 확실하지 않으면 expiry_date를 null로 두고 memo에 "제조일 YYYY-MM-DD"를 적습니다.$shelfLifeLines
            |- memo: 브랜드·용량·개봉 여부 등 참고할 내용이 있으면 짧게 쓰고, 없으면 null.
            |- 사진에서 확인할 수 없는 값은 지어내지 말고 null로 둡니다.$guessException
            |
            |[카테고리]
            |$categoryLines
            |
            |[보관 장소]
            |$locationLine
        """.trimMargin()
    }

    /** 챗봇 응답에서 품목 목록을 꺼낸다. 실패 시 [AiItemImportException] (사용자에게 보여 줄 문구). */
    /**
     * [purchaseDate]: 화면에서 고른 산 날짜. 답에 `purchase_date` 가 없을 때 쓴다(없으면 오늘).
     * Phase 187: 챗봇이 산 날짜를 빼먹어도 화면에 안내한 날짜(`산 날짜부터 N일 뒤`)와 같게 계산한다.
     */
    fun parse(
        text: String,
        today: LocalDate = LocalDate.now(CalculateDDayUseCase.KST_ZONE),
        purchaseDate: LocalDate? = null,
    ): List<AiImportedItem> {
        val root = extractJson(text)
            ?: throw AiItemImportException("JSON을 찾을 수 없습니다. AI의 답변 전체를 복사해 붙여 넣어 주세요.")
        val elements: List<JsonElement> = when (root) {
            is JsonArray -> root
            is JsonObject -> when (val items = root["items"]) {
                is JsonArray -> items
                is JsonObject -> listOf(items)
                else -> listOf(root)
            }
            else -> emptyList()
        }
        val items = elements.mapNotNull { element -> (element as? JsonObject)?.let { toItem(it, today, purchaseDate) } }.take(MAX_ITEMS)
        if (items.isEmpty()) {
            throw AiItemImportException("이름이 있는 품목을 찾지 못했습니다. AI의 답변을 다시 확인해 주세요.")
        }
        return items
    }

    /** 가구 카테고리·보관 장소와 매칭한다. 일치하지 않는 값은 `null`(기본값 유지). */
    fun resolve(
        item: AiImportedItem,
        categories: List<ImportCategory>,
        locations: List<ImportLocation>,
    ): ResolvedItemImport {
        val categoryKey = item.category?.trim().orEmpty()
        val categoryCode = if (categoryKey.isEmpty()) {
            null
        } else {
            (
                categories.firstOrNull { it.code.equals(categoryKey, ignoreCase = true) }
                    ?: categories.firstOrNull { it.name.trim().equals(categoryKey, ignoreCase = true) }
                )?.code
        }
        val locationKey = item.location?.trim().orEmpty()
        val locationId = if (locationKey.isEmpty()) {
            null
        } else {
            matchLocation(locationKey, locations)?.id
        }
        return ResolvedItemImport(
            name = item.name,
            categoryCode = categoryCode,
            locationId = locationId,
            quantity = item.quantity,
            unit = item.unit,
            expiryType = item.expiryType,
            expiryDate = item.expiryDate,
            memo = item.memo,
        )
    }

    /**
     * Phase 88: 전체 경로가 같으면 그 장소, 아니면 이름이 하나뿐일 때만 그 장소. 이름이 같은 장소가 여럿이면
     * 첫 장소에 넣지 않고 `null`(화면 기본 장소 유지) — 사용자가 직접 고른다.
     */
    internal fun matchLocation(key: String, locations: List<ImportLocation>): ImportLocation? {
        val normalizedKey = normalizePath(key)
        locations.firstOrNull { normalizePath(it.displayPath()).equals(normalizedKey, ignoreCase = true) }
            ?.let { return it }
        val byName = locations.filter { it.name.trim().equals(key.trim(), ignoreCase = true) }
        return byName.singleOrNull()
    }

    private fun ImportLocation.displayPath(): String = fullPath.trim().ifBlank { name.trim() }

    /** `냉장고>냉장실`, `냉장고 >  냉장실` 처럼 구분자 주변 공백이 달라도 같은 경로로 본다. */
    private fun normalizePath(path: String): String =
        path.split('>').joinToString(" > ") { it.trim() }

    /** `YYYY-MM-DD`, `YYYY.MM.DD`, `YYYY/MM/DD`, `YYYYMMDD` → `YYYY-MM-DD`. 해석 불가 시 `null`. */
    fun normalizeDate(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val match = DATE_SEPARATED.find(text) ?: DATE_COMPACT.find(text) ?: return null
        val (year, month, day) = match.destructured
        return runCatching {
            LocalDate.of(year.toInt(), month.toInt(), day.toInt()).toString()
        }.getOrNull()
    }

    private val DATE_SEPARATED = Regex("""(\d{4})\s*[-./년]\s*(\d{1,2})\s*[-./월]\s*(\d{1,2})""")
    private val DATE_COMPACT = Regex("""^(\d{4})(\d{2})(\d{2})$""")

    private fun toItem(obj: JsonObject, today: LocalDate, purchaseFallback: LocalDate? = null): AiImportedItem? {
        val name = obj.string("name", "item_name", "itemName", "품목", "이름")
            ?.take(MAX_NAME_LENGTH)
            ?: return null
        val labelDate = normalizeDate(obj.string("expiry_date", "expiryDate", "expiry", "expiration_date"))
        val rawType = obj.string("expiry_type", "expiryType")?.uppercase()
        // Phase 169: 포장 기한이 없고 보관 기간만 있으면 산 날짜에 더한다(포장 기한이 있으면 그것이 우선)
        // AI가 `NONE`이라고 하면서 직접 계산한 날짜도 넣었으면 그 날짜 대신 일수로 다시 계산한다
        val hasLabel = labelDate != null && rawType != EXPIRY_NONE
        val shelfLife = if (hasLabel) null else shelfLifeOf(obj, today, purchaseFallback)
        val expiryDate = shelfLife?.expiryDate?.toString() ?: labelDate
        val expiryType = when {
            shelfLife != null -> EXPIRY_USE_BY
            rawType == EXPIRY_NONE -> EXPIRY_NONE
            expiryDate == null -> EXPIRY_NONE
            rawType in EXPIRY_TYPES -> rawType!!
            else -> EXPIRY_BEST_BEFORE
        }
        return AiImportedItem(
            name = name,
            category = obj.string("category", "category_code", "categoryCode"),
            location = obj.string("location", "storage", "storage_location", "storageLocation"),
            quantity = obj.number("quantity", "qty", "count")?.takeIf { it > 0 && it <= 100_000 },
            unit = obj.string("unit")?.take(MAX_UNIT_LENGTH),
            expiryType = expiryType,
            expiryDate = if (expiryType == EXPIRY_NONE) null else expiryDate,
            memo = obj.string("memo", "note", "notes")
                .let { memo -> shelfLife?.let { NoLabelExpiry.memo(memo, it.purchaseDate, it.days) } ?: memo }
                ?.take(MAX_MEMO_LENGTH),
        )
    }

    private class ShelfLife(val purchaseDate: LocalDate, val days: Int, val expiryDate: LocalDate)

    /** `shelf_life_days`(+ `purchase_date`, 없으면 화면에서 고른 산 날짜, 그것도 없으면 오늘). 산 날짜가 미래면 오늘로 본다. */
    private fun shelfLifeOf(obj: JsonObject, today: LocalDate, purchaseFallback: LocalDate?): ShelfLife? {
        val days = obj.number("shelf_life_days", "shelfLifeDays")?.toInt() ?: return null
        val purchased = normalizeDate(obj.string("purchase_date", "purchaseDate"))
            ?.let(LocalDate::parse)
            ?.takeUnless { it.isAfter(today) }
            ?: purchaseFallback?.takeUnless { it.isAfter(today) }
            ?: today
        val expiry = NoLabelExpiry.expiryDate(purchased, days) ?: return null
        return ShelfLife(purchased, days, expiry)
    }

    private fun JsonObject.primitive(vararg keys: String): JsonPrimitive? =
        keys.firstNotNullOfOrNull { key ->
            (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }
        }

    private fun JsonObject.string(vararg keys: String): String? =
        primitive(*keys)?.content?.trim()
            ?.takeUnless { it.isEmpty() || it.equals("null", ignoreCase = true) }

    private fun JsonObject.number(vararg keys: String): Double? {
        val content = primitive(*keys)?.content?.trim() ?: return null
        // "2", "2.5", "2개" 같은 값에서 앞쪽 숫자만 사용
        return NUMBER_PREFIX.find(content)?.value?.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private val NUMBER_PREFIX = Regex("""^\d+(\.\d+)?""")

    /** 설명 문장·코드 펜스가 섞인 텍스트에서 가장 바깥의 JSON 객체/배열을 찾아 해석한다. */
    private fun extractJson(text: String): JsonElement? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val candidates = buildList {
            add(trimmed)
            sliceBetween(trimmed, '{', '}')?.let(::add)
            sliceBetween(trimmed, '[', ']')?.let(::add)
        }
        for (candidate in candidates) {
            val parsed = runCatching { json.parseToJsonElement(candidate) }.getOrNull()
            if (parsed is JsonObject || parsed is JsonArray) return parsed
        }
        return null
    }

    private fun sliceBetween(text: String, open: Char, close: Char): String? {
        val start = text.indexOf(open)
        val end = text.lastIndexOf(close)
        return if (start in 0 until end) text.substring(start, end + 1) else null
    }
}
