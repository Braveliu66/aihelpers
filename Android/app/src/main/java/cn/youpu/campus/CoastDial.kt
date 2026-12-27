package cn.youpu.campus

import android.animation.ValueAnimator
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlin.math.*

@Composable
internal fun CoastDial(t: FocusTimer, now: Moment, visible: Boolean, achievement: Long, modifier: Modifier) {
    val dark = isSystemInDarkTheme()
    val rest = t.phase != Phase.FOCUS
    val moving = visible && t.running && ValueAnimator.areAnimatorsEnabled()
    val left = t.left(now)
    val fraction = if (t.status == Status.IDLE || t.status == Status.WAIT) 0f else 1f - left.toFloat() / t.duration
    val progress = animateFloatAsState(fraction, if (moving) tween(900, easing = LinearEasing) else snap())
    val wake = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        while (moving) {
            delay(50)
            wake.floatValue += .05f
        }
    }
    val sky by animateColorAsState(when {
        dark && rest -> Color(0xFF143F52)
        dark -> Color(0xFF103D40)
        rest -> Color(0xFFA9DAE5)
        else -> Color(0xFFB8E8EB)
    }, tween(800))
    val horizon by animateColorAsState(when {
        dark && rest -> Color(0xFF37616D)
        dark -> Color(0xFF715152)
        rest -> Color(0xFFE2F8F4)
        else -> Color(0xFFFFEBC8)
    }, tween(800))
    val ink = MaterialTheme.colorScheme.onSurface
    val top = MaterialTheme.colorScheme.background
    val rise = animateFloatAsState(if (t.status == Status.IDLE) 0f else 1f, tween(750))
    val flash = remember { Animatable(0f) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(achievement) {
        if (achievement != 0L && visible) {
            message = "专注完成  ·  +1 个番茄"
            flash.snapTo(1f)
            flash.animateTo(0f, tween(2600))
            message = ""
        }
    }
    BoxWithConstraints(modifier.padding(horizontal = 18.dp, vertical = 4.dp).clip(RoundedCornerShape(28.dp))) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val sea = .705f * h
            val time = wake.floatValue
            val sunColor = Color(0xFFFFB25D)
            drawRect(Brush.verticalGradient(0f to sky, .69f to horizon, 1f to top))
            if (dark) {
                for (i in 1..22) {
                    val star = Offset(w * ((i * 37) % 100) / 100f, h * (.02f + (i * 17 % 19) * .008f))
                    drawCircle(Color.White.copy(alpha = .45f + .2f * sin(time + i)),
                        (if (i % 7 == 0) 1.2.dp else .65.dp).toPx(), star)
                }
            }
            val rx = w * .423f
            val ry = h * .565f
            val center = Offset(w / 2, sea)
            fun point(a: Float, r: Float = 1f) = Offset(center.x - rx * cos(a) * r, sea - ry * sin(a) * r)
            val pi = PI.toFloat()
            val p = if (flash.value > .62f) 1f else progress.value
            val arcSize = Size(rx * 2, ry * 2)
            val corner = Offset(center.x - rx, center.y - ry)
            drawArc(ink.copy(alpha = .25f), 180f, 180f, false, corner, arcSize, style = Stroke(1.dp.toPx()))
            drawArc(sunColor, 180f, 180f * p, false, corner, arcSize, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
            for (i in 0..60) {
                val a = pi * i / 60
                drawLine(ink.copy(alpha = if (i % 5 == 0) .45f else .2f), point(a, 1.025f),
                    point(a, if (i % 5 == 0) 1.07f else 1.045f), 1.dp.toPx())
            }
            val sun = point(pi * (.055f + .89f * p)) + Offset(0f, h * .018f * (1f - rise.value))
            val r = min(w, h) * .043f
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFFCB70), Color.Transparent), sun, r * 3.3f), r * 3.3f, sun)
            drawCircle(Color(0xFFFFF3D0), r * 1.15f, sun)
            drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFD580), Color(0xFFFF944C)), sun.y-r, sun.y+r), r, sun)
            fun land(color: Long, edge: Float, vararg xy: Float) {
                drawPath(Path().apply {
                    moveTo(0f, edge * h)
                    for (i in xy.indices step 6)
                        cubicTo(xy[i]*w, xy[i+1]*h, xy[i+2]*w, xy[i+3]*h, xy[i+4]*w, xy[i+5]*h)
                    lineTo(w,h); lineTo(0f,h); close()
                }, Color(color))
            }
            land(if (dark) 0xFF386265 else 0xFF9FC6CA, .66f,
                .2f,.59f,.31f,.75f,.60f,.69f, .8f,.65f,.90f,.56f,1f,.60f)
            land(if (dark) 0xFF245158 else 0xFF619BA5, .655f,
                .13f,.64f,.22f,.67f,.38f,.71f, .72f,.75f,.85f,.64f,1f,.635f)
            drawRect(Brush.verticalGradient(listOf(if (dark) Color(0xFF41737B) else Color(0xFF85CED1),
                if (dark) Color(0xFF103542) else Color(0xFF318582)), sea, h), Offset(0f,sea), Size(w,h-sea))
            for (i in 0..48) {
                val y = sea + h * .006f * i
                val x = sun.x + sin(i * 4.75f + time) * r * .72f
                val len = (.45f + .55f * cos(i * 2.33f + time)) * r * (2.4f - i / 30f)
                drawLine(Color(0xFFFFEDB8).copy(alpha = .82f - i * .012f), Offset(x-len,y), Offset(x+len,y), h*.003f)
                val wave = w * (.5f + .5f * sin(i * 8.5f) + .02f * sin(time + i))
                drawLine(Color.White.copy(alpha = .35f), Offset(wave,y), Offset(wave + .055f*w,y), h*.002f)
            }
            val boatX = w * (.58f + (if (rest) .16f else .03f) * sin(time * .18f))
            val boatY = h * (.834f + .005f * sin(time * 1.8f))
            translate(boatX, boatY) {
                val b = min(w,h)*.104f
                drawPath(Path().apply {
                    moveTo(-.52f*b,0f); lineTo(-.04f*b,-1.06f*b); lineTo(-.04f*b,0f); close()
                    moveTo(.04f*b,-.79f*b); lineTo(.45f*b,0f); lineTo(.04f*b,0f); close()
                    moveTo(-.61f*b,.055f*b); lineTo(.56f*b,.055f*b); lineTo(.39f*b,.22f*b); lineTo(-.41f*b,.22f*b); close()
                }, Color(0xFFFFF6DA))
                drawOval(Color(0x4484FCE3), Offset(-.5f*b,.26f*b), Size(b,.09f*b))
            }
            land(if (dark) 0xFF163F40 else 0xFF286963, .715f,
                .16f,.75f,.15f,.93f,.64f,1.05f, .87f,1f,.87f,.84f,1f,.805f)
            land(if (dark) 0xFF092D31 else 0xFF174F4B, .81f,
                .16f,.84f,.16f,.97f,.52f,1.04f, .77f,.98f,.88f,.97f,1f,.88f)
            if (flash.value > 0) for (i in 1..24) {
                drawCircle(Color(0xFFFFEA9F).copy(alpha = flash.value), r*.14f,
                    Offset(w * i / 25, h * (.84f + .07f * sin(i.toFloat()) - (1-flash.value)*.62f)))
            }
        }
        val digits = clockText(left)
        val font = (minOf(maxWidth.value * if (digits.length > 5) .16f else .215f, maxHeight.value * .205f)
            / LocalDensity.current.fontScale.coerceAtLeast(1f)).sp
        Column(Modifier.align(Alignment.Center).offset(y = -maxHeight * .078f),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(when (t.status) {
                Status.IDLE -> "准备专注"
                Status.PAUSE -> t.phase.title + "已暂停"
                Status.WAIT -> "下一段 · " + t.phase.title
                Status.RUN -> t.phase.title + "中"
            }, color = ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
            Row(Modifier.clearAndSetSemantics { contentDescription = digits }) {
                for (digit in digits) {
                    AnimatedContent(digit, transitionSpec = {
                        (slideInVertically(tween(230)) { -it / 3 } + fadeIn(tween(200))) togetherWith
                            (slideOutVertically(tween(175)) { it / 3 } + fadeOut(tween(140)))
                    }, label = "倒计时") {
                        Text(it.toString(), fontSize = font, lineHeight = font * 1.15f,
                            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                            color = ink, maxLines = 1)
                    }
                }
            }
            Text(if (message.isNotEmpty()) message else if (t.status == Status.PAUSE) "休息一下，随时继续"
                else "预计 " + timeText(now.wall + left) + " 结束", fontSize = 14.sp, color = ink)
        }
    }
}
