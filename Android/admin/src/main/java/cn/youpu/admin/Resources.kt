package cn.youpu.admin

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val beijing = ZoneId.of("Asia/Shanghai")
private val sampleTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(beijing)
private fun timestamp(at: Long) = sampleTime.format(Instant.ofEpochSecond(at))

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

private fun JSONObject.number(key: String) = (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
private fun JSONObject.count(key: String) = number(key)?.toLong()
private fun JSONObject.speed(key: String) = count(key)?.let { bytes(it) + "/s" }

private fun JSONObject.usage(metric: String): ResourceUsage? {
    val prefix = if (metric.isEmpty()) "" else "${metric}_"
    val total = count(prefix + "total_bytes") ?: return null
    val used = count(prefix + "used_bytes") ?: return null
    return if (total > 0 && used <= total) ResourceUsage(used, total) else null
}

private fun JSONObject.uptime() = count("uptime_seconds")?.let {
    when {
        it >= 86400 -> "${it/86400} 天 ${it/3600%24} 小时"
        it >= 3600 -> "${it/3600} 小时 ${it/60%60} 分钟"
        it >= 60 -> "${it/60} 分钟 ${it%60} 秒"
        else -> "$it 秒"
    }
}

private fun JSONObject.pool() = count("pool_size")?.let { size ->
    count("pool_idle")?.takeIf { it <= size }?.let { "使用 ${size-it} · 空闲 $it" }
}

internal sealed interface ResourceData
internal class ResourceSnapshot(row: JSONObject) : ResourceData {
    val sampledAt = timestamp(row.getLong("sampled_at"))
    val container = when (row.getString("scope")) {
        "container" -> true
        "host" -> false
        else -> throw IllegalArgumentException("未知的资源采样范围")
    }
    val cpu = (row.opt("cpu_percent") as? Number)?.toDouble()?.takeIf { it in 0.0..100.0 }
    val memory = row.usage("memory")
    val disk = row.usage("disk")
    val apiMemory = row.count("api_memory_bytes")?.let(::bytes)
    val uptime = row.uptime()
    val pool = row.pool()
}

internal enum class MonitorRange(val key: String, val label: String, val seconds: Long, val step: Long, format: String) {
    LIVE("live","实时 10 分钟",600,15,"HH:mm:ss"),
    DAY("day","24 小时",86400,300,"MM-dd HH:mm"),
    WEEK("week","7 天",604800,3600,"MM-dd HH:mm");

    private val time = DateTimeFormatter.ofPattern(format).withZone(beijing)
    fun labelAt(at: Long) = time.format(Instant.ofEpochSecond(at))
}

internal enum class Metric(val key: String, val title: String) {
    HOST_CPU("host_cpu","CPU 占用"), HOST_MEMORY("host_memory","内存占用"),
    RX("rx_bps","网络下载"), TX("tx_bps","网络上传"),
    READ("read_bps","磁盘读取"), WRITE("write_bps","磁盘写入"),
    DOCKER_CPU("docker_cpu","容器 CPU 合计"), DOCKER_MEMORY("docker_memory","容器内存合计"),
    API_CPU("api_cpu","API CPU 占用"), API_MEMORY("api_memory","API 进程内存"), POOL("pool_used","使用中连接");

    fun format(value: Double) = when (this) {
        RX,TX,READ,WRITE -> bytes(value.toLong()) + "/s"
        API_MEMORY,DOCKER_MEMORY -> bytes(value.toLong())
        POOL -> "%.1f 个".format(Locale.ROOT,value)
        else -> "%.1f%%".format(Locale.ROOT,value)
    }
}

// 保留缺失的采样区间，避免将断线前后的两次读数直接连起来。
internal class Trend(val end: Long, val range: MonitorRange, points: List<Pair<Long,Double?>>,
                     val interval: Long = range.step) {
    val start=end-range.seconds
    fun x(at: Long) = (at-start).toFloat()/range.seconds
    val segments=mutableListOf<MutableList<Pair<Long,Double>>>()
    val peak: Double?
    init {
        var last: Long? = null
        for ((at,value) in points) {
            if (at !in start..end) continue
            if (value == null) continue
            if (last == null || at-last > interval) segments.add(mutableListOf())
            segments.last().add(at to value)
            last=at
        }
        peak=segments.maxOfOrNull { segment -> segment.maxOf { it.second } }
    }
}

internal class WindowsHost(row: JSONObject) {
    val sampledAt = timestamp(row.getLong("sampled_at"))
    val cpu = row.number("cpu_percent")?.takeIf { it <= 100 }
    val memory = row.usage("memory")
    val uptime = row.uptime()
    val rx = row.speed("rx_bps")
    val tx = row.speed("tx_bps")
    val read = row.speed("read_bps")
    val write = row.speed("write_bps")
    val drives = row.getJSONArray("drives").rows().map { it.getString("name") to it.usage("") }
}

internal class ContainerReading(row: JSONObject) {
    val name = row.getString("name")
    val state = when (row.getString("state")) {
        "running" -> "运行中"
        "paused" -> "已暂停"
        "exited" -> "已停止"
        "restarting" -> "重启中"
        "created" -> "已创建"
        "dead" -> "异常"
        "removing" -> "移除中"
        else -> "未知"
    }
    val cpu = row.number("cpu_percent")?.let(Metric.DOCKER_CPU::format)
    val memory = row.count("memory_bytes")?.let(::bytes)
    val restarts = row.count("restarts")?.let { "$it 次" }
}

internal class ServiceReading(row: JSONObject) {
    val cpu = row.number("cpu_percent")?.let(Metric.API_CPU::format)
    val memory = row.count("memory_bytes")?.let(::bytes)
    val uptime = row.uptime()
    val pool = row.pool()
}

internal class ResourceOverview(row: JSONObject, val range: MonitorRange) : ResourceData {
    init { require(row.getString("range")==range.key && row.getLong("step_seconds")==range.step) }
    private val now = row.getLong("sampled_at")
    val sampledAt = timestamp(now)
    // 与服务端同一宽限，允许 Windows 时钟领先容器至多 5 秒。
    val host = row.optJSONObject("host")?.takeIf { now-it.getLong("sampled_at") in -5..45 }?.let(::WindowsHost)
    val containersAt = row.count("containers_at")?.takeIf { now-it in -5..90 }?.let(::timestamp)
    val containers = if (containersAt==null) emptyList() else row.getJSONArray("containers").rows().map(::ContainerReading)
    val service = row.optJSONObject("service")?.let(::ServiceReading)
    private val history = row.getJSONArray("history").rows()
    fun chart(metric: Metric): Trend {
        // 实时序列按 15 秒分桶，容器每 30 秒采集，不能把中间的空桶当成掉线。
        val docker = metric==Metric.DOCKER_CPU || metric==Metric.DOCKER_MEMORY
        val interval = if (range==MonitorRange.LIVE && docker) 30L else range.step
        val points=history.map { point ->
            point.getLong("at") to point.number(metric.key)?.takeIf {
                (metric != Metric.HOST_CPU && metric != Metric.HOST_MEMORY) || it <= 100
            }
        }
        return Trend(now,range,points,interval)
    }
}

internal suspend fun loadResources(range: MonitorRange, get: suspend (String) -> JSONObject): ResourceData =
    try { ResourceOverview(get("resources/overview?range=${range.key}"), range) }
    catch (e: ResponseError) {
        if (e.status != 404) throw e
        ResourceSnapshot(get("resources"))
    }
