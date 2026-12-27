package cn.youpu.campus

import android.app.Application
import android.content.Context
import kotlinx.coroutines.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

internal fun assignmentRequest(text: String): Assignment? {
    if (!Regex("(持续|一直|长期|每天|定期).{0,8}(关注|跟进|跟踪|汇总|留意|提醒|整理|简报|检查|核对|盯)|帮我盯|有.{0,10}告诉我").containsMatchIn(text) ||
        Regex("不要|停止|关闭|取消|如何|怎么|不用|别再|不想|不再").containsMatchIn(text)) return null
    return when {
        Regex("竞赛|大赛|比赛").containsMatchIn(text) -> Assignment.CONTEST
        Regex("实习|校招|招聘").containsMatchIn(text) -> Assignment.JOB
        "讲座" in text -> Assignment.TALK
        "资料" in text -> Assignment.MATERIAL
        "简报" in text -> Assignment.BRIEF
        Regex("复习|学习|考研").containsMatchIn(text) -> Assignment.STUDY
        else -> null
    }
}

internal fun assignmentKeyword(text: String): String {
    val match = Regex("""(?:关注|跟进|跟踪|留意|盯着?)\s*([^，。？！,!?]{1,24}?)(?:竞赛|大赛|比赛|校招|实习|招聘|讲座|复习|学习|资料)""")
        .find(text) ?: return ""
    return match.groupValues[1].trim().removeSuffix("的").trim()
        .takeUnless { it in setOf("适合我","我","相关","所有","一下","合适","学校") }.orEmpty()
}

private fun String.containsAny(vararg words: String) = words.any { it in this }

