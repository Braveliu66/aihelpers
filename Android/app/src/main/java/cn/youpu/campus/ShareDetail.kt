package cn.youpu.campus

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import cn.youpu.campus.R.drawable as Art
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
    SocialSheet(title, cancel, actions = {
        Button({ submit(text.trim()) }, Modifier.fillMaxWidth().mintPress(),
            enabled = text.length <= limit && (allowEmpty || text.isNotBlank())) { Text("确定") }
    }) {
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 6,
            shape = marketRound, supportingText = { Text("${text.length} / $limit") }, isError = text.length > limit)
    }
}

@Composable
internal fun ColumnScope.ShareDetail(board: ShareBoard, post: SharePost, back: () -> Unit) {
    val context = LocalContext.current
    val d = post.draft
    val c = MaterialTheme.colorScheme
    val pager = rememberPagerState { d.photos.size }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var more by remember { mutableStateOf(false) }
    var viewer by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<ShareComment?>(null) }
    val authors = remember(post) { post.comments.associate { it.id to it.author } }
    Row(Modifier.fillMaxWidth().background(c.onSurface.copy(.025f)).heightIn(min = 56.dp)
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back, Modifier.mintPress()) {
            Box(Modifier.rotate(180f)) { Glyph(Art.mint_chevron_right, "返回", c.onSurface, 23) }
        }
        AuthorName(post.author, Modifier.weight(1f), large = true)
        IconButton({ more = true }, Modifier.mintPress()) { Glyph(Art.mint_ellipsis, "更多", c.onSurface, 23) }
    }
    LazyColumn(Modifier.weight(1f).mintEnter(post.id), state = list) {
        item {
            Box {
                HorizontalPager(pager, Modifier.fillMaxWidth().heightIn(max = 440.dp).aspectRatio(4f / 3f)) { index ->
                    SharePhoto(board, d.photos[index], Modifier.fillMaxSize()
                        .clickable(onClickLabel = "放大图片") { viewer = true }, large = true, crop = true)
                }
                if (d.photos.size > 1) Text("${pager.currentPage + 1} / ${d.photos.size}",
                    Modifier.align(Alignment.TopEnd).padding(14.dp).background(Color.Black.copy(.48f), CircleShape)
                        .mintPress().clickable(onClickLabel = "切换图片") {
                            scope.launch { pager.animateScrollToPage((pager.currentPage + 1) % d.photos.size) }
                        }.padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 12.sp, color = Color.White)
            }
            if (d.photos.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                repeat(d.photos.size) { index ->
                    Box(Modifier.clickable(onClickLabel = "第 ${index + 1} 张") {
                        scope.launch { pager.animateScrollToPage(index) }
                    }.padding(horizontal = 4.dp, vertical = 8.dp).size(6.dp)
                        .background(if (pager.currentPage == index) c.primary else c.onSurface.copy(.14f), CircleShape))
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PriceLabel(post.price, if (d.tried) "亲测" else "", detail = true)
                Text(d.title, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 28.sp)
                if (d.body.isNotEmpty()) Text(d.body, fontSize = 16.sp, lineHeight = 26.sp)
                Text("#校园${shareTabs[d.tab].orEmpty()}    #${d.category}", color = c.primary, fontSize = 14.sp)
                if (d.place.isNotEmpty()) Text("位置  ${d.place}")
                Text(post.date + " 发布 · 分享时价格", fontSize = 13.sp, color = c.onSurfaceVariant)
                if (d.link.isNotBlank() && shareLink(d.link) == d.link) {
                    FilledTonalButton({
                        val uri = Uri.parse(d.link)
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
                            .onFailure { Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show() }
                    }, Modifier.mintPress()) {
                        Text("去看看  " + Uri.parse(d.link).host, Modifier.weight(1f, fill = false),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Glyph(Art.mint_arrow_up_right, size = 16)
                    }
                }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = c.outlineVariant.copy(.5f))
            Text("评论 ${post.comments.size}", Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                fontWeight = FontWeight.Bold)
        }
        items(post.comments, key = { it.id }) { comment ->
            Column(Modifier.padding(start = if (comment.replyTo == null) 18.dp else 46.dp,
                end = 18.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AuthorName(comment.author, Modifier.weight(1f))
                    TextButton({ reply = comment; prompt = "回复" }, enabled = !board.busy) { Text("回复") }
                }
                val prefix = comment.replyTo?.let { authors[it] }?.let { "回复 $it  " }.orEmpty()
                Text(prefix + comment.text, Modifier.padding(start = 25.dp), lineHeight = 22.sp)
                Text(comment.date, Modifier.padding(start = 25.dp, top = 4.dp), fontSize = 12.sp, color = c.onSurfaceVariant)
            }
        }
    }
    HorizontalDivider(color = c.outlineVariant.copy(.45f))
    Row(Modifier.fillMaxWidth().background(c.onSurface.copy(.025f)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.weight(1f).mintPress().clip(CircleShape).background(c.onSurface.copy(.065f))
            .clickable(enabled = !board.busy) { reply = null; prompt = "评论" }
            .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(Art.mint_pencil, "发表评论", c.onSurfaceVariant, 16)
            Text(" 说点什么…", color = c.onSurfaceVariant, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.widthIn(max = 208.dp).horizontalScroll(rememberScrollState())) {
            ShareReaction(Art.mint_heart, "点赞", post.likes, post.liked, !board.busy) { board.react(post, true) }
            ShareReaction(Art.mint_star, "收藏", post.favorites, post.favorited, !board.busy) { board.react(post, false) }
            ShareReaction(Art.mint_message_circle, "查看评论", post.comments.size, false, true) {
                scope.launch { list.animateScrollToItem(2) }
            }
        }
    }
    if (viewer) PhotoViewer(d.photos.size, pager.currentPage, { index ->
        viewer = false
        pager.requestScrollToPage(index)
    }) { index, modifier -> SharePhoto(board, d.photos[index], modifier, large = true) }
    if (more) SocialSheet("更多", { more = false }) {
        TextButton({ more = false; viewer = true }, Modifier.fillMaxWidth()) { Text("查看大图") }
        if (post.owned) {
            TextButton({ more = false; board.draft = d }, Modifier.fillMaxWidth(), enabled = !board.busy) { Text("编辑") }
            TextButton({ more = false; prompt = "删除" }, Modifier.fillMaxWidth(), enabled = !board.busy) {
                Text("删除", color = c.error)
            }
        } else TextButton({ more = false; prompt = "举报" }, Modifier.fillMaxWidth(), enabled = !board.busy) { Text("举报") }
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
    Column(Modifier.mintEnter("editor").padding(horizontal = 12.dp).clip(marketRound)
        .background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState())
        .padding(horizontal = 14.dp).padding(bottom = 24.dp),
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
            }, Modifier.height(92.dp).mintPress(), shape = marketRound, enabled = !processing && !board.busy) { Text("＋ 图片") }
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
        }, Modifier.fillMaxWidth().mintPress(), enabled = !processing && !board.busy) {
            Text(if (board.post == null) "发布" else "保存修改")
        }
    }
}
