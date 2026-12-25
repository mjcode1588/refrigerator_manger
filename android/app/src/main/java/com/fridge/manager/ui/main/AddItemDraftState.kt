package com.fridge.manager.ui.main

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.PhotoPickSequencer
import com.fridge.manager.core.network.ValidationErrorMessages
import com.fridge.manager.domain.item.AiItemImport
import com.fridge.manager.domain.item.ImportAttempt
import com.fridge.manager.domain.item.ItemLots
import com.fridge.manager.domain.item.LotDraftRow
import com.fridge.manager.domain.item.ResolvedItemImport
import com.fridge.manager.domain.usecase.CalculateDDayUseCase
import java.time.Clock
import java.time.LocalDate

/**
 * Phase 27: `새 품목 등록` 화면의 작성 중 초안. (Phase 30부터 바텀시트가 아닌 `등록` 탭 페이지)
 *
 * `MainViewModel` 이 소유하므로 다른 탭에 다녀오거나 동기화로 목록이 갱신되어도
 * 입력이 유지된다(앱 프로세스가 살아 있는 동안). 등록 성공·`초기화`·로그아웃·가구 전환 시에만 비운다.
 * Phase 94: 프로세스가 종료돼도 [toSnapshot]·[restoreFrom] 으로 `SavedStateHandle` 에 보존한다(사진 바이트 제외).
 *
 * `locationId` / `category` 가 `null` 이면 "사용자가 아직 고르지 않음"을 뜻하며, 화면이
 * [resolveLocationId] / [resolveCategory] 로 기본값을 정한다.
 */
