package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art

@Composable
internal fun ShareScreen(model: CampusModel, reader: String, initialPost: String? = null, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val board = remember(reader,initialPost) {
        ShareBoard(model.getApplication(), reader, scope).apply {
            selected = initialPost?.let { runCatching { java.util.UUID.fromString(it).toString() }.getOrNull() }
            if (initialPost != null && selected == null) error = "分享链接无效，请返回查看最新消息"
        }
    }
    LaunchedEffect(board) { board.selected?.let(board::open) }
    val colors = MaterialTheme.colorScheme
    val denied = board.denied
    val editing = board.draft != null
    val selected = board.selected
    val mine = board.mine.isNotEmpty()
    var search by remember(board) { mutableStateOf(false) }
    fun back() {
        if (board.busy && denied == null) return
        when {
            denied != null -> close()
            editing -> board.draft = null
            selected != null -> { board.selected = null; board.post = null }
            mine -> board.mine = ""
            search -> search = false
            else -> close()
        }
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().background(if (editing) colors.background else colors.surface)
        .safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            if (board.busy && (editing || selected != null && board.post == null)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            when {
                denied != null -> {
                    MintTopBar("好物分享", ::back)
                    Text(denied, Modifier.padding(16.dp))
                }
                editing -> {
                    MintTopBar(if (selected == null) "发布分享" else "编辑分享", ::back)
                    ShareEditor(board)
                }
                selected != null -> board.post?.let { key(it.id) { ShareDetail(board, it, ::back) } } ?: run {
                    MintTopBar("分享详情", ::back)
                    if (!board.busy) TextButton({ board.open(selected) }) { Text("重新加载") }
                }
                else -> {
                    val page = board.page
                    if (mine) {
                        MintTopBar("我的", ::back)
                        ShareTabs(shareMine, board.mine) { board.mine = it }
                    } else {
                        if (search) key(page) { ShareSearch(page, ::back) }
                        else Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                IconButton(::back, Modifier.mintPress()) {
                                    Box(Modifier.rotate(180f)) { Glyph(Art.mint_chevron_right, "返回", colors.onSurface, 23) }
                                }
                            }
                            ShareTabs(shareTabs, board.tab, Modifier.widthIn(max = 136.dp)) { board.tab = it }
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.End) {
                                IconButton({ search = true }, Modifier.mintPress()) {
                                    Glyph(Art.mint_search, "搜索", colors.onSurface, 21)
                                }
                                Text("我的", Modifier.mintPress().clickable {
                                    board.mine = "posts"
                                }.padding(horizontal = 5.dp, vertical = 12.dp), fontSize = 14.sp, maxLines = 1)
                            }
                        }
                        key(page) { ShareFilters(page) }
                    }
                    key(page) { ShareGrid(board, page, !mine) }
                }
            }
        }
    }
    if (denied == null) board.error?.let { message ->
        AlertDialog(onDismissRequest = { board.error = null }, text = { Text(message) },
            confirmButton = { TextButton({ board.error = null }) { Text("知道了") } })
    }
}

@Composable
private fun ShareSearch(page: SharePage, cancel: () -> Unit) {
    var query by remember(page.filter.q) { mutableStateOf(page.filter.q) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun search() {
        if (query.trim() != page.filter.q) page.reset(page.filter.copy(q = query.trim()))
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        SocialSearch(query, "搜索名称、位置或文案", Modifier.weight(1f).focusRequester(focus),
            { query = it.take(80) }, ::search)
        TextButton({ search(); cancel() }) { Text("搜索") }
    }
}

@Composable
internal fun ShareTabs(options: Map<String, String>, selected: String, modifier: Modifier = Modifier.fillMaxWidth(),
                       select: (String) -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.SpaceEvenly) {
        options.forEach { (key, label) ->
            val active = key == selected
            val width by animateDpAsState(if (active) 25.dp else 0.dp, label = "所选栏目")
            Column(Modifier.clip(RoundedCornerShape(12.dp)).mintPress().clickable { if (!active) select(key) }
                .semantics { this.selected = active }.padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
                    fontSize = 17.sp, color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.padding(top = 5.dp).size(width, 3.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
            }
        }
    }
}

@Composable
internal fun CategoryChips(values: List<String>, active: String, select: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        values.forEach { label -> SocialChoice(label, label == active) { select(label) } }
    }
}

