package com.fridge.manager.ui.main

import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.network.NetworkErrorMessages
import com.fridge.manager.domain.model.MenuRecommendation
import com.fridge.manager.domain.menu.PendingMenuRecommendation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Phase 138: 생성 요청 중복 방지 키(Phase 137 서버 `Idempotency-Key`).
 *
 * 한 번의 제출에서 만든 키는 같은 내용으로 다시 시도하는 동안 그대로 쓴다(시간 초과 뒤 다시 눌러도 서버는 처음 응답을 돌려줌).
 * 내용이 바뀌면 새 키를 만든다(같은 키·다른 본문은 서버가 `422 IDEMPOTENCY_KEY_REUSED`).
 */
object IdempotencyKeys {
    const val IN_PROGRESS = "IDEMPOTENCY_IN_PROGRESS"
    const val KEY_REUSED = "IDEMPOTENCY_KEY_REUSED"

    private val VALID = Regex("^[A-Za-z0-9_-]{1,128}$")

    fun newKey(): String = UUID.randomUUID().toString()

    fun isValid(key: String): Boolean = VALID.matches(key)

    /** 요청 내용 지문(데이터 클래스 문자열의 SHA-256). 같은 내용이면 같은 값. */
    fun fingerprint(request: Any?): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(request.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** 실패 뒤 키를 남길지. 서버가 키를 다른 본문에 썼다고 거절하면 버리고 다음에 새 키를 만든다. */
    fun keepAfterFailure(errorCode: String?): Boolean = errorCode != KEY_REUSED
}

/**
 * Phase 138: 제출 하나의 중복 방지 키. 지문이 같으면 같은 키, 다르면 새 키. 성공·초기화하면 [clear].
 *
 * Phase 139: 키는 만든 뒤 [ttlMs](10분) 안의 같은 내용 다시 시도에만 쓴다. 오래 남은 키로 나중에 일부러 같은 내용을
 * 다시 만들면 서버가 예전 응답을 돌려줘 만들어지지 않기 때문이다. [keyFor] 는 시도 시작으로 보고 실패 시각을 지운다.
 */
class IdempotencyKeyHolder(
    private val newKey: () -> String = IdempotencyKeys::newKey,
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = SubmissionKeyTtl.TTL_MS,
) {
    private var key: String? = null
    private var fingerprint: String? = null
    private var createdAtMs: Long = 0L
    private var failedAtMs: Long? = null

    @Synchronized
    fun keyFor(fingerprint: String): String {
        val current = key
        val nowMs = now()
        failedAtMs = null
        if (current != null && this.fingerprint == fingerprint && SubmissionKeyTtl.isReusable(createdAtMs, nowMs, ttlMs)) {
            return current
        }
        val created = newKey()
        key = created
        this.fingerprint = fingerprint
        createdAtMs = nowMs
        return created
    }

    @Synchronized
    fun clear() {
        key = null
        fingerprint = null
        failedAtMs = null
    }

    @Synchronized
    fun currentKey(): String? = key

    /** Phase 140: 앱 종료 뒤 되살리기 위한 키·지문·만든 시각(키가 없으면 `null`). */
    @Synchronized
    fun snapshot(): SavedIdempotencyKey? {
        val k = key ?: return null
        val f = fingerprint ?: return null
        return SavedIdempotencyKey(k, f, createdAtMs)
    }

    /**
     * Phase 140: [snapshot] 으로 저장한 키를 되살린다. 만든 지 [ttlMs] 가 지났거나 형식이 맞지 않으면 버린다
     * (Phase 139 10분 규칙). 실패 시각은 되살리지 않는다.
     */
    @Synchronized
    fun restore(saved: SavedIdempotencyKey?) {
        failedAtMs = null
        if (saved == null || !IdempotencyKeys.isValid(saved.key) ||
            !SubmissionKeyTtl.isReusable(saved.createdAtMs, now(), ttlMs)
        ) {
            key = null
            fingerprint = null
            return
        }
        key = saved.key
        fingerprint = saved.fingerprint
        createdAtMs = saved.createdAtMs
    }

    /** Phase 139: 마지막 시도가 실패로 끝난 시각(진행 중이거나 실패가 없으면 `null`). */
    @Synchronized
    fun failedAt(): Long? = failedAtMs

    @Synchronized
    private fun markFailed() {
        if (key != null) failedAtMs = now()
    }

    /** 실패 뒤: [IdempotencyKeys.keepAfterFailure] 가 아니면 버리고, 남기면 실패 시각을 적는다. */
    fun onFailure(errorCode: String?) {
        if (IdempotencyKeys.keepAfterFailure(errorCode)) markFailed() else clear()
    }
}

/**
 * Phase 138: 창에서 여는 생성 요청(묶음 추가·일부 개봉·장보기 추가·장소 추가)의 키를 저장 이름별로 둔다.
 *
 * Phase 139: 같은 내용이어도 키를 만든 지 10분이 넘으면 새 키. 창이 성공 없이 닫히면 [drop], 목록을 다시 받으면
 * 그 전에 실패로 끝난 키를 [dropSettled] 로 버린다(이후 같은 내용은 사용자가 목록을 보고 일부러 다시 만드는 것).
 */
class SubmissionKeyStore(
    private val newKey: () -> String = IdempotencyKeys::newKey,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val holders = mutableMapOf<String, IdempotencyKeyHolder>()

    private fun holder(scope: String): IdempotencyKeyHolder = synchronized(holders) {
        holders.getOrPut(scope) { IdempotencyKeyHolder(newKey, now) }
    }

    fun keyFor(scope: String, request: Any?): String = holder(scope).keyFor(IdempotencyKeys.fingerprint(request))

    fun succeeded(scope: String) {
        synchronized(holders) { holders.remove(scope) }
    }

    fun failed(scope: String, errorCode: String?) {
        val existing = synchronized(holders) { holders[scope] } ?: return
        existing.onFailure(errorCode)
        if (existing.currentKey() == null) succeeded(scope)
    }

    /** Phase 139: 창이 성공 없이 닫힘 — 그 저장 이름의 키를 버린다. */
    fun drop(scope: String) = succeeded(scope)

    /**
     * Phase 139: 목록 동기화가 성공한 뒤. [prefixes] 로 시작하는 저장 이름 중 동기화 시작([syncStartedAtMs]) 전에
     * 실패로 끝난 키만 버린다(진행 중이거나 동기화 뒤에 실패한 키는 남김).
     */
    fun dropSettled(prefixes: Collection<String>, syncStartedAtMs: Long) {
        synchronized(holders) {
            holders.entries.removeAll { (scope, h) ->
                prefixes.any { scope.startsWith(it) } && h.failedAt()?.let { it <= syncStartedAtMs } == true
            }
        }
    }

    fun currentKey(scope: String): String? = synchronized(holders) { holders[scope]?.currentKey() }

    fun clearAll() {
        synchronized(holders) { holders.clear() }
    }
}

/** Phase 138: 중복 방지 키 저장 이름(창 저장 이름과 같은 단위). */
object SubmissionScopes {
    fun shoppingCreate(saveKey: String): String = "shopping:$saveKey"
    const val SHOPPING_FROM_ITEM = "shopping:from-item"
    const val LOCATION_CREATE = "location-create"
    fun lotAdd(itemId: Long): String = "lot-add:$itemId"
    fun lotOpen(lotId: Long): String = "lot-open:$lotId"

