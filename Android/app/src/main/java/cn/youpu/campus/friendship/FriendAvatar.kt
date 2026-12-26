package cn.youpu.campus

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private const val jpegPrefix = "data:image/jpeg;base64,"

internal fun friendPhotoPayload(avatar: String): String? =
    avatar.takeIf { it.length in (jpegPrefix.length + 1)..32768 && it.startsWith(jpegPrefix) }
        ?.removePrefix(jpegPrefix)

@Composable
internal fun FriendPhotoPicker(vm: FriendshipViewModel, avatar: String, change: (String) -> Unit) {
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) vm.execute {
            try {
                val photo = withContext(Dispatchers.IO) {
                    val source = vm.app.contentResolver.readScaledPhoto(uri)
                    try {
                        val thumb = ThumbnailUtils.extractThumbnail(source, 128, 128)
                        try {
                            val out = ByteArrayOutputStream()
                            check(thumb.compress(Bitmap.CompressFormat.JPEG, 85, out))
                            val data = jpegPrefix + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                            check(data.length <= 32768)
                            data
                        } finally {
                            if (thumb !== source) thumb.recycle()
                        }
                    } finally {
                        source.recycle()
                    }
                }
                change(photo)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                vm.error = "无法读取这张照片，请换一张试试。"
            }
        }
    }
    OutlinedButton({ picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
        Modifier.fillMaxWidth().mintPress(), enabled = !vm.busy) {
        Text(if (avatar.startsWith(jpegPrefix)) "更换相册头像" else "从相册选择头像")
    }
    FriendHint("照片将居中裁剪。保存时只上传头像缩略图，审核通过后对方才能看到。选回内置头像并保存即可移除照片。")
}

@Composable
internal fun FriendAvatar(avatar: String) {
    val photo = remember(avatar) {
        friendPhotoPayload(avatar)?.let { runCatching { decodeSharePhoto(it, true).asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.padding(end = 12.dp).size(54.dp).clip(CircleShape)
        .background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        if (photo != null) Image(photo, "自定义头像", Modifier.fillMaxSize())
        else Text(friendIcon(avatar), fontSize = 29.sp)
    }
}
