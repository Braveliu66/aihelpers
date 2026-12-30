package cn.youpu.admin

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val dateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"))

private val labels = mapOf("title" to "标题","body" to "正文","nickname" to "昵称","intro" to "简介",
    "kind" to "类型","start" to "开始","end" to "结束","fields" to "组队条件","note" to "补充说明",
    "deadline" to "截止时间","capacity" to "人数","colleges" to "学院","categories" to "分类",
    "sessions" to "场次","place" to "地点","location" to "地点","description" to "说明",
    "benefits" to "认定信息","weeklyAnswer" to "本周回答","link" to "链接","url" to "网址",
    "grades" to "年级","organizer" to "主办方","contact" to "联系方式","address" to "地址",
    "amount" to "数量","unit" to "单位","condition" to "条件","name" to "名称","custom" to "自定义标题",
    "summary" to "简介","host" to "主办方","visible" to "可见范围","eligible" to "参与范围",
    "limit" to "人数上限","full" to "已满员","opens" to "开放报名","signup" to "报名链接",
    "instructions" to "报名说明","type" to "认定类型","scope" to "认定范围","label" to "项目")

private fun fields(value: Any?): String = when(value) {
    is JSONArray -> (0 until value.length()).map { fields(value.opt(it)) }.filter { it.isNotBlank() }.joinToString("\n")
    is JSONObject -> value.keys().asSequence().mapNotNull { key ->
        val raw=value.opt(key)
        val text=when {
            key=="id" -> ""
            raw is Number && key in setOf("start","end","deadline") -> dateTime.format(Instant.ofEpochSecond(raw.toLong()))
            else -> fields(raw)
        }
        text.takeIf { it.isNotBlank() }?.let { "${labels[key] ?: key}　$it" }
    }.joinToString("\n")
    null, JSONObject.NULL -> ""
    true -> "是"
    false -> "否"
    else -> value.toString()
}

internal fun errandDetails(data: JSONObject): String = buildString {
    fun yuan(key: String) = BigDecimal.valueOf(data.getLong(key), 2).toPlainString() + " 元"
    val mode = if (data.getBoolean("instant")) "先到先接" else "发布者选人"
    val capacity = data.optInt("capacity", 1)
    appendLine("${data.getString("category")} · $mode · 招募 $capacity 人")
    appendLine("标题　${data.getString("title")}")
    appendLine("区域　${data.getString("area")}")
    appendLine("接单截止　${dateTime.format(Instant.ofEpochSecond(data.getLong("deadline")))}")
    val reward = data.getLong("reward")
    if (reward == 0L) appendLine("无偿") else {
        appendLine("每人报酬　${yuan("reward")}")
        if (capacity > 1) appendLine("招满报酬总额　${BigDecimal.valueOf(reward * capacity, 2).toPlainString()} 元")
    }
    if (data.getString("category") == "代购") appendLine("整单商品款上限　${yuan("budget")}")
    append("说明　${data.getString("body")}")
}

@Composable
internal fun Detail(kind: String, content: JSONObject, busy: Boolean, decide:(String,String)->Unit) {
    val errand = kind == "errand"
    val returnLabel = if (errand) "退回委托" else "退回修改"
    var reason by remember { mutableStateOf("") }
    var action by remember { mutableStateOf("") }
    val photos=content.optJSONArray("photos")
    val count=photos?.length() ?: 0
    var checked by remember(content) { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=24.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("投稿内容",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
        Text(remember(content) {
            if (errand) errandDetails(content.getJSONObject("data")) else fields(content.opt("data"))
        })
        if (errand) {
            Text("辅导可讲解答疑。请退回代课、代考、代写、代签到、违法违禁或危险物品、预付押金、刷单等委托。" +
                "公开内容不得包含联系方式、详细地址或取件码。", style=MaterialTheme.typography.bodySmall)
        }
        repeat(count) { index ->
            var unreadable by remember(content,index) { mutableStateOf(false) }
            val image by produceState<ImageBitmap?>(null,content,index) {
                value=withContext(Dispatchers.Default) {
                    val bytes=try { Base64.decode(photos!!.getString(index).substringAfter(','),Base64.DEFAULT) }
                        catch (_: IllegalArgumentException) { return@withContext null }
                    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                    while (maxOf(bounds.outWidth,bounds.outHeight)/bounds.inSampleSize.coerceAtLeast(1)>1600) {
                        bounds.inSampleSize=bounds.inSampleSize.coerceAtLeast(1)*2
                    }
                    bounds.inJustDecodeBounds=false
                    BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)?.asImageBitmap()
                }
                if (value==null) unreadable=true else checked++
            }
            image?.let { Image(it,"待审图片 ${index+1}",Modifier.fillMaxWidth()) }
                ?: Text(if (unreadable) "图片无法读取，请退出详情后重新查看。" else "正在读取图片…")
        }
        HorizontalDivider()
        OutlinedTextField(reason,{ if (it.length<=150) reason=it },Modifier.fillMaxWidth(),
            enabled=!busy,label={ Text("处理原因（退回必填）") },minLines=2,
            supportingText={
                val hint = if (errand) "委托人可见退回原因，请勿填写隐私信息" else "请勿填写隐私信息"
                Text("$hint    ${reason.length}/150")
            })
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedButton({action="return"},Modifier.weight(1f),enabled=!busy && reason.isNotBlank()) { Text(returnLabel) }
            Button({action="approve"},Modifier.weight(1f),enabled=!busy && checked==count) { Text("通过审核") }
        }
    }
    if (action.isNotEmpty()) {
        val label = if (action=="approve") "确认通过审核" else "确认$returnLabel"
        AlertDialog(onDismissRequest={action=""},title={Text(label)},
            text={Text(reason.trim().ifEmpty { "已核对本版投稿及所有图片。" })},
            confirmButton={ TextButton({
                val confirmed=action
                action=""
                decide(confirmed,reason.trim())
            }) { Text("确认") } },
            dismissButton={ TextButton({action=""}) { Text("取消") } })
    }
}
