package cn.youpu.campus

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun CacheSettings(app: Application) {
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf<ContentSize?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var modules by remember { mutableStateOf(emptyMap<String, Long>()) }
    suspend fun refresh() {
        size = ContentCache.size(app)
        modules = ContentCache.modules(app)
    }
    fun clear(module: String? = null) {
        clearing = true
        scope.launch {
            try {
                ContentCache.clear(app, module = module)
                refresh()
            } finally { clearing = false }
        }
    }
    LaunchedEffect(app) { refresh() }
    fun amount(bytes: Long) = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1048576 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.2f MB", bytes / 1048576.0)
    }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("浏览缓存", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        size?.let { Text(amount(it.total) + " / $CACHE_MB MB", color = colors.primary) }
    }
    size?.let {
        LinearProgressIndicator(progress = { (it.total / CACHE_BYTES.toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
        AgentCaption("图片 " + amount(it.images) + "　内容 " + amount(it.pages))
    } ?: AgentCaption("正在计算占用…")
    Spacer(Modifier.height(8.dp))
    AgentCaption("自动清理最久未使用的缓存。清除后再次浏览需下载，不影响聊天、草稿和个人资料。")
    val labels = mapOf("market" to "集市", "shares" to "好物与美食", "experiences" to "经验与求助",
        "campus" to "校园资讯与校招", "ai-daily" to "AI 日报")
    for ((module, bytes) in modules.entries.sortedByDescending { it.value }) {
        val label = labels[module] ?: continue
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("$label  ${amount(bytes)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(enabled = !clearing, onClick = { clear(module) }) { Text("清除") }
        }
    }
    AgentCaption("帖子和图片最多保留 7 天。交友卡和会话目录仅在内存中复用。")
    TextButton(modifier = Modifier.mintPress(), enabled = !clearing, onClick = { clear() }) {
        Text(if (clearing) "正在清除…" else "清除浏览缓存")
    }
}
