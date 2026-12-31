package cn.youpu.campus

import android.content.SharedPreferences
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art

private enum class Tone(val color: Color) {
    Jade(Color(0xFF147B88)), Blue(Color(0xFF3D85E8)), Orange(Color(0xFFE48429)),
    Coral(Color(0xFFE05C60)), Violet(Color(0xFF8963DC))
}

private data class Tool(val name: String, val icon: Int, val tone: Tone, val aliases: String = "", val url: String? = null)

// 跳转仍用已有名称，搜索别名只参与查找，不写入旧首页布局或通知目标。
private val toolGroups = linkedMapOf(
    "教务查询" to listOf(
        Tool("课程表", Art.mint_calendar_days, Tone.Jade, "课表 上课 周课表"),
        Tool("查成绩", Art.mint_chart_no_axes_combined, Tone.Blue, "查分 分数 学分绩 排名"),
        Tool("考试安排", Art.mint_book_open_check, Tone.Orange, "考场 考试时间"),
        Tool("空闲教室", Art.mint_landmark, Tone.Violet, "空教室 自习室"),
        Tool("教务个人数据", Art.mint_graduation_cap, Tone.Blue, "学籍 教务处 个人信息")),
    "学习与规划" to listOf(
        Tool("重要事情", Art.ic_bell, Tone.Orange, "重要事件 已收起"),
        Tool("待办清单", Art.mint_list_checks, Tone.Blue, "今日任务"),
        Tool("番茄专注", Art.mint_timer, Tone.Coral, "番茄钟 定时器"),
        Tool("每日复盘", Art.mint_notebook_pen, Tone.Orange, "日记"),
        Tool("个人知识库", Art.mint_folder_open, Tone.Jade, "个人资料库 课件 笔记"),
        Tool("数据统计", Art.mint_chart_column, Tone.Violet, "学习统计")),
    "校园资讯" to listOf(
        Tool("校园资讯", Art.mint_megaphone, Tone.Orange, "通知 公告 新闻"),
        Tool("校招信息", Art.mint_briefcase_business, Tone.Blue, "招聘 就业"),
        Tool("AI 日报", Art.mint_newspaper, Tone.Violet, "AI日报 人工智能"),
        Tool("校园知识库", Art.mint_book_open, Tone.Jade, url = "https://hitwh.space/")),
    "校园生活" to listOf(
        Tool("活动日历", Art.mint_calendar_days, Tone.Jade, "校园活动 文化素质 创新学分 讲座 志愿服务 报名"),
        Tool("闲置集市", Art.mint_shopping_bag, Tone.Orange, "二手 交易"),
        Tool("临时组队", Art.mint_users_round, Tone.Blue, "比赛 课设 运动 拼车 招募"),
        Tool("任务委托", Art.mint_list_checks, Tone.Blue, "跑腿 搬运 代购 辅导 接单 互助"),
        Tool("同频交友", Art.mint_users_round, Tone.Violet, "匹配"),
        Tool("好物分享", Art.mint_gift, Tone.Coral, "美食"),
        Tool("经验分享", Art.mint_messages_square, Tone.Jade, "求助 讨论"),
        Tool("哈小工", Art.mint_panels_top_left, Tone.Blue, url = "https://haxiaogong.online/"),
        Tool("哈威工具箱", Art.mint_layout_grid, Tone.Orange, url = "https://jumaoqaq.cn/index.html"))
)
private val byName = toolGroups.values.flatten().associateBy { it.name }
internal fun toolUrl(name: String) = byName[name]?.url
internal val tools = byName.values.map { it.name to it.icon }
internal fun commonTools(raw: String?) = raw?.split(',')?.filter { it in byName }?.distinct()?.take(4)
    ?: byName.keys.take(4)

internal fun searchTools(query: String) = byName.values.filter {
    it.name.contains(query.trim(), true) || it.aliases.contains(query.trim(), true)
}.map { it.name }

