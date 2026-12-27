package cn.youpu.campus

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val publicFeeds = mapOf(
    CampusSource.NOTICES to FeedFilter("today","notice"),
    CampusSource.LECTURES to FeedFilter("today","lecture"),
    CampusSource.JOBS to FeedFilter("employment")
)

internal data class InsightReport(val notes: List<InsightNote>, val warnings: List<String>,
                                  val state: InsightState, val academic: Int, val journal: Int)

internal fun InsightReport.sameCard(old: InsightReport?) = old != null && notes == old.notes &&
    warnings == old.warnings && academic == old.academic && journal == old.journal &&
    state.revision == old.state.revision && state.data.optString("advice") == old.state.data.optString("advice")

private val shortTime = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(beijing)
private fun checked(value: String) = runCatching { shortTime.format(Instant.parse(value)) }.getOrDefault("待核实")

// 公开文章仅保留当次首页内存副本。数据库只保存编号和版本，主动分析不改已读状态。
internal class InsightFeedCache {
    var until: Instant = Instant.EPOCH
    var revision = -1L
    val articles = mutableMapOf<CampusSource,List<InsightFact>>()
    val warnings = mutableListOf<String>()
}

private suspend fun publicFacts(
    model: CampusModel, source: CampusSource, state: InsightState, status: Map<String,String>, now: Instant,
    oldFacts: List<InsightFact>, owner: String
): List<InsightFact> {
    val filter = publicFeeds.getValue(source)
    val wanted = state.watches.filter { it.source == source }.map { it.id }.toSet()
    val key = "feed-${source.name}"
    val previous = state.data.optJSONObject(key) ?: JSONObject()
    val query = filter.query()
    suspend fun get(path: String): JSONObject {
        if (model.reader != owner) throw CancellationException()
        return model.feed(path)
    }
    val versions = get("article-versions?$query").items().associate { it.getString("id") to it.getInt("revision") }
    // 第一次仅取一页，后续按版本号补读变化，单项授权仅取已选详情。
    val cache = JSONObject()
    val all = source in state.enabled
    val recent = if (all && oldFacts.isEmpty() && versions.isNotEmpty())
        get("articles?$query").items().associateBy { it.getString("id") } else emptyMap()
    val memory = oldFacts.associateBy { it.id }
    var budget = 8
    val result = mutableListOf<InsightFact>()
    for ((id,revision) in versions.entries.sortedByDescending { it.key in wanted }) {
        if (!all && id !in wanted) continue
        val old = memory[id]
        if (old != null && old.revision == revision.toString() && old.channel?.let { status[it] } == "ready" &&
            (old.expires == null || now < old.expires)) {
            result.add(old)
            cache.put(id,revision)
            continue
        }
        val item = when {
            recent[id]?.optInt("revision") == revision -> recent.getValue(id)
            id !in wanted && (previous.length() == 0 || previous.optInt(id) == revision) -> {
                cache.put(id,revision)
                continue
            }
            budget-- > 0 -> get("articles/$id").apply { require(getInt("revision") == revision) }
            else -> continue
        }
        val article = Article(item)
        if (status[article.channel] != "ready") continue
        val expires = article.until?.let(Instant::parse)
        cache.put(id,revision)
        if (expires != null && expires <= now) continue
        result.add(InsightFact(source,id,article.title,article.preview(),checked=article.date.toString()+" 发布",
            revision=revision.toString(),link=article.link.takeIf(::validArticleLink).orEmpty(),
            channel=article.channel,expires=expires))
    }
    state.data.put(key,cache)
    return result
}

