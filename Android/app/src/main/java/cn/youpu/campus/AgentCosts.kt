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
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun AgentCosts(s: AssistantSession, back: () -> Unit) {
    var snapshot by remember(s) { mutableStateOf<JSONObject?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf("") }
    val day = localToday(beijing)
    LaunchedEffect(s,day,refresh) {
        try {
            snapshot = s.ledger.snapshot()
            problem = ""
        }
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
        val today = day.toString()
        val daily = if (data.optString("day") == today) data.optLong("daily") else 0L
        val monthly = if (data.optString("month") == today.take(7)) data.optLong("monthly") else 0L
        UsageSummary(data,day) { refresh++ }
        QuotaPanel(s,data) { snapshot = it }
        ModelPricesPanel(s,data) { snapshot = it }
        AgentGroup {
            Text("后台预算占用 · 含预留",fontWeight = FontWeight.SemiBold)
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
        AgentCaption("按请求记录，同一轮对话可能调用多次。费用按调用时的费率估算。")
        val log = data.optJSONArray("log")
        if (log == null || log.length() == 0) AgentCaption("暂无调用记录")
        else AgentGroup {
            var count by remember { mutableIntStateOf(10) }
            for (i in log.length()-1 downTo (log.length()-count).coerceAtLeast(0)) {
                if (i < log.length()-1) HorizontalDivider()
                val row = log.getJSONObject(i)
                val time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(beijing).format(Instant.parse(row.getString("time")))
                val usage = row.callUsage()
                val price = if (usage.held > 0) "预留 ¥${amountText(usage.held)}" else usage.priceLabel()
                Text("$time  ${row.getString("purpose")} · ${row.getString("model")}\n${row.getString("status")} · ${usage.tokenLabel()} · $price",fontSize=14.sp)
            }
            if (log.length() > count) TextButton({ count += 20 }) { Text("查看更多调用") }
        }
    }
}

private fun Long.grouped() = String.format(Locale.US,"%,d",this)
private fun ModelUsage.tokenLabel(): String {
    if (missingUsage == calls) return "用量未知"
    return buildString {
        append("${tokens.grouped()} Token")
        if (input + output > 0) {
            append("（输入 ${input.grouped()}，输出 ${output.grouped()}")
            if (unsplit > 0) append("，未拆分 ${unsplit.grouped()}")
            append("）")
        }
        if (missingUsage > 0) append(" · ${missingUsage} 次用量未知")
    }
}
private fun ModelUsage.priceLabel() = when {
    unknownCost == calls -> "费用未知"
    unknownCost > 0 -> "约 ¥${amountText(cost)} · ${unknownCost} 次费用未知"
    else -> "约 ¥${amountText(cost)}"
}

@Composable
private fun UsageSummary(data: JSONObject, day: LocalDate, refresh: () -> Unit) {
    var period by remember { mutableStateOf("all") }
    val report = remember(data,day,period) { usageReport(data,day,period) }
    AgentGroup {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("奶蛙用量与费用",Modifier.weight(1f),fontWeight = FontWeight.Bold,fontSize = 18.sp)
            TextButton(refresh) { Text("刷新") }
        }
        LibraryTabs(mapOf("today" to "今日","month" to "本月","all" to "累计"),period) { period = it }
        UsageDetails(report)
        if (period == "all") AgentCaption("旧版已清理的明细无法补回。")
    }
}

