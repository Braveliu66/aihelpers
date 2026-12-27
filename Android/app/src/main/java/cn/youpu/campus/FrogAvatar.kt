package cn.youpu.campus

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.RectF
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// 路径只解析一次。每次装扮变化仅选择图层与颜色，动画帧不解析 JSON，也不重组界面。
private object FrogArt {
    private data class Shape(val path: Path, val color: String)
    private val palettes: List<IntArray>
    private val layers: List<Pair<String,List<Shape>>>

    init {
        val json = checkNotNull(FrogArt::class.java.getResourceAsStream("/frog.json"))
            .bufferedReader().use { JSONObject(it.readText()) }
        val colors = json.getJSONArray("palettes")
        palettes = List(colors.length()) { i ->
            val palette = colors.getJSONArray(i)
            IntArray(3) { Color.parseColor(palette.getString(it)) }
        }
        val groups = json.getJSONArray("layers")
        layers = List(groups.length()) { i ->
            val layer = groups.getJSONObject(i)
            val paths = layer.getJSONArray("paths")
            layer.getString("name") to List(paths.length()) { j ->
                val shape = paths.getJSONArray(j)
                Shape(PathParser().parsePathString(shape.getString(1)).toPath().asAndroidPath(),shape.getString(0))
            }
        }
    }

    data class Ink(val path: Path, val color: Int)
    data class Layer(val name: String, val paths: List<Ink>)

    fun select(look: FrogLook): List<Layer> {
        val colors = palettes.getOrNull(look.color) ?: palettes.first()
        return layers.mapNotNull { (name, shapes) ->
            val show = when {
                name.startsWith("outfit") -> name == "outfit${look.outfit}"
                name.startsWith("face") -> name == "face${look.face}"
                name.startsWith("accessory") -> name == "accessory${look.accessory}"
                name == "leftEye" -> look.face != 1
                name == "rightEye" -> look.face != 1 && look.face != 2
                else -> true
            }
            if (!show) null else Layer(name, shapes.map {
                Ink(it.path,when (it.color) {
                    "base" -> colors[0]
                    "shade" -> colors[1]
                    "light" -> colors[2]
                    else -> Color.parseColor(it.color)
                })
            })
        }
    }
}

private fun AndroidCanvas.drawFrog(
    layers: List<FrogArt.Layer>, paint: Paint, phase: Float, tap: Float
) {
    // 脚下固定呼吸，起跳前略蹲，按抛物线落地后有一次短回弹。
    val breath = (1.0 - cos(phase * 6 * PI)).toFloat() * .009f
    val blink = ((phase * 2 + .24f) % 1f - .5f) / .024f
    val eye = if (blink in -1f..1f) .53f - .47f * cos(blink * PI).toFloat() else 1f
    val jump = ((tap - .12f) / .48f).coerceIn(0f,1f)
    val height = 4f * jump * (1f - jump)
    val squash = when {
        tap < .12f -> sin(tap / .12f * PI).toFloat() * .055f
        tap >= .60f && tap <= .82f -> sin((tap - .60f) / .22f * PI).toFloat() * .048f
        else -> 0f
    }
    val envelope = sin(tap * PI).toFloat()
    val sway = envelope * sin(tap * 3 * PI).toFloat() * 5f
    val wave = envelope * (42f + 16f * sin(tap * 7 * PI).toFloat())
    for (layer in layers) {
        val checkpoint = save()
        if (layer.name == "shadow") {
            scale(1f - height * .16f,1f,120f,219f)
        } else {
            translate(0f,-11f * height)
            rotate(sway,120f,188f)
            scale(1f + squash * .45f - breath * .25f,1f + breath - squash,120f,208f)
            when (layer.name) {
                "leftEye" -> scale(1f,eye,78f,82f)
                "rightEye" -> scale(1f,eye,162f,82f)
                "hand" -> rotate(wave,77f,160f)
            }
        }
        for (ink in layer.paths) {
            paint.color = ink.color
            drawPath(ink.path,paint)
        }
        restoreToCount(checkpoint)
    }
}

// 两张原图约 1200 像素。首次显示时后台采样，首页小头像和大预览共用解码结果。
private val pictures = ConcurrentHashMap<Int, Bitmap>()

@Composable
private fun yellowFrog(style: FrogStyle): Bitmap? {
    val id = if (style == FrogStyle.Solo) R.drawable.yellow_solo else R.drawable.yellow_duo
    val resources = LocalContext.current.resources
    return key(id) {
        produceState(pictures[id]) {
            if (value == null) value = withContext(Dispatchers.Default) {
                pictures.computeIfAbsent(id) {
                    checkNotNull(BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inSampleSize = 2 }))
                }
            }
        }.value
    }
}

