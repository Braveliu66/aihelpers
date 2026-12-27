package cn.youpu.campus

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

@Composable
internal fun AgentWorkSettings() {
    val state by AgentWork.state.collectAsState()
    Text("本机同时处理的子任务上限")
    LibraryTabs((1..4).associate { it.toString() to "$it 个" },state.limit.toString()) {
        AgentWork.resize(it.toInt())
    }
    AgentCaption("执行中 ${state.running} · 等待中 ${state.waiting} · 当前上限 ${state.effective}")
    AgentCaption(if (state.constrained) "设备资源紧张或已开启省电。暂缓后台分析，已开始的任务会继续完成。"
        else "本机各账号共用，默认 2 个。前台和紧迫请求优先，设备发热、内存紧张或省电时降至 1 个。")
}
