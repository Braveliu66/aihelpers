package cn.youpu.campus

import org.json.JSONObject
import java.time.*

internal fun requestsStudyPicker(text: String) =
    Regex("(?:请)?(?:帮我)?(?:打开)?(?:复习试排|试排复习|安排复习|安排一下复习)[。！!]?").matches(text.trim())

internal data class StudyExam(val key: String, val title: String, val start: LocalDateTime,
                             val epoch: Long, val detail: String) {
    // 名称只用于推荐，重修、补考或同名课程都需本人点选。
    fun matches(doc: JSONObject): Boolean {
        val course = doc.optString("course").trim()
        return if (course.isNotEmpty()) course == title else title in doc.optString("title")
    }
}

private fun localStudyTime(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime()

internal fun studyExams(facts: List<InsightFact>, now: LocalDateTime): List<StudyExam> =
    facts.filter { it.source == CampusSource.EXAMS && it.title.isNotBlank() }.mapNotNull { fact ->
        val start = fact.occupied.singleOrNull()?.first ?: return@mapNotNull null
        val at = localStudyTime(start)
        if (at <= now) null else StudyExam(fact.key,fact.title,at,start,fact.detail)
    }.distinctBy { it.key }.sortedBy { it.start }

internal fun remainingStudyMinutes(minutes: Int, progress: StudyProgress?): Int {
    val total = progress?.total ?: return minutes
    val done = progress.done ?: return minutes
    if (total <= 0 || done !in 0..total) return minutes
    return ((minutes.toLong() * (total-done) + total - 1) / total).toInt()
}

internal fun PlanItem.periods() = listOfNotNull(if (start != null && end != null)
    StudyWindow(day.atTime(start),day.atTime(end)) else null) + extraSlots.orEmpty()

// 手动编辑后或从备选恢复，都用当前可读的课考时段重新检查。其他待办冲突由 planIssue 复核。
internal fun studyIssues(items: List<PlanItem>, busy: List<StudyWindow>, exams: List<StudyExam>,
                         deadlines: Map<String,Long>, now: LocalDateTime,
                         previous: Map<String,List<StudyWindow>> = emptyMap()): Map<String,String> = buildMap {
    for (item in items) {
        val id = item.existing?.id ?: continue
        val limit = deadlines[id]
        val periods = item.periods()
        val original = previous[id].orEmpty() + listOfNotNull(item.source?.let { JSONObject(it).studyPeriod() })
        val active = periods.filter { it.end > now }
        val warning = when {
            item.start == null || item.end == null -> "请选择复习起止时间。"
            limit != null && exams.none { it.epoch == limit } -> "无法核实关联考试，请重新选择。"
            periods.any { it.start < now && it !in original } -> "时段已开始，请另选时间。"
            limit != null && active.any { it.end > localStudyTime(limit) } -> "请安排在考试前完成。"
            active.any { period -> busy.any { it.overlaps(period) } } -> "与课表或考试冲突，请另选时间。"
            else -> null
        }
        if (warning != null) put(id,warning)
    }
}

internal const val STUDY_BINDING = "study-exam/"

// 已有本机关联、暂时读不到考试时保留空值，不能把旧草案当作没有考试的待办。
internal fun StudyDraft.constraints(rows: List<PlanItem>, bindings: Map<String,StudyExam?>,
    goals: List<AgentGoal>, now: LocalDateTime, links: Map<String,Set<String>> = emptyMap(),
    locked: Set<String> = emptySet()): Map<String,String> = buildMap {
    val byId = goals.associateBy { it.id }
    for (row in rows) {
        val id = row.existing!!.id
        if (id in locked) {
            put(id,"原安排已锁定。请先在路线与复盘中解除锁定。")
            continue
        }
        val exam = bindings[id]
        if (id in bindings && exam == null || exam?.key != examKeys[id] || exam?.epoch != deadlines[id]) {
            put(id,"考试关联已变化或暂不可用，请重新核对后试排。")
            continue
        }
        val targets = links[id] ?: setOfNotNull(row.source?.let { JSONObject(it).optString("goal") })
        val periods = row.periods()
        for (goal in targets.flatMap { byId.activeLineage(it) }) {
            if (periods.any { it.end > now && (goal.start != null && it.start.toLocalDate() < goal.start ||
                    goal.end != null && it.end.toLocalDate() > goal.end) })
                put(id,"超出「${goal.title}」的目标日期，请核对复习时段。")
        }
    }
}

// 主待办仍按原契约保存。考试关联只留在本机，不能塞进会同步的标题或备注。
internal fun JournalStore.bindExam(task: String, exam: StudyExam?, permission: Long) {
    if (exam == null) clearPlanning(STUDY_BINDING + task + "/")
    else putPlanning(STUDY_BINDING + task + "/", JSONObject().put("exam",exam.key)
        .put("limit",exam.epoch).put("revision",permission))
}

internal fun JournalStore.studyBindings(docs: List<JSONObject>, exams: List<StudyExam>, permission: Long,
                                        now: Long): Map<String,StudyExam?> {
    val active = docs.mapTo(mutableSetOf()) { it.itemId }
    return buildMap {
        for ((key,value) in planningRecords(STUDY_BINDING)) {
            val task = key.removePrefix(STUDY_BINDING).removeSuffix("/")
            if (task !in active || value.optLong("limit") <= now || value.optLong("revision",-1) != permission) {
                clearPlanning(key)
                continue
            }
            put(task,exams.find { it.key == value.optString("exam") && it.epoch == value.optLong("limit") })
        }
    }
}

internal data class StudyPlanningData(
    val docs: List<JSONObject>, val extras: Map<String,List<StudyWindow>>,
    val progress: Map<String,StudyProgress>, val goals: Map<String,AgentGoal>,
    val facts: List<InsightFact>, val exams: List<StudyExam>, val bindings: Map<String,StudyExam?>,
    val drafts: List<StudyDraft>, val permission: Long, val locks: Set<String> = emptySet()
) {
    val tasks = docs.filter { taskActive(it) && !it.optBoolean("paused") && it.optString("repeat").isBlank() }
    fun goal(task: JSONObject) = goals[task.optString("goal")]
    fun minutes(task: JSONObject, now: LocalDateTime = LocalDateTime.now()): Int {
        val estimate = task.optInt("minutes").takeIf { it > 0 }
        val amount = progress[task.itemId]
        // 后续时段可能已按剩余题量排过。不能把这段时间当成整份任务再折算一遍。
        if (amount?.total != null) return remainingStudyMinutes(estimate ?: 45,amount)
        return estimate ?: task.studyPeriods(extras).filter { it.end > now }.sumOf { it.minutes }
            .takeIf { it > 0 }?.toInt() ?: 45
    }
}

internal fun JournalStore.studyData(facts: List<InsightFact>, permission: Long): StudyPlanningData {
    val docs = taskDocs()
    val exams = studyExams(facts,LocalDateTime.now())
    return StudyPlanningData(docs,studyExtras(docs),studyProgress(docs),agentGoals().filter { it.status == "进行中" }
        .associateBy { it.id },facts,exams,studyBindings(docs,exams,permission,System.currentTimeMillis()),
        if (owner == GUEST || owner == previewOwner) emptyList() else savedStudyDrafts(docs,permission),permission,
        planning(REVIEW_SETTINGS)?.lockedStudyIds().orEmpty())
}
