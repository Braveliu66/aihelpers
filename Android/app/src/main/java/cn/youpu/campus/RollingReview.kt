package cn.youpu.campus

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.*

internal const val REVIEW_SETTINGS = "review-settings"
internal data class ReviewDay(val date: LocalDate, val planned: Int?, val completed: Int?, val asPlanned: Int?,
    val focus: Int?, val recorded: Int?, val hint: String)
internal data class GoalSuggestion(val goal: AgentGoal, val route: RoutePlan, val key: String,
    val rejected: Boolean, val history: String, val reason: String)
internal data class ReviewReport(val settings: JSONObject, val enabled: Boolean, val days: List<ReviewDay>,
    val facts: List<InsightFact>, val suggestions: List<GoalSuggestion>, val remaining: List<String> = emptyList(),
    val bindings: Map<String,StudyExam?> = emptyMap(), val unified: UnifiedPlan? = null)

internal fun JournalStore.updateReviewSettings(key: String, value: Any) = atomic {
    putPlanning(REVIEW_SETTINGS,(planning(REVIEW_SETTINGS) ?: JSONObject()).put(key,value))
    if (key == "execution" && value == false) {
        clearPlanning("day/")
        clearPlanning("choice/")
        clearPlanFeedback()
    }
}

internal fun JournalStore.linksFor(): Map<String,Set<String>> {
    val result = mutableMapOf<String,MutableSet<String>>()
    readableDatabase.rawQuery("SELECT task,goal FROM goal_task",null).use {
        while (it.moveToNext()) result.getOrPut(it.getString(0)) { mutableSetOf() }.add(it.getString(1))
    }
    return result
}

internal fun JournalStore.keepWeeklyPlan(plan: UnifiedPlan) = atomic {
    putPlanning("decision/weekly",JSONObject().put("key",plan.key))
    recordPlanDecision(plan.key,"维持原计划")
}

internal fun JournalStore.rememberChoice(item: GoalSuggestion, operation: String?) {
    if (operation == null) recordPlanDecision(item.key,"先不调整")
    val record = JSONObject().put("date",LocalDate.now().toString()).put("accepted",operation != null)
    if (operation != null) record.put("operation",operation)
    putPlanning("decision/"+item.goal.id,record.put("key",item.key))
    if (planning(REVIEW_SETTINGS)?.optBoolean("execution") == true)
        putPlanning("choice/"+item.goal.id+"/"+item.key,record)
}

internal fun dailyStudyIds(today: LocalDate, docs: List<JSONObject>, extras: Map<String,List<StudyWindow>>) =
    docs.filter { doc -> taskActive(doc) && !doc.optBoolean("paused") &&
        (doc.optString("date") == today.toString() || extras[doc.itemId].orEmpty().any { it.start.toLocalDate() == today })
    }.map { it.itemId }.distinct()

internal fun studyRemainders(docs: List<JSONObject>, progress: Map<String,StudyProgress>) = docs.mapNotNull { doc ->
    if (!taskActive(doc) || doc.optBoolean("paused")) return@mapNotNull null
    val value = progress[doc.itemId] ?: return@mapNotNull null
    val total = value.total ?: return@mapNotNull null
    val done = value.done ?: return@mapNotNull null
    if (done < total) "${doc.optString("title")} · $done/$total，剩余 ${total-done}" else null
}

// 当前设备首次观察到的当日计划。没有进入过应用的日子保持“未知”，不从后来的任务倒推。
private fun JournalStore.trackDay(today: LocalDate, docs: List<JSONObject>, extras: Map<String,List<StudyWindow>>) = atomic {
    val key = "day/$today"
    if (planning(key) == null && planning(REVIEW_SETTINGS)?.optBoolean("execution") == true) {
        val ids = dailyStudyIds(today,docs,extras)
        putPlanning(key,JSONObject().put("ids",JSONArray(ids)))
    }
}

