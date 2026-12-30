package cn.youpu.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

@Composable
internal fun ColumnScope.ResourceScreen(token: String, denied: suspend (Int) -> Unit) {
    var snapshot by remember { mutableStateOf<ResourceSnapshot?>(null) }
    var problem by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    val refresh = remember { Channel<Unit>() }
    // 手动刷新只唤醒正在等待的任务，慢请求期间不排队。页面离开组合即停止轮询。
    LaunchedEffect(token) {
        while (isActive) {
            loading=true
            problem=""
            try {
                snapshot=ResourceSnapshot(request("resources",token))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                snapshot=null
                when (val status = (e as? ResponseError)?.status) {
                    401, 403 -> { denied(status); return@LaunchedEffect }
                    404 -> problem="当前服务器版本暂不支持资源查看。"
                    else -> problem="暂时无法获取服务器资源，请稍后刷新。"
                }
            } finally { loading=false }
            withTimeoutOrNull(15_000) { refresh.receive() }
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("每 15 秒自动刷新", Modifier.weight(1f), style=MaterialTheme.typography.bodySmall)
        TextButton({ refresh.trySend(Unit) },enabled=!loading) {
            Text(if (loading) "刷新中…" else "刷新")
        }
    }
    if (problem.isNotEmpty()) Text(problem, color=MaterialTheme.colorScheme.error)
    val current=snapshot ?: return
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom=16.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Surface(Modifier.fillMaxWidth(),color=Ink,shape=RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(if (current.container) "Docker Linux 环境" else "服务器主机",
                    color=Mint,fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleMedium)
                Text("采样时间  ${current.sampledAt}（北京时间）",color=Mint,style=MaterialTheme.typography.bodySmall)
                if (current.container) Text("CPU 和内存为 Docker 可见的系统用量，不代表容器限额或整台电脑的用量。",
                    color=Mint,style=MaterialTheme.typography.bodySmall)
            }
        }
        Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Meter("CPU",current.cpu)
                Meter("内存",current.memory?.percent,current.memory?.label)
                Meter("服务所在磁盘",current.disk?.percent,current.disk?.label)
            }
        }
        Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Reading("API 进程内存",current.apiMemory)
                Reading("API 运行时长",current.uptime)
                Reading("数据库连接池",current.pool)
            }
        }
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
