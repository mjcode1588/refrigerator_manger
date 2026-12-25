package com.fridge.manager.domain.menu

/** Phase 73: 부족 재료 장보기 추가 결과 안내 문구 (서버가 이미 담긴 재료를 건너뛴 경우 포함). Phase 232: `장보기 목록`·`~어요`로 통일. */
object MissingShoppingMessage {
    fun format(addedCount: Int, skippedNames: List<String>): String {
        val skipped = skippedNames.size
        return when {
            addedCount <= 0 && skipped > 0 -> "선택한 재료는 이미 장보기 목록에 있어요."
            skipped > 0 -> "부족한 재료 ${addedCount}개를 장보기 목록에 추가했어요. (이미 있는 ${skipped}개는 건너뜀)"
            else -> "부족한 재료 ${addedCount}개를 장보기 목록에 추가했어요."
        }
    }
}
