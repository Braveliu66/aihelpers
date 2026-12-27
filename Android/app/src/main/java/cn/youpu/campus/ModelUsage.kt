package cn.youpu.campus

import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal data class ModelUsage(
    val calls: Long = 0, val tokens: Long = 0,
    val input: Long = 0, val output: Long = 0, val missingUsage: Long = 0,
    val cost: Long = 0, val unknownCost: Long = 0, val held: Long = 0
) {
    val unsplit get() = tokens - input - output
    operator fun plus(b: ModelUsage) = ModelUsage(calls+b.calls,tokens+b.tokens,
        input+b.input,output+b.output,missingUsage+b.missingUsage,
        cost+b.cost,unknownCost+b.unknownCost,held+b.held)

    fun encode() = JSONObject().put("calls",calls).put("tokens",tokens)
        .put("input",input).put("output",output).put("missing",missingUsage)
        .put("cost",cost).put("unknown",unknownCost).put("held",held)
}

internal data class UsageReport(
    val total: ModelUsage,
    val byModel: Map<String,ModelUsage>,
    val byPurpose: Map<String,ModelUsage>
)

// 有些接口只返回两项明细。本机可相加用于统计，后台结算仍要求原始总数通过核对。
internal fun Answer.withUsageTotal() =
    if (tokens == 0 && inputTokens in 1..10_000_000 && outputTokens in 1..10_000_000)
        copy(tokens=inputTokens+outputTokens) else this

internal fun JSONObject.recordUsage(answer: Answer?): JSONObject {
    val conflict = answer != null && answer.inputTokens > 0 && answer.outputTokens > 0 && !answer.metered
    put("tokens",if (conflict) 0 else answer?.tokens ?: 0)
    if (answer != null && answer.metered) {
        put("input",answer.inputTokens).put("output",answer.outputTokens)
    }
    return this
}

internal fun JSONObject.callUsage(): ModelUsage {
    val tokens = optLong("tokens").coerceAtLeast(0)
    val amount = optLong("cost",-1)
    // 旧版异常记录无法区分实际超额与未结算的预留，不能当成已估算费用。
    val status = optString("status")
    val hold = optBoolean("holdOnly",status == "已预留" || status == "用量异常，已暂停")
    val known = !hold && amount >= 0
    return ModelUsage(1,tokens,optLong("input"),optLong("output"),if (tokens > 0) 0 else 1,
        if (known) amount else 0,if (known) 0 else 1,if (hold) amount.coerceAtLeast(0) else 0)
}

private fun JSONObject.bucketUsage() = ModelUsage(optLong("calls"),optLong("tokens"),
    optLong("input"),optLong("output"),optLong("missing"),optLong("cost"),optLong("unknown"),optLong("held"))

private fun JSONObject.usageDay() = Instant.parse(getString("time")).atZone(beijing).toLocalDate().toString()

// 只归并移出明细的记录，与明细在同一个加密文件内原子保存。预留需保留原操作号以便结算。
internal fun appendUsage(data: JSONObject, item: JSONObject) {
    val log = data.optJSONArray("log") ?: JSONArray()
    data.put("log",log.put(item))
    while (log.length() > 200) {
        val index = (0 until log.length()).firstOrNull { log.getJSONObject(it).optString("status") != "已预留" }
            ?: break
        val row = log.getJSONObject(index)
        val history = data.optJSONObject("usageHistory") ?: JSONObject()
        val key = JSONArray().put(row.usageDay()).put(row.getString("model")).put(row.getString("purpose")).toString()
        val previous = history.optJSONObject(key)?.bucketUsage() ?: ModelUsage()
        data.put("usageHistory",history.put(key,(previous + row.callUsage()).encode()))
        log.remove(index)
    }
}

internal fun usageReport(data: JSONObject, today: LocalDate, period: String): UsageReport {
    val since = when (period) {
        "today" -> today.toString()
        "month" -> today.withDayOfMonth(1).toString()
        else -> ""
    }
    val until = today.toString()
    val models = mutableMapOf<String,ModelUsage>()
    val purposes = mutableMapOf<String,ModelUsage>()
    var total = ModelUsage()
    fun add(day: String, model: String, purpose: String, usage: ModelUsage) {
        if (since.isNotEmpty() && day !in since..until) return
        total += usage
        models[model] = (models[model] ?: ModelUsage()) + usage
        purposes[purpose] = (purposes[purpose] ?: ModelUsage()) + usage
    }
    data.optJSONObject("usageHistory")?.let { history ->
        for (key in history.keys()) {
            val group = JSONArray(key)
            add(group.getString(0),group.getString(1),group.getString(2),history.getJSONObject(key).bucketUsage())
        }
    }
    for (row in data.rows("log")) {
        add(row.usageDay(),row.getString("model"),row.getString("purpose"),row.callUsage())
    }
    return UsageReport(total,models,purposes)
}
