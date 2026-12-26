package cn.youpu.campus

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun LibrarySync(ui: LibraryUi, canSync: Boolean, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current
    val status = ui.status
    var code by remember { mutableStateOf("") }
    var expires by remember { mutableLongStateOf(0L) }
    fun configure(enabled: Boolean, originals: Boolean) {
        ui.run(change = true) {
            ui.store.configure(enabled, originals)
            ui.syncError = ""
            code = ""
        }
    }
    MarketTop("同步与电脑配对", back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!canSync) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(Art.ic_database)
                Text("仅保存在这台设备", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Text("登录后可在自己的知识库中开启同步。访客资料不会自动上传。", color = colors.onSurfaceVariant)
            return@Column
        }
        Surface(shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Art.ic_cloud)
                    Spacer(Modifier.width(9.dp))
                    Text("目录、链接与笔记", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Switch(status.enabled, { enabled ->
                        ui.ask(if (enabled) "将本账号已有及新增的笔记、网址、标签、备注、文件属性和删除记录同步到自有服务器。继续开启？"
                            else "停止本机后续同步和原件上传？已有云端副本保留，其他设备的设置不变。") {
                            configure(enabled, false)
                        }
                    }, enabled = !ui.busy)
                }
                Text("开启后，每次进入知识库都会自动同步。搜索索引只留在本机。",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider(Modifier.padding(top = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Art.ic_database)
                    Spacer(Modifier.width(9.dp))
                    Text("上传文件原件", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    Switch(status.originals, { enabled ->
                        if (enabled) ui.ask("将本账号已有和今后导入的原件上传到自有服务器，已配对的电脑可按需下载。确认开启？") {
                            configure(true, true)
                        } else configure(true, false)
                    }, enabled = status.enabled && !ui.busy)
                }
                Text("每个账号 256 MiB，含回收站里的原件。关闭上传后，已有云端副本仍会保留。",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                if (status.limitBytes > 0) {
                    LinearProgressIndicator({ (status.usedBytes.toFloat() / status.limitBytes).coerceIn(0f, 1f) },
                        Modifier.fillMaxWidth())
                    Text("云端已用 ${libraryBytes(status.usedBytes)} / ${libraryBytes(status.limitBytes)}",
                        color = colors.primary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
                if (status.enabled) {
                    if (ui.syncError.isNotEmpty()) Text(ui.syncError, color = colors.error)
                    val latest = if (status.lastSync > 0) DateTimeFormatter.ofPattern("MM-dd HH:mm")
                        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(status.lastSync)) else "尚未完成"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("上次同步 $latest\n待同步 ${status.pending} 项 · 待确认 ${status.conflicts} 项",
                            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Button({ ui.scope.launch { ui.sync() } }, shape = RoundedCornerShape(12.dp),
                            enabled = !ui.busy && !ui.syncing) {
                            Text(if (ui.syncing) "同步中" else "立即同步")
                        }
                    }
                }
            }
        }
        Text("连接电脑", Modifier.padding(top = 6.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text("在自己的电脑上打开服务器的 /library 页面，输入配对码。配对后，电脑可在 12 小时内读写本账号的知识库。请勿分享配对码。",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (code.isNotEmpty()) {
            LaunchedEffect(code) {
                delay((expires - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                code = ""
            }
            Surface(shape = RoundedCornerShape(16.dp), color = colors.primaryContainer) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(code.chunked(4).joinToString(" "), color = colors.primary, fontFamily = FontFamily.Monospace,
                        fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("5 分钟内有效，只能使用一次", color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Button({
            ui.run {
                val start = SystemClock.elapsedRealtime()
                code = ui.store.pair()
                expires = start + 300_000
            }
        }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
            enabled = status.enabled && !ui.busy && code.isEmpty()) {
            Text(if (status.enabled) "生成配对码" else "先开启目录同步")
        }
        OutlinedButton({
            ui.ask("撤销全部电脑授权和未用配对码？电脑上已保存的副本仍会保留。") {
                ui.run {
                    ui.store.revoke()
                    code = ""
                    android.widget.Toast.makeText(context, "已撤销全部电脑授权", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
            enabled = !ui.busy) { Text("撤销全部电脑授权", color = colors.error) }
    }
}
