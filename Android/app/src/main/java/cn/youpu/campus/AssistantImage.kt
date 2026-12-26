package cn.youpu.campus

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import javax.net.ssl.HttpsURLConnection

@Composable
internal fun ReplyImage(url: String, caption: String) = key(url) {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val image = picture
    Surface(Modifier.fillMaxWidth(),shape = RoundedCornerShape(18.dp),color = colors.surface) {
        Column {
            if (image != null) Image(image,caption.ifBlank { "图片" },
                Modifier.fillMaxWidth().heightIn(max = 420.dp).aspectRatio(image.width.toFloat()/image.height)
                    .mintEnter(url).clickable(onClickLabel = "展开图片") { expanded = true })
            Column(Modifier.padding(horizontal = 14.dp,vertical = 6.dp)) {
                if (caption.isNotBlank()) Text(caption,fontSize = 14.sp,lineHeight = 21.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(remember(url) { URI(url).host },Modifier.weight(1f),style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                    if (image == null) TextButton({ confirm = true },Modifier.mintPress().widthIn(max = 126.dp),enabled = !loading) {
                        Text(when { loading -> "加载中…"; failed -> "加载失败，重试"; else -> "加载图片" })
                    } else TextButton({ expanded = true },Modifier.mintPress()) { Text("展开") }
                }
            }
        }
    }
    if (expanded && image != null) Dialog(onDismissRequest = { expanded = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
            Image(image,caption.ifBlank { "图片" },Modifier.fillMaxSize().mintEnter(url)
                .clickable(onClickLabel = "收起图片") { expanded = false })
            Box(Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                MintIcon(R.drawable.mint_x,"收起图片") { expanded = false }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },title = { Text("从外部网站加载图片？") },
        text = { Text("网站将收到访问请求和你的 IP 地址。请确认网址中没有私人资料。\n\n" + url,
            Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({
            confirm = false
            loading = true
            scope.launch {
                try {
                    picture = withContext(Dispatchers.IO) { readPicture(url) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                } finally {
                    loading = false
                }
            }
        }) { Text("加载一次") } },dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}

private fun readPicture(url: String): ImageBitmap {
    require(replyImageUrl(url))
    val address = URI(url)
    require(InetAddress.getAllByName(address.host).all {
        !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress &&
            !it.isSiteLocalAddress && !it.isMulticastAddress &&
            !(it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc)
    })
    val connection = address.toURL().openConnection() as HttpsURLConnection
    val limit = 4 * 1024 * 1024
    val data = try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 6000
        connection.readTimeout = 8000
        require(connection.responseCode == 200 && connection.contentLengthLong <= limit)
        connection.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                require(output.size() + count <= limit)
                output.write(buffer,0,count)
            }
            output.toByteArray()
        }
    } finally {
        connection.disconnect()
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data,0,data.size,options)
    require(options.outMimeType in listOf("image/png","image/jpeg","image/webp","image/gif"))
    require(options.outWidth in 1..8192 && options.outHeight in 1..8192)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth,options.outHeight)/options.inSampleSize > 1600) options.inSampleSize *= 2
    return requireNotNull(BitmapFactory.decodeByteArray(data,0,data.size,options)).asImageBitmap()
}
