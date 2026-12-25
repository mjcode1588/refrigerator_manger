package com.fridge.manager.ui.main

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Phase 131: `등록하기`(또는 `기존 품목에 묶음 추가`)에 성공한 뒤 `냉장고` 탭으로 옮길지.
 *
 * AI 가져오기 대기열에 다음 품목이 남아 있었으면(방금 폼에 채워짐) 이어서 등록해야 하므로 `등록` 탭에 머문다.
 * 마지막 품목을 등록하면 옮긴다. 뷰모델은 옮길 때 요청 번호를 올리고([nextRequest]) 화면이 처리한 뒤 비운다.
 */
object AfterRegisterNavigation {
    /** [queueRemaining]: 등록에 성공하기 직전 대기열에 남아 있던 품목 수. */
    fun shouldGoToFridge(queueRemaining: Int): Boolean = queueRemaining <= 0

    /** Phase 215: `등록한 뒤 계속 입력`을 켰으면 대기열이 끝나도 `등록` 탭에 머문다. */
    fun shouldGoToFridge(queueRemaining: Int, keepAdding: Boolean): Boolean =
        !keepAdding && shouldGoToFridge(queueRemaining)

    const val KEEP_ADDING_LABEL = "등록한 뒤 계속 입력 (장소·카테고리 유지)"

    /** 옮겨야 하면 요청 번호를 하나 올린다(0 은 요청 없음). */
    fun nextRequest(current: Int, goToFridge: Boolean): Int =
        if (goToFridge) current.coerceAtLeast(0) + 1 else current

    /**
     * 등록 중 사용자가 다른 탭으로 갔으면 그 탭을 빼앗지 않는다. 지금 `등록` 탭일 때만 옮긴다.
     */
    fun appliesTo(onAddTab: Boolean): Boolean = onAddTab
}

/**
 * Phase 131: AI 공유로 찍은 사진을 가져온 품목·대기열 품목에 다시 쓸지.
 */
object AiQueuePhotoReuse {
    enum class Action {
        /** 지금 붙은 사진(또는 압축 중인 사진)을 그대로 둔다. */
        KEEP,

        /** 기억해 둔 AI 공유 사진을 다시 붙인다. */
        ATTACH_SHARED,

        /** 사진을 비운다(Phase 116 이전 규칙: 다른 품목에 엉뚱한 사진이 남지 않게). */
        CLEAR,
    }

    /**
     * 붙여 넣은 답으로 첫 품목을 채울 때. 사진이 AI 공유로 찍은 것이면(또는 아직 압축 중이면) 유지한다.
     */
    fun forFirstImport(photoFromAiShare: Boolean, hasPhotos: Boolean, aiSharePickPending: Boolean): Action =
        if ((photoFromAiShare && hasPhotos) || aiSharePickPending) Action.KEEP else Action.CLEAR

    /**
     * 대기열의 다음 품목을 채울 때. `대기열 품목에도 같은 사진 쓰기`가 켜져 있고 기억한 사진이 있으면 다시 붙인다.
     */
    fun forQueuedItem(hasSharedPhotos: Boolean, reuseForQueue: Boolean): Action =
        if (hasSharedPhotos && reuseForQueue) Action.ATTACH_SHARED else Action.CLEAR

    /** 대기열 화면에 `대기열 품목에도 같은 사진 쓰기`를 보일지. */
    fun showReuseToggle(queueSize: Int, hasSharedPhotos: Boolean): Boolean = queueSize > 0 && hasSharedPhotos
}

/**
 * Phase 131: 챗봇에 보낼 원본 사진 사본(`cache/ai_share`) 크기 규칙.
 *
 * 유통기한 글자를 읽기 좋도록 원본을 그대로 보내되, 4MB 를 넘거나 JPEG 가 아니면 긴 변 2560px JPEG(품질 90)로 다시 만든다.
 */
object AiShareCopyScaling {
    const val MAX_BYTES: Long = 4L * 1024 * 1024
    const val MAX_LONG_SIDE = 2560
    const val JPEG_QUALITY = 90

    /** 원본 그대로 복사하면 되는지(`false` 면 다시 인코딩). 크기를 모르면([byteSize] < 0) 다시 인코딩한다. */
    fun canCopyAsIs(byteSize: Long, isJpeg: Boolean): Boolean = isJpeg && byteSize in 0..MAX_BYTES

    fun isJpegMime(mime: String?): Boolean =
        mime != null && (mime.equals("image/jpeg", ignoreCase = true) || mime.equals("image/jpg", ignoreCase = true))

    /** 긴 변이 [MAX_LONG_SIDE] 이하가 되도록 줄인 크기. 이미 작으면 그대로. */
    fun targetSize(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1 to 1
        val longest = max(width, height)
        if (longest <= MAX_LONG_SIDE) return width to height
        val scale = MAX_LONG_SIDE.toDouble() / longest
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }
}

/**
 * Phase 131: AI 공유 흐름 문구와 공유 Intent.
 */
object AiShareFlow {
    const val MIME_JPEG = "image/jpeg"
    const val CHOOSER_TITLE = "사진을 보낼 AI 챗봇 앱"
    const val HINT = "챗봇 앱에서 보낸 뒤 답을 복사해 아래에 붙여 넣으세요. 프롬프트는 클립보드에도 복사했어요."
    const val NO_APP = "사진을 받을 수 있는 앱이 없어요. '프롬프트 복사'로 챗봇 앱에 직접 보내 주세요."
    const val PREPARE_FAILED = "챗봇에 보낼 사진을 준비하지 못했어요. 다시 찍거나 '프롬프트 복사'를 써 주세요."

    /** 챗봇 앱에 사진([imageUri], FileProvider 주소)과 프롬프트를 함께 보내는 공유 Intent(선택 창으로 감쌈). */
    fun buildShareIntent(imageUri: Uri, prompt: String): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = MIME_JPEG
            putExtra(Intent.EXTRA_STREAM, imageUri)
            putExtra(Intent.EXTRA_TEXT, prompt)
            // 선택 창을 거쳐도 받는 앱이 읽을 수 있게 ClipData 에도 넣는다
            clipData = ClipData.newRawUri(null, imageUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, CHOOSER_TITLE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

/**
 * Phase 131: 냉장고 화면 장소 탭 줄(장소 … `임박` … `전체`)에서 맨 뒤 `전체`가 선택돼 있는데 안 보이면 그쪽으로 스크롤할지.
 */
object ZoneTabScroll {
    fun shouldRevealAll(allSelected: Boolean, totalItems: Int, lastFullyVisibleIndex: Int): Boolean =
        allSelected && totalItems > 0 && lastFullyVisibleIndex < totalItems - 1
}

/** Phase 131: 등록 화면의 AI 공유 요청 하나(사본 파일 경로와 번호). 화면이 공유 시트를 띄우면 비운다. */
data class AiShareRequest(val id: Int, val filePath: String)
