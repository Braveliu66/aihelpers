package cn.youpu.admin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.time.Instant

@Composable
internal fun ColumnScope.PostsScreen(token: String, refresh: Int, revoked: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf("all") }
    var query by remember { mutableStateOf("") }
    var days by remember { mutableStateOf<Int?>(null) }
    var page by remember(kind, query, days) { mutableIntStateOf(1) }
    var reload by remember { mutableIntStateOf(0) }
    val path = postsPath(kind, page, query, days)
    var posts by remember(path, refresh, reload) { mutableStateOf<List<PublishedPost>?>(null) }
    var hasMore by remember(path, refresh, reload) { mutableStateOf(false) }
    var problem by remember(path, refresh, reload) { mutableStateOf("") }
    var message by remember(path, refresh) { mutableStateOf("") }
    var selected by remember(path, refresh) { mutableStateOf<PublishedPost?>(null) }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(path, refresh, reload) {
        try {
            val result = request(path, token)
            ensureActive()
            hasMore = result.getBoolean("hasMore")
            posts = result.getJSONArray("items").rows().map(::PublishedPost)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            ensureActive()
            when ((e as? ResponseError)?.status) {
                401 -> revoked()
                403 -> problem="当前设备没有帖子管理权限。"
                else -> problem="无法加载帖子，请刷新重试。"
            }
        }
    }
    PostSearch(query) { query=it; page=1; reload++; message="" }
    Row(Modifier.fillMaxWidth().padding(bottom=6.dp), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        var expanded by remember { mutableStateOf(false) }
        Box {
            AssistChip({ expanded=true }, { Text(days?.let { "近 $it 天 ▾" } ?: "全部时间 ▾") })
            DropdownMenu(expanded, { expanded=false }) {
                for (period in listOf(null, 7, 30)) {
                    DropdownMenuItem({ Text(period?.let { "近 $it 天" } ?: "全部时间") },
                        { days=period; expanded=false })
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(kind == "all", { kind="all" }, { Text("全部类型") })
            postKinds.forEach { (key,label) ->
                FilterChip(kind == key, { kind=key }, { Text(label) })
            }
        }
    }
    if (message.isNotEmpty()) Text(message, Modifier.padding(vertical=8.dp), color=Ink)
    if (problem.isNotEmpty()) Text(problem, color=MaterialTheme.colorScheme.error)
    val visible = posts
    if (visible == null) {
        if (problem.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    key(path) {
        LazyColumn(Modifier.weight(1f), contentPadding=PaddingValues(bottom=12.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if (visible.isEmpty()) item { Text("本页暂无符合条件的帖子", Modifier.padding(16.dp)) }
            items(visible, key={ it.item.key }) { post ->
                Surface(shape=RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(top=16.dp, bottom=4.dp)) {
                        if (kind == "all") Text(postKinds.getValue(post.item.kind), color=Green,
                            style=MaterialTheme.typography.labelMedium)
                        Text(post.title, color=Ink, style=MaterialTheme.typography.titleMedium, fontWeight=FontWeight.SemiBold)
                        if (post.summary.isNotBlank()) Text(post.summary, Modifier.padding(top=6.dp),
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(publishedTime.format(Instant.ofEpochSecond(post.item.created)), Modifier.weight(1f),
                                style=MaterialTheme.typography.bodySmall)
                            TextButton({ selected=post }) { Text("删除", color=MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    PageButtons(page, hasMore, !removing) { page=it }
    selected?.let { post ->
        ConfirmRemoval(post, removing, { selected=null }) { reason ->
            if (removing) return@ConfirmRemoval
            removing=true
            scope.launch {
                try {
                    post.remove(reason) { path, body -> request(path, token, body) }
                    message="帖子已下架。"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    when ((e as? ResponseError)?.status) {
                        401 -> { revoked(); return@launch }
                        403 -> message="当前设备没有删除权限。"
                        409 -> message="帖子已变更或下架，请核对最新列表。"
                        else -> message="未能确认删除结果，请核对最新列表。"
                    }
                } finally { removing=false; selected=null }
                // 即使回执丢失也只重查列表，不重放下架操作。
                reload++
            }
        }
    }
}

@Composable
private fun PostSearch(query: String, submit: (String) -> Unit) {
    var draft by remember { mutableStateOf(query) }
    val focus = LocalFocusManager.current
    val valid = validPostQuery(draft)
    fun search() {
        if (!valid) return
        focus.clearFocus()
        draft=draft.trim()
        submit(draft)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(draft, { draft=it }, Modifier.weight(1f), singleLine=true,
            label={ Text("搜索标题或摘要") }, isError=!valid,
            trailingIcon=if (draft.isNotEmpty() || query.isNotEmpty()) {
                { TextButton({ draft=""; submit(""); focus.clearFocus() }) { Text("清空") } }
            } else null,
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={ search() }))
        Button({ search() }, enabled=valid) { Text("搜索") }
    }
    if (!valid) Text("最多输入 80 字，请勿使用控制字符。", color=MaterialTheme.colorScheme.error)
}

@Composable
internal fun ConfirmRemoval(post: PublishedPost, busy: Boolean, cancel: () -> Unit, confirm: (String) -> Unit) {
    var reason by remember(post) { mutableStateOf("") }
    val text = reason.trim()
    val valid = validRemovalReason(text)
    AlertDialog(onDismissRequest={ if (!busy) cancel() }, title={ Text("确认删除帖子？") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("「${post.title}」将被下架，不再公开展示。")
                if (post.item.kind == "errand") Text("待处理的接单申请将一并拒绝。下架原因仅供内部审核。")
                OutlinedTextField(reason, { reason=it }, Modifier.fillMaxWidth(), enabled=!busy,
                    minLines=2, maxLines=4, label={ Text("删除原因（必填）") },
                    isError=text.isNotEmpty() && !valid,
                    supportingText={ Text("请勿填写隐私信息    ${text.codePointCount(0, text.length)} / 150") })
            }
        },
        confirmButton={ TextButton({ confirm(text) }, enabled=valid && !busy,
            colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)) {
            Text(if (busy) "正在下架…" else "确认删除")
        } },
        dismissButton={ TextButton(cancel, enabled=!busy) { Text("取消") } })
}
