package cn.youpu.campus

import android.app.DatePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.*

@Composable
internal fun StatisticsSummary(journal: JournalSession, wide: Boolean, open: () -> Unit) = key(journal) {
    val today = localToday()
    val focus by journal.focus.view.collectAsStateWithLifecycle()
    val zone = ZoneId.systemDefault()
    val week = statPeriod("周",today)
    val view = focus?.takeIf { it.owner == journal.owner && it.canSee }
    val values by produceState<List<DayTotal>?>(null,view?.version,today) {
        value = if (view == null) null else week.dates().map {
            if (it > today) DayTotal() else journal.focus.total(journal.owner,it,zone) ?: DayTotal()
        }
    }
    val completed by produceState<Int?>(null,journal.version,today) {
        journal.attempt { value = journal.read { week.dates().sumOf { count(it) } } }
    }
    val c = MaterialTheme.colorScheme
    StatCard("学习统计",Modifier.clickable(onClick=open)) {
        val days = values
        Text(days?.let { durationText(it.sumOf { day -> day.ms }) } ?: "—",
            style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,color=c.primary)
        StatHint("本周专注 · 已完成 ${completed ?: "—"} 项")
        if (wide && days != null) {
            val max = days.maxOf { it.ms }.coerceAtLeast(1)
            Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                days.forEachIndexed { i,d ->
                    Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(44.dp),contentAlignment=Alignment.BottomCenter) {
                            Box(Modifier.fillMaxWidth().height(3.dp+41.dp*(d.ms.toFloat()/max))
                                .background(if (d.ms>0) c.primary else c.surfaceVariant,RoundedCornerShape(5.dp)))
                        }
                        StatHint("一二三四五六日"[i].toString())
                    }
                }
            }
        }
    }
}

