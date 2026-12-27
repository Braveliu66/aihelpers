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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.*
import java.util.UUID

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput

internal val JSONObject.itemId get() = getString("id")
internal val JSONObject.itemTitle get() = optString("title")
internal val JSONObject.inBin get() = optLong("removed") > 0
internal val JSONObject.isFolder get() = optString("kind") == "folder"
internal fun JSONObject.edited(vararg fields: Pair<String, Any?>) =
    JSONObject(toString()).apply { fields.forEach { (k,v) -> if (v == null) remove(k) else put(k, v) } }

internal fun taskPickDay(context: android.content.Context, day: LocalDate, pick: (LocalDate) -> Unit) {
    DatePickerDialog(context, { _, y, m, d -> pick(LocalDate.of(y, m + 1, d)) },
        day.year, day.monthValue - 1, day.dayOfMonth).show()
}

internal fun folderBranch(id: String, docs: List<JSONObject>): Set<String> {
    val ids = mutableSetOf(id)
    val byFolder = docs.groupBy { it.optString("folder") }
    val queue = ArrayDeque<String>()
    queue.add(id)
    while (queue.isNotEmpty()) {
        for (child in byFolder[queue.removeFirst()].orEmpty()) if (ids.add(child.itemId)) queue.add(child.itemId)
    }
    return ids
}

private val filters = listOf("接下来", "今天", "明天", "未来七天", "逾期", "等待中", "收集箱", "标星", "全部", "已完成", "回收站")

internal fun taskFilterDocs(all: List<JSONObject>, tab: String, folder: String?, query: String,
                            now: LocalDateTime, byFolder: Boolean): List<JSONObject> {
    val branch = folder?.let { folderBranch(it, all) }
    val today = now.toLocalDate()
    val words = query.trim().split(' ').filter { it.isNotBlank() }
    val source = if (tab == "接下来") nextTaskDocs(all, now) else all.sortedBy { it.optDouble("order",0.0) }
    val rows = source.filter { doc ->
        if (doc.isFolder || (branch != null && doc.itemId !in branch)) return@filter false
        if (words.isNotEmpty() && !words.all { word ->
            listOf(doc.itemTitle, doc.optString("notes"), doc.optString("course"), doc.strings("tags").joinToString(" ") { "#$it" })
                .any { it.contains(word, true) }
        }) return@filter false
        if (tab == "回收站" || doc.inBin) return@filter tab == "回收站" && doc.inBin
        val active = taskActive(doc)
        val deadline = doc.optString("deadline")
        val date = deadline.ifBlank { doc.optString("date") }.take(10)
        val late = deadline.isNotEmpty() && (if (deadline.length == 10) date < today.toString() else deadline < now.toString()) && !doc.optBoolean("paused")
        when (tab) {
            "已完成" -> !active || (doc.optJSONArray("history")?.length() ?: 0) > 0
            "全部" -> true
            else -> active && when (tab) {
                "等待中" -> taskWait(doc, all, now).isNotBlank()
                "今天" -> late || date == today.toString()
                "明天" -> date == today.plusDays(1).toString()
                "未来七天" -> date >= today.toString() && date < today.plusDays(7).toString()
                "逾期" -> late
                "标星" -> doc.optBoolean("star")
                "收集箱" -> doc.optString("folder").isBlank()
                else -> true
            }
        }
    }
    return if (byFolder) rows.sortedBy { it.optString("folder") } else rows
}

@Composable
internal fun TaskMenu(label: String, items: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(open, { open = false }) {
            items.forEach { (title, run) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { open = false; run() })
            }
        }
    }
}

