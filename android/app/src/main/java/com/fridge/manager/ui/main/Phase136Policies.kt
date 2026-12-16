package com.fridge.manager.ui.main

import com.fridge.manager.core.network.UpdateHouseholdLocationRequest
import com.fridge.manager.core.network.UpdateItemRequest
import com.fridge.manager.domain.item.ConsumePresets

/**
 * Phase 136: 두 기기 동시 수정 — 편집 창은 처음 열었을 때의 값과 다른 칸만 보낸다.
 * 다른 가족이 그사이 바꾼 칸(이름·유형·부모·아이콘·색·지역·마트)을 이 기기의 오래된 값으로 되돌리지 않는다.
 */

/** 보관 장소 편집 창의 값. [icon] 은 `null` = 기본(유형 따라). */
data class LocationEditFields(
    val name: String,
    val storageType: String,
    val icon: String?,
    val parentId: Long?,
)

/**
 * 보관 장소 수정 요청에 넣을 칸. `null` 은 보내지 않음(그대로).
 * [parentId] 는 [changeParent] 일 때만 의미가 있다(서버는 `parent_id` 가 있으면 부모를 바꾼다).
 */
data class LocationEditChanges(
    val name: String?,
    val storageType: String?,
    val changeParent: Boolean,
    val parentId: Long?,
    /** Phase 88 규칙: `null` = 그대로, `""` = 지움(기본 아이콘), 그 밖 = 새 아이콘 */
    val icon: String?,
) {
    companion object {
        fun of(initial: LocationEditFields, edited: LocationEditFields): LocationEditChanges {
            val name = edited.name.trim()
            val parentChanged = edited.parentId != initial.parentId
            return LocationEditChanges(
                name = name.takeIf { it.isNotEmpty() && it != initial.name.trim() },
                storageType = edited.storageType.takeIf { it != initial.storageType },
                changeParent = parentChanged,
                parentId = if (parentChanged) edited.parentId else null,
                icon = LocationIconChange.requestValue(initial.icon, edited.icon),
            )
        }
    }
}

/** 카테고리 편집 창의 값. */
data class CategoryEditFields(
    val name: String,
    val icon: String?,
    val colorHex: String?,
)

/** 카테고리 수정 요청에 넣을 칸. `null` 은 보내지 않음(그대로). */
data class CategoryEditChanges(
    val name: String?,
    val icon: String?,
    val colorHex: String?,
) {
    companion object {
        fun of(initial: CategoryEditFields, edited: CategoryEditFields): CategoryEditChanges {
            fun clean(v: String?) = v?.trim()?.takeIf { it.isNotEmpty() }
            val name = edited.name.trim()
            val icon = clean(edited.icon)
            val color = clean(edited.colorHex)
            return CategoryEditChanges(
                name = name.takeIf { it.isNotEmpty() && it != initial.name.trim() },
                icon = icon.takeIf { !it.equals(clean(initial.icon), ignoreCase = true) },
                colorHex = color.takeIf { !it.equals(clean(initial.colorHex), ignoreCase = true) },
            )
        }
    }
}

/**
 * 동네·단골 마트 설정에서 바뀐 칸. `null` = 그대로(보내지 않음), `""` = 지움, 그 밖 = 새 값(앞뒤 공백 제거).
 * 서버에는 `partial = true` 로 보낸다([toRequest]) — 구버전 서버 규칙(빠진 칸은 지움)과 구분.
 */
data class LocationSettingsChanges(
    val regionName: String?,
    val preferredMarts: String?,
) {
    fun toRequest(): UpdateHouseholdLocationRequest = UpdateHouseholdLocationRequest(
        regionName = regionName?.trim(),
        preferredMarts = preferredMarts?.trim(),
        partial = true,
    )

    companion object {
        fun of(
            initialRegion: String?,
            initialMarts: String?,
            region: String,
            marts: String,
        ): LocationSettingsChanges {
            fun changed(before: String?, after: String): String? {
                val a = after.trim()
                return a.takeIf { it != before.orEmpty().trim() }
            }
            return LocationSettingsChanges(
                regionName = changed(initialRegion, region),
                preferredMarts = changed(initialMarts, marts),
            )
        }
    }
}

/** 수량 `−`/`+` 는 절대값이 아니라 차이(`quantity_delta`)만 보낸다(서버가 잠근 지금 수량에 더함). */
object QuantityDeltaRequest {
    fun of(delta: Double): UpdateItemRequest = UpdateItemRequest(quantityDelta = ConsumePresets.round2(delta))
}

/**
 * `−`로 0이 될 때 확인 뒤 소비하는 양: 화면에 보이던 수량만큼만 소비한다.
 * 서버는 `amount >= 지금 수량`이면 전부, 그 밖에는 FIFO 로 일부만 소비한다 — 그사이 다른 가족이 더한 묶음은 남는다.
 * 명시적인 `다 먹음` 버튼은 지금처럼 양 없이 보낸다.
 */
object MinusConsumeAmount {
    fun of(displayedQuantity: Double): Double? =
        ConsumePresets.round2(displayedQuantity).takeIf { it > 0.0 }
}

/** 소비 응답 상태로 남은 양 기록인지 판단(다 먹었는데 일부만 소비됐으면 `ACTIVE`). */
object ConsumeResultKind {
    fun isPartial(status: String): Boolean = status == "ACTIVE"
}
