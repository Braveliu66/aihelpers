package cn.youpu.campus

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import cn.youpu.campus.R.drawable as Art

@Composable
internal fun DailyCard(state: DailyState, open: () -> Unit) {
    val status = state.status ?: return
    if (!status.showCard(state.device.pending)) return
    val headline = state.headline()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(20.dp)).background(colors.surface)
        .clickable(onClick = open).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Art.ic_notebook_pen, size = 18)
            Text("  AI 日报", Modifier.weight(1f), color = colors.primary, fontWeight = FontWeight.Bold)
            Text(status.date + " · 未读", fontSize = 13.sp, color = colors.primary)
            Glyph(Art.ic_chevron_right)
        }
        Text(headline?.first ?: "查看本期日报", fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!headline?.second.isNullOrBlank()) Text(headline.second, color = colors.onSurfaceVariant,
            fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LinkButton(label: String, url: String) {
    if (!validDailyLink(url)) return
    val context = LocalContext.current
    TextButton({
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context, "未找到可打开链接的应用", Toast.LENGTH_SHORT).show()
        }
    }) { Text(label) }
}

@Composable
private fun DailyOptions(state: DailyState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val value = state.status ?: return
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        state.toggleAlerts(it)
        state.blocked = !state.device.allowed
    }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
        .padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("订阅日报", fontWeight = FontWeight.Medium)
                Text("首页显示新一期，点「看完」后隐藏", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(value.subscribed, { scope.launch { state.subscribe(it) } }, enabled = !state.busy)
        }
        if (value.subscribed) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("本机通知", Modifier.weight(1f))
                Switch(state.alerts, { on ->
                    if (on && Build.VERSION.SDK_INT >= 33 && !state.device.allowed) {
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else state.toggleAlerts(on)
                })
            }
            if (state.blocked) TextButton({
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }) { Text("系统通知未开启，前往设置") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Story(item: DailyItem, saved: Boolean, enabled: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) -90f else 90f, label = "展开日报")
    Surface(onClick = { expanded = !expanded }, shape = RoundedCornerShape(20.dp),
        color = colors.surface, modifier = Modifier.fillMaxWidth().mintPress()) {
        Column(Modifier.animateContentSize().padding(horizontal = 15.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (!item.withdrawn && (item.source.isNotBlank() || saved)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (saved) Glyph(Art.mint_star, "已收藏", colors.primary, 15)
                    Text(item.source, style = MaterialTheme.typography.labelLarge, color = colors.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (item.withdrawn) "原内容已撤回" else item.title, Modifier.weight(1f),
                    fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold)
                Box(Modifier.size(28.dp).background(if (expanded) colors.primaryContainer else colors.background, CircleShape)
                    .rotate(rotation), contentAlignment = Alignment.Center) {
                    Glyph(Art.mint_chevron_right, if (expanded) "收起" else "展开", colors.primary, 16)
                }
            }
            if (expanded) {
                if (!item.withdrawn) {
                    if (item.summary.isNotBlank()) Text(item.summary, lineHeight = 27.sp)
                }
                FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    if (!item.withdrawn) {
                        LinkButton("AIHOT", item.url)
                        LinkButton("原文", item.original)
                    }
                    if (item.id.isNotEmpty()) TextButton(toggle, Modifier.mintPress(), enabled = enabled) {
                        Glyph(Art.mint_star, tint = if (saved) colors.primary else colors.onSurfaceVariant, size = 17)
                        Text(if (saved) " 取消收藏" else " 收藏", fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun Stories(state: DailyState, entries: List<DailyItem>, saved: Boolean) {
    val scope = rememberCoroutineScope()
    val report = state.report
    val favorites = state.favorites
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (saved && favorites?.isEmpty() == true) item { Text("展开日报中的资讯，点「收藏」即可在这里回看。") }
        if (!saved && report != null && entries.isEmpty()) item { Text("本栏今天暂无资讯") }
        items(entries, key = { it.id }) { item ->
            val collected = saved || favorites?.any { it.id == item.id } == true
            Story(item, collected, !state.busy && favorites != null) {
                scope.launch { state.favorite(item, !collected) }
            }
        }
        if (!saved) item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                if (report != null) {
                    val finished = maxOf(state.status?.readDate.orEmpty(), state.device.pending) >= report.date
                    Button({ scope.launch { state.finish(report.date) } }, Modifier.fillMaxWidth().mintPress(),
                        enabled = !finished && !state.busy) { Text(if (finished) "已看完" else "看完") }
                    if (!finished) Text("标记整期看完，隐藏首页卡片", fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row {
                    if (report != null) LinkButton("本期来源", report.url)
                    LinkButton("往期日报", "https://aihot.news/daily")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DailyScreen(state: DailyState, close: () -> Unit) {
    var saved by rememberSaveable { mutableStateOf(false) }
    var options by rememberSaveable { mutableStateOf(false) }
    var sorting by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val report = state.report
    val device = state.device
    val preferences = remember(device) { device.app.getSharedPreferences("daily-tabs", android.content.Context.MODE_PRIVATE) }
    var tabs by remember(device) { mutableStateOf(dailyTabs(preferences.getString(device.owner, null))) }
    val pager = rememberPagerState(pageCount = { tabs.size })
    fun back() { if (saved) saved = false else close() }
    BackHandler { back() }
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val width = Modifier.widthIn(max = 640.dp).fillMaxWidth()
        Box(width) {
            MintTopBar(if (saved) "我的收藏" else "AI 日报", ::back) {
                if (!saved) {
                    IconButton({ options = true }, Modifier.mintPress(), enabled = state.status != null && !state.busy) {
                        Glyph(Art.ic_bell, if (state.status?.subscribed == true) "已订阅" else "订阅",
                            if (state.status?.subscribed == true) colors.primary else LocalContentColor.current, 19)
                    }
                    IconButton({ saved = true }, Modifier.mintPress()) {
                        Glyph(Art.mint_bookmark, "我的收藏", colors.onSurface, 20)
                    }
                }
                TextButton({ scope.launch { state.refresh(detail = true, home = false) } }, enabled = !state.busy) {
                    Text("刷新")
                }
            }
        }
        if (state.busy && !state.checkingCache && (if (saved) state.favorites == null else report == null))
            LinearProgressIndicator(width)
        if (state.error.isNotEmpty()) Text(state.error, Modifier.padding(horizontal = 16.dp), color = colors.error)
        if (saved) {
            Box(width.weight(1f).mintEnter("saved")) { Stories(state, state.favorites.orEmpty(), true) }
        } else {
            Row(width.padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(report?.date ?: "每天 08:30", color = colors.onSurfaceVariant, fontSize = 13.sp)
                if (state.status?.subscribed == true) Text("  ·  已订阅", color = colors.primary, fontSize = 13.sp)
            }
            Row(width.padding(horizontal = 12.dp).clip(CircleShape).background(colors.surface.copy(.9f)),
                verticalAlignment = Alignment.CenterVertically) {
                PrimaryScrollableTabRow(selectedTabIndex = pager.currentPage, modifier = Modifier.weight(1f),
                    edgePadding = 4.dp, containerColor = Color.Transparent, divider = {}) {
                    tabs.forEachIndexed { index, name ->
                        val active = pager.currentPage == index
                        Tab(selected = active, onClick = { scope.launch { pager.animateScrollToPage(index) } },
                            selectedContentColor = colors.primary, unselectedContentColor = colors.onSurfaceVariant,
                            text = { Text(name, maxLines = 1, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) })
                    }
                }
                TextButton({ sorting = true }) { Text("排序") }
            }
            val hint = when (state.state) {
                "disabled" -> "日报服务暂未开启"
                "failed" -> "本次更新失败，请稍后刷新"
                "pending" -> "今天的日报尚未就绪"
                else -> ""
            }
            if (hint.isNotEmpty()) Text(hint, Modifier.padding(top = 24.dp), color = colors.onSurfaceVariant)
            HorizontalPager(pager, width.weight(1f), key = { tabs[it] }, verticalAlignment = Alignment.Top) { page ->
                key(report?.date) { Stories(state, report?.pages?.get(tabs[page]).orEmpty(), false) }
            }
        }
    }
    if (options) SocialSheet("日报订阅", { options = false }, actions = {
        Button({ options = false }, Modifier.fillMaxWidth().mintPress()) { Text("完成") }
    }) {
        Text("AIHOT · 每天北京时间 08:30 更新", color = colors.onSurfaceVariant)
        DailyOptions(state)
    }
    if (sorting) TabOrder("日报栏目排序", tabs, dailyTabs(null), { it }, { sorting = false }) { order ->
        val selected = tabs[pager.currentPage]
        preferences.edit().putString(device.owner, order.joinToString(",")).apply()
        tabs = order
        pager.requestScrollToPage(order.indexOf(selected))
        sorting = false
    }
}
