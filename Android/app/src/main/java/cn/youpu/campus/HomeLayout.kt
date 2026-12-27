package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import cn.youpu.campus.R.drawable as Art

internal data class HomeSlot(val id: String, val wide: Boolean = true, val links: List<String> = emptyList())
internal val defaultHome = listOf(HomeSlot("course"), HomeSlot("important"), HomeSlot("tasks"), HomeSlot("ai"),
    HomeSlot("goals"), HomeSlot("daily"))

// 当日展示顺序不写回用户布局。未知日期与课程已结束均保留课表。
internal fun dayOffCards(cards: List<HomeSlot>, lessons: List<Lesson>?, hasAdvice: Boolean): List<HomeSlot> {
    if (lessons?.isEmpty() != true) return cards
    val course = cards.find { it.id == "course" } ?: return cards
    val next = cards.find { it.id == "important" }
        ?: cards.find { hasAdvice && it.id == "ai" }
        ?: cards.find { it.id == "tasks" }
        ?: return cards - course
    if (cards.indexOf(next) < cards.indexOf(course)) return cards - course
    return (cards - next).map { if (it == course) next.copy(wide = course.wide) else it }
}

internal data class HomeInfo(val name: String, val icon: Int, val hint: String)
internal val homeLibrary = linkedMapOf(
    "course" to HomeInfo("今日课表", Art.ic_calendar_days, "下一堂课和今天的安排"),
    "important" to HomeInfo("重要事情", Art.ic_bell, "考试、成绩、调课与关注更新"),
    "tasks" to HomeInfo("接下来", Art.ic_list_checks, "当前可做事项与快速添加"),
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

internal fun upgradeHome(raw: String?): List<HomeSlot> {
    val slots = decodeHome(raw)
    if (slots.isEmpty() || slots.any { it.id == "important" }) return slots
    val index = slots.indexOfFirst { it.id == "tasks" }.takeIf { it >= 0 } ?: 0
    return slots.toMutableList().apply { add(index, HomeSlot("important")) }
}

internal fun resizeHome(slots: List<HomeSlot>, id: String) =
    slots.map { if (it.id == id) it.copy(wide = !it.wide) else it }

internal fun moveHome(slots: List<HomeSlot>, id: String, target: String): List<HomeSlot> {
    val from = slots.indexOfFirst { it.id == id }
    val to = slots.indexOfFirst { it.id == target }
    if (from < 0 || to < 0 || from == to) return slots
    return slots.toMutableList().apply { add(to, removeAt(from)) }
}

// 每个半宽空位由后面第一张半宽卡片补齐，整行卡片之间的相对顺序不变。
internal fun alignHome(cards: List<HomeSlot>): List<HomeSlot> = buildList {
    var gap = -1
    for (card in cards) {
        if (card.wide) add(card)
        else if (gap == -1) {
            add(card)
            gap = size
        } else {
            add(gap,card)
            gap = -1
        }
    }
}

internal fun dropHome(cards: List<HomeSlot>, id: String, target: String): List<HomeSlot> {
    if (id == target) return cards
    val rows = homeRows(alignHome(cards),true)
    val source = rows.firstOrNull { row -> row.any { it.id == id } } ?: return cards
    val destination = rows.firstOrNull { row -> row.any { it.id == target } } ?: return cards
    // 横跨整行时按行移动，避免重新补位把刚拖走的半宽卡片吸回原处。
    if (source.first().wide || destination.first().wide) {
        return rows.toMutableList().apply {
            add(rows.indexOf(destination),removeAt(rows.indexOf(source)))
        }.flatten()
    }
    return alignHome(moveHome(rows.flatten(),id,target))
}

internal fun homeRows(cards: List<HomeSlot>, split: Boolean): List<List<HomeSlot>> = buildList {
    var i = 0
    while (i < cards.size) {
        val first = cards[i++]
        if (split && !first.wide && cards.getOrNull(i)?.wide == false) add(listOf(first, cards[i++]))
        else add(listOf(first))
    }
}

internal fun pairEmptyHome(tasks: Int?, activeGoals: Int?) = tasks == 0 && activeGoals == 0

// 先留出一整行给两张空卡，避免被前面的半宽卡拆散。渲染仍传原卡片，拖动和保存不改变用户选的宽度。
internal fun displayHomeRows(cards: List<HomeSlot>, split: Boolean, pairEmpty: Boolean): List<List<HomeSlot>> {
    if (!split) return homeRows(cards,false)
    val pair = if (pairEmpty) cards.filter { it.id == "tasks" || it.id == "goals" } else emptyList()
    if (pair.size != 2) return homeRows(alignHome(cards),true)
    val reserved = (cards - pair.last()).map { if (it == pair.first()) it.copy(wide=true) else it }
    return homeRows(alignHome(reserved),true).map { if (it.first().id == pair.first().id) pair else it }
}

@Composable
internal fun HomeGrid(cards: List<HomeSlot>, raised: String? = null, pairEmpty: Boolean = false,
                      content: @Composable (HomeSlot, Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val split = maxWidth >= 300.dp && LocalDensity.current.fontScale < 1.35f
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in displayHomeRows(cards,split,pairEmpty)) {
                Row(Modifier.fillMaxWidth().zIndex(if (row.any { it.id == raised }) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { card ->
                        key(card.id) { Box(Modifier.weight(1f).zIndex(if (card.id == raised) 1f else 0f)) { content(card, row.size == 1) } }
                    }
                }
            }
        }
    }
}
