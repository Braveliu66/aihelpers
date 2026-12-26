package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import cn.youpu.campus.R.drawable as Art

internal data class HomeSlot(val id: String, val wide: Boolean = true, val links: List<String> = emptyList())
internal val defaultHome = listOf(HomeSlot("daily"), HomeSlot("tasks"), HomeSlot("course", false),
    HomeSlot("goals", false), HomeSlot("ai"))

internal data class HomeInfo(val name: String, val icon: Int, val hint: String)
internal val homeLibrary = linkedMapOf(
    "course" to HomeInfo("今日课表", Art.ic_calendar_days, "下一堂课和今天的安排"),
    "tasks" to HomeInfo("今日待办", Art.ic_list_checks, "未完成事项与快速添加"),
    "exam" to HomeInfo("考试倒计时", Art.ic_book_marked, "最近考试时间和考场"),
    "goals" to HomeInfo("目标与规划", Art.ic_book_marked, "正在进行的学习目标"),
    "focus" to HomeInfo("番茄专注", Art.ic_timer, "今日进度与七天趋势"),
    "statistics" to HomeInfo("学习统计", Art.ic_chart_column, "本周学习概览"),
    "review" to HomeInfo("每日复盘", Art.ic_notebook_pen, "今天及最近一周的记录"),
    "ai" to HomeInfo("奶蛙助手", Art.ic_bot, "关注的变化和学习建议"),
    "daily" to HomeInfo("AI 日报", Art.ic_notebook_pen, "订阅后仅显示未看完的新刊"),
    "messages" to HomeInfo("消息中心", Art.ic_bell, "未读消息与重要提醒"),
    "campus" to HomeInfo("校园订阅", Art.ic_megaphone, "关注栏目的最新消息"),
    "links" to HomeInfo("快捷入口", Art.ic_layout_grid, "选择常用功能")
)

internal val homeLinks = tools +
    listOf("目标与规划" to Art.ic_book_marked, "聊一聊" to Art.ic_bot, "消息通知" to Art.ic_bell)

// 仅保存布局和入口，不复制各业务卡片的数据。空串表示用户主动清空。
internal fun encodeHome(slots: List<HomeSlot>) = slots.joinToString(";") {
    it.id + ":" + (if (it.wide) "1" else "0") + ":" + it.links.joinToString(",")
}

internal fun decodeHome(raw: String?): List<HomeSlot> = raw?.split(';')?.mapNotNull {
    val parts = it.split(':')
    if (parts.size != 3 || parts[0] !in homeLibrary) return@mapNotNull null
    val links = parts[2].split(',').map { name -> if (name == "个人资料库") "个人知识库" else name }
        .distinct().filter { name -> homeLinks.any { it.first == name } }.take(4)
    if (parts[0] == "links" && links.isEmpty()) return@mapNotNull null
    HomeSlot(parts[0], parts[1] == "1", links)
}?.distinctBy { it.id } ?: defaultHome

internal fun moveHome(slots: List<HomeSlot>, id: String, target: String): List<HomeSlot> {
    val from = slots.indexOfFirst { it.id == id }
    val to = slots.indexOfFirst { it.id == target }
    if (from < 0 || to < 0 || from == to) return slots
    return slots.toMutableList().apply { add(to, removeAt(from)) }
}

internal fun homeRows(cards: List<HomeSlot>, split: Boolean): List<List<HomeSlot>> = buildList {
    var i = 0
    while (i < cards.size) {
        val first = cards[i++]
        if (split && !first.wide && cards.getOrNull(i)?.wide == false) add(listOf(first, cards[i++]))
        else add(listOf(first))
    }
}

@Composable
internal fun HomeGrid(cards: List<HomeSlot>, content: @Composable (HomeSlot, Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val split = maxWidth >= 300.dp && LocalDensity.current.fontScale < 1.35f
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in homeRows(cards, split)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { card ->
                        key(card.id) { Box(Modifier.weight(1f)) { content(card, card.wide || !split) } }
                    }
                    if (split && row.size == 1 && !row[0].wide) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
