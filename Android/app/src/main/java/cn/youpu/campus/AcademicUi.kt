package cn.youpu.campus

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val lightTones = listOf(
    0xFFD8F4EA to 0xFF12624F, 0xFFDFEEFE to 0xFF315B89, 0xFFEDE7FC to 0xFF60518F,
    0xFFFFEED6 to 0xFF83531D, 0xFFFBE4EB to 0xFF924663, 0xFFE8F2D9 to 0xFF4B6925
)
private val darkTones = listOf(
    0xFF193F36 to 0xFFA8E6D2, 0xFF223952 to 0xFFB4D7FD, 0xFF35304E to 0xFFD3C6FC,
    0xFF453622 to 0xFFF7D29E, 0xFF4C2D3B to 0xFFFFBFD9, 0xFF303D24 to 0xFFD3ECAA
)

@Composable
internal fun academicTone(index: Int): Pair<Color, Color> {
    val palette = if (MaterialTheme.colorScheme.surface.luminance() < .5f) darkTones else lightTones
    val tone = palette[Math.floorMod(index, palette.size)]
    return Color(tone.first) to Color(tone.second)
}

@Composable
internal fun AcademicIcon(icon: Int, index: Int) {
    val (bg, tint) = academicTone(index)
    Box(Modifier.size(40.dp).background(bg, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Glyph(icon, tint = tint)
    }
}

@Composable
internal fun AcademicSearch(value: String, hint: String, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BasicTextField(value, change, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(colors.onSurface.copy(alpha = .06f)).semantics { contentDescription = hint },
        singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary)) { field ->
        Row(Modifier.heightIn(min = 42.dp).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.mint_search, tint = colors.onSurfaceVariant, size = 17)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Text(hint, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                field()
            }
            if (value.isNotEmpty()) IconButton({ change("") }, Modifier.size(36.dp)) {
                Glyph(R.drawable.mint_x, "清空", colors.onSurfaceVariant, 17)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AcademicSheet(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                IconButton(close) { Glyph(R.drawable.mint_x, "关闭", MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            body()
            Spacer(Modifier.height(20.dp))
        }
    }
}
