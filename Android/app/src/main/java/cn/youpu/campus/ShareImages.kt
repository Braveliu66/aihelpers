package cn.youpu.campus

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

internal fun ContentResolver.readScaledPhoto(uri: Uri): Bitmap {
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(this, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val size = info.size
            val scale = maxOf(size.width, size.height) / 1440f
            if (scale > 1) decoder.setTargetSize(maxOf(1, (size.width / scale).toInt()), maxOf(1, (size.height / scale).toInt()))
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
    openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) }
    options.inJustDecodeBounds = false
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1440) options.inSampleSize *= 2
    val original = requireNotNull(openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) })
    val orientation = runCatching {
        openInputStream(uri).use { ExifInterface(requireNotNull(it)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
    }.getOrDefault(1)
    val rotation = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }
    if (rotation == 0) return original
    return Bitmap.createBitmap(original, 0, 0, original.width, original.height, Matrix().apply {
        postRotate(rotation.toFloat())
    }, true).also { if (it !== original) original.recycle() }
}

// Encode pixels only. Never upload the original container, EXIF location, or picker URI.
internal suspend fun encodeSharePhoto(resolver: ContentResolver, uri: Uri) = withContext(Dispatchers.IO) {
    val bitmap = resolver.readScaledPhoto(uri)
    try {
        val bytes = ByteArrayOutputStream()
        for (quality in listOf(86, 72, 55, 38, 20)) {
            bytes.reset()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes))
            if (bytes.size() <= 512 * 1024) return@withContext Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        }
        error("image too large")
    } finally {
        bitmap.recycle()
    }
}

internal fun decodeSharePhoto(jpeg: String, thumb: Boolean): Bitmap {
    val bytes = Base64.decode(jpeg, Base64.DEFAULT)
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    opts.inJustDecodeBounds = false
    val edge = if (thumb) 640 else 1600
    while (maxOf(opts.outHeight, opts.outWidth) / opts.inSampleSize > edge) opts.inSampleSize *= 2
    return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts))
}

@Composable
internal fun SharePhoto(board: ShareBoard, id: String, modifier: Modifier, large: Boolean = false,
                        crop: Boolean = false) {
    var retry by remember(id) { mutableIntStateOf(0) }
    var failed by remember(id) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(null, id, retry, large) {
        value = null
        failed = false
        try {
            value = board.photo(id, !large)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val aspect = bitmap?.let { (it.width.toFloat() / it.height).coerceIn(.78f, 1.45f) } ?: 1f
    Box(modifier.then(if (large) Modifier else Modifier.aspectRatio(aspect))
        .background(if (large && !crop) Color.Transparent else MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(it.asImageBitmap(), "分享图片", Modifier.fillMaxSize(),
                contentScale = if (large && !crop) ContentScale.Fit else ContentScale.Crop)
        }
        if (failed) TextButton({ retry++ }, Modifier.heightIn(min = 42.dp)) { Text("重试") }
    }
}
