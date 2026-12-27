package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.UUID

internal data class SkillBatch(val rows: List<SkillCandidate>, val invalid: Int)

@Composable
internal fun SkillImportPage(batch: SkillBatch, library: AgentLibrary, goals: Map<String,String>,
    limits: AdviceLimits?, back: () -> Unit, save: (List<Pair<LibraryItem?,LibraryItem>>) -> Unit) {
    val rows = remember(batch) { batch.rows.toMutableStateList() }
    var editor by remember { mutableStateOf<Int?>(null) }
    val busy = library.busy
    fun configureNew(change: (LibraryStep) -> LibraryStep) {
        for (index in rows.indices) {
            val row = rows[index]
            if (row.previous==null && row.problem.isEmpty()) rows[index]=row.copy(step=change(row.step))
        }
    }
    fun close() {
        if (editor!=null) editor=null else if (!busy) back()
    }
    BackHandler { close() }
    Column(Modifier.fillMaxSize().mintEnter("import")) {
        MintTopBar(if (editor==null) "导入预览" else "编辑待导入技能",::close)
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) content@{
            if (library.error.isNotBlank()) Text(library.error,color=MaterialTheme.colorScheme.error)
            editor?.let { index ->
                val row = rows[index]
                LibraryEditor(LibraryEdit(row.previous,row.step,false),goals,busy,limits,staging=true) {
                    rows[index]=row.copy(step=it)
                    editor=null
                }
                return@content
            }
            val selected = rows.filter { it.selected }
            val ready = selected.isNotEmpty() && selected.all { it.ready && (it.step.goalId.isEmpty() || it.step.goalId in goals) }
            LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                item {
                    AgentCaption("仅在本机读取文本，不运行脚本、不下载附件、不授予权限。请核对外部指令和链接。")
                    if (batch.invalid>0) Text("${batch.invalid} 个文件无法读取。请选择 64 KB 以内、含 name、description 和正文的 UTF-8 SKILL.md。",
                        color=MaterialTheme.colorScheme.error)
                }
                val first = rows.firstOrNull { it.previous==null && it.problem.isEmpty() }
                if (first!=null) item {
                    AgentGroup {
                        Text("新技能的默认设置",fontWeight=FontWeight.SemiBold)
                        AgentCaption("批量设置目标和使用方式。更新已有技能会保留原设置。")
                        GoalChoices(goals,first.step.goalId,"通用") { goal ->
                            configureNew { it.copy(goalId=goal) }
                        }
                        SkillModes(first.step.mode,!busy) { mode ->
                            configureNew { it.copy(mode=mode) }
                        }
                    }
                }
                itemsIndexed(rows) { index,row ->
                    AgentGroup {
                        val step = row.step
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(row.selected,{ rows[index]=row.copy(selected=it) },enabled=row.problem.isEmpty() && !busy)
                            Text(step.title,fontWeight=FontWeight.Bold)
                        }
                        if (row.problem.isNotEmpty()) Text(row.problem,color=MaterialTheme.colorScheme.error)
                        if (!row.selected) return@AgentGroup
                        AgentCaption(listOfNotNull(if (row.previous==null) "新建" else "更新",step.origin?.version?.takeIf { it.isNotEmpty() },
                            scopeName(goals,step.goalId),step.mode.label).joinToString(" · "))
                        if (step.goalId.isNotEmpty() && step.goalId !in goals)
                            Text("请编辑并重新选择目标。",color=MaterialTheme.colorScheme.error)
                        if (row.update!=null) UpdateChoices(row,!busy) { rows[index]=it }
                        if (row.ready) {
                            SkillReview(step,limits) { rows[index]=row.copy(step=it) }
                            OutlinedButton({ editor=index },enabled=!busy) { Text("查看全文并编辑") }
                        }
                    }
                }
            }
            Button({
                save(selected.map { row ->
                    val next = row.previous?.edit(row.step) ?: LibraryItem(UUID.randomUUID().toString(),false,listOf(row.step))
                    row.previous to next
                })
            },Modifier.fillMaxWidth(),enabled=!busy && ready) {
                Text(if (busy) "正在保存…" else "确认导入或更新 · ${selected.size} 项")
            }
        }
    }
}

@Composable
private fun UpdateChoices(row: SkillCandidate, enabled: Boolean, change: (SkillCandidate) -> Unit) {
    val update = requireNotNull(row.update)
    var compare by remember { mutableStateOf(false) }
    Text(update.summary)
    TextButton({ compare=!compare }) { Text(if (compare) "收起对照" else "对照原版、本机版和新版") }
    if (compare) {
        Text("导入原版\n"+update.base)
        Text("本机版\n"+update.local)
        Text("外部新版\n"+update.incoming)
    }
    if (!row.ready) Text("请逐处选择保留的改动。",color=MaterialTheme.colorScheme.error)
    update.choices.forEachIndexed { index,conflict ->
        HorizontalDivider()
        Text("冲突 ${index+1} · 原文\n"+conflict.base)
        Text("本机\n"+conflict.local)
        Text("新版\n"+conflict.incoming)
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            FilterChip(row.choices[index]==false,{ change(row.resolve(index,false)) },{ Text("保留本机") },enabled=enabled)
            FilterChip(row.choices[index]==true,{ change(row.resolve(index,true)) },{ Text("采用新版") },enabled=enabled)
        }
    }
}
