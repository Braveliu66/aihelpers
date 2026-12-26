package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun HomeEditor(initial: List<HomeSlot>, cancel: () -> Unit, save: (List<HomeSlot>) -> Unit) {
    var raw by rememberSaveable { mutableStateOf(encodeHome(initial)) }
    val cards = remember(raw) { decodeHome(raw) }
    var catalog by rememberSaveable { mutableStateOf(false) }
    var links by rememberSaveable { mutableStateOf(false) }
    fun replace(slot: HomeSlot) {
        raw = encodeHome(if (cards.any { it.id == slot.id }) cards.map { if (it.id == slot.id) slot else it }
            else cards + slot)
    }
    val colors = MaterialTheme.colorScheme
    BackHandler { cancel() }
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        MintTopBar("编辑首页", cancel) {
            Button({ save(cards) }, Modifier.mintPress()) { Text("保存") }
        }
        val scroll = rememberScrollState()
        val bounds = remember(raw) { mutableStateMapOf<String, Rect>() }
        var viewport by remember { mutableStateOf(Rect.Zero) }
        var origin by remember { mutableStateOf<String?>(null) }
        var pointer by remember { mutableStateOf(Offset.Zero) }
        fun hit(point: Offset) = bounds.entries.firstOrNull { point in it.value }?.key
        val target = origin?.let { hit(pointer) }
        LaunchedEffect(origin) {
            if (origin == null) return@LaunchedEffect
            while (isActive) {
                val distance = when {
                    pointer.y < viewport.top + 70f -> -14f
                    pointer.y > viewport.bottom - 70f -> 14f
                    else -> 0f
                }
                if (distance != 0f) scroll.scrollBy(distance)
                delay(16)
            }
        }
        Box(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth().onGloballyPositioned { viewport = it.boundsInRoot() }
            .pointerInput(cards) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        pointer = viewport.topLeft + offset
                        origin = hit(pointer)
                    },
                    onDrag = { change, _ ->
                        if (origin != null) {
                            change.consume()
                            pointer = viewport.topLeft + change.position
                        }
                    },
                    onDragCancel = { origin = null },
                    onDragEnd = {
                        val from = origin
                        val to = hit(pointer)
                        origin = null
                        if (from != null && to != null) raw = encodeHome(dropHome(cards, from, to))
                    }
                )
            }) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(if (origin == null) "长按拖动排序，点按切换宽度"
                    else "松手放在高亮位置", color = colors.onSurfaceVariant, fontSize = 14.sp)
                if (cards.isEmpty()) Text("首页还没有卡片，点击下方添加。")
                HomeGrid(cards) { slot, wide ->
                    val info = homeLibrary.getValue(slot.id)
                    val index = cards.indexOf(slot)
                    val shape = RoundedCornerShape(18.dp)
                    val selected = origin == slot.id
                    val hovered = target == slot.id
                    val fill by animateColorAsState(if (hovered || selected) colors.primaryContainer else colors.surface, label = "拖动位置")
                    Column(Modifier.fillMaxWidth().onGloballyPositioned { bounds[slot.id] = it.boundsInRoot() }
                        .semantics {
                            customActions = listOfNotNull(
                                cards.getOrNull(index-1)?.let { previous -> CustomAccessibilityAction("前移") {
                                    raw = encodeHome(moveHome(cards, slot.id, previous.id)); true
                                } },
                                cards.getOrNull(index+1)?.let { next -> CustomAccessibilityAction("后移") {
                                    raw = encodeHome(moveHome(cards, slot.id, next.id)); true
                                } }
                            )
                        }
                        .background(fill, shape)
                        .border(2.dp, if (hovered) colors.primary else fill, shape)
                        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Glyph(info.icon)
                            Text(info.name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        }
                        if (slot.id == "links") {
                            TextButton({ links = true }) {
                                Text(slot.links.take(if (wide) 4 else 1).joinToString(" · ") + " ›")
                            }
                        } else Text(info.hint, color = colors.onSurfaceVariant, fontSize = 13.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ replace(slot.copy(wide = !slot.wide)) }, contentPadding = PaddingValues(4.dp)) {
                                Text(if (slot.wide) "整行 ⇄" else "半宽 ⇄")
                            }
                            TextButton({ raw = encodeHome(cards - slot) }, contentPadding = PaddingValues(4.dp)) {
                                Text("移除", color = colors.error)
                            }
                        }
                    }
                }
                Text("移除只会隐藏卡片，数据、订阅和通知设置都会保留。", color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton({ raw = encodeHome(defaultHome) }) { Text("恢复默认") }
            FilledTonalButton({ catalog = true }, Modifier.weight(1f), enabled = cards.size < homeLibrary.size) {
                Text("＋ 添加卡片")
            }
        }
    }
    if (catalog || links) HomePicker(cards, links, { catalog = false; links = false }, ::replace)
}

@Composable
internal fun HomePicker(cards: List<HomeSlot>, editLinks: Boolean, close: () -> Unit, replace: (HomeSlot) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var links by rememberSaveable { mutableStateOf(editLinks) }
    if (!links) AlertDialog(onDismissRequest = close, title = { Text("添加卡片") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                homeLibrary.filterKeys { id -> cards.none { it.id == id } }.forEach { (id, info) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable {
                        if (id == "links") links = true else { replace(HomeSlot(id)); close() }
                    }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Glyph(info.icon)
                        Column(Modifier.weight(1f)) {
                            Text(info.name, fontWeight = FontWeight.Bold)
                            Text(info.hint, fontSize = 13.sp, color = colors.onSurfaceVariant)
                        }
                        Glyph(R.drawable.ic_plus, "添加" + info.name)
                    }
                }
            }
        }, confirmButton = { TextButton(close) { Text("关闭") } })
    if (links) {
        val current = cards.find { it.id == "links" }
        var selected by remember { mutableStateOf(current?.links.orEmpty()) }
        AlertDialog(onDismissRequest = close, title = { Text("选择快捷入口") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("按选择顺序显示，整行最多四项，半宽只显示第一项。")
                    homeLinks.forEach { (name, icon) ->
                        val checked = name in selected
                        Row(Modifier.fillMaxWidth().clickable(enabled = checked || selected.size < 4) {
                            selected = if (checked) selected - name else selected + name
                        }.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Glyph(icon)
                            Text(name, Modifier.weight(1f))
                            Checkbox(checked, null, enabled = checked || selected.size < 4)
                        }
                    }
                }
            }, confirmButton = {
                TextButton({
                    replace(HomeSlot("links", current?.wide ?: (selected.size > 1), selected))
                    close()
                }, enabled = selected.isNotEmpty()) { Text("确定") }
            }, dismissButton = { TextButton(close) { Text("取消") } })
    }
}
