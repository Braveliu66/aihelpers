package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art
import org.json.JSONObject

internal val marketRound = RoundedCornerShape(18.dp)
internal val marketGap = Arrangement.spacedBy(10.dp)
internal fun marketOp(op: String, vararg fields: Pair<String, Any>) =
    JSONObject().put("op", op).apply { fields.forEach { (k, v) -> put(k, v) } }

internal class MarketPages(val market: MarketState, val exit: () -> Unit) {
    private val stack = mutableStateListOf("browse")
    val page get() = stack.last()
    var grid = androidx.compose.foundation.lazy.grid.LazyGridState()
    var filter by mutableStateOf(MarketFilter())
    var tab by mutableIntStateOf(0)
    var expanded by mutableStateOf<String?>(null)
    var showEnded by mutableStateOf(false)
    var report by mutableStateOf<Pair<String, String>?>(null)
    var removal by mutableStateOf<Pair<String, String>?>(null)
    var info by mutableStateOf("")
    val unread get() = market.threads.filter { it.visible && it.state != "closed" }.sumOf { it.unread }
    fun go(to: String) {
        if (to in stack) while (page != to) stack.removeAt(stack.lastIndex)
        else stack.add(to)
    }
    fun back() {
        if (stack.size == 1) exit() else stack.removeAt(stack.lastIndex)
    }
    fun browse(scope: String) {
        go("browse")
        filter = MarketFilter()
        grid = androidx.compose.foundation.lazy.grid.LazyGridState()
        market.select(scope)
    }
}

@Composable
internal fun MarketTop(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    MintTopBar(title, back, actions)
}

@Composable
internal fun MarketMenus(label: String, choices: List<String>, pick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }, Modifier.mintPress()) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(open, { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(text = { Text(choice) }, onClick = { open = false; pick(choice) })
            }
        }
    }
}

@Composable
internal fun MarketPanel(modifier: Modifier = Modifier, body: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = marketRound) {
        Column(Modifier.padding(14.dp), verticalArrangement = marketGap, content = body)
    }
}

@Composable
internal fun MarketDialogError(market: MarketState) {
    if (market.error.isNotBlank()) Text(market.error, color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun MarketField(label: String, text: String, limit: Int, modifier: Modifier = Modifier,
    numeric: Boolean = false, lines: Int = 1, set: (String) -> Unit) {
    OutlinedTextField(text, { if (it.length <= limit) set(it) }, modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp), label = { Text(label) }, singleLine = lines == 1, maxLines = lines,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text))
}

@Composable
internal fun MarketScreen(model: CampusModel, initialThread: String? = null, close: () -> Unit) {
    val market = rememberMarket(model)
    val pages = remember(market, initialThread) {
        MarketPages(market, close).apply {
            if (initialThread != null) {
                go("inbox")
                go("chat/$initialThread")
            }
        }
    }
    BackHandler { pages.back() }
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(colors.background)
        .safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 12.dp).mintEnter(pages.page)) {
            if (market.busy && !market.previewing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (market.error.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(market.error, Modifier.weight(1f), color = colors.error)
                if (market.canRetry) TextButton({ market.retry() }) { Text("重试") }
                TextButton({ market.dismissError() }) { Text("关闭") }
            }
            key(pages.page) {
                when (pages.page.substringBefore('/')) {
                    "browse" -> MarketBrowse(pages)
                    "publish" -> MarketPublish(pages)
                    "mine" -> MarketMine(pages)
                    "item" -> MarketDetails(pages, pages.page.substringAfter('/'))
                    "inbox" -> MarketInbox(pages)
                    "chat" -> MarketChat(pages, pages.page.substringAfter('/'))
                    "relations" -> MarketRelations(pages)
                }
            }
        }
    }
    if (pages.info.isNotEmpty()) AlertDialog({ pages.info = "" },
        title = { Text("闲置集市") }, text = { Text(pages.info) },
        confirmButton = { TextButton({ pages.info = "" }) { Text("知道了") } })
    pages.removal?.let { (id, op) ->
        val action = if (op == "sold") "标记售出" else "下架"
        AlertDialog({ pages.removal = null }, title = { Text("确认$action？") },
            text = {
                Column {
                    Text("商品和图片将删除，聊天保留。此操作无法撤销。")
                    MarketDialogError(market)
                }
            },
            dismissButton = { TextButton({ pages.removal = null }) { Text("取消") } },
            confirmButton = { Button({
                market.action(marketOp(op, "item" to id)) {
                    pages.removal = null
                    if (pages.page == "item/$id") pages.back()
                }
            }, enabled = !market.busy) { Text(action) } })
    }
    pages.report?.let { (field, id) ->
        var reason by remember { mutableStateOf("") }
        AlertDialog({ pages.report = null }, title = { Text(if (field == "peer") "举报用户" else "举报商品") },
            text = {
                Column {
                    MarketField("举报原因，最多 300 字", reason, 300, lines = 4) { reason = it }
                    MarketDialogError(market)
                }
            },
            dismissButton = { TextButton({ pages.report = null }) { Text("取消") } },
            confirmButton = { Button({
                market.action(marketOp("report", field to id, "reason" to reason.trim())) {
                    pages.report = null
                    pages.info = "举报已提交"
                }
            }, enabled = reason.isNotBlank() && !market.busy) { Text("提交") } })
    }
}