@Composable
private fun ShareFilters(p: SharePage) {
    val f = p.filter
    var picking by remember { mutableStateOf(false) }
    val count = listOf(f.tried, f.sort != "latest", f.months != 0, f.priceType.isNotEmpty(),
        f.low != null || f.high != null).count { it }
    val names = remember(f.tab) {
        val short = mapOf("数码电子" to "数码", "学习用品" to "学习", "宿舍神器" to "宿舍", "服饰穿搭" to "穿搭",
            "生活日用" to "日用", "运动户外" to "运动", "校内食堂" to "食堂", "校园周边" to "周边", "外卖推荐" to "外卖",
            "奶茶甜品" to "甜品", "零食饮料" to "零食", "聚餐探店" to "探店")
        val categories = shareCategories.getValue(f.tab)
        val order = short.keys.filter { it in categories } + (categories - short.keys)
        listOf("" to "全部") + order.map { it to (short[it] ?: it) }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            names.forEach { (category, label) ->
                SocialChoice(label, f.category == category) {
                    if (category != f.category) p.reset(f.copy(category = category))
                }
            }
        }
        SocialFilter(count) { picking = true }
    }
    if (f != ShareFilter(f.tab, sort = f.sort)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (f.q.isEmpty()) "已筛选" else "搜索 · ${f.q}", Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton({ p.reset(ShareFilter(f.tab, sort = f.sort)) }) { Text("清除条件") }
        }
    }
    if (picking) ShareFilterSheet(f, { picking = false }) { p.reset(it); picking = false }
}

