package cn.youpu.campus

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.graphics.Brush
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
    var search by remember { mutableStateOf(false) }
    fun back() {
        if (board.busy && denied == null) return
        when {
            denied != null -> close()
            editing -> board.draft = null
            selected != null -> { board.selected = null; board.post = null }
            mine -> { board.mine = ""; board.page.reset() }
            else -> close()
        }
    }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to springYellow(), .3f to colors.background))
        .safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val title = when {
            editing -> if (selected == null) "发布分享" else "编辑分享"
            selected != null -> "分享详情"
            mine -> "我的"
            else -> "好物分享"
        }
        Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(::back) { Box(Modifier.rotate(180f)) { Glyph(Art.ic_chevron_right, "返回") } }
            Text(title, Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (denied == null && selected == null && !editing && !mine) {
                TextButton({ search = true }) { Text("搜索") }
                TextButton({ board.mine = "posts"; board.page.reset() }) { Text("我的") }
            }
        }
        if (board.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 12.dp)) {
            when {
                denied != null -> Text(denied, Modifier.padding(16.dp))
                editing -> ShareEditor(board)
                selected != null -> board.post?.let { key(it.id) { ShareDetail(board, it) } } ?: run {
                    if (!board.busy) TextButton({ board.open(selected) }) { Text("重新加载") }
                }
                else -> {
                    val p = board.page
                    ShareTabs(if (mine) shareMine else shareTabs, if (mine) board.mine else board.tab) {
                        if (mine) board.mine = it else board.tab = it
                        if (board.page !== p) board.page.reset()
                    }
                    key(p) {
                        if (!mine) ShareFilters(p)
                        ShareGrid(board, p, !mine)
                        if (search) {
                            TextPrompt("搜索名称、位置或文案", p.filter.q, 80, { search = false }, allowEmpty = true) {
                                p.reset(p.filter.copy(q = it)); search = false
                            }
                        }
                    }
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
internal fun ShareTabs(options: Map<String, String>, selected: String, select: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        options.forEach { (key, label) ->
            val active = key == selected
            Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable { select(key) }.padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 17.sp, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.padding(top = 3.dp).size(30.dp, 3.dp).background(
                    if (active) MaterialTheme.colorScheme.primary else Color.Transparent, CircleShape))
            }
        }
    }
}

@Composable
internal fun CategoryChips(values: List<String>, active: String, select: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        values.forEach { label -> FilterChip(label == active, { select(label) }, { Text(label) }) }
    }
}

