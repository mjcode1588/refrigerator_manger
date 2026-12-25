package com.fridge.manager.core.datastore

import android.annotation.SuppressLint
import android.content.Context
import com.fridge.manager.core.database.ShoppingItemEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Phase 64: [PendingPurchaseVault] 가 쓰는 키-값 저장소 (기기에서는 SharedPreferences, 테스트에서는 메모리). */
interface VaultStore {
    fun read(key: String): String?

    /** [value] 가 null 이면 키를 지운다. */
    fun write(key: String, value: String?)
}

/** Phase 64: 앱 전용 SharedPreferences. `auth_prefs` 와 분리되어 세션 만료 시 토큰과 함께 지워지지 않는다. */
@Singleton
class SharedPreferencesVaultStore @Inject constructor(
    @ApplicationContext context: Context,
) : VaultStore {
    private val prefs = context.getSharedPreferences("pending_purchase_vault", Context.MODE_PRIVATE)

    override fun read(key: String): String? = prefs.getString(key, null)

    // Phase 240: 세션 정리·네트워크 요청보다 먼저 디스크에 남아야 해서 apply() 가 아닌 commit() 을 쓴다.
    // 호출하는 쪽(FridgeRepository)은 모두 Dispatchers.IO 에서 부른다(메인 스레드에서 부르지 않는다).
    @SuppressLint("ApplySharedPref")
    override fun write(key: String, value: String?) {
        // 세션 정리 직후 프로세스가 끝나도 남도록 바로 기록한다
        if (value == null) prefs.edit().remove(key).commit() else prefs.edit().putString(key, value).commit()
    }
}

/** 보관하는 장보기 행. Room 행([ShoppingItemEntity])의 모든 값을 그대로 담아 다시 넣을 수 있게 한다. */
@Serializable
data class VaultedShoppingItem(
    val id: Long,
    val householdId: Long,
    val name: String,
    val category: String,
    val quantity: Double,
    val unit: String,
    val memo: String? = null,
    val isPurchased: Boolean,
    val purchasedBy: Long? = null,
    val purchasedByNickname: String? = null,
    val purchasedAt: String? = null,
    val createdBy: Long,
    val createdAt: String,
    val updatedAt: String,
    val pendingPurchased: Boolean,
) {
    fun toEntity() = ShoppingItemEntity(
        id = id,
        householdId = householdId,
        name = name,
        category = category,
        quantity = quantity,
        unit = unit,
        memo = memo,
        isPurchased = isPurchased,
        purchasedBy = purchasedBy,
        purchasedByNickname = purchasedByNickname,
        purchasedAt = purchasedAt,
        createdBy = createdBy,
        createdAt = createdAt,
        updatedAt = updatedAt,
        pendingPurchased = pendingPurchased,
    )

    companion object {
        /** 대기 체크가 없는 행은 보관하지 않는다(null). */
        fun from(entity: ShoppingItemEntity): VaultedShoppingItem? {
            val pending = entity.pendingPurchased ?: return null
            return VaultedShoppingItem(
                id = entity.id,
                householdId = entity.householdId,
                name = entity.name,
                category = entity.category,
                quantity = entity.quantity,
                unit = entity.unit,
                memo = entity.memo,
                isPurchased = entity.isPurchased,
                purchasedBy = entity.purchasedBy,
                purchasedByNickname = entity.purchasedByNickname,
                purchasedAt = entity.purchasedAt,
                createdBy = entity.createdBy,
                createdAt = entity.createdAt,
                updatedAt = entity.updatedAt,
                pendingPurchased = pending,
            )
        }
    }
}

@Serializable
private data class VaultContent(
    /** 체크한 사용자. 알 수 없으면 null — 누구에게도 돌려주지 않는다. */
    val ownerUserId: Long?,
    val items: List<VaultedShoppingItem>,
)

/**
 * Phase 64: 세션 만료(토큰 갱신 거절)로 Room 캐시를 지울 때, 서버에 보내지 못한 장보기 체크를 사용자와 함께 보관한다.
 *
 * - [recordSessionUser]: 로그인·사용자 정보 조회 때 현재 사용자 id 를 기록한다(만료 시점엔 토큰이 이미 지워져 있어 따로 둔다).
 * - [stash]: 세션 만료 정리 직전, 대기 체크가 있는 행을 현재 사용자 소유로 보관한다.
 * - [pendingFor]·[discardStash]: 다음 로그인 때 호출. 같은 사용자면 보관한 행을 돌려주고(다시 넣은 뒤 비움), 다른 사용자(또는 소유자를 모름)면 버린다.
 * - [clear]: 직접 로그아웃(Phase 55 확인 절차를 거친 경우)에서 보관함과 사용자 기록을 모두 지운다.
 */
@Singleton
class PendingPurchaseVault @Inject constructor(
    private val store: VaultStore,
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun recordSessionUser(userId: Long) {
        // 같은 값이면 쓰지 않는다 (사용자 정보 조회마다 디스크 기록하지 않게)
        if (sessionUserId() == userId) return
        store.write(KEY_SESSION_USER, userId.toString())
    }

    fun sessionUserId(): Long? = store.read(KEY_SESSION_USER)?.toLongOrNull()

    /**
     * 대기 체크가 있는 행만 보관한다. 같은 사용자의 기존 보관분이 있으면 합친다(같은 행은 새 값).
     * 다른 사용자의 보관분은 덮어쓴다. 보관한 건수를 돌려준다.
     */
    fun stash(rows: List<ShoppingItemEntity>): Int {
        val owner = sessionUserId()
        val fresh = rows.mapNotNull { VaultedShoppingItem.from(it) }
        if (fresh.isEmpty()) return 0
        val existing = readContent()
        val merged = if (existing != null && owner != null && existing.ownerUserId == owner) {
            val freshIds = fresh.mapTo(HashSet()) { it.id }
            existing.items.filter { it.id !in freshIds } + fresh
        } else {
            fresh
        }
        store.write(KEY_CONTENT, json.encodeToString(VaultContent.serializer(), VaultContent(owner, merged)))
        return fresh.size
    }

    /**
     * 로그인한 [userId] 의 보관분을 돌려준다(보관함은 그대로 — Room 에 다시 넣은 뒤 [discardStash] 로 비운다).
     * 다른 사용자 것이거나 소유자를 모르면 바로 버리고 빈 목록을 돌려준다.
     */
    fun pendingFor(userId: Long): List<VaultedShoppingItem> {
        val content = readContent() ?: run {
            store.write(KEY_CONTENT, null)
            return emptyList()
        }
        if (content.ownerUserId != null && content.ownerUserId == userId) return content.items
        store.write(KEY_CONTENT, null)
        return emptyList()
    }

    /** 보관분만 비운다(사용자 기록은 유지). */
    fun discardStash() {
        store.write(KEY_CONTENT, null)
    }

    /** 보관 중인 건수 (확인·테스트용) */
    fun storedCount(): Int = readContent()?.items?.size ?: 0

    fun clear() {
        store.write(KEY_CONTENT, null)
        store.write(KEY_SESSION_USER, null)
    }

    private fun readContent(): VaultContent? {
        val raw = store.read(KEY_CONTENT) ?: return null
        // 읽을 수 없는 내용은 버린다
        return runCatching { json.decodeFromString(VaultContent.serializer(), raw) }.getOrNull()
    }

    companion object {
        private const val KEY_SESSION_USER = "session_user_id"
        private const val KEY_CONTENT = "pending_purchases"
    }
}
