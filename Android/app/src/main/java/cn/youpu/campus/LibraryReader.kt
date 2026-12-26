package cn.youpu.campus

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art
import java.util.Locale

private fun webUri(value: String) = Uri.parse(value.trim()).takeIf {
    it.scheme?.lowercase() in setOf("https", "http") && !it.host.isNullOrBlank() && it.userInfo == null
}?.normalizeScheme()

@Composable
internal fun KnowledgeEditor(ui: LibraryUi, back: () -> Unit) {
    val form = ui.form
    val entry = form.editing ?: return
    val link = entry.kind == "link"
    val uri = if (link) webUri(entry.url) else null
    val title = entry.title.trim().ifEmpty {
        if (link) uri?.host.orEmpty() else if (entry.kind == "file") entry.fileName
        else entry.note.trimStart().lineSequence().first().take(60)
    }.take(200)
    MintTopBar(when {
        entry.conflict -> "检查本机副本"
        form.selected != null -> "编辑资料"
        link -> "保存链接"
        else -> "新建笔记"
    }, back) {
        TextButton({
            val item = entry.copy(title = title, url = uri?.toString().orEmpty(), tags = entry.tags.trim())
            if (entry.conflict) ui.ask("保留这份副本？同步开启时会作为新资料上传，另一端的版本仍然保留。") {
                ui.save(item)
            } else ui.save(item)
        }, Modifier.mintPress(), enabled = !ui.busy && title.isNotBlank() && (!link || uri != null)) {
            Text("保存", fontWeight = FontWeight.SemiBold)
        }
    }
    Column(Modifier.mintEnter(entry.id).verticalScroll(rememberScrollState()).padding(16.dp)
        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val shape = RoundedCornerShape(14.dp)
        if (link) OutlinedTextField(entry.url, { form.editing = entry.copy(url = it.take(2048)) },
            Modifier.fillMaxWidth(), label = { Text("网址") }, placeholder = { Text("https://") },
            singleLine = true, shape = shape, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            isError = entry.url.isNotBlank() && uri == null, supportingText = {
                if (entry.url.isNotBlank() && uri == null) Text("请输入完整的 HTTP 或 HTTPS 网址")
            })
        OutlinedTextField(entry.title, { form.editing = entry.copy(title = it.take(200)) }, Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            label = { Text("标题") }, placeholder = { Text(title.ifEmpty { if (link) "默认使用网站名" else "默认使用首行文字" }) },
            singleLine = true, shape = shape)
        OutlinedTextField(entry.tags, { form.editing = entry.copy(tags = it.take(300)) }, Modifier.fillMaxWidth(),
            label = { Text("标签") }, placeholder = { Text("如 高数 期中复习，空格分隔") }, singleLine = true, shape = shape)
        OutlinedTextField(entry.note, { if (it.length <= 32_000) form.editing = entry.copy(note = it) },
            Modifier.fillMaxWidth(), minLines = if (entry.kind == "note") 10 else 4, maxLines = 16, shape = shape,
            label = { Text(if (entry.kind == "note") "笔记正文" else "备注") },
            supportingText = { Text("${entry.note.length} / 32000") })
    }
}

internal fun libraryBytes(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1_048_576 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
}