@Composable
private fun MarketBrowse(pages: MarketPages) {
    val market = pages.market
    val student = market.me?.student == true
    val scopes = linkedMapOf("campus" to "本校集市", "city" to "威海同城", "mine" to "我的发布", "favorites" to "我的收藏")
    val filter = pages.filter
    var filtering by remember { mutableStateOf(false) }
    val goods = remember(market.items, filter) { filter.apply(market.items, System.currentTimeMillis()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).background(
        MaterialTheme.colorScheme.surface.copy(.9f), CircleShape), verticalAlignment = Alignment.CenterVertically) {
        IconButton(pages::back, Modifier.mintPress()) {
            Box(Modifier.rotate(180f)) { Glyph(Art.mint_chevron_right, "返回", MaterialTheme.colorScheme.onSurface) }
        }
        Box(Modifier.weight(1f)) {
            MarketMenus((scopes[market.scope] ?: "闲置集市") + " ▾", scopes.filterKeys {
                student || it == "city" || it == "favorites"
            }.values.toList()) { label -> pages.browse(scopes.entries.first { it.value == label }.key) }
        }
        IconButton({ pages.go("inbox") }, Modifier.mintPress()) {
            BadgedBox(badge = { if (pages.unread > 0) Badge { Text(pages.unread.toString()) } }) {
                Glyph(Art.mint_message_circle, "集市消息", MaterialTheme.colorScheme.onSurface, 21)
            }
        }
        TextButton({ pages.go("mine") }, Modifier.mintPress()) { Text("我的") }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SocialSearch(filter.term, "搜闲置、描述或面交地点", Modifier.weight(1f), { pages.filter = filter.copy(term = it) })
        TextButton({ market.refresh() }, enabled = !market.busy) { Text("刷新") }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            (listOf("") + marketCategories).forEach { category ->
                SocialChoice(category.ifEmpty { "全部" }, filter.category == category) {
                    pages.filter = filter.copy(category = category)
                }
            }
        }
        val count = listOf(filter.condition.isNotEmpty(), filter.school.isNotEmpty(), filter.period != 0,
            filter.min.isNotBlank() || filter.max.isNotBlank(), filter.sort != 0).count { it }
        SocialFilter(count) { filtering = true }
    }
    Box(Modifier.fillMaxSize()) {
        if (goods.isEmpty() && (!market.busy || market.previewing)) Text(if (market.me == null && !market.previewing) "暂时无法加载，请刷新"
            else if (filter == MarketFilter()) "暂时没有闲置" else "没有匹配的闲置",
            Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Fixed(2), state = pages.grid, horizontalArrangement = marketGap, verticalArrangement = marketGap,
            contentPadding = PaddingValues(bottom = 92.dp)) {
            items(goods, key = { it.id }) { item ->
                Surface({ pages.go("item/" + item.id) }, Modifier.mintPress(), shape = marketRound) {
                    Column {
                        MarketPhoto(market, item.id, item.photo && !market.previewing, Modifier.fillMaxWidth().aspectRatio(1.08f).clip(marketRound))
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                            PriceLabel("¥" + marketPrice(item.price), if (item.reserved) "已预留" else item.condition)
                            Text(item.seller.identity, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(item.place, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(onClick = {
            if (student) pages.go("publish") else pages.info = "发布需要关联学校，请先使用教务账号登录。未绑定的普通账号可购买同城商品。"
        }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).mintPress(),
            icon = { Glyph(Art.mint_plus, tint = MaterialTheme.colorScheme.onPrimary) },
            text = { Text("发布") }, shape = CircleShape, containerColor = MaterialTheme.colorScheme.primary)
    }
    if (filtering) FilterDialog(filter, market.items.map { it.seller.school }.filter { it.isNotEmpty() }.distinct(),
        { filtering = false }) { pages.filter = it; filtering = false }
}

@Composable
private fun FilterDialog(initial: MarketFilter, schools: List<String>, close: () -> Unit, apply: (MarketFilter) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    SocialSheet("筛选闲置", close, actions = {
        FilledTonalButton({ apply(MarketFilter()) }, Modifier.weight(1f).mintPress()) { Text("清空条件") }
        Button({ apply(draft) }, Modifier.weight(1.5f).mintPress(), enabled = draft.valid) { Text("应用") }
    }) {
        Text("排序", fontWeight = FontWeight.SemiBold)
        CategoryChips(marketSorts, marketSorts[draft.sort]) { draft = draft.copy(sort = marketSorts.indexOf(it)) }
        Row(horizontalArrangement = marketGap) {
            MarketField("最低价", draft.min, 10, Modifier.weight(1f), true) { draft = draft.copy(min = it) }
            MarketField("最高价", draft.max, 10, Modifier.weight(1f), true) { draft = draft.copy(max = it) }
        }
        if (!draft.valid) Text("请检查价格范围", color = MaterialTheme.colorScheme.error)
        Text("成色", fontWeight = FontWeight.SemiBold)
        CategoryChips(listOf("全部成色") + marketConditions, draft.condition.ifEmpty { "全部成色" }) {
            draft = draft.copy(condition = if (it == "全部成色") "" else it)
        }
        Text("发布时间", fontWeight = FontWeight.SemiBold)
        CategoryChips(marketDates, marketDates[draft.period]) { draft = draft.copy(period = marketDates.indexOf(it)) }
        MarketMenus(draft.school.ifEmpty { "全部学校" } + " ▾", listOf("全部学校") + schools) {
            draft = draft.copy(school = if (it == "全部学校") "" else it)
        }
    }
}

@Composable
private fun MarketMine(pages: MarketPages) {
    val market = pages.market
    MarketTop("我的集市", pages::back)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = marketGap) {
        market.me?.let { me ->
            var name by remember(me.name) { mutableStateOf(me.name) }
            var show by remember(market.showGender) { mutableStateOf(market.showGender) }
            val nickname = LocalAccountAppearance.current.nickname
            MarketPanel {
                AuthorName(me.label, Modifier.fillMaxWidth(), large = true)
                Text(if (me.temporary) me.school + " · 临时权限仅限集市，不含教务权限"
                    else if (me.student) me.school + " · 身份来自教务关联"
                    else "外校表示未关联本校教务。请用教务账号登录后发布。", fontSize = 13.sp)
                MarketField("集市昵称", name, 20) { name = it }
                if (nickname.isNotBlank()) {
                    OutlinedButton({ name = nickname }, Modifier.mintPress(), enabled = !market.busy && name != nickname) {
                        Text("使用我的昵称")
                    }
                    Text("只填入当前草稿，保存资料后才在集市公开。", fontSize = 13.sp)
                }
                if (me.student && me.gender.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("在集市公开性别 · " + me.gender, Modifier.weight(1f))
                    Switch(show, { show = it })
                }
                Button({ market.action(marketOp("profile", "name" to name.trim(), "showGender" to show)) {
                    pages.info = "资料已保存"
                } }, enabled = !market.busy && name.isNotBlank()) { Text("保存资料") }
            }
        }
        MarketPanel {
            if (market.me?.student == true) TextButton({ pages.browse("mine") }) { Text("我的发布") }
            TextButton({ pages.browse("favorites") }) { Text("我的收藏") }
            TextButton({ pages.go("inbox") }) { Text("交易消息 · ${pages.unread} 条未读") }
            TextButton({ pages.go("relations") }) { Text("屏蔽与黑名单") }
        }
    }
}
