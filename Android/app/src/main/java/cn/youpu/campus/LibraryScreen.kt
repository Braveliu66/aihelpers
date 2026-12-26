package cn.youpu.campus

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.youpu.campus.R.drawable as Art
import kotlinx.coroutines.*

private val filters = linkedMapOf("all" to "全部", "favorite" to "收藏", "file" to "文件",
    "note" to "笔记", "link" to "链接", "trash" to "回收站")
private const val pageSize = 30

// 在旋转屏幕或调起系统选择器时保留工作中的资料，不把正文、网址或搜索词写入系统保存状态。
internal class LibraryWorkspace : ViewModel() {
    var owner = ""
    var query by mutableStateOf("")
    var filter by mutableStateOf("all")
    var limit by mutableIntStateOf(pageSize)
    var selected by mutableStateOf<KnowledgeItem?>(null)
    var editing by mutableStateOf<KnowledgeItem?>(null)
    var exporting by mutableStateOf<KnowledgeItem?>(null)
    fun reset() {
        query = ""
        filter = "all"
        limit = pageSize
        selected = null
        editing = null
        exporting = null
    }
}

internal class LibraryUi(val store: PersonalLibrary, val form: LibraryWorkspace, val scope: CoroutineScope) {
    var status by mutableStateOf(LibraryStatus())
    var version by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var syncing by mutableStateOf(false)
    var settings by mutableStateOf(false)
    var error by mutableStateOf("")
    var syncError by mutableStateOf("")
    var confirm by mutableStateOf<Pair<String, () -> Unit>?>(null)

    fun ask(message: String, action: () -> Unit) { confirm = message to action }

    suspend fun refresh() {
        version++
        status = store.status()
    }

    fun run(change: Boolean = false, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                task()
                if (change) refresh()
            } catch (e: Exception) { error = libraryError(e) }
            finally { busy = false }
            if (change && error.isEmpty() && status.enabled) sync()
        }
    }

    suspend fun sync() {
        if (!status.enabled || syncing || busy || form.editing != null) return
        syncing = true
        try {
            store.sync()
            syncError = ""
        } catch (e: Exception) { syncError = libraryError(e) }
        finally { syncing = false }
        try { refresh() } catch (e: Exception) { error = libraryError(e) }
    }

    fun show(item: KnowledgeItem) {
        form.selected = item
        error = ""
    }

    fun save(item: KnowledgeItem) = run(change = true) {
        try {
            store.save(item)
        } catch (stale: LibraryStale) {
            if (form.editing == null) throw stale
            ask("另一台设备更新了这份资料。将你的编辑另存为本机副本，稍后再确认同步？") {
                run(change = true) {
                    store.keepCopy(item)
                    form.reset()
                    form.filter = "conflict"
                }
            }
            return@run
        }
        if (form.editing != null) form.reset() else form.selected = null
    }
}

@Composable
internal fun LibraryScreen(owner: String, canSync: Boolean, close: () -> Unit) {
    val base = MaterialTheme.colorScheme
    val palette = if (isSystemInDarkTheme()) base.copy(
        primary = Color(0xFF91E2C8), onPrimary = Color(0xFF073F35), primaryContainer = Color(0xFF21483F),
        background = Color(0xFF101B19), surface = Color(0xFF192825), surfaceVariant = Color(0xFF21332F),
        onSurface = Color(0xFFE7F5F0), onSurfaceVariant = Color(0xFFB1C9C2), outlineVariant = Color(0xFF39524B)
    ) else base.copy(
        primary = Color(0xFF106C59), onPrimary = Color.White, primaryContainer = Color(0xFFDEF2E9),
        background = Color(0xFFF5F9F7), surface = Color.White, surfaceVariant = Color(0xFFEDF4F1),
        onSurface = Color(0xFF1C352F), onSurfaceVariant = Color(0xFF536D65), outlineVariant = Color(0xFFD8E6E0)
    )
    MaterialTheme(colorScheme = palette) {
        Surface(Modifier.fillMaxSize(), color = palette.background, contentColor = palette.onSurface) {
            LibraryContent(owner, canSync, close)
        }
    }
}