    /** Phase 272: 요리 후보로 메뉴 만들기·메뉴 하나 바꾸기(다시 눌러도 같은 내용이면 같은 키). */
    const val MENU_FROM_CATALOG = "menu-catalog"
    fun menuReplace(recommendationId: Long, menuIndex: Int): String = "menu-replace:$recommendationId:$menuIndex"

    /** Phase 139: 목록 동기화 뒤 버릴 저장 이름 앞부분(품목 목록·장보기 목록·장소 목록). */
    val ITEM_PREFIXES = listOf("lot-add:", "lot-open:")
    val SHOPPING_PREFIXES = listOf("shopping:")
    val LOCATION_PREFIXES = listOf(LOCATION_CREATE)

    /** Phase 139: 창 저장 이름([SaveKeys]·[LotActionKeys]) → 중복 방지 키 저장 이름. 생성 창이 아니면 `null`. */
    fun forSaveKey(saveKey: String): String? = when {
        saveKey == SaveKeys.SHOPPING_CREATE || saveKey == SaveKeys.SHOPPING_QUICK_ADD -> shoppingCreate(saveKey)
        saveKey == LOCATION_CREATE -> LOCATION_CREATE
        saveKey.startsWith("lot-add:") || saveKey.startsWith("lot-open:") -> saveKey
        else -> null
    }
}

/**
 * Phase 138: 품목 등록 다시 시도 때 이미 올린 사진 키를 다시 쓴다. 사진(압축 결과 객체)이 같을 때만 쓰고,
 * 다시 고르면 새로 올린다(같은 사진 키면 본문이 같아 같은 중복 방지 키가 쓰인다).
 */
class UploadedPhotoKeys(val photos: CompressedItemPhotos, val detailKey: String, val thumbKey: String) {
    fun keysFor(current: CompressedItemPhotos): Pair<String, String>? =
        if (current === photos) detailKey to thumbKey else null
}

/** Phase 138: 오프라인 표시·쓰기 막기. */
object OfflineWriteGuard {
    const val BANNER_TEXT = "오프라인 — 변경 사항이 저장되지 않아요"

