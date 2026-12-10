package com.fridge.manager.core.database

import androidx.room.TypeConverter
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Phase 36: 품목 행에 함께 보관하는 ACTIVE 묶음(로트) 1개.
 * D-day·상태는 저장하지 않고 화면에 올릴 때 오늘 날짜로 다시 계산한다.
 */
@Serializable
data class CachedItemLot(
    val id: Long,
    val quantity: Double,
    val initialQuantity: Double,
    val expiryDate: String? = null,
    val openedAt: String? = null,
    val memo: String? = null,
    val status: String = "ACTIVE",
)

/** Phase 36: 묶음 목록 ↔ JSON 문자열. 캐시이므로 읽기 실패 시 빈 목록으로 둔다. */
class ItemLotConverters {
    @TypeConverter
    fun fromLots(lots: List<CachedItemLot>): String = encodeCachedLots(lots)

    @TypeConverter
    fun toLots(raw: String?): List<CachedItemLot> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { decodeCachedLots(raw) }.getOrDefault(emptyList())
    }
}

// Room KSP 는 직렬화 플러그인이 만든 serializer() 를 보지 못하므로 변환기 클래스 밖에 둔다.
private val lotJson = Json { ignoreUnknownKeys = true }
private val lotListSerializer = ListSerializer(CachedItemLot.serializer())

private fun encodeCachedLots(lots: List<CachedItemLot>): String = lotJson.encodeToString(lotListSerializer, lots)

private fun decodeCachedLots(raw: String): List<CachedItemLot> = lotJson.decodeFromString(lotListSerializer, raw)