private fun academicFacts(source: CampusSource, rows: JSONArray, now: LocalDateTime) =
    rows.objects().mapNotNull { row ->
        val id = row.getString("scope") + ":" + row.getString("key")
        val stamp = checked(row.optString("checkedAt"))
        val data = row.getJSONObject("data")
        if (source == CampusSource.EXAMS) {
            val item = ExamEntry(data)
            if (data.optBoolean("cancelled") || item.raw?.contains("取消") == true || item.group(now) == "已结束") return@mapNotNull null
            val day = if (item.group(now) == "待考试") item.start?.toLocalDate() else null
            val info = if (day == null) "时间待定" else item.raw.orEmpty()
            val end = if (day != null) item.end?.atZone(beijing)?.toInstant() else null
            val start = item.start?.atZone(beijing)?.toInstant()
            InsightFact(source,id,data.getString("课程名称"),
                "$info · " + (data.valueOfField("考试地点") ?: "地点待定"),day,stamp,expires=end,
                occupied=if (start != null && end != null) listOf(start.toEpochMilli() until end.toEpochMilli()) else emptyList())
        } else {
            val course = data.optJSONObject("course")
            if (source == CampusSource.GRADES && listOf("成绩","最终成绩","总成绩").all { course?.valueOfField(it) == null }) return@mapNotNull null
            val title = course?.valueOfField("课程名称") ?: if (source == CampusSource.GPA)
                data.valueOfField("from") ?: "累计学分绩" else return@mapNotNull null
            // 不显示或发送成绩、名次原值，仅依据已核实版本识别更新。
            InsightFact(source,id,title,"有成绩记录，请在教务页核对。",checked=stamp,revision=row.optString("revision"))
        }
    }

internal fun scheduleFacts(week: Week, monday: LocalDate, bells: (Int) -> Pair<LocalTime,LocalTime>?) =
    week.lessons.groupBy { it.name }.map { (name,lessons) ->
        val ordered = lessons.sortedBy { it.day * 10 + it.slot }
        val times = ordered.mapNotNull { lesson ->
            val (start,end) = bells(lesson.slot) ?: return@mapNotNull null
            val date = monday.plusDays(lesson.day - 1L)
            fun stamp(time: LocalTime) = date.atTime(time).atZone(beijing).toInstant().toEpochMilli()
            stamp(start) until stamp(end)
        }
        InsightFact(CampusSource.SCHEDULE,"${week.term}:${week.number}:$name",name,
            ordered.joinToString("，") { "周${"一二三四五六日"[it.day-1]} 第${it.slot*2-1}–${it.slot*2}节 ${it.room}" },
            checked=week.checked,occupied=times)
    }

// 规划与后台复核共用只读本机快照，既不刷新学校，也不把单项授权扩大为整个学期。
internal suspend fun companionSchedule(context: Context, owner: String, allWeeks: Boolean = false): List<InsightFact> = withContext(Dispatchers.IO) {
    val app = context.applicationContext as Application
    if (!app.currentMessages(owner)) return@withContext emptyList()
    val state = insightState(app,owner)
    val sessions = DeviceSession(app)
    val account = sessions.restore() ?: return@withContext emptyList()
    val now = LocalDateTime.now(beijing)
    if (!account.schoolLogin || !account.canUse(owner,Instant.now().epochSecond)) return@withContext emptyList()
    val facts = mutableListOf<InsightFact>()
    if (state.include(CampusSource.EXAMS)) {
        AcademicStore(app,sessions).cached(owner,"exams")?.optJSONArray("items")?.let {
            facts += academicFacts(CampusSource.EXAMS,it,now).filter { fact -> fact.day != null }
        }
    }
    if (state.include(CampusSource.SCHEDULE)) {
        val rows = EncryptedFile(app,"weeks-$owner").load()?.takeIf { it.optString("owner") == owner }?.optJSONArray("weeks")
        if (rows != null && rows.length() > 0) {
            val weeks = parseWeeks(rows.toString(),rows.getJSONObject(0).getString("scope"))
            val today = now.toLocalDate()
            val monday = today.minusDays(today.dayOfWeek.value - 1L)
            val current = weeks.singleOrNull { it.onDate(today) != null }
            if (current != null) {
                val slots = (1..6).associateWith { classTimes(app,owner,it) }
                val extended = allWeeks && CampusSource.SCHEDULE in state.enabled
                val end = if (extended) today.plusDays(28) else monday.plusWeeks(1)
                for (week in weeks) {
                    val first = monday.plusWeeks((week.number - current.number).toLong())
                    if (first < monday || first >= end || courseDates(listOf(week),first) == null) continue
                    val lessons = week.lessons.filter { first.plusDays(it.day-1L) < end }
                    facts += scheduleFacts(week.copy(lessons=lessons),first,slots::get)
                }
            }
        }
    }
    if (!app.currentMessages(owner) || state.revision != insightState(app,owner).revision) emptyList()
    else facts.filter(state::accepts)
}