@Composable
internal fun TaskWorkspace(session: JournalSession, model: CampusModel?, close: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    var all by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var ready by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var folder by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableStateOf("接下来") }
    var page by remember { mutableStateOf("清单") }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var byFolder by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var quick by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var multi by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val snack = remember { SnackbarHostState() }
    val docs = remember(all) { all.associateBy { it.itemId } }
    val folders = remember(all) { all.filter { it.isFolder && !it.inBin }.sortedBy { it.optDouble("order", 0.0) } }
    val visible = remember(all, tab, folder, query, now, byFolder) {
        taskFilterDocs(all, tab, folder, query, now, byFolder)
    }
    LaunchedEffect(session.version) {
        session.attempt {
            all = session.read { purge(); taskDocs() }
            if (folder != null && all.none { it.itemId == folder && it.isFolder && !it.inBin }) folder = null
            ready = true
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }
    fun clear() { multi = false; selected = emptySet() }
    fun advise(msg: String) { scope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(msg) } }
    fun save(changes: List<JSONObject>, message: String = "", after: () -> Unit = {}) {
        if (changes.isEmpty() || session.writing) return
        val changed = changes.associateBy { it.itemId }
        if (taskCycle((docs + changed).values.toList())) {
            session.error = "这次调整会形成循环，请检查前置事项或上级文件夹。"
            return
        }
        val previous = changes.mapNotNull { docs[it.itemId] }
        session.write({
            val current = taskDocs().associateBy { it.itemId }
            if (changes.any { !taskSame(docs[it.itemId], current[it.itemId]) }) throw JournalConflict()
            saveDocs(changes)
            taskDocs().filter { it.itemId in changed }.associateBy { it.itemId }
        }) { saved ->
            after()
            clear()
            if (message.isNotBlank()) scope.launch {
                snack.currentSnackbarData?.dismiss()
                val result = snack.showSnackbar(message, if (previous.size == changes.size) "撤销" else null,
                    duration = SnackbarDuration.Short)
                if (result == SnackbarResult.ActionPerformed) {
                    session.write({
                        val current = taskDocs().associateBy { it.itemId }
                        if (saved.any { (id, row) -> !taskSame(current[id], row) }) throw JournalConflict()
                        saveDocs(previous)
                    })
                }
            }
        }
    }
    fun ask(message: String, action: () -> Unit) { prompt = message to action }
    fun toggleCompletion(items: List<JSONObject>) {
        // 已完成中的重复事项代表最近一条记录，当前文档可能已排到下一期。
        if (tab == "已完成") {
            save(items.map(::taskUndo), "已撤销最近一次记录")
            return
        }
        val action = {
            val updates = items.map { if (taskActive(it)) taskFinish(it) else taskUndo(it) }
            val updated = (docs + updates.associateBy { it.itemId }).values.toList()
            val old = nextTaskDocs(all).map { it.itemId }.toSet()
            val unlocked = nextTaskDocs(updated).filter { it.itemId !in old }
            save(updates, if (unlocked.isEmpty()) "已更新 " + items.size + " 项" else "解锁 " + unlocked.first().itemTitle)
        }
        if (items.any { taskActive(it) && taskWait(it, all).isNotBlank() }) ask("还有等待中的事项，确认提前完成？", action)
        else action()
    }
    fun create(chain: Boolean, split: Boolean) {
        val lines = if (split) quick.lines().filter { it.isNotBlank() } else listOf(quick)
        if (lines.isEmpty() || quick.isBlank()) return
        var parent: String? = null
        val added = lines.map { raw ->
            val row = quickTask(raw, folders, folder, if (page == "日历") date else now.toLocalDate())
            if (row.itemTitle.isBlank()) { advise("请填写事项标题"); return }
            if (chain && parent != null) row.put("parents", JSONArray(listOf(parent)))
            parent = row.itemId
            row
        }
        save(added, "已添加 " + added.size + " 项") { quick = "" }
    }
    fun go(view: String, id: String? = null) {
        page = "清单"; tab = view; folder = id; query = ""; searching = false; clear()
        scope.launch { drawer.close() }
    }
    if (syncing) {
        TaskSyncScreen(session) { syncing = false }
        return
    }
    BackHandler {
        when {
            drawer.isOpen -> scope.launch { drawer.close() }
            multi -> clear()
            searching -> { query = ""; searching = false }
            folder != null || tab != "接下来" || page != "清单" -> go("接下来")
            else -> close()
        }
    }
    ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = drawer.isOpen, drawerContent = {
        ModalDrawerSheet {
            TaskFolderView(folders, all, folder, { go("全部", it) }, { editing = it },
                { save(it, "已调整文件夹") }, { go(it) })
        }
    }) {
        Surface(Modifier.fillMaxSize(), color = c.background) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                MintTopBar(if (multi) "已选 " + selected.size else docs[folder.orEmpty()]?.itemTitle ?: if (page == "清单") tab else page, close) {
                    TextButton({ scope.launch { drawer.open() } }) { Text("文件夹") }
                    TaskMenu("更多", listOf(
                        "搜索与筛选" to { searching = !searching; query = "" },
                        (if (byFolder) "按截止分组" else "按文件夹分组") to { byFolder = !byFolder },
                        (if (multi) "退出多选" else "多选") to { if (multi) clear() else { multi = true; page = "清单" } },
                        "账号同步" to { syncing = true }
                    ))
                }
                if (searching) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    label = { Text("标题、描述、课程、#标签，空格组合") }, singleLine = true)
                if (page == "清单") Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    filters.forEach { name -> FilterChip(tab == name, { tab = name; clear() }, { Text(name) }) }
                }
                if (multi) {
                    val batch = visible.filter { it.itemId in selected }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({ selected = visible.map { it.itemId }.toSet() }) { Text("全选") }
                        if (tab == "回收站") {
                            TextButton({ save(batch.map { it.edited("removed" to null) }) }) { Text("恢复") }
                            TextButton({ ask("永久删除所选事项？删除后无法恢复。") { save(batch.map { it.edited("purged" to true) }) } }) { Text("永久删除") }
                        } else if (tab == "已完成") {
                            TextButton({ toggleCompletion(batch) }, enabled = batch.isNotEmpty()) { Text("撤销最近一次") }
                        } else {
                            TextButton({ toggleCompletion(batch.filter { taskActive(it) }) }) { Text("完成") }
                            TextButton({ taskPickDay(context, date) { d ->
                                save(batch.map { it.edited("date" to d.toString()) }, "已调整计划日")
                            } }) { Text("改期") }
                            TaskMenu("移动", (listOf(null) + folders).map { dest ->
                                (dest?.itemTitle ?: "收集箱") to { save(batch.map { it.edited("folder" to dest?.itemId) }, "已移动") }
                            })
                            TextButton({ save(batch.map { it.edited("paused" to true) }, "已暂停") }) { Text("暂停") }
                            TextButton({ save(batch.map { it.edited("paused" to null) }, "已恢复") }) { Text("恢复") }
                            TextButton({ save(batch.filter { taskActive(it) }.map { it.edited("abandoned" to true) }, "已放弃") }) { Text("放弃") }
                            TextButton({ save(batch.map { it.edited("removed" to System.currentTimeMillis()) }, "已移入回收站") }) { Text("删除") }
                        }
                        TextButton({ clear() }) { Text("取消") }
                    }
                }
                Box(Modifier.weight(1f)) {
                    when {
                        !ready -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        page == "关系图" -> TaskGraphView(taskFilterDocs(all, "全部", folder, query, now, false),
                            { editing = it }, { save(listOf(it), "已调整关系") })
                        page == "日历" -> TaskCalendarView(session.owner, model,
                            taskFilterDocs(all, "全部", folder, query, now, false), date, { date = it },
                            { editing = it }, { save(listOf(it), "已安排时间") })
                        else -> TaskList(visible, all, tab, byFolder, multi, selected,
                            toggle = { selected = if (it in selected) selected - it else selected + it },
                            check = { toggleCompletion(listOf(it)) }, edit = { editing = it },
                            restore = { save(listOf(it.edited("removed" to null))) },
                            erase = { doc -> ask("永久删除「" + doc.itemTitle + "」？删除后无法恢复。") { save(listOf(doc.edited("purged" to true))) } },
                            update = { save(it, "已更新") })
                    }
                    SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
                }
                if (!multi) {
                    Row(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(quick, { quick = it }, Modifier.weight(1f), maxLines = 4,
                            placeholder = { Text("＋ 明天下午3点 交报告 #实验") }, shape = RoundedCornerShape(17.dp))
                        if (quick.contains('\n')) TaskMenu("拆分", listOf("逐行添加" to { create(false, true) }, "按顺序串联" to { create(true, true) }))
                        FilledTonalButton({
                            if (quick.isBlank()) editing = quickTask("", folders, folder).put("date", if (page == "日历") date.toString() else LocalDate.now().toString())
                            else create(false, false)
                        }, enabled = ready && !session.writing) { Text(if (quick.isBlank()) "详情" else "添加") }
                    }
                    Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        StudySegments(listOf("清单", "日历", "关系图"), page) { page = it }
                    }
                }
            }
        }
    }
    prompt?.let { (message, action) ->
        AlertDialog(onDismissRequest = { prompt = null }, text = { Text(message) },
            confirmButton = { TextButton({ prompt = null; action() }) { Text("确认") } },
            dismissButton = { TextButton({ prompt = null }) { Text("取消") } })
    }
    editing?.let { doc ->
        key(doc.itemId) {
            TaskDetailView(session, model, doc, all, { editing = null }) { updates ->
                if (!taskSame(docs[doc.itemId], doc) && docs.containsKey(doc.itemId))
                    session.error = "内容已变化，请重新打开后编辑。"
                else save(updates) { editing = null }
            }
        }
    }
}

