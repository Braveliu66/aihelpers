package cn.youpu.campus

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.WeakHashMap

internal enum class FrogStyle(val label: String) {
    Solo("单人款"), Duo("双人款"), Classic("经典款")
}

internal data class FrogLook(
    val color: Int = 0, val face: Int = 0, val outfit: Int = 0, val accessory: Int = 0,
    val style: FrogStyle = FrogStyle.Solo, val solo: Int = 0, val duo: Int = 0
) {
    val decoration get() = if (style == FrogStyle.Duo) duo else solo
    fun decorate(index: Int) = if (style == FrogStyle.Duo) copy(duo = index) else copy(solo = index)

    // 前四项沿用原有奶蛙装扮，切换形象不覆盖另一套搭配。
    fun encode() = listOf(color, face, outfit, accessory, style.name, solo, duo).joinToString(",")
}

private val colors = listOf("草芽绿", "水漾蓝", "蜜桃粉", "香芋紫", "柠檬黄", "海盐蓝")
private val swatches = listOf(Color(0xFFBADC68), MintAccent, Color(0xFFFFAFAC),
    Color(0xFFC6B1F3), Color(0xFFFFD66D), Color(0xFF94BFF4))
private val faces = listOf("微笑", "开心", "眨眼", "专注")
private val outfits = listOf("经典", "水手服", "连帽衫", "背带裤")
private val accessories = listOf("无", "小芽", "贝雷帽", "圆眼镜", "星星发卡")

private val decorations = listOf("原样", "星光", "爱心")

internal fun decodeLook(stored: String?): FrogLook {
    val parts = stored.orEmpty().split(',')
    fun at(index: Int, choices: List<String>) =
        parts.getOrNull(index)?.toIntOrNull()?.takeIf { it in choices.indices } ?: 0
    val style = if (parts.size == 4) FrogStyle.Classic
        else FrogStyle.entries.find { it.name == parts.getOrNull(4) } ?: FrogStyle.Solo
    return FrogLook(at(0, colors), at(1, faces), at(2, outfits), at(3, accessories),
        style, at(5, decorations), at(6, decorations))
}

// 页面之间共享同一份外观。弱键随本次会话释放，访客不会读写设备偏好。
private val looks = WeakHashMap<JournalSession, MutableState<FrogLook>>()

