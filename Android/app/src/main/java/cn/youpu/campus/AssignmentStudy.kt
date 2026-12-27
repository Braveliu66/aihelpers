package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject

internal fun assignmentMethods(items: List<LibraryItem>, goal: String, query: String,
    manual: Boolean): List<LibraryItem> {
    val matched = matchSkills(items,goal,query)
    val other = if (manual) items.filter { !it.memory && it.usable(goal) } else emptyList()
    return (matched.applied + matched.recommended + other).distinctBy { it.id }
        .filter { it.current.practiceSteps().isNotEmpty() }
}

// 只保存选择、方法指纹和勾选序号。步骤和资料不另存副本。
internal data class AssignmentSteps(val target: String, val goal: String, val method: String,
    val stamp: String, val done: Set<Int> = emptySet()) {
    fun toggle(index: Int) = copy(done=if (index in done) done-index else done+index)
    fun matches(other: AssignmentSteps) = stamp == other.stamp
    fun encode() = JSONObject().put("target",target).put("goal",goal).put("method",method)
        .put("stamp",stamp).put("done",JSONArray(done.toList()))
}

internal fun assignmentSteps(id: String, target: String, version: String, goal: String,
    method: LibraryItem): AssignmentSteps {
    val stamp = readOwner("assignment-steps",JSONArray(listOf(id,target,version,goal,method.id,
        method.current.title,method.current.goalId,method.current.practiceSteps())).toString())
    return AssignmentSteps(target,goal,method.id,stamp)
}

internal fun decodeAssignmentSteps(row: JSONObject): AssignmentSteps {
    val indices = row.getJSONArray("done")
    return AssignmentSteps(row.getString("target"),row.getString("goal"),row.getString("method"),
        row.getString("stamp"),(0 until indices.length()).map { indices.getInt(it) }.toSet())
}
