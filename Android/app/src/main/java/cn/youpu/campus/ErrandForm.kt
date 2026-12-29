package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
            TeamHeading("费用约定")
            TeamChoices(listOf("无偿", "明码标价"), if (draft.reward == null) "无偿" else "明码标价") {
                update(draft.copy(reward = if (it == "无偿") null else draft.reward.orEmpty()))
            }
            draft.reward?.let { price -> ErrandAmount("报酬（元）", price) { update(draft.copy(reward = it)) } }
            if (draft.category == "代购") {
                ErrandAmount("商品款上限（元）", draft.budget) { update(draft.copy(budget = it)) }
                TeamSmall("商品款另计，按实际花费结算，不得超过上限。")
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
            TeamSmall(if (draft.instant) "第一位确认接单的同学直接接下任务。" else "由你从申请中选择一位同学，选定后双方可在站内沟通。")
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button({
            problem = draft.problem(nowTeam())
            if (problem == null) h.send(draft.request(nonce))
        }, width, enabled = !h.sending) { Text(if (h.sending) "提交中…" else "提交审核") }
    }
}
