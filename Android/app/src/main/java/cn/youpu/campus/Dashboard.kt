package cn.youpu.campus

import java.time.LocalDate
import java.time.format.DateTimeFormatter

fun enteredCampus(hasAccount: Boolean, stage: String) =
    hasAccount || stage in listOf("portal", "ready", "schedule_failed")

// 校方日期只有月日，调用方仅传入本次验证的当前周。
fun Week.onDate(date: LocalDate): List<Lesson>? {
    val day = date.dayOfWeek.value
    if (dates.getOrNull(day - 1) != date.format(DateTimeFormatter.ofPattern("MM/dd"))) return null
    return lessons.filter { it.day == day }.sortedBy { it.slot }
}
