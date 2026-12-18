package com.fridge.manager.core.datastore

import android.content.Context
import com.fridge.manager.ui.main.FrequentItemRanking
import com.fridge.manager.ui.main.RegistrationRecord
import com.fridge.manager.ui.main.SessionGeneration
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
 *
 * Phase 147: 로그아웃(모두 지우기)마다 세션 세대([SessionGeneration])를 올린다. 등록 직후 시작한 늦은 쓰기는 시작 때 받은
 * 세대가 바뀌었으면 쓰지 않아, 지운 뒤에 이전 계정 기록이 다시 남지 않는다.
 */
@Singleton
class ItemRegistrationHistory @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("item_registration_history", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val revision = MutableStateFlow(0L)
    private val generation = SessionGeneration()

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

    /** Phase 147: 쓰기를 시작할 때 받아 두는 현재 세션 세대. */
    fun currentGeneration(): Long = generation.current()

    /**
     * [expectedGeneration] 이 있으면 그 세대 그대로일 때만 쓴다(그사이 [clearAll] 했으면 버림). 썼으면 `true`.
     */
    @Synchronized
    fun append(
        householdId: Long,
        added: List<RegistrationRecord>,
        expectedGeneration: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (added.isEmpty()) return false
        val token = expectedGeneration ?: generation.current()
        return generation.runIfCurrent(token) { write(householdId, added, nowMs) }
    }

    private fun write(householdId: Long, added: List<RegistrationRecord>, nowMs: Long) {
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
        generation.advance {
            prefs.edit().clear().apply()
            revision.value += 1
        }
    }

    private fun key(householdId: Long) = "hh_$householdId"
}
