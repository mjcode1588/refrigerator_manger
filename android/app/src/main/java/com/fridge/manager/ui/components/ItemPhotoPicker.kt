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
import com.fridge.manager.core.media.CompressedItemPhotos
import com.fridge.manager.core.media.ImageCompressor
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
    var isCompressing by mutableStateOf(false)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set

    fun launchCamera() = launchCameraAction()
    fun launchGallery() = launchGalleryAction()
    fun clearError() {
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
        val picker = holder[0] ?: return
        scope.launch {
            picker.isCompressing = true
            picker.error = null
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(ImageCompressor.compressFromUri(context, uri))
                } catch (err: Throwable) {
                    Result.failure(err)
                } finally {
                    if (!tempFilePath.isNullOrBlank()) {
                        runCatching { File(tempFilePath).delete() }
                    }
                }
            }
            picker.isCompressing = false
            result.onSuccess { latestOnPicked(it) }
                .onFailure { picker.error = it.message ?: "이미지를 처리할 수 없습니다." }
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
                        cameraLauncher.launch(uri)
                    }
                    .onFailure { holder[0]?.error = it.message ?: "카메라를 실행할 수 없습니다." }
            },
            launchGalleryAction = { galleryLauncher.launch("image/*") },
        )
    }
    holder[0] = picker
    return picker
}

private fun createCameraTarget(context: Context): Pair<Uri, String> {
    val photoDir = File(context.cacheDir, "camera_photos").apply { mkdirs() }
    val photoFile = File.createTempFile("item_", ".jpg", photoDir)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
    return uri to photoFile.absolutePath
}
