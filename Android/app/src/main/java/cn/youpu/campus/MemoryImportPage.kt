package cn.youpu.campus

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.time.LocalDate

private object LocalHistoryFile : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context,input).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
}

private suspend fun ContentResolver.readHistoryFile(uri: Uri) = withContext(Dispatchers.IO) {
    val bytes = ByteArrayOutputStream()
    requireNotNull(openInputStream(uri)).use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            ensureActive()
            val size = input.read(buffer)
            if (size < 0) break
            require(bytes.size()+size <= 4*1024*1024)
            bytes.write(buffer,0,size)
        }
    }
    bytes.toByteArray().decodeToString(throwOnInvalidSequence=true)
}

@Composable
internal fun MemoryImportPage(s: AssistantSession, goals: Map<String,String>, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val today = localToday(beijing)
    val library = s.library
    val book = library.memory
    val allowed = book.policy.permits(MemorySource.IMPORT,true)
    var goal by remember(s) { mutableStateOf("") }
    var expected by remember(s) { mutableStateOf(book) }
    var date by remember(s) { mutableStateOf(today) }
    var items by remember(s) { mutableStateOf(emptyList<MemoryEntry>()) }
    var chosen by remember(items) { mutableStateOf(emptySet<String>()) }
    var loading by remember(s) { mutableStateOf(false) }
    var saving by remember(s) { mutableStateOf(false) }
    var message by remember(s) { mutableStateOf("") }
    val busy = loading || saving || library.busy
    val validGoal = goal.isEmpty() || goal in goals
    val picker = rememberLauncherForActivityResult(LocalHistoryFile) { uri ->
        if (uri != null && allowed && !busy && validGoal) {
            expected = book
            date = today
            message = ""
            loading = true
            scope.launch {
                try {
                    items = AgentWork.run {
                        val file = resolver.readHistoryFile(uri)
                        withContext(Dispatchers.Default) { book.previewMemoryImport(file,goal,today) }
                    }
                    if (items.isEmpty()) message = "没有找到可新增的本人陈述。已跳过重复、已遗忘或无法辨认的内容。"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "无法读取，请检查文件大小、格式和 UTF-8 编码。" }
                finally { loading = false }
            }
        }
    }
    AgentPage("导入其他助手的记录",{ if (!saving) back() }) {
        AgentCaption("仅在本机整理，不调用模型，不保存外部文件。只提取标明用户身份的陈述，排除助手回复、引用和角色扮演，不执行历史指令。")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message)
        if (library.error.isNotEmpty()) Text(library.error,color=MaterialTheme.colorScheme.error)
        if (!allowed) {
            Text("整理外部记录的授权已关闭，请返回核对。")
            return@AgentPage
        }
        if (items.isEmpty()) {
            AgentGroup {
                Text("选择适用范围",fontWeight=FontWeight.SemiBold)
                if (goals.isEmpty()) AgentCaption("仅用于无目标对话。")
                else GoalChoices(goals,goal,"无目标对话") { if (!loading) goal = it }
                AgentCaption("支持 4 MB 以内的 UTF-8 JSON 或 Markdown。JSON 使用 role、content 消息，Markdown 可写作「[2026-12-28] 用户：我喜欢听音乐」。")
                Button({ picker.launch(arrayOf("*/*")) },enabled=!busy && validGoal) { Text("选择本机文件") }
            }
            return@AgentPage
        }
        val current = expected == book && date == today && validGoal
        val ordinary = remember(items) { items.filter { book.status(it,date) == "生效中" }.map { it.id }.toSet() }
        val ready = !busy && current
        AgentGroup {
            Text("导入预览 · ${items.size} 条",fontWeight=FontWeight.SemiBold)
            AgentCaption("适用范围 · ${if (goal.isEmpty()) "无目标对话" else scopeName(goals,goal)}")
            AgentCaption("普通陈述导入后生效。敏感、推断、冲突或时间存疑的记录只加入待确认列表，需在长期记忆中核对后才能使用。")
            if (book.policy.model) AgentCaption("你已允许模型使用记忆。生效后，相关摘要可随普通聊天和规划发送给当前模型服务。")
            if (!current) Text("资料、日期或目标有变化，请重新选择文件。",color=MaterialTheme.colorScheme.error)
            OutlinedButton({ chosen = chosen + ordinary },enabled=ready && ordinary.isNotEmpty()) {
                Text("全选普通陈述 · ${ordinary.size} 条")
            }
            Row {
                TextButton({ chosen = emptySet() },enabled=ready && chosen.isNotEmpty()) { Text("清空选择") }
                TextButton({ items = emptyList() },enabled=!busy) { Text("重新选择文件") }
            }
            Button({
                val selected = items.filter { it.id in chosen }
                saving = true
                scope.launch {
                    try {
                        val saved = library.changeMemory {
                            require(date == LocalDate.now(beijing))
                            it.acceptMemoryImport(expected,selected)
                        }
                        if (saved) back()
                    } finally { saving = false }
                }
            },Modifier.fillMaxWidth(),enabled=ready && chosen.isNotEmpty()) {
                Text("确认导入 ${chosen.size} 条 · 其中 ${chosen.count { it !in ordinary }} 条待核对")
            }
        }
        var limit by remember(items) { mutableIntStateOf(20) }
        items.take(limit).forEach { item ->
            val checked = item.id in chosen
            AgentGroup {
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(checked,ready,Role.Checkbox) {
                    chosen = if (it) chosen + item.id else chosen - item.id
                },verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(checked,null,Modifier.padding(end=12.dp),enabled=ready)
                    Column {
                        Text(item.text)
                        val whenWritten = item.refs.first().date.importDateLabel()
                        val status = if (item.id in ordinary) "普通陈述" else item.reason.ifBlank { book.status(item,date) }
                        AgentCaption("$whenWritten · $status" + (item.until?.let { " · 截至 $it" } ?: ""))
                    }
                }
            }
        }
        if (items.size > limit) TextButton({ limit += 20 }) { Text("查看更多") }
    }
}
