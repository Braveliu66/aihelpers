package cn.youpu.campus

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art

internal val MintAccent = Color(0xFF20B894)

private val mintLight = lightColorScheme(
    primary = Color(0xFF08765F), onPrimary = Color.White,
    primaryContainer = Color(0xFFDEF6EF), onPrimaryContainer = Color(0xFF075641),
    secondary = Color(0xFF33675C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2F1ED), onSecondaryContainer = Color(0xFF15483C),
    tertiary = Color(0xFF994310), tertiaryContainer = Color(0xFFFFE9D7), onTertiaryContainer = Color(0xFF773600),
    background = Color(0xFFF5F5F7), onBackground = Color(0xFF1D1D1F),
    surface = Color.White, onSurface = Color(0xFF1D1D1F),
    surfaceVariant = Color(0xFFECECF0), onSurfaceVariant = Color(0xFF68686D),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF5F5F7), surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFECECF0), surfaceTint = Color.Transparent,
    outline = Color(0xFF77797D), outlineVariant = Color(0xFFE1E3E5),
    inverseSurface = Color(0xFF242426), inverseOnSurface = Color.White, inversePrimary = Color(0xFF75E1C6)
)

private val mintDark = darkColorScheme(
    primary = Color(0xFF68E2C4), onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF173E36), onPrimaryContainer = Color(0xFFA4F1DC),
    secondary = Color(0xFF91D8C7), onSecondary = Color(0xFF03392F),
    secondaryContainer = Color(0xFF233D37), onSecondaryContainer = Color(0xFFBAECDD),
    tertiary = Color(0xFFFFAB6B), tertiaryContainer = Color(0xFF4D2E1B), onTertiaryContainer = Color(0xFFFFD9BA),
    background = Color(0xFF101113), onBackground = Color(0xFFF7F7FA),
    surface = Color(0xFF1C1C1E), onSurface = Color(0xFFF7F7FA),
    surfaceVariant = Color(0xFF2B2B2F), onSurfaceVariant = Color(0xFFB1B1B9),
    surfaceContainerLowest = Color(0xFF101113), surfaceContainerLow = Color(0xFF1C1C1E),
    surfaceContainer = Color(0xFF202124), surfaceContainerHigh = Color(0xFF27282B),
    surfaceContainerHighest = Color(0xFF343539), surfaceTint = Color.Transparent,
    outline = Color(0xFF919399), outlineVariant = Color(0xFF38393B),
    inverseSurface = Color(0xFFF7F7FA), inverseOnSurface = Color(0xFF101113), inversePrimary = Color(0xFF08765F)
)

@Composable
internal fun MintTheme(content: @Composable () -> Unit) {
    val typography = remember {
        val t = Typography()
        t.copy(
            titleLarge = t.titleLarge.copy(fontSize = 21.sp, fontWeight = FontWeight.Bold),
            titleMedium = t.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
            bodyMedium = t.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
            bodySmall = t.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp)
        )
    }
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) mintDark else mintLight,
        typography = typography,
        shapes = Shapes(extraSmall = RoundedCornerShape(9.dp), small = RoundedCornerShape(13.dp),
            medium = RoundedCornerShape(17.dp), large = RoundedCornerShape(21.dp), extraLarge = RoundedCornerShape(26.dp)),
        content = content
    )
}

// 只观察手势，不消费触摸，不改变列表滑动、长按和点击的分派。
internal fun Modifier.mintPress(): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) .975f else 1f,
        if (pressed) tween(65) else spring(dampingRatio = .63f, stiffness = 530f), label = "按压回弹")
    graphicsLayer { scaleX = scale; scaleY = scale }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(false, PointerEventPass.Initial)
                pressed = true
                try { waitForUpOrCancellation(PointerEventPass.Initial) } finally { pressed = false }
            }
        }
}