    /** 쓰기 전에: 오프라인이면 바로 보여 줄 문구, 아니면 `null`(보냄). */
    fun blockMessage(isOnline: Boolean): String? = if (isOnline) null else NetworkErrorMessages.OFFLINE

    /** 평소 사용 중(저장된 목록 보기 배너가 없을 때) 오프라인이면 상단 띠를 보인다. */
    fun showBanner(isOnline: Boolean, isSavedListMode: Boolean, isLoggedIn: Boolean): Boolean =
        !isOnline && !isSavedListMode && isLoggedIn
}

/** Phase 138: 품목 동작 진행 중 이름(뷰모델 [InFlightKeys]·화면 버튼 막기). */
object ItemActionKeys {
    /** 소비·폐기·이동 — 같은 품목에서 하나만. */
    fun item(itemId: Long): String = "item:$itemId"

    /** 수량 −/+ 진행 표시(Phase 79 순서 실행기로 연타는 차례로 보냄 — 막지 않고 표시만). */
    fun quantity(itemId: Long): String = "item-qty:$itemId"
    fun shoppingDelete(itemId: Long): String = "shopping-delete:$itemId"
    fun categoryDelete(categoryId: Long): String = "category-delete:$categoryId"
    fun locationDelete(locationId: Long): String = "location-delete:$locationId"

    /** 상세 시트의 소비·폐기·이동 버튼을 막을지(수량 변경 진행 중에도 막음). */
    fun isItemBusy(inFlight: Set<String>, itemId: Long): Boolean =
        item(itemId) in inFlight || quantity(itemId) in inFlight
}

/** Phase 138: 같은 이름이 여러 번 겹쳐 진행될 수 있는 동작(수량 −/+)의 진행 표시. 0이 되면 이름을 뺀다. */
class InFlightCounts {
    private val counts = mutableMapOf<String, Int>()
    private val _keys = MutableStateFlow<Set<String>>(emptySet())
    val keys: StateFlow<Set<String>> = _keys.asStateFlow()

    @Synchronized
    fun start(key: String) {
        counts[key] = (counts[key] ?: 0) + 1
        _keys.value = counts.keys.toSet()
    }