private suspend fun JournalStore.reviewDays(context: Context, settings: JSONObject, today: LocalDate): List<ReviewDay> {
    val execution = settings.optBoolean("execution")
    val focus = settings.optBoolean("focus")
    val structured = settings.optBoolean("structured")
    val text = settings.optBoolean("text")
    val mood = settings.optBoolean("mood")
    return (0L..13L).map { offset ->
        val date = today.minusDays(offset)
        val diary = if (structured || text || mood) entry(date)?.entry else null
        val minutes = if (focus) FocusStore.get(context).total(owner,date,ZoneId.systemDefault())?.ms?.div(60000)?.toInt() else null
        val baseline = if (execution) planning("day/$date")?.optJSONArray("ids") else null
        val plannedDone = baseline?.let { ids ->
            val completedIds = mutableSetOf<String>()
            val start = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val until = date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            readableDatabase.rawQuery("SELECT DISTINCT id FROM task_work WHERE day=? AND finished>=? AND finished<?",
                arrayOf(date.toString(),start.toString(),until.toString())).use { c ->
                while (c.moveToNext()) completedIds.add(c.getString(0))
            }
            (0 until ids.length()).count { ids.getString(it) in completedIds }
        }
        ReviewDay(date,baseline?.length(),if (execution) count(date) else null,plannedDone,
            minutes, if (structured) diary?.done else null,reviewHint(diary,text,mood))
    }
}

internal fun reviewPace(days: List<ReviewDay>, minutes: Int): Pair<Int,String> {
    val recorded = days.drop(1).take(7).filter { (it.planned ?: 0) > 0 && (it.asPlanned ?: 0) > 0 }
    if (recorded.count { it.asPlanned!! < it.planned!! } >= 3 && minutes > 25)
        return 25 to "过去七个完整日中，至少三天仅勾选了部分原计划，未指定时长的任务试排 25 分钟。"
    return minutes to ""
}

private fun JournalStore.suggest(goal: AgentGoal, goals: List<AgentGoal>, docs: List<JSONObject>,
    links: Map<String,Set<String>>, facts: List<InsightFact>, settings: JSONObject,
    now: LocalDateTime, pace: Pair<Int,String>, extras: Map<String,List<StudyWindow>>,
    bindings: Map<String,StudyExam?>, progress: Map<String,StudyProgress>,
    claimed: Set<String>, reservations: List<StudyWindow>): GoalSuggestion {
    val stages = goals.filter { it.stage && it.parentId == goal.id }
    val route = planRoute(goal,stages,docs,links,facts,now,settings.optInt("from",18),settings.optInt("until",21),
        pace.first,extras,bindings,progress,claimed,reservations,settings.optLong("rest",15))
    // 忽略核实时间、随机生成的阶段 ID 和当前分钟。仅实质变化才重新开口。
    val periods = route.allocation.items.mapNotNull { it.source?.let(::JSONObject)?.studyPeriod() } +
        route.allocation.missing.mapNotNull { it.original?.studyPeriod() }
    val collisions = facts.filter { fact ->
        listOf(fact).lessonWindows().any { window -> periods.any { window.overlaps(it) } }
    }.map { it.key }.sorted()
    val key = readOwner("route",listOf(goal,stages,route.allocation.items.map { it.title to it.existing?.id },
        route.allocation.missing.map { it.title },route.reasons,collisions,
        settings.optInt("from",18),settings.optInt("until",21),pace.first).joinToString())
    val decision = planning("decision/"+goal.id)
    val rejected = decision?.optString("key") == key && !decision.optBoolean("accepted")
    val history = if (settings.optBoolean("execution")) {
        val choices = planningRecords("choice/"+goal.id+"/").values
        val applied = choices.count { it.optBoolean("accepted") }
        if (choices.isEmpty()) "" else "曾采纳 $applied 次 · 搁置 ${choices.size-applied} 次"
    } else ""
    return GoalSuggestion(goal,route,key,rejected,history,pace.second)
}

