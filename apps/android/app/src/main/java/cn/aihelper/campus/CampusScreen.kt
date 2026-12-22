package cn.aihelper.campus

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

val Teal = Color(0xff006958)
private val Ink = Color(0xff132f34)
private val Paper = Color(0xfff3f6f5)
private val Muted = Color(0xff53686b)
private val Mint = Color(0xffd2f3e7)
private val dateFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CampusScreen(model: CampusModel, host: String, allowed: Boolean, asked: Boolean,
                 onPermission: () -> Unit, onHost: (String) -> Unit) {
    var settings by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    val part = if (tab == 0) model.feed?.notices else model.feed?.lectures
    val openSettings = {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)))
    }
    val refresh = { if (allowed) model.refresh(host) else onPermission() }

    Column(Modifier.fillMaxSize().background(Paper).systemBarsPadding().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ImageVector.vectorResource(R.drawable.ic_app), null,
                Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)), tint = Color.Unspecified)
            Text("AIHelper", Modifier.padding(start = 10.dp).weight(1f),
                fontSize = 19.sp, color = Ink, fontWeight = FontWeight.Bold)
            TextButton(onClick = { settings = true }) {
                Text("连接设置", fontSize = 14.sp)
            }
        }
        Text("校园速览", fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Ink,
            modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
        Text("哈尔滨工业大学（威海）  ·  今日工大", fontSize = 14.sp, color = Muted)
        Row(Modifier.fillMaxWidth().padding(top = 26.dp).clip(RoundedCornerShape(16.dp))
            .background(Color(0xffe2eae7)).padding(4.dp)) {
            listOf("通知公告", "学术讲座").forEachIndexed { index, label ->
                val active = index == tab
                Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                    .background(if (active) Ink else Color.Transparent)
                    .clickable { tab = index }.padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center) {
                    Text(label, color = if (active) Color.White else Muted,
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        val updated = part?.last_success?.let {
            runCatching { dateFormat.format(Instant.parse(it)) }.getOrNull()
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val state = when {
                !allowed -> "等待局域网权限"
                model.problem != null -> "未连接电脑"
                part?.status == "disabled" -> "来源未启用"
                updated != null -> "上次更新  $updated"
                else -> "等待首次更新"
            }
            Box(Modifier.size(7.dp).background(if (updated != null) Teal else Color(0xffaf7530), CircleShape))
            Text(state, Modifier.padding(start = 8.dp).weight(1f), color = Muted, fontSize = 13.sp)
            TextButton(onClick = refresh, enabled = !model.loading && allowed) { Text("刷新") }
        }

        PullToRefreshBox(isRefreshing = model.loading, onRefresh = refresh, modifier = Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 20.dp)) {
                when {
                    !allowed -> item {
                        Info("连接你的电脑", "允许访问本地网络后，手机就能从电脑读取校园信息。") {
                            Button(onClick = onPermission) { Text("允许局域网访问") }
                            if (asked) TextButton(onClick = openSettings) { Text("前往系统设置") }
                        }
                    }
                    model.problem != null -> item {
                        Info("暂时无法连接", model.problem.orEmpty()) {
                            Button(onClick = refresh) { Text("重新连接") }
                        }
                    }
                    part == null -> item { Spacer(Modifier.height(56.dp)) }
                    part.status == "disabled" -> item {
                        Info(if (tab == 0) "通知公告尚未启用" else "学术讲座尚未启用",
                            "电脑服务已连接。来源授权确认并启用后，这里将显示最新发布的信息。") {
                            TextButton(onClick = {
                                val path = if (tab == 0) "1024" else "xsjz"
                                context.startActivity(Intent(Intent.ACTION_VIEW,
                                    "https://today.hitwh.edu.cn/$path/list.htm".toUri()))
                            }) { Text("前往学校官网  ↗") }
                        }
                    }
                    else -> {
                        if (part.status == "failed") item {
                            Text("本次核实失败，请以学校原文为准。", color = Color(0xff925319))
                        }
                        if (part.items.isEmpty()) item {
                            Info("暂无可显示的信息", "稍后下拉刷新，查看最新内容。") {}
                        }
                        items(part.items, key = { it.url }) { article ->
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                .background(Color.White).clickable {
                                    if (isArticle(article.url)) context.startActivity(
                                        Intent(Intent.ACTION_VIEW, article.url.toUri()))
                                }.padding(20.dp)) {
                                Text(article.title, fontSize = 17.sp, lineHeight = 26.sp,
                                    fontWeight = FontWeight.SemiBold, color = Ink)
                                Row(Modifier.padding(top = 14.dp)) {
                                    Text("${article.publisher ?: "今日工大"}  ·  ${article.published_on}",
                                        Modifier.weight(1f), fontSize = 13.sp, color = Muted)
                                    Text("原文 ↗", fontSize = 13.sp, color = Teal)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (settings) {
        var input by rememberSaveable { mutableStateOf(host) }
        AlertDialog(onDismissRequest = { settings = false }, title = { Text("电脑连接") },
            text = {
                Column {
                    Text("填写电脑的局域网 IPv4 地址。通过 USB 调试时使用 127.0.0.1。", color = Muted)
                    OutlinedTextField(value = input, onValueChange = { input = it.trim() },
                        label = { Text("电脑地址") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.padding(vertical = 12.dp))
                    Text("HTTPS  ·  端口 8443", color = Muted)
                }
            }, confirmButton = {
                Button(onClick = { settings = false; onHost(input) }, enabled = isLocalHost(input)) { Text("连接") }
            }, dismissButton = { TextButton(onClick = { settings = false }) { Text("取消") } })
    }
}

@Composable
private fun Info(title: String, message: String, action: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color.White).padding(24.dp)) {
        Box(Modifier.width(36.dp).height(5.dp).background(Mint, CircleShape))
        Text(title, Modifier.padding(top = 20.dp), fontWeight = FontWeight.Bold, fontSize = 21.sp, color = Ink)
        Text(message, Modifier.padding(top = 10.dp, bottom = 18.dp),
            fontSize = 15.sp, lineHeight = 24.sp, color = Muted)
        action()
    }
}
