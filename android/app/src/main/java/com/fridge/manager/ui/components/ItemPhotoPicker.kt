package com.fridge.manager.ui.components

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.fridge.manager.core.media.CameraTempFiles
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.PhotoPickSequencer
import com.fridge.manager.core.media.ImageCompressor
import com.fridge.manager.ui.main.PhotoErrorText
import com.fridge.manager.ui.main.PhotoPickRun
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Phase 32: 카메라 촬영 / 앨범 선택 → 2단계 WebP 압축을 한 번에 처리하는 사진 선택기.
 *
 * 압축이 끝나면 [onPicked] 로 결과를 넘긴다. 진행 중 여부와 오류 문구는 [isCompressing] / [error] 로 노출한다.
 */
@Stable
class ItemPhotoPicker internal constructor(
    private val launchCameraAction: () -> Unit,
    private val launchGalleryAction: () -> Unit,
) {
    /** Phase 88: 고를 때마다 번호를 매겨 오래된 압축 결과를 버린다. */
    internal val picks = PhotoPickSequencer()

    /** 최신 선택이 압축 중인지 (지우면 바로 `false`). */
    val isCompressing: Boolean
        get() = picks.isBusy
    var error by mutableStateOf<String?>(null)
        internal set

    fun launchCamera() = launchCameraAction()
    fun launchGallery() = launchGalleryAction()
    fun clearError() {
        error = null
    }

    /** Phase 88: 사진을 지울 때 부른다. 압축 중이던 사진이 끝나도 되살아나지 않는다. */
    fun discardPending() {
        picks.invalidate()
        error = null
    }
}

@Composable
fun rememberItemPhotoPicker(onPicked: (CompressedItemPhotos) -> Unit): ItemPhotoPicker {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingCameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pendingCameraFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    // launcher 콜백이 최신 picker / onPicked 를 보도록 holder 를 둔다
    val holder = remember { arrayOfNulls<ItemPhotoPicker>(1) }
    var latestOnPicked by remember { mutableStateOf(onPicked) }
    latestOnPicked = onPicked

    fun handle(uri: Uri, tempFilePath: String?) {
        val picker = holder[0]
        if (picker == null) {
            if (!tempFilePath.isNullOrBlank()) runCatching { File(tempFilePath).delete() }
            return
        }
        val token = picker.picks.begin()
        picker.error = null
        // Phase 108: 바로 시작해(UNDISPATCHED) 시트가 닫히거나 회전해 범위가 취소돼도 마무리(finally)가 돈다.
        // 어느 길이든 진행 표시를 내리고 임시 파일을 지우며, 오류 문구는 앱 문구만 원문([PhotoErrorText]).
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            PhotoPickRun.run(
                compress = { withContext(Dispatchers.IO) { ImageCompressor.compressFromUri(context, uri) } },
                deleteTemp = { if (!tempFilePath.isNullOrBlank()) File(tempFilePath).delete() },
                // Phase 88: 그사이 다시 골랐거나 지웠으면 이 결과는 버린다
                accept = { photos -> if (picker.picks.finish(token)) latestOnPicked(photos) },
                release = { picker.picks.finish(token) },
                onError = { message -> picker.error = message },
            )
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) handle(uri, null)
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = pendingCameraUri
        val tempPath = pendingCameraFilePath
        pendingCameraUri = null
        pendingCameraFilePath = null
        if (success && uri != null) {
            handle(uri, tempPath)
        } else if (!tempPath.isNullOrBlank()) {
            runCatching { File(tempPath).delete() }
        }
    }

    val picker = remember {
        ItemPhotoPicker(
            launchCameraAction = {
                runCatching { createCameraTarget(context) }
                    .onSuccess { (uri, path) ->
                        pendingCameraUri = uri
                        pendingCameraFilePath = path
                        // Phase 88: 카메라 앱이 없거나 막혀 있으면 종료하지 않고 안내, 임시 파일 삭제
                        CameraTempFiles.launchSafely(
                            CameraTempFiles.CAMERA_UNAVAILABLE,
                            onFailure = { message ->
                                pendingCameraUri = null
                                pendingCameraFilePath = null
                                runCatching { File(path).delete() }
                                holder[0]?.error = message
                            },
                        ) { cameraLauncher.launch(uri) }
                    }
                    .onFailure { holder[0]?.error = PhotoErrorText.of(it, PhotoErrorText.CAMERA_DEFAULT) }
            },
            launchGalleryAction = {
                CameraTempFiles.launchSafely(
                    CameraTempFiles.GALLERY_UNAVAILABLE,
                    onFailure = { holder[0]?.error = it },
                ) { galleryLauncher.launch("image/*") }
            },
        )
    }
    holder[0] = picker
    return picker
}

internal fun createCameraTarget(context: Context): Pair<Uri, String> {
    val photoDir = CameraTempFiles.dir(context.cacheDir).apply { mkdirs() }
    val photoFile = File.createTempFile("item_", ".jpg", photoDir)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
    return uri to photoFile.absolutePath
}
