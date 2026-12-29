package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art
import java.time.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val eventStamp: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 E HH:mm",Locale.CHINA)
internal val eventDay: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 E",Locale.CHINA)

@Composable
internal fun EventPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,RoundedCornerShape(21.dp))
        .padding(16.dp),verticalArrangement=Arrangement.spacedBy(9.dp),content=content)
}

@Composable
internal fun EventCaption(label: String) {
    Text(label,color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
}

@Composable
internal fun EventOptions(items: List<String>,selected: String,change: (String)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
        items.forEach { name ->
            FilterChip(name==selected,{ change(name) },label={ Text(name) },shape=CircleShape,
                modifier=Modifier.mintPress())
        }
    }
}

@Composable
internal fun EventHome(item: EventChoice,guest: Boolean,pick: EventPick?,open: ()->Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.padding(top=6.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
        .background(c.primaryContainer).mintPress().clickable(onClick=open).padding(12.dp),
        horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
        Glyph(Art.mint_calendar_days)
        Column(Modifier.weight(1f)) {
            Text((if (guest) "活动预览" else if (pick!=null) "奶蛙推荐" else "活动推荐")+" · "+item.session.start.format(eventStamp),
                color=c.primary,style=MaterialTheme.typography.bodySmall)
            Text(item.event.title,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis,color=c.onPrimaryContainer)
            if (pick!=null) Text(pick.reason,style=MaterialTheme.typography.bodySmall,color=c.onPrimaryContainer,
                maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        Glyph(Art.mint_chevron_right,size=15)
    }
}

@Composable
internal fun EventScreen(board: EventBoard,initialId: String?,close: ()->Unit,open: (String)->Unit) {
    val colors = MaterialTheme.colorScheme
    var settings by remember { mutableStateOf(false) }
    var comparison by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<CampusEvent?>(null) }
    var search by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("全部类型") }
    var type by remember { mutableStateOf("全部认定") }
    var source by remember { mutableStateOf("全部来源") }
    var span by remember { mutableStateOf(eventDays.first()) }
    var period by remember { mutableStateOf(eventPeriods.first()) }
    var only by remember { mutableStateOf(false) }
    var week by remember { mutableStateOf(false) }
    val now = homeClock()
    val today = now.toLocalDate()
    val me = board.page?.me ?: EventIdentity()
    val choices = board.choices
    val selected = choices.find { it.key==board.selection }
    val tabs = listOf("推荐","日历","我的")
    val mine = listOf("关注","报名","已参加","发布")
    val index = board.tab
    val day = board.date
    val list = rememberLazyListState()
    var linked by remember(initialId) { mutableStateOf(false) }
    LaunchedEffect(board.error) {
        if (board.error.isNotBlank() && board.page==null) {
            edit=null
            comparison=false
            board.selection=null
        }
    }
    LaunchedEffect(initialId,choices) {
        if (initialId!=null && !linked && choices.isNotEmpty()) {
            linked = true
            val id = initialId.substringBefore(':')
            val slot = initialId.substringAfter(':',"")
            board.selection = choices.find { it.key==EventKey(id,slot) }?.key ?: choices.find { it.event.id==id }?.key
            if (board.selection==null) board.info = "该活动已不可查看"
        }
    }
    LaunchedEffect(index,board.mine,day,kind,type,text,only,source,span,period) { list.scrollToItem(0) }
    fun back() {
        when {
            edit!=null -> edit=null
            settings -> settings=false
            board.selection!=null -> board.selection=null
            else -> close()
        }
        board.error=""
    }
    BackHandler { if (!board.busy) back() }
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),contentAlignment=Alignment.TopCenter) {
        val frame = Modifier.widthIn(max=660.dp).fillMaxSize().padding(horizontal=16.dp)
        if (edit!=null && (board.page!=null || board.error.isBlank())) {
            EventEditor(board,edit!!,frame,::back)
            return@Box
        }
        if (settings) {
            EventSettings(board,frame,::back,open)
            return@Box
        }
        if (selected!=null && board.page!=null) {
            EventDetail(board,selected,frame,::back,{ edit=it },open)
            return@Box
        }
        val visible = remember(choices,index,day,board.mine,text,kind,type,only,today,source,span,period) {
            choices.filter { candidate ->
                val event = candidate.event
                val slot = candidate.session
                val belongs = when (index) {
                    1 -> true
                    2 -> when (board.mine) {
                        0 -> candidate.mark.followed || candidate.mark.remind
                        1 -> candidate.mark.registered
                        2 -> candidate.mark.attended
                        else -> event.owned
                    }
                    else -> event.state=="published" && slot.start.toLocalDate() in today..today.plusDays(30)
                }
                belongs && (index==2 || !candidate.foldSchool) && candidate.matches(source,span,period,today) &&
                    (kind=="全部类型" || kind==event.kind) && (!only || candidate.primary) &&
                    (type=="全部认定" || event.benefits.any { eventTypes[it.type]==type }) &&
                    (text.isBlank() || listOf(event.title,event.kind,event.host,event.nickname,event.summary,slot.place)
                        .any { it.contains(text.trim(),ignoreCase=true) })
            }
        }
        val rows = when (index) {
            1 -> visible.filter { it.session.start.toLocalDate()==day }.sortedBy { it.session.start }
            2 -> if (board.publications) visible.distinctBy { it.event.id } else visible.sortedBy { it.session.start }
            else -> visible.distinctBy { it.event.id }
        }
        val pick = if (index==0) board.recommendation?.takeIf { it.choice in rows } else null
        val feature = pick?.choice ?: if (index==0) rows.firstOrNull()?.takeIf { it.primary } else null
        LaunchedEffect(pick) { if (pick!=null) list.scrollToItem(0) }
        Column(frame) {
            Row(Modifier.fillMaxWidth().padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
                MintIcon(Art.mint_chevron_left,"返回") { back() }
                Text("活动日历",Modifier.weight(1f).padding(start=5.dp),style=MaterialTheme.typography.titleLarge)
                IconButton({ search=!search }) { Glyph(Art.mint_search,"搜索筛选") }
                IconButton({ settings=true }) { Glyph(Art.mint_sliders_horizontal,"偏好与目标") }
                if (!board.guest) FilledIconButton({
                    edit=CampusEvent(sessions=listOf(newEventSession((if (index==1 && day>today) day else today.plusDays(1)).atTime(18,0))))
                },enabled=board.page!=null) { Glyph(Art.mint_plus,"发布活动",colors.onPrimary) }
            }
            Row(Modifier.fillMaxWidth().background(colors.surfaceVariant,CircleShape).padding(4.dp)) {
                tabs.forEachIndexed { i,label ->
                    val active = index==i
                    val color by androidx.compose.animation.animateColorAsState(if (active) colors.surface else Color.Transparent,label="活动分页")
                    Surface(onClick={
                        board.tab=i
                        board.selection=null
                        board.info=""
                    },modifier=Modifier.weight(1f).mintPress(),shape=CircleShape,color=color) {
                        Box(Modifier.heightIn(min=40.dp),contentAlignment=Alignment.Center) {
                            Text(label,color=if (active) colors.primary else colors.onSurfaceVariant,
                                fontWeight=if (active) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
            if (board.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=4.dp))
            LazyColumn(Modifier.fillMaxSize().mintEnter(index),state=list,
                contentPadding=PaddingValues(top=10.dp,bottom=36.dp),verticalArrangement=Arrangement.spacedBy(11.dp)) {
                if (board.loading && board.firstPage.isNotEmpty() && !search && index != 2) {
                    item { EventCaption("正在核对报名和时间冲突") }
                    items(board.firstPage) { event ->
                        EventPanel {
                            Text(event.title, style = MaterialTheme.typography.titleMedium)
                            event.sessions.firstOrNull()?.let { Text(it.start.toString().replace('T',' ')) }
                        }
                    }
                }
                if (board.guest) item { EventCaption("访客预览 · 以下均为虚构活动和示例身份") }
                if (board.info.isNotBlank()) item { Text(board.info,color=colors.primary) }
                if (board.error.isNotBlank()) item { EventError(board) }
                if (search) item {
                    EventPanel {
                        OutlinedTextField(text,{ text=it },Modifier.fillMaxWidth(),singleLine=true,
                            label={ Text("活动、主办方或地点") },leadingIcon={ Glyph(Art.mint_search) })
                        EventOptions(listOf("全部类型")+eventKinds,kind) { kind=it }
                        EventOptions(listOf("全部认定")+eventTypes.values,type) { type=it }
                        EventOptions(eventSources.keys.toList(),source) { source=it }
                        EventOptions(eventDays,span) { span=it }
                        EventOptions(eventPeriods,period) { period=it }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(only,{ only=it })
                            Text("只看可优先考虑的场次",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                            TextButton({
                                text=""; type="全部认定"; kind="全部类型"; only=false
                                source="全部来源"; span=eventDays.first(); period=eventPeriods.first()
                            }) { Text("重置") }
                        }
                    }
                } else if (text.isNotBlank() || type!="全部认定" || kind!="全部类型" || only ||
                    source!="全部来源" || span!=eventDays.first() || period!=eventPeriods.first()) item {
                    TextButton({ search=true }) { Text("筛选中 · $kind · $type ›") }
                }
                if (index==1) item { EventCalendar(board,visible,week) { week=!week } }
                if (index==2) item { EventOptions(mine,mine[board.mine]) { board.mine=mine.indexOf(it) } }
                if (feature!=null) item {
                    EventFeature(board,feature,pick) { board.selection=feature.key }
                    if (pick!=null) Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(if (pick.checked) "AI 建议 · 认定以校方为准" else "AI 建议 · 请自行核对时间和认定",
                            Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                        TextButton({ board.usePick(null) }) { Text("恢复本地排序") }
                    }
                }
                item {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(when (index) {
                            1 -> day.format(eventDay)
                            2 -> "我的"+mine[board.mine]
                            else -> "近期活动"
                        }+"  ${rows.size}",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                        if (index==0 && !board.guest && rows.any { it.closed==null && !it.mark.registered && !it.mark.attended })
                            TextButton({ comparison=true }) { Glyph(Art.mint_sparkles,size=16); Text(if (pick==null) " 奶蛙推荐" else " 重新推荐") }
                        if (!board.guest) TextButton({ board.retry++ },enabled=!board.loading) { Text("刷新") }
                    }
                    if (index==0) EventCaption(if (board.prefs.goals.isEmpty()) "未来 30 天 · 兴趣和时间可在右上角设置"
                        else board.prefs.goals.joinToString(" · ") { it.label })
                    if (index!=2 && board.agenda.warnings.isNotEmpty()) EventCaption(board.agenda.warnings.joinToString(" · "))
                }
                if (index==1) item {
                    val blocks = board.agenda.blocks.filter { it.start.toLocalDate()==day }
                    if (blocks.isNotEmpty() || day in board.agenda.uncertain) EventPanel {
                        blocks.forEach { EventCaption("${it.start.toLocalTime()}   ${it.label}") }
                        board.agenda.uncertain[day]?.forEach { EventCaption(it) }
                    }
                }
                if (rows.isEmpty() && !board.loading && board.error.isEmpty()) item {
                    EventPanel {
                        Text(if (index==1) "这一天暂无匹配的活动" else "暂无匹配的活动",fontWeight=FontWeight.SemiBold)
                        EventCaption(if (index==2) "关注、报名和参加情况由你标记。已失去权限的场次不会显示。" else "试试更换日期或调整筛选。")
                    }
                }
                items(if (feature!=null) rows.filterNot { it.key==feature.key } else rows,key={ "${it.event.id}/${it.session.id}" }) { item ->
                    EventCard(board,item) { board.selection=item.key }
                }
                if (BuildConfig.DEBUG && index==0 && !board.guest && board.page!=null && !board.loading) item {
                    TextButton(board::toggleExamples,Modifier.fillMaxWidth()) {
                        Text(if (board.showingExamples) "移除本机测试活动" else "添加三场测试活动")
                    }
                }
            }
        }
        if (comparison && board.page!=null) EventComparison(board,rows,me,{ comparison=false },open)
    }
}

@Composable
internal fun EventError(board: EventBoard) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(board.error,Modifier.weight(1f),color=MaterialTheme.colorScheme.error)
        TextButton({ board.retry++ }) { Text("刷新") }
    }
}

@Composable
private fun EventCalendar(board: EventBoard,rows: List<EventChoice>,week: Boolean,toggle: ()->Unit) {
    val day = board.date
    val today = localToday(beijing)
    val c = MaterialTheme.colorScheme
    val dates = rows.groupingBy { it.session.start.toLocalDate() }.eachCount()
    val school = board.agenda.blocks.mapTo(hashSetOf()) { it.start.toLocalDate() } + board.agenda.uncertain.keys
    val start = if (week) day.minusDays(day.dayOfWeek.value-1L) else eventRange(day,true).first
    EventPanel {
        Row(verticalAlignment=Alignment.CenterVertically) {
            IconButton({ board.date=if (week) day.minusWeeks(1) else day.minusMonths(1) }) { Glyph(Art.mint_chevron_left,"上一页") }
            Text("${day.year}年${day.monthValue}月",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
            IconButton({ board.date=if (week) day.plusWeeks(1) else day.plusMonths(1) }) { Glyph(Art.mint_chevron_right,"下一页") }
            TextButton({ board.date=today }) { Text("今天") }
            TextButton(toggle) { Text(if (week) "月" else "周") }
        }
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            Row { "一二三四五六日".forEach { d -> Box(Modifier.weight(1f),contentAlignment=Alignment.Center) { EventCaption(d.toString()) } } }
            repeat(if (week) 1 else 6) { row ->
                Row {
                    repeat(7) { col ->
                        val d = start.plusDays(row*7L+col)
                        val active = day==d
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(when {
                            active -> c.primary; d==today -> c.primaryContainer; else -> Color.Transparent
                        }).clickable { board.date=d }.heightIn(min=42.dp),horizontalAlignment=Alignment.CenterHorizontally,
                            verticalArrangement=Arrangement.Center) {
                            Text(d.dayOfMonth.toString(),fontSize=14.sp,color=when {
                                active -> c.onPrimary; d.month!=day.month -> c.onSurfaceVariant; else -> c.onSurface
                            },fontWeight=if (active || d==today) FontWeight.Bold else FontWeight.Normal)
                            Row(Modifier.height(6.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                                if (d in dates) Box(Modifier.size(5.dp).background(if (active) c.onPrimary else c.primary,CircleShape))
                                if (d in school) Box(Modifier.size(5.dp).background(if (active) c.onPrimary else c.tertiary,CircleShape))
                            }
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            Text("●  活动",color=c.primary,style=MaterialTheme.typography.bodySmall)
            if (school.isNotEmpty()) Text("●  课考与待办",color=c.tertiary,style=MaterialTheme.typography.bodySmall)
        }
    }
}