@Composable
private fun ShareFilters(p: SharePage) {
    val f = p.filter
    var price by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf("") }
    CategoryChips(listOf("全部") + shareCategories.getValue(f.tab), f.category.ifBlank { "全部" }) {
        p.reset(f.copy(category = if (it == "全部") "" else it))
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Box {
            TextButton({ picking = "sort" }) { Text(shareSorts.getValue(f.sort) + " ▾") }
            DropdownMenu(picking == "sort", { picking = "" }) {
                shareSorts.forEach { (key, name) ->
                    DropdownMenuItem({ Text(name) }, { p.reset(f.copy(sort = key)); picking = "" })
                }
            }
        }
        TextButton({ price = true }) { Text("价格 ▾") }
        Box {
            TextButton({ picking = "time" }) { Text("时间 ▾") }
            DropdownMenu(picking == "time", { picking = "" }) {
                shareTimes.forEach { (months, label) ->
                    DropdownMenuItem({ Text(label) }, { p.reset(f.copy(months = months)); picking = "" })
                }
            }
        }
        FilterChip(f.tried, { p.reset(f.copy(tried = !f.tried)) }, { Text("仅看亲测") })
    }
    val chips = buildList {
        if (f.low != null || f.high != null) add(("¥" + (f.low?.let(::sharePrice) ?: "0") + "～" +
            (f.high?.let(::sharePrice) ?: "不限")) to f.copy(low = null, high = null))
        if (f.priceType.isNotEmpty()) add(priceTypes.getValue(f.priceType) to f.copy(priceType = ""))
        if (f.months != 0) add(shareTimes.getValue(f.months) to f.copy(months = 0))
        if (f.q.isNotEmpty()) add(f.q to f.copy(q = ""))
        if (f.tried) add("仅看亲测" to f.copy(tried = false))
        if (f.category.isNotEmpty()) add(f.category to f.copy(category = ""))
    }
    if (chips.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            chips.forEach { (label, next) ->
                FilledTonalButton({ p.reset(next) }, contentPadding = PaddingValues(horizontal = 10.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.onPrimaryContainer)) { Text("$label ×", fontSize = 13.sp) }
            }
        }
        TextButton({ p.reset(ShareFilter(f.tab, sort = f.sort)) }) { Text("清除") }
    }
    if (price) SharePriceSheet(f, { price = false }) { p.reset(it); price = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SharePriceSheet(f: ShareFilter, close: () -> Unit, apply: (ShareFilter) -> Unit) {
    var low by remember { mutableStateOf(f.low?.let(::sharePrice).orEmpty()) }
    var high by remember { mutableStateOf(f.high?.let(::sharePrice).orEmpty()) }
    var type by remember { mutableStateOf(f.priceType) }
    val valid = validShareRange(low, high)
    val ranges = listOf("", "", "10", "20", "50", "100", "200", "500", "")
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("价格区间", style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ranges.zipWithNext().forEach { (min, max) ->
                    val label = when {
                        min.isEmpty() && max.isEmpty() -> "不限"
                        min.isEmpty() -> "${max}元以内"
                        max.isEmpty() -> "${min}元以上"
                        else -> "$min～${max}元"
                    }
                    FilterChip(low == min && high == max, { low = min; high = max }, { Text(label) })
                }
            }
            if (f.tab == "food") {
                val types = mapOf("" to "全部") + priceTypes
                CategoryChips(types.values.toList(), types.getValue(type)) { choice ->
                    type = types.entries.first { it.value == choice }.key
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                OutlinedTextField(low, { low = it }, Modifier.weight(1f), label = { Text("¥ 最低价") },
                    singleLine = true, keyboardOptions = keyboard)
                OutlinedTextField(high, { high = it }, Modifier.weight(1f), label = { Text("¥ 最高价") },
                    singleLine = true, keyboardOptions = keyboard)
            }
            if (!valid) Text("价格精确到分，最低价不得超过最高价", color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton({ low = ""; high = ""; type = "" }, Modifier.weight(1f)) { Text("重置") }
                Button({ apply(f.copy(low = shareCents(low), high = shareCents(high), priceType = type)) },
                    Modifier.weight(1f), enabled = valid) { Text("确定") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareGrid(board: ShareBoard, p: SharePage, publish: Boolean) {
    val grid = p.grid
    LaunchedEffect(p, grid) {
        if (p.rows.isEmpty() && p.error == null) board.fetch(p)
    }
    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(p.job != null && p.rows.isEmpty(), { p.reset() }, Modifier.fillMaxSize()) {
            LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(2), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(top = 8.dp, bottom = 100.dp), verticalItemSpacing = 10.dp,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(p.rows, key = { it.id }) { item ->
                    val d = item.draft
                    Card({ board.open(item.id) }, shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Box {
                            SharePhoto(board, d.photos.first(), Modifier.fillMaxWidth())
                            if (d.tried) Text("✓ 亲测", Modifier.align(Alignment.BottomStart).padding(7.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp), fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Column(Modifier.padding(start = 10.dp, end = 6.dp, top = 9.dp)) {
                            Text(d.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(item.price, color = if (isSystemInDarkTheme()) Color(0xFFFFB487) else Color(0xFFB2471A),
                                fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AuthorName(item.author, Modifier.weight(1f))
                                TextButton({ board.react(item, true) }, enabled = !board.busy,
                                    contentPadding = PaddingValues(horizontal = 3.dp)) {
                                    Text((if (item.liked) "♥ " else "♡ ") + item.likes)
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
                                TextButton({ board.fetch(p) }) { Text("重试") }
                            }
                            p.job != null -> if (p.rows.isNotEmpty()) CircularProgressIndicator()
                            p.more -> LaunchedEffect(p.rows.size) { board.fetch(p) }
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
        if (publish) ExtendedFloatingActionButton({
            if (!board.busy) board.draft = ShareDraft(tab = board.tab)
        }, Modifier.align(Alignment.BottomEnd).padding(14.dp), containerColor = MaterialTheme.colorScheme.primary) {
            Text("＋ 分享", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun AuthorName(author: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val (badge, ink) = when (Math.floorMod(author.hashCode(), 3)) {
        0 -> colors.primaryContainer to colors.onPrimaryContainer
        1 -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.tertiaryContainer to colors.onTertiaryContainer
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(25.dp).background(badge, CircleShape),
            contentAlignment = Alignment.Center) {
            Text(author.removePrefix("同学").take(2), fontSize = 11.sp, color = ink, maxLines = 1)
        }
        Text(author, Modifier.padding(start = 4.dp), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
