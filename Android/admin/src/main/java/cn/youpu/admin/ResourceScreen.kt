package cn.youpu.admin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

private enum class Panel(val title: String, val metrics: List<Metric>) {
    HOST("整机",listOf(Metric.HOST_CPU,Metric.HOST_MEMORY,Metric.RX,Metric.TX,Metric.READ,Metric.WRITE)),
    DOCKER("容器",listOf(Metric.DOCKER_CPU,Metric.DOCKER_MEMORY)),
    API("服务",listOf(Metric.API_CPU,Metric.API_MEMORY,Metric.POOL))
}

@Composable
internal fun ColumnScope.ResourceScreen(token: String, denied: suspend (Int) -> Unit) {
    var panel by remember { mutableStateOf(Panel.HOST) }
    var range by remember { mutableStateOf(MonitorRange.LIVE) }
    var snapshot by remember(token) { mutableStateOf<ResourceData?>(null) }
    var problem by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    val refresh = remember { Channel<Unit>() }
    // 手动刷新只唤醒正在等待的任务，慢请求期间不排队。页面离开组合即停止轮询。
    val interval = if (range==MonitorRange.LIVE) 15 else 60
    LaunchedEffect(token,range) {
        while (isActive) {
            loading=true
            problem=""
            try {
                snapshot=if (snapshot is ResourceSnapshot) ResourceSnapshot(request("resources",token))
                    else loadResources(range) { request(it,token) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                snapshot=null
                when (val status = (e as? ResponseError)?.status) {
                    401, 403 -> { denied(status); return@LaunchedEffect }
                    404 -> problem="当前服务器版本暂不支持资源查看。"
                    else -> problem="暂时无法获取服务器资源，请稍后刷新。"
                }
            } finally { loading=false }
            withTimeoutOrNull(interval*1000L) { refresh.receive() }
        }
    }
    val current=snapshot
    if (current !is ResourceSnapshot) {
        Selector(Panel.entries,panel,{it.title}) { panel=it }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("每 $interval 秒自动刷新 · 北京时间",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
        TextButton({ refresh.trySend(Unit) },enabled=!loading) {
            Text(if (loading) "刷新中…" else "刷新")
        }
    }
    if (problem.isNotEmpty()) Text(problem, color=MaterialTheme.colorScheme.error)
    if (current==null) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    key(panel) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom=16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            when (current) {
                is ResourceSnapshot -> PreviousServer(current)
                is ResourceOverview -> {
                    var metric by remember { mutableStateOf(panel.metrics.first()) }
                    Selector(MonitorRange.entries,range,{it.label}) { if (!loading) range=it }
                    if (current.range==range) ResourceChart(current,metric,panel.metrics) { metric=it }
                    else Box(Modifier.fillMaxWidth().height(232.dp),contentAlignment=Alignment.Center) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    when (panel) {
                        Panel.HOST -> HostPanel(current.host)
                        Panel.DOCKER -> DockerPanel(current)
                        Panel.API -> ApiPanel(current)
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> Selector(items: List<T>, current: T, label: (T) -> String, select: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().background(Mint,RoundedCornerShape(16.dp)).padding(3.dp)) {
        items.forEach { item ->
            val active=current==item
            Box(Modifier.weight(1f).heightIn(min=44.dp).clip(RoundedCornerShape(13.dp))
                .background(if (active) Color.White else Color.Transparent)
                .selectable(active,role=Role.Tab) { select(item) },contentAlignment=Alignment.Center) {
                Text(label(item),color=if (active) Ink else Green,style=MaterialTheme.typography.labelLarge,
                    fontWeight=if (active) FontWeight.Bold else FontWeight.Normal,textAlign=TextAlign.Center)
            }
        }
    }
}

@Composable
private fun CardReadings(title: String, note: String? = null, content: @Composable ColumnScope.()->Unit) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(title,color=Ink,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            if (note!=null) Text(note,style=MaterialTheme.typography.bodySmall)
            content()
        }
    }
}

@Composable
private fun HostPanel(host: WindowsHost?) {
    if (host==null) {
        Text("暂无整机读数，请确认 Windows 采集程序正在运行。")
        return
    }
    CardReadings("Windows 整机","采样时间  ${host.sampledAt}") {
        Meter("CPU",host.cpu)
        Meter("内存",host.memory?.percent,host.memory?.label)
        Reading("开机时长",host.uptime)
    }
    CardReadings("网络与磁盘") {
        Reading("下载",host.rx)
        Reading("上传",host.tx)
        Reading("读取",host.read)
        Reading("写入",host.write)
        host.drives.forEach { (name,usage) -> Meter(name,usage?.percent,usage?.label) }
    }
}

@Composable
private fun DockerPanel(current: ResourceOverview) {
    val at=current.containersAt
    if (at==null || current.containers.isEmpty()) {
        Text(if (at==null) "暂无容器读数，请检查 Docker 和采集程序。" else "未发现问小懂容器。")
        return
    }
    CardReadings("问小懂容器","采样时间  $at\n曲线汇总运行中的容器。CPU 按单核计算，可超过 100%。") {
        current.containers.forEach { entry ->
            HorizontalDivider(color=Mint)
            Reading(entry.name,entry.state)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                listOf("CPU" to entry.cpu,"内存" to entry.memory,"重启" to entry.restarts).forEach { (label,value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label,style=MaterialTheme.typography.bodySmall)
                        Text(value ?: "—",style=MaterialTheme.typography.bodyMedium,color=Ink,fontWeight=FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
private fun ApiPanel(current: ResourceOverview) {
    val service=current.service
    if (service==null) {
        Text("暂无问小懂服务读数。")
        return
    }
    CardReadings("问小懂服务","采样时间  ${current.sampledAt}\nCPU 按单核计算，可超过 100%。") {
        Reading("API CPU 占用",service.cpu)
        Reading("API 进程内存",service.memory)
        Reading("API 运行时长",service.uptime)
        Reading("主库连接池",service.pool)
    }
}

@Composable
private fun PreviousServer(current: ResourceSnapshot) {
    CardReadings(if (current.container) "Docker Linux 环境" else "服务器主机","采样时间  ${current.sampledAt}") {
        if (current.container) Text("当前服务器仅提供 Docker 可见的系统用量，暂不支持 Windows 整机监控和趋势图。",
            style=MaterialTheme.typography.bodySmall)
        Meter("CPU",current.cpu)
        Meter("内存",current.memory?.percent,current.memory?.label)
        Meter("服务所在磁盘",current.disk?.percent,current.disk?.label)
    }
    CardReadings("问小懂服务") {
        Reading("API 进程内存",current.apiMemory)
        Reading("API 运行时长",current.uptime)
        Reading("数据库连接池",current.pool)
    }
}

@Composable
private fun Meter(label: String, percent: Double?, amount: String? = null) {
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Reading(label,percent?.let { "%.1f%%".format(Locale.ROOT,it) })
        if (percent != null) LinearProgressIndicator(progress={ (percent/100).toFloat() },
            modifier=Modifier.fillMaxWidth(), color=Green, trackColor=Mint)
        if (amount != null) Text(amount,style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Reading(label: String, value: String?) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),color=Ink)
        Text(value ?: "暂无数据",fontWeight=FontWeight.SemiBold,color=Green)
    }
}
