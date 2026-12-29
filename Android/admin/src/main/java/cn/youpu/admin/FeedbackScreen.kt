package cn.youpu.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant

@Composable
internal fun InboxTabs(current: InboxTab, unread: Int?, reports: Int?, enabled: Boolean, select: (InboxTab) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom=12.dp).selectableGroup()
        .background(Mint, RoundedCornerShape(18.dp)).padding(4.dp)) {
        InboxTab.entries.forEach { tab ->
            val count = when (tab) {
                InboxTab.FEEDBACK -> unread ?: return@forEach
                InboxTab.REPORTS -> reports ?: return@forEach
                else -> 0
            }
            val active = tab == current
            Column(Modifier.weight(1f).heightIn(min=52.dp).clip(RoundedCornerShape(14.dp))
                .background(if (active) Color.White else Color.Transparent)
                .selectable(active, enabled=enabled, role=Role.Tab) { select(tab) },
                verticalArrangement=Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Text(tab.label, style=MaterialTheme.typography.labelLarge, color=if (active) Ink else Green,
                    fontWeight=if (active) FontWeight.Bold else FontWeight.Normal)
                if (count > 0) Badge(containerColor=Green, contentColor=Color.White) { Text("$count") }
            }
        }
    }
}

@Composable
internal fun ColumnScope.FeedbackScreen(token: String, summary: FeedbackSummary, refresh: Int,
                                        denied: suspend (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    // 只保留当前页正文。新反馈到达时回到首页，旧游标不能用于新的分页顺序。
    var cursors by remember(summary.latestId) { mutableStateOf(listOf<String?>(null)) }
    val before = cursors.last()
    var page by remember(before, summary.latestId) { mutableStateOf<FeedbackPage?>(null) }
    var loading by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    suspend fun failure(e: Exception, message: String) {
        if (e is CancellationException) throw e
        when (val status = (e as? ResponseError)?.status) {
            401, 403 -> { page=null; denied(status) }
            else -> problem=message
        }
    }
    LaunchedEffect(summary, before, refresh, reload) {
        loading=true
        problem=""
        try {
            val path = if (before == null) "feedback" else "feedback?before=$before"
            page = FeedbackPage(request(path, token))
        } catch (e: Exception) {
            page=null
            failure(e, "无法加载用户反馈，请刷新重试。")
        } finally { loading=false }
    }
    val current = page
    val body = remember(current) { current?.readPayload() }
    Surface(shape=RoundedCornerShape(22.dp), color=Ink) {
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("未读 · 共 ${summary.total} 条", style=MaterialTheme.typography.bodySmall, color=Mint)
                Text("${summary.unread}", style=MaterialTheme.typography.displaySmall,
                    color=Color.White, fontWeight=FontWeight.Bold)
            }
            if (body != null) FilledTonalButton({
                if (marking || loading) return@FilledTonalButton
                marking=true
                problem=""
                scope.launch {
                    try {
                        check(request("feedback/read", token, body).getBoolean("ok"))
                        reload++
                    } catch (e: Exception) {
                        failure(e, "未能确认已读状态，请刷新后重试。")
                    } finally { marking=false }
                }
            }, enabled=!loading && !marking) {
                Text(if (marking) "正在标记…" else "本页标为已读")
            } else if (current != null && current.items.isNotEmpty()) Text("本页已读", color=Mint)
        }
    }
    if (problem.isNotEmpty()) Text(problem, Modifier.padding(top=10.dp), color=MaterialTheme.colorScheme.error)
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=8.dp))
    if (current == null) return
    val next = current.next
    key(before, summary.latestId) {
        LazyColumn(Modifier.weight(1f), contentPadding=PaddingValues(vertical=12.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if (current.items.isEmpty()) item { Text("暂无用户反馈", Modifier.padding(16.dp)) }
            items(current.items, key={ it.id }) { FeedbackCard(it) }
        }
    }
    PageButtons(cursors.size, next != null, !loading && !marking) { target ->
        if (target < cursors.size) cursors=cursors.take(target)
        else if (target > cursors.size && next != null) cursors=cursors+next
    }
}

@Composable
private fun FeedbackCard(item: FeedbackItem) {
    Surface(Modifier.fillMaxWidth(), shape=RoundedCornerShape(18.dp),
        border=if (item.unread) BorderStroke(1.dp, Color(0xFFB3D9C2)) else null) {
        Column(Modifier.padding(16.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(item.category, Modifier.background(Mint, RoundedCornerShape(8.dp)).padding(horizontal=9.dp, vertical=4.dp),
                    style=MaterialTheme.typography.labelLarge, color=Green, fontWeight=FontWeight.SemiBold)
                Text("${item.platform}  ${item.version}", Modifier.weight(1f), style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                if (item.unread) Text("● 未读", color=Green, style=MaterialTheme.typography.labelMedium)
            }
            Text(item.content, style=MaterialTheme.typography.bodyLarge, color=Ink)
            Text(publishedTime.format(Instant.ofEpochSecond(item.created)), style=MaterialTheme.typography.bodySmall,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
