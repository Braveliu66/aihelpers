package cn.youpu.campus

import java.time.*
import java.util.UUID

internal enum class Mode(val title: String) { SINGLE("单轮"), MANUAL("手动"), GROUP("整组循环") }
internal enum class Phase(val title: String) { FOCUS("专注"), SHORT("短休息"), LONG("长休息") }
internal enum class Status { IDLE, RUN, PAUSE, WAIT }
internal enum class Action { START, PAUSE, RESUME, STOP, SKIP, RESTART, CHECK }
internal enum class Alert(val title: String) { SOUND("声音"), VIBRATE("振动"), SILENT("静默") }

internal data class FocusPrefs(
    val focus: Int = 25, val short: Int = 5, val long: Int = 15, val every: Int = 4,
    val goal: Int = 8, val mode: Mode = Mode.SINGLE, val awake: Boolean = false,
    val alert: Alert = Alert.SOUND
) {
    fun duration(phase: Phase) = when (phase) {
        Phase.FOCUS -> focus
        Phase.SHORT -> short
        Phase.LONG -> long
    } * 60000L
}

internal data class Moment(val wall: Long, val elapsed: Long, val boot: Int)
internal data class Span(val start: Long, val ms: Long)
internal data class FocusRecord(val end: Long, val complete: Boolean, val spans: List<Span>, val id: Long = 0) {
    val ms get() = spans.sumOf { it.ms }
}
internal data class DayTotal(var ms: Long = 0, var count: Int = 0)

internal fun totals(records: List<FocusRecord>, zone: ZoneId): Map<LocalDate, DayTotal> {
    val result = mutableMapOf<LocalDate, DayTotal>()
    fun date(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    for (record in records) {
        if (record.complete) result.getOrPut(date(record.end)) { DayTotal() }.count++
        for (span in record.spans) {
            var cursor = span.start
            while (cursor < span.start + span.ms) {
                val day = date(cursor)
                val midnight = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val next = minOf(midnight, span.start + span.ms)
                result.getOrPut(day) { DayTotal() }.ms += next - cursor
                cursor = next
            }
        }
    }
    return result
}

internal data class FocusTimer(
    var prefs: FocusPrefs = FocusPrefs(),
    var phase: Phase = Phase.FOCUS,
    var status: Status = Status.IDLE,
    var rounds: Int = 0,
    var anchor: Moment = Moment(0, 0, 0),
    var duration: Long = 0,
    var remaining: Long = 0,
    var spans: List<Span> = emptyList(),
    var revision: String = UUID.randomUUID().toString()
) {
    val running get() = status == Status.RUN
    val primary get() = when (status) {
        Status.RUN -> Action.PAUSE
        Status.PAUSE -> Action.RESUME
        else -> Action.START
    }
    val label get() = when (primary) {
        Action.PAUSE -> "暂停"
        Action.RESUME -> "继续"
        else -> "开始" + phase.title
    }
    val round get() = if (phase == Phase.LONG) prefs.every
        else (rounds + if (phase == Phase.FOCUS) 1 else 0).coerceIn(1, prefs.every)

    private fun passed(now: Moment) = if (anchor.boot == now.boot)
        now.elapsed - anchor.elapsed else (now.wall - anchor.wall).coerceAtLeast(0)

    fun left(now: Moment) = when (status) {
        Status.RUN -> (remaining - passed(now)).coerceAtLeast(0)
        Status.PAUSE -> remaining
        else -> prefs.duration(phase)
    }

    private fun begin(next: Phase, now: Moment, state: Status = Status.RUN) {
        phase = next
        status = state
        anchor = now
        duration = prefs.duration(next)
        remaining = duration
        spans = emptyList()
        revision = UUID.randomUUID().toString()
    }

    private fun capture(ms: Long) {
        if (phase == Phase.FOCUS && ms > 0) spans = spans + Span(anchor.wall, ms)
    }

    private fun afterBreak(now: Moment) {
        val next = when {
            prefs.mode == Mode.MANUAL -> Status.WAIT
            prefs.mode == Mode.GROUP && phase != Phase.LONG -> Status.RUN
            else -> Status.IDLE
        }
        begin(Phase.FOCUS, now, next)
    }

    // Delayed alarms advance from the original deadline, never from delivery time.
    fun act(action: Action, now: Moment): List<FocusRecord> {
        val records = mutableListOf<FocusRecord>()
        val previous = revision
        while (running && passed(now) >= remaining) {
            val late = passed(now) - remaining
            val end = now.copy(wall = now.wall - late, elapsed = now.elapsed - late)
            if (phase == Phase.FOCUS) {
                capture(remaining)
                records += FocusRecord(end.wall, true, spans)
                rounds++
                val long = rounds >= prefs.every
                if (long) rounds = 0
                begin(if (long) Phase.LONG else Phase.SHORT, end,
                    if (prefs.mode == Mode.MANUAL) Status.WAIT else Status.RUN)
            } else afterBreak(end)
        }
        // A tap meant for an expired stage must not affect its successor.
        if (revision != previous && action != Action.STOP) return records
        if (running && (anchor.boot != now.boot || kotlin.math.abs(now.wall - anchor.wall - passed(now)) > 2000)) {
            val used = passed(now)
            capture(used)
            remaining -= used
            anchor = now
        }
        when (action) {
            Action.START -> if (status == Status.IDLE || status == Status.WAIT) begin(phase, now)
            Action.PAUSE -> if (running) {
                capture(passed(now))
                remaining = left(now)
                status = Status.PAUSE
                revision = UUID.randomUUID().toString()
            }
            Action.RESUME -> if (status == Status.PAUSE) {
                anchor = now
                status = Status.RUN
                revision = UUID.randomUUID().toString()
            }
            Action.STOP, Action.RESTART -> {
                if (running) capture(passed(now))
                if (spans.isNotEmpty()) records += FocusRecord(now.wall, false, spans)
                begin(Phase.FOCUS, now, if (action == Action.STOP) Status.IDLE else Status.RUN)
            }
            Action.SKIP -> if (phase != Phase.FOCUS) afterBreak(now)
            Action.CHECK -> Unit
        }
        return records
    }
}