    @Synchronized
    fun finish(key: String) {
        val next = (counts[key] ?: 0) - 1
        if (next <= 0) counts.remove(key) else counts[key] = next
        _keys.value = counts.keys.toSet()
    }
}

/** Phase 138: 연결 오류로 실패한 동작의 `다시 시도` 스낵바. [id] 는 같은 문구가 이어져도 다시 띄우기 위한 번호. */
data class RetryPrompt(val id: Long, val message: String, val retry: () -> Unit) {
    companion object {
        const val ACTION_LABEL = "다시 시도"
    }
}

/** Phase 138: 다시 시도할 만한 연결 오류(끊김·시간 초과)인지. 동작이 다시 보내도 안전한지는 Phase 139 [ActionRetryPolicy]. */
object ConnectivityRetry {
    fun isRetryable(err: Throwable): Boolean = err is IOException
}

/**
 * Phase 138: `냉장고에 넣기` 시간 초과·중복 입고. 실제로는 옮겨졌는데 응답만 못 받은 경우가 있어
 * 네트워크 오류·`409 SHOPPING_ITEM_ALREADY_MOVED` 면 목록을 다시 받고, `409` 는 이미 넣은 것으로 본다.
 */
object InventoryMoveRecovery {
    const val ALREADY_MOVED = "SHOPPING_ITEM_ALREADY_MOVED"

    fun isAlreadyMoved(httpCode: Int?, errorCode: String?): Boolean = httpCode == 409 && errorCode == ALREADY_MOVED

    /** Phase 184: 다른 가족이 먼저 옮기거나 지운 장보기 품목(요청 전에 이미 없어 `404`) */
    const val ITEM_NOT_FOUND = "SHOPPING_ITEM_NOT_FOUND"

    /** Phase 184: 다른 가족이 지운 보관 장소 */
    const val LOCATION_NOT_FOUND = "LOCATION_NOT_FOUND"
    const val ITEM_GONE_MESSAGE = "다른 가족이 먼저 옮기거나 지운 품목이 있어 목록을 새로 받았어요. 다시 눌러 주세요."
    const val LOCATION_GONE_MESSAGE = "고른 보관 장소가 삭제됐어요. 장소를 다시 골라 주세요."

    /** 목록이 낡아서 난 오류면 다시 받아야 다음 시도가 성공한다(Phase 184: 없는 품목·장소 포함). */
    fun shouldSync(err: Throwable?, errorCode: String?): Boolean =
        err is IOException || errorCode == ALREADY_MOVED || staleMessage(errorCode) != null

    /** 기기의 목록이 낡아서 난 오류의 안내. 아니면 `null`. */
    fun staleMessage(errorCode: String?): String? = when (errorCode) {
        ITEM_NOT_FOUND -> ITEM_GONE_MESSAGE
        LOCATION_NOT_FOUND -> LOCATION_GONE_MESSAGE
        else -> null
    }
}

/** Phase 138: 삭제 응답 `404`(시간 초과 뒤 다시 지움 — 이미 지워짐)는 성공으로 본다. */
object DeleteGonePolicy {
    fun treatAsDeleted(httpCode: Int): Boolean = httpCode == 404
}

/**
 * Phase 138: AI 추천 요청(`POST`)이 끊기거나 시간 초과되면 서버에 작업이 만들어졌을 수 있다. 목록을 다시 받아
 * 지금 가구의 진행 중 작업 중 [WINDOW_MS] 안에 만들어진 가장 최근 것을 이어서 확인한다.
 */
object MenuPostTimeoutRecovery {
    const val WINDOW_MS = 2 * 60 * 1000L
    const val RESUME_MESSAGE = "보낸 추천 요청이 진행 중이에요. 이어서 확인할게요."

    fun shouldRecover(err: Throwable, postInFlight: Boolean): Boolean = postInFlight && err is IOException

    fun pickRunning(list: List<MenuRecommendation>, householdId: Long, nowMs: Long): Long? =
        list.asSequence()
            .filter { it.householdId == householdId && PendingMenuRecommendation.isInProgress(it.status) }
            .mapNotNull { rec -> parseMillis(rec.createdAt)?.let { rec.id to it } }
            .filter { (_, created) -> nowMs - created in -WINDOW_MS..WINDOW_MS }
            .maxByOrNull { (_, created) -> created }
            ?.first

    internal fun parseMillis(text: String): Long? =
        runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.LocalDateTime.parse(text).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
                .getOrNull()
}