@Stable
class AddItemDraftState(
    // Phase 72: 기본 유통기한 날짜는 기기 시간대가 아닌 한국 시간(KST) 기준
    private val today: () -> LocalDate = { kstDate(Clock.systemUTC()) },
) {
    /**
     * Phase 30: `냉장고` 탭의 `품목 추가` 버튼으로 들어올 때 넘겨받은 기본 보관 장소.
     * 사용자가 장소를 직접 고르기 전까지만 쓰이며 [hasContent] 에는 포함하지 않는다.
     */
    var defaultLocationId by mutableStateOf<Long?>(null)

    /**
     * Phase 215: `등록한 뒤 계속 입력`. 켜 두면 등록에 성공해도 `등록` 탭에 머물고 보관 장소·카테고리를 남긴다
     * (장 본 뒤 여러 개를 연달아 등록). 입력을 비워도([clearFields]·[reset]) 꺼지지 않고, 로그아웃·가구 전환 때 끈다.
     */
    var keepAdding by mutableStateOf(false)

    /** Phase 216: 계속 입력으로 폼을 비울 때마다 하나씩 올린다(화면이 맨 위 이름 칸으로 올라가는 신호). */
    var keepAddingClearedCount by mutableIntStateOf(0)
        private set

    var name by mutableStateOf("")
    var locationId by mutableStateOf<Long?>(null)
    var category by mutableStateOf<String?>(null)
    var quantity by mutableDoubleStateOf(DEFAULT_QUANTITY)
    var unit by mutableStateOf(DEFAULT_UNIT)

    /**
     * Phase 38: 사용자가 단위 칸을 직접 바꿨는지. 바꾸지 않았으면(기본값 그대로) 같은 품목 찾기에서
     * 단위를 '비어 있음'으로 보고 이름만으로 후보를 찾는다. [updateUnit]·AI 가져오기에서 켜고 초기화 때 끈다.
     */
    var unitEdited by mutableStateOf(false)
    var expiryType by mutableStateOf(DEFAULT_EXPIRY_TYPE)

    /**
     * Phase 79: 사용자가 직접 고른 기한 날짜. `null` 이면 아직 고르지 않은 것이며,
     * [expiryDate] 는 읽을 때마다 오늘(KST)+7일로 다시 계산한다. 초안을 며칠 열어 두어도
     * 지난 기본 날짜로 저장되지 않는다.
     */
    private var editedExpiryDate by mutableStateOf<String?>(null)

    /** 첫 행 기한 날짜. 직접 고르지 않았으면 표시·등록 시점의 오늘(KST)+7일. */
    var expiryDate: String
        get() = editedExpiryDate ?: defaultExpiryDate()
        set(value) {
            editedExpiryDate = value
        }

    /** Phase 79: 사용자가 기한 날짜를 직접 바꿨는지. */
    val expiryDateEdited: Boolean
        get() = editedExpiryDate != null
    var memo by mutableStateOf("")
    var scanModeName by mutableStateOf<String?>(null)
    var photos by mutableStateOf<CompressedItemPhotos?>(null)

    /**
     * Phase 79: 사진을 비울 때(`초기화`·등록 성공·AI 가져오기)마다 늘어나는 세대 번호.
     * Phase 88: 새로 고를 때·사진을 지울 때도 늘린다([beginPhotoPick]·[removePhoto]).
     * 압축을 시작할 때 값을 받아 두고, 끝났을 때 값이 달라졌으면 결과를 버린다([acceptCompressedPhotos]).
     */
    private val photoPicks = PhotoPickSequencer()

    val photoGeneration: Int
        get() = photoPicks.generation

    /** Phase 88: 최신 선택이 아직 압축 중인지(지우거나 비우면 바로 `false`). */
    val isCompressingPhoto: Boolean
        get() = photoPicks.isBusy

    /**
     * Phase 108: 사진 처리 실패 문구. 압축이 뷰모델 범위에서 끝나므로 화면이 다시 만들어져도 보이도록 초안에 둔다.
     */
    var photoError by mutableStateOf<String?>(null)

    /** Phase 88: 카메라·앨범에서 새로 고를 때마다 번호를 올려, 앞서 고른 사진이 늦게 끝나도 덮어쓰지 않게 한다. */
    fun beginPhotoPick(): Int {
        // Phase 131: 새로 고른 사진이 앞선 AI 공유 사진 압축을 대신한다
        aiSharePickGeneration = null
        return photoPicks.begin()
    }

    /** Phase 88: 압축 실패 때 진행 표시를 내린다. [generation] 이 최신이면 `true`(오류를 보여 줘도 됨). */
    fun finishPhotoPick(generation: Int): Boolean = photoPicks.finish(generation)

    /** Phase 88: 사진만 지운다. 압축 중이던 사진도 버린다. */
    fun removePhoto() {
        photos = null
        photoPicks.invalidate()
        photoFromAiShare = false
        aiSharePickGeneration = null
    }

    /** Phase 79: [generation] 이후 초안이 비워지지 않았을 때만 압축된 사진을 넣는다. 넣었으면 `true`. */
    fun acceptCompressedPhotos(generation: Int, compressed: CompressedItemPhotos): Boolean {
        if (!photoPicks.finish(generation)) return false
        photos = compressed
        // Phase 131: `사진` 칸에서 직접 고른 사진은 AI 공유 사진이 아니다
        photoFromAiShare = false
        return true
    }

    // Phase 131: `사진 찍고 AI에 보내기` — 한 번 찍은 사진을 품목 사진과 챗봇 공유에 함께 쓴다.
    /** 지금 붙은 사진이 AI 공유로 찍은 사진인지. 그렇다면 붙여 넣은 답을 채워도 사진을 지우지 않는다. */
    var photoFromAiShare by mutableStateOf(false)
        private set

    /** 대기열 품목에 다시 붙일 AI 공유 사진(메모리에만, Phase 94 저장 상태에는 넣지 않음). */
    var aiSharePhotos by mutableStateOf<CompressedItemPhotos?>(null)
        private set

    /** `대기열 품목에도 같은 사진 쓰기`(기본 켬). */
    var reuseAiPhotoForQueue by mutableStateOf(true)

    /** 화면이 띄울 공유 요청. 화면이 공유 시트를 띄우기 전에 [consumeAiShareRequest] 로 비운다. */
    var pendingAiShare by mutableStateOf<AiShareRequest?>(null)
        private set

    /** 챗봇에 보낸 원본 사본 파일 경로. 대기열이 끝나거나 초안을 비우면 [onAiShareFileReleased] 로 지운다. */
    var aiShareFilePath: String? = null
        private set

    /** 뷰모델이 사본 파일을 지우는 함수를 넣는다. */
    var onAiShareFileReleased: ((String) -> Unit)? = null

    private var aiShareRequestCounter = 0

    /** AI 공유 사진이 압축 중일 때의 선택 번호(답을 먼저 붙여 넣어도 압축 결과를 버리지 않게). */
    private var aiSharePickGeneration: Int? = null

    /** Phase 131: AI 공유용으로 새 사진 압축을 시작한다. */
    fun beginAiSharePhotoPick(): Int = photoPicks.begin().also { aiSharePickGeneration = it }

    /** Phase 131: AI 공유 사진 압축 결과. 최신 선택이면 품목 사진으로 넣고 대기열용으로 기억한다. */
    fun acceptAiSharePhotos(generation: Int, compressed: CompressedItemPhotos): Boolean {
        if (aiSharePickGeneration == generation) aiSharePickGeneration = null
        if (!photoPicks.finish(generation)) return false
        photos = compressed
        aiSharePhotos = compressed
        photoFromAiShare = true
        return true
    }

    /** Phase 131: AI 공유 사진 압축 실패 등으로 끝났을 때 진행 표시를 내린다. */
    fun finishAiSharePhotoPick(generation: Int): Boolean {
        if (aiSharePickGeneration == generation) aiSharePickGeneration = null
        return photoPicks.finish(generation)
    }

    /** Phase 135: [generation] AI 공유 선택이 아직 최신인지. */
    fun isAiSharePickCurrent(generation: Int): Boolean = aiSharePickGeneration == generation

    /**
     * Phase 135: [generation] 선택이 아직 최신(초기화·다시 고르기 없음)일 때만 원본 사본을 붙인다.
     * 아니면 늦게 끝난 사본 파일을 지우고 공유 창을 띄우지 않는다. 붙였으면 `true`.
     */
    fun attachAiShareFileIfCurrent(generation: Int, path: String): Boolean {
        if (aiSharePickGeneration != generation) {
            onAiShareFileReleased?.invoke(path)
            return false
        }
        attachAiShareFile(path)
        return true
    }

    /** Phase 131: 원본 사본을 만들었다. 앞선 사본은 지우고 화면에 공유 요청을 남긴다. */
    fun attachAiShareFile(path: String) {
        val previous = aiShareFilePath
        if (previous != null && previous != path) onAiShareFileReleased?.invoke(previous)
        aiShareFilePath = path
        aiShareRequestCounter += 1
        pendingAiShare = AiShareRequest(aiShareRequestCounter, path)
    }

    /** Phase 131: 화면이 공유 시트를 띄우기 전에 부른다. 같은 요청이면 비우고 `true`. */
    fun consumeAiShareRequest(request: AiShareRequest): Boolean {
        if (pendingAiShare != request) return false
        pendingAiShare = null
        return true
    }

    /** Phase 131: 사본 파일·기억한 사진·공유 요청을 비운다(대기열 끝·초안 비우기). */
    private fun releaseAiShare() {
        aiShareFilePath?.let { path -> onAiShareFileReleased?.invoke(path) }
        aiShareFilePath = null
        aiSharePhotos = null
        photoFromAiShare = false
        pendingAiShare = null
        aiSharePickGeneration = null
        reuseAiPhotoForQueue = true
    }

    /**
     * Phase 36: `유통기한이 다른 묶음 추가`로 늘린 2번째 이후 수량·기한 행.
     * 첫 행은 [quantity]·[expiryDate] 이다. 행이 2개 이상이면 `lots` 로 전송한다.
     */
    var extraLots by mutableStateOf<List<LotDraftRow>>(emptyList())

    var isSubmitting by mutableStateOf(false)
    var submitError by mutableStateOf<String?>(null)

    /**
     * Phase 138: 등록 요청의 중복 방지 키(Phase 137). 같은 내용으로 다시 시도하면 같은 키를 쓰고,
     * 등록 성공(다음 대기열 품목 포함)·초기화 때 비운다.
     */
    val submitIdempotencyKey = IdempotencyKeyHolder()

    /** Phase 138: 첫 시도에 이미 올린 사진 키(같은 사진으로 다시 시도하면 다시 올리지 않음). 사진 바꾸면 쓰이지 않음. */
    var uploadedPhotoKeys: UploadedPhotoKeys? = null

    // Phase 28: AI 챗봇 JSON 붙여넣기
    /** 붙여 넣은 AI 답변 원문. */
    var importText by mutableStateOf("")
    var importError by mutableStateOf<String?>(null)
    var importNotice by mutableStateOf<String?>(null)

    /**
     * Phase 143: 챗봇 공유 시트를 띄웠고 아직 답을 채우지 않았다. 화면에 돌아오면(ON_RESUME) 클립보드를 확인한다.
     * 채우기([loadImports])·초기화([clearFields])에서 내린다.
     */
    var awaitingAiAnswer by mutableStateOf(false)
    /** 현재 폼에 채워진 품목 다음에 등록할 품목들. */
    var importQueue by mutableStateOf<List<ResolvedItemImport>>(emptyList())

    /**
     * Phase 133: AI가 읽었지만 오늘(KST)보다 이전이라 기한 칸에 채우지 않은 날짜(제조일자일 수 있음).
     * [usePastImportDate] 로 그대로 쓸 수 있다. 다음 품목을 채우거나 비우면 지운다.
     */
    var importPastExpiryDate by mutableStateOf<String?>(null)
        private set

    /** Phase 133: 보류한 날짜와 함께 온 기한 유형. */
    var importPastExpiryType by mutableStateOf<String?>(null)
        private set

    /** Phase 133: 지난 날짜 판단에 쓰는 오늘(KST). */
    val todayKst: LocalDate
        get() = today()

    /** Phase 133: 지난 날짜 안내를 보일지. */
    val showPastImportNotice: Boolean
        get() = AiImportPastExpiry.showNotice(importPastExpiryDate, expiryType, expiryDateEdited)

    /** Phase 133: `이 날짜 그대로 쓰기` — 보류한 날짜와 유형을 기한 칸에 넣는다. */
    fun usePastImportDate() {
        val date = importPastExpiryDate ?: return
        expiryType = importPastExpiryType?.takeIf { it != AiItemImport.EXPIRY_NONE }
            ?: AiItemImport.EXPIRY_BEST_BEFORE
        editedExpiryDate = date
        importPastExpiryDate = null
        importPastExpiryType = null
    }

    /** 사용자가 기본값에서 무엇이든 바꿨는지 (`초기화` 버튼 노출 기준). */
    val hasContent: Boolean
        get() = name.isNotBlank() ||
            memo.isNotBlank() ||
            photos != null ||
            locationId != null ||
            category != null ||
            quantity != DEFAULT_QUANTITY ||
            unit != DEFAULT_UNIT ||
            expiryType != DEFAULT_EXPIRY_TYPE ||
            (editedExpiryDate != null && editedExpiryDate != defaultExpiryDate()) ||
            importText.isNotBlank() ||
            importQueue.isNotEmpty() ||
            extraLots.isNotEmpty()

    /** 화면에서 단위를 바꿀 때 쓴다. 값이 실제로 달라질 때만 [unitEdited] 를 켠다. */
    fun updateUnit(value: String) {
        if (value == unit) return
        unit = value
        unitEdited = true
    }

    /** Phase 38: 같은 품목 찾기에 쓸 단위. 사용자가 단위를 바꾸지 않았으면 null(단위 비교 생략). */
    val unitForMatching: String?
        get() = unit.takeIf { unitEdited }

    /** 첫 행([quantity]·[expiryDate])을 포함한 모든 수량·기한 행. */
    val lotRows: List<LotDraftRow>
        get() = listOf(LotDraftRow(quantity, expiryDate)) + extraLots

    val canAddLotRow: Boolean
        get() = 1 + extraLots.size < ItemLots.MAX_LOTS

    /** 새 묶음 행을 추가한다 (수량 1, 기한은 첫 행과 같게 시작). */
    fun addLotRow() {
        if (!canAddLotRow) return
        extraLots = extraLots + LotDraftRow(quantity = DEFAULT_QUANTITY, expiryDate = expiryDate)
    }

    /** [index] 는 [extraLots] 기준 (첫 행 제외). */
    fun updateExtraLot(index: Int, row: LotDraftRow) {
        if (index !in extraLots.indices) return
        extraLots = extraLots.toMutableList().also { it[index] = row }
    }

    fun removeExtraLot(index: Int) {
        if (index !in extraLots.indices) return
        extraLots = extraLots.filterIndexed { i, _ -> i != index }
    }

    /**
     * Phase 38: `기존 품목에 묶음 추가`가 중간에 실패했을 때, 이미 추가된 앞쪽 [count]개 행을 지운다.
     * 남은 첫 행이 [quantity]·[expiryDate] 가 되고 나머지가 [extraLots] 가 되므로 다시 누르면 남은 행만 보낸다.
     * [count] 가 0 이하이면 아무것도 바꾸지 않는다(행 1개 입력에서 첫 요청이 실패한 경우 포함).
     * 모든 행을 지우게 되면(전부 추가됨) 바꾸지 않는다. 그때는 성공 처리로 초기화한다.
     */
    fun dropLeadingLotRows(count: Int) {
        if (count <= 0) return
        val remaining = lotRows.drop(count)
        val first = remaining.firstOrNull() ?: return
        quantity = first.quantity
        expiryDate = first.expiryDate
        extraLots = remaining.drop(1)
    }

    /** 초안의 보관 장소가 아직 존재하면 그대로, 아니면 [fallback]. */
    fun resolveLocationId(validIds: Collection<Long>, fallback: Long): Long =
        locationId?.takeIf { it in validIds } ?: fallback

    /** 초안의 카테고리가 아직 존재하면 그대로, 아니면 첫 카테고리(없으면 `ETC`). */
    fun resolveCategory(validCodes: List<String>): String =
        category?.takeIf { it in validCodes } ?: validCodes.firstOrNull() ?: FALLBACK_CATEGORY

    /** AI 가져오기 결과를 폼에 채운다. 첫 품목은 바로 채우고 나머지는 대기열에 둔다. */
    fun loadImports(items: List<ResolvedItemImport>) {
        val first = items.firstOrNull() ?: return
        // Phase 131: AI 공유로 찍은 사진(압축 중 포함)이면 붙여 넣은 답을 채워도 사진을 그대로 둔다
        val photoAction = AiQueuePhotoReuse.forFirstImport(
            photoFromAiShare = photoFromAiShare,
            hasPhotos = photos != null,
            aiSharePickPending = aiSharePickGeneration != null && isCompressingPhoto,
        )
        applyImport(first, photoAction)
        importQueue = items.drop(1)
        importText = ""
        importError = null
        awaitingAiAnswer = false
        importNotice = if (items.size > 1) {
            "${items.size}개 품목을 불러왔습니다. 등록하면 다음 품목이 이어서 채워집니다."
        } else {
            "내용을 채웠습니다. 확인 후 등록해 주세요."
        }
    }

    /** Phase 88: AI 가져오기로 채운 직후의 폼 값. 사용자가 그 뒤에 고쳤는지 확인할 때 쓴다. */
    private var importedSnapshot: ImportedFormSnapshot? = null

    private data class ImportedFormSnapshot(
        val name: String,
        val category: String?,
        val locationId: Long?,
        val quantity: Double,
        val unit: String,
        val expiryType: String,
        val expiryDate: String?,
        val memo: String,
        val hasPhotos: Boolean,
        val extraLots: List<LotDraftRow>,
    )

    private fun currentFormSnapshot() = ImportedFormSnapshot(
        name = name,
        category = category,
        locationId = locationId,
        quantity = quantity,
        unit = unit,
        expiryType = expiryType,
        expiryDate = editedExpiryDate,
        memo = memo,
        hasPhotos = photos != null,
        extraLots = extraLots,
    )

    /**
     * Phase 88: AI 가져오기로 채운 품목을 사용자가 고쳤는지(`이 품목 건너뛰기` 전에 확인을 물을지).
     * 가져온 품목이 아니면 `false`.
     */
    val hasEditsSinceImport: Boolean
        get() = importedSnapshot?.let { it != currentFormSnapshot() } ?: false

    /**
     * Phase 88: 지금 폼에 채워진(가져온) 품목을 등록하지 않고 버리고 대기열의 다음 품목을 채운다.
     * (화면 문구 `이 품목 건너뛰기` — 예전 `다음 품목: X [건너뛰기]` 는 X 가 아니라 이 품목을 버렸다.)
     */
    fun skipCurrentImport(): Boolean = advanceImportQueue()

    /** Phase 175: 지금 폼의 품목을 한 번에 등록으로 보냈지만 결과를 모를 때의 키(품목 등록도 이 키를 쓴다). */
    var currentAttempt: ImportAttempt? = null

    /** Phase 175: 보내기 직전에 키를 적어 둔다. 등록 중 앱이 종료돼도 되살린 뒤 같은 키로 다시 보낸다. */
    fun rememberAttempts(items: List<ResolvedItemImport>) {
        currentAttempt = items.firstOrNull()?.attempt
        importQueue = items.drop(1)
    }

    /** Phase 170: 한 번에 등록 진행(`등록 중 3/7`). 등록 중이 아니면 `null`. */
    var bulkProgress by mutableStateOf<Pair<Int, Int>?>(null)

    /**
     * Phase 170: 지금 폼의 품목 + 대기열. 폼에서 고친 내용도 그대로 담는다. 한 번에 등록할 수 없으면 빈 목록
     * (대기열이 없거나, 폼에 묶음을 여러 줄 적어 한 품목으로 옮길 수 없을 때).
     */
    fun bulkImportItems(): List<ResolvedItemImport> {
        if (importQueue.isEmpty() || extraLots.isNotEmpty()) return emptyList()
        // Phase 133에서 보류한 지난 날짜는 되살려 담아, 이 품목이 `하나씩 확인`으로 남게 한다
        val suspicious = importPastExpiryDate.takeIf {
            AiImportPastExpiry.showNotice(it, expiryType, expiryDateEdited = editedExpiryDate != null)
        }
        val type = if (suspicious != null) importPastExpiryType ?: AiItemImport.EXPIRY_BEST_BEFORE else expiryType
        val current = ResolvedItemImport(
            name = name,
            categoryCode = category,
            locationId = locationId,
            quantity = quantity,
            unit = unit,
            expiryType = type,
            expiryDate = suspicious
                ?: if (type == AiItemImport.EXPIRY_NONE) null else ItemLots.isoDateOrNull(expiryDate),
            memo = memo.trim().ifBlank { null },
            attempt = currentAttempt,
        )
        return listOf(current) + importQueue
    }

    /**
     * Phase 170: 한 번에 등록이 끝난 뒤. [remaining]이 비면 전부 비우고(`true`), 아니면 남은 품목을 폼과 대기열에 다시 채운다.
     */
    fun finishBulkImport(remaining: List<ResolvedItemImport>, firstRemains: Boolean = false): Boolean {
        isSubmitting = false
        bulkProgress = null
        submitIdempotencyKey.clear()
        uploadedPhotoKeys = null
        if (remaining.isEmpty()) {
            reset()
            return true
        }
        if (firstRemains) {
            // Phase 175: 폼의 품목이 남았으면 폼(직접 붙인 사진 포함)은 그대로 두고 대기열만 바꾼다
            rememberAttempts(remaining)
        } else {
            importQueue = remaining
            advanceImportQueue()
        }
        if (currentAttempt != null) {
            // Phase 232: 이름 끝 글자에 맞는 조사
            val shownName = name.ifBlank { "이름 없음" }
            importNotice = "'$shownName'${ValidationErrorMessages.josaForName(shownName, "은", "는")} 이미 등록됐을 수 있어요. 냉장고 목록을 확인해 주세요."
        }
        return false
    }

    /** 대기열의 다음 품목을 폼에 채운다. 대기열이 비어 있으면 `false`. */
    fun advanceImportQueue(): Boolean {
        val next = importQueue.firstOrNull() ?: return false
        val rest = importQueue.drop(1)
        // Phase 131: `대기열 품목에도 같은 사진 쓰기`가 켜져 있으면 같은 AI 공유 사진을 다시 붙인다
        applyImport(
            next,
            AiQueuePhotoReuse.forQueuedItem(
                hasSharedPhotos = aiSharePhotos != null,
                reuseForQueue = reuseAiPhotoForQueue,
            ),
        )
        importQueue = rest
        importNotice = if (rest.isEmpty()) {
            "마지막 품목입니다. 확인 후 등록해 주세요."
        } else {
            "다음 품목을 채웠습니다. (남은 품목 ${rest.size}개)"
        }
        return true
    }

    /**
     * 등록 성공 후: 대기 중인 품목이 있으면 이어서 채우고, 없으면 전부 비운다.
     * Phase 131: 다음 품목을 채웠으면 `true`(그때는 `등록` 탭에 머문다).
     */
    fun onSubmitSucceeded(): Boolean {
        isSubmitting = false
        submitError = null
        submitIdempotencyKey.clear()
        uploadedPhotoKeys = null
        val continued = advanceImportQueue()
        if (!continued) {
            if (keepAdding) {
                // Phase 215: 장소·카테고리만 남기고 비운다(이름·수량·기한·사진·메모는 새로)
                val keptLocation = locationId
                val keptCategory = category
                val keptDefault = defaultLocationId
                reset()
                locationId = keptLocation
                category = keptCategory
                defaultLocationId = keptDefault
                keepAddingClearedCount += 1
            } else {
                reset()
            }
        }
        return continued
    }

    private fun applyImport(item: ResolvedItemImport, photoAction: AiQueuePhotoReuse.Action) {
        name = item.name
        currentAttempt = item.attempt
        // Phase 187: 앞 품목 등록에 쓴 사진 키를 다음 품목에 다시 보내지 않는다(같은 사진을 이어 써도 새로 올린다).
        // 앞 요청이 응답 없이 저장됐다면 그 키는 이미 그 품목의 것이라 계속 `409` 가 난다.
        uploadedPhotoKeys = null
        category = item.categoryCode
        locationId = item.locationId
        quantity = item.quantity ?: DEFAULT_QUANTITY
        unit = item.unit ?: DEFAULT_UNIT
        // AI 답변에 단위가 있으면 지정된 단위로 본다
        unitEdited = item.unit != null
        // Phase 133: 지난 날짜(제조일자일 수 있음)는 채우지 않고 보류해 안내한다
        val expiry = AiImportPastExpiry.apply(item, today())
        expiryType = expiry.expiryType
        editedExpiryDate = expiry.expiryDate
        importPastExpiryDate = expiry.suspiciousDate
        importPastExpiryType = expiry.suspiciousType
        memo = item.memo.orEmpty()
        when (photoAction) {
            AiQueuePhotoReuse.Action.KEEP -> Unit
            AiQueuePhotoReuse.Action.ATTACH_SHARED -> {
                photoPicks.invalidate()
                aiSharePickGeneration = null
                photos = aiSharePhotos
                photoFromAiShare = aiSharePhotos != null
            }
            AiQueuePhotoReuse.Action.CLEAR -> {
                photos = null
                photoPicks.invalidate()
                photoFromAiShare = false
                aiSharePickGeneration = null
            }
        }
        extraLots = emptyList()
        submitError = null
        importedSnapshot = currentFormSnapshot()
    }

    /**
     * Phase 144: `자주 등록한 품목` 칩 — 이름·카테고리·장소(아직 있으면)·단위·수량을 지난번 값으로 채운다.
     * 유통기한·사진·메모는 건드리지 않는다.
     */
    fun applyFrequentItem(item: FrequentItem, validLocationIds: Collection<Long>) {
        name = item.name
        currentAttempt = null
        category = item.category
        FrequentItemRanking.locationToApply(item, validLocationIds)?.let { locationId = it }
        unit = item.unit
        unitEdited = true
        quantity = item.quantity.takeIf { it > 0.0 } ?: DEFAULT_QUANTITY
        submitError = null
    }

    /** 입력만 비운다 (`초기화` 버튼). 넘겨받은 기본 보관 장소는 유지한다. */
    fun clearFields() {
        currentAttempt = null
        bulkProgress = null
        importText = ""
        importError = null
        importNotice = null
        awaitingAiAnswer = false
        importQueue = emptyList()
        importPastExpiryDate = null
        importPastExpiryType = null
        name = ""
        locationId = null
        category = null
        quantity = DEFAULT_QUANTITY
        unit = DEFAULT_UNIT
        unitEdited = false
        expiryType = DEFAULT_EXPIRY_TYPE
        editedExpiryDate = null
        memo = ""
        scanModeName = null
        photos = null
        photoPicks.invalidate()
        photoError = null
        extraLots = emptyList()
        isSubmitting = false
        submitError = null
        submitIdempotencyKey.clear()
        uploadedPhotoKeys = null
        importedSnapshot = null
        // Phase 131: 챗봇에 보낸 원본 사본과 기억한 사진도 비운다
        releaseAiShare()
    }

    /** 입력과 기본 보관 장소를 모두 비운다 (등록 성공·로그아웃·가구 전환). */
    fun reset() {
        clearFields()
        defaultLocationId = null
    }

    /**
     * Phase 94: 프로세스 종료 뒤 되살리기 위한 저장 형태. 사진 바이트·오류 문구는 넣지 않는다.
     * Phase 140: 제출 중 표시·중복 방지 키·AI 공유 사본 경로·사진 유무는 넣는다.
     */
    fun toSnapshot(): AddItemDraftSnapshot = AddItemDraftSnapshot(
        defaultLocationId = defaultLocationId,
        name = name,
        locationId = locationId,
        category = category,
        quantity = quantity,
        unit = unit,
        unitEdited = unitEdited,
        expiryType = expiryType,
        editedExpiryDate = editedExpiryDate,
        memo = memo,
        scanModeName = scanModeName,
        extraLots = extraLots.map { SavedLotRow(it.quantity, it.expiryDate) },
        importText = importText,
        importNotice = importNotice,
        awaitingAiAnswer = awaitingAiAnswer,
        importPastExpiryDate = importPastExpiryDate,
        importPastExpiryType = importPastExpiryType,
        // Phase 140: 등록 중이었는지·중복 방지 키·AI 공유 사본·사진이 있었는지
        submitInFlight = isSubmitting,
        submitIdempotencyKey = submitIdempotencyKey.snapshot(),
        aiShareFilePath = aiShareFilePath,
        hadPhoto = photos != null,
        importQueue = importQueue.map {
            SavedImport(
                name = it.name,
                categoryCode = it.categoryCode,
                locationId = it.locationId,
                quantity = it.quantity,
                unit = it.unit,
                expiryType = it.expiryType,
                expiryDate = it.expiryDate,
                memo = it.memo,
                attempt = it.attempt?.let(::SavedImportAttempt),
            )
        },
        currentAttempt = currentAttempt?.let(::SavedImportAttempt),
        importedBaseline = importedSnapshot?.let { b ->
            SavedImportBaseline(
                name = b.name,
                category = b.category,
                locationId = b.locationId,
                quantity = b.quantity,
                unit = b.unit,
                expiryType = b.expiryType,
                expiryDate = b.expiryDate,
                memo = b.memo,
                hasPhotos = b.hasPhotos,
                extraLots = b.extraLots.map { SavedLotRow(it.quantity, it.expiryDate) },
            )
        },
    )

    /**
     * Phase 94: [toSnapshot] 으로 저장한 값을 되살린다(사진은 없음).
     * Phase 140: 등록 중에 저장됐으면 직전 등록 확인 안내, 중복 방지 키(10분 안)는 되살려 같은 내용이면 같은 키,
     * AI 공유 사본은 파일이 남아 있을 때만 다시 맡아 나중에 지우고, 사진이 있었으면 빠졌다고 안내한다.
     */
    fun restoreFrom(snapshot: AddItemDraftSnapshot, fileExists: (String) -> Boolean = { false }) {
        defaultLocationId = snapshot.defaultLocationId
        name = snapshot.name
        locationId = snapshot.locationId
        category = snapshot.category
        quantity = snapshot.quantity
        unit = snapshot.unit
        unitEdited = snapshot.unitEdited
        expiryType = snapshot.expiryType
        editedExpiryDate = snapshot.editedExpiryDate
        memo = snapshot.memo
        scanModeName = snapshot.scanModeName
        photos = null
        photoPicks.invalidate()
        extraLots = snapshot.extraLots.map { LotDraftRow(it.quantity, it.expiryDate) }
        importText = snapshot.importText
        importError = null
        importNotice = snapshot.importNotice
        awaitingAiAnswer = snapshot.awaitingAiAnswer
        importPastExpiryDate = snapshot.importPastExpiryDate
        importPastExpiryType = snapshot.importPastExpiryType
        importQueue = snapshot.importQueue.map {
            ResolvedItemImport(
                name = it.name,
                categoryCode = it.categoryCode,
                locationId = it.locationId,
                quantity = it.quantity,
                unit = it.unit,
                expiryType = it.expiryType,
                expiryDate = it.expiryDate,
                memo = it.memo,
                attempt = it.attempt?.toAttempt(),
            )
        }
        currentAttempt = snapshot.currentAttempt?.toAttempt()
        isSubmitting = false
        submitError = if (snapshot.submitInFlight) RestoreNotices.SUBMIT_IN_FLIGHT else null
        submitIdempotencyKey.restore(snapshot.submitIdempotencyKey)
        uploadedPhotoKeys = null
        aiShareFilePath = AiShareFileRestore.adopt(snapshot.aiShareFilePath, fileExists)
        photoError = if (snapshot.hadPhoto && photos == null) RestoreNotices.PHOTO_DROPPED else null
        importedSnapshot = snapshot.importedBaseline?.let { b ->
            ImportedFormSnapshot(
                name = b.name,
                category = b.category,
                locationId = b.locationId,
                quantity = b.quantity,
                unit = b.unit,
                expiryType = b.expiryType,
                expiryDate = b.expiryDate,
                memo = b.memo,
                // 사진은 되살리지 않으므로 기준도 사진 없음으로 맞춘다(사진만 빠졌다고 고친 것으로 보지 않게)
                hasPhotos = false,
                extraLots = b.extraLots.map { LotDraftRow(it.quantity, it.expiryDate) },
            )
        }
    }

    private fun defaultExpiryDate(): String = today().plusDays(DEFAULT_EXPIRY_DAYS).toString()

    companion object {
        const val DEFAULT_QUANTITY = 1.0
        const val DEFAULT_UNIT = "개"
        const val DEFAULT_EXPIRY_TYPE = "USE_BY"
        const val DEFAULT_EXPIRY_DAYS = 7L
        const val FALLBACK_CATEGORY = "ETC"
    }
}

/** Phase 72: 기기 시간대와 관계없이 [clock] 시각의 한국 날짜. */
internal fun kstDate(clock: Clock): LocalDate = LocalDate.now(clock.withZone(CalculateDDayUseCase.KST_ZONE))
