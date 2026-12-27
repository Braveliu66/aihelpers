package cn.youpu.campus

import org.json.JSONObject

internal fun priceKey(api: AssistantConfig) = readOwner("price",api.endpoint + "\n" + api.model)

internal fun tokenCharge(inputRate: Long, outputRate: Long, input: Int, output: Int) =
    (inputRate * input + outputRate * output + 999999) / 1000000

internal fun ModelPolicy.matchingRates(api: AssistantConfig): AdviceLimits? =
    limits.takeIf { it.valid && background?.endpoint == api.endpoint && background.model == api.model }

internal fun JSONObject.validPrice(): Boolean {
    fun positive(field: String) = opt(field)?.toString()?.toLongOrNull() in 1L..100_000_000_000L
    return when (optString("kind")) {
        "free" -> true
        "call" -> positive("call")
        "token" -> positive("input") && positive("output")
        else -> false
    }
}

internal fun foregroundCharge(data: JSONObject, api: AssistantConfig, answer: Answer?): Long {
    if (answer == null) return -1L
    val prices = data.optJSONObject("prices")
    val key = priceKey(api)
    if (prices?.has(key) != true) {
        if (!answer.metered) return -1L
        val policy = ModelPolicy.read(data.optJSONObject("policy"))
        return policy.matchingRates(api)?.charge(answer.inputTokens,answer.outputTokens) ?: -1L
    }
    val price = prices.optJSONObject(key)?.takeIf { it.validPrice() } ?: return -1L
    return when (price.getString("kind")) {
        "free" -> 0L
        "call" -> price.getLong("call")
        else -> if (answer.metered) tokenCharge(price.getLong("input"),price.getLong("output"),
            answer.inputTokens,answer.outputTokens) else -1L
    }
}
