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

internal data class ErrandDraft(
    val deadline: Long, val category: String = "跑腿", val title: String = "", val body: String = "",
    val area: String = "", val reward: String? = null, val budget: String = "", val instant: Boolean = false
) {
    val allowInstant get() = category == "跑腿" || category == "代购"
    fun changeCategory(kind: String) = if (category == kind) this else copy(category = kind, budget = "", instant = false)

    fun problem(now: Long): String? = when {
        title.trim().length !in 1..40 -> "请填写 1 至 40 字的标题"
        area.trim().length !in 1..40 -> "请填写 1 至 40 字的大致区域"
        body.trim().length !in 1..500 -> "请填写 1 至 500 字的任务说明"
        deadline <= now || deadline > now + 30 * 86400 -> "截止时间须在未来 30 天内"
        reward != null && (errandCents(reward) ?: 0) <= 0 -> "报酬须为 0.01 至 1000 元，最多两位小数"
        category == "代购" && errandCents(budget) == null -> "请填写商品款上限，0 至 1000 元，最多两位小数"
        else -> null
    }

    fun request(nonce: String): JSONObject = JSONObject().put("op", "create").put("nonce", nonce)
        .put("category", category).put("title", title.trim()).put("body", body.trim()).put("area", area.trim())
        .put("deadline", deadline).put("instant", allowInstant && instant)
        .put("reward", reward?.let { requireNotNull(errandCents(it)) } ?: 0)
        .put("budget", if (category == "代购") requireNotNull(errandCents(budget)) else 0)
}

internal fun errandActions(job: JSONObject, now: Long): Set<String> = buildSet {
    val owner = job.optBoolean("mine")
    val applied = job.optJSONObject("myApplication")?.optString("state")
    when (val state = job.optString("state")) {
        "pending" -> if (owner && job.optBoolean("canCancel")) add("cancel")
        "open" -> if (job.optLong("deadline") > now) {
            when {
                owner -> {
                    if (job.optBoolean("canCancel")) add("cancel")
                    add("accept")
                    add("decline")
                }
                applied == "pending" -> add("withdraw")
                applied == null || applied == "withdrawn" -> add("apply")
            }
        }
        "active", "submitted" -> if (owner || applied == "accepted") {
            if (job.optBoolean("canCancel")) add("cancel")
            if (job.optBoolean("canMessage")) {
                add("message")
                if (state == "active" && !owner) add("submit")
                if (state == "submitted" && owner) add("complete")
            }
        }
    }
}
