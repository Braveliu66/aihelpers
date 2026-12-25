package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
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
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val homeRound = RoundedCornerShape(20.dp)

@Composable
internal fun HomeCards(cards: List<HomeSlot>, model: CampusModel, journal: JournalSession, week: Week?,
                       status: String, daily: DailyState?, open: (String) -> Unit) {
    val date = localToday(beijing)
    Text(date.format(DateTimeFormatter.ofPattern("M 月 d 日 E", Locale.CHINA)) +
        (week?.let { "　|　第 ${it.number} 教学周" } ?: ""), color = MaterialTheme.colorScheme.onSurfaceVariant)
    val visible = cards.filter { it.id != "daily" || daily?.status?.showCard(daily.device.pending) == true }
    // 隐藏助手卡片不改变关注与通知偏好。
    if (visible.none { it.id == "ai" }) AgentInsightHome(model, journal, {}, {}, {}, hidden = true)
    if (visible.isEmpty()) {
        OutlinedButton({ open("首页卡片") }, Modifier.fillMaxWidth()) { Text("＋ 添加首页卡片") }
        return
    }
    HomeGrid(visible) { slot, wide ->
        val launcher = { open("首页卡片") }
        Box(Modifier.fillMaxWidth().pointerInput(slot.id) {
            awaitEachGesture {
                val press = awaitFirstDown(requireUnconsumed = false)
                awaitLongPressOrCancellation(press.id)?.let { it.consume(); launcher() }
            }
        }) {
            when (slot.id) {
                "ai" -> AgentInsightHome(model, journal, { open("聊一聊") }, { open("课程表") },
                    { open("管理关注") }, compact = !wide)
                "statistics" -> StatisticsSummary(journal, wide) { open("数据统计") }
                "messages", "campus" -> MessageSummary(journal.owner, wide, slot.id == "campus") { open("消息通知") }
                "daily" -> if (daily != null) {
                    if (wide) DailyCard(daily) { open("AI 日报") }
                    else HomePanel(slot, { open("AI 日报") }) {
                        Text(daily.report?.takeIf { it.date == daily.status?.date }?.title ?: "查看本期日报",
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Detail("最新一期 · 未读")
                    }
                }
                "course" -> HomePanel(slot, { open("课程表") }) {
                    val context = LocalContext.current
                    val lessons = week?.onDate(date)
                    when {
                        lessons == null -> Detail(if (week == null) status else "日期待核实")
                        lessons.isEmpty() -> Text("今天没有课程")
                        else -> {
                            val times = lessons.associate { it.slot to classTimes(context, journal.owner, it.slot) }
                            val timed = times.values.all { it != null }
                            val next = if (timed && !wide) {
                                val now = homeClock().toLocalTime()
                                lessons.filter { now < requireNotNull(times[it.slot]).second }.take(1)
                            } else if (wide) lessons else lessons.take(2)
                            if (next.isEmpty()) Detail("今天的课已结束")
                            next.forEach {
                                Text(it.name, fontWeight = FontWeight.Medium)
                                val time = times[it.slot]?.let { (start, end) -> "$start–$end" }
                                    ?: "第${it.slot * 2 - 1}–${it.slot * 2}节"
                                Detail("$time  ${it.room}")
                            }
                        }
                    }
                    if (!wide && lessons != null && lessons.size > 1) Detail("全部 ${lessons.size} 次课 ›")
                    else Detail("查看周课表 ›")
                }
                "tasks" -> if (wide) {
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha=.85f), homeRound)
                        .padding(horizontal = 14.dp, vertical = 8.dp)) {
                        TaskPanel(journal, localToday()) { open("待办清单") }
                    }
                } else HomePanel(slot, { open("待办清单") }) {
                    val day = localToday()
                    var tasks by remember(journal) { mutableStateOf<List<LocalTask>?>(null) }
                    LaunchedEffect(journal, journal.version, day) {
                        journal.attempt { tasks = journal.read { today(day).filter { it.finished == null } } }
                    }
                    tasks?.let {
                        Text("剩余 ${it.size} 项", fontWeight = FontWeight.Bold)
                        Detail(it.firstOrNull()?.title ?: "今天没有未完成事项")
                    }
                }
                "goals" -> HomePanel(slot, { open("目标与规划") }) {
                    var goals by remember(journal) { mutableStateOf(emptyList<AgentGoal>()) }
                    LaunchedEffect(journal, journal.version) {
                        journal.attempt { goals = journal.read { agentGoals() } }
                    }
                    val active = goals.filter { it.status == "进行中" && it.parentId == null }
                    Text(if (active.isEmpty()) "安排学习与复习" else "${active.size} 个进行中的目标")
                    if (wide) active.sortedBy { it.end ?: java.time.LocalDate.MAX }.take(3).forEach { goal ->
                        val steps = goals.filter { it.parentId == goal.id }
                        Detail(goal.title + (goal.end?.let { " · 至 $it" } ?: ""))
                        if (steps.isNotEmpty()) {
                            val completed = steps.count { it.status == "已完成" }
                            LinearProgressIndicator({ completed.toFloat() / steps.size }, Modifier.fillMaxWidth())
                            Detail("子目标 $completed / ${steps.size}")
                        }
                    }
                    Detail("查看计划 ›")
                }
                "exam" -> HomePanel(slot, { open("考试安排") }) { HomeExams(model, journal.owner, wide) }
                "focus" -> HomePanel(slot, { open("番茄专注") }) { HomeFocus(journal, wide) }
                "review" -> HomePanel(slot, { open("每日复盘") }) { HomeReview(journal, wide) }
                "links" -> Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha=.85f),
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

@Composable
private fun HomePanel(slot: HomeSlot, open: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val info = homeLibrary.getValue(slot.id)
    Column(Modifier.fillMaxWidth().clip(homeRound).background(MaterialTheme.colorScheme.surface.copy(alpha=.85f))
        .clickable(onClick = open).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.padding(bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(info.name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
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
private fun homeClock(): LocalDateTime {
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
private fun HomeExams(model: CampusModel, owner: String, wide: Boolean) {
    if (owner == GUEST || !model.academic || owner != model.reader) {
        Detail("请登录教务查看考试安排")
        return
    }
    val now = homeClock()
    var exams by remember(owner, model.academicRevision) { mutableStateOf<List<ExamEntry>?>(null) }
    LaunchedEffect(owner, model.academicRevision) {
        exams = model.academics.cached(owner, "exams")?.optJSONArray("items")?.objects()?.mapNotNull {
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
