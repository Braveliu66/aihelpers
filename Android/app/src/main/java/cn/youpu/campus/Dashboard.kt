package cn.youpu.campus

import java.time.LocalDate
import java.time.format.DateTimeFormatter

// 教务认证进度不代替有谱登录，已有的有谱会话也不会随教务失效。
fun enteredCampus(hasAccount: Boolean, preview: Boolean, guest: Boolean) =
    hasAccount || preview || guest

// 校方日期只有月日，调用方仅传入本次验证的当前周。
fun Week.onDate(date: LocalDate): List<Lesson>? {
    val day = date.dayOfWeek.value
    if (dates.getOrNull(day - 1) != date.format(DateTimeFormatter.ofPattern("MM/dd"))) return null
    return lessons.filter { it.day == day }.sortedBy { it.slot }
}
