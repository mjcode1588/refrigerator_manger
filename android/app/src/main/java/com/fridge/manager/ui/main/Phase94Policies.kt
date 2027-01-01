package com.fridge.manager.ui.main

import com.fridge.manager.domain.item.ImportAttempt
import android.os.Bundle
import androidx.compose.runtime.saveable.Saver
import androidx.core.os.bundleOf
import androidx.lifecycle.SavedStateHandle
import com.fridge.manager.domain.model.MenuRecommendation
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Phase 94: `오늘 메뉴` 화면에서 고른 재료 id 목록을 `rememberSaveable` 로 보존할 때 쓰는 변환.
 * (`List<Long>` 은 Bundle 에 바로 넣을 수 없어 `LongArray` 로 바꾼다.)
 */
val SelectedIdsSaver: Saver<List<Long>, LongArray> = Saver(
    save = { it.toLongArray() },
    restore = { it.toList() },
)

/** Phase 94: 사용 가능한 무료 AI가 없을 때 추천 버튼 아래 안내. 초기화 시각을 알면 함께 보여 준다. */
object NoFreeAiNotice {
    const val BASE = "사용 가능한 무료 AI가 없어요"

    /** @param resetLabel `AiUsageLogic.formatResetKst` 결과(예: `오늘 오후 3:00 초기화`). 모르면 `null`. */
    fun text(resetLabel: String?): String =
        resetLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { "$BASE · $it" } ?: "$BASE."
}

/** Phase 94: 레시피·영상 링크를 열 앱이 없을 때 안내. */
object ExternalLinkOpen {
    const val NO_APP_MESSAGE = "링크를 열 수 있는 앱이 없어요"
}

/**
 * Phase 94: `등록` 탭 초안을 프로세스 종료 뒤에도 되살리기 위한 저장 형태(사진 바이트·오류 문구 제외).
 * Phase 140: 제출 중 표시는 [submitInFlight] 로만 남겨 복원 때 안내한다(제출 중 상태로 되살리지는 않음).
 * `MainViewModel` 이 `SavedStateHandle` 에 JSON 문자열로 넣는다([AddItemDraftSaved]).
 */
@Serializable
data class AddItemDraftSnapshot(
    val defaultLocationId: Long? = null,
    val name: String = "",
    val locationId: Long? = null,
    val category: String? = null,
    val quantity: Double = AddItemDraftState.DEFAULT_QUANTITY,
    val unit: String = AddItemDraftState.DEFAULT_UNIT,
    val unitEdited: Boolean = false,
    val expiryType: String = AddItemDraftState.DEFAULT_EXPIRY_TYPE,
    val editedExpiryDate: String? = null,
    val memo: String = "",
    val scanModeName: String? = null,
    val extraLots: List<SavedLotRow> = emptyList(),
    val importText: String = "",
    val importNotice: String? = null,
    val importQueue: List<SavedImport> = emptyList(),
    val importedBaseline: SavedImportBaseline? = null,
    // Phase 133: AI가 읽었지만 지난 날짜라 채우지 않은 기한(작은 문자열)
    val importPastExpiryDate: String? = null,
    val importPastExpiryType: String? = null,
    // Phase 140: 저장 때 등록 중이었는지(복원 때 중복 등록 안내), 등록 중복 방지 키, AI 공유 사본 경로, 사진이 있었는지
    val submitInFlight: Boolean = false,
    val currentAttempt: SavedImportAttempt? = null,
    val submitIdempotencyKey: SavedIdempotencyKey? = null,
    val aiShareFilePath: String? = null,
    val hadPhoto: Boolean = false,
    // Phase 143: 챗봇 공유 뒤 AI 답을 기다리는 중(챗봇 앱에 있는 동안 앱이 종료돼도 돌아오면 클립보드 확인)
    val awaitingAiAnswer: Boolean = false,
)

@Serializable
data class SavedLotRow(val quantity: Double, val expiryDate: String)

@Serializable
data class SavedImport(
    val name: String,
    val categoryCode: String? = null,
    val locationId: Long? = null,
    val quantity: Double? = null,
    val unit: String? = null,
    val expiryType: String,
    val expiryDate: String? = null,
    val memo: String? = null,
    val attempt: SavedImportAttempt? = null,
)

/** Phase 175: 한 번에 등록으로 보낸 품목의 중복 방지 키·방식. */
@Serializable
data class SavedImportAttempt(val key: String, val lotTargetId: Long? = null, val atMs: Long) {
    constructor(attempt: ImportAttempt) : this(attempt.key, attempt.lotTargetId, attempt.atMs)

    fun toAttempt(): ImportAttempt? =
        if (IdempotencyKeys.isValid(key)) ImportAttempt(key, lotTargetId, atMs) else null
}

/** AI 가져오기로 채운 직후의 폼 값(`이 품목 건너뛰기` 확인 기준). */
@Serializable
data class SavedImportBaseline(
    val name: String,
    val category: String? = null,
    val locationId: Long? = null,
    val quantity: Double,
    val unit: String,
    val expiryType: String,
    val expiryDate: String? = null,
    val memo: String,
    val hasPhotos: Boolean,
    val extraLots: List<SavedLotRow> = emptyList(),
)

