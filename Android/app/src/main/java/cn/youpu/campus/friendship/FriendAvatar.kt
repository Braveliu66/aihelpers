package cn.youpu.campus

import android.content.ContentResolver
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private const val jpegPrefix = "data:image/jpeg;base64,"

internal fun friendPhotoPayload(avatar: String): String? =
    avatar.takeIf { it.length in (jpegPrefix.length + 1)..32768 && it.startsWith(jpegPrefix) }
        ?.removePrefix(jpegPrefix)

internal suspend fun ContentResolver.readAvatarThumbnail(uri: Uri): String = withContext(Dispatchers.IO) {
    val source = readScaledPhoto(uri)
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

@Composable
internal fun rememberAvatarImage(avatar: String) = remember(avatar) {
    friendPhotoPayload(avatar)?.let { runCatching { decodeSharePhoto(it, true).asImageBitmap() }.getOrNull() }
}

@Composable
internal fun FriendAvatar(avatar: String) {
    val photo = rememberAvatarImage(avatar)
    Box(Modifier.padding(end = 12.dp).size(54.dp).clip(CircleShape)
        .background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        if (photo != null) Image(photo, "自定义头像", Modifier.fillMaxSize())
        else Text(friendIcon(avatar), fontSize = 29.sp)
    }
}
