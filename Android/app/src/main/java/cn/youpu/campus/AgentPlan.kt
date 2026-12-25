package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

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
    val extraGoals: Set<String> = emptySet()
) {
    val goals get() = extraGoals + listOfNotNull(goalId)
}

internal fun validPlan(items: List<PlanItem>, today: LocalDate): Boolean {
    val existing = items.mapNotNull { it.existing?.id }
    return items.isNotEmpty() && existing.distinct().size == existing.size &&
        items.distinctBy { it.title.trim() to it.day }.size == items.size &&
        items.all { it.title.isNotBlank() && it.day >= today && it.existing?.finished == null }
}

// Only incomplete tasks can enter a plan. A changed or completed task blocks the entire undo.
internal data class PlanChange(
    val before: LocalTask?, val after: LocalTask, val oldLinks: Set<String>, val links: Set<String>
) {
    fun matches(current: LocalTask?, currentLinks: Set<String>) = current == after && currentLinks == links
}

internal data class PlanReceipt(val id: String, val time: Long, val changes: List<PlanChange>)

private fun LocalTask.fields() = JSONObject().put("id",id).put("title",title).put("date",date.toString()).put("deadline",deadline)
private fun JSONObject.task() = LocalTask(getString("id"),getString("title"),LocalDate.parse(getString("date")),
    deadline = if (isNull("deadline")) null else getLong("deadline"))
private fun JSONArray.ids() = (0 until length()).map { getString(it) }.toSet()

internal fun encodeChanges(changes: List<PlanChange>) = JSONArray(changes.map {
    JSONObject().put("before",it.before?.fields()).put("after",it.after.fields())
        .put("old",JSONArray(it.oldLinks)).put("links",JSONArray(it.links))
}).toString()

internal fun decodeChanges(text: String) = with(JSONArray(text)) {
    List(length()) { i -> with(getJSONObject(i)) {
        PlanChange(optJSONObject("before")?.task(),getJSONObject("after").task(),
            getJSONArray("old").ids(),getJSONArray("links").ids())
    } }
}
