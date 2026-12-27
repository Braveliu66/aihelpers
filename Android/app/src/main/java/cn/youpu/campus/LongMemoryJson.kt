package cn.youpu.campus

import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal fun encodeMemory(book: MemoryBook) = JSONObject()
    .put("enabled",book.policy.enabled)
    .put("model",book.policy.model)
    .put("history",JSONArray(book.policy.history.map { it.name }))
    .put("ongoing",JSONArray(book.policy.ongoing.map { it.name }))
    .put("forgotten",JSONArray(book.forgotten.toList()))
    .put("historicalFeedback",JSONArray(book.historicalFeedback.toList()))
    .put("newFeedback",JSONArray(book.newFeedback.toList()))
    .put("entries",JSONArray(book.entries.map { item ->
        JSONObject().put("id",item.id).put("text",item.text).put("goal",item.goalId).put("kind",item.kind.name)
            .put("until",item.until?.toString()).put("reason",item.reason).put("paused",item.paused)
            .put("independent",item.independent).put("general",item.general).put("confirmed",item.confirmed?.toString())
            .put("facts",JSONArray(item.facts.toList())).put("refs",JSONArray(item.refs.map { ref ->
                JSONObject().put("id",ref.id).put("source",ref.source.name).put("date",ref.date.toString())
                    .put("history",ref.history).put("suspended",ref.suspended)
            }))
    }))

internal fun decodeMemory(json: JSONObject): MemoryBook {
    fun JSONObject.strings(key: String) = getJSONArray(key).let { array ->
        List(array.length()) { array.getString(it) }.toSet()
    }
    fun JSONObject.rows(key: String) = getJSONArray(key).let { array -> List(array.length()) { array.getJSONObject(it) } }
    fun JSONObject.date(key: String) = if (isNull(key)) null else LocalDate.parse(getString(key))
    fun sources(key: String) = json.strings(key).map { MemorySource.valueOf(it) }.toSet()
    val policy = MemoryPolicy(json.getBoolean("enabled"),sources("history"),sources("ongoing"),json.getBoolean("model"))
    val entries = json.rows("entries").map { row ->
        val refs = row.rows("refs").map { ref ->
            MemoryRef(ref.getString("id"),MemorySource.valueOf(ref.getString("source")),
                LocalDate.parse(ref.getString("date")),ref.getBoolean("history"),ref.getBoolean("suspended"))
        }
        MemoryEntry(row.getString("text"),row.getString("goal"),MemoryKind.valueOf(row.getString("kind")),
            refs,row.date("until"),row.getString("reason"),row.getBoolean("paused"),
            row.getBoolean("independent"),row.date("confirmed"),row.strings("facts"),row.getString("id"),
            row.optBoolean("general",false))
    }
    return MemoryBook(policy,entries,json.strings("forgotten"),
        if (json.has("historicalFeedback")) json.strings("historicalFeedback") else emptySet(),
        if (json.has("newFeedback")) json.strings("newFeedback") else emptySet())
}
