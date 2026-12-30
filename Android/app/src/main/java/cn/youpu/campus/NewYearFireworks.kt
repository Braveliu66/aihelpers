package cn.youpu.campus

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.*
import kotlin.random.Random

private val gold = Color(0xFFFFDA88)
private val coral = Color(0xFFFF776A)
private val mint = Color(0xFF70FBE4)
private val night = Color(0xFF0C1A35)

@Composable
internal fun NewYearInvitation() {
    val state = (LocalActivity.current as? MainActivity)?.newYear ?: return
    val year = state.today.fireworksYear() ?: return
    Row(Modifier.fillMaxWidth().mintPress()
        .background(Brush.horizontalGradient(listOf(night, Color(0xFF502345), Color(0xFF9F3948))), RoundedCornerShape(20.dp))
        .clickable(role = Role.Button, onClickLabel = "播放元旦烟花") { state.playing = true }
        .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.size(42.dp)) {
            burst(center, size.width * .54f, gold, .65f)
        }
        Column(Modifier.weight(1f)) {
            Text("$year 元旦快乐", color = gold,
                style = MaterialTheme.typography.titleMedium)
            Text("愿新的一年，常有好消息",
                style = MaterialTheme.typography.bodySmall, color = Color.White)
        }
        Text("放烟花", Modifier.background(gold, CircleShape).padding(horizontal = 12.dp, vertical = 7.dp),
            color = night, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

private data class Rocket(val at: Float, val x: Float, val y: Float, val radius: Float, val color: Color)
private val show = listOf(
    Rocket(.55f, .34f, .31f, .31f, gold), Rocket(1.05f, .74f, .22f, .24f, coral),
    Rocket(1.72f, .20f, .41f, .21f, mint), Rocket(2.25f, .63f, .34f, .36f, Color(0xFFCE9AFF)),
    Rocket(3.10f, .23f, .26f, .26f, coral), Rocket(3.34f, .81f, .31f, .25f, mint),
    Rocket(3.95f, .49f, .23f, .40f, gold)
)

private data class Spark(val vector: Offset, val lifetime: Float, val phase: Float)
private val sparks = Random(31).let { random ->
    List(72) { i ->
        val angle = (i + random.nextFloat() * .5f) * PI / 36
        val speed = (if (i % 3 == 0) .46f else .82f) + random.nextFloat() * .25f
        Spark(Offset(cos(angle).toFloat(), sin(angle).toFloat()) * speed,
            1.1f + random.nextFloat() * .7f, random.nextFloat() * 6.28f)
    }
}

private fun DrawScope.burst(origin: Offset, radius: Float, color: Color, age: Float) {
    // 空气阻力让火星逐渐减速，重力让尾迹在散开后向下弯。
    fun point(v: Offset, t: Float) = origin + v * (radius * (1f - exp(-2.25f * t))) +
        Offset(0f, radius * .22f * t * t)
    val tail = max(0f, age - .11f)
    val dot = min(1.55.dp.toPx(), radius * .034f)
    sparks.forEachIndexed { i, spark ->
        if (age >= spark.lifetime) return@forEachIndexed
        val tint = if (i % 3 == 0) gold else color
        val opacity = (1f - age / spark.lifetime) * (.83f + .17f * sin(age * 19f + spark.phase))
        val end = point(spark.vector, age)
        drawLine(tint, point(spark.vector, tail), end, dot, StrokeCap.Round, alpha = opacity)
        drawCircle(tint, dot * 2.6f, end, alpha = opacity * .20f)
        drawCircle(lerp(tint, Color.White, .55f), dot, end, alpha = sqrt(opacity))
    }
}

@Composable
internal fun NewYearFireworks(year: Int, close: () -> Unit) {
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (ValueAnimator.areAnimatorsEnabled()) time.animateTo(6f, tween(6000, easing = LinearEasing))
        else {
            time.snapTo(4.2f)
            delay(3000)
        }
        close()
    }
    BackHandler(onBack = close)
    // 点击空白处只关闭烟花，不触发下面的按钮。
    Box(Modifier.fillMaxSize().clickable(
        interactionSource = null, indication = null, onClickLabel = "关闭烟花", onClick = close
    ).graphicsLayer {
        alpha = min(time.value / .22f, (6f - time.value) / .55f).coerceIn(0f, 1f)
    }.background(Brush.verticalGradient(listOf(night.copy(.84f), Color(0xDE301C3D), night.copy(.72f))))) {
        Canvas(Modifier.fillMaxSize()) {
            for (rocket in show) {
                val age = time.value - rocket.at
                val origin = Offset(rocket.x * size.width, rocket.y * size.height)
                val radius = size.minDimension * rocket.radius
                if (age in -.55f..0f) {
                    val f = -age / .55f
                    val path = Offset((.5f - rocket.x) * size.width * .35f, size.height * .58f)
                    val head = origin + path * (f * f)
                    drawLine(gold, head, origin + path * ((f + .08f) * (f + .08f)), 1.dp.toPx(), alpha = .7f)
                    drawCircle(Color.White, 1.8.dp.toPx(), head)
                } else if (age in 0f..1.8f) burst(origin, radius, rocket.color, age)
            }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(2f))
            Text("$year", color = gold, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                fontSize = 48.sp, lineHeight = 54.sp, letterSpacing = 5.sp)
            Text("新年快乐", color = Color.White, letterSpacing = 5.sp,
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("愿你所盼，如约而至", Modifier.padding(top = 10.dp), color = gold, letterSpacing = 2.sp)
            Spacer(Modifier.weight(1f))
        }
        IconButton(close, Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(10.dp)
            .background(night.copy(.62f), CircleShape)) {
            Glyph(R.drawable.mint_x, "关闭烟花", Color.White)
        }
    }
}
