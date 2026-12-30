package cn.youpu.campus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

// 每个 HTTP 请求都占用额度。用请求字节数和最大输出预留，供应商的实际分词可能不同。
internal fun quotaAllows(data: JSONObject, model: String, today: LocalDate, tokens: Long, cost: Long): Boolean {
    val limits = data.optJSONObject("quota") ?: return true
    val day by lazy { usageReport(data,StatRange(today,today)) }
    val month by lazy { usageReport(data,StatRange(today.withDayOfMonth(1),today)) }
    fun UsageReport.usage(key: String) = if (key.isEmpty()) total else byModel[key] ?: ModelUsage()
    for (key in listOf("",model)) {
        val q = limits.optJSONObject(key) ?: continue
        fun fits(field: String, used: Long, amount: Long) =
            !q.has(field) || (amount >= 0 && used <= q.getLong(field) - amount)
        fun money(field: String, used: ModelUsage) = !q.has(field) ||
            (used.unknownCost == used.holds && used.unpricedHolds == 0L && fits(field,used.cost+used.held,cost))
        val used = day.usage(key)
        if (!fits("calls",used.calls,1) || !fits("tokens",used.tokens+used.reservedTokens,tokens) ||
            !fits("request",0,tokens) || !money("day",used) || !money("month",month.usage(key))) return false
    }
    return true
}

@Composable
internal fun QuotaPanel(s: AssistantSession, data: JSONObject, saved: (JSONObject) -> Unit) {
    val scope = rememberCoroutineScope()
    val options = listOf("",s.config?.model,s.config?.custom?.model,s.policy.deep?.model,s.policy.background?.model)
        .filterNotNull().plus(data.rows("log").map { it.optString("model") })
        .plus(data.optJSONObject("quota")?.keys()?.asSequence()?.toList().orEmpty()).distinct()
    val fields = listOf("calls" to "每日调用次数","tokens" to "每日 Token","request" to "单次请求 Token",
        "day" to "每日费用（元）","month" to "每月费用（元）")
    var model by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val entries = remember(model,data) {
        val quota = data.optJSONObject("quota")?.optJSONObject(model)
        fields.mapIndexed { i,(key,_) -> if (quota?.has(key) != true) "" else
            if (i < 3) quota.getLong(key).toString() else amountText(quota.getLong(key)) }.toMutableStateList()
    }
    AgentGroup {
        TextButton({ expanded = !expanded }) { Text("模型限额" + if (expanded) "  收起" else "  设置",fontWeight = FontWeight.Bold) }
        AgentCaption("本机所有模型调用合计，另可限制同名模型。按北京时间重置，空白不限，0 暂停。")
        if (!expanded) return@AgentGroup
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { name ->
                FilterChip(model == name,{ model = name; message = "" },{ Text(name.ifEmpty { "全部模型" }) },enabled = !busy)
            }
        }
        fields.forEachIndexed { i,(_,label) ->
            OutlinedTextField(entries[i],{ entries[i] = it.trim(); message = "" },Modifier.fillMaxWidth(),
                label = { Text(label) },singleLine = true,enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = if (i < 3) KeyboardType.Number else KeyboardType.Decimal))
        }
        AgentCaption("工具追问、摘要、规划和后台调用均计次。按请求字节和最大输出预留，设 Token 或费用限额后普通回复最多 4096 Token，缺用量保留占用。费用限额需有费率，周期内费用未知时暂停。预估仅供参考。")
        Button(enabled = !busy,onClick = {
            val q = JSONObject()
            fields.forEachIndexed { i,(key,_) ->
                val text = entries[i]
                if (text.isNotEmpty()) {
                    val n = if (i < 3) text.toLongOrNull() else if (text == "0") 0L else amountValue(text).takeIf { it > 0 }
                    if (n == null || n < 0) { message = "请核对限额，金额最多六位小数。"; return@Button }
                    q.put(key,n)
                }
            }
            busy = true
            scope.launch {
                try { saved(s.ledger.saveQuota(model,q)); message = "已保存限额" }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "限额保存失败" }
                finally { busy = false }
            }
        }) { Text("保存限额") }
        if (message.isNotBlank()) Text(message)
    }
}
