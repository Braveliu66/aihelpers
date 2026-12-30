package cn.youpu.campus

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal data class DiscussionRow(val id: String, val parent: String?, val author: String,
    val body: String, val date: String, val accepted: Boolean = false, val byline: PublicAuthor = PublicAuthor(author))

internal fun discussionGroups(ids: List<String>, parents: Map<String,String?>): Map<String,List<String>> {
    val known = ids.toSet()
    val roots = mutableMapOf<String,String>()
    val result = linkedMapOf<String,MutableList<String>>()
    for (id in ids) {
        val path = mutableSetOf<String>()
        var key = id
        while (key !in roots && path.add(key)) key = parents[key]?.takeIf { it in known } ?: break
        val root = roots[key] ?: key
        path.forEach { roots[it] = root }
        val children = result.getOrPut(root) { mutableListOf() }
        if (id != root) children += id
    }
    return result
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiscussionSheet(rows: List<DiscussionRow>, busy: Boolean, limit: Int, close: () -> Unit,
    help: Boolean = false, readOnly: Boolean = false, actions: @Composable RowScope.(String) -> Unit = {},
    send: (String?,String,()->Unit) -> Unit) {
    var full by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val expanded = remember { mutableStateMapOf<String,Boolean>() }
    val byId = remember(rows) { rows.associateBy { it.id } }
    val groups = remember(rows) { discussionGroups(rows.map { it.id }, rows.associate { it.id to it.parent }) }
    val c = MaterialTheme.colorScheme
    val title = if (help) "回答与追问" else "评论"
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val keyboardController = LocalSoftwareKeyboardController.current
        val keyboard = WindowInsets.isImeVisible
        val ratio by animateFloatAsState(if (full || keyboard) 1f else .60f, label = "展开讨论")
        Box(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.matchParentSize().clickable(onClickLabel = "关闭讨论",onClick = close))
            Surface(Modifier.widthIn(max = 660.dp).fillMaxWidth().fillMaxHeight(ratio),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = c.surface) {
                Column {
                    Box(Modifier.fillMaxWidth().pointerInput(full) {
                        var dy = 0f
                        detectVerticalDragGestures(onDragStart = { dy = 0f },onDragEnd = {
                            if (dy < -24.dp.toPx()) full = true
                            if (dy > 24.dp.toPx()) { if (full) full = false else close() }
                        }) { change, delta -> change.consume(); dy += delta }
                    }.clickable { full = !full }.padding(horizontal = 16.dp,vertical = 10.dp)) {
                        Column(Modifier.align(Alignment.Center),horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(36.dp,4.dp).background(c.outlineVariant,RoundedCornerShape(4.dp)))
                            Text("$title · ${rows.size}",Modifier.padding(top = 8.dp),fontWeight = FontWeight.SemiBold)
                        }
                        Text(if (full) "收起" else "展开",Modifier.align(Alignment.CenterStart),color = c.primary,fontSize = 13.sp)
                        TextButton(close,Modifier.align(Alignment.CenterEnd)) { Text("关闭") }
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding = PaddingValues(horizontal = 16.dp)) {
                        if (rows.isEmpty()) item { Text("还没有${if (help) "回答" else "评论"}",Modifier.padding(18.dp),color = c.onSurfaceVariant) }
                        for ((root,children) in groups) {
                            val open = expanded[root] == true
                            for (id in listOf(root) + if (open) children else children.take(1)) item(key = id) {
                                val r = byId.getValue(id)
                                val parent = byId[r.parent]
                                Column(Modifier.padding(start = if (id == root) 0.dp else 42.dp,top = 12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        PublishedBy(r.byline,Modifier.weight(1f),large = id == root)
                                        if (r.accepted) Text("✓ 已采纳",color = c.primary,fontSize = 13.sp)
                                    }
                                    Column(Modifier.padding(start = if (id == root) 42.dp else 28.dp)) {
                                        if (parent != null && parent.id != root) Text("回复 ${parent.author}",color = c.primary,fontSize = 13.sp)
                                        Text(r.body,Modifier.padding(top=2.dp),fontSize = if(id==root)16.sp else 15.sp,lineHeight = 23.sp)
                                        FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Center,
                                            itemVerticalAlignment = Alignment.CenterVertically) {
                                            Text(r.date,color = c.onSurfaceVariant,fontSize = 12.sp)
                                            if (!readOnly) {
                                                TextButton({
                                                    target = id
                                                    focus.requestFocus()
                                                    keyboardController?.show()
                                                },enabled = !busy) {
                                                    Text(if (help && r.parent == null) "追问" else "回复")
                                                }
                                                Row(Modifier.weight(1f, fill = true).horizontalScroll(rememberScrollState()),
                                                    horizontalArrangement = Arrangement.End,verticalAlignment = Alignment.CenterVertically) {
                                                    actions(id)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (children.size > 1) item {
                                TextButton({ expanded[root] = !open },Modifier.padding(start = 42.dp)) {
                                    HorizontalDivider(Modifier.width(22.dp))
                                    Text(if (open) "  收起回复" else "  展开另外 ${children.size-1} 条回复")
                                }
                            }
                        }
                    }
                    if (!readOnly) {
                        HorizontalDivider(color = c.outlineVariant.copy(alpha = .45f))
                        if (target != null) TextButton({ target = null },enabled = !busy) {
                            Text("回复 ${byId[target]?.author ?: "已删除的发言"}  ×")
                        }
                        Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment = Alignment.CenterVertically) {
                            TextField(draft,{ draft = it.take(limit) },Modifier.weight(1f).focusRequester(focus),
                                enabled = !busy,maxLines = 4,shape = RoundedCornerShape(22.dp),
                                placeholder = { Text(if (help && target == null) "写下你的回答…" else "说点什么…") },
                                colors = TextFieldDefaults.colors(focusedContainerColor = c.surfaceVariant,
                                    unfocusedContainerColor = c.surfaceContainerLow, focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent))
                            TextButton({
                                send(target,draft.trim()) {
                                    groups.entries.find { target == it.key || it.value.contains(target) }?.let { expanded[it.key] = true }
                                    draft = ""; target = null
                                }
                            },enabled = !busy && draft.isNotBlank() && (target == null || byId.containsKey(target))) { Text("发送") }
                        }
                    }
                }
            }
        }
    }
}
