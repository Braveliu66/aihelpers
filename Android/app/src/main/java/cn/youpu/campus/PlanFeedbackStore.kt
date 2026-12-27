package cn.youpu.campus

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

private const val FEEDBACK = "plan-feedback/"

internal fun JournalStore.trackingPlans() = planning(REVIEW_SETTINGS)?.optBoolean("execution") == true

internal fun JournalStore.clearPlanFeedback() {
    clearPlanning(FEEDBACK)
    for ((key,draft) in planningRecords(STUDY_DRAFTS)) {
        draft.clearStudyOrigins()
        putPlanning(key,draft)
    }
}

internal fun JournalStore.purgePlanFeedback(cutoff: Long) {
    for ((key,row) in planningRecords(FEEDBACK)) {
        if (row.getLong("time") <= cutoff) writableDatabase.delete("planning","name=?",arrayOf(key))
    }
}

internal fun JournalStore.recordPlanDecision(key: String, choice: String) = atomic {
    if (!trackingPlans()) return@atomic
    val id = FEEDBACK + "decision/" + readOwner("plan-decision",LocalDate.now().toString() + choice + key)
    if (planning(id) == null) putPlanning(id,JSONObject().put("time",System.currentTimeMillis()).put("choice",choice))
}

internal fun JournalStore.recordPlanFeedback(receipt: PlanReceipt, proposed: List<PlanItem>, proposedCount: Int,
    saved: Map<String,JSONObject>, origins: Map<String,StudyOrigin>?) {
    if (!trackingPlans()) return
    val progress = studyProgress(receipt.changes.mapNotNull { saved[it.after.id] })
    putPlanning(FEEDBACK + receipt.id,receipt.feedbackRecord(proposed,progress,proposedCount,origins))
}

internal fun JournalStore.undoPlanFeedback(approved: PlanReceipt) {
    val key = FEEDBACK + approved.id
    val row = planning(key) ?: return
    row.undoFeedback(approved)
    putPlanning(key,row)
}

internal fun JournalStore.updatePlanFeedback(item: PlanFeedback, excluded: Boolean = item.excluded,
    effect: PlanEffect = item.effect) = atomic {
    if (!trackingPlans()) throw JournalConflict()
    val row = planning(item.key) ?: throw JournalConflict()
    if (row.getLong("time") != item.time || row.getString("choice") != item.choice) throw JournalConflict()
    putPlanning(item.key,row.put("excluded",excluded).put("effect",effect.name))
}

internal data class PlanFeedbackReport(val records: List<PlanFeedback>, val ideas: List<MorningIdea>)

internal fun JournalStore.planFeedback(today: LocalDate, suggest: Boolean): PlanFeedbackReport {
    val empty = PlanFeedbackReport(emptyList(),emptyList())
    if (!trackingPlans()) return empty
    val cutoff = System.currentTimeMillis() - 30 * 86400000L
    val records = planningRecords(FEEDBACK).filterValues { it.getLong("time") > cutoff }
    if (records.isEmpty()) return empty
    val receipts = planReceipts { FEEDBACK + it in records }.associateBy { FEEDBACK + it.id }
    val tasks = receipts.values.flatMap { it.changes }.map { it.after.id }.toSet()
    val docs = if (tasks.isEmpty()) emptyMap() else taskDocs().filter {
        it.itemId in tasks && !it.inBin && !it.isFolder && !it.optBoolean("purged")
    }.associateBy { it.itemId }
    val progress = studyProgress(docs.values.toList())
    val goals = if (suggest) agentGoals().associateBy { it.id } else emptyMap()
    val links = if (suggest) linksFor() else emptyMap()
    val seen = mutableSetOf<String>()
    val rows = records.entries.sortedByDescending { it.value.getLong("time") }.map { (key,row) ->
        val time = row.getLong("time")
        val items = receipts[key]?.changes.orEmpty().mapNotNull { change ->
            val id = change.after.id
            val before = row.optJSONObject("items")?.optJSONObject(id) ?: return@mapNotNull null
            // 重排后同一勾选只归给最后一次采纳。已删除、转移目标或改期的任务不再作偏好依据。
            if (!seen.add(id)) return@mapNotNull null
            val doc = docs[id] ?: return@mapNotNull null
            change.feedbackItem(before,doc,progress[id],links[id].orEmpty(),goals,time)
        }
        PlanFeedback(key,time,row.getString("choice"),items,row.optBoolean("excluded"),
            PlanEffect.valueOf(row.optString("effect",PlanEffect.UNKNOWN.name)))
    }
    return PlanFeedbackReport(rows,if (suggest) morningIdeas(rows,goals.values.toList(),today) else emptyList())
}

internal suspend fun morningPlanGoals(context: Context, owner: String, today: LocalDate,
    library: AgentLibrary? = null): Set<String> {
    val current = library ?: AgentLibrary(context,owner)
    return if (current.items != null || current.load()) current.memory.planMorningGoals(today) else emptySet()
}