private val star by lazy { PathParser().parsePathString("M0,-19 Q3,-3 16,0 Q3,3 0,19 Q-3,3 -16,0 Q-3,-3 0,-19Z").toPath().asAndroidPath() }
private val heart by lazy { PathParser().parsePathString("M0,14 C-34,-6 -10,-26 0,-11 C10,-26 34,-6 0,14Z").toPath().asAndroidPath() }
private val frame = RectF(0f,0f,240f,240f)
private val moon by lazy { PathParser().parsePathString("M10,-15 A18,18 0 1,0 16,8 A15,15 0 0,1 10,-15Z").toPath().asAndroidPath() }
private val bulb by lazy { PathParser().parsePathString("M-8,7 C-32,-22 32,-22 8,7Z M-7,11 H7 V16 H-7Z").toPath().asAndroidPath() }

private fun AndroidCanvas.signal(scene: CompanionScene, paint: Paint, tick: Float, moving: Boolean) {
    translate(200f, 32f)
    paint.color = 0xFF126B80.toInt()
    when (scene) {
        CompanionScene.Advice -> drawPath(star,paint)
        CompanionScene.Thinking -> for (i in -1..1) {
            val delta = if (moving) 4f * sin(tick * 12 * PI - i * 1.25).toFloat() else 0f
            drawCircle(16f * i, delta, 6f, paint)
        }
        CompanionScene.Celebrate -> {
            paint.color = 0xFFE79019.toInt()
            drawPath(star,paint)
            translate(-28f, -11f)
            scale(.6f,.6f)
            drawPath(star,paint)
        }
        CompanionScene.Rest -> drawPath(moon,paint)
        CompanionScene.Listen -> {
            paint.color = 0xFFE55877.toInt()
            drawPath(heart,paint)
        }
        CompanionScene.Explain -> drawPath(bulb,paint)
        else -> Unit
    }
}

private fun AndroidCanvas.drawYellow(bitmap: Bitmap, paint: Paint, phase: Float, tap: Float, decoration: Int) {
    val checkpoint = save()
    val hop = (tap * 1.5f).coerceAtMost(1f)
    translate(0f, -54f * hop * (1f - hop) - 2f * sin(phase * 6 * PI).toFloat())
    rotate(5f * sin(tap * 3 * PI).toFloat() * sin(tap * PI).toFloat(), 120f, 210f)
    drawBitmap(bitmap,null,frame,paint)
    if (decoration > 0) {
        translate(48f, 19f)
        paint.color = if (decoration == 1) 0xFF168B9B.toInt() else 0xFFE55877.toInt()
        drawPath(if (decoration == 1) star else heart, paint)
    }
    restoreToCount(checkpoint)
}

@Composable
internal fun FrogAvatar(look: FrogLook, modifier: Modifier = Modifier, animate: Boolean = true,
                        scene: CompanionScene = CompanionScene.Idle) {
    val classic = look.style == FrogStyle.Classic
    val layers = remember(look) { if (classic) FrogArt.select(look) else emptyList() }
    val bitmap = if (classic) null else yellowFrog(look.style)
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val moving = animate && scene != CompanionScene.Focus && ValueAnimator.areAnimatorsEnabled()
    val phase = if (moving) rememberInfiniteTransition(label = "奶蛙").animateFloat(
        0f,1f,infiniteRepeatable(tween(9300,easing = LinearEasing)),label = "呼吸与眨眼"
    ) else null
    val tap = remember(moving) { Animatable(0f) }
    var taps by remember(moving) { mutableIntStateOf(0) }
    val observe = if (moving) {
        LaunchedEffect(scene) {
            if (scene == CompanionScene.Reply || scene == CompanionScene.Celebrate) taps++
        }
        LaunchedEffect(taps) {
            if (taps > 0) {
                tap.snapTo(0f)
                tap.animateTo(1f,tween(900,easing = LinearEasing))
            }
        }
        // 在 Initial 阶段旁听点按，不消费事件。滑动和长按不触发跳跃。
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(false,PointerEventPass.Initial)
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                        change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                    if (!change.pressed) {
                        taps++
                        break
                    }
                }
            }
        }
    } else Modifier
    Canvas(modifier.then(observe)) {
        val canvas = drawContext.canvas.nativeCanvas
        val checkpoint = canvas.save()
        // 小芽顶端距画布边缘约 12 个单位，给跳跃、呼吸和歪头的叠加留出空间。
        val side = size.minDimension * .93f
        canvas.translate((size.width - side) / 2,(size.height - side) / 2)
        canvas.scale(side / 240f,side / 240f)
        val tick = phase?.value ?: 0f
        val sway = sin(tick * PI * 6).toFloat()
        when (scene) {
            CompanionScene.Rest -> canvas.translate(0f, 6f + 3f * sway)
            CompanionScene.Listen -> canvas.rotate(5f + 2f * sway,120f,195f)
            CompanionScene.Explain -> canvas.rotate(-4f - 2f * sway,120f,195f)
            else -> Unit
        }
        if (classic) canvas.drawFrog(layers,paint,tick,tap.value)
        else if (bitmap != null) canvas.drawYellow(bitmap,paint,tick,tap.value,look.decoration)
        // 临时动作不写入装扮；关闭动效时保留静态提示。
        canvas.signal(scene,paint,tick,moving)
        canvas.restoreToCount(checkpoint)
    }
}