// 路由变化只对当前内容做入场，不保留上页组合，避免重复订阅和短暂露出隐私信息。
internal fun Modifier.mintEnter(key: Any?): Modifier = composed {
    val amount = remember(key) { Animatable(0f) }
    LaunchedEffect(amount) { amount.animateTo(1f, tween(245, easing = FastOutSlowInEasing)) }
    graphicsLayer {
        val left = 1f - amount.value
        alpha = 1f - .48f * left
        translationX = (if (key == "") -14 else 20).dp.toPx() * left
    }
}

@Composable
internal fun MintIcon(id: Int, label: String, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    IconButton(onClick, Modifier.mintPress()) {
        Box(Modifier.size(40.dp).background(c.surface, CircleShape), contentAlignment = Alignment.Center) {
            Glyph(id, label, c.onSurface, 21)
        }
    }
}

@Composable
internal fun MintTopBar(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    Layout(modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
        content = {
            MintIcon(Art.mint_chevron_left, "返回", back)
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
            Text(title, color = c.onSurface, fontWeight = FontWeight.Bold, fontSize = 19.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }) { items, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val left = items[0].measure(loose)
        val right = items[1].measure(loose.copy(maxWidth = (loose.maxWidth - left.width).coerceAtLeast(0)))
        val text = items[2].measure(loose.copy(maxWidth = (loose.maxWidth-left.width-right.width).coerceAtLeast(0)))
        val w = constraints.maxWidth
        val h = maxOf(constraints.minHeight, left.height, text.height, right.height)
        layout(w, h) {
            left.placeRelative(0, (h-left.height)/2)
            right.placeRelative(w-right.width, (h-right.height)/2)
            text.placeRelative(((w-text.width)/2).coerceAtMost(w-right.width-text.width).coerceAtLeast(left.width), (h-text.height)/2)
        }
    }
}

@Composable
internal fun MintNavigation(tab: Int, select: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val items = listOf("首页", "功能", "我的")
    val filled = listOf(Art.mint_house_on, Art.mint_grid_on, Art.mint_user_on)
    val normal = listOf(Art.mint_house, Art.mint_layout_grid, Art.mint_user_round)
    BoxWithConstraints(Modifier.widthIn(max = 338.dp).fillMaxWidth(.83f)
        .shadow(12.dp, CircleShape, spotColor = Color(0x40386863))
        .clip(CircleShape).background(Brush.verticalGradient(listOf(
            c.surface.copy(alpha = .98f), c.surface.copy(alpha = .91f))))
        .border(1.dp, Color.White.copy(alpha = if (dark) .16f else .92f), CircleShape)
        .padding(5.dp)) {
        val width = maxWidth / 3
        val x by animateDpAsState(width * tab, spring(.76f, 460f), label = "底栏选区")
        Box(Modifier.matchParentSize()) {
            Box(Modifier.offset(x = x).width(width).fillMaxHeight().background(c.primaryContainer, CircleShape))
        }
        Row {
            items.forEachIndexed { i, title ->
                val active = tab == i
                val ink = if (active) c.primary else c.onSurface
                Column(Modifier.width(width).heightIn(min = 54.dp).mintPress().clip(CircleShape)
                    .semantics { selected = active }
                    .clickable(role = Role.Tab) { select(i) }.padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Glyph(if (active) filled[i] else normal[i], tint = ink, size = 23)
                    Text(title, color = ink, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
        }
    }
}

@Composable
internal fun MintPlaceholder(photos: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val ink = if (isSystemInDarkTheme()) c.surfaceContainerHighest else c.surfaceVariant
    val alpha = remember { Animatable(.38f) }
    LaunchedEffect(Unit) { alpha.animateTo(.88f, tween(300)) }
    Row(Modifier.fillMaxWidth().graphicsLayer { this.alpha = alpha.value },
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(if (photos) 2 else 1) { index ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.fillMaxWidth().height(if (photos) (175 + index * 24).dp else 90.dp)
                    .background(ink, RoundedCornerShape(17.dp)))
                Box(Modifier.fillMaxWidth(.78f).height(16.dp).background(ink, CircleShape))
                Box(Modifier.fillMaxWidth(.43f).height(12.dp).background(ink, CircleShape))
            }
        }
    }
}
