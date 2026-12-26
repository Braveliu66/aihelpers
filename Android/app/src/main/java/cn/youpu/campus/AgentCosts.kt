package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

@Composable
internal fun AgentCosts(s: AssistantSession, back: () -> Unit) {
    var snapshot by remember { mutableStateOf<JSONObject?>(null) }
    var problem by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try { snapshot = s.ledger.snapshot() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { problem = "无法读取费用记录。" }
    }
    AgentPage("模型与费用",back) {
        if (snapshot == null) {
            if (problem.isEmpty()) LinearProgressIndicator() else Text(problem)
            return@AgentPage
        }
        val data = snapshot!!
        val policy = s.policy
        val planning = remember { ApiEditor(policy.deep,false) }
        val auto = remember { ApiEditor(policy.background ?: s.config,false) }
        var separate by remember { mutableStateOf(policy.deep != null) }
        var enabled by remember { mutableStateOf(policy.background != null) }
        var sources by remember { mutableStateOf(policy.sources) }
        val amounts = remember { with(policy.limits) {
            mutableStateListOf(daily,monthly,inputRate,outputRate).map { if (it == 0L) "" else amountText(it) }.toMutableStateList()
        } }
        val today = LocalDate.now(beijing).toString()
        val daily = if (data.optString("day") == today) data.optLong("daily") else 0L
        val monthly = if (data.optString("month") == today.take(7)) data.optLong("monthly") else 0L
        AgentGroup {
            Text("后台用量 · 含预留",fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                for ((label,amount) in listOf("今日" to daily,"本月" to monthly)) {
                    Column(Modifier.weight(1f)) {
                        AgentCaption(label)
                        Text("¥${amountText(amount)}",fontSize = 23.sp,fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (data.optString("blocked") == policy.version)
                Text("上次用量异常，付费分析已暂停。请核对账单及费率，重新保存后恢复。")
            if (data.optString("pending") == policy.version)
                Text("有一笔预留尚未结算。若请求已中断，请先核对账单再重新保存。")
        }
        AgentGroup {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("规划使用独立模型",Modifier.weight(1f))
                Switch(separate,{ separate = it })
            }
            if (separate) EditorFields(planning) else AgentCaption("使用聊天模型生成草案，每次预览确认。")
        }
        AgentGroup {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("后台付费建议",Modifier.weight(1f),fontWeight = FontWeight.Bold)
                Switch(enabled,{ enabled = it },enabled = !s.guest)
            }
            if (s.guest) AgentCaption("体验模式不发起后台请求。")
        }
        if (enabled) {
            Text("单独保存以下模型与密钥。仅在主动分析发现新建议时，发送勾选类别的单条事实与行动提示。不发送聊天历史。关闭后停止后续请求。")
            AgentGroup { EditorFields(auto) }
            Text("允许后台外发的类别",fontWeight = FontWeight.SemiBold)
            AgentGroup {
                availableSources.forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(item in sources,{ sources = if (it) sources + item else sources - item })
                        Text(when (item) {
                            CampusSource.SCHEDULE -> "本周课表 · 选中课程的节次、日期与教室"
                            CampusSource.TASKS -> "今日及逾期待办 · 标题、日期与完成状态"
                            CampusSource.GRADES,CampusSource.GPA -> item.label + " · 只发送更新提示和科目，不发分数"
                            else -> item.label
                        })
                    }
                }
            }
            Text("按服务商最高适用单价填写。仅支持按 Token 计费、支持限制输出且返回分项用量的接口。")
            listOf("每日上限 · 元","每月上限 · 元","输入 · 元 / 百万 Token","输出 · 元 / 百万 Token").forEachIndexed { i,label ->
                OutlinedTextField(amounts[i],{ amounts[i] = it.trim() },Modifier.fillMaxWidth(),label={ Text(label) },singleLine=true)
            }
            Text("按北京时间累计，按输入字节和最多 512 个输出 Token 预留。仅约束本机后台估费，前台另计，实际以服务商账单为准。")
        }
        if (problem.isNotEmpty() || s.error.isNotEmpty()) Text(problem.ifEmpty { s.error },color=MaterialTheme.colorScheme.error)
        Button({
            val plan = if (separate) planning.build() else null
            val bg = if (enabled) auto.build() else null
            val limits = AdviceLimits(amountValue(amounts[0]),amountValue(amounts[1]),amountValue(amounts[2]),amountValue(amounts[3]))
            when {
                separate && plan == null -> problem = "请核对规划模型配置。"
                enabled && (bg == null || sources.isEmpty() || !limits.valid) ->
                    problem = "请核对后台模型和授权范围，填写正数上限与单价。"
                else -> s.savePolicy(ModelPolicy(plan,bg,if (enabled) sources else emptySet(),limits),back)
            }
        },Modifier.fillMaxWidth(),enabled = !s.busy) { Text(if (enabled) "保存并授权后台付费分析" else "保存设置") }
        if (policy.background != null) OutlinedButton({
            s.savePolicy(ModelPolicy(deep = policy.deep),back)
        },Modifier.fillMaxWidth(),enabled = !s.busy) { Text("立即关闭并移除后台密钥") }
        Text("最近调用 · 最多 200 条",fontWeight = FontWeight.Bold)
        AgentCaption("只记录用途、模型、时间与用量。无可用费率时仅显示 Token。")
        val log = data.optJSONArray("log")
        if (log == null || log.length() == 0) AgentCaption("暂无调用记录")
        else AgentGroup {
            for (i in log.length()-1 downTo 0) {
                if (i < log.length()-1) HorizontalDivider()
                val row = log.getJSONObject(i)
                val time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(beijing).format(Instant.parse(row.getString("time")))
                val cost = row.getLong("cost")
                Text("$time  ${row.getString("purpose")} · ${row.getString("model")}\n${row.getString("status")} · ${row.getInt("tokens")} Token" +
                    if (cost >= 0L) " · 约 ¥${amountText(cost)}" else "",fontSize=14.sp)
            }
        }
    }
}
