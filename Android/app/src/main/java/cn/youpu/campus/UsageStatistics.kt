package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
internal fun UsageStatistics(owner: String, range: StatRange) {
    if (owner==GUEST) {
        StatCard("使用情况") { StatHint("访客和预览模式不记录使用情况，登录后可自行开启。") }
        return
    }
    val context=LocalContext.current
    val meter=remember(owner) { UsageMeter.get(context,owner) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val since=meter.since?.let(LocalDate::parse)
    StatCard("本机使用统计") {
        StatHint("只汇总问小懂在前台获得焦点的时间、打开次数和各功能访问次数。按账号保存在这台设备上，不记录页面内容，不上传，不读取其他 App。")
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text(if (meter.enabled) "正在记录" else "记录已关闭",Modifier.weight(1f))
            Switch(meter.enabled,meter::enable,enabled=!working)
        }
        if (since!=null) {
            StatHint("自 $since 起 · 暂停后保留历史，暂停期间不补记")
            TextButton({ confirm=true },enabled=!working) { Text("关闭并清除本机使用记录") }
        }
        if (meter.failed || error) StatHint("本机使用记录读写失败，数据可能不完整。")
    }
    if (confirm) AlertDialog(onDismissRequest={ confirm=false },title={ Text("清除使用记录？") },
        text={ Text("将停止记录并移除当前账号在这台设备上的全部使用统计。专注和其他学习记录会保留。") },
        dismissButton={ TextButton({ confirm=false }) { Text("取消") } },
        confirmButton={ TextButton({
            confirm=false
            working=true
            scope.launch {
                try { meter.clear(); error=false }
                catch (_: android.database.SQLException) { error=true }
                finally { working=false }
            }
        }) { Text("确认清除") } })
    if(since==null) return
    if (range.last<since) { StatHint("该时间段尚未开启记录。"); return }
    val window=StatRange(maxOf(range.first,since),range.last)
    val before=window.previous()
    var rows by remember(window,meter.enabled) { mutableStateOf<List<UsageHour>?>(null) }
    LaunchedEffect(window,meter.enabled,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                try {
                    rows=meter.read(StatRange(before.first,window.last))
                    error=false
                } catch (_: android.database.SQLException) {
                    error=true
                    break
                }
                if(!meter.enabled || window.last < LocalDate.now()) break
                delay(60_000L)
            } while (true)
        }
    }
    val readings=rows ?: return
    val values=readings.filter { it.day in window }
    val ms=values.sumOf { it.ms }
    val byDay=values.groupBy { it.day }
    val byPage=values.groupBy { it.page }
    val comparison=if (before.first>=since)
        "前 ${before.days} 天 · "+durationText(readings.filter { it.day in before }.sumOf { it.ms })
    else "对比期记录不足"
    StatHeadline("前台使用",durationText(ms),comparison,listOf("日均" to durationText(ms/window.days),
        "启动与返回" to "${values.sumOf { it.opens }} 次","功能访问" to "${values.sumOf { it.visits }} 次"))
    if(window!=range) StatHint("仅统计 ${window.first} 至 ${window.last}，日均按这段时间的自然日计算。")
    if (values.isEmpty()) { StatHint("该时段没有使用记录。"); return }
    StatChart("使用趋势",window.chartDuration { byDay[it].orEmpty().sumOf { row -> row.ms } })
    val time=byPage.map { (name,items) -> name to items.sumOf { it.ms } }.sortedByDescending { it.second }
    if (ms>0) StatCard("功能时长占比") {
        var selected by remember(time.map { it.first }) { mutableStateOf(time.first().first) }
        val amount=byPage[selected].orEmpty().sumOf { it.ms }
        StatRing(selected,durationText(amount),amount.toFloat()/ms)
        StatsTabs(time.map { it.first },selected) { selected=it }
    }
    StatRanking("使用时长",time,::durationText)
    StatRanking("访问频次",byPage.map { (name,items) -> name to items.sumOf { it.visits.toLong() } }
        .sortedByDescending { it.second }) { "$it 次" }
    val heat=values.groupBy { it.hour*7+it.day.dayOfWeek.value-1 }
    StatHeatmap("使用时段",List(24*7) { i ->
        val duration=heat[i].orEmpty().sumOf { it.ms }
        StatPoint("周${"一二三四五六日"[i%7]} · ${i/7} 时",duration.toDouble(),durationText(duration))
    },7,legend="横向 0–23 时，纵向周一至周日 · 颜色越深，使用越久")
}
