package cn.youpu.campus

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class CampusPalette(val title:String,val color:Color,val light:Color,val base:Color,
                                  val action:Color,val ink:Color) {
    CORAL("珊瑚", Color(0xffd05667),Color(0xffee7b70),Color(0xfff0ecea),Color(0xffa03348),Color(0xff331e25)),
    CELADON("青瓷",Color(0xff609aa1),Color(0xff9ec8d1),Color(0xffe3e9f2),Color(0xff24636c),Color(0xff152c33)),
    MIST("雾蓝",Color(0xff6290b1),Color(0xff99a6b1),Color(0xffe3e9f2),Color(0xff325f83),Color(0xff1a293d)),
    CREAM("奶油",Color(0xffe1c2a2),Color(0xfff5e8c8),Color(0xfffefbf5),Color(0xff78502d),Color(0xff35291d))
}

internal enum class CampusMode(val title:String) { SYSTEM("跟随系统"), DAY("日间"), NIGHT("夜间") }
internal data class CampusAppearance(val palette:CampusPalette,val mode:CampusMode) {
    fun dark(system:Boolean) = mode == CampusMode.NIGHT || (mode == CampusMode.SYSTEM && system)
    fun colors(dark:Boolean):ColorScheme = with(palette) {
        val deep = lerp(ink,Color.Black,.52f)
        val primary = if (dark) lerp(color,Color.White,.45f) else action
        val background = if (dark) deep else lerp(base,Color.White,.51f)
        val surface = if (dark) lerp(deep,color,.075f) else Color.White
        val text = if (dark) lerp(base,Color.White,.62f) else ink
        val muted = if (dark) lerp(base,color,.25f) else lerp(ink,Color.White,.09f)
        val selected = if (dark) lerp(surface,color,.18f) else lerp(Color.White,light,.36f)
        val variant = if (dark) lerp(surface,color,.10f) else lerp(base,light,.12f)
        val onAction = if (dark) deep else Color.White
        return (if (dark) darkColorScheme() else lightColorScheme()).copy(
            primary=primary,onPrimary=onAction,primaryContainer=selected,onPrimaryContainer=text,
            secondary=primary,onSecondary=onAction,secondaryContainer=variant,onSecondaryContainer=text,
            tertiary=if (dark) Color(0xffffbe86) else Color(0xff884016),
            onTertiary=onAction,tertiaryContainer=if (dark) Color(0xff533221) else Color(0xffffebdc),
            onTertiaryContainer=text, background=background,onBackground=text,surface=surface,onSurface=text,
            surfaceVariant=variant,onSurfaceVariant=muted,surfaceTint=Color.Transparent,
            surfaceContainerLowest=background,surfaceContainerLow=surface,surfaceContainer=surface,
            surfaceContainerHigh=lerp(surface,variant,.46f),surfaceContainerHighest=variant,
            outline=lerp(text,background,.33f),outlineVariant=lerp(surface,text,if(dark) .06f else .77f),
            inverseSurface=text,inverseOnSurface=background,inversePrimary=if(dark) action else light)
    }
}

private fun Context.appearanceFile(owner:String) = getSharedPreferences("campus-look-$owner",Context.MODE_PRIVATE)
private fun SharedPreferences.look() = CampusAppearance(
    CampusPalette.entries.firstOrNull { it.name == getString("palette",null) } ?: CampusPalette.CELADON,
    CampusMode.entries.firstOrNull { it.name == getString("mode",null) } ?: CampusMode.SYSTEM)

internal fun Context.campusColors(owner:String): ColorScheme {
    val look = appearanceFile(owner).look()
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    return look.colors(look.dark(night))
}

internal val LocalCampusDark = staticCompositionLocalOf { false }
@Composable internal fun campusDark() = LocalCampusDark.current

@Composable
internal fun rememberAppearance(owner:String):CampusAppearance {
    val context = LocalContext.current
    val file = remember(owner,context) { context.appearanceFile(owner) }
    var value by remember(file) { mutableStateOf(file.look()) }
    DisposableEffect(file) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> value=file.look() }
        file.registerOnSharedPreferenceChangeListener(listener)
        onDispose { file.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

@Composable
internal fun AppearancePage(owner:String,back:()->Unit) {
    val prefs = LocalContext.current.appearanceFile(owner)
    val selected = rememberAppearance(owner)
    val c = MaterialTheme.colorScheme
    AgentPage("外观与主题",back) {
        Text("明暗模式",style=MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            CampusMode.entries.forEach { mode ->
                FilterChip(mode==selected.mode, { prefs.edit().putString("mode",mode.name).apply() },
                    { Text(mode.title) },shape=CircleShape)
            }
        }
        Text("主题色",style=MaterialTheme.typography.titleMedium)
        CampusPalette.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                pair.forEach { palette ->
                    val chosen=palette==selected.palette
                    val colors=CampusAppearance(palette,selected.mode).colors(campusDark())
                    val shape=RoundedCornerShape(21.dp)
                    Column(Modifier.weight(1f).clip(shape).background(colors.surface)
                        .border(if(chosen)2.dp else 1.dp,if(chosen)colors.primary else c.outlineVariant,shape)
                        .mintPress().clickable(role=Role.RadioButton,onClickLabel="使用"+palette.title) {
                            prefs.edit().putString("palette",palette.name).apply()
                        }.padding(12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        val glow = palette.color.copy(alpha=if(palette==CampusPalette.CORAL) .5f else .68f)
                        Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(glow,colors.background)),
                            RoundedCornerShape(14.dp)).padding(10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.fillMaxWidth(.53f).height(7.dp).background(colors.onSurface.copy(alpha=.7f),CircleShape))
                            Box(Modifier.fillMaxWidth().height(32.dp).background(colors.surface.copy(alpha=.92f),RoundedCornerShape(9.dp)))
                            Box(Modifier.fillMaxWidth(.74f).height(16.dp).align(Alignment.End).background(colors.primary, CircleShape))
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(palette.title,Modifier.weight(1f),color=colors.onSurface,style=MaterialTheme.typography.titleMedium)
                            if(chosen) Glyph(R.drawable.mint_check,"已选",tint=colors.primary)
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                            listOf(palette.color,palette.light,palette.base).forEach {
                                Box(Modifier.size(18.dp).background(it,CircleShape).border(1.dp,c.outlineVariant,CircleShape))
                            }
                        }
                    }
                }
            }
        }
        AgentCaption("点击卡片立即切换，仅保存在本机。")
    }
}
