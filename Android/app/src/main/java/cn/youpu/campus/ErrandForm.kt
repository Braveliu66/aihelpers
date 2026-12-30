package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable
private fun ErrandAmount(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, prefix = { Text("¥ ") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        isError = value.isNotEmpty() && errandCents(value) == null)
}

@Composable
internal fun ErrandForm(h: ErrandHub) {
    var draft by remember { mutableStateOf(ErrandDraft(deadline = (nowTeam() / 3600 + 3) * 3600)) }
    val nonce = remember(draft) { UUID.randomUUID().toString() }
    var problem by remember(draft) { mutableStateOf<String?>(null) }
    fun update(next: ErrandDraft) {
        if (!h.sending) {
            draft = next
            h.error = ""
        }
    }
    val width = Modifier.fillMaxWidth()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TeamPanel(true) {
            TeamHeading("需要什么帮助？")
            TeamChoices(errandHints.keys.toList(), draft.category) { update(draft.changeCategory(it)) }
            TeamSmall(errandHints.getValue(draft.category))
            OutlinedTextField(draft.title, { if (it.length <= 40) update(draft.copy(title = it)) }, width,
                label = { Text("标题") }, singleLine = true)
            OutlinedTextField(draft.area, { if (it.length <= 40) update(draft.copy(area = it)) }, width,
                label = { Text("大致区域") }, placeholder = { Text("如图书馆附近") }, singleLine = true)
            OutlinedTextField(draft.body, { if (it.length <= 500) update(draft.copy(body = it)) }, width,
                label = { Text("任务说明") }, minLines = 3, maxLines = 6, supportingText = { Text("${draft.body.length} / 500") })
            TeamSmall("以上内容审核通过后公开。请勿填写联系方式、详细地址或取件码，禁止代课代写。")
            TeamDateInput("接单截止", draft.deadline) { update(draft.copy(deadline = it)) }
        }
        TeamPanel {
            TeamHeading("人数和费用")
            Row(width, verticalAlignment = Alignment.CenterVertically) {
                Text("接单人数", Modifier.weight(1f))
                TextButton({ update(draft.copy(capacity = draft.capacity - 1)) }, enabled = draft.capacity > 1) { Text("−") }
                TeamHeading("${draft.capacity} 人")
                TextButton({ update(draft.copy(capacity = draft.capacity + 1)) }, enabled = draft.capacity < 10) { Text("＋") }
            }
            TeamChoices(listOf("无偿", "明码标价"), if (draft.reward == null) "无偿" else "明码标价") {
                update(draft.copy(reward = if (it == "无偿") null else draft.reward.orEmpty()))
            }
            draft.reward?.let { price ->
                ErrandAmount("每人报酬（元）", price) { update(draft.copy(reward = it)) }
                errandCents(price)?.takeIf { it > 0 }?.let {
                    Text(errandPay(it, draft.capacity), color = MaterialTheme.colorScheme.primary)
                }
            }
            if (draft.category == "代购") {
                ErrandAmount("整单商品款上限（元）", draft.budget) { update(draft.copy(budget = it)) }
                TeamSmall("商品款另计，所有接单人的实际花费合计不得超过上限。")
            }
            TeamSmall("双方自行结算，平台不收款、不代付。")
        }
        TeamPanel {
            TeamHeading("接单方式")
            if (draft.allowInstant) {
                TeamChoices(listOf("发布者选人", "先到先接"), if (draft.instant) "先到先接" else "发布者选人") {
                    update(draft.copy(instant = it == "先到先接"))
                }
            }
            TeamSmall(if (draft.instant) "同学按确认顺序直接接单，满员后自动停止招募。" else "由你逐位选人，满员后自动停止招募。")
            if (draft.capacity > 1) TeamSmall("至少一人接单后可提前停招。每人单独沟通、确认完成。")
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button({
            problem = draft.problem(nowTeam())
            if (problem == null) h.send(draft.request(nonce))
        }, width, enabled = !h.sending) { Text(if (h.sending) "提交中…" else "提交审核") }
    }
}
