package cn.youpu.campus

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun InterventionSettings(state: InsightState, saving: Boolean, update: ((InsightState) -> Unit) -> Unit) {
    val policy = state.intervention
    val busy = policy.busyUntil > homeClock().atZone(beijing).toInstant()
    Text("强提醒时机",style=MaterialTheme.typography.titleMedium)
    AgentGroup {
        if (busy) {
            val until = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(policy.busyUntil)
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("忙碌至 $until",Modifier.weight(1f))
                TextButton({ update { it.busyUntil(Instant.EPOCH) } },enabled=!saving) { Text("提前结束") }
            }
        } else Text("我现在忙")
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for (minutes in listOf(15,30,60,120)) {
                OutlinedButton({ update { it.busyUntil(Instant.now().plusSeconds(minutes * 60L)) } },enabled=!saving) {
                    Text(if (minutes < 60) "$minutes 分钟" else "${minutes/60} 小时")
                }
            }
        }
        AgentCaption("从现在起推迟主动通知。到期后重新核对，过期、已忽略或已提醒的风险不再发。手动提醒照常。")
        HorizontalDivider()
        Text("辅助信号 · 按需开启")
        AgentCaption("仅在强提醒需要判断时机时读取，不保存或上传，不推断分心。已选信号无法核实时只显示应用内建议。关闭开关即停止读取，系统权限可在手机设置中撤回。")
        for (signal in InterventionSignal.entries) key(signal) {
            TimingSwitch(signal,signal in policy.signals,saving) { enabled ->
                update { it.allowTiming(signal,enabled) }
            }
        }
    }
}

@Composable
private fun TimingSwitch(signal: InterventionSignal, selected: Boolean, saving: Boolean, change: (Boolean) -> Unit) {
    val context = LocalContext.current
    val supported = remember(context,signal) { signal.supported(context) }
    var granted by remember { mutableStateOf(false) }
    LifecycleResumeEffect(signal) {
        granted = signal.granted(context)
        onPauseOrDispose { }
    }
    val (title,detail) = when (signal) {
        InterventionSignal.Calendar -> "系统日历忙闲" to "仅读当前日程是否占用，不读标题、地点或备注。"
        InterventionSignal.Usage -> "近期应用使用" to if (supported)
            "在系统中允许「使用情况访问」。只看最近一分钟有无打开应用或交互，不读应用名称或内容。"
            else "当前系统不支持按事件类型筛选，需 Android 15 或更高版本。"
        InterventionSignal.Activity -> "近期步行活动" to if (supported)
            "仅前台短暂核对最近一分钟的步伐时间，不读步数。后台或无读数时只在应用内提示。"
            else "设备没有可用的计步传感器。"
    }
    fun finishPermission() {
        granted = signal.granted(context)
        if (granted) change(true)
        else Toast.makeText(context,"未获系统授权，暂不读取$title。",Toast.LENGTH_SHORT).show()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { finishPermission() }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { finishPermission() }
    fun enable() {
        if (signal.granted(context)) change(true)
        else when (signal) {
            InterventionSignal.Calendar -> permission.launch(Manifest.permission.READ_CALENDAR)
            InterventionSignal.Activity -> permission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
            InterventionSignal.Usage -> {
                val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,Uri.parse("package:${context.packageName}"))
                for (page in listOf(intent,Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) {
                    try { settings.launch(page); return }
                    catch (_: ActivityNotFoundException) { continue }
                    catch (_: SecurityException) { continue }
                }
                Toast.makeText(context,"此设备无法打开使用情况访问设置。",Toast.LENGTH_LONG).show()
            }
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end=12.dp)) {
            Text(title)
            AgentCaption(detail)
            if (selected && !granted && supported) {
                TextButton(::enable,enabled=!saving) { Text("系统权限已关闭，重新授权") }
            }
        }
        Switch(selected,{ if (it) enable() else change(false) },enabled=!saving && (supported || selected))
    }
}
