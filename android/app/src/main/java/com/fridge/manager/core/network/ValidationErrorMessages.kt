package com.fridge.manager.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Phase 111: 서버 입력 검증 오류(`422`, `{"detail":[{"type","loc","msg"}]}`)를 한국어 문구로 바꾼다.
 *
 * 서버(`server/src/error.rs`)는 검증 오류에 공통 `error` 봉투를 쓰지 않아 앱이 읽지 못하고 `인증에 실패했습니다`·
 * `가구 생성 실패` 같은 일반 문구만 보였다. 첫 항목(`detail[0]`)의 필드(`loc` 의 마지막 문자열)와 종류(`type`)로 정한다.
 */
object ValidationErrorMessages {
    const val GENERIC = "입력 내용이 올바르지 않아요. 다시 확인해 주세요."
    const val JSON_INVALID = "요청 형식이 올바르지 않아요. 앱을 최신 버전으로 업데이트해 주세요."

    private val json = Json { ignoreUnknownKeys = true }

    /** 서버 필드 이름 → 화면 이름. 없는 필드는 `입력값`. */
    private val FIELD_LABELS = mapOf(
        "username" to "아이디",
        "password" to "비밀번호",
        "nickname" to "별명",
        "registration_code" to "가족 등록코드",
        "email" to "이메일",
        "refresh_token" to "로그인 정보",
        "name" to "이름",
        "code" to "초대 코드",
        "expires_in_hours" to "유효 시간",
        "max_uses" to "사용 횟수",
        "quantity" to "수량",
        "remaining_quantity" to "남은 수량",
        "amount" to "양",
        "unit" to "단위",
        "memo" to "메모",
        "note" to "메모",
        "expiry_date" to "유통기한",
        "expiry_type" to "기한 종류",
        "opened_at" to "개봉일",
        "category" to "카테고리",
        "category_id" to "카테고리",
        "location_id" to "보관 장소",
        "storage_type" to "보관 방식",
        "icon" to "아이콘",
        "color_hex" to "색상",
        "sort_order" to "순서",
        "status" to "상태",
        "role" to "역할",
        "items" to "품목",
        "lots" to "묶음",
        "title" to "제목",
        "content" to "내용",
        "limit" to "개수",
        "month" to "월",
        "within_days" to "기간",
        "household_id" to "가구",
        // Phase 149
        "avoid_ingredients" to "못 먹는 재료",
    )

    private val LENGTH_BOUND = Regex("""at (?:least|most) (\d+)""")
    private val RANGE_BOUND = Regex("""(?:than|to) (\S+)$""")

    fun fieldLabel(field: String?): String = field?.let { FIELD_LABELS[it] } ?: "입력값"

