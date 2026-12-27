package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal fun nearestHome(ids: Collection<String>, bounds: Map<String,Rect>, p: Offset): String? =
    ids.filter { it in bounds }.minByOrNull {
        val rect = bounds.getValue(it)
        val dx = p.x - p.x.coerceIn(rect.left,rect.right)
        val dy = p.y - p.y.coerceIn(rect.top,rect.bottom)
        dx*dx + dy*dy
    }

internal class HomePlacement(private val saved: List<HomeSlot>) {
    var cards by mutableStateOf(saved)
    var editing by mutableStateOf(false)
    var adding by mutableStateOf(false)
    var selected by mutableStateOf("")
    fun start(id: String = "") {
        selected = id
        editing = true
    }
    fun cancel() {
        editing = false
        adding = false
        cards = saved
    }
    fun resize(id: String) {
        selected = id
        cards = resizeHome(cards,id)
    }
}

@Composable
internal fun HomePlacementTitle(layout: HomePlacement) {
    Surface(Modifier.fillMaxWidth(),color = MaterialTheme.colorScheme.background) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp),verticalAlignment = Alignment.CenterVertically) {
            Text("编辑首页",Modifier.weight(1f),style = MaterialTheme.typography.titleLarge)
            TextButton({ layout.cancel() }) { Text("取消") }
        }
    }
}

@Composable
internal fun HomePlacementActions(layout: HomePlacement, save: () -> Unit) {
    Surface(shape = RoundedCornerShape(30.dp),shadowElevation = 5.dp) {
        Row(Modifier.padding(horizontal = 12.dp,vertical = 6.dp),verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ layout.adding = true },enabled = layout.cards.size < homeLibrary.size) { Text("＋ 添加卡片") }
            Button(save) { Text("完成") }
        }
    }
    if (layout.adding) HomePicker(layout.cards,false,{ layout.adding = false }) { card ->
        val index = layout.cards.indexOfFirst { it.id == layout.selected }
        layout.cards = layout.cards.toMutableList().apply { add(index + 1,card) }
        layout.selected = card.id
    }
}

@Composable
internal fun EditableHomeGrid(layout: HomePlacement, scroll: ScrollState, visible: List<HomeSlot>,
                              pairEmpty: Boolean,
                              content: @Composable (HomeSlot,Boolean) -> Unit) {
    val bounds = remember(layout) { mutableStateMapOf<String,Rect>() }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var grid by remember { mutableStateOf(Offset.Zero) }
    var drag by remember { mutableStateOf<String?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    val ids by rememberUpdatedState(visible.map { it.id })
    fun hit(p: Offset) = ids.firstOrNull { bounds[it]?.contains(p) == true }
    val target = if (drag == null) null else nearestHome(ids,bounds,finger)
    val heights = remember(layout) { mutableStateMapOf<String,Int>() }
    val rows = remember(visible,pairEmpty) { displayHomeRows(visible,true,pairEmpty) }
    LaunchedEffect(drag) {
        if (drag == null) return@LaunchedEffect
        val edge = with(density) { 92.dp.toPx() }
        val step = with(density) { 6.dp.toPx() }
        while (isActive) {
            if (finger.y < edge) scroll.scrollBy(-step)
            else if (finger.y > scroll.viewportSize - edge) scroll.scrollBy(step)
            delay(16)
        }
    }
    // 手势留在网格上，进入编辑或卡片重排时不替换正在接收触摸的节点。
    Box(Modifier.fillMaxWidth().onGloballyPositioned { grid = it.positionInRoot() }.pointerInput(layout) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val id = hit(grid + down.position) ?: return@awaitEachGesture
            val rect = bounds.getValue(id)
            val editing = layout.editing
            if (editing) {
                val local = grid + down.position - rect.topLeft
                val handle = 29.dp.toPx()
                if ((local.x < handle && local.y < handle) ||
                    (local.x > rect.width - handle && local.y > rect.height - handle)) return@awaitEachGesture
                down.consume()
            } else {
                val hold = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                hold.consume()
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            layout.start(id)
            grab = grid + down.position - rect.topLeft
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.size > 1 || change.isConsumed) break
                    change.consume()
                    finger = grid + change.position
                    if (!change.pressed) {
                        if (drag != null) nearestHome(ids,bounds,finger)?.let { layout.cards = dropHome(layout.cards,id,it) }
                        break
                    }
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) drag = id
                }
            } finally { drag = null }
        }
    }) {
        if (visible.isEmpty()) Text("首页已清空，点下方添加卡片。",Modifier.padding(16.dp))
        HomeGrid(visible,drag,pairEmpty) { slot,wide ->
            val id = slot.id
            val title = homeLibrary.getValue(id).name
            val colors = MaterialTheme.colorScheme
            val moving = drag == id
            val shape = RoundedCornerShape(20.dp)
            val active = id == layout.selected || id == target
            val peer = if (wide) null else rows.firstOrNull { slot in it }?.firstOrNull { it != slot }
            val minHeight = with(density) { (peer?.let { heights[it.id] } ?: 0).toDp() }
            Box(Modifier.fillMaxWidth().onGloballyPositioned { bounds[id] = Rect(it.positionInRoot(),it.size.toSize()) }) {
                Box(Modifier.fillMaxWidth().heightIn(min = minHeight).graphicsLayer {
                    val offset = if (moving) finger - grab - (bounds[id]?.topLeft ?: Offset.Zero) else Offset.Zero
                    translationX = offset.x
                    translationY = offset.y
                    alpha = if (moving) .82f else 1f
                    scaleX = if (moving) .94f else 1f
                    scaleY = scaleX
                }.then(if (peer != null) Modifier.background(colors.surface,shape) else Modifier)) {
                    Box(Modifier.onSizeChanged { heights[id] = it.height }
                        .then(if (layout.editing) Modifier.clearAndSetSemantics {} else Modifier)) { content(slot,wide) }
                    if (layout.editing) {
                        Box(Modifier.matchParentSize().background(colors.primary.copy(alpha = if (id == target) .16f else .04f),shape)
                            .border(if (active) 2.dp else 1.dp,if (active) colors.primary else colors.outlineVariant,shape)
                            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(false) } }
                            .semantics { contentDescription = title })
                        @Composable fun control(at: Alignment, label: String, symbol: String, click: () -> Unit) {
                            val shift = if (at == Alignment.TopStart) (-15).dp else 15.dp
                            IconButton(click,Modifier.align(at).offset(shift,shift).size(44.dp).semantics { contentDescription = label + title }) {
                                Box(Modifier.size(26.dp).background(colors.primary,CircleShape),contentAlignment = Alignment.Center) {
                                    Text(symbol,color = colors.onPrimary,fontSize = 18.sp,lineHeight = 21.sp)
                                }
                            }
                        }
                        control(Alignment.TopStart,"移除","−") { layout.cards = layout.cards - slot }
                        control(Alignment.BottomEnd,if (slot.wide) "缩小" else "放大",if (slot.wide) "↙" else "↗") {
                            layout.resize(id)
                        }
                    }
                }
            }
        }
    }
}
