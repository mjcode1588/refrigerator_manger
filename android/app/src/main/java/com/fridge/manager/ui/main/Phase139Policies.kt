package com.fridge.manager.ui.main

/**
 * Phase 139: 중복 방지 키 유효 시간. 실패 뒤 다시 시도는 보통 몇 초~몇 분 안에 하므로 만든 지 10분이 넘은 키는
 * 같은 내용이어도 다시 쓰지 않는다(서버 키 보관 24시간 동안 예전 응답이 재생되어 새로 만들어지지 않는 일을 막음).
 */
object SubmissionKeyTtl {
    const val TTL_MS = 10 * 60 * 1000L

    /** [createdAtMs] 에 만든 키를 [nowMs] 에 다시 써도 되는지(시계가 뒤로 가면 새 키). */
    fun isReusable(createdAtMs: Long, nowMs: Long, ttlMs: Long = TTL_MS): Boolean {
        val age = nowMs - createdAtMs
        return age in 0..ttlMs
    }
}

/**
 * Phase 139: 품목 동작이 연결 오류로 실패했을 때 `다시 시도` 를 줄지.
 *
 * Phase 136 이후 수량 −/+ 는 차이(`quantity_delta`), `amount` 소비는 뺄 양이라 시간 초과 뒤 실제로는 저장됐으면
 * 다시 보낼 때 한 번 더 적용된다. 이런 동작은 다시 시도를 주지 않고 목록을 다시 받아 수량을 확인하게 한다.
 * 남은 양(`remaining_quantity`)·다 먹음·폐기·삭제(`404` 성공)·이동은 같은 요청을 다시 보내도 결과가 같다.
 */
object ActionRetryPolicy {
    enum class Kind {
        QUANTITY_DELTA,
        CONSUME_AMOUNT,
        CONSUME_REMAINING,
        CONSUME_ALL,
        DISCARD,
        DELETE,
        MOVE,
    }

    const val REFRESHED_HINT = "목록을 새로 받았어요. 수량을 확인해 주세요."
    const val CHECK_LATER_HINT = "연결이 돌아오면 수량을 확인해 주세요."

    fun isRetrySafe(kind: Kind): Boolean = when (kind) {
        Kind.QUANTITY_DELTA, Kind.CONSUME_AMOUNT -> false
        Kind.CONSUME_REMAINING, Kind.CONSUME_ALL, Kind.DISCARD, Kind.DELETE, Kind.MOVE -> true
    }

    /** 소비 요청 종류: `amount` 가 있으면 뺄 양(다시 보내면 또 뺌), 남은 양이 있으면 남은 양, 둘 다 없으면 다 먹음. */
    fun consumeKind(amount: Double?, remainingQuantity: Double?): Kind = when {
        amount != null -> Kind.CONSUME_AMOUNT
        remainingQuantity != null -> Kind.CONSUME_REMAINING
        else -> Kind.CONSUME_ALL
    }

    /** 다시 시도를 주지 않는 동작의 연결 오류 안내. [refreshed] 는 목록을 다시 받았는지. */
    fun nonRetryableMessage(base: String, refreshed: Boolean): String =
        "$base ${if (refreshed) REFRESHED_HINT else CHECK_LATER_HINT}"
}

/**
 * Phase 139: `냉장고에 넣기` 묶음이 `409 SHOPPING_ITEM_ALREADY_MOVED` 면 서버는 그 묶음 전체를 되돌린다.
 * 목록을 다시 받아 실제로 장보기 목록에서 사라진 항목(앞선 시간 초과 요청에서 옮겨짐)만 옮긴 것으로 센다.
 */
object AlreadyMovedChunk {
    const val REASON = "일부 품목은 이미 냉장고에 넣어져 있었어요. 목록을 새로 받았으니 남은 품목을 다시 넣어 주세요."

    data class Split(val movedIds: List<Long>, val remainingIds: List<Long>)

    /**
     * [chunkIds] 를 새로 받은 장보기 목록([refreshedShoppingIds])과 비교한다. 목록을 받지 못했으면(`null`)
     * 하나도 옮기지 않은 것으로 본다(옮긴 수를 부풀리지 않음).
     */
    fun split(chunkIds: List<Long>, refreshedShoppingIds: Set<Long>?): Split {
        if (refreshedShoppingIds == null) return Split(emptyList(), chunkIds)
        val (remaining, moved) = chunkIds.partition { it in refreshedShoppingIds }
        return Split(moved, remaining)
    }
}

/** Phase 139: 이미 옮김 `409` 뒤 그 묶음에 남은 항목이 있어 멈춤. [movedCount] 는 그 묶음에서 실제로 옮겨진 수. */
class AlreadyMovedPartialException(val movedCount: Int, val remainingCount: Int) :
    RuntimeException(AlreadyMovedChunk.REASON)
