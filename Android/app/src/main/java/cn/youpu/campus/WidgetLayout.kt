package cn.youpu.campus

import android.app.PendingIntent
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

// 只绘制小尺寸静态底图，正文和时间交给宿主，倒计时不需要每秒唤醒应用。
internal fun widgetGlass(colors: ColorScheme,width: Int,height: Int,coast: Boolean = false, focus: FocusTimer? = null): Bitmap {
    val w = width.coerceIn(105,380).toFloat()
    val h = height.coerceIn(45,295).toFloat()
    val result = Bitmap.createBitmap(w.toInt(),h.toInt(),Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val shape = RectF(1f,1f,w-1,h-1)
    val radius = minOf(23f,h/2)
    paint.shader = LinearGradient(0f,0f,w,h,
        intArrayOf(colors.surface.copy(alpha=.98f).toArgb(),colors.background.copy(alpha=.97f).toArgb(),
            lerp(colors.primaryContainer,colors.primary,.14f).copy(alpha=.95f).toArgb()),null,Shader.TileMode.CLAMP)
    canvas.drawRoundRect(shape,radius,radius,paint)
    paint.shader = RadialGradient(w*.86f,0f,w*.50f,colors.primary.copy(alpha=.10f).toArgb(),Color.TRANSPARENT,Shader.TileMode.CLAMP)
    canvas.drawRoundRect(shape,radius,radius,paint)
    paint.shader = null
    if (coast) {
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(shape,radius,radius,Path.Direction.CW) })
        for (i in 0..2) {
            paint.color = colors.primary.copy(alpha=.08f).toArgb()
            val y = (.8f + i*.10f)*h
            canvas.drawPath(Path().apply {
                moveTo(0f,y)
                cubicTo(w*.55f,y+h*.36f,w*.70f,y-h*.55f,w,y-h*.38f)
                lineTo(w,h); lineTo(0f,h); close()
            },paint)
        }
        canvas.restore()
    }
    if (focus != null && h >= 90f) {
        val count = focus.prefs.every
        val step = (w - 32f) / count
        for (i in 1..count) {
            val alpha = when {
                i < focus.round || i == focus.round && focus.phase != Phase.FOCUS -> .95f
                i == focus.round && focus.status != Status.IDLE -> .56f
                else -> .16f
            }
            paint.color = colors.primary.copy(alpha=alpha).toArgb()
            val x = 17f + step * (i - 1)
            canvas.drawRoundRect(x,h-8,x+step-2,h-5,1.5f,1.5f,paint)
        }
    }
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.2f
    paint.color = 0x77ffffff
    canvas.drawRoundRect(shape,radius,radius,paint)
    return result
}