@Composable
private fun TaskList(rows: List<JSONObject>, all: List<JSONObject>, tab: String, byFolder: Boolean,
    multi: Boolean, selected: Set<String>, toggle: (String) -> Unit, check: (JSONObject) -> Unit,
    edit: (JSONObject) -> Unit, restore: (JSONObject) -> Unit, erase: (JSONObject) -> Unit,
    update: (List<JSONObject>) -> Unit) {
    val c = MaterialTheme.colorScheme
    val docs = remember(all) { all.associateBy { it.itemId } }
    val hasChildren = remember(all) { all.filterNot { it.inBin }.flatMap { it.strings("parents") }.toSet() }
    fun group(t: JSONObject) = when {
        byFolder -> docs[t.optString("folder")]?.itemTitle ?: "收集箱"
        tab == "接下来" -> t.optString("deadline").take(10).ifBlank { "无截止时间" }
        else -> ""
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (tab == "回收站") item { Text("删除后保留 30 天", color = c.onSurfaceVariant) }
        if (rows.isEmpty()) item { Text("暂无符合条件的事项", Modifier.padding(vertical = 32.dp), color = c.onSurfaceVariant) }
        itemsIndexed(rows, key = { _, it -> it.itemId }) { index, doc ->
            val id = doc.itemId
            val history = tab == "已完成"
            val checked = history || !taskActive(doc)
            val wait = if (!checked) taskWait(doc, all) else ""
            val last = if (history && !doc.optBoolean("abandoned")) doc.optJSONArray("history")?.let {
                it.optJSONObject(it.length() - 1)
            } else null
            val parents = doc.strings("parents")
            val after = id in hasChildren
            val header = group(doc)
            if (header.isNotEmpty() && (index == 0 || group(rows[index-1]) != header))
                Text(header, Modifier.padding(6.dp), fontWeight = FontWeight.SemiBold, color = c.primary)
            Row(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(16.dp)).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (multi) Checkbox(id in selected, { toggle(id) },
                    Modifier.semantics { contentDescription = "选择" + doc.itemTitle })
                else if (!doc.inBin) Box(contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(33.dp, 68.dp).offset(x = (-6).dp)) {
                        val gap = 14.dp.toPx()
                        if (parents.isNotEmpty()) drawLine(c.primary, center.copy(y=0f), center.copy(y=center.y-gap), 2.dp.toPx())
                        if (after) drawLine(c.primary, center.copy(y=center.y+gap), center.copy(y=size.height), 2.dp.toPx())
                    }
                    val action = when {
                        history -> "撤销最近一次记录 · "
                        checked -> "恢复"
                        else -> "完成"
                    }
                    TaskCheck(doc.itemTitle, checked, true, action) { check(doc) }
                }
                Column(Modifier.weight(1f).clickable { if (multi) toggle(id) else if (!doc.inBin) edit(doc) }.padding(vertical = 12.dp)) {
                    Text(doc.itemTitle, maxLines = 3, overflow = TextOverflow.Ellipsis, color = if (wait.isBlank()) c.onSurface else c.onSurfaceVariant)
                    val status = when {
                        doc.optBoolean("abandoned") -> "已放弃"
                        last?.optBoolean("skip") == true -> "已跳过"
                        checked && !doc.inBin -> "已完成"
                        else -> null
                    }
                    val timing = if (last != null) last.optString("deadline").ifBlank { last.optString("date") }
                        else doc.optString("deadline")
                    val info = listOfNotNull(status, wait.ifBlank { null }, timing.replace('T', ' ').ifBlank { null },
                        doc.optString("repeat").ifBlank { null }, doc.strings("tags").joinToString(" ") { "#$it" }.ifBlank { null })
                    if (info.isNotEmpty()) Text(info.joinToString(" · "), color = c.onSurfaceVariant, fontSize = 12.sp)
                }
                if (!multi && doc.inBin) TaskMenu("管理", listOf("恢复" to { restore(doc) }, "永久删除" to { erase(doc) }))
                else if (!multi) TextButton({ update(listOf(doc.edited("star" to !doc.optBoolean("star")))) }) {
                    Text(if (doc.optBoolean("star")) "★" else "☆", fontSize = 21.sp)
                }
            }
        }
    }
}

