package cn.youpu.campus

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.*
import java.time.LocalDate

private suspend fun JournalSession.choices(context: Context, kind: ExportKind): List<ExportItem> =
    withContext(Dispatchers.IO) {
        check(canExport)
        when (kind) {
            ExportKind.REVIEW -> read { exportReviews() }
            ExportKind.TASK -> read {
                val docs = taskDocs().associateBy { it.getString("id") }
                val progress = studyProgress(docs.values.toList())
                exportTasks().map { task ->
                    val doc = docs.getValue(task.id)
                    val details = listOfNotNull(taskExportDetails(doc),progress[task.id]?.label()?.let { "学习进度　$it" })
                        .filter(String::isNotBlank).joinToString("\n")
                    ExportItem.Task(task,details,doc.rows("attachments").map {
                        OriginalFile(it.getString("name"),it.getString("hash"))
                    })
                }
            }
            ExportKind.WORK -> read {
                AgentTaskStore(this).list().map { work ->
                    ExportItem.Note(kind,work.id,work.kind.title,
                        listOf(work.keyword,work.status.text,"有效期至 " + work.until.atZone(beijing).toLocalDate())
                            .filter(String::isNotBlank).joinToString("\n"))
                }
            }
            ExportKind.GROWTH -> read { growthRecords().map(ExportItem::Growth) }
            ExportKind.LIBRARY -> PersonalLibrary(context,owner,false).search("","all",Int.MAX_VALUE).map(ExportItem::Document)
            ExportKind.SKILL -> EncryptedFile(context,"agent-library-$owner").load()?.let(::decodeLibrary)
                .orEmpty().filterNot { it.memory }.map { ExportItem.Note(kind,it.id,it.current.title,it.current.body) }
            ExportKind.LONG_MEMORY -> EncryptedFile(context,"agent-library-$owner").load()?.optJSONObject("memoryBook")
                ?.let(::decodeMemory)?.entries.orEmpty().map { ExportItem.Note(kind,it.id,it.kind.label,it.text) }
            ExportKind.FOCUS -> focus.history(owner).map {
                val date = java.time.Instant.ofEpochMilli(it.end).atZone(beijing).toLocalDateTime().toString()
                ExportItem.Note(kind,it.id.toString(),date,"专注 " + it.ms / 1000 + " 秒 · " + if (it.complete) "完成" else "中断")
            }
            ExportKind.USAGE -> usageReport(ledger.snapshot(),null).daily.map { (day,u) ->
                ExportItem.Note(kind,day.toString(),day.toString(),
                    "调用 " + u.calls + " 次 · Token " + u.tokens + " · 预估 ¥" + amountText(u.cost) +
                        " · 费用未知 " + u.unknownCost + " 次 · 预留 ¥" + amountText(u.held))
            }
            ExportKind.GOAL -> read { agentGoals().map(ExportItem::Goal) }
            ExportKind.MEMORY -> EncryptedFile(context,"agent-library-$owner").load()?.let(::decodeLibrary)
                .orEmpty().filter { it.memory }.map(ExportItem::Memory)
            ExportKind.CHAT -> EncryptedFile(context,"chats-$owner").load()?.let(::decodeChats)
                .orEmpty().filter { it.turns.isNotEmpty() }.map(ExportItem::Chat)
        }
    }

@Composable
internal fun PrivateExportScreen(session: JournalSession, close: () -> Unit) {
    val context = LocalContext.current
    var kind by remember { mutableStateOf(ExportKind.REVIEW) }
    var selected by remember { mutableStateOf(listOf<ExportItem>()) }
    var confirming by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    BackHandler { close() }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().mintEnter("export"),
        horizontalAlignment = Alignment.CenterHorizontally) {
        MintTopBar("个人资料明文导出",close)
        Column(Modifier.widthIn(max = 660.dp).fillMaxSize().padding(horizontal = 16.dp,vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val labels = ExportKind.entries.associate { type ->
                val n = selected.count { it.kind == type }
                type.name to (type.label + if (n > 0) " ($n)" else "")
            }
            val scope = rememberCoroutineScope()
            var loading by remember { mutableStateOf(false) }
            TextButton({
                loading = true
                scope.launch {
                    try {
                        val records = ExportKind.entries.flatMap { session.choices(context,it) }
                        selected = records
                        message = if (records.isEmpty()) "暂无可备份资料" else ""
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message = "部分资料无法读取，请逐类核对。" }
                    finally { loading = false }
                }
            },enabled = !loading) { Text(if (loading) "读取中…" else "全选所有分类 · 含本机原件") }
            LibraryTabs(labels,kind.name) { kind = ExportKind.valueOf(it) }
            key(kind) {
                var rows by remember { mutableStateOf<List<ExportItem>?>(null) }
                var failed by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    try { rows = session.choices(context,kind) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                }
                val list = rows
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        AgentCaption("逐条选择本机资料，切换分类会保留选择。复盘包含已保存的快照，对话包含全部问答。")
                    }
                    when {
                        failed -> item { Text("${kind.label}读取或解密失败，该分类未载入。请切换分类重试。") }
                        list == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        list.isEmpty() -> item {
                            Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Glyph(R.drawable.mint_folder_open,size = 34)
                                Spacer(Modifier.height(10.dp))
                                AgentCaption("暂无可导出的${kind.label}")
                            }
                        }
                        else -> items(list) { row ->
                            val checked = row in selected
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).mintPress().clip(RoundedCornerShape(16.dp))
                                .background(if (checked) colors.primaryContainer else colors.surface)
                                .toggleable(checked,role=Role.Checkbox) {
                                    selected = if (it) selected + row else selected - row
                                    message = ""
                                }.padding(14.dp), verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(checked,null)
                                Text(row.label,Modifier.padding(start=12.dp))
                            }
                        }
                    }
                }
            }
            if (message.isNotEmpty()) Text(message)
            Row(Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(24.dp)).padding(6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ selected = emptyList(); message = "" },Modifier.weight(1f),enabled = selected.isNotEmpty()) {
                    Text("清空选择")
                }
                Button({ confirming = true },Modifier.weight(1.5f).mintPress(),enabled = selected.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
                    Text("核对 ${selected.size} 条 · ZIP")
                }
            }
        }
    }
    if (confirming) ConfirmPrivateExport(session,selected) { result ->
        confirming = false
        message = result
    }
}

