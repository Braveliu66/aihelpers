package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

internal const val CURRENT_STUDY = "study-draft/current"
internal const val STUDY_DRAFTS = "study-draft/"

internal data class StudyOrigin(val start: String, val stamp: String)

internal fun studyTimeStamp(start: String?, end: String?, extras: List<StudyWindow>) =
    readOwner("study-times",listOf(start,end,extras).toString())

internal data class StudyDraftSource(val goals: List<AgentGoal>, val docs: List<JSONObject>,
                                    val extras: Map<String,List<StudyWindow>>)

internal fun JournalStore.studyDraftSource(): StudyDraftSource {
    val docs = taskDocs()
    return StudyDraftSource(agentGoals(),docs,studyExtras(docs))
}

// 普通试排只移动已有待办。选择以任务为单位，分段沿用同一个待办 ID 和一次回执。
internal data class StudyDraft(
    val items: List<PlanItem>,
    val deadlines: Map<String,Long> = emptyMap(),
    val permission: Long = -1L,
    val expectedExtras: Map<String,List<StudyWindow>>? = null,
    val selected: Set<String> = emptySet(),
    val name: String = "当前草案",
    val key: String = "",
    val changed: Set<String> = emptySet(),
    val trimmed: Boolean = false,
    val examKeys: Map<String,String> = emptyMap(),
    val id: String = UUID.randomUUID().toString(),
    val origins: Map<String,StudyOrigin> = emptyMap()
) {
    val chosen get() = items.filter { it.existing!!.id in selected }
    fun operation() = readOwner("study-operation",id + JSONArray(selected.sorted()))

    // 只从首次试排取原建议。未开启跟踪时保存的草案，重开后不能反推最初的建议。
    fun proposalOrigins() = if (key.isNotEmpty()) origins else items.associate { row ->
        row.existing!!.id to StudyOrigin(row.start!!.toString(),studyTimeStamp(
            row.day.atTime(row.start).toString(),row.day.atTime(row.end!!).toString(),row.extraSlots.orEmpty()))
    }

    // 同一方案重新保存沿用操作号。另存的备选可以单独核对同一批待办。
    fun forStorage(nextKey: String, title: String) = copy(key=nextKey,name=title,trimmed=false,
        id=if (nextKey == key || key.isEmpty() && nextKey == CURRENT_STUDY) id else UUID.randomUUID().toString())
}

internal fun JournalStore.handledStudyOperation(operation: String) =
    readableDatabase.rawQuery("SELECT 1 FROM plan WHERE id=?",arrayOf(operation)).use { it.moveToFirst() }

internal fun StudyDraft.issues(docs: List<JSONObject>, extras: Map<String,List<StudyWindow>>,
    goals: List<AgentGoal>, today: LocalDate, external: Map<String,String>): Map<String,String> {
    val issues = external.toMutableMap()
    for (item in items) {
        val id = item.existing!!.id
        if (id in changed) issues[id] = "原待办或其他方案已调整，请先核对。"
        if (expectedExtras != null && expectedExtras[id].orEmpty() != extras[id].orEmpty())
            issues[id] = "原时段已修改，请重新试排。"
    }
    // 同批移走的任务可能腾出空档。若它无法提交，将原时段放回，再核对依赖该空档的行。
    do {
        val moving = chosen.filterNot { it.existing!!.id in issues }.associateBy { it.existing!!.id }
        val projected = docs.associate { doc ->
            val id = doc.getString("id")
            id to (moving[id]?.adjustedDoc(doc) ?: doc)
        }
        val slots = extras + moving.mapValues { (id,row) -> row.extraSlots ?: extras[id].orEmpty() }
        for (item in items) {
            val id = item.existing!!.id
            if (id in issues) continue
            val others = docs.map { if (it.getString("id") == id) it else projected.getValue(it.getString("id")) }
            // 自己的历史分段必须用原值判断，不能把刚改到过去的分段当成历史。
            val problem = planIssue(listOf(item),emptyList(),goals,others,today,slots + (id to extras[id].orEmpty()))
            if (problem != null) issues[id] = problem
        }
    } while (moving.keys.any { it in issues })
    return issues
}

private fun sourceStamp(doc: JSONObject, extras: List<StudyWindow>) =
    readOwner("study-source",doc.planVersion()+extras.toString())

// 不复制完整待办、标题、教务原文或对话。重开时按本人当前待办读取，指纹只用于发现变更。
internal fun StudyDraft.record(proposals: Map<String,StudyOrigin> = emptyMap()) =
    JSONObject().put("id",id).put("name",name).put("permission",permission)
    .put("items",JSONArray(items.map { row ->
        val task = row.existing!!
        val id = task.id
        val start = row.day.atTime(row.start!!)
        val end = row.day.atTime(row.end!!)
        val extra = row.extraSlots
        val last = maxOf(end,(extra ?: expectedExtras?.get(id)).orEmpty().maxOfOrNull { it.end } ?: end)
        val expires = listOfNotNull(last.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            task.deadline,deadlines[id]).min()
        JSONObject().put("id",id).put("source",sourceStamp(JSONObject(row.source!!),expectedExtras?.get(id).orEmpty()))
            .put("start",start.toString()).put("end",end.toString()).put("expires",expires)
            .put("deadline",deadlines[id]).put("exam",examKeys[id])
            .put("proposed",proposals[id]?.start).put("stamp",proposals[id]?.stamp)
            .put("selected",id in selected).put("review",id in changed)
            .put("goals",JSONArray(row.goals)).put("extra",extra?.encodeSlots())
    }))

