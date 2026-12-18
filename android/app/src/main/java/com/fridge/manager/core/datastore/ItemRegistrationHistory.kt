package com.fridge.manager.core.datastore

import android.content.Context
import com.fridge.manager.ui.main.FrequentItemRanking
import com.fridge.manager.ui.main.RegistrationRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Phase 144: 가구별 품목 등록 기록(이름·카테고리·장소·단위·수량·시각). 서버는 끝난 품목을 기기에 남기지 않으므로
 * `자주 등록한 품목` 칩과 `냉장고에 넣기`의 지난번 장소는 이 기록(최근 90일, 가구당 300개)과 사용 중 품목으로 정한다.
 * 로그아웃하면 모두 지운다.
 */
@Singleton
class ItemRegistrationHistory @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("item_registration_history", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val revision = MutableStateFlow(0L)

    @Serializable
    private data class StoredRecord(
        val name: String,
        val category: String,
        val locationId: Long? = null,
        val unit: String,
        val quantity: Double,
        val atMs: Long,
    )

    fun observe(householdId: Long): Flow<List<RegistrationRecord>> =
        revision.map { read(householdId) }.flowOn(Dispatchers.IO)

    @Synchronized
    fun read(householdId: Long): List<RegistrationRecord> {
        val raw = prefs.getString(key(householdId), null) ?: return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(StoredRecord.serializer()), raw) }
            .getOrDefault(emptyList())
            .map { RegistrationRecord(it.name, it.category, it.locationId, it.unit, it.quantity, it.atMs) }
    }

    @Synchronized
    fun append(householdId: Long, added: List<RegistrationRecord>, nowMs: Long = System.currentTimeMillis()) {
        if (added.isEmpty()) return
        val next = FrequentItemRanking.append(read(householdId), added, nowMs)
        val encoded = json.encodeToString(
            ListSerializer(StoredRecord.serializer()),
            next.map { StoredRecord(it.name, it.category, it.locationId, it.unit, it.quantity, it.atMs) },
        )
        prefs.edit().putString(key(householdId), encoded).apply()
        revision.value += 1
    }

    @Synchronized
    fun clearAll() {
        prefs.edit().clear().apply()
        revision.value += 1
    }

    private fun key(householdId: Long) = "hh_$householdId"
}
