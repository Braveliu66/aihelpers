package cn.youpu.campus

import org.json.JSONObject

// 每次排除不可撤销的项后，它的当前时段又成为占用，需重新核对剩余项。
internal fun PlanReceipt.restorable(
    docs: List<JSONObject>, extras: Map<String,List<StudyWindow>>,
    unchanged: (PlanChange) -> Boolean
): PlanReceipt? {
    val current = docs.associateBy { it.getString("id") }
    val eligible = changes.filter { change ->
        val id = change.after.id
        val doc = current[id] ?: return@filter false
        taskActive(doc) && !doc.optBoolean("paused") && doc.optString("repeat").isBlank() &&
            doc.planTask() == change.after && (change.version == null || change.version == doc.planVersion()) &&
            extras[id].orEmpty() == change.afterExtras && unchanged(change) &&
            (change.before != null || docs.none { id in it.strings("parents") })
    }.toMutableList()
    val occupied = docs.filter { taskActive(it) && !it.optBoolean("paused") }
        .associate { it.getString("id") to it.studyPeriods(extras) }
    do {
        val moving = eligible.map { it.after.id }.toSet()
        val fixed = occupied.filterKeys { it !in moving }.values.flatten()
        val blocked = eligible.removeAll { change ->
            val old = change.before ?: return@removeAll false
            val doc = JSONObject(current.getValue(old.id).toString()).put("date",old.date.toString())
            change.beforeSlot?.restore(doc)
            val restore = listOfNotNull(doc.studyPeriod()) + change.beforeExtras
            restore.any { slot -> fixed.any { it.overlaps(slot) } }
        }
    } while (blocked)
    if (stages.isNotEmpty()) return takeIf { eligible.size == changes.size }
    return if (eligible.isEmpty()) null else copy(changes=eligible)
}

internal fun PlanReceipt.remainingAfter(undone: PlanReceipt): PlanReceipt? {
    val left = changes - undone.changes.toSet()
    return if (left.isEmpty()) null else copy(changes=left)
}
