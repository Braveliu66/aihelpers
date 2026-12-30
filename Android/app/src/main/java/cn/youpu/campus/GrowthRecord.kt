package cn.youpu.campus

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

private const val GROWTH = "growth:"
internal data class GrowthRecord(
    val id: String = UUID.randomUUID().toString(), val kind: String = "项目",
    val date: String = LocalDate.now(beijing).toString(), val title: String = "",
    val role: String = "", val skills: String = "", val detail: String = "",
    val proof: String = "", val hash: String = "", val allow: Boolean = false
) {
    val key get() = GROWTH + id
    fun encode() = JSONObject().put("id",id).put("kind",kind).put("date",date).put("title",title)
        .put("role",role).put("skills",skills).put("detail",detail).put("proof",proof).put("hash",hash).put("allow",allow)
    fun summary() = listOf(date,kind,title,role,skills,detail,if (hash.isBlank()) "本人自述" else "有附件，未核验")
        .filter(String::isNotBlank).joinToString(" · ")
    fun files(context: Context, owner: String): LibraryFiles {
        require(UUID.fromString(id).toString() == id)
        return LibraryFiles(context,"growth-$owner-$id")
    }
    companion object {
        fun decode(o: JSONObject) = GrowthRecord(o.getString("id"),o.getString("kind"),o.getString("date"),
            o.getString("title"),o.getString("role"),o.getString("skills"),o.getString("detail"),
            o.getString("proof"),o.getString("hash"),o.optBoolean("allow"))
    }
}

internal fun JournalStore.growthRecords() = planningRecords(GROWTH).values
    .map(GrowthRecord::decode).sortedByDescending { it.date }

internal fun growthMaterial(records: List<GrowthRecord>) = records.filter { it.allow }
    .joinToString("\n") { it.summary() }

@Composable
internal fun GrowthScreen(journal: JournalSession, s: AssistantSession, back: () -> Unit, chat: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(emptyList<GrowthRecord>()) }
    var goals by remember { mutableStateOf(emptyList<AgentGoal>()) }
    var goalId by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf(GrowthRecord()) }
    var file by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { file = it } }
    LaunchedEffect(journal,journal.version) {
        journal.attempt {
            items = journal.read { growthRecords() }
            goals = journal.read { agentGoals() }
        }
    }
    fun edit(item: GrowthRecord) { draft = item; file = null; error = "" }
    fun save(remove: Boolean) {
        val row = draft
        val old = items.find { it.id == row.id }
        val uri = file
        if (!remove && (row.title.isBlank() || runCatching { LocalDate.parse(row.date) }.isFailure)) {
            error = "请填写标题和有效日期，如 2026-09-01。"
            return
        }
        if (busy || journal.writing) return
        busy = true
        scope.launch {
            try {
                val files = row.files(context,journal.owner)
                val record = if (remove || uri == null) row else {
                    check(journal.canExport)
                    val proof = files.importUri(uri)
                    row.copy(proof=proof.name,hash=proof.hash)
                }
                check(s.guest || journal.canExport)
                journal.read {
                    check(planning(row.key)?.let(GrowthRecord::decode) == old)
                    if (remove) clearPlanning(row.key) else putPlanning(row.key,record.encode())
                }
                s.material = ""
                selected = selected - row.id
                items = journal.read { growthRecords() }
                edit(GrowthRecord())
                if (old != null && old.hash.isNotEmpty() && (remove || old.hash != record.hash))
                    files.removeProof(old.hash)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "保存或附件清理未完成，请重新打开核对本机记录。" }
            finally { busy = false }
        }
    }
    if (deleting) ConfirmAction("删除经历？","将一并删除本条记录的证明文件。","删除",{ deleting = false }) {
        deleting = false
        save(true)
    }
    AgentPage("成长档案",back) {
        AgentCaption(if (s.guest) "体验模式仅保留到退出，登录后可添加原件。" else
            "本机私密保存。选择经历后可请奶蛙分析，发送前核对文字，证明原件不会发给模型。")
        AgentGroup {
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (kind in listOf("项目","荣誉","实习","竞赛","志愿服务","其他"))
                    FilterChip(draft.kind == kind,{ draft = draft.copy(kind=kind) },{ Text(kind) },enabled = !busy)
            }
            @Composable fun field(label: String, value: String, limit: Int = 150, change: (String) -> Unit) {
                OutlinedTextField(value,{ change(it.take(limit)) },Modifier.fillMaxWidth(),enabled = !busy,
                    label = { Text(label) },singleLine = limit <= 150)
            }
            field("标题",draft.title) { draft = draft.copy(title=it) }
            field("日期 YYYY-MM-DD",draft.date,10) { draft = draft.copy(date=it) }
            field("角色或级别",draft.role) { draft = draft.copy(role=it) }
            field("能力与技能",draft.skills) { draft = draft.copy(skills=it) }
            field("个人贡献与成果",draft.detail,2000) { draft = draft.copy(detail=it) }
            if (!s.guest) TextButton({ picker.launch(arrayOf("*/*")) },enabled = !busy) {
                Text(if (file != null) "已选原件 · 保存后生效" else draft.proof.ifBlank { "添加证明文件" })
            }
            FilterChip(draft.allow,{ draft = draft.copy(allow=!draft.allow) },
                { Text(if (draft.allow) "可选给奶蛙分析" else "仅自己可见 · 点击允许选择") },enabled = !busy)
            Row {
                Button({ save(false) },enabled = !busy) { Text("保存经历") }
                TextButton({ edit(GrowthRecord()) },enabled = !busy) { Text("新建") }
                if (items.any { it.id == draft.id }) TextButton({ deleting=true },enabled = !busy) { Text("删除") }
            }
            if (error.isNotBlank()) Text(error,color = MaterialTheme.colorScheme.error)
        }
        val material = growthMaterial(items.filter { it.id in selected })
        val goal = goals.find { it.id == goalId }
        if (goals.isNotEmpty()) {
            AgentCaption("可选一个学习目标，结合标准、期限与已有成果一起比较。")
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (item in goals) FilterChip(item.id == goalId,
                    { goalId = if (item.id == goalId) "" else item.id },{ Text(item.title) })
            }
        }
        Button({
            s.material = "成长档案（仅本人自述，请区分事实、推测和待核验内容）\n" + material +
                goal?.let { "\n本人选定目标 · " + listOfNotNull(it.title,it.standard,it.end?.toString(),it.result)
                    .filter(String::isNotBlank).joinToString(" · ") }.orEmpty()
            if (s.input.isBlank()) s.input = if (goal == null)
                "结合这些经历，分析我有哪些能力证据、还缺什么，并建议下一步行动。"
            else "对照目标列出已有能力证据、仍待验证的差距，以及一周内能检验差距的小任务和验收标准。"
            chat()
        },enabled = material.isNotBlank() && !busy && !s.busy && !s.current.isolated) { Text("带入对话 · " + selected.size + " 条") }
        items.forEach { record ->
            AgentGroup {
                Text(record.title,fontWeight = FontWeight.Bold)
                AgentCaption(record.summary())
                if (record.proof.isNotBlank()) AgentCaption("原件 · " + record.proof)
                Row {
                    TextButton({ edit(record) },enabled = !busy) { Text("编辑") }
                    if (record.allow) FilterChip(record.id in selected,{
                        selected = if (record.id in selected) selected-record.id else selected+record.id
                    },{ Text("本次选择") })
                }
            }
        }
    }
}
