package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.LocalTime
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.animation.core.animateFloatAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val homeRound = RoundedCornerShape(20.dp)

internal class HomeJournal {
    var tasks by mutableStateOf<Pair<Int,List<LocalTask>>?>(null)
    var goals by mutableStateOf<List<AgentGoal>?>(null)
}

@Composable
internal fun rememberHomeJournal(journal: JournalSession, cards: List<HomeSlot>): HomeJournal {
    val day = localToday()
    val home = remember(journal,day) { HomeJournal() }
    val tasks = cards.any { it.id == "tasks" }
    val goals = cards.any { it.id == "goals" }
    val minute = if (tasks) homeClock().withSecond(0).withNano(0) else null
    LaunchedEffect(home, journal.version, minute) {
        if (tasks) journal.attempt {
            home.tasks = journal.read {
                val pending = nextTasks()
                pending.size to pending.take(3)
            }
        }
    }
    LaunchedEffect(home, journal.version, goals) {
        if (goals) journal.attempt { home.goals = journal.read { agentGoals() } }
    }
    return home
}

@Composable
internal fun HomeCards(layout: HomePlacement, scroll: ScrollState, model: CampusModel, journal: JournalSession, week: Week?,
                       status: String, daily: DailyState?, important: ImportantView, insights: HomeInsights,
                       local: HomeJournal, records: HomeRecords, events: EventBoard, open: (String) -> Unit,
                       ask: (InsightNote) -> Unit) {
    val cards = layout.cards
    if (!layout.editing) NewYearInvitation()
    val date = localToday(beijing)
    ImportantUndo(important)
    val lessons = week?.onDate(date)
    val current = insights.report?.takeIf {
        journal.owner == model.reader && model.account?.canUse(journal.owner,java.time.Instant.now().epochSecond) == true
    }
    val now = homeClock().atZone(beijing).toInstant()
    val note = current?.notes?.firstOrNull { it.fact.expires?.isAfter(now) != false }
    val available = cards.filter {
        when (it.id) {
            "important" -> important.active.isNotEmpty()
            "daily" -> daily?.status?.showCard(daily.device.pending) == true
            else -> true
        }
    }
    val visible = if (layout.editing) available else dayOffCards(available, lessons, note != null)
    if (visible.isEmpty() && !layout.editing) {
        OutlinedButton({ layout.start(); layout.adding = true }, Modifier.fillMaxWidth()) { Text("＋ 添加首页卡片") }
        return
    }
    val active = local.goals.orEmpty().filter { it.status == "进行中" && it.parentId == null }
    val pairEmpty = !layout.editing && pairEmptyHome(local.tasks?.first,local.goals?.let { active.size }) &&
        visible.any { it.id == "tasks" } && visible.any { it.id == "goals" }
    EditableHomeGrid(layout,scroll,if (layout.editing) cards else visible,pairEmpty) { slot, wide ->
        val hero = !layout.editing && slot == visible.firstOrNull() &&
            (slot.id == "important" || slot.id == "tasks" || slot.id == "ai" && note != null)
        Box {
            if (hero) CoastBackground(wide)
            if (slot !in visible) {
                HomePanel(slot,{}) { Detail("有更新时显示") }
            } else when (slot.id) {
                "important" -> ImportantPanel(important,false,open,compact = !wide,hero = hero)
                "ai" -> Column {
                    AgentInsightHome(model,journal,insights,current,note,open,!wide,hero,ask)
                    val suggestion = events.recommendation
                    if (note==null && !layout.editing) (suggestion?.choice ?: events.choices.firstOrNull { it.primary && !it.foldSchool })?.let { pick ->
                        EventHome(pick,events.guest,suggestion) {
                            events.tab = 0
                            events.selection = pick.key
                            open("活动日历")
                        }
                    }
                }
                "statistics" -> StatisticsSummary(journal, wide) { open("数据统计") }
                "messages", "campus" -> MessageSummary(journal.owner, wide, slot.id == "campus") { open("消息通知") }
                "daily" -> if (daily != null) {
                    if (wide) DailyCard(daily) { open("AI 日报") }
                    else HomePanel(slot, { open("AI 日报") }) {
                        Text(daily.headline()?.first ?: "查看本期日报",
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Detail("最新一期 · 未读")
                    }
                }
                "course" -> CourseHero(lessons, journal.owner, wide,
                    if (week == null) status else "日期待核实") { open("课程表") }
                "tasks" -> {
                    Column(Modifier.fillMaxWidth().background(if (hero) Color.Transparent else MaterialTheme.colorScheme.surface, homeRound)
                        .padding(horizontal = if (wide) 16.dp else 10.dp, vertical = 8.dp)) {
                        TaskPanel(journal, model, localToday(), wide, local.tasks) { open("待办清单") }
                    }
                }
                "goals" -> HomePanel(slot, { open("目标与规划") },compactEmpty = pairEmpty && !wide) {
                    val goals = local.goals.orEmpty()
                    val goal = active.minByOrNull { it.end ?: java.time.LocalDate.MAX }
                    if (goal == null) {
                        if (pairEmpty && !wide) Text("新建学习目标 ›",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        else Detail("新建学习目标 ›")
                    } else {
                        val steps = goals.filter { it.parentId == goal.id }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (steps.isNotEmpty()) {
                                val done = steps.count { it.status == "已完成" }
                                val progress by animateFloatAsState(done.toFloat() / steps.size, label = "目标进度")
                                Box(contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator({ progress }, Modifier.size(46.dp),
                                        strokeWidth = 4.dp, trackColor = MaterialTheme.colorScheme.primaryContainer)
                                    Text("$done/${steps.size}", fontSize = 12.sp, maxLines = 1)
                                }
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(goal.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Detail(goal.end?.let { "至 $it" } ?: "进行中")
                            }
                        }
                        if (active.size > 1) Detail("全部 ${active.size} 个目标 ›")
                    }
                }
                "exam" -> HomePanel(slot, { open("考试安排") }) { HomeExams(model, journal.owner, wide, records) }
                "focus" -> HomePanel(slot, { open("番茄专注") }) { HomeFocus(journal, wide) }
                "review" -> HomePanel(slot, { open("每日复盘") }) { HomeReview(journal, wide) }
                "links" -> Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface,
                    homeRound).padding(8.dp)) {
                    slot.links.take(if (wide) 4 else 1).forEach { link ->
                        Column(Modifier.weight(1f).clip(homeRound).clickable { open(link) }.padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Glyph(homeLinks.first { it.first == link }.second)
                            Text(link, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}

internal fun courseFocus(lessons: List<Lesson>, times: Map<Int, Pair<LocalTime, LocalTime>?>, now: LocalTime): Lesson? {
    if (lessons.any { times[it.slot] == null }) return lessons.minByOrNull { it.slot }
    return lessons.filter { now < requireNotNull(times[it.slot]).second }.minByOrNull { requireNotNull(times[it.slot]).first }
}

@Composable
private fun BoxScope.CoastBackground(wide: Boolean) {
    val dark = campusDark()
    val shade = if (dark) Color(0xFF164650) else Color(0xFFD9F4F5)
    Box(Modifier.matchParentSize().clip(homeRound).background(shade)) {
        Image(painterResource(R.drawable.mint_coast), null, Modifier.matchParentSize(),
            alignment = Alignment.CenterEnd, contentScale = ContentScale.Crop, alpha = if (dark) .64f else 1f)
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            0f to shade, .53f to shade.copy(alpha = .92f), 1f to shade.copy(alpha = if (wide) .02f else .7f))))
    }
}

@Composable
private fun CourseHero(lessons: List<Lesson>?, owner: String, wide: Boolean, status: String, open: () -> Unit) {
    val context = LocalContext.current
    val now = homeClock().toLocalTime()
    val times = lessons.orEmpty().associate { it.slot to classTimes(context, owner, it.slot) }
    val lesson = courseFocus(lessons.orEmpty(), times, now)
    val clock = lesson?.let { times[it.slot] }
    val timed = times.values.all { it != null }
    val dark = campusDark()
    val ink = if (dark) Color(0xFFE6F4F5) else Color(0xFF0E2731)
    val accent = if (dark) Color(0xFF85CED1) else Color(0xFF005E70)
    val title = when {
        lessons == null -> if (status.startsWith("登录")) "连接教务账号" else "查看课程表"
        lessons.isEmpty() -> "今天没有课"
        lesson == null -> "今天的课已结束"
        else -> lesson.name
    }
    val badge = when {
        lesson == null || !timed || clock == null -> "今日课表"
        now >= clock.first -> "正在上课"
        else -> "下一节课"
    }
    Box(Modifier.fillMaxWidth().mintPress().clip(homeRound).clickable(onClick = open)) {
        CoastBackground(wide)
        Column(Modifier.fillMaxWidth(if (wide) .78f else 1f).heightIn(min = if (wide) 148.dp else 128.dp)
            .padding(if (wide) 17.dp else 13.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(MintAccent, RoundedCornerShape(50)))
                Text(badge, Modifier.padding(start = 6.dp), color = accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Text(title, Modifier.padding(vertical = 6.dp), color = ink, fontWeight = FontWeight.Bold,
                fontSize = if (wide) 24.sp else 18.sp, lineHeight = if (wide) 30.sp else 24.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (lesson != null) {
                val time = clock?.let { "${it.first} – ${it.second}" } ?: "第${lesson.slot*2-1}–${lesson.slot*2}节"
                LessonLine(R.drawable.mint_clock_3, time, ink)
                if (lesson.room.isNotBlank()) LessonLine(R.drawable.mint_map_pin, lesson.room, ink)
            } else LessonLine(R.drawable.mint_calendar_days,
                if (lessons == null && !status.startsWith("登录")) status else "查看周课表  ›", ink)
        }
    }
}

@Composable
private fun LessonLine(icon: Int, label: String, ink: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, tint = ink, size = 15)
        Text(label, Modifier.padding(start = 6.dp), color = ink, fontSize = 14.sp, lineHeight = 21.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HomePanel(slot: HomeSlot, open: () -> Unit, compactEmpty: Boolean = false,
                      content: @Composable ColumnScope.() -> Unit) {
    val info = homeLibrary.getValue(slot.id)
    Column(Modifier.fillMaxWidth().mintPress().clip(homeRound).background(MaterialTheme.colorScheme.surface)
        .clickable(onClick = open).padding(if (compactEmpty) PaddingValues(horizontal=10.dp,vertical=8.dp)
            else PaddingValues(14.dp)), verticalArrangement = Arrangement.spacedBy(if (compactEmpty) 13.dp else 5.dp)) {
        Row(if (compactEmpty) Modifier.heightIn(min=42.dp) else Modifier.padding(bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(info.name, Modifier.weight(1f), fontWeight = FontWeight.Bold,
                fontSize = if (compactEmpty) 15.sp else LocalTextStyle.current.fontSize)
            Glyph(info.icon, size = 17)
        }
        content()
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun homeClock(): LocalDateTime {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(LocalDateTime.now(beijing), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                value = LocalDateTime.now(beijing)
                delay(60_000L - value.second * 1_000L)
            }
        }
    }
    return now
}

@Composable
private fun HomeExams(model: CampusModel, owner: String, wide: Boolean, records: HomeRecords) {
    if (owner == GUEST || !model.academic || owner != model.reader) {
        Detail("请登录教务查看考试安排")
        return
    }
    val now = homeClock()
    var exams by remember(owner,model.academics.cleared) { mutableStateOf<List<ExamEntry>?>(null) }
    LaunchedEffect(records) {
        exams = records.await()["exams"]?.optJSONArray("items")?.objects()?.mapNotNull {
            it.optJSONObject("data")?.let(::ExamEntry)?.takeUnless { exam ->
                exam.data.optBoolean("cancelled") || exam.raw?.contains("取消") == true
            }
        }
    }
    val upcoming = exams.orEmpty().filter { it.group(now) == "待考试" }.sortedBy { it.start }
    if (exams == null) Detail("考试安排待核实")
    else if (upcoming.isEmpty()) Detail("暂无已定时间的考试")
    upcoming.take(if (wide) 3 else 1).forEach {
        Text(it.countdown(now), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        Text(it.data.optString("课程名称"))
        Detail(it.start?.format(DateTimeFormatter.ofPattern("M/dd HH:mm")) + " · " +
            (it.data.valueOfField("考试地点") ?: "考场待定"))
    }
    val pending = exams.orEmpty().count { it.group(now) == "时间待定" }
    if (pending > 0) Detail("另有 $pending 场时间待定")
}

@Composable
private fun HomeFocus(journal: JournalSession, wide: Boolean) {
    val day = localToday()
    val focus by journal.focus.view.collectAsStateWithLifecycle()
    val view = focus?.takeIf { it.owner == journal.owner && it.canSee } ?: return
    val days by produceState(emptyList<DayTotal>(), journal, view.version, day, wide) {
        val zone = ZoneId.systemDefault()
        value = (if (wide) 6 downTo 0 else 0 downTo 0).map {
            journal.focus.total(journal.owner, day.minusDays(it.toLong()), zone) ?: DayTotal()
        }
    }
    val today = days.lastOrNull() ?: return
    val goal = view.timer.prefs.goal
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(durationText(today.ms), Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
        if (goal > 0) CircularProgressIndicator({ (today.count.toFloat() / goal).coerceAtMost(1f) },
            Modifier.size(26.dp), strokeWidth = 3.dp, trackColor = MaterialTheme.colorScheme.surfaceVariant)
    }
    Detail("完成 ${today.count} / $goal 个番茄")
    if (wide) {
        val peak = days.maxOf { it.ms }.coerceAtLeast(1)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            days.forEachIndexed { i, total ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(38.dp).background(MaterialTheme.colorScheme.surfaceVariant, homeRound)) {
                        if (total.ms > 0) Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                            .fillMaxHeight((total.ms.toFloat() / peak).coerceAtLeast(.08f))
                            .background(MaterialTheme.colorScheme.primary, homeRound))
                    }
                    Detail(if (i == 6) "今" else "一二三四五六日"[day.minusDays(6L-i).dayOfWeek.value-1].toString())
                }
            }
        }
        Detail("近七天 · 打开番茄专注 ›")
    }
}

@Composable
private fun HomeReview(journal: JournalSession, wide: Boolean) {
    val today = localToday()
    var days by remember(journal) { mutableStateOf<Set<java.time.LocalDate>?>(null) }
    LaunchedEffect(journal, journal.version, today) {
        journal.attempt {
            days = journal.read {
                setOf(YearMonth.from(today), YearMonth.from(today.minusDays(6))).flatMap { months(it) }.toSet()
            }
        }
    }
    val records = days ?: return
    Text(if (today in records) "今天已记录" else "写下今天的收获 ›")
    if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        (6 downTo 0).forEach {
            val date = today.minusDays(it.toLong())
            val done = date in records
            Text(if (it == 0) "今" else date.dayOfMonth.toString(),
                Modifier.background(if (done) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    homeRound).padding(8.dp), fontSize = 13.sp)
        }
    }
    Detail("近七天记录 ${(6 downTo 0).count { today.minusDays(it.toLong()) in records }} 天")
}
