package cn.youpu.campus

import android.app.Application
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun CacheSettings(app: Application) {
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf<ContentSize?>(null) }
    var clearing by remember { mutableStateOf(false) }
    LaunchedEffect(app) { size = ContentCache.size(app) }
    fun amount(bytes: Long) = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1048576 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.2f MB", bytes / 1048576.0)
    }
    Text("浏览缓存", style = MaterialTheme.typography.titleMedium)
    size?.let {
        Text("图片  " + amount(it.images))
        Text("内容  " + amount(it.pages))
        Text("合计  " + amount(it.total) + " / 300 MB")
    } ?: Text("正在计算占用…")
    Text("自动清理最久未使用的缓存。清除后再次浏览需下载，不影响聊天、草稿和个人资料。")
    TextButton(enabled = !clearing && (size?.total ?: 0) > 0, onClick = {
        clearing = true
        scope.launch {
            try {
                ContentCache.clear(app)
                size = ContentCache.size(app)
            } finally { clearing = false }
        }
    }) { Text(if (clearing) "正在清除…" else "清除浏览缓存") }
}
