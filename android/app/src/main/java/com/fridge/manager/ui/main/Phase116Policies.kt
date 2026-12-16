package com.fridge.manager.ui.main

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase 116: 저장 요청 이름. 화면은 자기 이름이 진행 중이면 저장 버튼을 막고, 끝난 결과를 이 이름으로 찾는다.
 * 빠른 추가와 편집 시트의 새 품목은 이름을 나눠 서로의 결과를 가져가지 않게 한다.
 */
object SaveKeys {
    const val SHOPPING_QUICK_ADD = "shopping-quick-add"
    const val SHOPPING_CREATE = "shopping-create"
    const val CATEGORY_CREATE = "category-create"

    /** 장소 추가는 창 안에서 상위를 바꿀 수 있어 상위와 상관없이 하나만 진행한다(한 번에 창 하나). */
    const val LOCATION_CREATE = "location-create"

    fun shoppingUpdate(itemId: Long): String = "shopping-update:$itemId"
    fun categoryUpdate(categoryId: Long): String = "category-update:$categoryId"
    fun locationUpdate(locationId: Long): String = "location-update:$locationId"

    /** Phase 140: 품목 수정 시트 저장(회전·복원 뒤에도 저장 버튼을 막고 결과로 시트를 닫음). */
    fun itemUpdate(itemId: Long): String = "item-update:$itemId"
}

/** Phase 116: 끝난 저장 결과. [token] 은 요청마다 커지는 번호, [error] 는 성공이면 `null`, 실패면 사용자 문구. */
data class SaveResult(val token: Long, val error: String?)

/**
 * Phase 116: 저장 요청의 진행 중 표시와 마지막 결과를 뷰모델에 둔다(화면 회전에도 남음).
 *
 * - [tryStart]: 같은 이름이 진행 중이면 `null`(두 번째 요청 무시), 아니면 새 번호. 이전 결과는 지운다.
 * - [finish]: 진행 중 표시를 풀고 결과를 남긴다. 복원된 창이 결과를 보고 닫히거나 문구를 보여 준다.
 * - [abandon]: 결과 없이 끝남(취소) — 진행 중 표시만 푼다.
 * - [consume]: 화면이 결과를 한 번 반영한 뒤 지운다(같은 번호일 때만).
 */
class SaveRequestTracker {
    private val lock = Any()
    private var nextToken = 0L
    private val running = mutableMapOf<String, Long>()

    private val _inFlight = MutableStateFlow<Set<String>>(emptySet())
    val inFlight: StateFlow<Set<String>> = _inFlight.asStateFlow()

    private val _results = MutableStateFlow<Map<String, SaveResult>>(emptyMap())
    val results: StateFlow<Map<String, SaveResult>> = _results.asStateFlow()

    fun tryStart(key: String): Long? = synchronized(lock) {
        if (key in running) return null
        val token = ++nextToken
        running[key] = token
        _inFlight.value = running.keys.toSet()
        if (key in _results.value) _results.value = _results.value - key
        token
    }

    fun finish(key: String, token: Long, error: String?) = synchronized(lock) {
        if (running[key] != token) return
        running.remove(key)
        _inFlight.value = running.keys.toSet()
        _results.value = _results.value + (key to SaveResult(token, error))
    }

    fun abandon(key: String, token: Long) = synchronized(lock) {
        if (running[key] != token) return
        running.remove(key)
        _inFlight.value = running.keys.toSet()
    }

    fun consume(key: String, token: Long) = synchronized(lock) {
        if (_results.value[key]?.token == token) _results.value = _results.value - key
    }

    fun isInFlight(key: String): Boolean = synchronized(lock) { key in running }
}

/**
 * Phase 116: 화면에 넘기는 저장 상태. [awaiting] 은 그 창이 저장을 눌러 결과를 기다리는 중인지(회전에 저장).
 * 결과는 기다리는 창만 반영하고, 기다리지 않는 창(닫았다 다시 연 창)이 본 결과는 버린다.
 */
data class SaveRequestUiState(
    val inFlight: Set<String> = emptySet(),
    val results: Map<String, SaveResult> = emptyMap(),
    val consume: (key: String, token: Long) -> Unit = { _, _ -> },
    /** Phase 139: 생성 창이 닫힐 때 그 창의 중복 방지 키를 버린다(성공 뒤에는 이미 지워져 있어 아무 일 없음). */
    val dropSubmission: (saveKey: String) -> Unit = {},
) {
    fun isSaving(key: String): Boolean = key in inFlight

    /** 결과를 반영할지: 기다리던 창이고 결과가 있을 때만. */
    fun shouldApply(key: String, awaiting: Boolean): Boolean = awaiting && results[key] != null

    companion object {
        val Empty = SaveRequestUiState()
    }
}
