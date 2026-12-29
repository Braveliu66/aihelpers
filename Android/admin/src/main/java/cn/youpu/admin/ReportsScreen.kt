package cn.youpu.admin

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant

@Composable
internal fun ColumnScope.ReportsScreen(token: String, summary: ReportSummary, refresh: Int,
                                       denied: suspend (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf("") }
    var page by remember(kind) { mutableIntStateOf(1) }
    val path = reportsPath(kind, page)
    var reload by remember { mutableIntStateOf(0) }
    var rows by remember(path, summary, refresh, reload) { mutableStateOf<List<Report>?>(null) }
    var total by remember { mutableIntStateOf(0) }
    var reviewing by remember(path, refresh) { mutableStateOf<Report?>(null) }
    var removing by remember(path, refresh) { mutableStateOf<PublishedPost?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(path, refresh) { mutableStateOf("") }
    var problem by remember(path, summary, refresh, reload) { mutableStateOf("") }

    fun close() { reviewing=null; removing=null }
    fun stale() {
        close()
        message="举报或帖子已变更，请核对最新列表。"
        reload++
    }
    LaunchedEffect(path, summary, refresh, reload) {
        try {
            val result = request(path, token)
            ensureActive()
            val fresh = result.getJSONArray("items").rows().map(::Report)
            total = result.getInt("total")
            if (page > 1 && fresh.isEmpty()) {
                page=((total+19)/20).coerceIn(1, page-1)
                return@LaunchedEffect
            }
            if (!busy && (reviewing?.let { old -> fresh.none { it.item.key == old.item.key } } == true ||
                removing?.let { old -> fresh.none { it.post?.item?.key == old.item.key } } == true)) {
                close()
                message="举报或帖子已更新，请重新核对。"
            }
            rows=fresh
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            ensureActive()
            close()
            when (val status = (e as? ResponseError)?.status) {
                401, 403 -> denied(status)
                else -> problem="无法读取举报，请刷新重试。"
            }
        }
    }
    fun act(success: String, action: suspend () -> Unit) {
        if (busy) return
        busy=true
        scope.launch {
            try {
                action()
                message=success
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureActive()
                when (val status=(e as? ResponseError)?.status) {
                    401, 403 -> { denied(status); return@launch }
                    409 -> { stale(); return@launch }
                    else -> message="未能确认处理结果，请核对最新列表。"
                }
            } finally { busy=false; close() }
            reload++
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom=6.dp),
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        (mapOf("" to "全部") + reportKinds).forEach { (key, label) ->
            FilterChip(kind == key, { kind=key }, { Text(label) })
        }
    }
    if (message.isNotEmpty()) Text(message, Modifier.padding(vertical=8.dp), color=Ink)
    val visible = rows
    if (problem.isNotEmpty()) Text(problem, color=MaterialTheme.colorScheme.error)
    else if (visible == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else {
        key(path) {
            LazyColumn(Modifier.weight(1f), contentPadding=PaddingValues(bottom=12.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if (visible.isEmpty()) item { Text("暂无待处理的举报或申诉", Modifier.padding(16.dp)) }
                items(visible, key={ it.item.key }) { report ->
                    val post = report.post
                    Surface(shape=RoundedCornerShape(18.dp)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                val type = if (report.isAppeal) "申诉" else "举报"
                                Text("${reportKinds[report.item.kind]} · $type", Modifier.weight(1f), color=Green,
                                    style=MaterialTheme.typography.labelLarge)
                                val time = report.item.created
                                Text(if (time > 0) publishedTime.format(Instant.ofEpochSecond(time)) else "时间未知",
                                    style=MaterialTheme.typography.bodySmall)
                            }
                            Text(report.title, style=MaterialTheme.typography.titleMedium, fontWeight=FontWeight.SemiBold)
                            Text("举报原因　${report.reason}")
                            if (post != null) Text("关联帖子　${post.title}\n${post.summary}",
                                style=MaterialTheme.typography.bodyMedium, color=MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.End) {
                                if (post != null) TextButton({ removing=post }, enabled=!busy) {
                                    Text("删除帖子", color=MaterialTheme.colorScheme.error)
                                }
                                FilledTonalButton({ reviewing=report }, enabled=!busy) {
                                    Text(if (report.isAppeal) "处理申诉" else "处理举报")
                                }
                            }
                        }
                    }
                }
            }
        }
        PageButtons(page, total > page*20, !busy) { page=it }
    }
    removing?.let { post ->
        ConfirmRemoval(post, busy, ::close) { reason ->
            act("帖子已下架，请单独核对举报处理状态。") {
                post.remove(reason) { endpoint, body -> request(endpoint, token, body) }
            }
        }
    }
    reviewing?.let { report ->
        ReviewReport(report, token, busy, ::close, ::stale, denied) { body ->
            act("已结案。") { check(request("reports/resolve", token, body).getBoolean("ok")) }
        }
    }
}

@Composable
private fun ReviewReport(selected: Report, token: String, busy: Boolean, close: () -> Unit,
                         stale: () -> Unit, denied: suspend (Int) -> Unit, resolve: (JSONObject) -> Unit) {
    var detail by remember(selected) { mutableStateOf(selected.takeUnless { it.friendship }) }
    var problem by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(selected) {
        if (!selected.friendship) return@LaunchedEffect
        try {
            val result = request(selected.detailPath(), token)
            ensureActive()
            detail=selected.detail(result)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            ensureActive()
            when (val status=(e as? ResponseError)?.status) {
                401, 403 -> denied(status)
                409 -> stale()
                else -> problem="无法核对举报详情，请关闭后重试。"
            }
        }
    }
    val report = detail
    val valid = report != null && validRemovalReason(reason) && (!report.friendship || validRemovalReason(reply))
    AlertDialog(onDismissRequest={ if (!busy) close() },
        title={ Text(when { confirm -> "确认结案？"; selected.isAppeal -> "处理交友申诉"; else -> "处理举报" }) },
        text={
            key(confirm) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(selected.title, fontWeight=FontWeight.SemiBold)
                    when {
                        problem.isNotEmpty() -> Text(problem, color=MaterialTheme.colorScheme.error)
                        report == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        confirm -> {
                            Text("内部原因　${reason.trim()}")
                            if (report.friendship) Text("用户可见的回复\n${reply.trim()}", color=Green)
                            Text("结案不会自动下架帖子或封禁账号。", style=MaterialTheme.typography.bodySmall)
                        }
                        else -> {
                            Text("举报原因　${report.reason}")
                            report.evidence?.let { Text("举报证据\n$it") }
                            report.appeal?.let { Text("申诉内容\n$it") }
                            report.reply?.let { Text("前次回复\n$it") }
                            ReportField("内部处理原因", reason) { reason=it }
                            if (report.friendship) ReportField("回复（用户可见）", reply) { reply=it }
                        }
                    }
                }
            }
        },
        dismissButton={ TextButton({ if (confirm) confirm=false else close() }, enabled=!busy) {
            Text(if (confirm) "返回修改" else "取消")
        } },
        confirmButton={ TextButton({
            if (confirm && report != null) resolve(report.resolution(reason,reply)) else confirm=true
        }, enabled=!busy && valid) { Text(when { busy -> "正在提交…"; confirm -> "确认结案"; else -> "核对处理" }) } })
}

@Composable
private fun ReportField(label: String, value: String, change: (String) -> Unit) {
    val trimmed = value.trim()
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), minLines=2, maxLines=5, label={ Text(label) },
        isError=trimmed.isNotEmpty() && !validRemovalReason(trimmed),
        supportingText={ Text("必填　${trimmed.codePointCount(0, trimmed.length)} / 150") })
}