@Composable
internal fun StatisticsScreen(model: CampusModel, journal: JournalSession, close: () -> Unit) = key(journal) {
    BackHandler { close() }
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val today = localToday()
    val zone = ZoneId.systemDefault()
    var tab by rememberSaveable { mutableStateOf("总览") }
    var mode by rememberSaveable { mutableStateOf("周") }
    var anchor by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    var until by rememberSaveable { mutableLongStateOf(anchor) }
    val day = LocalDate.ofEpochDay(anchor)
    val period = if (mode=="自定义") StatRange(day,LocalDate.ofEpochDay(until)) else statPeriod(mode,day)
    val range = StatRange(period.first,minOf(today,period.last))
    fun choose(date: LocalDate, start: LocalDate?, next: (LocalDate)->Unit) {
        val picker = DatePickerDialog(context,{ _,y,m,d -> next(LocalDate.of(y,m+1,d)) },date.year,date.monthValue-1,date.dayOfMonth)
        picker.datePicker.maxDate = today.atStartOfDay(zone).toInstant().toEpochMilli()
        if(start!=null) picker.datePicker.minDate = start.atStartOfDay(zone).toInstant().toEpochMilli()
        picker.setTitle(if (start==null) "起始日期" else "结束日期")
        picker.show()
    }
    fun custom() {
        choose(range.first,null) { first ->
            choose(maxOf(range.last,first),first) { last ->
                anchor=first.toEpochDay()
                until=last.toEpochDay()
                mode="自定义"
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(c.primaryContainer.copy(alpha=.35f),
        c.surfaceContainerLow,c.surfaceContainerLow))).safeDrawingPadding(),horizontalAlignment=Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max=680.dp).fillMaxSize().padding(horizontal=16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(close) { Text("返回") }
                Text("数据统计",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                if (tab !in listOf("课业","成绩") && range.last < today) TextButton({
                    if(mode=="自定义") mode="周"
                    anchor=today.toEpochDay()
                }) { Text("回到今天") }
            }
            StatsTabs(listOf("总览","专注","待办与目标","复盘","课业","成绩","使用情况"),tab) { tab=it }
            if (tab !in listOf("课业","成绩")) {
                StatsTabs(listOf("日","周","月","年","自定义"),mode) {
                    if(it=="自定义") custom()
                    else {
                        anchor=if(range.last==today) today.toEpochDay() else range.last.toEpochDay()
                        mode=it
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton({
                        anchor = if (mode=="自定义") period.previous().first.toEpochDay() else period.first.minusDays(1).toEpochDay()
                        until = period.first.minusDays(1).toEpochDay()
                    }) { Text("上一段") }
                    Text(if(range.days==1) day.toString() else "${range.first} – ${range.last}",Modifier.weight(1f).clickable { custom() },
                        style=MaterialTheme.typography.labelLarge,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    TextButton({
                        anchor=period.last.plusDays(1).toEpochDay()
                        until=minOf(today,period.last.plusDays(period.days.toLong())).toEpochDay()
                    },enabled=period.last<today) { Text("下一段") }
                }
            }
            key(tab) {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical=8.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    when(tab) {
                        "课业","成绩" -> SchoolStatistics(model,journal.owner,tab=="成绩")
                        "使用情况" -> UsageStatistics(journal.owner,range)
                        else -> LearningStatistics(journal,range,tab)
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
internal fun StatHeadline(title: String, value: String, previous: String, items: List<Pair<String,String>>) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(c.primary,c.primary.copy(alpha=.9f))),
        RoundedCornerShape(24.dp)).padding(20.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(title,color=c.onPrimary.copy(alpha=.88f),style=MaterialTheme.typography.labelLarge)
        Text(value,color=c.onPrimary,fontSize=30.sp,fontWeight=FontWeight.Bold)
        Text(previous,color=c.onPrimary.copy(alpha=.9f),style=MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color=c.onPrimary.copy(alpha=.2f))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for ((label,count) in items) Column(Modifier.weight(1f)) {
                Text(count,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,color=c.onPrimary)
                Text(label,style=MaterialTheme.typography.labelMedium,color=c.onPrimary.copy(alpha=.85f))
            }
        }
    }
}

@Composable
private fun LearningStatistics(journal: JournalSession, range: StatRange, tab: String) {
    val zone = ZoneId.systemDefault()
    val view by journal.focus.view.collectAsStateWithLifecycle()
    val focus = view?.takeIf { it.canSee && it.owner==journal.owner }
    var loading by remember { mutableStateOf(true) }
    var data by remember { mutableStateOf<StudyData?>(null) }
    LaunchedEffect(focus?.version,journal.version,zone) {
        loading=true
        data=null
        journal.attempt {
            val records = if (focus!=null && (tab=="总览" || tab=="专注")) journal.focus.history(journal.owner) else emptyList()
            data=journal.read {
                StudyData(records,totals(records,zone),
                    if (tab=="总览" || tab=="待办与目标") taskStats(zone) else emptyMap(),
                    if (tab=="总览" || tab=="复盘") exportReviews().map { it.day }.toSet() else emptySet(),
                    if (tab=="总览" || tab=="待办与目标") agentGoals().filter { it.parentId==null } else emptyList())
            }
        }
        loading=false
    }
    if (loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val study = data ?: run { StatHint("暂时读不到本机记录，请稍后重试。"); return }
    val days = remember(range) { range.dates() }
    val sum = study.duration(range)
    val before = range.previous()
    val prev = durationText(study.duration(before))
    val trend = range.chartDuration { study.focus[it]?.ms ?: 0L }
    val reviewDays = days.filter { it in study.reviews }
    val done = study.done(range)
    val goals = study.goals.count { it.status=="已完成" }
    when(tab) {
        "总览" -> {
            StatHeadline("累计专注",durationText(sum),"前 ${range.days} 天 · $prev", listOf(
                "完成待办" to "$done 项","复盘" to "${reviewDays.size} 天","活跃" to "${days.count { study.activity(it)>0 }} 天"))
            if (days.none { study.activity(it)>0 }) StatHint("还没有活动记录。完成一项待办、专注或复盘后即可查看趋势。")
            StatChart("专注趋势",trend,line=true)
            StatHeatmap("学习日历",days.map(study::summary),7,days.first().dayOfWeek.value-1,"每列一周，从上到下周一至周日 · 颜色越深，参与的学习类型越多")
            if(study.goals.isNotEmpty()) StatCard("当前目标") {
                StatRing("已完成 $goals / ${study.goals.size} 个","仅统计顶层目标",goals.toFloat()/study.goals.size)
            }
        }
        "专注" -> {
            val count = days.sumOf { study.focus[it]?.count ?: 0 }
            val streak = longestRun(days.filter { (study.focus[it]?.ms ?: 0)>0 })
            val attempts = remember(study, range) {
                study.records.filter { r -> r.spans.any { span ->
                    span.start<range.last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() &&
                        span.start+span.ms>range.first.atStartOfDay(zone).toInstant().toEpochMilli()
                } }
            }
            StatHeadline("有效专注",durationText(sum),"前 ${range.days} 天 · $prev", listOf(
                "完整番茄" to "$count 个","最长连续" to "$streak 天","平均每次" to if(attempts.isEmpty()) "—" else durationText(sum/attempts.size)))
            val goal=focus?.timer?.prefs?.goal ?: 0
            if(goal>0) StatCard("达标天数") {
                val hits = days.count { (study.focus[it]?.count ?: 0)>=goal }
                StatRing("$hits / ${days.size} 天","按当前每日 $goal 个完整番茄的目标计算",hits.toFloat()/days.size)
            }
            StatChart("每日专注",trend)
            val hours by produceState<List<StatPoint>>(emptyList(),attempts,range) {
                value=withContext(Dispatchers.Default) {
                    val spans = attempts.flatMap { it.spans }.flatMap { UsageSpan("",it.start,it.ms,0,0).split(zone) }
                        .filter { it.day in range }.groupBy { it.hour }
                    (0..23).map { h ->
                        val total=spans[h].orEmpty().sumOf { it.ms }
                        StatPoint("时段 ${h.toString().padStart(2,'0')}:00",total.toDouble(),durationText(total))
                    }
                }
            }
            StatChart("专注时段",hours,legend="按本地小时累加，不计暂停与休息")
            val year=statPeriod("年",range.last)
            StatHeatmap("${range.last.year} 年专注热力图",year.dates().map {
                val ms=study.focus[it]?.ms ?: 0
                StatPoint("$it",ms.toDouble(),durationText(ms))
            },7,year.first.dayOfWeek.value-1,"每列一周，周一至周日 · 颜色越深，专注越久")
        }
        "待办与目标" -> {
            val tasks=days.mapNotNull { study.tasks[it] }
            val planned=tasks.sumOf { it.planned }
            val finished=tasks.sumOf { it.finished }
            StatHeadline("实际完成","$done 项","前 ${range.days} 天 · ${study.done(before)} 项",listOf(
                "计划" to "$planned 项","计划已完成" to "$finished 项","逾期未完" to "${tasks.sumOf { it.overdue }} 项"))
            if (planned>0) StatCard("计划完成率") {
                StatRing("$finished / $planned 项","按计划日归属，包含之后补完的事项",finished.toFloat()/planned)
            }
            val buckets=range.buckets()
            StatChart("计划执行",buckets.map { bucket ->
                val group=bucket.dates().mapNotNull { study.tasks[it] }
                val completed=group.sumOf { it.finished }
                val remaining=group.sumOf { it.planned }-completed
                StatPoint(bucket.label,completed.toDouble(),"已完成 $completed · 未完成 $remaining",secondary=remaining.toDouble())
            },legend="主色为已完成，浅色为未完成")
            StatChart("按完成时间",buckets.map {
                val amount=study.done(it)
                StatPoint(it.label,amount.toDouble(),"完成 $amount 项")
            },line=true) { index ->
                val date=buckets[index]
                if (date.days==1 && study.done(date)>0) {
                    var names by remember(date) { mutableStateOf<List<String>?>(null) }
                    LaunchedEffect(date,study) { journal.attempt { names=journal.read { completed(date.first).map { it.title } } } }
                    names?.forEach { StatHint(it) }
                }
            }
            StatCard("目标状态 · 当前") {
                if(study.goals.isEmpty()) StatHint("在「目标与规划」里建立第一个目标。")
                else {
                    StatRing("完成 $goals / ${study.goals.size} 个","子阶段不单独计数",goals.toFloat()/study.goals.size)
                    study.goals.forEach { StatHint("${it.status} · ${it.title}") }
                }
            }
        }
        "复盘" -> {
            StatHeadline("完成复盘","${reviewDays.size} 天","前 ${range.days} 天 · ${study.reviews.count { it in before }} 天",
                listOf("最长连续" to "${longestRun(reviewDays)} 天","记录覆盖率" to "${reviewDays.size*100/range.days}%"))
            StatHeatmap("复盘日历",days.map { date ->
                val recorded=date in study.reviews
                StatPoint("$date",if(recorded) 1.0 else 0.0,if(recorded) "已复盘" else "未复盘")
            },7,days.first().dayOfWeek.value-1,"每列一周，周一至周日 · 着色表示已记录")
            var mood by remember(range) { mutableStateOf<List<StatPoint>?>(null) }
            LaunchedEffect(range,study) {
                journal.attempt {
                    mood=journal.read { reviewDays.mapNotNull { date ->
                        val rating=entry(date)?.entry?.mood?.takeIf { it in 1..5 } ?: return@mapNotNull null
                        StatPoint("$date",rating.toDouble(),listOf("很差","低落","一般","不错","很好")[rating-1])
                    } }
                }
            }
            mood?.let { StatChart("心情趋势",it,line=true,legend="只显示已填写的心情，不补齐缺失日期") }
        }
    }
}
