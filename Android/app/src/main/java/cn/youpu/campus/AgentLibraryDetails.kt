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
internal fun SkillModes(mode: SkillMode, enabled: Boolean = true, choose: (SkillMode) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        SkillMode.entries.forEach { option ->
            FilterChip(mode==option,{ choose(option) },{ Text(option.label) },enabled=enabled)
        }
    }
    AgentCaption(when (mode) {
        SkillMode.AUTO -> "可在本机建议中引用。向当前模型提问或规划时会附上匹配步骤，可在本次参考中取消，模型调用可能产生费用。改动待办仍需确认。"
        SkillMode.RECOMMEND -> "先推荐，由你决定本次是否采用。"
        SkillMode.MANUAL -> "仅在你点选或明确调用时使用。"
        SkillMode.PAUSED -> "保留步骤和版本，暂停推荐和使用。"
    })
}

@Composable
internal fun SkillReview(step: LibraryStep, limits: AdviceLimits?, adapt: ((LibraryStep) -> Unit)? = null) {
    val preview = remember(step,limits) { skillPreview(step,limits) }
    Text("用途 · "+preview.purpose,fontWeight=FontWeight.Medium)
    if (step.draft) Text("仅存为草稿，补齐关键步骤后才能使用。",color=MaterialTheme.colorScheme.error)
    if (preview.available.isNotEmpty()) Text("可用步骤\n"+preview.available.joinToString("\n"))
    if (preview.unsupported.isNotEmpty()) Text("不支持的步骤或依赖\n"+preview.unsupported.joinToString("\n"),
        color=MaterialTheme.colorScheme.error)
    if (step.pendingTools.isNotBlank()) Text("文件声明的工具未获授权 · "+step.pendingTools)
    AgentCaption("所需数据 · "+preview.data)
    AgentCaption("模型与费用 · "+preview.cost)
    val adapted = preview.adapted
    if (adapted != null && adapt != null) OutlinedButton({ adapt(adapted) }) { Text("预览本机适配版") }
}

