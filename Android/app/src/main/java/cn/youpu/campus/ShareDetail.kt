package cn.youpu.campus

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TextPrompt(
    title: String, initial: String, limit: Int, cancel: () -> Unit, allowEmpty: Boolean = false, submit: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = cancel, title = { Text(title) }, text = {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), maxLines = 6,
            supportingText = { Text("${text.length} / $limit") }, isError = text.length > limit)
    }, dismissButton = { TextButton(cancel) { Text("取消") } },
        confirmButton = { Button({ submit(text.trim()) }, enabled = text.length <= limit &&
            (allowEmpty || text.isNotBlank())) { Text("确定") } })
}

@Composable
internal fun ColumnScope.ShareDetail(board: ShareBoard, post: SharePost) {
    val context = LocalContext.current
    val d = post.draft
    val pager = rememberPagerState { d.photos.size }
    var prompt by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<ShareComment?>(null) }
    val authors = remember(post) { post.comments.associate { it.id to it.author } }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AuthorName(post.author, Modifier.weight(1f))
                if (post.owned) {
                    TextButton({ board.draft = d }, enabled = !board.busy) { Text("编辑") }
                    TextButton({ prompt = "删除" }, enabled = !board.busy) { Text("删除") }
                } else TextButton({ prompt = "举报" }, enabled = !board.busy) { Text("举报") }
            }
            Text(post.date + " 发布 · " + d.category + if (d.tried) " · ✓ 亲测" else "",
                style = MaterialTheme.typography.bodySmall)
        }
        item {
            HorizontalPager(pager, Modifier.fillMaxWidth().heightIn(max = 420.dp).aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))) { index ->
                SharePhoto(board, d.photos[index], Modifier.fillMaxSize(), large = true)
            }
            if (d.photos.size > 1) Text("${pager.currentPage + 1} / ${d.photos.size} · 左右滑动查看",
                style = MaterialTheme.typography.labelSmall)
        }
        item {
            Text(d.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(post.price + "  ·  分享时价格", color = MaterialTheme.colorScheme.primary, fontSize = 17.sp)
            if (d.body.isNotEmpty()) Text(d.body, Modifier.padding(vertical = 8.dp))
            if (d.place.isNotEmpty()) Text("位置  ${d.place}")
            if (d.link.isNotBlank() && shareLink(d.link) == d.link) {
                FilledTonalButton({
                    val uri = Uri.parse(d.link)
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
                        .onFailure { Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show() }
                }) { Text("去看看 ↗  " + Uri.parse(d.link).host) }
            }
        }
        item {
            HorizontalDivider()
            Text("评论  ${post.comments.size}", Modifier.padding(top = 10.dp), fontWeight = FontWeight.Bold)
        }
        items(post.comments, key = { it.id }) { comment ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AuthorName(comment.author, Modifier.weight(1f))
                    TextButton({ reply = comment; prompt = "回复" }, enabled = !board.busy) { Text("回复") }
                }
                val prefix = comment.replyTo?.let { authors[it] }?.let { "回复 $it  " }.orEmpty()
                Text(prefix + comment.text)
                Text(comment.date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly) {
        FilledTonalButton({ reply = null; prompt = "评论" }, enabled = !board.busy) { Text("说点什么…") }
        TextButton({ board.react(post, true) }, enabled = !board.busy) {
            Text((if (post.liked) "♥ 已赞 " else "♡ 赞 ") + post.likes)
        }
        TextButton({ board.react(post, false) }, enabled = !board.busy) {
            Text((if (post.favorited) "★ 已收藏 " else "☆ 收藏 ") + post.favorites)
        }
    }
    if (prompt == "删除") {
        AlertDialog(onDismissRequest = { prompt = "" }, title = { Text("删除这条分享？") },
            text = { Text("图片和评论也会一并删除。") },
            confirmButton = { Button({ prompt = ""; board.delete(post.id) }) { Text("删除") } },
            dismissButton = { TextButton({ prompt = "" }) { Text("取消") } })
    } else if (prompt.isNotEmpty()) {
        val report = prompt == "举报"
        val title = when {
            report -> "举报原因"
            reply != null -> "回复 ${reply?.author}"
            else -> "发表评论"
        }
        TextPrompt(title, "", 500, { if (!board.busy) prompt = "" }) { text ->
            board.respond(post.id, report, text, if (report) null else reply?.id) {
                prompt = ""
                if (report) Toast.makeText(context, "举报已提交", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
internal fun ShareEditor(board: ShareBoard) {
    val context = LocalContext.current
    val d = board.draft ?: return
    val food = d.tab == "food"
    val scope = rememberCoroutineScope()
    var processing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun update(next: ShareDraft) {
        if (!board.busy && board.draft != null) board.draft = next
        message = ""
    }
    val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(9)) { uris ->
        if (uris.size + d.photos.size > 9) message = "最多选择 9 张图片"
        else scope.launch {
            processing = true
            try {
                for (uri in uris) {
                    val photo = encodeSharePhoto(context.contentResolver, uri)
                    board.draft?.let { update(it.copy(photos = it.photos + photo)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "图片读取或压缩失败，请更换图片"
            } finally {
                processing = false
            }
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShareTabs(shareTabs, d.tab) {
            if (it != d.tab) update(d.copy(tab = it, category = shareCategories.getValue(it).first(),
                priceType = "item", place = ""))
        }
        CategoryChips(shareCategories.getValue(d.tab), d.category) { update(d.copy(category = it)) }
        Text("图片 ${d.photos.size}/9 · 首张为封面", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            d.photos.forEachIndexed { index, image ->
                Column {
                    SharePhoto(board, image, Modifier.size(92.dp).clip(RoundedCornerShape(12.dp)))
                    TextButton({ update(d.copy(photos = d.photos.filterIndexed { i, _ -> index != i })) },
                        enabled = !processing && !board.busy) { Text("移除") }
                }
            }
            if (d.photos.size < 9) OutlinedButton({
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            }, Modifier.height(92.dp), enabled = !processing && !board.busy) { Text("＋ 图片") }
        }
        if (processing) LinearProgressIndicator(Modifier.fillMaxWidth())
        OutlinedTextField(d.title, { update(d.copy(title = it)) }, Modifier.fillMaxWidth(),
            singleLine = true, label = { Text(if (food) "店名或美食名称" else "商品名称") })
        if (food) ShareTabs(priceTypes, d.priceType) { update(d.copy(priceType = it)) }
        OutlinedTextField(d.price, { update(d.copy(price = it)) }, Modifier.fillMaxWidth(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), label = { Text("分享时价格（元）") })
        if (food) OutlinedTextField(d.place, { update(d.copy(place = it)) }, Modifier.fillMaxWidth(),
            label = { Text("店铺位置，与链接至少填一项") }, singleLine = true)
        OutlinedTextField(d.link, { update(d.copy(link = it)) }, Modifier.fillMaxWidth(),
            label = { Text("粘贴购买链接或分享文本") }, maxLines = 3)
        val link = remember(d.link) { shareLink(d.link) }
        if (link.isNotBlank()) Text("将分享  $link", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(d.tried, { update(d.copy(tried = it)) })
            Text(if (food) "我吃过" else "我用过")
        }
        OutlinedTextField(d.body, { update(d.copy(body = it)) }, Modifier.fillMaxWidth(), minLines = 3,
            label = { Text(if (d.tried) "亲测体验（必填）" else "推荐理由（选填）") })
        Text("内容仅本校可见，请检查图片和文案中是否包含私人信息。", style = MaterialTheme.typography.bodySmall)
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        Button({
            val problem = d.problem()
            if (problem != null) message = problem else board.publish(d)
        }, Modifier.fillMaxWidth(), enabled = !processing && !board.busy) {
            Text(if (board.post == null) "发布" else "保存修改")
        }
    }
}