@Composable
internal fun KnowledgeReader(ui: LibraryUi, selected: KnowledgeItem, back: () -> Unit, export: (KnowledgeItem) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var current by remember { mutableStateOf<KnowledgeItem?>(null) }
    LaunchedEffect(ui.version) {
        try {
            current = ui.store.get(selected.id)
            if (current == null) ui.form.selected = null
        } catch (e: Exception) { ui.error = libraryError(e); current = null }
    }
    val entry = current
    MintTopBar(if (entry?.deleted == true) "回收站" else "资料详情", back) {
        if (entry != null && !entry.deleted) {
            TextButton({ ui.form.editing = entry }, enabled = !ui.busy) {
                Text(if (entry.conflict) "检查副本" else "编辑")
            }
            TextButton({
                ui.ask(when {
                    entry.conflict -> "将这份本机副本移入回收站？不会改变另一端的版本。"
                    ui.status.enabled -> "移入回收站？其他设备同步后也会移入回收站。"
                    else -> "移入本机回收站？将来开启同步后，其他设备也会收到变更。"
                }) { ui.save(entry.copy(deleted = true)) }
            }, enabled = !ui.busy) { Text("删除", color = colors.error) }
        }
    }
    if (entry == null) return
    var body by remember { mutableStateOf("") }
    LaunchedEffect(entry.local, entry.deleted, entry.pages) {
        body = ""
        if (!entry.deleted && entry.local && entry.kind == "file" && entry.pages == 0) {
            try { body = ui.store.text(entry) } catch (e: Exception) { ui.error = libraryError(e) }
        }
    }
    val noteParts = remember(entry.note) { entry.note.chunked(1500) }
    val bodyParts = remember(body) { body.chunked(1500) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)
        .background(colors.surface, RoundedCornerShape(20.dp)),
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    LibrarySymbol(entry.kind, colors.primary, 17)
                    Text(when (entry.kind) { "note" -> "笔记"; "link" -> "链接"; else -> "文件" },
                        color = colors.primary, style = MaterialTheme.typography.labelLarge)
                }
                SelectionContainer {
                    Text(entry.title, fontSize = 23.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
                }
                if (entry.tags.isNotBlank()) Text(entry.tags.trim().split(Regex("[,，、\\s]+")).joinToString("   ") {
                    "#" + it.removePrefix("#")
                }, color = colors.primary, style = MaterialTheme.typography.labelLarge)
            }
            if (entry.conflict) Text("另一端已有更新。这份副本只在本机，检查并保存后才会同步。", color = colors.error)
            if (entry.kind == "file") Text("${entry.fileName} · ${libraryBytes(entry.size)}", Modifier.padding(top = 10.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            HorizontalDivider(Modifier.padding(top = 14.dp), color = colors.onSurface.copy(alpha = .09f))
        }
        if (entry.deleted) item {
            Button({ ui.save(entry.copy(deleted = false)) }, enabled = !ui.busy) { Text("恢复资料") }
        } else {
            if (ui.form.query.isNotBlank() && selected.stamp == entry.stamp && selected.snippet.isNotBlank()) item {
                SelectionContainer {
                    Text(selected.snippet, Modifier.fillMaxWidth().background(colors.primaryContainer,
                        RoundedCornerShape(10.dp)).padding(10.dp), color = colors.onSurface)
                }
            }
            if (entry.kind == "link") item {
                SelectionContainer { Text(entry.url, color = colors.primary) }
                Button({
                    try {
                        val uri = webUri(entry.url)
                        if (uri == null) ui.error = "网址无效，请编辑后重试"
                        else context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: ActivityNotFoundException) { ui.error = "未找到可打开链接的应用" }
                    catch (_: SecurityException) { ui.error = "系统阻止了打开链接" }
                }) { Text("打开链接") }
            }
            if (entry.kind == "file") item {
                when {
                    entry.local -> OutlinedButton({ export(entry) }, enabled = !ui.busy) { Text("导出原件") }
                    !entry.hasFile -> Text("目前只有文件信息。在原设备开启原件同步后，这里就可以下载。")
                    !ui.status.enabled -> Text("开启同步后可下载此原件。")
                    else -> Button({ ui.run(change = true) { ui.store.download(entry) } }, enabled = !ui.busy) {
                        Glyph(Art.mint_cloud, tint = MaterialTheme.colorScheme.onPrimary)
                        Text(" 下载到本机")
                    }
                }
            }
            items(noteParts) { SelectionContainer { Text(it, fontSize = 16.sp, lineHeight = 28.sp) } }
            if (entry.local && entry.pages > 0) item { PdfPreview(ui, entry, selected.page) }
            if (body.isNotBlank()) {
                item { HorizontalDivider(); Text("文件正文", fontWeight = FontWeight.Bold) }
                items(bodyParts) { SelectionContainer { Text(it) } }
            }
        }
    }
}

@Composable
private fun PdfPreview(ui: LibraryUi, entry: KnowledgeItem, start: Int) {
    var page by rememberSaveable { mutableIntStateOf(start.coerceIn(1, entry.pages)) }
    var jump by remember { mutableStateOf<String?>(null) }
    var zoom by rememberSaveable { mutableStateOf(false) }
    var image by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(entry.id) {
        try {
            ui.store.readPdf(entry) { render ->
                snapshotFlow { page }.collect { number ->
                    image = null
                    val bitmap = render(number)
                    if (number == page) image = bitmap
                }
            }
        } catch (e: Exception) { ui.error = libraryError(e) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({ page-- }, enabled = page > 1) { Text("上一页") }
        TextButton({ jump = "" }) { Text("$page / ${entry.pages} 页") }
        TextButton({ page++ }, enabled = page < entry.pages) { Text("下一页") }
    }
    image?.let { bitmap ->
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = if (zoom) maxWidth * 2 else maxWidth
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                Image(bitmap.asImageBitmap(), "第 $page 页，点击切换缩放",
                    Modifier.width(width).clickable { zoom = !zoom },
                    contentScale = androidx.compose.ui.layout.ContentScale.FillWidth)
            }
        }
    }
    jump?.let { number ->
        val target = number.toIntOrNull()
        AlertDialog({ jump = null }, title = { Text("跳转到第几页？") },
            text = {
                OutlinedTextField(number, { jump = it.take(7) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    placeholder = { Text("1 – ${entry.pages}") })
            },
            confirmButton = { TextButton({ page = requireNotNull(target); jump = null },
                enabled = target != null && target in 1..entry.pages) { Text("跳转") } })
    }
}