    /**
     * `{"detail":[...]}` 본문이면 첫 항목을 한국어 문구로 바꿔 [ApiErrorBody] 로 돌려준다(코드는 없음).
     * 해석할 수 없거나 `detail` 이 배열이 아니면 null.
     */
    fun fromRawBody(raw: String): ApiErrorBody? {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val detail = root["detail"] as? JsonArray ?: return null
        val first = detail.firstOrNull() as? JsonObject ?: return ApiErrorBody(message = GENERIC)
        val type = (first["type"] as? JsonPrimitive)?.contentOrNull
        val msg = (first["msg"] as? JsonPrimitive)?.contentOrNull
        val field = (first["loc"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            ?.lastOrNull { it !in LOC_PREFIXES }
        return ApiErrorBody(message = message(field, type, msg))
    }

    private val LOC_PREFIXES = setOf("body", "query", "path")

    /** Phase 272: `{"detail":[{"loc":[...]}]}` 의 어느 항목이든 `loc` 에 [field] 가 있는지(다른 모양이면 `false`). */
    fun locMentions(raw: String, field: String): Boolean {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return false
        val detail = root["detail"] as? JsonArray ?: return false
        return detail.any { entry ->
            ((entry as? JsonObject)?.get("loc") as? JsonArray)
                ?.any { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content == field } == true
        }
    }

    /** 필드·종류(·영문 원문에서 읽은 한도)로 한국어 문구를 정한다. */
    fun message(field: String?, type: String?, msg: String? = null): String {
        val label = fieldLabel(field)
        val value = if (field != null && field in FIELD_LABELS) "$label 값" else "입력값"
        val lengthBound = msg?.let { LENGTH_BOUND.find(it)?.groupValues?.get(1) }
        val rangeBound = msg?.let { RANGE_BOUND.find(it.trim())?.groupValues?.get(1) }
        return when (type) {
            "missing" -> "${label}${josa(label, "을", "를")} 입력해 주세요."
            "string_too_short" ->
                if (lengthBound == null || lengthBound == "1") {
                    "${label}${josa(label, "을", "를")} 입력해 주세요."
                } else {
                    "${label}${josa(label, "은", "는")} ${lengthBound}자 이상이어야 해요."
                }
            "string_too_long" ->
                if (lengthBound == null) {
                    "${label}${josa(label, "이", "가")} 너무 길어요."
                } else {
                    "${label}${josa(label, "은", "는")} ${lengthBound}자 이하로 입력해 주세요."
                }
            "string_pattern_mismatch" ->
                if (field == "username") {
                    "아이디는 영문·숫자·_·-만 쓸 수 있어요."
                } else {
                    "${label}에 쓸 수 없는 문자(줄바꿈·제어 문자)가 있어요."
                }
            "greater_than" -> rangeBound?.let { "${label}${josa(label, "은", "는")} ${it}보다 커야 해요." }
                ?: "${value}이 너무 작아요."
            "greater_than_equal" -> rangeBound?.let { "${label}${josa(label, "은", "는")} $it 이상이어야 해요." }
                ?: "${value}이 너무 작아요."
            "less_than" -> rangeBound?.let { "${label}${josa(label, "은", "는")} ${it}보다 작아야 해요." }
                ?: "${value}이 너무 커요."
            "less_than_equal" -> rangeBound?.let { "${label}${josa(label, "은", "는")} $it 이하여야 해요." }
                ?: "${value}이 너무 커요."
            // Phase 113: 목록 길이(`items` 최대 50개 등). 한도는 영문 원문 `at most 50 items` 에서 읽는다
            "too_long" ->
                if (lengthBound == null) {
                    "${label}${josa(label, "이", "가")} 너무 많아요. 나눠서 다시 보내 주세요."
                } else {
                    "${label}${josa(label, "은", "는")} 한 번에 최대 ${lengthBound}개까지 보낼 수 있어요."
                }
            "too_short" ->
                if (lengthBound == null || lengthBound == "1") {
                    "${label}${josa(label, "을", "를")} 1개 이상 골라 주세요."
                } else {
                    "${label}${josa(label, "은", "는")} ${lengthBound}개 이상이어야 해요."
                }
            "json_invalid" -> JSON_INVALID
            else -> if (field == null) GENERIC else "${value}이 올바르지 않아요."
        }
    }

    /** 마지막 글자에 받침이 있으면 [withFinal], 없으면 [withoutFinal]. 한글이 아니면 [withFinal]. */
    internal fun josa(word: String, withFinal: String, withoutFinal: String): String {
        val last = word.lastOrNull() ?: return withFinal
        if (last !in '가'..'힣') return withFinal
        return if ((last - '가') % 28 != 0) withFinal else withoutFinal
    }

    /**
     * Phase 232: 이름·번호·날짜 뒤에 붙일 조사. 끝의 따옴표·괄호·공백 같은 기호는 건너뛰고 마지막 글자·숫자로 고른다.
     * 숫자는 읽는 소리(0·1·3·6·7·8 은 받침 있음)로, 한글은 받침으로 고르고, 그 밖(영문·빈 값)은 [josa] 처럼 [withFinal].
     */
    internal fun josaForName(name: String, withFinal: String, withoutFinal: String): String {
        val last = name.lastOrNull { it.isLetterOrDigit() } ?: return withFinal
        if (last in '0'..'9') return if (last in "013678") withFinal else withoutFinal
        return josa(last.toString(), withFinal, withoutFinal)
    }
}
