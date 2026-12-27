package cn.youpu.campus

import android.app.DatePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.util.UUID

import android.app.TimePickerDialog
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val repeatNames = listOf("不重复", "每天", "工作日", "每周", "单周", "双周", "每月", "每年", "农历每年", "调休工作日", "自定义")

@Composable
private fun DateControl(label: String, value: String, day: LocalDate, optional: Boolean, timed: Boolean,
                        set: (String?) -> Unit) {
    val context = LocalContext.current
    val initial = runCatching { LocalDate.parse(value.take(10)) }.getOrDefault(day)
    val clock = runCatching { LocalTime.parse(value.substringAfter('T')) }.getOrDefault(LocalTime.of(18,0))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        TextButton({ taskPickDay(context, initial) { set(if (timed) it.atTime(clock).toString() else it.toString()) } }) {
            Text(if (value.isBlank()) "设置" else value.take(10))
        }
        if (timed && value.isNotBlank()) TextButton({
            TimePickerDialog(context, { _, h, m -> set(initial.atTime(h,m).toString()) }, clock.hour, clock.minute, true).show()
        }) { Text(clock.toString().take(5)) }
        if (optional && value.isNotBlank()) TextButton({ set(null) }) { Text("清除") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TaskDetailView(session: JournalSession, model: CampusModel?, original: JSONObject, all: List<JSONObject>,
                            close: () -> Unit, save: (List<JSONObject>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = MaterialTheme.colorScheme
    val initialDocs = remember { all }
    val isNew = initialDocs.none { it.itemId == original.itemId }
    val id = original.itemId
    var doc by remember { mutableStateOf(original.edited()) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val pendingFiles = remember { mutableSetOf<String>() }
    var preview by remember { mutableStateOf(false) }
    val folders = all.filter { it.isFolder && !it.inBin && it.itemId != id }
    val others = initialDocs.filter { !it.isFolder && !it.inBin && it.itemId != id }
    val initialAfter = remember { others.filter { id in it.strings("parents") }.map { it.itemId }.toSet() }
    var after by remember { mutableStateOf(initialAfter) }
    var relation by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    val files = doc.optJSONArray("attachments")?.objects().orEmpty()
    var goals by remember { mutableStateOf<List<AgentGoal>>(emptyList()) }
    LaunchedEffect(session) { session.attempt { goals = session.read { agentGoals() } } }
    fun put(key: String, value: Any?) { doc = doc.edited(key to value); error = "" }
    fun dismiss() {
        if (loading || session.writing) return
        if (pendingFiles.isNotEmpty()) session.write({ pendingFiles.forEach { discardAttachment(it) } })
        close()
    }
    fun commit() {
        val title = doc.itemTitle.trim()
        if (title.isEmpty()) { error = "请填写名称"; return }
        if (doc.has("deadline") && doc.optString("available") > doc.optString("deadline")) {
            error = "可做时间不能晚于截止时间"; return
        }
        if (doc.has("start") && doc.has("end") && doc.optString("end") <= doc.optString("start")) {
            error = "结束时间必须晚于开始时间"; return
        }
        if (doc.has("until") && doc.getString("until") < doc.optString("deadline").ifBlank { doc.optString("date") }.take(10)) {
            error = "重复结束日期不能早于首次安排"; return
        }
        if (initialDocs.any { old -> old.itemId == id && !taskSame(old, all.find { it.itemId == id }) }) {
            error = "事项已被修改，请重新打开确认"; return
        }
        val changes = mutableListOf(doc.edited("title" to title))
        for (child in others) {
            val key = child.itemId
            if ((key in after) == (key in initialAfter)) continue
            if (!taskSame(child, all.find { it.itemId == key })) { error = "后续事项已变化，请重新打开确认"; return }
            val parents = child.strings("parents")
            changes += child.edited("parents" to JSONArray(if (key in after) parents + id else parents - id))
        }
        val changed = changes.map { it.itemId }.toSet()
        if (taskCycle(all.filterNot { it.itemId in changed } + changes)) { error = "前后关系或文件夹不能成环"; return }
        save(changes)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            try {
                val file = session.read {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: "附件"
                    val bytes = checkNotNull(resolver.openInputStream(uri)).use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            require(out.size() + n <= 32 * 1024 * 1024)
                            out.write(buf,0,n)
                        }
                        out.toByteArray()
                    }
                    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                    saveAttachment(hash, bytes)
                    JSONObject().put("hash",hash).put("name",name).put("size",bytes.size)
                        .put("type",resolver.getType(uri) ?: "application/octet-stream")
                }
                val hash = file.getString("hash")
                pendingFiles.add(hash)
                if (files.none { it.optString("hash") == hash }) put("attachments",JSONArray(files + file))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: IllegalArgumentException) { error = "单个附件不能超过 32 MiB" }
            catch (_: Exception) { error = "读取失败，请检查文件权限和本机空间。" }
            finally { loading = false }
        }
    }
    @Composable fun field(key: String, label: String, multi: Boolean = false) {
        OutlinedTextField(doc.optString(key), { put(key, it) }, Modifier.fillMaxWidth(), label = { Text(label) },
            singleLine = !multi, minLines = if (multi) 3 else 1, maxLines = if (multi) 9 else 1)
    }
    ModalBottomSheet(onDismissRequest = ::dismiss, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (doc.isFolder) "文件夹" else if (isNew) "新建事项" else "事项详情",
                    Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 20.sp)
                TextButton(::dismiss) { Text("取消") }
                Button(::commit, enabled = !loading && !session.writing) { Text("保存") }
            }
            if (error.isNotBlank()) Text(error, color = c.error)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                field("title", if (doc.isFolder) "名称" else "事项")
                TaskMenu("文件夹 · " + (folders.find { it.itemId == doc.optString("folder") }?.itemTitle ?: "根目录"),
                    (listOf(null) + folders).map { f -> (f?.itemTitle ?: "根目录") to { put("folder", f?.itemId) } })
                if (doc.isFolder) {
                    field("icon", "图标或表情")
                    field("color", "颜色，如 #85CED1")
                    Row { listOf("#005E70", "#85CED1", "#9972C9", "#C85D6B", "#BA792A").forEach { hex ->
                        Box(Modifier.padding(6.dp).size(36.dp).background(Color(android.graphics.Color.parseColor(hex)), RoundedCornerShape(10.dp))
                            .clickable { put("color",hex) })
                    } }
                } else {
                    val day = LocalDate.parse(doc.getString("date"))
                    val priority = listOf("低", "中", "高")
                    if (!isNew && !original.inBin) TaskProgress(session,original)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(doc.optBoolean("star"), { put("star", !doc.optBoolean("star")) }, { Text("★ 标星") })
                        TaskMenu("优先级 · " + priority.getOrElse(doc.optInt("priority",1)) { "中" },
                            priority.mapIndexed { i, p -> p to { put("priority",i) } })
                        TextButton({ preview = !preview }) { Text(if (preview) "编辑描述" else "预览") }
                    }
                    if (preview) {
                        val lines = doc.optString("notes").lines()
                        val check = Regex("""^- \[([ xX])] (.*)$""")
                        val prose = lines.filterNot { check.matches(it) }.joinToString("\n")
                        if (prose.isNotBlank()) AssistantReply(prose)
                        lines.forEachIndexed { i, line ->
                            check.matchEntire(line)?.let { match ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(match.groupValues[1] != " ", { yes ->
                                        val new = lines.toMutableList()
                                        new[i] = (if (yes) "- [x] " else "- [ ] ") + match.groupValues[2]
                                        put("notes", new.joinToString("\n"))
                                    })
                                    Text(match.groupValues[2])
                                }
                            }
                        }
                    } else field("notes","Markdown 描述 · - [ ] 清单",true)
                    var tags by remember { mutableStateOf(doc.strings("tags").joinToString(" ")) }
                    OutlinedTextField(tags, { raw ->
                        tags = raw
                        put("tags",JSONArray(raw.split(Regex("[#，,\\s]+")).filter { it.isNotBlank() }.distinct()))
                    }, Modifier.fillMaxWidth(), label = { Text("标签，用空格分隔") })
                    DateControl("计划日期",doc.optString("date"),day,false,false) { put("date",it) }
                    listOf("available" to "可做时间", "start" to "开始时间", "end" to "结束时间", "deadline" to "截止时间").forEach { (key,label) ->
                        DateControl(label,doc.optString(key),day,true,true) { put(key,it) }
                    }
                    OutlinedTextField(doc.optString("minutes"), { raw -> put("minutes",raw.filter(Char::isDigit).take(5).toIntOrNull()) },
                        Modifier.fillMaxWidth(), label = { Text("预计耗时（分钟）") })
                    var alerts by remember { mutableStateOf(doc.optJSONArray("alerts")?.join(",").orEmpty()) }
                    OutlinedTextField(alerts, { raw ->
                        alerts = raw
                        put("alerts", JSONArray(raw.split(Regex("[，,\\s]+")).mapNotNull { it.toIntOrNull() }.filter { it >= 0 }.distinct()))
                    }, Modifier.fillMaxWidth(), label = { Text("提醒 · 提前分钟数，逗号分隔") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (!doc.has("alerts")) "跟随系统设置" else if (doc.optJSONArray("alerts")?.length() == 0) "关闭提醒" else "0 表示到期",
                            Modifier.weight(1f), fontSize = 13.sp)
                        TextButton({ alerts = ""; put("alerts",null) }) { Text("默认") }
                        TextButton({ alerts = ""; put("alerts",JSONArray()) }) { Text("关闭") }
                    }
                    val repeat = doc.optString("repeat")
                    TaskMenu("重复 · " + repeat.ifBlank { "不重复" }, repeatNames.map { name ->
                        name to { put("repeat",name.takeUnless { it == "不重复" }); if (name == "不重复") put("until",null) }
                    })
                    if (repeat.isNotBlank()) {
                        if (repeat == "自定义") OutlinedTextField(doc.optString("interval"), { put("interval",it.take(4).toIntOrNull()?.takeIf { n -> n > 0 }) },
                            Modifier.fillMaxWidth(), label = { Text("间隔天数，默认 1") })
                        if (repeat == "调休工作日") field("exceptions","调休日期，+2027-01-02 补班，-2027-01-04 放假",true)
                        if (repeat == "单周" || repeat == "双周") Text("请从对应的第一个教学周开始，每隔两周重复。", fontSize = 13.sp)
                        DateControl("重复到", doc.optString("until"), day,true,false) { put("until",it) }
                    }
                    Row { listOf("前置","后续").forEach { label ->
                        val ids = if (label == "前置") doc.strings("parents") else after.toList()
                        TextButton({ filter = ""; relation = label }) { Text("＋ $label · " + ids.size) }
                    } }
                    others.filter { it.itemId in doc.strings("parents") || it.itemId in after }.forEach {
                        Text((if (it.itemId in after) "后续　" else "前置　") + it.itemTitle)
                    }
                    field("course","关联课程")
                    val courses = model?.weeks.orEmpty().flatMap { it.lessons }.map { it.name }.distinct()
                    if (courses.isNotEmpty()) TaskMenu("从课表选择",courses.map { name -> name to { put("course",name) } })
                    TaskMenu("关联目标 · " + (goals.find { it.id == doc.optString("goal") }?.title ?: "无"),
                        (listOf(null) + goals).map { g -> (g?.title ?: "无") to { put("goal",g?.id) } })
                    TextButton({ picker.launch(arrayOf("*/*")) }, enabled = !loading) { Text(if (loading) "正在添加…" else "＋ 图片或文件（32 MiB 以内）") }
                    files.forEach { file ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(file.optString("name"), Modifier.weight(1f), maxLines = 2)
                            TaskFileButton(session,file)
                            TextButton({
                                put("attachments",JSONArray(files.filter { it !== file }))
                                val hash = file.getString("hash")
                                if (pendingFiles.remove(hash)) scope.launch { session.read { discardAttachment(hash) } }
                            }) { Text("移除") }
                        }
                    }
                    if (!isNew) {
                        val history = doc.optJSONArray("history")?.objects().orEmpty()
                        if (history.isNotEmpty()) {
                            Text("完成记录", fontWeight = FontWeight.Bold)
                            history.asReversed().forEach { event ->
                                Text(event.optString("date") + (if (event.optBoolean("skip")) " · 已跳过" else " · 完成于 ") +
                                    Instant.ofEpochMilli(event.optLong("at")).atZone(ZoneId.systemDefault()).toLocalDateTime().toString().replace('T',' ').take(16))
                            }
                        }
                        FlowRow {
                            if (taskActive(doc)) {
                                TextButton({ put("paused", !doc.optBoolean("paused")) }) { Text(if (doc.optBoolean("paused")) "恢复" else "暂停") }
                                TextButton({ put("abandoned", true) }) { Text("放弃") }
                                if (repeat.isNotBlank()) TextButton({ doc = taskFinish(doc,true) }) { Text("跳过本次") }
                            }
                            if (!taskActive(doc) || history.isNotEmpty()) TextButton({ doc = taskUndo(doc) }) { Text("撤销上次完成") }
                            TextButton({ save(listOf(original.edited("removed" to System.currentTimeMillis()))) }) { Text("移入回收站", color = c.error) }
                        }
                    }
                }
            }
        }
    }
    if (relation.isNotBlank()) AlertDialog(onDismissRequest = { relation = "" }, title = { Text("选择$relation") },
        text = { Column {
            OutlinedTextField(filter, { filter = it }, label = { Text("搜索全部文件夹中的事项") })
            LazyColumn {
                items(others.filter { it.itemTitle.contains(filter,true) }) { other ->
                    val key = other.itemId
                    val parents = doc.strings("parents")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(if (relation == "前置") key in parents else key in after, { on ->
                            if (relation == "前置") put("parents",JSONArray(if (on) parents + key else parents - key))
                            else after = if (on) after + key else after - key
                        })
                        Text(other.itemTitle)
                    }
                }
            }
        } }, confirmButton = { TextButton({ relation = "" }) { Text("完成") } })
}
