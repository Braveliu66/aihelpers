package cn.youpu.campus

import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal val marketCategories = listOf("教材", "数码", "出行", "生活", "服饰", "运动", "娱乐", "其他")
internal val marketConditions = listOf("全新", "几乎全新", "轻微使用", "明显使用", "需维修")
internal val marketDates = listOf("不限时间", "近 24 小时", "近 7 天", "近 30 天")
internal val marketSorts = listOf("最新发布", "价格从低到高", "价格从高到低")

internal fun marketPrice(cents: Int) = cents.toBigDecimal().movePointLeft(2).stripTrailingZeros().toPlainString()
internal fun marketCents(text: String) = text.trim().takeIf { it.matches(Regex("""[0-9]{1,7}(\.[0-9]{1,2})?""")) }
    ?.toBigDecimal()?.movePointRight(2)?.intValueExact()

internal data class MarketFilter(
    val term: String = "", val category: String = "", val condition: String = "",
    val min: String = "", val max: String = "", val school: String = "", val period: Int = 0, val sort: Int = 0
) {
    private val low = if (min.isBlank()) 0 else marketCents(min)
    private val high = if (max.isBlank()) Int.MAX_VALUE else marketCents(max)
    val valid = low != null && high != null && low <= high

    fun apply(rows: List<MarketItem>, now: Long): List<MarketItem> {
        val since = now - listOf(0, 1, 7, 30)[period] * 86_400_000L
        val matching = rows.filter {
            (category.isEmpty() || category == it.category) && (condition.isEmpty() || condition == it.condition) &&
                (school.isEmpty() || school == it.seller.school) && (period == 0 || it.createdAt >= since) &&
                it.price in (low ?: 0)..(high ?: Int.MAX_VALUE) &&
                listOf(it.title, it.description, it.place).any { field -> field.contains(term.trim(), true) }
        }
        return when (sort) {
            1 -> matching.sortedBy { it.price }
            2 -> matching.sortedByDescending { it.price }
            else -> matching.sortedByDescending { it.createdAt }
        }
    }
}

private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal fun marketTime(at: Long) =
    if (at == 0L) "" else Instant.ofEpochMilli(at).atZone(beijing).format(timeFormat)

internal fun marketMeeting(time: LocalDateTime, place: String, now: LocalDateTime) =
    if (time.isAfter(now) && place.isNotBlank()) time.format(timeFormat) + " · " + place.trim() else null

internal val MarketPerson.identity get() = listOf(label, gender).filter { it.isNotBlank() }.joinToString(" · ")
internal val MarketThread.visible get() = mode == "normal" && !blocked
internal val MarketThread.heading get() = when (ended) {
    "sold" -> "已售出 · " + peer.name
    "withdraw" -> "已下架 · " + peer.name
    else -> title.ifBlank { "商品暂不可见 · " + peer.name }
}

// 每件已售或下架商品仍有自己的分组。组序和组内顺序均取最新可见消息。
internal fun marketGroups(threads: List<MarketThread>, tab: Int) = threads
    .filter { it.visible && it.state == "accepted" && when (tab) {
        1 -> !it.selling
        2 -> it.selling
        3 -> it.unread > 0
        else -> true
    } }
    .sortedWith(compareByDescending<MarketThread> { it.lastAt }.thenByDescending { it.lastId })
    .groupBy { it.item }
