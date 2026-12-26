package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun LibraryEditor(edit: LibraryEdit, goals: Map<String,String>, busy: Boolean, save: (LibraryStep) -> Unit) {
    var step by remember(edit) { mutableStateOf(edit.draft) }
    var tools by remember { mutableStateOf(false) }
    val original = edit.previous?.current
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        AgentCaption(if (edit.memory) "请核对内容和范围。只在你点选使用时带入，未经确认不会发给模型。"
            else "保存后可按步骤在本机使用。查询需单独授权，选择发给模型可能计费。")
        Text("来源 · "+step.source,color=MaterialTheme.colorScheme.primary)
        AgentGroup {
            if (original != null && original!=step) {
                Text("原版本 · "+original.title,fontWeight=FontWeight.SemiBold)
                Text(original.body,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (step.source=="导入 SKILL.md") {
                Text("仅导入文本，不执行脚本或下载附件。请核对说明中的外部链接和指令。")
                if (step.pendingTools.isNotBlank()) Text("以下声明不导入，也不会授予权限："+step.pendingTools,
                    color=MaterialTheme.colorScheme.error)
            }
            OutlinedTextField(step.title,{ step=step.copy(title=it) },Modifier.fillMaxWidth(),singleLine=true,
                label={ Text(if (edit.memory) "简短标题" else "技能名") })
            OutlinedTextField(step.body,{ step=step.copy(body=it) },Modifier.fillMaxWidth(),minLines=4,maxLines=11,
                label={ Text(if (edit.memory) "偏好或学习方法" else "描述要怎么做，每行一步") })
        }
        Text("适用目标",fontWeight=FontWeight.SemiBold)
        if (goals.isEmpty()) Text("暂无目标，保存为通用。也可以先创建目标再关联。")
        GoalChoices(goals,step.goalId,"通用") { step=step.copy(goalId=it) }
        if (!edit.memory) {
            TextButton({ tools=!tools }) { Text("可选的本机查询 · 已选 "+step.tools.size+" 项") }
            if (tools) ToolRegistry.sources.forEach { source ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(source in step.tools, { checked ->
                        step=step.copy(tools=if (checked) step.tools+source else step.tools-source)
                    })
                    Text(ToolRegistry.describe(source),fontSize=14.sp)
                }
            }
        }
        val valid = step.title.isNotBlank() && step.body.isNotBlank() && (step.goalId.isEmpty() || step.goalId in goals)
        Button({ save(step.copy(title=step.title.trim(),body=step.body.trim())) },Modifier.fillMaxWidth(),
            enabled=valid && !busy && step!=original) {
            Text(if (edit.memory) "确认记住" else if (original!=null) "保存为新版本" else "确认保存技能")
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
internal fun LibraryDetail(
    item: LibraryItem, goals: Map<String,String>, goal: String, busy: Boolean,
    onGoal: (String) -> Unit, onEdit: (LibraryStep) -> Unit, onSwitch: () -> Unit,
    onDelete: () -> Unit, onExport: () -> Unit, onUse: (String) -> Unit, onLookup: (CampusSource) -> Unit
) {
    val step = item.current
    val usable = !busy && item.usable(goal) && (goal.isEmpty() || goal in goals)
    var note by remember(item) { mutableStateOf("") }
    var showVersions by remember { mutableStateOf(false) }
    var showChecks by remember { mutableStateOf(false) }
    val used = if (item.used==0L) "还未使用" else DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(item.used))
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        AgentGroup {
            Text(step.title,fontSize=20.sp,fontWeight=FontWeight.Bold)
            AgentCaption(step.source+" · "+scopeName(goals,step.goalId)+" · "+if (item.enabled) "已启用" else "已停用")
            AgentCaption("上次选用 · $used")
            HorizontalDivider()
            Text(step.body,lineHeight=26.sp)
        }
        if (!item.memory && item.used > 0) {
            Text("上次练习后有想调整的步骤吗？可以保留原版，修改后再试。",fontSize=14.sp)
            TextButton({ onEdit(step) },enabled=!busy) { Text("改进这个技能") }
        }
        if (step.goalId.isNotEmpty() && goal!=step.goalId) {
            if (step.goalId in goals) OutlinedButton({ onGoal(step.goalId) }) { Text("切换到对应目标 · "+goals[step.goalId]) }
            else Text("原目标已失效，重新编辑范围后才能使用。")
        }
        if (usable) {
            if (!item.memory) {
                OutlinedButton({ showChecks=!showChecks }) { Text("本机练习 · 逐步核对") }
                if (showChecks) {
                    Text("本次练习的勾选离开后清空。",fontSize=13.sp)
                    step.body.lineSequence().filter(String::isNotBlank).forEach { line ->
                        var done by remember { mutableStateOf(false) }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(done,{ done=it })
                            Text(line)
                        }
                    }
                }
                step.tools.filter { it in ToolRegistry.sources }.forEach { source ->
                    OutlinedButton({ onLookup(source) }) { Text("查询 · "+source.label) }
                }
            }
            OutlinedTextField(note,{ note=it },Modifier.fillMaxWidth(),label={ Text("本次问题或练习材料（可选）") })
            Text("只带入本页选中的内容，发送前请核对接收方和费用。",fontSize=13.sp)
            Button({
                val prompt = buildString {
                    if (goal in goals) appendLine("本次目标："+goals[goal])
                    appendLine(if (item.memory) "结合以下已确认的方法或偏好，继续本次学习。" else "请按以下学习流程陪我练习。")
                    appendLine(step.title)
                    appendLine(step.body)
                    if (note.isNotBlank()) appendLine("本次补充："+note)
                }
                onUse(prompt)
            },Modifier.fillMaxWidth().mintPress()) { Text("带到奶蛙预览") }
        }
        HorizontalDivider()
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ onEdit(step) },enabled=!busy) { Text("修改") }
            TextButton(onSwitch,enabled=!busy) { Text(if (item.enabled) "停用" else "启用") }
            if (item.memory) TextButton(onExport,enabled=!busy) { Text("导出明文") }
            if (item.steps.size>1) TextButton({ showVersions=!showVersions }) { Text("版本记录 · "+item.steps.size) }
            TextButton(onDelete,enabled=!busy) { Text("删除",color=MaterialTheme.colorScheme.error) }
        }
        if (showVersions) item.steps.dropLast(1).asReversed().forEachIndexed { index,old ->
            Text("v"+(item.steps.lastIndex-index)+" · "+old.title,fontWeight=FontWeight.SemiBold)
            Text(old.body)
            TextButton({ onEdit(old) },enabled=!busy) { Text("预览恢复此版") }
        }
    }
}
