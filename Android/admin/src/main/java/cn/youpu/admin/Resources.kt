package cn.youpu.admin

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val sampleTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"))

private fun bytes(size: Long): String {
    if (size < 1024) return "$size B"
    var value = size.toDouble()
    for (unit in listOf("KiB","MiB","GiB","TiB")) {
        value /= 1024
        if (value < 1024 || unit == "TiB") return "%.1f %s".format(Locale.ROOT, value, unit)
    }
    return "$size B"
}

internal class ResourceUsage(used: Long, total: Long) {
    val percent = used * 100.0 / total
    val label = "${bytes(used)} / ${bytes(total)}"
}

private fun JSONObject.count(key: String) = (opt(key) as? Number)?.toLong()?.takeIf { it >= 0 }

private fun JSONObject.usage(metric: String): ResourceUsage? {
    val total = count("${metric}_total_bytes") ?: return null
    val used = count("${metric}_used_bytes") ?: return null
    return if (total > 0 && used <= total) ResourceUsage(used, total) else null
}

internal class ResourceSnapshot(row: JSONObject) {
    val sampledAt = sampleTime.format(Instant.ofEpochSecond(row.getLong("sampled_at")))
    val container = when (row.getString("scope")) {
        "container" -> true
        "host" -> false
        else -> throw IllegalArgumentException("未知的资源采样范围")
    }
    val cpu = (row.opt("cpu_percent") as? Number)?.toDouble()?.takeIf { it in 0.0..100.0 }
    val memory = row.usage("memory")
    val disk = row.usage("disk")
    val apiMemory = row.count("api_memory_bytes")?.let(::bytes)
    val uptime = row.count("uptime_seconds")?.let {
        when {
            it >= 86400 -> "${it/86400} 天 ${it/3600%24} 小时"
            it >= 3600 -> "${it/3600} 小时 ${it/60%60} 分钟"
            it >= 60 -> "${it/60} 分钟 ${it%60} 秒"
            else -> "$it 秒"
        }
    }
    val pool = row.count("pool_size")?.let { size ->
        row.count("pool_idle")?.takeIf { it <= size }?.let { "使用 ${size-it} · 空闲 $it" }
    }
}
