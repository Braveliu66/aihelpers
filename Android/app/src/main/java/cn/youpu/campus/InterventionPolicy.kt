package cn.youpu.campus

import java.time.Instant

internal enum class InterventionSignal { Calendar, Usage, Activity }
internal enum class TimingReading { Busy, NoConflict, Unknown }

// 风险成立时即可介入，最迟处理时间由各条风险的依据决定。辅助信号只能收紧时机。
internal data class InterventionPolicy(
    val busyUntil: Instant = Instant.EPOCH,
    val signals: Set<InterventionSignal> = emptySet()
) {
    fun decide(now: Instant, expires: Instant?, quiet: Boolean = false,
               readings: Map<InterventionSignal,TimingReading> = emptyMap()): Delivery = when {
        expires == null || now >= expires -> Delivery.InApp
        quiet || now < busyUntil -> Delivery.Later
        signals.any { readings[it] == TimingReading.Busy } -> Delivery.Later
        signals.any { readings[it] != TimingReading.NoConflict } -> Delivery.InApp
        else -> Delivery.Notify
    }
}

internal fun stepTiming(lastStepMs: Long, elapsedMs: Long) = when {
    lastStepMs <= 0 || lastStepMs > elapsedMs -> TimingReading.Unknown
    elapsedMs - lastStepMs < 60_000 -> TimingReading.Busy
    else -> TimingReading.NoConflict
}

internal val InsightState.intervention get() = InterventionPolicy(
    Instant.ofEpochMilli(data.optLong("busyUntil")),
    InterventionSignal.entries.filterTo(mutableSetOf()) { data.optBoolean("timing-${it.name}") }
)

internal fun InsightState.allowTiming(signal: InterventionSignal, value: Boolean) {
    // 时机偏好不改变内容来源授权，也不应重写已存规划草案的版本。
    data.put("timing-${signal.name}",value)
}

internal fun InsightState.busyUntil(until: Instant) {
    data.put("busyUntil",until.toEpochMilli())
}
