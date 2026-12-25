package com.fridge.manager.ui.main

import android.os.Bundle
import androidx.compose.runtime.saveable.Saver

/**
 * Phase 98: `오늘 메뉴` 화면에서 가구별로 기억하는 입력(고른 재료·고른 추천·지역 입력)과 그 값을 저장한 가구 번호.
 *
 * Phase 94까지는 `rememberSaveable(household?.id)`처럼 가구 번호를 저장 키로 썼는데, 프로세스 종료 뒤 복원 직후에는
 * 가구 정보가 아직 없어(`null`) 첫 화면의 키가 비어 있고, 가구가 정해지는 순간 키가 바뀌어 복원한 값이 버려졌다.
 * 그래서 키 없이 값과 가구 번호를 함께 저장하고, 가구가 정해졌을 때 [reconcile]로 맞춘다.
 *
 * @property ownerHouseholdId 값을 저장할 때의 가구 번호. 아직 가구를 모르면 `null`.
 * @property regionEdited 사용자가 지역 입력을 직접 고쳤는지. 고치지 않았으면 가구 지역을 따라간다.
 */
data class TodayMenuHouseholdInputs(
    val ownerHouseholdId: Long?,
    val selectedItemIds: List<Long> = emptyList(),
    val selectedRecommendationId: Long? = null,
    val regionInput: String = "",
    val regionEdited: Boolean = false,
    // Phase 226: 이번 추천에만 뺄 재료(가구별 — 가구를 바꾸면 비운다)
    val excludeIngredients: List<String> = emptyList(),
) {
    companion object {
        /** 처음 화면을 열 때(복원할 값이 없을 때)의 값. */
        fun initial(
            householdId: Long?,
            householdRegion: String?,
            initialSelectedRecommendationId: Long?,
        ): TodayMenuHouseholdInputs = TodayMenuHouseholdInputs(
            ownerHouseholdId = householdId,
            selectedRecommendationId = initialSelectedRecommendationId,
            regionInput = householdRegion.orEmpty(),
        )

        /**
         * 저장한 값을 지금 가구에 맞춘다(같은 입력이면 같은 결과 — 여러 번 불러도 된다).
         *
         * - 지금 가구를 아직 모르면 그대로 둔다(복원 직후).
         * - 저장한 가구가 있고 지금 가구와 다르면(가구 전환) 기본값으로 되돌린다.
         * - 저장한 가구가 없으면(가구를 모를 때 저장됨) 지금 가구의 값으로 보고 이어서 쓴다. 고른 추천이 없으면
         *   가구별로 기억한 추천을, 지역을 고치지 않았으면 가구 지역을 쓴다.
         * - 같은 가구면 값을 유지하고, 지역을 고치지 않았을 때만 가구 지역(설정에서 바뀐 값)을 따라간다.
         */
        fun reconcile(
            saved: TodayMenuHouseholdInputs,
            currentHouseholdId: Long?,
            householdRegion: String?,
            initialSelectedRecommendationId: Long?,
        ): TodayMenuHouseholdInputs {
            if (currentHouseholdId == null) return saved
            val region = householdRegion.orEmpty()
            val owner = saved.ownerHouseholdId
            return when {
                owner != null && owner != currentHouseholdId ->
                    initial(currentHouseholdId, householdRegion, initialSelectedRecommendationId)
                owner == null -> saved.copy(
                    ownerHouseholdId = currentHouseholdId,
                    selectedRecommendationId = saved.selectedRecommendationId ?: initialSelectedRecommendationId,
                    regionInput = if (saved.regionEdited) saved.regionInput else region,
                )
                !saved.regionEdited && saved.regionInput != region -> saved.copy(regionInput = region)
                else -> saved
            }
        }

        private const val KEY_OWNER = "owner"
        private const val KEY_ITEMS = "items"
        private const val KEY_RECOMMENDATION = "recommendation"
        private const val KEY_REGION = "region"
        private const val KEY_REGION_EDITED = "regionEdited"
        // Phase 226: 이번만 뺄 재료(예전에 저장한 값에는 키가 없어 빈 목록으로 복원)
        private const val KEY_EXCLUDE = "exclude"

        /** `rememberSaveable` 저장 변환. 없는 번호는 키를 빼서 `null` 로 복원한다. */
        val Saver: Saver<TodayMenuHouseholdInputs, Bundle> = Saver(
            save = { value ->
                Bundle().apply {
                    value.ownerHouseholdId?.let { putLong(KEY_OWNER, it) }
                    putLongArray(KEY_ITEMS, value.selectedItemIds.toLongArray())
                    value.selectedRecommendationId?.let { putLong(KEY_RECOMMENDATION, it) }
                    putString(KEY_REGION, value.regionInput)
                    putBoolean(KEY_REGION_EDITED, value.regionEdited)
                    // Phase 226: 이번만 뺄 재료
                    putStringArrayList(KEY_EXCLUDE, ArrayList(value.excludeIngredients))
                }
            },
            restore = { bundle ->
                TodayMenuHouseholdInputs(
                    ownerHouseholdId = if (bundle.containsKey(KEY_OWNER)) bundle.getLong(KEY_OWNER) else null,
                    selectedItemIds = bundle.getLongArray(KEY_ITEMS)?.toList().orEmpty(),
                    selectedRecommendationId =
                        if (bundle.containsKey(KEY_RECOMMENDATION)) bundle.getLong(KEY_RECOMMENDATION) else null,
                    regionInput = bundle.getString(KEY_REGION).orEmpty(),
                    regionEdited = bundle.getBoolean(KEY_REGION_EDITED, false),
                    // Phase 226: 키가 없으면(예전 저장 값) 빈 목록
                    excludeIngredients = bundle.getStringArrayList(KEY_EXCLUDE)?.toList().orEmpty(),
                )
            },
        )
    }
}

/**
 * Phase 98: 복원된 시트 대상(수정·상세 중인 품목, 편집 중인 장보기 항목)이 끝내 목록에 없을 때 지울지.
 *
 * Phase 92의 [SheetTargetPresence]는 한 번 찾은 뒤 사라졌을 때만 닫아서, 프로세스 종료 중 지워진 대상처럼
 * 한 번도 나타나지 않으면 숨은 시트 상태가 계속 남았다. 지금 가구의 목록을 로컬 DB에서 한 번이라도 읽은 뒤
 * ([loadedIds]가 `null` 이 아님)에도 없으면 지운다. 아직 읽기 전(복원 직후 빈 자리표시 목록)이면 기다린다.
 *
 * @param loadedIds 지금 가구의 목록을 읽었으면 그 목록의 id들, 아직이거나 다른 가구의 목록이면 `null`.
 */
object RestoredSheetTarget {
    fun shouldClear(targetId: Long?, loadedIds: Set<Long>?): Boolean =
        targetId != null && loadedIds != null && targetId !in loadedIds

    /** 목록을 읽은 가구가 지금 가구일 때만 그 목록의 id들을, 아니면 `null` 을 준다. */
    fun <T> loadedIdsFor(
        currentHouseholdId: Long?,
        loadedHouseholdId: Long?,
        items: List<T>,
        idOf: (T) -> Long,
    ): Set<Long>? =
        if (currentHouseholdId != null && loadedHouseholdId == currentHouseholdId) items.mapTo(HashSet(), idOf) else null
}

/** Phase 98: 로컬 DB에서 실제로 읽은 가구별 목록. 자리표시 초기값(아직 읽기 전)과 구분하려고 가구 번호를 함께 둔다. */
data class HouseholdListSnapshot<T>(val householdId: Long, val items: List<T>)