@Composable
internal fun FrogEntry(journal: JournalSession, size: Dp, labelled: Boolean = false,
                       scene: CompanionScene = CompanionScene.Idle) {
    val context = LocalContext.current
    val prefs = remember(journal) {
        if (journal.owner == GUEST) null else context.getSharedPreferences("frog-appearance", Context.MODE_PRIVATE)
    }
    var saved by remember(journal) {
        looks.getOrPut(journal) { mutableStateOf(decodeLook(prefs?.getString(journal.owner, null))) }
    }
    var open by remember(journal) { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val action = Modifier.mintPress().clip(RoundedCornerShape(16.dp))
        .clickable(role = Role.Button) { open = true }
    if (labelled && size > 64.dp) {
        FrogAvatar(saved, Modifier.size(size).semantics { contentDescription = "奶蛙，点一下打招呼" }, scene = scene)
        FilledTonalButton({ open = true }) {
            Glyph(R.drawable.mint_sparkles, size = 16)
            Spacer(Modifier.width(6.dp))
            Text("装扮奶蛙")
        }
    } else if (labelled) {
        Row(action.background(c.primaryContainer.copy(alpha = .68f)).heightIn(min = 44.dp)
            .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FrogAvatar(saved, Modifier.size(size), scene = scene)
            Text("装扮奶蛙", fontSize = 14.sp, color = c.onPrimaryContainer, fontWeight = FontWeight.Medium)
            Glyph(R.drawable.mint_chevron_right, tint = c.onPrimaryContainer, size = 14)
        }
    } else {
        Box(action.semantics { contentDescription = "装扮奶蛙" }, contentAlignment = Alignment.Center) {
            FrogAvatar(saved, Modifier.size(size), scene = scene)
        }
    }
    if (open) FrogEditor(saved, prefs == null, { open = false }) { look ->
        prefs?.edit()?.putString(journal.owner, look.encode())?.apply()
        saved = look
        open = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FrogEditor(initial: FrogLook, guest: Boolean, close: () -> Unit, save: (FrogLook) -> Unit) {
    val c = MaterialTheme.colorScheme
    val height = LocalConfiguration.current.screenHeightDp
    var draft by remember { mutableStateOf(initial) }
    val description = if (draft.style != FrogStyle.Classic) "${draft.style.label} · ${decorations[draft.decoration]}"
        else listOf(colors[draft.color], faces[draft.face], outfits[draft.outfit],
        accessories[draft.accessory].takeUnless { draft.accessory == 0 }).filterNotNull().joinToString(" · ")
    ModalBottomSheet(onDismissRequest = close, containerColor = c.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(close) { Text("取消") }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text("装扮奶蛙", fontWeight = FontWeight.Bold, fontSize = 19.sp)
                }
                Button({ save(draft) }, Modifier.mintPress()) { Text("保存") }
            }
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(c.primaryContainer,
                c.primaryContainer.copy(alpha = .35f))), RoundedCornerShape(24.dp)).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                FrogAvatar(draft, Modifier.size((height / 5).coerceIn(52, 160).dp)
                    .semantics { contentDescription = "奶蛙预览，$description" })
                if (height >= 480) {
                    Text(description, fontWeight = FontWeight.SemiBold, color = c.onPrimaryContainer, fontSize = 14.sp)
                    Text("点一点，和奶蛙打个招呼", fontSize = 12.sp, color = c.onSurfaceVariant)
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FrogOptions("形象", FrogStyle.entries.map { it.label }, draft.style.ordinal) {
                    draft = draft.copy(style = FrogStyle.entries[it])
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton({
                        draft = if (draft.style != FrogStyle.Classic) draft.decorate(0)
                            else draft.copy(color = 0, face = 0, outfit = 0, accessory = 0)
                    }) { Text("恢复默认") }
                    FilledTonalButton({
                        draft = if (draft.style != FrogStyle.Classic) draft.decorate((decorations.indices - draft.decoration).random())
                        else draft.copy(color = colors.indices.random(), face = faces.indices.random(),
                            outfit = outfits.indices.random(), accessory = accessories.indices.random())
                    }) {
                        Glyph(R.drawable.mint_sparkles, size = 17)
                        Spacer(Modifier.width(6.dp))
                        Text("随机搭配")
                    }
                }
                if (draft.style != FrogStyle.Classic) {
                    FrogOptions("点缀", decorations, draft.decoration) { draft = draft.decorate(it) }
                } else {
                    FrogOptions("颜色", colors, draft.color, swatches) { draft = draft.copy(color = it) }
                    FrogOptions("表情", faces, draft.face) { draft = draft.copy(face = it) }
                    FrogOptions("服装", outfits, draft.outfit) { draft = draft.copy(outfit = it) }
                    FrogOptions("配件", accessories, draft.accessory) { draft = draft.copy(accessory = it) }
                }
                Text(if (guest) "退出体验后恢复默认装扮。" else "装扮仅保存在本机当前账号。",
                    color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun FrogOptions(label: String, names: List<String>, selected: Int,
                        palette: List<Color>? = null, select: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = c.onSurface, fontWeight = FontWeight.SemiBold)
        FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            names.forEachIndexed { index, name ->
                val checked = selected == index
                val shape = RoundedCornerShape(14.dp)
                Row(Modifier.heightIn(min = 44.dp).clip(shape)
                    .background(if (checked) c.primaryContainer else c.background)
                    .border(if (checked) 1.5.dp else 1.dp, if (checked) c.primary else c.outlineVariant, shape)
                    .selectable(checked, role = Role.RadioButton, onClick = { select(index) })
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (palette != null) Box(Modifier.size(20.dp).background(palette[index], CircleShape)
                        .border(1.dp, c.onSurface.copy(alpha = .12f), CircleShape), contentAlignment = Alignment.Center) {
                        if (checked) Glyph(R.drawable.mint_check, tint = Color(0xFF0E2731), size = 15)
                    }
                    Text(name, color = if (checked) c.onPrimaryContainer else c.onSurface,
                        fontSize = 14.sp, fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}
