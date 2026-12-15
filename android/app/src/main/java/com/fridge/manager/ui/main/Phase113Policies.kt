package com.fridge.manager.ui.main

import com.fridge.manager.core.network.ApiErrorBody
import com.fridge.manager.core.network.ValidationErrorMessages
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Phase 113: `냉장고에 넣기` 요청을 서버 상한(`items` 최대 50개, `routes/shopping_items.rs`)에 맞춰 나눠 보낸다.
 *
 * 51개 이상을 한 번에 보내면 서버가 `422 too_long` 으로 모두 거절했다. 50개씩 차례로 보내고, 한 묶음이 실패하면
 * 거기서 멈춘다(앞서 성공한 묶음은 서버·기기에 이미 반영됨). 성공한 묶음의 기기 행 삭제는 저장소가 요청마다 한다.
 */
object ShoppingMoveChunks {
    const val MAX_PER_REQUEST = 50

    fun <T> split(entries: List<T>): List<List<T>> = entries.chunked(MAX_PER_REQUEST)

    /** 나눠 보낸 결과. [error] 가 null 이면 모두 성공. */
    data class Result<T, R>(
        val sent: List<T>,
        val responses: List<R>,
        val failed: List<T>,
        val error: Throwable?,
    ) {
        val succeeded: Boolean get() = error == null
    }

    /** [entries] 를 50개씩 [send] 로 차례로 보낸다. 실패한 묶음부터 나머지는 보내지 않는다(취소는 그대로 던짐). */
    suspend fun <T, R> run(entries: List<T>, send: suspend (List<T>) -> R): Result<T, R> {
        val chunks = split(entries)
        val sent = mutableListOf<T>()
        val responses = mutableListOf<R>()
        for ((index, chunk) in chunks.withIndex()) {
            try {
                responses += send(chunk)
                sent += chunk
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val failed = chunks.drop(index).flatten()
                return Result(sent, responses, failed, e)
            }
        }
        return Result(sent, responses, emptyList(), null)
    }

    /** 일부만 넣었을 때: `30개 넣었고, 나머지 21개는 넣지 못했어요. {이유}`. 하나도 못 넣었으면 이유만. */
    fun partialFailureMessage(movedCount: Int, failedCount: Int, reason: String): String =
        if (movedCount <= 0) reason
        else "${movedCount}개 넣었고, 나머지 ${failedCount}개는 넣지 못했어요. $reason"

    /** 모두 성공했을 때 안내(Phase 38 문구 유지). */
    fun successMessage(movedCount: Int, mergedCount: Int): String =
        if (mergedCount > 0) {
            "구매 완료 ${movedCount}개 품목을 냉장고에 넣었어요. 그중 ${mergedCount}개는 기존 품목에 묶음으로 추가했어요."
        } else {
            "구매 완료 ${movedCount}개 품목을 냉장고에 입고했습니다."
        }
}

/**
 * Phase 113: `409 MERGE_UNIT_MISMATCH` 의 `details.shopping_item_id` 로 어떤 품목인지 찾아 안내하고,
 * 열린 시트에서 그 품목의 합치기를 끈다.
 */
object MergeUnitMismatch {
    const val CODE = "MERGE_UNIT_MISMATCH"

    /** 단위 불일치 오류면 장보기 품목 id, 아니면(또는 서버가 id 를 주지 않으면) null. */
    fun shoppingItemId(body: ApiErrorBody?): Long? {
        if (body?.code != CODE) return null
        return (body.details?.get("shopping_item_id") as? JsonPrimitive)?.longOrNull
    }

    /** `'우유'는 단위가 달라 …`. 이름을 모르면 이름 없이. */
    fun message(itemName: String?): String {
        val name = itemName?.trim()?.takeIf { it.isNotEmpty() }
        val head = if (name != null) "'$name'${ValidationErrorMessages.josa(name, "은", "는")} 단위가 달라" else "단위가 달라"
        return "$head 기존 품목에 합칠 수 없어요. 이 품목의 '기존 품목에 묶음으로 추가'를 껐으니 다시 넣어 주세요."
    }
}

/** Phase 113: `냉장고에 넣기` 결과에 따른 시트 처리. 모두 성공했을 때만 닫는다. */
data class ShoppingMoveOutcome(
    val closeSheet: Boolean,
    val errorText: String?,
    /** 합치기를 꺼야 할 장보기 품목(단위 불일치). */
    val mergeOffShoppingItemId: Long?,
) {
    companion object {
        val SUCCESS = ShoppingMoveOutcome(closeSheet = true, errorText = null, mergeOffShoppingItemId = null)

        fun failure(errorText: String, mergeOffShoppingItemId: Long? = null) =
            ShoppingMoveOutcome(closeSheet = false, errorText = errorText, mergeOffShoppingItemId = mergeOffShoppingItemId)
    }
}

/**
 * Phase 113: 장보기 입력 길이 상한(서버 `CreateShoppingItemRequest`·`UpdateShoppingItemRequest`: 이름 150, 단위 30,
 * 메모 500 코드 포인트). 입력칸에서 넘치는 부분을 받지 않는다(코드 포인트 단위로 자름).
 */
object ShoppingInputLimits {
    const val NAME_MAX = 150
    const val UNIT_MAX = 30
    const val MEMO_MAX = 500

    fun cap(text: String, max: Int): String {
        if (text.codePointCount(0, text.length) <= max) return text
        return text.substring(0, text.offsetByCodePoints(0, max))
    }
}

/**
 * Phase 113: 보관 장소가 하나도 없을 때 `냉장고에 넣기`.
 * 합칠 후보는 장소에 들어 있는 ACTIVE 품목뿐이라 장소가 없으면 합치기도 할 수 없다. 버튼은 그대로 두고 눌렀을 때
 * 시트 대신 안내를 보여 준다.
 */
object MoveToInventoryEntry {
    const val NO_LOCATION_MESSAGE = "보관 장소를 먼저 추가해 주세요. 냉장고 탭에서 장소를 만든 뒤 넣을 수 있어요."

    fun canOpenSheet(locationCount: Int): Boolean = locationCount > 0
}

/** Phase 113: 이동 시트 선택 상태를 회전에도 남기도록 저장 가능한 값(LongArray)으로 바꾼다. */
object MoveSheetStateCodec {
    fun encodeIds(ids: Collection<Long>): LongArray = ids.toLongArray()

    fun decodeIds(raw: LongArray): Set<Long> = raw.toSet()

    /** `[key0, value0, key1, value1, …]`. */
    fun encodeMap(map: Map<Long, Long>): LongArray =
        map.entries.flatMap { listOf(it.key, it.value) }.toLongArray()

    fun decodeMap(raw: LongArray): Map<Long, Long> =
        raw.toList().chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }
}