internal fun JSONObject.clearStudyOrigins() {
    for (row in items()) {
        row.remove("proposed")
        row.remove("stamp")
    }
}

internal fun JSONObject.liveRows(now: Long, docs: Map<String,JSONObject>?) = items().filter { row ->
    val doc = docs?.get(row.getString("id"))
    row.getLong("expires") > now && (docs == null || doc != null && taskActive(doc) &&
        (doc.planTask().deadline ?: Long.MAX_VALUE) > now)
}

internal fun JSONObject.restoreStudyDraft(key: String, docs: Map<String,JSONObject>, extras: Map<String,List<StudyWindow>>,
    permission: Long, now: Long): StudyDraft? {
    if (getLong("permission") != permission) return null
    val live = liveRows(now,docs)
    if (live.isEmpty()) return null
    val selected = mutableSetOf<String>()
    val changed = mutableSetOf<String>()
    val deadlines = mutableMapOf<String,Long>()
    val examKeys = mutableMapOf<String,String>()
    val origins = mutableMapOf<String,StudyOrigin>()
    val rows = live.map { row ->
        val id = row.getString("id")
        val doc = docs.getValue(id)
        if (row.optBoolean("review") || sourceStamp(doc,extras[id].orEmpty()) != row.getString("source")) changed.add(id)
        else if (row.getBoolean("selected")) selected.add(id)
        if (row.has("deadline")) deadlines[id] = row.getLong("deadline")
        row.optional("exam")?.let { examKeys[id] = it }
        row.optional("proposed")?.let { origins[id] = StudyOrigin(it,row.getString("stamp")) }
        val start = LocalDateTime.parse(row.getString("start"))
        val goals = row.getJSONArray("goals")
        PlanItem(doc.getString("title"),start.toLocalDate(),doc.planTask(),
            extraGoals=(0 until goals.length()).map { goals.getString(it) }.toSet(),
            start=start.toLocalTime(),end=LocalDateTime.parse(row.getString("end")).toLocalTime(),
            source=doc.toString(),extraSlots=row.optJSONArray("extra")?.let { it.decodeSlots() })
    }
    return StudyDraft(rows,deadlines,permission,extras,selected,getString("name"),key,changed,
        optBoolean("trimmed") || live.size != items().size,examKeys,
        optString("id").ifBlank { readOwner("legacy-study",key + getJSONArray("items")) },origins)
}

internal fun JournalStore.reviseStudyAccess(previous: Long, current: Long, revoked: Boolean) = atomic {
    for ((prefix,field) in listOf(STUDY_DRAFTS to "permission",STUDY_BINDING to "revision")) {
        if (revoked) clearPlanning(prefix)
        else for ((key,value) in planningRecords(prefix)) {
            // 只切换提醒强度或增加授权时保留选择，不恢复之前已经失效的版本。
            if (value.optLong(field,-1L) == previous) putPlanning(key,value.put(field,current))
            else clearPlanning(key)
        }
    }
}

private fun JournalStore.keepRows(key: String, data: JSONObject, rows: List<JSONObject>) {
    if (rows.isEmpty()) clearPlanning(key)
    else putPlanning(key,data.put("items",JSONArray(rows)))
}

internal fun JournalStore.purgeStudyDrafts() {
    val now = System.currentTimeMillis()
    for ((key,data) in planningRecords(STUDY_DRAFTS)) {
        val live = data.liveRows(now,null)
        if (live.size != data.items().size) keepRows(key,data.put("trimmed",true),live)
    }
}

internal fun JournalStore.forgetStudyDraftTask(id: String) {
    for ((key,data) in planningRecords(STUDY_DRAFTS)) {
        val rows = data.items()
        if (rows.any { it.getString("id") == id })
            keepRows(key,data.put("trimmed",true),rows.filterNot { it.getString("id") == id })
    }
}

internal fun JournalStore.savedStudyDrafts(docs: List<JSONObject>, permission: Long = -1L): List<StudyDraft> = atomic {
    if (permission < 0) return@atomic emptyList()
    val byId = docs.associateBy { it.getString("id") }
    val extras = studyExtras(docs)
    val now = System.currentTimeMillis()
    planningRecords(STUDY_DRAFTS).mapNotNull { (key,data) ->
        val draft = data.restoreStudyDraft(key,byId,extras,permission,now)
        if (draft == null) clearPlanning(key)
        else if (draft.items.size != data.items().size)
            keepRows(key,data.put("trimmed",true),data.liveRows(now,byId))
        draft
    }.sortedBy { it.key != CURRENT_STUDY }
}

internal fun JSONObject.afterStudyAdoption(ids: Set<String>, adopted: Boolean): List<JSONObject> {
    val rows = items()
    if (adopted) return rows.filterNot { it.getString("id") in ids }
    for (row in rows) if (row.getString("id") in ids) row.put("review",true)
    return rows
}

// 与 applyPlan 共用外层事务，采纳一项只消费对应行，其余方案仍须本人核对。
internal fun JournalStore.adoptStudyDraft(key: String, ids: Set<String>) {
    for ((record,data) in planningRecords(STUDY_DRAFTS)) {
        if (data.items().none { it.getString("id") in ids }) continue
        keepRows(record,data,data.afterStudyAdoption(ids,key == record))
    }
}
