package cn.youpu.campus

import java.time.LocalDate

internal data class LocalTask(
    val id: String, val title: String, val date: LocalDate, val finished: Long? = null, val deadline: Long? = null
) {
    fun visible(today: LocalDate) = date == today || date < today && finished == null
    fun mark(done: Boolean, now: Long) = copy(finished = if (done) finished ?: now else null)
}

internal data class Entry(
    val mood: Int? = null, val feelings: Set<String> = emptySet(),
    val win: String = "", val obstacle: String = "", val next: String = "",
    val focus: DayTotal? = null, val done: Int? = null, val titles: Map<String, String> = emptyMap()
) {
    fun hasContent() = mood != null || feelings.isNotEmpty() || win.isNotBlank() ||
        obstacle.isNotBlank() || next.isNotBlank() || focus != null || done != null || titles.isNotEmpty()

    fun toggle(task: LocalTask) = copy(titles = if (task.id in titles) titles - task.id
        else titles + (task.id to task.title))
}

// 午夜后仍可把昨晚的第一件事加入今天，旧日记不补建已过期的待办。
internal fun tomorrowFor(day: LocalDate, today: LocalDate) =
    day.plusDays(1).takeUnless { it < today || day > today }
