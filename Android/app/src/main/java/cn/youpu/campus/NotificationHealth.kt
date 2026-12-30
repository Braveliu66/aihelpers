package cn.youpu.campus

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun GuestNotificationTest(app:Application,fromTest:Boolean) {
    val context=LocalContext.current
    var result by remember { mutableStateOf("") }
    var sample by remember { mutableStateOf(fromTest) }
    var detail by remember { mutableStateOf(false) }
    Spacer(Modifier.height(12.dp))
    OutlinedButton({
        result=testAlert(app,GUEST)
        sample=true
    }) { Text("测试系统通知") }
    if(result.isNotBlank()) {
        AgentCaption(result)
        if(!app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            TextButton({ context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,app.packageName)) }) { Text("打开系统通知设置") }
        }
    }
    if(sample) {
        Spacer(Modifier.height(12.dp))
        ServiceNoticeCard("服务器升级","通知样式示例，不代表实际维护安排。","仅本机测试",{ detail=true }) { sample=false }
        if(detail) AlertDialog(onDismissRequest={ detail=false },title={Text("服务公告示例")},
            text={Text("这里会显示管理员发布的维护时间、影响范围和恢复安排。这条示例仅在本机展示。")},
            confirmButton={ TextButton({detail=false}) {Text("知道了")} })
    }
}

internal fun shouldOfferNotifications(seen:Boolean, allowed:Boolean, installed:Long, updated:Long) =
    !seen && !allowed && installed == updated

@Composable
internal fun FirstNotificationPrompt(app:Application) {
    val prefs=remember { app.getSharedPreferences("first-use",Application.MODE_PRIVATE) }
    var prompt by rememberSaveable {
        val pkg=app.packageManager.getPackageInfo(app.packageName,0)
        val allowed=app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        mutableStateOf(shouldOfferNotifications(prefs.getBoolean("notifications",false),allowed,
            pkg.firstInstallTime,pkg.lastUpdateTime))
    }
    LaunchedEffect(Unit) {
        if(!prefs.contains("notifications")) prefs.edit().putBoolean("notifications",true).apply()
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val context=LocalContext.current
    if(prompt) AlertDialog(onDismissRequest={ prompt=false },title={ Text("开启通知？") },
        text={ Text("及时收到新消息和日程提醒。你也可以稍后在通知设置中开启。") },
        confirmButton={ TextButton({
            prompt=false
            if(Build.VERSION.SDK_INT>=33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,app.packageName))
        }) { Text("开启通知") } },
        dismissButton={ TextButton({ prompt=false }) { Text("暂不开启") } })
}

@Composable
internal fun NotificationHealth(app:Application,owner:String,revision:Int,permitted:Boolean,
                                requestPermission:()->Unit,refresh:()->Unit) {
    val context=LocalContext.current
    val prefs=remember(owner){MessagePrefs(app,owner)}
    val data=prefs.data
    val manager=app.getSystemService(NotificationManager::class.java)
    val scheduled by produceState<Boolean?>(null,owner,revision) {
        value=withContext(Dispatchers.IO) {
            runCatching { WorkManager.getInstance(app).getWorkInfosForUniqueWork(inboxWorkName(owner)).get()
                .any { !it.state.isFinished } }.getOrNull()
        }
    }
    val connected=remember(revision) {
        val cm=app.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)==true
    }
    val stamp=remember { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
    fun time(key:String)=data.getLong(key,0L).takeIf {it>0}?.let {stamp.format(Instant.ofEpochMilli(it))} ?: "暂无记录"
    var result by remember(owner){ mutableStateOf("") }
    @Composable fun line(label:String,value:String) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
            Text(value,color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
        }
    }
    AgentGroup {
        Text("提醒检查",style=MaterialTheme.typography.titleMedium)
        line("当前网络",if(connected) "已连接" else "未连接")
        line("后台检查任务",when(scheduled) {true->"已登记"; false->"未登记"; null->"检查中"})
        line("最近成功检查",time("lastCheck"))
        line("最近后台检查",time("lastBackground"))
        line("应用免打扰",if(prefs.silent()) "生效中" else "未生效")
        if(manager.currentInterruptionFilter!=NotificationManager.INTERRUPTION_FILTER_ALL)
            AgentCaption("系统勿扰模式可能影响声音和振动。")
        val types=listOf("teams","friend","market","system","course","exam","task")
        val disabled=types.filterNot { prefs.enabled(it) }
        line("聊天提醒",if(disabled.none { it in types.take(3) }) "已开启" else "部分未开启")
        if(disabled.isNotEmpty()) AgentCaption("尚未开启 · "+disabled.joinToString("、"){messageTypes[it].orEmpty()})
        for ((type,label) in messageTypes) {
            val channel=manager.getNotificationChannel(alertChannel(type)) ?: continue
            if(channel.importance!=NotificationManager.IMPORTANCE_NONE) continue
            TextButton({ context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE,app.packageName).putExtra(Settings.EXTRA_CHANNEL_ID,channel.id)) }) {
                Text("$label · 系统频道已关闭，前往设置")
            }
        }
        AgentCaption("推荐聊天、系统、课程、考试和待办。保留手动关闭的分类。课程提醒还需要填写节次作息。")
        Button({
            val edit=data.edit()
            types.forEach { type ->
                if(!data.contains("on-$type")) edit.putBoolean("on-$type",true)
                manager.ensureAlertChannel(type)
            }
            edit.apply()
            if(!permitted && Build.VERSION.SDK_INT>=33) requestPermission()
            refresh()
            result="已保存推荐设置，手动关闭的分类可在下方单独开启。"
        },Modifier.fillMaxWidth()) { Text("一键开启推荐提醒") }
        OutlinedButton({result=testAlert(app,owner)},Modifier.fillMaxWidth()) { Text("发送测试通知") }
        if(result.isNotBlank()) AgentCaption(result)
        var preview by remember(owner) { mutableStateOf(data.getBoolean("preview",true)) }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("解锁后显示消息摘要",Modifier.weight(1f))
            Switch(preview,{ enabled ->
                preview=enabled
                data.edit().putBoolean("preview",enabled).apply()
                if(!enabled) manager.activeNotifications.filter { it.tag==owner && it.id>=1000 }
                    .forEach { manager.cancel(owner,it.id) }
            })
        }
        AgentCaption("锁屏请在系统里选择隐藏敏感内容。后台约每 15 分钟检查一次，省电模式可能延迟。")
    }
}
