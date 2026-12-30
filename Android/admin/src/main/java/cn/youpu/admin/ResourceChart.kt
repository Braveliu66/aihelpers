package cn.youpu.admin

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable
internal fun ResourceChart(page: ResourceOverview, metric: Metric, options: List<Metric>, select: (Metric)->Unit) {
    val chart=remember(page,metric) { page.chart(metric) }
    val range=page.range
    var open by remember { mutableStateOf(false) }
    var chosen by remember(chart) { mutableStateOf<Pair<Long,Double>?>(null) }
    val point=chosen
    val caption = when (range) {
        MonitorRange.LIVE -> "${chart.interval} 秒采样"
        MonitorRange.DAY -> "5 分钟均值"
        MonitorRange.WEEK -> "每小时均值"
    }
    Surface(Modifier.fillMaxWidth(),color=Ink,shape=RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(start=16.dp,end=16.dp,top=6.dp,bottom=16.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextButton({ open=true },contentPadding=PaddingValues(0.dp)) {
                        Text("${metric.title}  ▾",color=Color.White,fontWeight=FontWeight.Bold,
                            style=MaterialTheme.typography.titleMedium)
                    }
                    DropdownMenu(open,{ open=false }) {
                        options.forEach { option ->
                            DropdownMenuItem(text={ Text(option.title,color=if (option==metric) Green else Ink) },
                                onClick={ select(option); open=false })
                        }
                    }
                }
                Text(caption,color=Mint,style=MaterialTheme.typography.bodySmall)
            }
            val peak=chart.peak
            if (peak==null) {
                Text("这段时间还没有采样数据",Modifier.padding(vertical=20.dp),color=Mint)
                return@Column
            }
            val top=if (peak>0) peak else 1.0
            val line=Color(0xFF83E9B8)
            val grid=Mint.copy(alpha=0.22f)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("峰值  ${metric.format(peak)}",color=line,fontWeight=FontWeight.SemiBold,
                    style=MaterialTheme.typography.bodyMedium)
                Text(if (point==null) "轻点曲线查看" else metric.format(point.second),
                    color=Mint,style=MaterialTheme.typography.bodySmall)
            }
            Canvas(Modifier.fillMaxWidth().padding(vertical=12.dp).height(112.dp)
                .pointerInput(chart) {
                    detectTapGestures { tap ->
                        val target=tap.x/size.width
                        chosen=chart.segments.flatten().minByOrNull { abs(chart.x(it.first)-target) }
                            ?.takeIf { abs(chart.x(it.first)-target)<0.05f && it!=chosen }
                    }
                }) {
                fun position(pair: Pair<Long,Double>) =
                    Offset(size.width*chart.x(pair.first),size.height*(1f-(pair.second/top).toFloat()))
                repeat(3) {
                    val y=size.height*it/2f
                    drawLine(grid,Offset(0f,y),Offset(size.width,y),1.dp.toPx())
                }
                val fade=Brush.verticalGradient(listOf(line.copy(alpha=0.35f),line.copy(alpha=0.01f)))
                for (segment in chart.segments) {
                    val first=position(segment.first())
                    if (segment.size==1) {
                        drawCircle(line,2.5.dp.toPx(),first)
                        continue
                    }
                    val path=Path().apply {
                        moveTo(first.x,first.y)
                        for (i in 1..segment.lastIndex) position(segment[i]).let { lineTo(it.x,it.y) }
                    }
                    drawPath(path,line,style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
                    path.lineTo(position(segment.last()).x,size.height)
                    path.lineTo(first.x,size.height)
                    path.close()
                    drawPath(path,fade)
                }
                if (point!=null) {
                    val p=position(point)
                    drawLine(Mint,Offset(p.x,0f),Offset(p.x,size.height),1.dp.toPx())
                    drawCircle(Color.White,4.dp.toPx(),p)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text(range.labelAt(chart.start),color=Mint,style=MaterialTheme.typography.labelSmall)
                Text(range.labelAt(chart.end),color=Mint,style=MaterialTheme.typography.labelSmall)
            }
            if (point!=null) Text("选中  ${range.labelAt(point.first)}  ·  ${metric.format(point.second)}",
                Modifier.padding(top=8.dp),color=line,style=MaterialTheme.typography.bodySmall)
        }
    }
}