internal object AgentCoordinator {
    val changes = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity=8)

    // 只比较报名信息中列明的对象。年级、专业、团队等额外要求仍需核实。
    private fun eligibility(task: AgentTask, fact: InsightFact): Boolean? {
        if (task.kind != Assignment.CONTEST || task.audience.isBlank()) return null
        val raw = fact.audience?.trim()?.removePrefix("仅限") ?: return null
        val groups = raw.split("、","，",","," · ").map { it.trim() }
        if (groups.any { it !in setOf("本科生","研究生") }) return null
        return task.audience in groups
    }
    // 仅用明确的活动起止时段判重叠。报名截止和公告发布时间都不能当成比赛时间。
    fun evaluate(task: AgentTask, facts: List<InsightFact>, plans: List<TimedPlan>, now: Instant,
                 session: String = campusSession): AgentTask {
        val eligible = facts.asSequence().filter { fact ->
            val label = fact.title + " " + fact.detail
            fact.source == task.kind.source && (fact.expires == null || fact.expires > now) &&
                label.contains(task.keyword,ignoreCase=true) && when (task.kind) {
                    Assignment.CONTEST -> label.containsAny("竞赛","比赛","大赛","挑战赛") &&
                        !label.containsAny("获奖名单","结果公示","取消举办","报名已结束")
                    Assignment.MATERIAL -> label.containsAny("资料","整理","文献","论文","笔记","材料","答辩","报告")
                    Assignment.STUDY -> label.containsAny("学习","复习","作业","考研","练习","备考","刷题") || task.keyword.isNotBlank()
                    else -> true
                }
        }.distinctBy { it.ref }.take(24)
        val matches = eligible.map { fact ->
            val fits = eligibility(task,fact)
            val detail = buildList {
                add(fact.detail.take(240))
                if (task.kind.source != CampusSource.TASKS) {
                    if (task.kind == Assignment.CONTEST) add(when (fits) {
                        true -> "报名对象匹配，其他条件请核实原文"
                        false -> "报名对象与你填写的身份不符"
                        null -> "参赛资格待核实"
                    })
                    if (task.kind == Assignment.JOB) add("岗位资格请对照原文核实")
                    if (fact.expires == null && "截止" !in fact.detail) add("截止时间待核实")
                }
                if (task.comparePlans) {
                    val blocked = plans.filter { plan -> plan.slots.any { slot ->
                        fact.occupied.any { slot.first <= it.last && it.first <= slot.last }
                    } }
                    add(when {
                        fact.occupied.isEmpty() -> "活动时段待核实，暂不能判断冲突"
                        blocked.isNotEmpty() -> "与「" + blocked.first().title + "」重叠，建议核对安排"
                        else -> "与已知待办时段无重叠"
                    })
                }
            }.filter { it.isNotBlank() }.joinToString(" · ")
            // 栏目重新抓取和修订序号变化不单独触发新消息。截止、活动区间与实际冲突变化参与去重。
            val evidence = listOf(fact.ref,fact.title,detail,fact.day,fact.expires,fact.occupied).joinToString("\u0000")
            TaskFinding(fact.id,readOwner("match",evidence),fact.title,detail,fact.expires?.epochSecond ?: 0,fits == false)
        }.sortedBy { it.mismatch }.toList()
        val decision = matches.any { !it.mismatch && it.version !in task.seen }
        return task.copy(status=if (decision) WorkStatus.DECIDE else WorkStatus.WAITING, version=task.version+1,
            matches=matches,checked=now.epochSecond,problem="",
            checkedSession=if (task.kind.source == CampusSource.TASKS) "" else session)
    }

    private fun tasks(db: JournalStore, day: LocalDate) =
        (db.today(day) + db.upcoming(day)).filter { it.finished == null }.distinctBy { it.id }
            .sortedWith(compareBy<LocalTask> { it.date }.thenBy { it.deadline }).map {
                InsightFact(CampusSource.TASKS,it.id,it.title,"计划于 ${it.date}，尚未勾选。",revision="${it.date}/${it.deadline}")
            }

    fun checkGuest(db: JournalStore) {
        require(db.owner == GUEST)
        val store = AgentTaskStore(db)
        val now = Instant.now()
        val facts = tasks(db,LocalDate.now(beijing))
        for (old in store.list()) {
            val run = old.begin(now,setOf(CampusSource.TASKS)) ?: continue
            val next = evaluate(run,facts,emptyList(),now)
            if (old.status != next.status || old.matches != next.matches || old.problem.isNotBlank()) store.replace(old,next)
        }
    }

    // 前台和原有消息工作器共用这条路径。来源相同的委托只读取一次，个人条件只在手机上过滤。
    suspend fun refresh(context: Context, owner: String, cause: RefreshCause = RefreshCause.MANUAL) = withContext(Dispatchers.IO) {
        val app = context.applicationContext as Application
        val device = DeviceSession(app)
        suspend fun active() = app.currentMessages(owner) && device.restore()?.canUse(owner,Instant.now().epochSecond) == true
        if (!app.currentMessages(owner)) return@withContext
        JournalStore(app,owner).use { db ->
            val store = AgentTaskStore(db)
            val now = Instant.now()
            val tasks = store.list().filter { it.shouldRefresh(cause,now) }
            if (tasks.isEmpty() || !active()) return@use
            val state = insightState(app,owner)
            val day = LocalDate.now(beijing)
            val groups = tasks.mapNotNull { task ->
                if (task.until <= now) {
                    store.replace(task,task.pause().copy(problem="委托已到期，续期后再检查"))
                    return@mapNotNull null
                }
                task.begin(now,state.enabled)?.takeIf { store.replace(task,it) }
            }.groupBy { it.kind.source }
            suspend fun valid() = active() && insightState(app,owner).revision == state.revision
            coroutineScope {
                for ((source,assigned) in groups) launch {
                    suspend fun checkSource(): Boolean {
                        if (!valid()) return false
                        if (assigned.none(store::current)) return false
                        val session = campusSession
                        val facts = if (source == CampusSource.TASKS) {
                            tasks(db,day)
                        } else {
                            val filter = when (source) {
                                CampusSource.NOTICES -> FeedFilter("today","notice")
                                CampusSource.LECTURES -> FeedFilter("today","lecture")
                                else -> FeedFilter("employment")
                            }
                            if (!DeviceSession.connected(app)) {
                                ContentCache.resetSession()
                                throw java.io.IOException()
                            }
                            val response = device.request(owner,"campus/articles?"+filter.query())
                            response.items().map { articleFact(source,Article(it)) }
                        }
                        for (run in assigned) {
                            if (!valid()) return false
                            if (!store.current(run)) continue
                            val result = evaluate(run,facts,if (run.comparePlans) db.timedPlans() else emptyList(),Instant.now(),session)
                            if (!valid() || Instant.now() >= run.until) return false
                            store.replace(run,result)
                        }
                        return true
                    }
                    try {
                        val done = if (cause != RefreshCause.MANUAL) AgentWork.runBackground(app) { checkSource() }
                            else AgentWork.run { checkSource() }
                        if (done != true) for (run in assigned) store.replace(run,run.copy(
                            version=run.version+1,status=WorkStatus.WAITING,problem="等待设备空闲或重新核对授权"))
                    } catch (e: CancellationException) {
                        for (run in assigned) store.replace(run,run.copy(version=run.version+1,status=WorkStatus.WAITING))
                        throw e
                    } catch (error: Exception) {
                        val denied = error is ApiError && error.status in setOf(401,403)
                        if (denied && source != CampusSource.TASKS) {
                            store.revoke(campusFeedSources)
                        } else for (run in assigned) store.replace(run,run.failed(denied))
                    }
                }
            }
            changes.tryEmit(owner)
        }
    }

    internal fun articleFact(source: CampusSource, article: Article): InsightFact {
        val date = article.facts["eventDate"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val time = article.facts["eventTime"]?.let {
            Regex("""(\d{2}:\d{2})\s*[-~至—]\s*(\d{2}:\d{2})""").matchEntire(it.trim())
        }
        val period = if (date == null || time == null) null else runCatching {
            fun start(i: Int) = date.atTime(LocalTime.parse(time.groupValues[i])).atZone(beijing).toInstant().toEpochMilli()
            (start(1) until start(2)).takeUnless { it.isEmpty() }
        }.getOrNull()
        val detail = listOfNotNull(article.preview(), date?.toString()).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        return InsightFact(source,article.id,article.title,detail,date,revision=article.revision.toString(),
            expires=article.until?.let(Instant::parse),occupied=listOfNotNull(period),audience=article.facts["audience"])
    }
}

internal suspend fun JournalStore.multiGoalRisks(context: Context, state: InsightState, now: Instant): List<InsightNote> {
    if (CampusSource.TASKS !in state.enabled) return emptyList()
    val plan = AgentWork.run(urgent=true) {
        rollingReview(context,LocalDateTime.ofInstant(now,beijing),home=true).unified
    } ?: return emptyList()
    val limit = plan.riskUntil ?: return emptyList()
    if (plan.rejected || limit <= now || plan.netGapMinutes <= 0) return emptyList()
    val fact = InsightFact(CampusSource.TASKS,"weekly-plan","本周安排有时间缺口","请核对本周的联合规划。",
        revision=plan.key,expires=limit)
    if (state.ignored(fact.key)) return emptyList()
    return listOf(InsightNote(fact,"本周还差 ${gapText(plan.netGapMinutes)}。查看取舍并逐项确认，原安排尚未改变。",97,true))
}