internal suspend fun refreshInsights(model: CampusModel, journal: JournalSession, cache: InsightFeedCache, records: HomeRecords,
                                     local: (InsightReport) -> Unit): InsightReport {
    val context = model.getApplication<Application>()
    val owner = journal.owner
    val state = insightState(context,owner)
    val academic = model.academicRevision
    val version = journal.version
    fun valid() = model.reader == owner && model.account?.canUse(owner,Instant.now().epochSecond) == true
    if (owner == GUEST || !valid() || state.enabled.isEmpty() && state.watches.isEmpty())
        return InsightReport(emptyList(),emptyList(),state,academic,version)
    val now = LocalDateTime.now(beijing)
    val today = now.toLocalDate()
    val warnings = mutableListOf<String>()
    val facts = mutableListOf<InsightFact>()
    val goals = mutableListOf<String>()
    val progress = mutableMapOf<String,String>()
    var tasks = emptyList<LocalTask>()
    var timed = emptyList<TimedPlan>()
    suspend fun read(source: CampusSource, block: suspend () -> List<InsightFact>) {
        if (!state.include(source)) return
        try {
            if (!valid()) throw CancellationException()
            val values = block()
            facts += values
            if (values.isEmpty()) warnings += "${source.label}暂无可核实条目"
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { warnings += "${source.label}未能核实" }
    }
    read(CampusSource.TASKS) {
        journal.read {
            val open = (today(today) + upcoming(today)).filter { it.finished == null }
            if (CampusSource.TASKS in state.enabled) {
                tasks = open
                timed = timedPlans()
                for (goal in agentGoals().filter { it.status == "进行中" }.sortedBy { it.priority }) {
                    goals += goal.title
                    val linked = goalTasks(goal.id)
                    val done = linked.count { it.finished != null }
                    for (task in linked.filter { it.finished == null }) progress.putIfAbsent(task.id,
                        "「${goal.title}」关联待办已勾选 $done/${linked.size}。")
                }
            }
            open.filter { it.date <= today }.map {
                InsightFact(CampusSource.TASKS,it.id,it.title,"计划于 ${it.date}，当前未勾选完成。",revision=it.date.toString())
            }
        }
    }
    val week = if (state.include(CampusSource.ROOMS) || state.include(CampusSource.SCHEDULE))
        model.weeks.singleOrNull { it.onDate(today) != null } else null
    read(CampusSource.SCHEDULE) {
        require(model.academic && week != null && week.onDate(today) != null)
        scheduleFacts(week,today.minusDays(today.dayOfWeek.value - 1L)) { classTimes(context,owner,it) }
    }
    val observed = mutableListOf<CampusSource>()
    for ((source,section) in mapOf(CampusSource.EXAMS to "exams",CampusSource.GRADES to "scores",CampusSource.GPA to "gpa")) read(source) {
        require(model.academic)
        if (source != CampusSource.EXAMS && context.getSharedPreferences("school-display",Context.MODE_PRIVATE)
                .getBoolean(owner,false)) {
            warnings += "${source.label}已隐藏"
            return@read emptyList()
        }
        val items = requireNotNull(records.await()[section]).getJSONArray("items")
        withContext(Dispatchers.Default) { academicFacts(source,items,now) }.also { observed += source }
    }
    read(CampusSource.ROOMS) {
        require(model.academic && week != null &&
            week.dates.getOrNull(today.dayOfWeek.value-1) == today.format(DateTimeFormatter.ofPattern("MM/dd")))
        val batch = requireNotNull(model.academics.cached(owner,"rooms")).getJSONObject("batch")
        val stamp = batch.getString("checked_at")
        require(batch.getString("term") == week.term && Instant.parse(stamp).atZone(beijing).toLocalDate() == today)
        val day = today.dayOfWeek.value - 1
        withContext(Dispatchers.Default) {
            val rooms = roomEntries(roomsForWeek(batch,week.number)).filter {
                !it.ambiguous && it.known(day) && it.days[day].isNotEmpty()
            }
            val selected = state.watches.filter { it.source == CampusSource.ROOMS }.map { it.title }
            rooms.sortedByDescending { it.name in selected }.take(selected.size + 2).map {
                val periods = it.days[day].joinToString("、") { slot -> "${slot*2-1}–${slot*2}" }
                InsightFact(CampusSource.ROOMS,it.name,it.name,"今日空闲节次 $periods",today,checked(stamp))
            }
        }
    }
    // 本机资料已可计算建议，校园栏目和日报不应阻塞它。预览不写历史、不通知、不触发模型。
    suspend fun summarize(input: InsightState) = withContext(Dispatchers.Default) {
        input.compare(facts,tasks,goals,today,timed).map { note ->
            val contextLine = if (note.fact.source == CampusSource.TASKS) progress[note.fact.id] else null
            if (contextLine == null) note else note.copy(reason=contextLine + note.reason)
        }
    }
    if (publicFeeds.keys.any { state.include(it) } || state.include(CampusSource.DAILY)) {
        val preview = InsightState(JSONObject(state.data.toString()))
        val notes = summarize(preview)
        if (valid() && version == journal.version && academic == model.academicRevision) {
            local(InsightReport(notes,warnings.toList(),preview,academic,version))
        }
    }
    // 待办更改或教务缓存到达时，复用同一页面已核对的公共信息。
    val stamp = Instant.now()
    if (cache.revision == state.revision && stamp < cache.until && publicFeeds.keys.none { state.include(it) }) {
        facts += cache.articles.values.flatten().filter { it.expires == null || it.expires > stamp }
        warnings += cache.warnings
    } else {
        val status = mutableMapOf<String,String>()
        val count = warnings.size
        val offset = facts.size
        if (cache.revision != state.revision) cache.articles.clear()
        for (source in publicFeeds.keys) read(source) {
            if (status.isEmpty()) model.feed("sources").items().forEach { status[it.getString("channel")] = it.getString("state") }
            val channels = if (source == CampusSource.JOBS) listOf("job","internship","fair","startup")
                else listOf(publicFeeds.getValue(source).channel)
            if (channels.any { status[it] !in setOf("ready","empty") }) warnings += "${source.label}有栏目尚未更新"
            if (channels.none { status[it] == "ready" }) emptyList()
            else publicFacts(model,source,state,status,stamp,cache.articles[source].orEmpty(),owner)
        }
        read(CampusSource.DAILY) {
            val report = DailyReport(DailyDevice(context,owner).request("latest").getJSONObject("report"))
            report.pages.values.flatten().filterNot { it.withdrawn }.distinctBy { it.id }.map {
                InsightFact(CampusSource.DAILY,it.id,it.title,it.source,checked=report.date,revision=report.date,
                    link=listOf(it.original,it.url,report.url).firstOrNull(::validDailyLink).orEmpty())
            }
        }
        cache.articles.clear()
        cache.articles.putAll(facts.drop(offset).groupBy { it.source })
        cache.warnings.clear()
        cache.warnings += warnings.drop(count)
        cache.revision = state.revision
        cache.until = stamp.plusSeconds(300)
    }
    val base = summarize(state)
    val extra = withContext(Dispatchers.IO) {
        JournalStore(context,owner).use { store ->
            store.multiGoalRisks(context,state,Instant.now()) +
                AgentTaskStore(store).list().filterNot { model.campusDenied && it.kind.source != CampusSource.TASKS }
                    .mapNotNull { it.homeNote(state,Instant.now()) }
        }
    }
    val notes = (extra + base).sortedByDescending { it.rank }
    if (!valid() || journal.version != version || model.academicRevision != academic) throw CancellationException()
    // 本机汇总和委托可能跨来源，不作为后台模型输入。
    val first = notes.firstOrNull()?.takeIf { it in base }
    val paid = if (first == null) false else try {
        val policy = ModelPolicy.read(ModelLedger(context,owner).snapshot().optJSONObject("policy"))
        policy.background != null && policy.limits.valid && first.fact.source in policy.sources
    } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    val result = insightState(context,owner) { current ->
        if (current.revision != state.revision) throw CancellationException()
        for (key in publicFeeds.keys.map { "feed-${it.name}" } + "history") current.data.put(key,state.data.opt(key))
        for (source in observed) current.data.put("observed-${source.name}",true)
        current.data.put("warnings",warnings.joinToString("。"))
        current.select(first?.takeIf { paid && !current.ignored(it.fact.key) }?.candidate)
    }
    if (valid() && result.candidate() != null && !result.data.has("advice")) scheduleAdvice(context,owner)
    return InsightReport(notes.filterNot { result.ignored(it.fact.key) },warnings,result,academic,version)
}
