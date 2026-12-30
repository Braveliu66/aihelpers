package cn.youpu.campus

import org.json.JSONObject
import java.math.BigDecimal

internal val errandHints = linkedMapOf(
    "跑腿" to "写清物品、取送区域和期望送达时间。",
    "搬运" to "说明件数、重量、搬运距离和是否有电梯。",
    "代购" to "说明商品规格、数量及缺货时能否替换。",
    "辅导" to "说明课程、问题和时长。仅限学习交流，禁止代课代写。",
    "其他" to "说明需要做什么、预计用时和完成标准。"
)

internal fun errandCents(value: String): Int? =
    if (value.matches(Regex("""[0-9]{1,4}(\.[0-9]{1,2})?""")))
        BigDecimal(value).movePointRight(2).intValueExact().takeIf { it <= 100000 }
    else null

internal fun errandPrice(cents: Int) = "¥" + BigDecimal.valueOf(cents.toLong(), 2).toPlainString()

internal fun errandPay(cents: Int, capacity: Int, finalCount: Int? = null) = if (cents == 0) "无偿"
    else if (finalCount != null) "每人 ${errandPrice(cents)} · 已接报酬合计 ${errandPrice(cents * finalCount)}"
    else "每人 ${errandPrice(cents)} · 招满报酬 ${errandPrice(cents * capacity)}"

internal data class ErrandDraft(
    val deadline: Long, val category: String = "跑腿", val title: String = "", val body: String = "",
    val area: String = "", val reward: String? = null, val budget: String = "", val instant: Boolean = false,
    val capacity: Int = 1
) {
    val allowInstant get() = category == "跑腿" || category == "代购"
    fun changeCategory(kind: String) = if (category == kind) this else copy(category = kind, budget = "", instant = false)

    fun problem(now: Long): String? = when {
        title.trim().length !in 1..40 -> "请填写 1 至 40 字的标题"
        area.trim().length !in 1..40 -> "请填写 1 至 40 字的大致区域"
        body.trim().length !in 1..500 -> "请填写 1 至 500 字的任务说明"
        capacity !in 1..10 -> "接单人数须为 1 至 10 人"
        deadline <= now || deadline > now + 30 * 86400 -> "截止时间须在未来 30 天内"
        reward != null && (errandCents(reward) ?: 0) <= 0 -> "每人报酬须为 0.01 至 1000 元，最多两位小数"
        category == "代购" && errandCents(budget) == null -> "请填写商品款上限，0 至 1000 元，最多两位小数"
        else -> null
    }

    fun request(nonce: String): JSONObject = JSONObject().put("op", "create").put("nonce", nonce)
        .put("category", category).put("title", title.trim()).put("body", body.trim()).put("area", area.trim())
        .put("deadline", deadline).put("instant", allowInstant && instant).put("capacity", capacity)
        .put("reward", reward?.let { requireNotNull(errandCents(it)) } ?: 0)
        .put("budget", if (category == "代购") requireNotNull(errandCents(budget)) else 0)
}

internal fun errandActions(job: JSONObject, now: Long): Set<String> = buildSet {
    val owner = job.optBoolean("mine")
    val applied = job.optJSONObject("myApplication")?.optString("state")
    val filled = job.optInt("filled")
    when (val state = job.optString("state")) {
        "pending" -> if (owner && job.optBoolean("canCancel")) add("cancel")
        "open" -> if (job.optLong("deadline") > now && filled < job.optInt("capacity", 1)) {
            when {
                owner -> {
                    if (filled > 0) add("stop")
                    else if (job.optBoolean("canCancel")) add("cancel")
                    if (!job.optBoolean("instant")) {
                        add("accept")
                        add("decline")
                    }
                }
                applied == "pending" -> add("withdraw")
                applied == null || applied == "withdrawn" -> add("apply")
            }
        }
        // 早期单人接口把履约权限直接放在任务上。
        "active", "submitted" -> if (!job.has("capacity") && (owner || applied == "accepted")) {
            if (job.optBoolean("canCancel")) add("cancel")
            if (job.optBoolean("canMessage")) {
                add("message")
                if (state == "active" && !owner) add("submit")
                if (state == "submitted" && owner) add("complete")
            }
        }
    }
}

internal class ErrandAssignment(
    val id: String?, val name: String, val note: String, val progress: String, val actions: Set<String>
)

internal fun errandAssignments(job: JSONObject): List<ErrandAssignment> {
    val owner = job.optBoolean("mine")
    val state = job.str("state")
    val applicants = if (owner) job.rows("applications") else listOfNotNull(job.optJSONObject("myApplication"))
    val accepted = applicants.filter { it.str("state") == "accepted" }
    if (!job.has("capacity")) {
        if (state !in listOf("active", "submitted") || (!owner && accepted.isEmpty())) return emptyList()
        val name = job.str(if (owner) "helper" else "owner")
        return listOf(ErrandAssignment(null, name, accepted.firstOrNull()?.str("note").orEmpty(), state, errandActions(job, 0)))
    }
    return accepted.map { person ->
        val progress = person.str("progress")
        val actions = buildSet {
            if (state in listOf("open", "active", "submitted") && progress in listOf("active", "submitted")) {
                if (person.optBoolean("canCancel")) add("cancel")
                if (person.optBoolean("canMessage")) add("message")
                if (owner && progress == "submitted" && person.optBoolean("canComplete")) add("complete")
                if (!owner && progress == "active" && person.optBoolean("canSubmit")) add("submit")
            }
        }
        ErrandAssignment(person.getString("id"), if (owner) person.str("name") else job.str("owner"),
            person.str("note"), progress, actions)
    }
}