@Composable
internal fun LibraryEditor(edit: LibraryEdit, goals: Map<String,String>, busy: Boolean, limits: AdviceLimits?, staging: Boolean = false,
    save: (LibraryStep) -> Unit) {
    var step by remember(edit) { mutableStateOf(edit.draft) }
    var tools by remember { mutableStateOf(false) }
    val original = edit.previous?.current
    val method = !edit.memory && edit.draft.basis.isNotBlank()
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        AgentCaption(if (edit.memory) "请核对内容和范围。只在你点选使用时带入，未经确认不会发给模型。"
            else if (method) "奶蛙整理了一张方法卡。核对依据和步骤，确认后才保存为技能。"
            else "保存后可按步骤在本机使用。查询需单独授权，选择发给模型可能计费。")
        Text("来源 · "+step.source,color=MaterialTheme.colorScheme.primary)
        AgentGroup {
            if (original != null && original!=step) {
                Text("原版本 · "+original.title,fontWeight=FontWeight.SemiBold)
                Text(original.body,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (step.origin!=null || step.source=="导入 SKILL.md") {
                Text("仅导入文本，不执行脚本或下载附件。请核对说明中的外部链接和指令。")
            }
            if (method) OutlinedTextField(step.basis,{ step=step.copy(basis=it) },Modifier.fillMaxWidth(),
                label={ Text("建议依据") },maxLines=5)
            OutlinedTextField(step.title,{ step=step.copy(title=it) },Modifier.fillMaxWidth(),singleLine=true,
                label={ Text(if (edit.memory) "简短标题" else "技能名") })
            OutlinedTextField(step.body,{ step=step.copy(body=it) },Modifier.fillMaxWidth(),minLines=4,maxLines=11,
                label={ Text(if (edit.memory) "偏好或学习方法" else "描述要怎么做，每行一步") })
        }
        Text("适用目标",fontWeight=FontWeight.SemiBold)
        if (goals.isEmpty()) Text("暂无目标，保存为通用。也可以先创建目标再关联。")
        GoalChoices(goals,step.goalId,"通用") { step=step.copy(goalId=it) }
        if (!edit.memory) {
            Text("使用方式",fontWeight=FontWeight.SemiBold)
            SkillModes(step.mode) { step=step.copy(mode=it) }
            TextButton({ tools=!tools }) { Text("可选的本机查询 · 已选 "+step.tools.size+" 项") }
            if (tools) ToolRegistry.sources.forEach { source ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(source in step.tools, { checked ->
                        step=step.copy(tools=if (checked) step.tools+source else step.tools-source)
                    })
                    Text(ToolRegistry.describe(source),fontSize=14.sp)
                }
            }
            if (step.origin!=null || step.source=="导入 SKILL.md") AgentGroup {
                SkillReview(step,limits) { step=it }
            }
        }
        val valid = step.title.isNotBlank() && step.body.isNotBlank() && (!method || step.basis.isNotBlank()) &&
            (step.goalId.isEmpty() || step.goalId in goals)
        Button({ save(step.copy(title=step.title.trim(),body=step.body.trim(),basis=step.basis.trim())) },Modifier.fillMaxWidth(),
            enabled=valid && !busy && edit.previous?.locked!=true && step!=original) {
            Text(when {
                staging -> "应用到导入预览"
                edit.memory -> "确认记住"
                step.draft -> "确认保存草稿"
                original!=null -> "保存为新版本"
                else -> "确认保存技能"
            })
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
internal fun LibraryDetail(
    item: LibraryItem, goals: Map<String,String>, goal: String, busy: Boolean, limits: AdviceLimits?,
    onGoal: (String) -> Unit, onEdit: (LibraryStep) -> Unit, onSwitch: () -> Unit,
    onDelete: () -> Unit, onExport: () -> Unit, onUse: (String) -> Unit, onLookup: (CampusSource) -> Unit,
    onChange: (LibraryItem) -> Unit, onMethod: (LibraryEdit) -> Unit
) {
    val step = item.current
    val usable = !busy && item.usable(goal) && (goal.isEmpty() || goal in goals)
    var note by remember(item) { mutableStateOf("") }
    var showVersions by remember { mutableStateOf(false) }
    var showChecks by remember { mutableStateOf(false) }
    var detach by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val used = if (item.used==0L) "还未使用" else DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(item.used))
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        AgentGroup {
            Text(step.title,fontSize=20.sp,fontWeight=FontWeight.Bold)
            AgentCaption(step.source+" · "+scopeName(goals,step.goalId)+" · "+item.statusLabel())
            if (step.basis.isNotBlank()) Text("建议依据 · "+step.basis)
            step.origin?.let { origin -> AgentCaption("外部来源 · "+origin.name+" "+origin.version) }
            AgentCaption("上次选用 · $used")
            HorizontalDivider()
            Text(step.body,lineHeight=26.sp)
        }
        if (!item.memory) {
            SkillModes(item.mode,!busy) { if (it!=item.mode) onChange(item.withMode(it)) }
            if (step.origin!=null || step.draft) AgentGroup { SkillReview(step,limits) }
        }
        if (!item.memory && item.used > 0 && !item.locked) {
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
                    step.practiceSteps().forEach { line ->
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
                TextButton({ feedback=if (feedback==null) "" else null }) { Text("记录有效的方法") }
                feedback?.let { reason ->
                    OutlinedTextField(reason,{ feedback=it },Modifier.fillMaxWidth(),label={ Text("哪一步有帮助？效果如何？") })
                    OutlinedButton({
                        val method = LibraryStep(step.title+" · 练习心得",step.practiceSteps().joinToString("\n"),"奶蛙学习方法卡",
                            goal,basis="我在「${step.title}」练习中的反馈 · "+reason.trim())
                        onMethod(LibraryEdit(null,method,false))
                    },enabled=reason.isNotBlank()) { Text("整理成可编辑的方法卡") }
                }
            }
            OutlinedTextField(note,{ note=it },Modifier.fillMaxWidth(),label={ Text("本次问题或练习材料（可选）") })
            Text("只带入本页选中的内容，发送前请核对接收方和费用。",fontSize=13.sp)
            Button({
                val prompt = buildString {
                    if (goal in goals) appendLine("本次目标："+goals[goal])
                    appendLine(if (item.memory) "结合以下已确认的方法或偏好，继续本次学习。" else "请按以下学习流程陪我练习。")
                    appendLine(step.title)
                    appendLine(if (item.memory) step.body else step.practiceSteps().joinToString("\n"))
                    if (note.isNotBlank()) appendLine("本次补充："+note)
                }
                onUse(prompt)
            },Modifier.fillMaxWidth().mintPress()) { Text("带到奶蛙预览") }
        }
        HorizontalDivider()
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({ onEdit(step) },enabled=!busy && !item.locked) { Text("修改") }
            if (item.memory) TextButton(onSwitch,enabled=!busy) { Text(if (item.enabled) "停用" else "启用") }
            if (item.memory) TextButton(onExport,enabled=!busy) { Text("导出明文") }
            if (!item.memory) TextButton({ onChange(item.copy(locked=!item.locked)) },enabled=!busy) {
                Text(if (item.locked) "解锁版本" else "锁定版本")
            }
            if (step.origin!=null) TextButton({ detach=true },enabled=!busy && !item.locked) { Text("脱离来源") }
            if (item.steps.size>1) TextButton({ showVersions=!showVersions }) { Text("版本记录 · "+item.steps.size) }
            TextButton(onDelete,enabled=!busy) { Text("删除",color=MaterialTheme.colorScheme.error) }
        }
        if (showVersions) item.steps.dropLast(1).asReversed().forEachIndexed { index,old ->
            Text("v"+(item.steps.lastIndex-index)+" · "+old.title,fontWeight=FontWeight.SemiBold)
            Text(old.body)
            TextButton({ onEdit(item.restoreDraft(old)) },enabled=!busy && !item.locked) { Text("预览恢复此版") }
        }
    }
    if (detach) AlertDialog(onDismissRequest={ detach=false },title={ Text("独立维护此技能？") },
        text={ Text("保留已有版本。以后再次导入同名文件会新建技能。") },
        confirmButton={ TextButton({ detach=false; onChange(item.detach()) },enabled=!busy) { Text("确认脱离") } },
        dismissButton={ TextButton({ detach=false }) { Text("取消") } })
}

internal fun LibraryItem.statusLabel() = when {
    memory -> if (enabled) "已确认" else "已停用"
    else -> listOfNotNull("v"+steps.size,if (current.draft) "草稿" else mode.label,
        if (locked) "已锁定" else null).joinToString(" · ")
}