@Composable
private fun ShareFilterSheet(f: ShareFilter, close: () -> Unit, apply: (ShareFilter) -> Unit) {
    var next by remember { mutableStateOf(f) }
    var low by remember { mutableStateOf(f.low?.let(::sharePrice).orEmpty()) }
    var high by remember { mutableStateOf(f.high?.let(::sharePrice).orEmpty()) }
    val valid = validShareRange(low, high)
    SocialSheet("筛选", close, actions = {
        FilledTonalButton({
            next = ShareFilter(f.tab)
            low = ""
            high = ""
        }, Modifier.weight(1f).mintPress()) { Text("重置") }
        Button({ apply(next.copy(low = shareCents(low), high = shareCents(high))) },
            Modifier.weight(1.6f).mintPress(), enabled = valid) { Text("确定") }
    }) {
        Text("排序", fontWeight = FontWeight.SemiBold)
        FlowRow {
            shareSorts.forEach { (key, label) ->
                SocialChoice(label, next.sort == key) { next = next.copy(sort = key) }
            }
        }
        Text("价格区间（元）", fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            OutlinedTextField(low, { low = it }, Modifier.weight(1f), label = { Text("最低价") },
                shape = marketRound, singleLine = true, keyboardOptions = keyboard)
            OutlinedTextField(high, { high = it }, Modifier.weight(1f), label = { Text("最高价") },
                shape = marketRound, singleLine = true, keyboardOptions = keyboard)
        }
        if (!valid) Text("价格精确到分，最低价不得超过最高价", color = MaterialTheme.colorScheme.error)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf("", "", "10", "20", "50", "100", "200", "500", "").zipWithNext().forEach { (min, max) ->
                val label = when {
                    min.isEmpty() && max.isEmpty() -> "不限"
                    min.isEmpty() -> "${max}以内"
                    max.isEmpty() -> "${min}以上"
                    else -> "$min～$max"
                }
                SocialChoice(label, low == min && high == max) { low = min; high = max }
            }
        }
        if (f.tab == "food") {
            val types = mapOf("" to "全部") + priceTypes
            CategoryChips(types.values.toList(), types.getValue(next.priceType)) { choice ->
                next = next.copy(priceType = types.entries.first { it.value == choice }.key)
            }
        }
        Text("发布时间", fontWeight = FontWeight.SemiBold)
        FlowRow {
            shareTimes.forEach { (months, label) ->
                SocialChoice(label, next.months == months) { next = next.copy(months = months) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("只看亲测", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Switch(next.tried, { next = next.copy(tried = it) })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareGrid(board: ShareBoard, p: SharePage, publish: Boolean) {
    val grid = p.grid
    LaunchedEffect(p, grid) {
        if (p.error == null) board.fetch(p,refresh = true)
    }
    Box(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        PullToRefreshBox(p.job != null && !p.previewing && p.rows.isEmpty(), { board.fetch(p,refresh = true) }, Modifier.fillMaxSize()) {
            LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(2), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(top = 8.dp, bottom = 100.dp), verticalItemSpacing = 10.dp,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(p.rows, key = { it.id }) { item ->
                    val d = item.draft
                    Column(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(14.dp))
                        .clickable { board.open(item.id) }) {
                        if (p.previewing) Spacer(Modifier.fillMaxWidth().aspectRatio(1f))
                        else SharePhoto(board, d.photos.first(), Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)))
                        Column(Modifier.padding(horizontal = 4.dp).padding(top = 8.dp)) {
                            Text(d.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                                lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
                            PriceLabel(item.price, if (d.tried) "亲测" else "")
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AuthorName(item.author, Modifier.weight(1f))
                                ShareReaction(Art.mint_heart, "点赞", item.likes, item.liked, !board.busy && !p.previewing, small = true) {
                                    board.react(item, true)
                                }
                            }
                        }
                    }
                }
                item(span = StaggeredGridItemSpan.FullLine) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        when {
                            p.error != null -> {
                                Text(p.error.orEmpty())
                                TextButton({ board.fetch(p,refresh = true) }) { Text("重试") }
                            }
                            p.job != null && !p.previewing && p.rows.isEmpty() -> MintPlaceholder(photos = true)
                            p.job != null && (!p.previewing || p.rows.isNotEmpty()) -> Unit
                            p.more && !p.previewing -> LaunchedEffect(p.rows.size) { board.fetch(p) }
                            p.rows.isEmpty() -> {
                                Text(if (publish) "没有符合条件的分享" else "这里还没有分享")
                                if (publish) TextButton({ p.reset(ShareFilter(p.filter.tab, sort = p.filter.sort)) }) {
                                    Text("清除筛选")
                                }
                            }
                            else -> Text("已到末尾", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (publish) FloatingActionButton({
            if (!board.busy) board.draft = ShareDraft(tab = board.tab)
        }, Modifier.align(Alignment.BottomEnd).padding(12.dp).mintPress(), shape = CircleShape, containerColor = MaterialTheme.colorScheme.primary) {
            Glyph(Art.mint_plus, "发布分享", MaterialTheme.colorScheme.onPrimary, 24)
        }
    }
}

@Composable
internal fun AuthorName(author: String, modifier: Modifier, large: Boolean = false) {
    val (badge, ink) = when (Math.floorMod(author.hashCode(), 4)) {
        0 -> Color(0xffffdcd7) to Color(0xff973e39)
        1 -> Color(0xffd8eaff) to Color(0xff316798)
        2 -> Color(0xffffebc7) to Color(0xff955416)
        else -> Color(0xffd4f6ec) to Color(0xff08765f)
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(if (large) 32.dp else 21.dp).background(badge, CircleShape), contentAlignment = Alignment.Center) {
            Text(author.take(1), fontSize = if (large) 14.sp else 11.sp, lineHeight = 16.sp,
                fontWeight = FontWeight.Bold, color = ink, maxLines = 1)
        }
        Text(author, Modifier.padding(start = if (large) 8.dp else 4.dp), fontSize = if (large) 15.sp else 12.sp,
            fontWeight = if (large) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
