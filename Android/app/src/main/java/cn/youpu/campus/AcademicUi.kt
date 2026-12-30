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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val lightTones = listOf(
    0xFFD9F4F5 to 0xFF005E70, 0xFFDFEEFE to 0xFF315B89, 0xFFEDE7FC to 0xFF60518F,
    0xFFFFEED6 to 0xFF83531D, 0xFFFBE4EB to 0xFF924663, 0xFFE8F2D9 to 0xFF4B6925
)
private val darkTones = listOf(
    0xFF164650 to 0xFF85CED1, 0xFF223952 to 0xFFB4D7FD, 0xFF35304E to 0xFFD3C6FC,
    0xFF453622 to 0xFFF7D29E, 0xFF4C2D3B to 0xFFFFBFD9, 0xFF303D24 to 0xFFD3ECAA
)

@Composable
internal fun academicTone(index: Int): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    val palette = if (campusDark()) darkTones else lightTones
    val tone = palette[Math.floorMod(index, palette.size)]
    // 保留课程之间的色相差异，并让底色与当前主题一致。
    return lerp(Color(tone.first), colors.primaryContainer, .30f) to lerp(Color(tone.second), colors.onSurface, .20f)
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
    val shape = RoundedCornerShape(24.dp)
    BasicTextField(value, change, Modifier.fillMaxWidth().clip(shape)
        .background(colors.surface.copy(alpha = .9f)).border(1.dp, colors.onSurface.copy(alpha = .08f), shape)
        .semantics { contentDescription = hint },
        singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary)) { field ->
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.mint_search, tint = colors.onSurfaceVariant, size = 17)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Text(hint, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                field()
            }
            if (value.isNotEmpty()) IconButton({ change("") }) {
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
