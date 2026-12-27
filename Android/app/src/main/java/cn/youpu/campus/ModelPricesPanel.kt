package cn.youpu.campus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun ModelPricesPanel(s: AssistantSession, data: JSONObject, onSaved: (JSONObject) -> Unit) {
    val chat = s.config
    val planning = s.policy.deep ?: chat
    val models = remember(chat,planning) {
        listOfNotNull(chat?.let { "聊天" to it },planning?.let { "规划" to it },
            (if (chat?.compression == Compression.SAME) chat else chat?.custom)?.let { "摘要" to it }
        ).groupBy { priceKey(it.second) }
    }
    AgentGroup {
        Text("前台费率",fontWeight = FontWeight.SemiBold)
        if (models.isEmpty()) {
            AgentCaption("请先保存聊天或规划模型，再设置费率。")
            return@AgentGroup
        }
        AgentCaption("同一接口和模型共用费率。仅估算保存后成功的调用，不会开启后台分析或修改预算。")
        if (s.guest) AgentCaption("体验模式下仅本次会话有效。")
        models.forEach { (id,uses) ->
            val api = uses.first().second
            val rates = s.policy.matchingRates(api)
            val fallback = if (rates == null) "未定价" else
                "沿用后台 · " + tokenLabel(rates.inputRate,rates.outputRate)
            val price = data.optJSONObject("prices")?.optJSONObject(id)
            key(id) {
                HorizontalDivider()
                PriceEditor(uses.joinToString("、") { it.first } + " · " + api.model,price,fallback,s.busy) {
                    onSaved(s.ledger.savePrices(JSONObject().put(id,it)))
                }
            }
        }
    }
}

private fun tokenLabel(input: Long, output: Long) =
    "输入 ¥${amountText(input)}，输出 ¥${amountText(output)} / 百万 Token"

@Composable
private fun PriceEditor(title: String, price: JSONObject?, fallback: String, busy: Boolean, save: suspend (Any) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),fontWeight = FontWeight.Medium)
        if (!editing) TextButton({ editing=true }) { Text("设置费率") }
    }
    if (!editing) {
        AgentCaption(when {
            price == null -> fallback
            !price.validPrice() -> "费率无效，请重新设置"
            price.getString("kind") == "free" -> "免费"
            price.getString("kind") == "call" -> "¥${amountText(price.getLong("call"))} / 次"
            else -> tokenLabel(price.getLong("input"),price.getLong("output"))
        })
        return
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(price?.optString("kind") ?: "default") }
    val fields = remember { mutableStateMapOf<String,String>().apply {
        for (field in listOf("input","output","call")) {
            price?.optLong(field)?.takeIf { it > 0 }?.let { put(field,amountText(it)) }
        }
    } }
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((id,label) in listOf("default" to "默认","token" to "按量","call" to "按次","free" to "免费")) {
            FilterChip(kind == id,{ kind=id; problem="" },{ Text(label) },enabled = !saving)
        }
    }
    val inputs = when (kind) {
        "token" -> listOf("input" to "输入 · 元 / 百万 Token","output" to "输出 · 元 / 百万 Token")
        "call" -> listOf("call" to "每次调用 · 元")
        else -> emptyList()
    }
    if (kind == "default") AgentCaption(fallback)
    for ((field,label) in inputs) {
        OutlinedTextField(fields[field].orEmpty(),{ fields[field]=it.trim(); problem="" },
            Modifier.fillMaxWidth(),label={ Text(label) },singleLine=true,enabled = !saving,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
    if (problem.isNotEmpty()) Text(problem,color=MaterialTheme.colorScheme.error)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({
            val next = JSONObject().put("kind",kind)
            for ((field,_) in inputs) next.put(field,amountValue(fields[field].orEmpty()))
            if (kind != "default" && !next.validPrice()) {
                problem = "请填写不超过 10 万元的正数，最多 6 位小数。"
                return@Button
            }
            saving = true
            scope.launch {
                try {
                    save(if (kind == "default") JSONObject.NULL else next)
                    editing = false
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { problem = "费率保存失败，请重试。" }
                finally { saving = false }
            }
        },enabled = !saving && !busy) { Text("保存前台费率") }
        TextButton({ editing=false },enabled = !saving) { Text("取消") }
    }
}
