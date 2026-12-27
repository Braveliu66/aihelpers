package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

internal data class AgentGoal(
    val id: String, val title: String, val parentId: String? = null, val stage: Boolean = false,
    val status: String = "进行中", val standard: String = "", val start: LocalDate? = null,
    val end: LocalDate? = null, val priority: Int = 2, val result: String = "", val minutes: Int = 0
) {
    fun valid() = title.isNotBlank() && priority in 1..3 && minutes >= 0 && parentId != id &&
        (!stage || parentId != null) && (start == null || end == null || start <= end)

    fun encode() = JSONObject().put("title",title).put("parent",parentId).put("stage",stage)
        .put("status",status).put("standard",standard).put("start",start?.toString())
        .put("end",end?.toString()).put("priority",priority).put("result",result).put("minutes",minutes).toString()
}

internal fun decodeGoal(id: String, text: String) = with(JSONObject(text)) {
    AgentGoal(id,getString("title"),optString("parent").ifEmpty { null },getBoolean("stage"),
        getString("status"),getString("standard"),optString("start").takeIf { it.isNotEmpty() }?.let(LocalDate::parse),
        optString("end").takeIf { it.isNotEmpty() }?.let(LocalDate::parse),getInt("priority"),getString("result"),getInt("minutes"))
}

internal data class PlanItem(
    val title: String, val day: LocalDate, val existing: LocalTask? = null, val goalId: String? = null,
    val extraGoals: Set<String> = emptySet(), val start: LocalTime? = null, val end: LocalTime? = null,
    val source: String? = null,
    // null 保留本机分段，空列表明确清除。同步文档始终只写主时段。
    val extraSlots: List<StudyWindow>? = null
) {
    val goals get() = extraGoals + listOfNotNull(goalId)
}

internal fun validPlan(items: List<PlanItem>, today: LocalDate): Boolean {
    val existing = items.mapNotNull { it.existing?.id }
    return items.isNotEmpty() && existing.distinct().size == existing.size &&
        items.distinctBy { it.title.trim() to it.day }.size == items.size &&
        items.all { it.title.isNotBlank() && it.existing?.finished == null &&
            (it.day >= today || it.extraSlots != null && it.existing?.date == it.day && it.existing.title == it.title) &&
            (if (it.start == null) it.end == null else it.end != null && it.start < it.end) &&
            (it.extraSlots.isNullOrEmpty() || it.existing != null) }
}

internal data class PlanStage(val before: AgentGoal?, val after: AgentGoal)

internal data class PlanSlot(val start: String?, val end: String?, val time: String?) {
    fun encode() = JSONObject().put("start",start).put("end",end).put("time",time)
    fun restore(doc: JSONObject) = doc.put("start",start).put("end",end).put("time",time)
}

internal fun JSONObject.planSlot() = PlanSlot(optional("start"),optional("end"),optional("time"))

// 本机加密回执同时记录调整前后的分段。旧版单时段回执缺省为空。
internal data class PlanChange(
    val before: LocalTask?, val after: LocalTask, val oldLinks: Set<String>, val links: Set<String>,
    val beforeSlot: PlanSlot? = null, val afterSlot: PlanSlot? = null, val version: String? = null,
    val beforeExtras: List<StudyWindow> = emptyList(), val afterExtras: List<StudyWindow> = emptyList()
) {
    fun matches(current: LocalTask?, currentLinks: Set<String>) = current == after && currentLinks == links
}

internal data class PlanReceipt(val id: String, val time: Long, val changes: List<PlanChange>,
                                val stages: List<PlanStage> = emptyList()) {
    fun encode() = JSONObject().put("tasks",JSONArray(encodeChanges(changes)))
        .put("stages",JSONArray(stages.map {
            JSONObject().put("id",it.after.id).put("before",it.before?.encode()).put("after",it.after.encode())
        })).toString()
}

internal fun decodePlan(id: String, time: Long, text: String): PlanReceipt {
    // v2–v4 回执只有待办数组。
    if (text.startsWith("[")) return PlanReceipt(id,time,decodeChanges(text))
    val data = JSONObject(text)
    val stages = data.getJSONArray("stages")
    return PlanReceipt(id,time,decodeChanges(data.getJSONArray("tasks").toString()),List(stages.length()) { i ->
        val row = stages.getJSONObject(i)
        val key = row.getString("id")
        PlanStage(row.optional("before")?.let { decodeGoal(key,it) },decodeGoal(key,row.getString("after")))
    })
}

private fun LocalTask.fields() = JSONObject().put("id",id).put("title",title).put("date",date.toString()).put("deadline",deadline)
private fun JSONObject.task() = LocalTask(getString("id"),getString("title"),LocalDate.parse(getString("date")),
    deadline = if (isNull("deadline")) null else getLong("deadline"))
private fun JSONArray.ids() = (0 until length()).map { getString(it) }.toSet()

internal fun encodeChanges(changes: List<PlanChange>) = JSONArray(changes.map {
    JSONObject().put("before",it.before?.fields()).put("after",it.after.fields())
        .put("old",JSONArray(it.oldLinks)).put("links",JSONArray(it.links))
        .put("beforeSlot",it.beforeSlot?.encode()).put("afterSlot",it.afterSlot?.encode()).put("version",it.version)
        .put("beforeExtras",it.beforeExtras.encodeSlots()).put("afterExtras",it.afterExtras.encodeSlots())
}).toString()

internal fun decodeChanges(text: String) = with(JSONArray(text)) {
    List(length()) { i -> with(getJSONObject(i)) {
        PlanChange(optJSONObject("before")?.task(),getJSONObject("after").task(),
            getJSONArray("old").ids(),getJSONArray("links").ids(),
            optJSONObject("beforeSlot")?.planSlot(),optJSONObject("afterSlot")?.planSlot(),optional("version"),
            optJSONArray("beforeExtras").decodeSlots(),optJSONArray("afterExtras").decodeSlots())
    } }
}