// 使用一次性系统锁屏验证和系统“另存为”。选择、验证结果和文件地址不进入可恢复状态。
@Composable
internal fun ConfirmPrivateExport(session: JournalSession, selected: List<ExportItem>, finish: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var verifying by remember { mutableStateOf(false) }
    var verifiedAt by remember { mutableStateOf<Long?>(null) }
    var saving by remember { mutableStateOf(false) }
    val busy = verifying || verifiedAt != null || saving
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val start = verifiedAt ?: return@rememberLauncherForActivityResult
        verifiedAt = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri?.scheme != "content") {
            finish("已取消，未写入资料。")
            return@rememberLauncherForActivityResult
        }
        saving = true
        scope.launch {
            var failure = "验证已过期或账号已切换，未写入资料。"
            try {
                fun valid() = scope.isActive && session.canExport && SystemClock.elapsedRealtime() - start in 0..120_000L
                check(valid())
                for ((kind, records) in selected.groupBy { it.kind }) {
                    failure = "${kind.label}已变化或无法解密，本次全部未写入。请重新选择。"
                    val current = session.choices(context,kind).associateBy { it.id }
                    check(records.all { current[it.id] == it })
                }
                failure = "所选资料未能完整保存，请删除可能残留的文件后重试。"
                val missing = withContext(Dispatchers.IO) {
                    check(valid())
                    session.writeArchive(context,selected,::valid) {
                        requireNotNull(context.contentResolver.openOutputStream(uri,"wt"))
                    }
                }
                finish("已保存未加密 ZIP，共 ${selected.size} 条资料。" +
                    if (missing == 0) "请妥善保管。" else "缺少 $missing 份原件，请查看包内说明。")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { finish(failure) }
        }
    }
    val unlock = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (!verifying) return@rememberLauncherForActivityResult
        verifying = false
        if (result.resultCode != Activity.RESULT_OK || !session.canExport) {
            finish("未通过锁屏验证，未导出。")
        } else {
            verifiedAt = SystemClock.elapsedRealtime()
            try {
                picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                    putExtra(Intent.EXTRA_TITLE,"问小懂个人资料-${LocalDate.now()}.zip")
                })
            } catch (_: Exception) { finish("无法打开系统文件选择器，未导出。") }
        }
    }
    fun cancel() { if (!busy) finish("已取消，未导出。") }
    AlertDialog(onDismissRequest=::cancel,properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        title={ Text("确认明文导出 · ${selected.size} 条") },
        text={
            LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                item { Text("导出的文件未加密，任何拿到文件的人都能阅读。请妥善保管。",color=MaterialTheme.colorScheme.error) }
                item { Text("验证后在系统文件选择器中确认本机保存位置。合并为一个 ZIP，含 Markdown 文字及本机原件，删除应用内原件不会删除副本。") }
                items(selected) { Text("${it.kind.label} · ${it.label}") }
            }
        },
        confirmButton={
            Button({
                try {
                    val lock = context.getSystemService(KeyguardManager::class.java)
                    @Suppress("DEPRECATION")
                    val intent = lock?.createConfirmDeviceCredentialIntent("验证身份","导出所选个人资料")
                    if (intent == null || !lock.isDeviceSecure) finish("请先设置安全锁屏，未导出。")
                    else {
                        verifying = true
                        unlock.launch(intent)
                    }
                } catch (_: Exception) { finish("无法启动锁屏验证，未导出。") }
            },enabled=!busy) { Text(if (saving) "保存中…" else "验证并选择位置") }
        },
        dismissButton={ TextButton(::cancel,enabled=!busy) { Text("取消") } })
}
