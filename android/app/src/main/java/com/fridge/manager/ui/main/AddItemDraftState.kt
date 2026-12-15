package com.fridge.manager.ui.main

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.PhotoPickSequencer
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

    var name by mutableStateOf("")
    var locationId by mutableStateOf<Long?>(null)
    var category by mutableStateOf<String?>(null)
    var quantity by mutableStateOf(DEFAULT_QUANTITY)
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
    fun beginPhotoPick(): Int = photoPicks.begin()

    /** Phase 88: 압축 실패 때 진행 표시를 내린다. [generation] 이 최신이면 `true`(오류를 보여 줘도 됨). */
    fun finishPhotoPick(generation: Int): Boolean = photoPicks.finish(generation)

    /** Phase 88: 사진만 지운다. 압축 중이던 사진도 버린다. */
    fun removePhoto() {
        photos = null
        photoPicks.invalidate()
    }

    /** Phase 79: [generation] 이후 초안이 비워지지 않았을 때만 압축된 사진을 넣는다. 넣었으면 `true`. */
    fun acceptCompressedPhotos(generation: Int, compressed: CompressedItemPhotos): Boolean {
        if (!photoPicks.finish(generation)) return false
        photos = compressed
        return true
    }

    /**
     * Phase 36: `유통기한이 다른 묶음 추가`로 늘린 2번째 이후 수량·기한 행.
     * 첫 행은 [quantity]·[expiryDate] 이다. 행이 2개 이상이면 `lots` 로 전송한다.
     */
    var extraLots by mutableStateOf<List<LotDraftRow>>(emptyList())

    var isSubmitting by mutableStateOf(false)
    var submitError by mutableStateOf<String?>(null)

    // Phase 28: AI 챗봇 JSON 붙여넣기
    /** 붙여 넣은 AI 답변 원문. */
    var importText by mutableStateOf("")
    var importError by mutableStateOf<String?>(null)
    var importNotice by mutableStateOf<String?>(null)
    /** 현재 폼에 채워진 품목 다음에 등록할 품목들. */
    var importQueue by mutableStateOf<List<ResolvedItemImport>>(emptyList())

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
        applyImport(first)
        importQueue = items.drop(1)
        importText = ""
        importError = null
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

    /** 대기열의 다음 품목을 폼에 채운다. 대기열이 비어 있으면 `false`. */
    fun advanceImportQueue(): Boolean {
        val next = importQueue.firstOrNull() ?: return false
        val rest = importQueue.drop(1)
        applyImport(next)
        importQueue = rest
        importNotice = if (rest.isEmpty()) {
            "마지막 품목입니다. 확인 후 등록해 주세요."
        } else {
            "다음 품목을 채웠습니다. (남은 품목 ${rest.size}개)"
        }
        return true
    }

    /** 등록 성공 후: 대기 중인 품목이 있으면 이어서 채우고, 없으면 전부 비운다. */
    fun onSubmitSucceeded() {
        isSubmitting = false
        submitError = null
        if (!advanceImportQueue()) reset()
    }

    private fun applyImport(item: ResolvedItemImport) {
        name = item.name
        category = item.categoryCode
        locationId = item.locationId
        quantity = item.quantity ?: DEFAULT_QUANTITY
        unit = item.unit ?: DEFAULT_UNIT
        // AI 답변에 단위가 있으면 지정된 단위로 본다
        unitEdited = item.unit != null
        expiryType = item.expiryType
        editedExpiryDate = item.expiryDate
        memo = item.memo.orEmpty()
        photos = null
        photoPicks.invalidate()
        extraLots = emptyList()
        submitError = null
        importedSnapshot = currentFormSnapshot()
    }

    /** 입력만 비운다 (`초기화` 버튼). 넘겨받은 기본 보관 장소는 유지한다. */
    fun clearFields() {
        importText = ""
        importError = null
        importNotice = null
        importQueue = emptyList()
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
        importedSnapshot = null
    }

    /** 입력과 기본 보관 장소를 모두 비운다 (등록 성공·로그아웃·가구 전환). */
    fun reset() {
        clearFields()
        defaultLocationId = null
    }

    /**
     * Phase 94: 프로세스 종료 뒤 되살리기 위한 저장 형태. 사진 바이트·제출 중 표시·오류 문구는 넣지 않는다.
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
            )
        },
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

    /** Phase 94: [toSnapshot] 으로 저장한 값을 되살린다(사진은 없음). */
    fun restoreFrom(snapshot: AddItemDraftSnapshot) {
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
            )
        }
        isSubmitting = false
        submitError = null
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