internal fun Context.widgetLayout(kind: WidgetKind, model: WidgetSnapshot?, width: Int, height: Int): RemoteViews {
    val owner = model?.owner ?: GUEST
    val colors = campusColors(owner)
    val scale = resources.configuration.fontScale.coerceAtLeast(1f)
    val lines = ((height / scale - 41) / 23).toInt().coerceIn(1,8)
    val wide = width / scale >= 208
    val rv = RemoteViews(packageName,R.layout.campus_widget)
    rv.setImageViewBitmap(R.id.card_glass,widgetGlass(colors,width,height))
    rv.setTextViewText(R.id.card_title,kind.title)
    rv.setTextColor(R.id.card_title,colors.primary.toArgb())
    rv.setOnClickPendingIntent(R.id.card_root,openWidget(owner,kind.destination))
    // 启动器可能在旧 View 上重放更新，退出后不能留下旧倒计时或按钮。
    rv.setViewVisibility(R.id.card_action,View.GONE)
    rv.setViewVisibility(R.id.card_timer,View.GONE)
    rv.setChronometer(R.id.card_timer,0L,null,false)
    rv.removeAllViews(R.id.card_lines)
    fun row(text: String, mark: String = "", tail: String = "", muted: Boolean = false,
            accent: Boolean = false, size: Int = 14, tap: PendingIntent? = null) {
        val view = RemoteViews(packageName,R.layout.campus_widget_row)
        val ink = when {
            muted -> colors.onSurfaceVariant.copy(alpha=.75f)
            accent -> colors.primary
            else -> colors.onSurface
        }
        view.setTextViewText(R.id.card_line,text)
        view.setTextViewTextSize(R.id.card_line,TypedValue.COMPLEX_UNIT_SP,size.toFloat())
        view.setTextColor(R.id.card_line,ink.toArgb())
        if (mark.isNotBlank()) {
            view.setViewVisibility(R.id.card_mark,View.VISIBLE)
            view.setTextViewText(R.id.card_mark,mark)
            view.setTextColor(R.id.card_mark,if(muted) ink.toArgb() else colors.primary.toArgb())
        }
        if (tail.isNotBlank() && wide) {
            view.setViewVisibility(R.id.card_detail,View.VISIBLE)
            view.setTextViewText(R.id.card_detail,tail)
            view.setTextColor(R.id.card_detail,colors.onSurfaceVariant.toArgb())
        }
        if (tap != null) {
            view.setOnClickPendingIntent(R.id.card_row,tap)
            view.setContentDescription(R.id.card_row,"$mark $text $tail")
        }
        rv.addView(R.id.card_lines,view)
    }
    fun action(label: String, tap: PendingIntent) {
        rv.setViewVisibility(R.id.card_action,View.VISIBLE)
        rv.setTextViewText(R.id.card_action,label)
        rv.setTextColor(R.id.card_action,colors.primary.toArgb())
        rv.setOnClickPendingIntent(R.id.card_action,tap)
    }
    if (model == null) {
        row("打开问小懂查看",accent=true)
        return rv
    }
    with(model) {
        val lesson = next
        val time = examTime
        val slot = lesson?.let { if (it.day == day) "" else "${it.day.monthValue}/${it.day.dayOfMonth} " }.orEmpty()
        val primary = if (wide) 21 else 17
        when (kind) {
            WidgetKind.NEXT -> when {
                lessons == null -> row("课表待更新")
                lesson == null -> row("今日无后续课程")
                else -> {
                    val start = lesson.start
                    val active = start != null && start <= now
                    if (active) rv.setTextViewText(R.id.card_title,"正在上课")
                    row(name(lesson),size=primary)
                    if (lines >= 2) row(slot + lesson.time,accent=true,size=13)
                    if (lines >= 3 && places && lesson.room.isNotBlank()) row(lesson.room,size=12)
                    if (start != null && !active && lesson.day == day && lines >= 3) {
                        val remaining = lesson.countdownMillis(System.currentTimeMillis())
                        if (remaining > 0) {
                            rv.setViewVisibility(R.id.card_timer,View.VISIBLE)
                            rv.setTextColor(R.id.card_timer,colors.primary.toArgb())
                            rv.setChronometerCountDown(R.id.card_timer,true)
                            rv.setChronometer(R.id.card_timer,SystemClock.elapsedRealtime()+remaining,"距上课 %s",true)
                        }
                    }
                }
            }
            WidgetKind.CLASSES -> {
                val classes = today
                if (classes == null) row("课表待更新")
                else if (classes.isEmpty()) row("今天没有课程")
                else {
                    rv.setTextViewText(R.id.card_title,"今日课表 · ${classes.size} 节")
                    val first = classes.indexOfFirst { !it.ended }.let { if (it < 0) classes.size else it }
                    val start = minOf(first,(classes.size - lines).coerceAtLeast(0))
                    for (item in classes.drop(start).take(lines)) {
                        val current = !item.ended && item.start != null && item.start <= now
                        val mark = item.start?.toLocalTime()?.toString() ?: item.time
                        row((if (current) "进行中 · " else if (item.ended) "已结束 · " else "") + name(item),
                            mark,if (places) item.room else "",muted=item.ended,accent=current)
                    }
                }
            }
            WidgetKind.TASKS -> {
                rv.setTextViewText(R.id.card_title,"待办 · 已完成 $completed/${tasks.size+completed}")
                action("＋ 新增",openWidget(owner,"新增待办"))
                val canUndo = undo != null
                if (undo != null) row(taskName(undo),"✓","撤销",accent=true,
                    tap=if (titles) widgetToggle(owner,undo,true) else null)
                if (tasks.isEmpty() && (!canUndo || lines > 1)) row("暂时没有可做事项")
                for (item in tasks.take(if (canUndo) lines-1 else lines)) {
                    row(taskName(item),"◯",taskTime(item),tap=if (titles) widgetToggle(owner,item,false) else null)
                }
            }
            WidgetKind.EXAM -> {
                val nearest = exam
                if (time == null || nearest == null) row(if (exams == null) "考试待更新" else "暂无确认的考试")
                else {
                    val days = ChronoUnit.DAYS.between(day,time.toLocalDate())
                    row(when { time <= now -> "考试中"; days == 0L -> "今天"; else -> "还有 $days 天" },
                        accent=true,size=primary+2)
                    if (lines >= 2) row(if (courseNames) nearest.title else "考试",size=15)
                    if (lines >= 3) row(time.format(DateTimeFormatter.ofPattern("M/d HH:mm")) + room(nearest.room),size=12)
                }
            }
            WidgetKind.TODAY -> {
                rv.setTextViewText(R.id.card_title,dayLabel + (week?.let { "    第 $it 周" } ?: ""))
                row("${today?.size ?: "—"} 节课    ${tasks.size} 项待办    ${exams?.size ?: "—"} 场考试",size=if (wide) 16 else 13)
                if (lines >= 2) {
                    val nextClass = lesson?.start
                    when {
                        time != null && (nextClass == null || time <= nextClass) ->
                            row(time.format(DateTimeFormatter.ofPattern("M/d HH:mm")) + if (courseNames) "  " + exam?.title.orEmpty() else "  考试",
                                "考试",accent=true,tap=openWidget(owner,"考试安排"))
                        lesson != null -> row(slot + (nextClass?.toLocalTime() ?: lesson.time) + "  " + name(lesson),
                            "课程",accent=true,tap=openWidget(owner,"课程表"))
                        else -> row(if (lessons == null) "课表待更新" else "今日无后续课程")
                    }
                }
                if (lines >= 3) {
                    if (tasks.isEmpty()) row("今天已完成 $completed 项")
                    for (item in tasks.take(lines-2)) row(taskName(item),"待办",taskTime(item),tap=openWidget(owner,"待办清单"))
                }
            }
        }
    }
    return rv
}