@Composable
internal fun ModelStatistics(journal: JournalSession, range: StatRange) {
    var report by remember(journal,range) { mutableStateOf<UsageReport?>(null) }
    var failed by remember(journal,range) { mutableStateOf(false) }
    var revision by remember(journal,range) { mutableIntStateOf(0) }
    LaunchedEffect(journal,range,revision) {
        failed = false
        try {
            report = withContext(Dispatchers.IO) { usageReport(journal.ledger.snapshot(),range) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    AgentGroup {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("AI 用量与费用",Modifier.weight(1f),fontWeight = FontWeight.Bold,fontSize = 18.sp)
            TextButton({ revision++ }) { Text("刷新") }
        }
        if (failed) Text("暂时无法读取费用记录。") else report?.let { UsageDetails(it,true) } ?: LinearProgressIndicator()
    }
    val data = report ?: return
    if (failed || data.total.calls == 0L) return
    val groups = remember(data,range) { range.buckets().map { bucket ->
        bucket.label to bucket.dates().mapNotNull(data.daily::get).fold(ModelUsage(),ModelUsage::plus)
    } }
    StatChart("Token 用量", groups.map { (date,u) -> StatPoint(date,u.tokens.toDouble(),
        if (u.calls == 0L) "无调用" else u.tokenLabel(),listOf("${u.calls} 次调用")) })
    if (data.total.unknownCost < data.total.calls) StatChart("可计价调用的费用趋势",groups.map { (date,u) ->
        StatPoint(date,u.cost.toDouble(),if (u.calls == 0L) "无调用" else u.priceLabel())
    },legend = "仅统计已知金额，缺价及未结算预留不参与求和。")
}

@Composable
private fun UsageDetails(report: UsageReport, stats: Boolean = false) {
    val usage = report.total
    var group by remember { mutableStateOf(if (stats) "model" else "") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (usage.calls == 0L) {
            Text("暂无调用记录")
            AgentCaption("调用模型后，这里会显示 Token 用量与预估费用。")
        } else {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label,value) in listOf("Token 总量" to if (usage.missingUsage == usage.calls) "未知" else usage.tokens.grouped(),
                    "预估费用" to if (usage.unknownCost == usage.calls) "未知" else "¥${amountText(usage.cost)}")) {
                    Column(Modifier.weight(1f)) {
                        AgentCaption(label)
                        Text(value,fontSize = 22.sp,fontWeight = FontWeight.Bold,color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Text("共 ${usage.calls} 次调用" + if (usage.input + usage.output > 0)
                " · 输入 ${usage.input.grouped()} · 输出 ${usage.output.grouped()}" else "")
            if (usage.unsplit > 0) AgentCaption("${usage.unsplit.grouped()} Token 仅有总数，已计入用量。")
            if (usage.missingUsage > 0) AgentCaption("${usage.missingUsage} 次用量未知，未计入 Token 总量。")
            if (usage.free > 0) AgentCaption("${usage.free} 次免费调用。")
            if (usage.missingRate > 0) AgentCaption("${usage.missingRate} 次缺少有效费率，未计入估算。请在「模型与费用」核对。")
            val other = usage.unknownCost - usage.holds - usage.missingRate
            if (other > 0) AgentCaption("$other 次费用未知，未计入估算。")
            if (usage.held > 0) AgentCaption("未结算预留 ¥${amountText(usage.held)}，未计入估算。")
            Row {
                for ((id,name) in listOf("model" to "按模型","purpose" to "按用途")) {
                    TextButton({ group = if (group == id) "" else id }) { Text(if (group == id) "收起$name" else name) }
                }
            }
            if (group.isNotEmpty()) {
                val rows = if (group == "model") report.byModel else report.byPurpose
                for ((name,part) in rows.entries.sortedByDescending { it.value.tokens }) {
                    HorizontalDivider()
                    Text(name,fontWeight = FontWeight.Medium)
                    if (stats && usage.tokens > 0) LinearProgressIndicator(
                        progress = { part.tokens.toFloat() / usage.tokens },modifier = Modifier.fillMaxWidth())
                    AgentCaption("${part.calls} 次 · ${part.tokenLabel()} · ${part.priceLabel()}")
                }
            }
        }
        AgentCaption("按北京时间统计本机留存记录。估算仅含可计价调用，实际以服务商账单为准。")
        if (stats) AgentCaption("本机奶蛙账本不含独立交友画像、套餐和平台赠送额度。")
    }
}
