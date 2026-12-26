package cn.youpu.campus

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.youpu.campus.R.drawable as Art
import kotlinx.coroutines.launch

@Composable
internal fun SocialChoice(label: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (active) colors.primaryContainer else Color.Transparent, label = "分类")
    Box(modifier.mintPress().clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
        .semantics { selected = active }.padding(vertical = 5.dp)
        .background(fill, CircleShape).defaultMinSize(minWidth = 60.dp, minHeight = 34.dp)
        .padding(horizontal = 12.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 13.sp, lineHeight = 18.sp, color = if (active) colors.primary else colors.onSurfaceVariant,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
internal fun SocialFilter(count: Int, open: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.mintPress().clip(CircleShape).clickable(role = Role.Button, onClick = open)
        .padding(vertical = 5.dp).background(if (count > 0) c.primaryContainer else c.onSurface.copy(.055f), CircleShape)
        .heightIn(min = 34.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val ink = if (count > 0) c.primary else c.onSurface
        Glyph(Art.mint_sliders_horizontal, tint = ink, size = 15)
        Text(if (count > 0) "筛选 $count" else "筛选", fontSize = 13.sp, color = ink, maxLines = 1)
    }
}

@Composable
internal fun SocialSearch(value: String, placeholder: String, modifier: Modifier, change: (String) -> Unit,
                          search: () -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    Row(modifier.clip(CircleShape).background(c.onSurface.copy(alpha = .065f)).heightIn(min = 40.dp)
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Glyph(Art.mint_search, tint = c.onSurfaceVariant, size = 17)
        BasicTextField(value, change, Modifier.weight(1f).padding(vertical = 8.dp), singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.onSurface),
            cursorBrush = SolidColor(c.primary), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search(); focus.clearFocus() }),
            decorationBox = { input ->
                Box {
                    if (value.isEmpty()) Text(placeholder, color = c.onSurfaceVariant, fontSize = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    input()
                }
            })
        if (value.isNotEmpty()) Box(Modifier.size(36.dp).mintPress().clip(CircleShape).clickable { change("") },
            contentAlignment = Alignment.Center) { Glyph(Art.mint_x, "清空", c.onSurfaceVariant, 16) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SocialSheet(title: String, close: () -> Unit, actions: @Composable RowScope.() -> Unit = {},
                         body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 12.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 19.sp)
                IconButton(close, Modifier.mintPress()) { Glyph(Art.mint_x, "关闭", MaterialTheme.colorScheme.onSurface, 19) }
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), content = actions)
        }
    }
}

@Composable
internal fun ShareReaction(icon: Int, label: String, count: Int, active: Boolean, enabled: Boolean,
                           small: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val accent = if (icon == Art.mint_star) Color(0xffd48a13) else Color(0xffef4662)
    val tint by animateColorAsState(if (active) accent else if (small) c.onSurfaceVariant else c.onSurface,
        label = "互动状态")
    val scale = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (active == previous) return@LaunchedEffect
        previous = active
        if (active) {
            scale.snapTo(.76f)
            scale.animateTo(1.28f, tween(115))
        }
        scale.animateTo(1f, tween(145))
    }
    Row(Modifier.mintPress().clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick)
        .semantics { selected = active }.defaultMinSize(minWidth = 44.dp, minHeight = if (small) 40.dp else 48.dp)
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
        Box(Modifier.scale(scale.value)) { Glyph(icon, if (active) "取消$label" else label, tint, if (small) 16 else 22) }
        Text(count.toString(), color = tint, fontSize = if (small) 12.sp else 13.sp, maxLines = 1)
    }
}

@Composable
internal fun PriceLabel(price: String, badge: String = "", detail: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val ink = when {
        detail -> c.primary
        c.surface.luminance() < .5f -> Color(0xffff916b)
        else -> Color(0xffe74721)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(price, color = ink, fontSize = if (detail) 23.sp else 18.sp, fontWeight = FontWeight.Bold)
        if (badge.isNotBlank()) Row(Modifier.align(Alignment.CenterVertically)
            .background(c.primaryContainer, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (detail && badge == "亲测") Glyph(Art.mint_badge_check, size = 15)
            Text(badge, fontSize = if (detail) 12.sp else 11.sp, lineHeight = 15.sp, color = c.primary)
        }
    }
}

@Composable
internal fun PhotoViewer(count: Int, start: Int, close: (Int) -> Unit, photo: @Composable (Int, Modifier) -> Unit) {
    val pager = rememberPagerState(initialPage = start) { count }
    val scope = rememberCoroutineScope()
    var zoomed by remember(pager.currentPage) { mutableStateOf(false) }
    Dialog({ close(pager.currentPage) }, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().mintEnter(start)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { index ->
                val zoom by androidx.compose.animation.core.animateFloatAsState(
                    if (zoomed && pager.currentPage == index) 2f else 1f, label = "图片缩放")
                Box(Modifier.fillMaxSize().clipToBounds().clickable(onClickLabel = "切换缩放") {
                    zoomed = !zoomed
                }) { photo(index, Modifier.fillMaxSize().scale(zoom)) }
            }
            IconButton({ close(pager.currentPage) }, Modifier.align(Alignment.TopEnd).padding(8.dp)
                .background(Color.Black.copy(.5f), CircleShape)) { Glyph(Art.mint_x, "关闭图片", Color.White, 24) }
            if (count > 1) Row(Modifier.align(Alignment.BottomCenter).padding(12.dp)
                .background(Color.Black.copy(.55f), CircleShape), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ scope.launch { pager.animateScrollToPage((pager.currentPage + count - 1) % count) } }) {
                    Box(Modifier.scale(-1f, 1f)) { Glyph(Art.mint_chevron_right, "上一张", Color.White) }
                }
                Text("${pager.currentPage + 1} / $count", color = Color.White)
                IconButton({ scope.launch { pager.animateScrollToPage((pager.currentPage + 1) % count) } }) {
                    Glyph(Art.mint_chevron_right, "下一张", Color.White)
                }
            }
        }
    }
}
