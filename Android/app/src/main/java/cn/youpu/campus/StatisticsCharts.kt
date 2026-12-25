package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*

internal data class StatPoint(val label: String, val value: Double, val detail: String,
                              val notes: List<String> = emptyList(), val secondary: Double = 0.0)

@Composable
internal fun StatCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(22.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
internal fun StatHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun StatsTabs(items: List<String>, value: String, onChange: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        for (name in items) FilterChip(value == name, { onChange(name) }, { Text(name) })
    }
}

// 多年自定义范围分段浏览，避免生成超过设备尺寸上限的横向画布。
@Composable
private fun HistoryPages(points: List<StatPoint>, content: @Composable (List<StatPoint>,Int)->Unit) {
    val step=364
    var first by remember(points) { mutableIntStateOf(points.lastIndex/step*step) }
    val last=minOf(first+step,points.size)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        TextButton({ first-=step },enabled=first>0) { Text("更早") }
        Text("${points[first].label} – ${points[last-1].label}",Modifier.weight(1f),
            style=MaterialTheme.typography.bodySmall)
        TextButton({ first+=step },enabled=last<points.size) { Text("更晚") }
    }
    content(points.subList(first,last),first)
}

@Composable
private fun PointDetail(points: List<StatPoint>, selected: Int, move: (Int) -> Unit) {
    val point = points[selected]
    val color = MaterialTheme.colorScheme
    var expanded by remember(point) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(color.primaryContainer.copy(alpha=.42f), RoundedCornerShape(16.dp)),
        verticalAlignment = Alignment.CenterVertically) {
        TextButton({ move(selected-1) },enabled = selected > 0,modifier=Modifier.width(48.dp)) { Text("‹", fontSize=22.sp) }
        Column(Modifier.weight(1f).padding(vertical=8.dp)) {
            StatHint(point.label)
            Text(point.detail, fontWeight=FontWeight.Bold)
        }
        TextButton({ move(selected+1) },enabled=selected<points.lastIndex, modifier=Modifier.width(48.dp)) { Text("›", fontSize=22.sp) }
    }
    if (point.notes.isNotEmpty()) {
        for (note in point.notes.take(if (expanded) point.notes.size else 3)) StatHint(note)
        if (point.notes.size > 3) TextButton({ expanded = !expanded }) {
            Text(if (expanded) "收起" else "查看全部 ${point.notes.size} 条")
        }
    }
}

