package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val gradeTabs = linkedMapOf("rank" to "专业排名","average" to "学分绩")

@Composable
internal fun GradeFigure(chart: GradeChart) {
    val colors = MaterialTheme.colorScheme
    var rank by remember(chart) { mutableStateOf(chart.ranks) }
    var selected by remember(chart) { mutableIntStateOf(chart.points.lastIndex) }
    val point = chart.points[selected]
    val accent = colors.primary
    val values = remember(chart,rank) {
        chart.points.map { if (rank) it.rank?.toString() else it.average }
    }
    val levels = remember(values,rank) {
        val numbers = values.map { it?.toDouble() }
        val low = numbers.filterNotNull().min()
        val high = numbers.filterNotNull().max()
        numbers.map { number -> number?.let {
            val ratio = if (high == low) .5f else ((it-low)/(high-low)).toFloat()
            if (rank) ratio else 1f-ratio
        } }
    }
    DisableSelection {
        Surface(Modifier.fillMaxWidth(),shape = RoundedCornerShape(20.dp),
            color = colors.surface,border = BorderStroke(1.dp,colors.outlineVariant.copy(alpha = .7f))) {
            Column(Modifier.padding(vertical = 14.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(chart.title,style = MaterialTheme.typography.titleMedium)
                    if (chart.ranks && chart.averages) {
                        LibraryTabs(gradeTabs,if (rank) "rank" else "average") { rank = it == "rank" }
                    } else Text(if (rank) "专业排名" else "学分绩",color = accent,fontSize = 14.sp)
                    val value = if (rank) point.rank?.let { "第 $it 名" } ?: "暂无" else point.average ?: "暂无"
                    Text(value,fontWeight = FontWeight.Bold,fontSize = 24.sp,lineHeight = 30.sp)
                    Text(point.label + if (rank && point.total != null) " · 共 ${point.total} 人" else "",
                        style = MaterialTheme.typography.bodySmall,color = colors.onSurfaceVariant)
                }
                val scroll = rememberScrollState()
                LaunchedEffect(chart) { scroll.scrollTo(Int.MAX_VALUE) }
                val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                val labelHeight = 24.dp * fontScale
                val plot = 78.dp
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    val column = maxOf(72.dp * fontScale,maxWidth / values.size)
                    Box(Modifier.horizontalScroll(scroll)) {
                        Canvas(Modifier.width(column * values.size).padding(top = labelHeight).height(plot)) {
                            val width = column.toPx()
                            for (i in 0..2) {
                                val y = size.height*i/2
                                drawLine(colors.outlineVariant.copy(alpha = .42f),Offset(14.dp.toPx(),y),Offset(size.width-14.dp.toPx(),y))
                            }
                            val fill = Brush.verticalGradient(listOf(accent.copy(alpha = .18f),accent.copy(alpha = .015f)))
                            var last: Offset? = null
                            levels.forEachIndexed { i,level ->
                                val p = level?.let { Offset((i + .5f)*width,it*size.height) }
                                val start = last
                                if (start != null && p != null) {
                                    drawPath(Path().apply {
                                        moveTo(start.x,start.y); lineTo(p.x,p.y)
                                        lineTo(p.x,size.height); lineTo(start.x,size.height); close()
                                    },fill)
                                    drawLine(accent,start,p,2.5.dp.toPx(),StrokeCap.Round)
                                }
                                last = p
                            }
                            levels.forEachIndexed { i,level ->
                                if (level != null) {
                                    val p = Offset((i + .5f)*width,level*size.height)
                                    if (selected == i) drawCircle(accent.copy(alpha = .17f),10.dp.toPx(),p)
                                    drawCircle(accent,5.dp.toPx(),p)
                                    if (selected != i) drawCircle(colors.surface,2.7.dp.toPx(),p)
                                }
                            }
                        }
                        Row(Modifier.selectableGroup()) {
                            chart.points.forEachIndexed { i,entry ->
                                val tick = when {
                                    entry.label.length == 19 && entry.label[4] == '-' -> entry.label.substring(5,10)
                                    entry.label.length >= 5 && entry.label[4] in "春夏秋冬" -> entry.label.substring(2,5)
                                    else -> entry.label.take(4)
                                }
                                Column(Modifier.width(column).mintPress()
                                    .selectable(selected == i,role = Role.RadioButton) { selected = i }
                                    .semantics { contentDescription = entry.label + " · " + (values[i] ?: "暂无") },
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(Modifier.height(labelHeight + plot + 10.dp)) {
                                        Text(values[i] ?: "—",Modifier.offset(y = plot * (levels[i] ?: .5f)),
                                            fontWeight = FontWeight.SemiBold,fontSize = 12.sp,lineHeight = 16.sp,
                                            color = if (selected == i) accent else colors.onSurface)
                                    }
                                    Text(tick,fontSize = 12.sp,color = if (selected == i) accent else colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