@Composable
internal fun CampusTools(prefs: SharedPreferences, owner: String, week: Week?, query: String,
                         changeQuery: (String) -> Unit, open: (String) -> Unit) {
    val key = "pinned:$owner"
    var pinned by remember(key) { mutableStateOf(commonTools(prefs.getString(key, null))) }
    var editing by rememberSaveable(owner) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    fun launch(name: String) { focus.clearFocus(); open(name) }
    val clear = Color.Transparent
    TextField(query, changeQuery, Modifier.fillMaxWidth(), singleLine = true,
        leadingIcon = { Glyph(Art.mint_search, tint = colors.onSurfaceVariant) },
        trailingIcon = if (query.isEmpty()) null else ({ IconButton({ changeQuery("") }) { Glyph(Art.mint_x, "清空搜索") } }),
        placeholder = { Text("搜索校园功能") }, shape = RoundedCornerShape(15.dp),
        colors = TextFieldDefaults.colors(focusedIndicatorColor = clear, unfocusedIndicatorColor = clear,
            focusedContainerColor = colors.surface, unfocusedContainerColor = colors.surfaceVariant))
    if (query.isNotBlank()) {
        val matches = searchTools(query)
        Text(if (matches.isEmpty()) "没有匹配的功能" else "搜索结果", style = MaterialTheme.typography.titleMedium)
        ToolGrid(matches.map(byName::getValue), false, ::launch)
        return
    }
    Column(Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(21.dp))
        .animateContentSize().padding(horizontal = 6.dp).padding(bottom = 9.dp)) {
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("常用功能", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton({ editing = true }) { Glyph(Art.mint_pencil, size = 14); Text(" 编辑") }
        }
        if (pinned.isNotEmpty()) ToolGrid(pinned.map(byName::getValue), true, ::launch)
        else TextButton({ editing = true }, Modifier.align(Alignment.CenterHorizontally)) { Text("＋ 添加常用功能") }
    }
    for ((title, all) in toolGroups) {
        val entries = all.filterNot { it.name in pinned }
        if (entries.isEmpty()) continue
        if (entries.singleOrNull()?.name == "教务个人数据") {
            Row(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(18.dp))
                .background(colors.surface).clickable { launch("教务个人数据") }.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(Art.mint_graduation_cap, tint = Tone.Blue.color, size = 23)
                Text("教务个人数据", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                if (week != null) Text("第 ${week.number} 周", color = colors.onSurfaceVariant, fontSize = 13.sp)
                Glyph(Art.mint_chevron_right, tint = colors.onSurfaceVariant, size = 16)
            }
            continue
        }
        val stats = entries.size == 5 && entries.last().name == "数据统计"
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (stats) Row(Modifier.mintPress().clickable { launch("数据统计") }.padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Art.mint_chart_column, size = 15)
                    Text(" 数据统计 ", color = colors.primary, fontSize = 13.sp)
                    Glyph(Art.mint_chevron_right, size = 14)
                }
            }
            ToolGrid(if (stats) entries.dropLast(1) else entries, false, ::launch)
        }
    }
    if (editing) EditCommonTools(pinned, { editing = false }) {
        prefs.edit().putString(key, it.joinToString(",")).apply()
        pinned = it
        editing = false
    }
}

@Composable
private fun ToolGrid(entries: List<Tool>, featured: Boolean, open: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth.value / (76 * LocalDensity.current.fontScale)).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            entries.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    for (tool in row) key(tool.name) {
                        val tone = tool.tone.color
                        val shade = if (campusDark()) lerp(tone, Color.White, .3f) else tone
                        val shape = RoundedCornerShape(14.dp)
                        Column(Modifier.weight(1f).mintPress().clip(shape).clickable { open(tool.name) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            val surface = if (featured) Modifier.background(Brush.linearGradient(
                                listOf(if (tool.tone == Tone.Jade) MintAccent else lerp(tone, Color.White, .24f), tone)), shape)
                            else Modifier.background(shade.copy(alpha = .13f), shape)
                            Box(Modifier.size(if (featured) 46.dp else 43.dp).then(surface),
                                contentAlignment = Alignment.Center) {
                                Glyph(tool.icon, tint = if (featured) Color.White else shade, size = 23)
                            }
                            Text(tool.name, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center)
                        }
                    }
                    if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun EditCommonTools(initial: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var names by rememberSaveable { mutableStateOf(ArrayList(initial)) }
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("编辑常用功能", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton({ names = ArrayList(commonTools(null)) }) { Text("恢复默认") }
            }
            Text("已选择 ${names.size} / 4", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Column(Modifier.animateContentSize()) {
                names.forEachIndexed { index, name -> key(name) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ names = ArrayList(names - name) }) {
                            Glyph(Art.mint_x, "移除$name", MaterialTheme.colorScheme.error)
                        }
                        Text(name, Modifier.weight(1f))
                        fun move(to: Int) { names = ArrayList(names).apply { add(to, removeAt(index)) } }
                        IconButton({ move(index - 1) }, enabled = index > 0) {
                            Icon(painter = androidx.compose.ui.res.painterResource(Art.mint_chevron_up), "上移$name")
                        }
                        IconButton({ move(index + 1) }, enabled = index < names.lastIndex) {
                            Icon(painter = androidx.compose.ui.res.painterResource(Art.mint_chevron_down), "下移$name")
                        }
                    }
                } }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                byName.keys.filterNot { it in names }.forEach { name ->
                    SuggestionChip({ names = ArrayList(names + name) }, label = { Text("＋ $name") }, enabled = names.size < 4)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(close, Modifier.weight(1f)) { Text("取消") }
                Button({ save(names.toList()) }, Modifier.weight(1f)) { Text("保存") }
            }
        }
    }
}