@Composable
private fun TaskFolderView(folders: List<JSONObject>, all: List<JSONObject>, folder: String?, choose: (String) -> Unit,
                           edit: (JSONObject) -> Unit, save: (List<JSONObject>) -> Unit, go: (String) -> Unit) {
    fun create(parent: String?) = edit(JSONObject().put("id", UUID.randomUUID().toString()).put("kind", "folder")
        .put("folder", parent).put("title", "").put("date", LocalDate.now().toString()).put("done", false))
    val active = folders.associateBy { it.itemId }
    val ordered = remember(folders) {
        val children = folders.groupBy { it.optString("folder") }
        buildList<Pair<JSONObject, Int>> {
            fun visit(f: JSONObject, depth: Int) {
                add(f to depth)
                children[f.itemId].orEmpty().forEach { visit(it, depth + 1) }
            }
            folders.filter { it.optString("folder") !in active }.forEach { visit(it, 0) }
        }
    }
    val c = MaterialTheme.colorScheme
    val state = rememberLazyListState()
    LazyColumn(Modifier.fillMaxWidth().padding(16.dp), state) {
        item {
            Text("待办清单", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            FlowRow { listOf("接下来", "全部", "等待中", "回收站").forEach { name -> TextButton({ go(name) }) { Text(name) } } }
            HorizontalDivider()
            TextButton({ create(null) }) { Text("＋ 新建文件夹") }
        }
        itemsIndexed(ordered, key = { _, pair -> pair.first.itemId }) { index, pair ->
            val (f, depth) = pair
            val branch = remember(f.itemId, all) { folderBranch(f.itemId, all) }
            val entries = all.filter { !it.inBin && !it.isFolder && it.itemId in branch }
            val siblings = folders.filter { it.optString("folder") == f.optString("folder") }
            var drag by remember { mutableFloatStateOf(0f) }
            Row(Modifier.fillMaxWidth().background(if (folder == f.itemId) c.primaryContainer else Color.Transparent,
                RoundedCornerShape(12.dp)).padding(start = (depth.coerceAtMost(5)*12).dp), verticalAlignment = Alignment.CenterVertically) {
                val color = runCatching { Color(android.graphics.Color.parseColor(f.optString("color"))) }.getOrDefault(c.primary)
                Text(f.optString("icon").ifBlank { "▤" }, Modifier.offset(y = drag.dp).pointerInput(ordered) {
                    detectDragGesturesAfterLongPress(onDragEnd = {
                        val start = state.layoutInfo.visibleItemsInfo.find { it.index == index + 1 }
                        if (start != null) {
                            val y = start.offset + start.size / 2 + drag.dp.toPx()
                            val target = state.layoutInfo.visibleItemsInfo.find { y >= it.offset && y < it.offset + it.size }
                            val other = target?.let { ordered.getOrNull(it.index - 1)?.first }
                            if (other in siblings && other != f) {
                                val moved = siblings.toMutableList()
                                moved.remove(f)
                                moved.add(siblings.indexOf(other), f)
                                save(moved.mapIndexed { i, row -> row.edited("order" to i) })
                            }
                        }
                        drag = 0f
                    }, onDragCancel = { drag = 0f }) { change, delta -> change.consume(); drag += delta.y / density }
                }.padding(9.dp), fontSize = 23.sp, color = color)
                Column(Modifier.weight(1f).clickable { choose(f.itemId) }.padding(vertical = 10.dp)) {
                    Text(f.itemTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(entries.count { it.optBoolean("done") }.toString() + " / " + entries.size + " 已完成",
                        fontSize = 12.sp, color = c.onSurfaceVariant)
                }
                TaskMenu("•••", listOf("新建子文件夹" to { create(f.itemId) }, "编辑与移动" to { edit(f) },
                    "复制文件夹" to {
                        val ids = branch.associateWith { UUID.randomUUID().toString() }
                        save(all.filter { it.itemId in branch && !it.inBin }.map { old ->
                            val copy = old.edited("id" to ids[old.itemId], "finished" to null, "history" to null,
                                "done" to false, "abandoned" to null, "paused" to null,
                                "parents" to JSONArray(old.strings("parents").mapNotNull { ids[it] }))
                            if (old.itemId == f.itemId) copy.put("title", f.itemTitle + " 副本")
                            else copy.put("folder", ids[old.optString("folder")])
                        })
                    }, "删除文件夹，内容移至上级" to {
                        save(listOf(f.edited("removed" to System.currentTimeMillis())) + all.filter { it.optString("folder") == f.itemId }
                            .map { it.edited("folder" to f.opt("folder")) })
                    }))
            }
        }
        item { Text("长按左侧图标拖动同级文件夹排序", color = c.onSurfaceVariant, fontSize = 12.sp) }
        items(all.filter { it.isFolder && it.inBin }) { removed ->
            TextButton({ save(listOf(removed.edited("removed" to null))) }) { Text("恢复文件夹 · " + removed.itemTitle) }
        }
    }
}