@Composable
private fun LibraryContent(owner: String, canSync: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current as ComponentActivity
    val scope = rememberCoroutineScope()
    val form = remember(owner) {
        ViewModelProvider(activity)[LibraryWorkspace::class.java].also {
            if (it.owner != owner) { it.reset(); it.owner = owner }
        }
    }
    DisposableEffect(form) { onDispose { if (!activity.isChangingConfigurations && form.owner == owner) form.reset() } }
    val ui = remember(owner) { LibraryUi(PersonalLibrary(context.applicationContext, owner, canSync), form, scope) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ui, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try { ui.refresh() } catch (e: Exception) { ui.error = libraryError(e); return@repeatOnLifecycle }
            if (canSync) while (true) {
                ui.sync()
                delay(60_000)
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) ui.run(change = true) {
            ui.store.importFile(uri)
            form.reset()
            Toast.makeText(context, "已导入本机知识库", Toast.LENGTH_SHORT).show()
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val item = form.exporting
        form.exporting = null
        if (uri != null && item != null) ui.run {
            ui.store.export(item, uri)
            Toast.makeText(context, "已导出原件", Toast.LENGTH_SHORT).show()
        }
    }

    fun back() {
        if (ui.busy) return
        ui.error = ""
        when {
            form.editing != null -> ui.ask("放弃未保存的修改？") { form.editing = null }
            ui.settings -> ui.settings = false
            form.selected != null -> form.selected = null
            else -> close()
        }
    }
    BackHandler { back() }
    val colors = MaterialTheme.colorScheme
    val scroll = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 840.dp && !ui.settings && form.editing == null
        val selected = form.selected
        Column(Modifier.widthIn(max = if (split) 1160.dp else 700.dp).fillMaxSize()
            .padding(horizontal = 16.dp).padding(top = 6.dp)) {
            if (ui.busy || ui.syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (ui.error.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ui.error, Modifier.weight(1f), color = colors.error)
                TextButton({ ui.error = "" }) { Text("关闭") }
            }
            when {
                form.editing != null -> KnowledgeEditor(ui, ::back)
                ui.settings -> LibrarySync(ui, canSync, ::back)
                else -> Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    if (split || selected == null) Column(Modifier.weight(1f)) {
                        LibraryList(ui, scroll, ::back) {
                            try { picker.launch(arrayOf("*/*")) }
                            catch (_: ActivityNotFoundException) { ui.error = "未找到系统文件选择器" }
                        }
                    }
                    if (selected != null) key(selected.id) {
                        Column(Modifier.weight(if (split) 1.2f else 1f)) {
                            KnowledgeReader(ui, selected, ::back) {
                                form.exporting = it
                                try { export.launch(it.fileName) }
                                catch (_: ActivityNotFoundException) { ui.error = "未找到保存位置"; form.exporting = null }
                            }
                        }
                    } else if (split) Box(Modifier.weight(1.2f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        Text("选中一份资料，在这里阅读", color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
    ui.confirm?.let { (message, action) ->
        AlertDialog({ ui.confirm = null }, text = { Text(message) },
            dismissButton = { TextButton({ ui.confirm = null }) { Text("取消") } },
            confirmButton = { Button({ ui.confirm = null; action() }) { Text("确认") } })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryList(ui: LibraryUi, scroll: LazyListState, back: () -> Unit, pick: () -> Unit) {
    val form = ui.form
    val status = ui.status
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val query = form.query.trim()
    val filter = form.filter
    val limit = form.limit
    var results by remember { mutableStateOf<List<KnowledgeItem>?>(null) }
    LaunchedEffect(query, filter, limit, ui.version) {
        if (query.isNotEmpty()) delay(200)
        try {
            results = ui.store.search(query, filter, limit + 1)
        } catch (e: Exception) { ui.error = libraryError(e); results = emptyList() }
    }
    fun choose(next: String, search: String = form.query) {
        if (next != form.filter) focus.clearFocus()
        form.filter = next
        form.query = search
        form.limit = pageSize
        form.selected = null
        scroll.requestScrollToItem(0)
    }
    MarketTop("个人知识库", back) {
        TextButton({ focus.clearFocus(); ui.settings = true },
            colors = ButtonDefaults.textButtonColors(containerColor = colors.primaryContainer),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
            Glyph(if (status.enabled) Art.ic_cloud else Art.ic_database, size = 16)
            Text("  " + when {
                !status.enabled -> "仅本机"
                ui.syncing -> "同步中"
                ui.syncError.isNotEmpty() -> "同步异常"
                status.pending > 0 -> "待同步 ${status.pending}"
                status.lastSync > 0 -> "已同步"
                else -> "同步设置"
            }, fontSize = 13.sp)
            Glyph(Art.ic_chevron_right, size = 15)
        }
    }
    OutlinedTextField(form.query, { choose(filter, it.take(200)) }, Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(15.dp), placeholder = { Text("搜索标题、标签或正文", fontSize = 15.sp) }, singleLine = true,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface,
            focusedContainerColor = colors.surface, unfocusedBorderColor = colors.outlineVariant),
        leadingIcon = { Glyph(Art.ic_search) }, trailingIcon = {
            if (form.query.isNotEmpty()) TextButton({ choose(filter, "") }) { Text("清空") }
        }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
    LazyColumn(Modifier.fillMaxSize(), scroll, contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("file" to "导入文件", "link" to "存链接", "note" to "写笔记").forEach { (type, label) ->
                    Button({
                        focus.clearFocus()
                        if (type == "file") pick() else {
                            form.selected = null
                            form.editing = KnowledgeItem(kind = type)
                        }
                    }, Modifier.weight(1f), enabled = !ui.busy, contentPadding = PaddingValues(4.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = if (type == "file") null else BorderStroke(1.dp, colors.outlineVariant),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (type == "file") colors.primary else colors.surface,
                            contentColor = if (type == "file") colors.onPrimary else colors.primary)) {
                        if (type == "file") Glyph(Art.ic_plus, tint = colors.onPrimary, size = 16)
                        else LibrarySymbol(type, colors.primary, 16)
                        Spacer(Modifier.width(4.dp))
                        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        stickyHeader {
            Row(Modifier.fillMaxWidth().background(colors.background).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                val choices = if (status.conflicts == 0 && filter != "conflict") filters else
                    mapOf("conflict" to "待确认 ${status.conflicts}") + filters
                choices.forEach { (key, name) ->
                    val active = filter == key
                    FilterChip(active, { choose(key) }, {
                        Text(name, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                    }, shape = RoundedCornerShape(10.dp), border = null,
                        colors = FilterChipDefaults.filterChipColors(labelColor = colors.onSurfaceVariant,
                            selectedContainerColor = colors.primaryContainer, selectedLabelColor = colors.primary))
                }
            }
        }
        val list = results
        if (list == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (list.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (query.isNotEmpty()) Glyph(Art.ic_search, size = 36) else LibraryBooks()
                Text(when {
                    query.isNotEmpty() -> "没有找到相关资料"
                    filter == "all" -> "还没有资料"
                    filter == "trash" -> "回收站为空"
                    filter == "conflict" -> "没有待确认的副本"
                    else -> "暂无${filters[filter]}"
                }, Modifier.padding(vertical = 10.dp), fontWeight = FontWeight.Bold)
                if (filter == "all" && query.isEmpty()) {
                    Text("导入课件、收藏链接，或记下学习心得。", fontSize = 14.sp, color = colors.onSurfaceVariant)
                    Text("导入时保留源文件，每份最多 32 MiB。", fontSize = 12.sp, color = colors.onSurfaceVariant)
                } else TextButton({ choose("all", "") }) { Text("查看全部") }
            }
        } else {
            items(list.take(limit), key = { it.id }) { item ->
                LibraryRow(item, query, form.selected?.id == item.id, {
                    focus.clearFocus()
                    ui.show(item)
                }) {
                    ui.run(change = true) {
                        val full = requireNotNull(ui.store.get(item.id))
                        if (!full.deleted && !full.conflict) ui.store.save(full.copy(favorite = !full.favorite))
                    }
                }
            }
            if (list.size > limit) item {
                TextButton({ form.limit += pageSize }, Modifier.fillMaxWidth()) { Text("加载更多") }
            }
        }
    }
}

@Composable
internal fun LibrarySymbol(kind: String, tint: Color, width: Int) {
    if (kind == "note") {
        Glyph(Art.ic_notebook_pen, tint = tint, size = width)
        return
    }
    Canvas(Modifier.size(width.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            if (kind == "link") rotate(-35f, Offset(12f, 12f)) {
                for (x in listOf(1f, 14f)) drawRoundRect(tint, Offset(x, 7.5f), Size(9f, 9f),
                    CornerRadius(4.5f), style = Stroke(1.8f))
                drawLine(tint, Offset(7f, 12f), Offset(17f, 12f), 1.8f, StrokeCap.Round)
            } else {
                drawRoundRect(tint, Offset(5f, 2.5f), Size(14f, 19f), CornerRadius(2f), style = Stroke(1.7f))
                for (y in listOf(8f, 12f, 16f)) drawLine(tint, Offset(8.5f, y),
                    Offset(if (y == 16f) 12f else 15.5f, y), 1.6f, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun LibraryBooks() {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.size(128.dp, 92.dp)) {
        scale(size.width / 128f, pivot = Offset.Zero) {
            drawOval(colors.primaryContainer, Offset(7f, 10f), Size(114f, 76f))
            fun book(x: Float, top: Float, fill: Color) {
                drawRoundRect(fill, Offset(x, top), Size(16f, 71f - top), CornerRadius(3f))
                drawRoundRect(Color.White, Offset(x + 3f, top + 7f), Size(10f, 4f), CornerRadius(1f))
                drawCircle(Color.White, 1.8f, Offset(x + 8f, 63f))
            }
            book(31f, 25f, Color(0xFF438DC2))
            book(49f, 16f, Color(0xFF15866D))
            rotate(-18f, Offset(85f, 71f)) { book(83f, 27f, Color(0xFFE69D47)) }
            drawLine(colors.primary, Offset(19f, 73f), Offset(109f, 73f), 2f, StrokeCap.Round)
        }
    }
}

@Composable
private fun LibraryRow(item: KnowledgeItem, query: String, selected: Boolean, open: () -> Unit, star: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val tint = when (item.kind) {
        "file" -> if (dark) Color(0xFFFFC880) else Color(0xFFA76109)
        "link" -> if (dark) Color(0xFF9BCAFF) else Color(0xFF316DB6)
        else -> colors.primary
    }
    Surface(onClick = open, shape = RoundedCornerShape(15.dp),
        color = if (selected) colors.primaryContainer else colors.surface,
        border = if (selected) BorderStroke(1.dp, colors.primary) else null) {
        Row(Modifier.fillMaxWidth().padding(start = 13.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).background(tint.copy(alpha = if (dark) .17f else .11f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                LibrarySymbol(item.kind, tint, 22)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = colors.onSurface, fontSize = 16.sp, lineHeight = 22.sp)
                val preview = item.snippet.ifBlank { item.url.ifBlank { item.note.take(100) } }
                if (preview.isNotBlank()) Text(buildAnnotatedString {
                    append(preview)
                    val at = preview.indexOf(query, ignoreCase = true)
                    if (query.isNotBlank() && at >= 0) addStyle(SpanStyle(color = colors.primary,
                        fontWeight = FontWeight.Bold), at, at + query.length)
                }, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp,
                    maxLines = if (query.isEmpty()) 1 else 2, overflow = TextOverflow.Ellipsis)
                val label = listOfNotNull(
                    if (item.conflict) "待确认副本" else filters[item.kind],
                    if (item.kind == "file") libraryBytes(item.size) else null,
                    if (item.kind == "file") when {
                        item.local -> "本机副本"
                        item.hasFile -> "可下载"
                        else -> "仅目录"
                    } else null,
                    if (item.pages > 0 && item.page > 0) "第 ${item.page} 页" else null,
                    item.tags.takeIf { it.isNotBlank() }?.let { "# " + it.trim().replace(" ", "  # ") }
                ).joinToString(" · ")
                Text(label, color = if (item.conflict) colors.error else tint, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!item.deleted && !item.conflict) IconButton(star) {
                Glyph(Art.ic_heart, if (item.favorite) "取消收藏" else "收藏",
                    if (item.favorite) colors.error else colors.onSurfaceVariant.copy(alpha = .68f))
            } else Glyph(Art.ic_chevron_right)
        }
    }
}
