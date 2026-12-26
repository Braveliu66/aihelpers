package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun AgentPage(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .safeDrawingPadding().imePadding().mintEnter(title),horizontalAlignment = Alignment.CenterHorizontally) {
        MintTopBar(title,back)
        Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().weight(1f)
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(top = 8.dp,bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),content = content)
    }
}

@Composable
internal fun AgentGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface)
        .padding(horizontal = 16.dp,vertical = 10.dp),verticalArrangement = Arrangement.spacedBy(6.dp),content = content)
}

@Composable
internal fun AgentCaption(text: String) {
    Text(text,color = MaterialTheme.colorScheme.onSurfaceVariant,fontSize = 14.sp,lineHeight = 21.sp)
}

@Composable
internal fun LibrarySearch(query: String, hint: String, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    BasicTextField(query,change,Modifier.fillMaxWidth(),singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })) { inner ->
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp)
            .background(colors.onSurface.copy(alpha = .055f),RoundedCornerShape(14.dp)).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.mint_search,tint = colors.onSurfaceVariant,size = 18)
            Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                if (query.isEmpty()) Text(hint,color = colors.onSurfaceVariant,fontSize = 15.sp)
                inner()
            }
            if (query.isNotEmpty()) IconButton({ change("") }) {
                Glyph(R.drawable.mint_x,"清空",colors.onSurfaceVariant,16)
            }
        }
    }
}

@Composable
internal fun LibraryTabs(options: Map<String,String>, current: String, choose: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val long = options.size > 3
    Row(Modifier.fillMaxWidth().selectableGroup()
        .background(colors.onSurface.copy(alpha = .06f),RoundedCornerShape(15.dp)).padding(3.dp)
        .then(if (long) Modifier.horizontalScroll(rememberScrollState()) else Modifier)) {
        options.forEach { (key,label) ->
            val active = current == key
            Box((if (long) Modifier else Modifier.weight(1f)).heightIn(min = 38.dp)
                .clip(RoundedCornerShape(12.dp)).background(if (active) colors.surface else Color.Transparent)
                .selectable(active,role = Role.Tab) { choose(key) }
                .padding(horizontal = if (long) 12.dp else 4.dp,vertical = 6.dp),contentAlignment = Alignment.Center) {
                Text(label,fontSize = 14.sp,fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) colors.primary else colors.onSurfaceVariant)
            }
        }
    }
}
