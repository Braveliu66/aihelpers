package cn.youpu.campus

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun JSONObject.taskDetails(): String = when {
    optBoolean("purged") -> "已永久删除"
    optLong("removed") > 0 -> "已移入回收站 · " + optString("title")
    else -> listOfNotNull(optString("title"), optString("date"),optString("deadline").replace('T',' '),
        if (optBoolean("done")) "已完成" else null,
        if (optBoolean("paused")) "已暂停" else null,
        if (optBoolean("abandoned")) "已放弃" else null,
        optString("notes").take(140)).filter { it.isNotBlank() }.joinToString(" · ")
}

@Composable
internal fun TaskSyncScreen(session: JournalSession, close: () -> Unit) {
    val sync = session.taskSync
    val state = sync.status
    val scope = rememberCoroutineScope()
    var confirm by remember(session) { mutableStateOf("") }
    BackHandler { close() }
    LaunchedEffect(session) { sync.refresh() }
    DisposableEffect(session) { onDispose { sync.dismissPreview() } }
    Surface(Modifier.fillMaxSize(),color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            MintTopBar("待办同步",close)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!sync.available) {
                    Text("仅保存在本机。登录后可按账号合并手机和电脑的待办。")
                    return@Column
                }
                Text(if (state.enabled) "与同一账号的设备同步" else "仅保存在本机",
                    style = MaterialTheme.typography.titleMedium)
                Text("同步和附件原件分别授权。关闭后保留本机资料和已上传的副本，已发出的请求可能生效。")
                if (!state.enabled) {
                    Button({ scope.launch { sync.showPreview() } }, enabled = !sync.busy) { Text("预览合并内容") }
                } else {
                    val last = if (state.last == 0L) "等待首次同步" else Instant.ofEpochMilli(state.last)
                        .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))
                    Text("上次同步　$last\n待同步 ${state.pending} 项　冲突 ${state.conflicts.size} 项")
                    TextButton({ confirm = "关闭同步" }) { Text("关闭本机待办同步") }
                    HorizontalDivider()
                    Text("附件原件", fontWeight = FontWeight.SemiBold)
                    Text("每份最多 32 MiB，每账号 256 MiB。回收站占用容量，同一文件只计算一次。原件按需下载。")
                    OutlinedButton({
                        if (state.files) session.syncSettings(true,false) else confirm = "开启原件同步"
                    }) { Text(if (state.files) "停止原件同步" else "开启原件同步") }
                }
                if (sync.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (sync.problem.isNotEmpty()) Text(sync.problem,color = MaterialTheme.colorScheme.error)
                if (state.files && sync.fileProblem.isNotEmpty()) Text(sync.fileProblem,color = MaterialTheme.colorScheme.error)
                if (state.revoking) Text("设置尚未送达服务器，重新联网后自动重试。")
                if (state.enabled || state.revoking) Button(sync::refresh,enabled = !sync.busy) {
                    Text(if (sync.problem.isEmpty() && sync.fileProblem.isEmpty()) "立即同步" else "重试")
                }
                if (state.enabled) state.conflicts.forEach { conflict ->
                    HorizontalDivider()
                    Text("需要选择版本", fontWeight = FontWeight.SemiBold)
                    Text("本机　" + conflict.local.taskDetails())
                    Text("云端　" + conflict.remote.taskDetails())
                    val differences = (conflict.local.keys().asSequence() + conflict.remote.keys().asSequence())
                        .distinct().filter { !taskSame(conflict.local.opt(it), conflict.remote.opt(it)) }.toList()
                    var expanded by remember(conflict) { mutableStateOf(false) }
                    TextButton({ expanded = !expanded }) { Text(if (expanded) "收起差异" else "对比全部差异") }
                    if (expanded) differences.forEach { name ->
                        Text("$name　${conflict.local.opt(name) ?: "未设置"} → ${conflict.remote.opt(name) ?: "未设置"}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Row {
                        TextButton({ scope.launch { sync.resolve(conflict,false) } }, enabled = !sync.busy) {
                            Text(if (conflict.remote.optBoolean("purged")) "另存本机副本" else "采用本机")
                        }
                        TextButton({ scope.launch { sync.resolve(conflict,true) } }, enabled = !sync.busy) { Text("采用云端") }
                    }
                }
            }
        }
    }
    val merging = sync.preview.isNotEmpty()
    if (merging || confirm.isNotEmpty()) {
        val enableFiles = confirm == "开启原件同步"
        fun dismiss() { confirm = ""; sync.dismissPreview() }
        AlertDialog(onDismissRequest = ::dismiss,
            title = { Text(if (merging) "确认合并待办" else confirm) },
            text = { Text(when {
                merging -> sync.preview
                enableFiles -> "允许上传本机现有及新增的待办原件，并按需下载云端文件。服务器处理时可读取。"
                else -> "停止本机后续传输，已同步的资料继续保留。"
            }) },
            confirmButton = { TextButton({
                session.syncSettings(merging || enableFiles,enableFiles)
                dismiss()
            }) { Text(if (merging) "确认合并" else "确认") } },
            dismissButton = { TextButton(::dismiss) { Text("取消") } })
    }
}

@Composable
internal fun TaskFileButton(session: JournalSession, file: JSONObject) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(file) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val bytes = session.taskSync.file(file)
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
                }
                Toast.makeText(context,"已保存附件",Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = when ((e as? ApiError)?.status) {
                    403 -> "请先在待办同步中授权原件同步。"
                    404 -> "原件还在另一台设备上，待其上传后重试。"
                    else -> "未能保存附件，请检查网络、授权和剩余空间。"
                }
                Toast.makeText(context,message,Toast.LENGTH_LONG).show()
            } finally { busy = false }
        }
    }
    TextButton({ picker.launch(file.getString("name")) },enabled = !busy) {
        Text(if (busy) "正在保存…" else "另存为")
    }
}