/**
 * Phase 94: 초안 저장 형태 ↔ JSON 문자열. Bundle 크기 제한(약 1MB, 프로세스 전체 공유) 때문에
 * [MAX_BYTES] 를 넘으면 붙여 넣은 답변·대기열을 빼고 다시 만들고, 그래도 넘으면 저장하지 않는다.
 */
object AddItemDraftSaved {
    const val KEY = "phase94_add_item_draft"
    const val BUNDLE_FIELD = "json"
    const val MAX_BYTES = 100 * 1024

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(snapshot: AddItemDraftSnapshot, maxBytes: Int = MAX_BYTES): String? {
        val full = json.encodeToString(snapshot)
        if (full.toByteArray(Charsets.UTF_8).size <= maxBytes) return full
        val trimmed = json.encodeToString(
            snapshot.copy(importText = "", importQueue = emptyList(), importNotice = null),
        )
        return trimmed.takeIf { it.toByteArray(Charsets.UTF_8).size <= maxBytes }
    }

    /**
     * [handle] 에 되살린 초안이 있으면 [draft] 에 채우고, 상태를 저장할 때마다 지금 초안을 넘기도록 등록한다.
     * (저장 시점에만 JSON 을 만들므로 입력할 때마다 비용이 들지 않는다.)
     */
    fun attach(
        handle: SavedStateHandle,
        draft: AddItemDraftState,
        // Phase 140: AI 공유 사본 파일이 아직 있는지(없으면 경로를 버림)
        fileExists: (String) -> Boolean = { java.io.File(it).isFile },
    ) {
        handle.get<Bundle>(KEY)?.getString(BUNDLE_FIELD)?.let(::decode)?.let { draft.restoreFrom(it, fileExists) }
        handle.setSavedStateProvider(KEY) {
            val encoded = encode(draft.toSnapshot())
            if (encoded == null) bundleOf() else bundleOf(BUNDLE_FIELD to encoded)
        }
    }

    /** 깨졌거나 비어 있으면 `null`(초안을 되살리지 않음). */
    fun decode(raw: String?): AddItemDraftSnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<AddItemDraftSnapshot>(raw) }.getOrNull()
    }
}

/**
 * Phase 94: 설정 저장소에 기억해 둔 진행 중 AI 추천을 앱을 다시 켰을 때 이어서 확인할지.
 * 너무 오래된 기억([MAX_AGE_MS] 초과)은 버리고, 지금 고른 가구와 같을 때만 자동으로 이어서 확인한다.
 */
object PendingMenuRestorePolicy {
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    fun isFresh(savedAtMs: Long, nowMs: Long): Boolean {
        val age = nowMs - savedAtMs
        return age in 0..MAX_AGE_MS
    }

    fun shouldAutoResume(savedHouseholdId: Long, currentHouseholdId: Long?, isGenerating: Boolean): Boolean =
        !isGenerating && currentHouseholdId != null && currentHouseholdId == savedHouseholdId
}

/**
 * Phase 94: 추천 목록 새로고침이 늦게 도착해 방금 끝난(성공한) 추천을 지우지 않게 한다.
 *
 * 새로고침을 시작할 때 [requestToken] 을 받아 두고, 응답이 오면 [merge] 로 합친다. 그 요청 뒤에 이 기기에서
 * 성공으로 끝난([markCompleted]) 추천이 응답에 없으면 지금 들고 있는 목록에서 앞에 남긴다.
 */
class MenuListFreshness {
    private var seq = 0L
    private val completedAt = HashMap<Long, Long>()

    // Phase 272: `다른 요리로` 응답으로 바꾼 추천(번호 → 그때의 순번)
    private val replacedAt = HashMap<Long, Long>()

    /**
     * Phase 272: 그 추천을 서버 응답(메뉴 바꾸기)으로 방금 바꿨다. 이보다 먼저 시작한 목록 요청의 응답은
     * 그 추천을 덮어쓰지 않는다([merge]).
     */
    @Synchronized
    fun markReplaced(recommendationId: Long) {
        seq += 1
        replacedAt[recommendationId] = seq
    }

    @Synchronized
    fun requestToken(): Long = seq

    @Synchronized
    fun markCompleted(recommendationId: Long) {
        seq += 1
        completedAt[recommendationId] = seq
    }

    @Synchronized
    fun merge(
        fetched: List<MenuRecommendation>,
        held: List<MenuRecommendation>,
        token: Long,
    ): List<MenuRecommendation> {
        val fetchedIds = fetched.mapTo(HashSet()) { it.id }
        val keep = held.filter { rec ->
            rec.id !in fetchedIds &&
                rec.status == "SUCCEEDED" &&
                (completedAt[rec.id] ?: Long.MIN_VALUE) > token
        }
        // Phase 272: 목록 요청을 시작한 뒤에 바꾼 추천은 들고 있는 값(더 새것)을 그대로 둔다
        val heldById = held.associateBy { it.id }
        val merged = fetched.map { rec ->
            if ((replacedAt[rec.id] ?: Long.MIN_VALUE) > token) heldById[rec.id] ?: rec else rec
        }
        return if (keep.isEmpty()) merged else keep + merged
    }

    /** 가구 전환·로그아웃 때 비운다. */
    @Synchronized
    fun reset() {
        completedAt.clear()
        replacedAt.clear()
    }
}