internal suspend fun JournalStore.rollingReview(context: Context, now: LocalDateTime, home: Boolean = false,
    library: AgentLibrary? = null, favoredGoal: String? = null): ReviewReport {
    val settings = planning(REVIEW_SETTINGS) ?: JSONObject()
    val guest = owner == GUEST || owner == previewOwner
    val state = if (guest) null else insightState(context,owner)
    val enabled = guest || state != null && CampusSource.TASKS in state.enabled
    val empty = ReviewReport(settings,enabled,emptyList(),emptyList(),emptyList())
    if (!enabled) return empty
    val goals = agentGoals()
    val byId = goals.associateBy { it.id }
    val active = goals.filter { !it.stage && byId.activeLineage(it.id).isNotEmpty() }.sortedBy { it.priority }
    val execution = settings.optBoolean("execution")
    if (home && active.isEmpty() && !execution) return empty
    val docs = taskDocs()
    val extras = studyExtras(docs)
    if (execution) trackDay(now.toLocalDate(),docs,extras)
    if (home && active.isEmpty()) return empty
    val progress = if (execution) studyProgress(docs) else emptyMap()
    val days = reviewDays(context,settings,now.toLocalDate())
    val pace = reviewPace(days,settings.optInt("minutes",45))
    val links = linksFor()
    val facts = if (guest) emptyList() else companionSchedule(context,owner,settings.optBoolean("weeks"))
    val bindings = studyBindings(docs,studyExams(facts,now),state?.revision ?: -1L,System.currentTimeMillis())
    val morning = if (execution && active.isNotEmpty()) morningPlanGoals(context,owner,now.toLocalDate(),library)
        else emptySet()
    val unified = if (active.isEmpty()) null else unifiedPlan(goals,docs,links,facts.lessonWindows(),now,settings,
        extras,progress,bindings,state?.revision ?: -1L,pace.first,favoredGoal,morning,
        planning(WEEKLY_UNDO_VERSION)?.optString("id").orEmpty()).let {
        if (planning("decision/weekly")?.optString("key") == it.key) it.copy(rejected=true,riskUntil=null) else it
    }
    // 周计划只分配一次。后续阶段共用同一组占用，已分配或已计入缺口的共享待办不再试排。
    val claimed = (settings.lockedStudyIds() + unified?.tasks.orEmpty().keys).toMutableSet()
    val reservations = unified?.items.orEmpty().flatMap { it.periods() }.toMutableList()
    val suggestions = active.map { goal ->
        val suggestion = suggest(goal,goals,docs,links,facts,settings,now,pace,extras,bindings,progress,claimed,reservations)
        val allocation = suggestion.route.allocation
        allocation.items.mapNotNullTo(claimed) { it.existing?.id }
        allocation.missing.mapNotNullTo(claimed) { it.original?.itemId }
        allocation.items.flatMapTo(reservations) { it.periods() }
        suggestion
    }
    if (state != null && state.revision != insightState(context,owner).revision) return empty.copy(enabled=false)
    return ReviewReport(settings,true,days,facts,suggestions,if (home) emptyList() else studyRemainders(docs,progress),bindings,unified)
}

internal suspend fun reviewGoalProgress(context: Context, owner: String): String? = withContext(Dispatchers.IO) {
    if (owner == GUEST || owner == previewOwner) return@withContext null
    JournalStore(context,owner).use { store ->
        val now = LocalDateTime.now()
        val report = store.rollingReview(context,now,home=true)
        if (!report.enabled) return@use null
        val ready = report.suggestions.filterNot { it.rejected }
        val gaps = ready.sumOf { it.route.allocation.missing.size }
        val week = report.unified?.takeUnless { it.rejected }
        when {
            week != null && week.netGapMinutes > 0 -> "本周净缺 ${gapText(week.netGapMinutes)}，查看目标取舍"
            week != null && week.missingMinutes > 0 -> "还有 ${week.missingMinutes} 分钟未排入，核对截止和连续空档"
            week != null && week.items.isNotEmpty() -> "本周有 ${week.items.size} 项调整草案，点此逐项核对"
            gaps > 0 -> "有待办暂时排不下，查看时间缺口"
            ready.any { it.route.allocation.items.any { p -> p.existing != null } } -> "有新的调整草案，点此核对时段"
            now.dayOfWeek == DayOfWeek.SUNDAY && report.settings.optBoolean("execution") -> "本周回顾已就绪，看看下周的安排"
            ready.any { it.route.proposed.isNotEmpty() } -> "目标可以拆成阶段，查看路线草案"
            else -> null
        }
    }
}
