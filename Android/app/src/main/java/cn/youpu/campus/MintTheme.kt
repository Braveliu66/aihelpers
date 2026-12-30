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

internal val MintAccent = Color(0xFF85CED1)

@Composable
internal fun MintTheme(owner:String = GUEST, content: @Composable () -> Unit) {
    val typography = remember {
        val t = Typography()
        t.copy(
            titleLarge = t.titleLarge.copy(fontSize = 21.sp, fontWeight = FontWeight.Bold),
            titleMedium = t.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
            bodyMedium = t.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
            bodySmall = t.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp)
        )
    }
    val look=rememberAppearance(owner)
    val dark=look.dark(isSystemInDarkTheme())
    val scheme=remember(look,dark) { look.colors(dark) }
    CompositionLocalProvider(LocalCampusDark provides dark) {
    MaterialTheme(
        colorScheme = scheme,
        typography = typography,
        shapes = Shapes(extraSmall = RoundedCornerShape(9.dp), small = RoundedCornerShape(13.dp),
            medium = RoundedCornerShape(17.dp), large = RoundedCornerShape(21.dp), extraLarge = RoundedCornerShape(26.dp)),
        content = content
    )
    }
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
    LaunchedEffect(amount) { amount.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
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
        Box(Modifier.size(40.dp).background(Brush.verticalGradient(listOf(c.surface,c.surfaceContainerHigh)), CircleShape)
            .border(1.dp,c.onSurface.copy(alpha=.06f),CircleShape), contentAlignment = Alignment.Center) {
            Glyph(id, label, c.onSurface, 21)
        }
    }
}

@Composable
internal fun MintTopBar(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    MintTopBar(title, back, {}, actions)
}

@Composable
internal fun MintTopBar(title: String, back: () -> Unit, titleIcon: @Composable () -> Unit,
                        actions: @Composable RowScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    Layout(modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
        content = {
            MintIcon(Art.mint_chevron_left, "返回", back)
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
            Row(verticalAlignment = Alignment.CenterVertically) {
                titleIcon()
                Text(title, color = c.onSurface, fontWeight = FontWeight.Bold, fontSize = 19.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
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
internal fun MintNavigation(tab: Int, unread:Int=0, select: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    val dark = campusDark()
    val items = listOf("首页", "功能", "消息", "我的")
    val filled = listOf(Art.mint_house_on, Art.mint_grid_on, Art.mint_messages_square, Art.mint_user_on)
    val normal = listOf(Art.mint_house, Art.mint_layout_grid, Art.mint_message_circle, Art.mint_user_round)
    BoxWithConstraints(Modifier.widthIn(max = 408.dp).fillMaxWidth(.91f)
        .shadow(12.dp, CircleShape, spotColor = c.primary.copy(alpha = .38f))
        .clip(CircleShape).background(Brush.verticalGradient(listOf(
            c.surface.copy(alpha = .95f), c.surfaceContainerHigh.copy(alpha = .88f))))
        .border(1.dp, Color.White.copy(alpha = if (dark) .16f else .92f), CircleShape)
        .padding(5.dp)) {
        val width = maxWidth / items.size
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
                    BadgedBox(badge = {
                        if (i == 2 && unread > 0) Badge { Text(if (unread > 99) "99+" else unread.toString()) }
                    }) { Glyph(if (active) filled[i] else normal[i], tint = ink, size = 23) }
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
    val ink = if (campusDark()) c.surfaceContainerHighest else c.surfaceVariant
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