// 点选和左右切换共用同一份可读明细。超过一屏的序列保留最小触控宽度。
@Composable
internal fun StatChart(title: String, points: List<StatPoint>, line: Boolean = false, reverse: Boolean = false,
                       legend: String = "", detail: @Composable ((Int) -> Unit)? = null) {
    if (points.size>366) {
        HistoryPages(points) { page, start -> StatChart(title,page,line,reverse,legend) { detail?.invoke(start+it) } }
        return
    }
    StatCard(title) {
        if (points.isEmpty()) { StatHint("所选范围内暂无记录"); return@StatCard }
        if (legend.isNotEmpty()) StatHint(legend)
        val c = MaterialTheme.colorScheme
        var selected by remember(points) { mutableIntStateOf(points.indexOfLast { it.value+it.secondary > 0 }.coerceAtLeast(0)) }
        val ceiling = points.maxOf { it.value+it.secondary }.coerceAtLeast(1.0)
        val floor = if (line) points.minOf { it.value } else 0.0
        val scroll = rememberScrollState()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val step = maxOf(30.dp, maxWidth/points.size)
            val density = androidx.compose.ui.platform.LocalDensity.current
            LaunchedEffect(selected,step) {
                scroll.animateScrollTo(with(density) { (step * selected + step / 2 - maxWidth/2).roundToPx() }.coerceAtLeast(0))
            }
            Column(Modifier.horizontalScroll(scroll)) {
                Canvas(Modifier.width(step*points.size).height(138.dp).semantics {
                    contentDescription = "$title，点击查看各项数值"
                }.pointerInput(points) {
                    detectTapGestures { selected = (it.x / size.width * points.size).toInt().coerceIn(points.indices) }
                }) {
                    val unit = size.width / points.size
                    val base = size.height - 10.dp.toPx()
                    val height = size.height - 20.dp.toPx()
                    val width = min(unit*.58f,28.dp.toPx())
                    for (i in 0..3) {
                        val y = base-height*i/3
                        drawLine(c.outlineVariant.copy(alpha=.55f),Offset(0f,y),Offset(size.width,y),1.dp.toPx())
                    }
                    fun spot(i:Int): Offset {
                        val ratio = if (ceiling == floor) .5f else ((points[i].value-floor)/(ceiling-floor)).toFloat()
                        return Offset((i+.5f)*unit,base-height*(if (reverse) 1-ratio else ratio))
                    }
                    if (line) {
                        val path = Path().apply {
                            moveTo(spot(0).x,spot(0).y)
                            for (i in 1..points.lastIndex) lineTo(spot(i).x,spot(i).y)
                        }
                        drawPath(path,c.primary,style=Stroke(3.dp.toPx(),join=StrokeJoin.Round))
                        path.lineTo(spot(points.lastIndex).x,base)
                        path.lineTo(spot(0).x,base)
                        path.close()
                        drawPath(path,Brush.verticalGradient(listOf(c.primary.copy(alpha=.18f),Color.Transparent)))
                    }
                    points.forEachIndexed { i, point ->
                        val p = spot(i)
                        if (line) {
                            drawCircle(c.primary,if (selected==i) 7.dp.toPx() else 4.dp.toPx(),p)
                            drawCircle(c.surface,2.dp.toPx(),p)
                        } else {
                            val top = p.y-height*(point.secondary/ceiling).toFloat()
                            val corner = CornerRadius(width*.24f)
                            if (point.secondary > 0) drawRoundRect(c.tertiary.copy(alpha=.45f),Offset(p.x-width/2,top),
                                Size(width,base-top),corner)
                            drawRoundRect(c.primary.copy(alpha=if (selected == i) 1f else .64f),
                                Offset(p.x-width/2,p.y), Size(width,base-p.y),corner)
                        }
                    }
                }
                Row {
                    points.forEachIndexed { i,p ->
                        val text = if (p.label.length == 10 && p.label[4] == '-') p.label.takeLast(2)
                            else p.label.substringAfterLast(" ").takeLast(5)
                        Box(Modifier.width(step).clickable { selected = i },contentAlignment = Alignment.Center) {
                            Text(text, fontSize=10.sp, maxLines=1,color=if (selected==i) c.primary else c.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        PointDetail(points,selected) { selected = it }
        detail?.invoke(selected)
    }
}

@Composable
internal fun StatRing(label: String, detail: String, fraction: Float, middle: String = "${(fraction*100).roundToInt()}%") {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(82.dp),contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                val style = Stroke(8.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(c.surfaceVariant,style=style)
                drawArc(Brush.sweepGradient(listOf(c.primary,c.tertiary,c.primary)),-90f,
                    360f*fraction.coerceIn(0f,1f),false,style=style)
            }
            Text(middle,fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.weight(1f)) { Text(label,fontWeight=FontWeight.SemiBold); StatHint(detail) }
    }
}

@Composable
internal fun StatRanking(title: String, values: List<Pair<String,Long>>, label: (Long)->String) {
    StatCard(title) {
        val peak = values.maxOfOrNull { it.second }?.coerceAtLeast(1L)
        if (peak == null) { StatHint("所选范围内暂无记录"); return@StatCard }
        var expanded by remember(values) { mutableStateOf(false) }
        val c = MaterialTheme.colorScheme
        for ((name, value) in values.take(if (expanded) values.size else 6)) {
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(name,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                Text(label(value),color=c.primary,fontWeight=FontWeight.SemiBold)
            }
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                drawRoundRect(c.surfaceVariant,cornerRadius=CornerRadius(5.dp.toPx()))
                drawRoundRect(c.primary,size=Size(size.width * value.toFloat()/peak,size.height),
                    cornerRadius=CornerRadius(5.dp.toPx()))
            }
        }
        if (values.size>6) TextButton({ expanded = !expanded }) { Text(if (expanded) "收起" else "查看全部") }
    }
}

@Composable
internal fun StatHeatmap(title: String, points: List<StatPoint>, rows: Int, shift: Int = 0, legend: String) {
    if (points.size>366) {
        HistoryPages(points) { page, _ -> StatHeatmap(title,page,rows,shift,legend) }
        return
    }
    StatCard(title) {
        if (points.isEmpty()) { StatHint("暂无记录"); return@StatCard }
        val blocks = (points.size+shift+rows-1)/rows
        val compact = blocks <= 6
        val columns = if (compact) rows else blocks
        val lines = if (compact) blocks else rows
        val max = points.maxOf { it.value }.coerceAtLeast(1.0)
        val c = MaterialTheme.colorScheme
        var index by remember(points) { mutableIntStateOf(points.indexOfLast { it.value>0 }.coerceAtLeast(0)) }
        val scroll = rememberScrollState()
        StatHint(if (compact) legend.replace("每列一周","每行一周") else legend)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val unit = (maxWidth / columns).coerceIn(16.dp,44.dp)
            val density = androidx.compose.ui.platform.LocalDensity.current
            LaunchedEffect(index,unit) {
                scroll.animateScrollTo(with(density) { (unit*((index+shift)/rows) - maxWidth/2).roundToPx() }.coerceAtLeast(0))
            }
            Box(Modifier.horizontalScroll(scroll)) {
                Canvas(Modifier.width(unit*columns).height(unit*lines).semantics { contentDescription = title }
                    .pointerInput(points,shift,compact) {
                        detectTapGestures {
                            val column = (it.x/size.width*columns).toInt()
                            val line = (it.y/size.height*lines).toInt()
                            val i = (if (compact) line*rows+column else column*rows+line)-shift
                            if (i in points.indices) index = i
                        }
                    }) {
                    val w = size.width/columns
                    val h = size.height/lines
                    for (i in points.indices) {
                        val x=(if(compact) (i+shift)%rows else (i+shift)/rows)*w
                        val y=(if(compact) (i+shift)/rows else (i+shift)%rows)*h
                        val factor = points[i].value/max
                        val color = if(factor>0) c.primary.copy(alpha=.26f+.74f*sqrt(factor).toFloat()) else c.surfaceVariant
                        drawRoundRect(color,Offset(x+1.dp.toPx(),y+1.dp.toPx()),Size(w-2.dp.toPx(),h-2.dp.toPx()),CornerRadius(3.dp.toPx()))
                        if(i==index) drawRoundRect(c.onSurface,Offset(x,y),Size(w,h),CornerRadius(3.dp.toPx()),style=Stroke(2.dp.toPx()))
                    }
                }
            }
        }
        PointDetail(points,index) { index = it }
    }
}
