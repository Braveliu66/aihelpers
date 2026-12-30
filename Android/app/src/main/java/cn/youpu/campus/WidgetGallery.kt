package cn.youpu.campus

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.LocalDate

@Composable
internal fun ObserveCampusWidgets(model: CampusModel, journal: JournalSession, open: (String) -> Unit) {
    val link = (LocalActivity.current as? MainActivity)?.widgetLink
    val app = model.getApplication<Application>()
    val owner = journal.owner
    var create by remember(owner) { mutableStateOf(false) }
    LaunchedEffect(owner,link?.value) {
        val (target,destination) = link?.value ?: return@LaunchedEffect
        link.value = null
        if (target != owner || !app.currentMessages(owner)) return@LaunchedEffect
        if (destination == "新增待办") create = true else open(destination)
    }
    if (create) TaskEditor(journal,LocalDate.now()) { create = false }
    if (owner == GUEST || owner == previewOwner) return
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(owner,colors) {
        app.refreshCampusWidgets()
        val focus = FocusStore.get(app)
        if (focus.view.value?.owner == owner) focus.submit()
    }
    LaunchedEffect(journal.version,model.academicRevision,model.academics.homeRevision,model.weeks) {
        delay(250)
        app.refreshCampusWidgets()
    }
    LaunchedEffect(journal) {
        val initial = widgetWrites.value
        widgetWrites.collect { if (it != initial) journal.syncedTasks() }
    }
    DisposableEffect(owner) {
        val bells = app.getSharedPreferences("class-times-$owner",Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("slot") == true) app.refreshCampusWidgets()
        }
        bells.registerOnSharedPreferenceChangeListener(listener)
        onDispose { bells.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}

@Composable
internal fun WidgetGallery(owner: String, back: () -> Unit) {
    BackHandler(onBack=back)
    val app = LocalContext.current.applicationContext as Application
    val manager = remember { AppWidgetManager.getInstance(app) }
    val prefs = remember(owner) { app.widgetPrefs(owner) }
    val colors = MaterialTheme.colorScheme
    fun pin(provider: Class<out AppWidgetProvider>) {
        val requested = manager.isRequestPinAppWidgetSupported &&
            manager.requestPinAppWidget(ComponentName(app,provider),null,null)
        if (!requested) Toast.makeText(app,"请长按手机桌面空白处，在小组件中选择「问小懂」。",Toast.LENGTH_LONG).show()
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        MintTopBar("桌面组件",back)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("示例预览 · 实际内容来自本机，尺寸随桌面调整。",style=MaterialTheme.typography.bodyMedium)
            if (owner == GUEST || owner == previewOwner) Text("登录后可使用校园组件。番茄专注支持访客使用。")
            else StatCard("桌面上显示") {
                for ((key,label) in listOf("courseNames" to "课程和考试名称","places" to "教室与考场","titles" to "待办标题")) {
                    var enabled by remember(owner,key) { mutableStateOf(prefs.getBoolean(key,true)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label,Modifier.weight(1f))
                        Switch(enabled,{
                            enabled = it
                            prefs.edit().putBoolean(key,it).apply()
                            app.refreshCampusWidgets()
                        })
                    }
                }
                StatHint("未设置上课时间时显示节次。可在通知设置中填写作息。")
            }
            for (item in WidgetKind.entries) {
                val (headline,detail) = when (item) {
                    WidgetKind.NEXT -> "高等数学" to "10:00 – 11:40  ·  H302"
                    WidgetKind.CLASSES -> "08:00   大学英语" to "10:00   高等数学     H302"
                    WidgetKind.TASKS -> "○   完成物理实验报告" to "○   准备小组展示    16:00"
                    WidgetKind.EXAM -> "还有 6 天" to "大学物理  ·  9:00"
                    WidgetKind.TODAY -> "3 节课    4 项待办" to "下一项    10:00  高等数学"
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f).background(Brush.linearGradient(listOf(colors.surface,colors.primaryContainer)),
                        RoundedCornerShape(22.dp)).padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text(item.title,color=colors.primary,style=MaterialTheme.typography.labelLarge)
                        Text(headline,style=MaterialTheme.typography.titleLarge)
                        StatHint(detail)
                    }
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        val size = when (item) {
                            WidgetKind.NEXT -> "2 × 2"
                            WidgetKind.EXAM -> "2 × 2 起"
                            else -> "4 × 2 起"
                        }
                        StatHint(size)
                        FilledTonalButton({ pin(item.provider) }, enabled=owner != GUEST && owner != previewOwner) { Text("添加") }
                    }
                }
            }
            StatCard("番茄专注") {
                Text("25:00",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold,color=colors.primary)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    for ((title,provider) in listOf("方形" to FocusSmall::class.java,"横条" to FocusStrip::class.java,"海岸" to FocusWide::class.java)) {
                        FilledTonalButton({ pin(provider) }) { Text("添加$title") }
                    }
                }
            }
        }
    }
}
