package cn.youpu.campus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val feedShape = RoundedCornerShape(18.dp)

private suspend fun <T> CampusModel.cachedFeed(path: String, read: (JSONObject) -> T): T? {
    if (reader == null || reader == GUEST || reader == previewOwner) return null
    val value = feedPreview(path) ?: return null
    return try { read(value) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
}

private fun message(e: Exception): String {
    if (e is CancellationException) throw e
    if (e is java.time.format.DateTimeParseException || e is org.json.JSONException)
        return "资讯数据格式异常，请稍后刷新。"
    return when ((e as? ApiError)?.status) {
        401 -> "请登录或重新验证账号"
        403 -> "仅限本校学生查看，请先关联教务身份"
        404 -> "这条信息已失效或不再公开"
        400 -> "请检查日期或筛选条件"
        else -> "暂时无法加载，请检查网络后重试"
    }
}

@Composable
private fun Feedback(text: String, retry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (retry != null) TextButton(retry) { Text("重试") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeedScreen(model: CampusModel, site: String, initialArticle: String? = null, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val jobs = site == "employment"
    val owner = model.reader
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val preferences = remember(context, jobs) {
        if (jobs) context.getSharedPreferences("job-tabs", Context.MODE_PRIVATE) else null
    }
    var tabs by remember(site, owner) {
        mutableStateOf(if (jobs) jobTabs(owner?.let { preferences?.getString(it, null) })
            else listOf("") + channels.keys.take(4))
    }
    var sorting by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    var filter by remember { mutableStateOf(FeedFilter(site)) }
    var search by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember(initialArticle) { mutableStateOf(initialArticle) }
    var term by remember { mutableStateOf("") }
    var seen by remember { mutableStateOf(emptyMap<String, Int>()) }
    var status by remember { mutableStateOf(emptyMap<String, String>()) }
    var checked by remember { mutableStateOf(emptyMap<String, String>()) }
    var marking by remember { mutableStateOf(false) }
    var rows by remember(filter) { mutableStateOf(emptyList<Article>()) }
    var cursor by remember(filter) { mutableStateOf<String?>(null) }
    var loading by remember(filter) { mutableStateOf(true) }
    var cacheChecked by remember(filter) { mutableStateOf(false) }
    var hasPreview by remember(filter) { mutableStateOf(false) }
    var error by remember(filter) { mutableStateOf<String?>(null) }
    var next by remember(filter) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var now by remember { mutableStateOf(Instant.now()) }
    val notices = mapOf("disabled" to "未启用", "pending" to "待采集", "refreshing" to "更新中",
        "failed" to "更新失败，显示上次内容", "stale" to "超过两天未更新", "expired" to "数据已过期")
    fun reload() { next = null; refresh++ }
    OnLiveUpdate(model.live, "campus") {
        // 不打断详情阅读、分页或批量标记。回到列表顶部再重新核对筛选结果。
        snapshotFlow {
            selected == null && !loading && !marking && !list.isScrollInProgress && !list.canScrollBackward
        }.first { it }
        reload()
    }
    fun back() { if (selected != null) selected = null else close() }
    BackHandler { back() }
    LaunchedEffect(filter) {
        while (true) {
            delay(60000)
            val current = Instant.now()
            if (now.atZone(beijing).toLocalDate() != current.atZone(beijing).toLocalDate()) {
                rows = emptyList()
                selected = null
                reload()
            }
            now = current
        }
    }
    LaunchedEffect(owner) {
        if (owner != null) {
            seen = model.readStore.update(owner, "rolling")
            term = "rolling"
        }
    }
    fun showStatus(page: JSONObject) {
        val items = page.getJSONObject("sources").items()
        status = items.associate { it.getString("channel") to it.getString("state") }
        checked = items.mapNotNull { item ->
            item.optional("checkedAt")?.let { time ->
                item.getString("channel") to parseApiInstant(time).atZone(beijing)
                    .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
            }
        }.toMap()
    }
    LaunchedEffect(filter) { list.scrollToItem(0) }
    val previous = remember(filter,refresh,next) { if (next == null) emptyList() else rows }
    LaunchedEffect(filter, refresh, next, retry) {
        val after = next
        loading = true
        error = null
        try {
            hasPreview = false
            val path = "articles?" + filter.query(after)
            if (rows.isEmpty() || after != null) {
                model.cachedFeed(path) { it.items().map(::Article) }?.let { preview ->
                    hasPreview = true
                    rows = (previous + preview).distinctBy { it.id }
                }
            }
            cacheChecked = true
            if (filter.q.isNotBlank()) delay(300)
            val page = model.feed(path)
            if (after == null) showStatus(page)
            val result = withContext(Dispatchers.Default) { page.items().map(::Article) }
            rows = reuseArticles(rows,(previous + result).distinctBy { it.id })
            cursor = page.optional("nextCursor")
        } catch (e: Exception) {
            error = message(e)
            if (e is ApiError && e.status in listOf(401,403,404)) {
                rows = emptyList()
                status = emptyMap()
                checked = emptyMap()
            } else if (!hasPreview) rows = previous
        } finally { if (isActive) loading = false }
    }
    val visible = if (filter.activeOnly) rows.filter { it.until == null || it.until > now } else rows
    val warnings = (if (filter.channel.isEmpty()) tabs.filter { it.isNotEmpty() } else listOf(filter.channel)).mapNotNull { key ->
        notices[status[key]]?.let { notice ->
            channels[key] + " · " + notice + checked[key]?.let { "（上次更新 $it）" }.orEmpty()
        }
    }
    Column(Modifier.fillMaxSize().background(if (selected == null) colors.background else colors.surface)
        .safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().mintEnter(selected.orEmpty())) page@{
            selected?.let { id ->
                FeedDetail(model, id, now, term, ::back) { article ->
                    if (owner != null && term.isNotBlank()) {
                        seen = model.readStore.update(owner, term, mapOf(article.id to article.revision))
                    }
                }
                return@page
            }
            MintTopBar(if (jobs) "校招信息" else "校园资讯", close) {
                IconButton({ search = !search; if (!search) filter = filter.copy(q = "") }, Modifier.mintPress()) {
                    Glyph(if (search) Art.mint_x else Art.mint_search, if (search) "关闭搜索" else "搜索", colors.onSurface)
                }
                val count = listOf(filter.publisher, filter.degree, filter.major, filter.from, filter.to).count { it.isNotEmpty() }
                SocialFilter(count) { filters = true }
            }
            if (search) SocialSearch(filter.q, if (jobs) "搜索企业、岗位或专业" else "搜索标题或发布单位",
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), { filter = filter.copy(q = it.take(128)) })
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).clip(CircleShape)
                .background(colors.surface.copy(.9f)).horizontalScroll(rememberScrollState())
                .padding(horizontal = 5.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for (key in tabs) {
                    SocialChoice(channels[key] ?: "全部", filter.channel == key) { filter = filter.copy(channel = key) }
                }
            }
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                if (jobs) {
                    Row(Modifier.clickable { filter = filter.copy(activeOnly = !filter.activeOnly) },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(filter.activeOnly, null)
                        Text(" 仅看有效", fontSize = 14.sp)
                    }
                } else Text("本学期 · 最新发布", color = colors.onSurfaceVariant, fontSize = 13.sp)
                if (jobs) TextButton({ sorting = true }) { Text("栏目排序") }
                TextButton(enabled = owner != null && term.isNotBlank() && !marking && !loading && rows.isNotEmpty(),
                    onClick = {
                        val query = filter.query()
                        scope.launch {
                            marking = true
                            try {
                                val keys = model.feed("article-versions?$query").items()
                                    .associate { it.getString("id") to it.getInt("revision") }
                                seen = model.readStore.update(requireNotNull(owner), term, keys)
                                Toast.makeText(context, "已标记 " + keys.size + " 条", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) { Toast.makeText(context, message(e), Toast.LENGTH_SHORT).show() }
                            finally { marking = false }
                        }
                    }) { Text("全部已读") }
            }
            PullToRefreshBox(loading && cacheChecked && !hasPreview && rows.isEmpty() && next == null, ::reload, Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(14.dp, 4.dp, 14.dp, 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val last = checked[filter.channel]
                    if (last != null && warnings.isEmpty()) item {
                        Text("上次更新 $last", color = colors.onSurfaceVariant, fontSize = 13.sp)
                    }
                    if (warnings.isNotEmpty()) item { Text(warnings.joinToString("　"), color = colors.onSurfaceVariant, fontSize = 13.sp) }
                    items(visible, key = { it.id }) { article ->
                        ArticleCard(article, now, isRead(seen[article.id], article.revision)) { selected = article.id }
                    }
                    when {
                        error != null -> item { Feedback(error.orEmpty()) { retry++ } }
                        loading && !hasPreview -> item { if (next != null && rows == previous) LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        !loading && cursor != null -> item { LaunchedEffect(cursor) { next = cursor } }
                        visible.isEmpty() && warnings.isEmpty() -> item {
                            Feedback(when {
                                status[filter.channel] == "empty" -> "这个栏目暂时没有发布内容"
                                filter.activeOnly -> "暂无符合条件的机会，可关闭「仅看有效」查看往期信息"
                                else -> "暂无符合条件的信息"
                            })
                        }
                        !loading && visible.isNotEmpty() -> item { Feedback("已显示全部结果") }
                    }
                }
            }
        }
    }
    if (filters) Filters(model, filter, { filters = false }) { filter = it; filters = false }
    if (sorting) TabOrder("校招栏目排序", tabs, jobTabs(null), { channels[it] ?: "全部" }, { sorting = false }) { order ->
        tabs = order
        if (owner != null) preferences?.edit()?.putString(owner, order.joinToString(","))?.apply()
        sorting = false
    }
}

@Composable
internal fun TabOrder(title: String, current: List<String>, defaults: List<String>, label: (String) -> String,
                      cancel: () -> Unit, save: (List<String>) -> Unit) {
    var draft by remember { mutableStateOf(current) }
    SocialSheet(title, cancel, actions = {
        FilledTonalButton({ draft = defaults }, Modifier.weight(1f).mintPress()) { Text("恢复默认") }
        Button({ save(draft) }, Modifier.weight(1.5f).mintPress()) { Text("保存") }
    }) {
        draft.forEachIndexed { index, key ->
            val name = label(key)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((index + 1).toString(), Modifier.width(26.dp), color = MaterialTheme.colorScheme.primary)
                Text(name, Modifier.weight(1f), fontSize = 16.sp)
                for (step in listOf(-1, 1)) {
                    val target = index + step
                    val up = step < 0
                    IconButton(onClick = { draft = moveJobTab(draft, index, target) },
                        enabled = target in draft.indices) {
                        Box(Modifier.rotate(if (up) -90f else 90f)) {
                            Glyph(Art.ic_chevron_right, (if (up) "上移" else "下移") + name, LocalContentColor.current)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArticleCard(a: Article, now: Instant, read: Boolean, open: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val label = deadlineLabel(a.until, a.channel == "fair", now)
    Surface(onClick = open, shape = feedShape, color = c.surface, modifier = Modifier.fillMaxWidth().mintPress()
        .semantics { stateDescription = if (read) "已读" else "未读" }) {
        Column(Modifier.padding(horizontal = 15.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!read) Box(Modifier.padding(end = 6.dp).size(7.dp).background(c.primary, CircleShape))
                    Text(channels[a.channel].orEmpty(), color = c.primary, style = MaterialTheme.typography.labelLarge)
                }
                Text(a.date.format(DateTimeFormatter.ofPattern("MM-dd")), color = c.onSurfaceVariant, fontSize = 13.sp)
                if (label != null) Text(label, Modifier.background(c.primaryContainer, CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                    color = if (label.startsWith("已")) c.onSurfaceVariant else c.onPrimaryContainer, fontSize = 13.sp)
            }
            Text(a.title, fontSize = 17.sp, lineHeight = 25.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = if (read) c.onSurfaceVariant else c.onSurface, fontWeight = if (read) FontWeight.Normal else FontWeight.SemiBold)
            val snippet = remember(a) { listOfNotNull(a.publisher?.takeIf { it != a.title && it.isNotBlank() },
                a.preview().takeIf { it.isNotBlank() }).joinToString("  ·  ") }
            snippet.takeIf { it.isNotBlank() }?.let {
                Text(it, color = c.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun FeedDetail(model: CampusModel, id: String, now: Instant, term: String, close: () -> Unit, mark: suspend (Article) -> Unit) {
    val c = MaterialTheme.colorScheme
    var data by remember(id) { mutableStateOf<Article?>(null) }
    var verified by remember(id) { mutableStateOf<Article?>(null) }
    var checked by remember(id) { mutableStateOf(false) }
    var failure by remember(id) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    OnLiveUpdate(model.live, "campus") { retry++ }
    fun open(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure {
            Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(id, retry) {
        failure = null
        val path = "articles/$id"
        try {
            if (data == null) data = model.cachedFeed(path,::Article)
            checked = true
            val fresh = Article(model.feed(path))
            data = data?.takeIf { it.sameContent(fresh) } ?: fresh
            verified = data
        }
        catch (e: Exception) {
            failure = message(e)
            data = null
            verified = null
        }
    }
    val a = data
    LaunchedEffect(verified, model.reader, term) {
        val confirmed = verified ?: return@LaunchedEffect
        try { mark(confirmed) } catch (e: Exception) {
            if (e is CancellationException) throw e
            Toast.makeText(context, "未能保存已读状态", Toast.LENGTH_SHORT).show()
        }
    }
    MintTopBar(channels[a?.channel] ?: "信息详情", close) {
        if (a != null && verified != null && (a.channel == "notice" || !a.body.isNullOrBlank()) && validArticleLink(a.link)) {
            TextButton({ open(a.link) }) { Text("查看原文") }
        }
    }
    if (a == null) {
        if (failure != null) Feedback(failure.orEmpty()) { retry++ }
        else if (checked) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val paragraphs = remember(a.body) { a.body.orEmpty().lines().filter { it.isNotBlank() } }
    val large = LocalDensity.current.fontScale >= 1.25f
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 48.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(a.title, fontWeight = FontWeight.Bold, fontSize = 23.sp, lineHeight = 33.sp)
                Text(listOfNotNull(a.publisher, if (a.channel in channels.keys.take(4)) "今日工大" else "哈工大就业网",
                    a.date.toString()).joinToString("  ·  "), fontSize = 14.sp, color = c.onSurfaceVariant)
                deadlineLabel(a.until, a.channel == "fair", now)?.let { Text(it, color = c.primary, fontWeight = FontWeight.Bold) }
                if (a.channel != "notice" && a.facts.keys.any { it in factNames }) {
                    Column(Modifier.fillMaxWidth().background(c.background, feedShape).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for ((key, name) in factNames) a.facts[key]?.let { value ->
                            if (large) Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(name, color = c.primary, style = MaterialTheme.typography.labelLarge)
                                Text(value, style = MaterialTheme.typography.bodyLarge)
                            } else Row {
                                Text(name, Modifier.width(86.dp), fontSize = 14.sp, color = c.onSurfaceVariant)
                                Text(value, lineHeight = 23.sp, fontSize = 15.sp)
                            }
                        }
                    }
                }
                a.facts["meetingUrl"]?.takeIf { verified != null && it.startsWith("https://") }?.let { url ->
                    OutlinedButton({ open(url) }, Modifier.fillMaxWidth()) { Text("打开线上参会入口") }
                }
                if (paragraphs.isNotEmpty()) {
                    HorizontalDivider(color = c.outlineVariant)
                } else if (a.channel == "notice") {
                    Text("暂无可显示的正文，请查看原文。", color = c.onSurfaceVariant)
                } else {
                    a.summary?.takeIf { it != a.title && it !in a.facts.values }?.let {
                        Text("内容摘要", color = c.primary, fontWeight = FontWeight.Bold)
                        Text(it, lineHeight = 26.sp)
                    }
                }
            }
        }
        items(paragraphs) { paragraph ->
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(paragraph, fontSize = 17.sp, lineHeight = 30.sp)
            }
        }
        if (verified != null && validArticleLink(a.link)) item {
            FilledTonalButton({ open(a.link) }, Modifier.fillMaxWidth().mintPress()) {
                Text("查看原文及附件  ")
                Glyph(Art.mint_arrow_up_right, size = 17)
            }
        }
    }
}

@Composable
private fun Filters(model: CampusModel, current: FeedFilter, cancel: () -> Unit, apply: (FeedFilter) -> Unit) {
    var value by remember { mutableStateOf(current) }
    var error by remember { mutableStateOf(false) }
    var choosingMajor by remember { mutableStateOf(false) }
    var degrees by remember { mutableStateOf(emptyList<String>()) }
    var majors by remember { mutableStateOf(emptyList<String>()) }
    var loading by remember { mutableStateOf(current.site == "employment") }
    var checked by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(current.site) {
        if (current.site != "employment") return@LaunchedEffect
        try {
            fun names(options: JSONObject): Pair<List<String>,List<String>> {
                fun read(key: String) = options.getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
                return read("degrees") to read("majors")
            }
            val preview = model.cachedFeed("job-options",::names)
            checked = true
            loading = preview == null
            if (preview != null) { degrees = preview.first; majors = preview.second }
            val fresh = names(model.feed("job-options"))
            degrees = fresh.first
            majors = fresh.second
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            degrees = emptyList()
            majors = emptyList()
            failed = true
        } finally { loading = false }
    }
    if (choosingMajor) {
        MajorPicker(majors, value.major, { choosingMajor = false }) {
            value = value.copy(major = it)
            choosingMajor = false
        }
        return
    }
    SocialSheet("筛选信息", cancel, actions = {
        FilledTonalButton({ value = value.resetConditions(); error = false }, Modifier.weight(1f).mintPress()) { Text("重置条件") }
        Button({
            error = runCatching {
                val start = value.from.takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }
                val end = value.to.takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }
                require(start == null || end == null || start <= end)
            }.isFailure
            if (!error) apply(value)
        }, Modifier.weight(1.5f).mintPress()) { Text("应用") }
    }) {
        if (current.site == "employment") {
            Text("学历", fontWeight = FontWeight.SemiBold)
            if (loading && checked) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) Text("选项加载失败，可重新打开筛选或输入专业关键词。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (degree in (listOf("") + degrees + value.degree).distinct()) {
                    SocialChoice(degree.ifEmpty { "不限" }, value.degree == degree) { value = value.copy(degree = degree) }
                }
            }
            OutlinedButton({ choosingMajor = true }, Modifier.fillMaxWidth(), enabled = !loading) {
                Text("专业", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(12.dp))
                Text(value.major.ifEmpty { "不限" }, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Glyph(Art.ic_chevron_right, "选择专业", LocalContentColor.current)
            }
            Text("招聘未注明学历或专业时，该项按符合处理。", style = MaterialTheme.typography.bodySmall)
        }
        OutlinedTextField(value.publisher, { value = value.copy(publisher = it.take(128)) },
            label = { Text(if (current.site == "today") "发布单位" else "招聘单位") }, singleLine = true)
        OutlinedTextField(value.from, { value = value.copy(from = it.trim()) },
            label = { Text("发布起始日期") }, placeholder = { Text("年-月-日") }, singleLine = true)
        OutlinedTextField(value.to, { value = value.copy(to = it.trim()) },
            label = { Text("发布结束日期") }, placeholder = { Text("年-月-日") }, singleLine = true)
        if (error) Text("请输入正确的日期范围，例如 2026-12-01", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun MajorPicker(majors: List<String>, current: String, cancel: () -> Unit, select: (String) -> Unit) {
    var input by remember { mutableStateOf(current) }
    val keyword = input.trim()
    SocialSheet("选择专业", cancel, actions = {
        Button({ select(keyword) }, Modifier.fillMaxWidth().mintPress(), enabled = keyword.isNotEmpty()) { Text("使用关键词") }
    }) {
        OutlinedTextField(input, { input = it.take(128) }, label = { Text("专业名称或关键词") }, singleLine = true)
        TextButton({ select("") }) { Text("不限专业") }
        val matches = majors.filter { it.contains(keyword, ignoreCase = true) }
        when {
            matches.isEmpty() -> Text("暂无对应选项，可直接使用关键词。")
            else -> LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(matches) { name ->
                    Text(name, Modifier.fillMaxWidth().mintPress().clickable { select(name) }.padding(vertical = 14.dp),
                        color = if (name == current) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
            }
        }
    }
}
