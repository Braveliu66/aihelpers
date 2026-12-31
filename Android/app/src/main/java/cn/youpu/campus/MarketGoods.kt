package cn.youpu.campus

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.util.Base64
import cn.youpu.campus.R.drawable as Art

// 只重编码用户主动挑选的像素，不上传原图的定位、拍摄信息或本机路径。
internal fun preparePhoto(resolver: ContentResolver, uri: Uri): ByteArray {
    val bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val edge = maxOf(info.size.width, info.size.height)
            if (edge > 1280) decoder.setTargetSampleSize((edge + 1279) / 1280)
        }
    } else {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) }
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1280) options.inSampleSize *= 2
        options.inJustDecodeBounds = false
        requireNotNull(resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) })
    }
    try {
        val bytes = ByteArrayOutputStream()
        for (quality in listOf(88, 72, 55, 35)) {
            bytes.reset()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes))
            if (bytes.size() <= 512 * 1024) return bytes.toByteArray()
        }
        error("photo size")
    } finally {
        bitmap.recycle()
    }
}

@Composable
internal fun MarketPhoto(market: MarketState, id: String, present: Boolean, modifier: Modifier, draft: ByteArray? = null,
    full: Boolean = false, chat: MarketMessage? = null) {
    var retry by remember(id) { mutableIntStateOf(0) }
    var failed by remember(id, retry) { mutableStateOf(false) }
    val image by produceState<Bitmap?>(null, id, present, draft, retry) {
        value = null
        if (present) try {
            suspend fun decode(data: ByteArray) = withContext(Dispatchers.Default) {
                val opts = BitmapFactory.Options().apply { inSampleSize = if (full) 1 else 2 }
                requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, opts))
            }
            value = when {
                draft != null -> decode(draft)
                chat != null -> decode(requireNotNull(market.chatPhoto(chat)))
                else -> market.picture(id, full, ::decode)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val current = image
        when {
            !present -> Glyph(Art.ic_shopping_bag, size = 28)
            current != null -> Image(current.asImageBitmap(), if (chat == null) "商品照片" else "聊天图片", Modifier.fillMaxSize(),
                contentScale = if (full) ContentScale.Fit else ContentScale.Crop)
            failed -> Text("重试", Modifier.clickable { retry++ }, fontSize = 13.sp)
            else -> CircularProgressIndicator(Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun MarketPublish(pages: MarketPages) {
    val market = pages.market
    val me = market.me
    MarketTop("发布闲置", pages::back)
    if (me?.student != true) {
        Text("请使用教务账号登录后发布。")
        return
    }
    val context = LocalContext.current
    val jobs = rememberCoroutineScope()
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var encoding by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) jobs.launch {
            encoding = true
            try {
                photo = withContext(Dispatchers.IO) { preparePhoto(context.contentResolver, uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pages.info = "图片无法读取或过大，请重新选择。"
            } finally {
                encoding = false
            }
        }
    }
    var title by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var place by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(marketCategories.first()) }
    var condition by remember { mutableStateOf(marketConditions.first()) }
    var city by remember { mutableStateOf(false) }
    var org by remember { mutableStateOf("") }
    val cents = marketCents(price)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), verticalArrangement = marketGap) {
        MarketPanel {
            photo?.let { MarketPhoto(market, "", true, Modifier.fillMaxWidth().height(180.dp).clip(marketRound), it, true) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
                    enabled = !encoding) {
                    Text(if (encoding) "处理图片中…" else if (photo == null) "添加商品照片" else "更换照片")
                }
                if (photo != null) TextButton({ photo = null }) { Text("移除") }
            }
            MarketField("商品标题", title, 60) { title = it }
            Text("商品分类", fontWeight = FontWeight.SemiBold)
            CategoryChips(marketCategories, category) { category = it }
            Text("成色", fontWeight = FontWeight.SemiBold)
            CategoryChips(marketConditions, condition) { condition = it }
            MarketField("价格（元）", price, 10, numeric = true) { price = it }
            if (price.isNotEmpty() && cents == null) Text("请输入不超过七位整数、两位小数的金额", color = MaterialTheme.colorScheme.error)
            MarketField("使用情况、配件与瑕疵（选填）", description, 1000, lines = 5) { description = it }
            MarketField("面交区域，建议选择校园公共区域", place, 80) { place = it }
        }
        MarketPanel {
            NewPublisher(org) { org = it }
            if (org.isEmpty()) {
                PublishedBy(me.byline)
                if (market.showGender && me.gender.isNotBlank()) Text("公开性别 · " + me.gender)
            } else Text("组织署名仅用于商品展示，交易与聊天仍归本人。")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (city) "威海同城，校外用户也能联系" else "仅本校可见", Modifier.weight(1f))
                Switch(city, { city = it })
            }
            Button({
                val body = marketOp("publish", "title" to title.trim(), "category" to category, "condition" to condition,
                    "description" to description.trim(), "place" to place.trim(), "price" to requireNotNull(cents),
                    "scope" to if (city) "city" else "campus")
                if (org.isNotEmpty()) body.put("orgId",org)
                photo?.let { body.put("photo", Base64.getEncoder().encodeToString(it)) }
                market.action(body) { pages.browse("mine") }
            }, Modifier.fillMaxWidth().mintPress(), enabled = !encoding && !market.busy && title.isNotBlank() &&
                place.isNotBlank() && cents != null) { Text("确认发布") }
        }
    }
}

@Composable
internal fun MarketDetails(pages: MarketPages, id: String) {
    val market = pages.market
    MarketTop("闲置详情", pages::back)
    val listed = market.items.find { it.id == id }
    val fromList = remember(id) { listed != null }
    var item by remember(id) { mutableStateOf<MarketItem?>(null) }
    var loading by remember(id) { mutableStateOf(!fromList) }
    var retry by remember { mutableIntStateOf(0) }
    val related = market.threads.filter { it.item == id }
    LaunchedEffect(id, market.items, related, retry, market.previewing) {
        if (fromList) return@LaunchedEffect
        loading = item == null
        try {
            item = if (related.any { it.ended.isNotEmpty() }) null else market.item(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            item = null
        } finally {
            loading = false
        }
    }
    val goods = if (fromList) listed?.takeUnless { related.any { it.ended.isNotEmpty() } } else item
    if (goods == null) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            Text("商品已移除、当前不可见或暂时无法加载。")
            TextButton({ retry++; market.refresh() }) { Text("刷新") }
        }
        return
    }
    val mine = goods.seller.id == market.me?.id
    val contact = related.find { !it.selling && it.state != "closed" }
    var asking by remember { mutableStateOf(false) }
    var viewer by remember { mutableStateOf(false) }
    if (goods.photo && viewer && !market.previewing) PhotoViewer(1, 0, { viewer = false }) { _, modifier ->
        MarketPhoto(market, id, true, modifier, full = true)
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = marketGap) {
            if (goods.photo) MarketPhoto(market, id, !market.previewing, Modifier.fillMaxWidth().aspectRatio(4f / 3f)
                .clip(marketRound).clickable(enabled = !market.previewing, onClickLabel = "放大商品图片") { viewer = true }, full = true)
            MarketPanel {
                PriceLabel("¥" + marketPrice(goods.price), if (goods.reserved) "已预留" else "在售", detail = true)
                Text(goods.title, fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 28.sp)
                Text(listOf(goods.category, goods.condition, if (goods.scope == "city") "威海同城" else "仅本校")
                    .joinToString(" · "), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                if (goods.description.isNotBlank()) Text(goods.description, lineHeight = 25.sp)
                Text("面交 · " + goods.place)
                Text(marketTime(goods.createdAt) + " 发布", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            MarketPanel {
                PublishedBy(goods.seller.byline, Modifier.fillMaxWidth(), large = true)
                Text(goods.seller.identity, fontSize = 14.sp)
                if (goods.seller.school.isNotBlank()) Text(goods.seller.school)
                if (market.previewing) return@MarketPanel
                if (mine) {
                    if (goods.reserved) TextButton({ market.action(marketOp("release", "item" to id)) },
                        enabled = !market.busy) { Text("取消预留") }
                    Row {
                        TextButton({ pages.removal = id to "sold" }) { Text("标记售出") }
                        TextButton({ pages.removal = id to "withdraw" }) { Text("下架") }
                    }
                } else Row {
                    TextButton({ pages.report = "item" to id }) { Text("举报商品") }
                    MarketPeerMenu(pages, goods.seller)
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(.94f), marketRound)
            .padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = marketGap) {
            if (market.previewing) TextButton({ market.refresh() }, enabled = !market.busy) { Text("刷新") }
            else if (mine) Button({ pages.go("inbox") }, Modifier.weight(1f).mintPress()) { Text("查看购买申请与聊天") }
            else {
                TextButton({ market.action(marketOp("favorite", "item" to id, "favorite" to !goods.favorite)) {
                    item = goods.copy(favorite = !goods.favorite)
                    if (market.scope == "favorites" && goods.favorite) pages.back()
                } }, Modifier.mintPress(), enabled = !market.busy) {
                    Glyph(Art.mint_star, tint = if (goods.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    Text(if (goods.favorite) " 取消收藏" else " 收藏")
                }
                Button({ if (contact != null) pages.go("chat/" + contact.id) else asking = true },
                    Modifier.weight(1f).mintPress(), enabled = !market.busy && (contact != null || !goods.reserved)) {
                    Text(if (contact != null) "查看对话" else if (goods.reserved) "已预留" else "我想要")
                }
            }
        }
    }
    if (asking) {
        var message by remember { mutableStateOf("你好，这件闲置还在吗？") }
        AlertDialog({ asking = false }, title = { Text("申请联系卖家") }, text = {
            Column(verticalArrangement = marketGap) {
                Text("对方接受后即可聊天。请勿提前转账。")
                MarketField("给卖家的留言", message, 1000, lines = 4) { message = it }
                MarketDialogError(market)
            }
        }, dismissButton = { TextButton({ asking = false }) { Text("取消") } }, confirmButton = {
            if (market.canRetry) Button({ market.retry() }, enabled = !market.busy) { Text("重试原申请") }
            else Button({
                market.action(marketOp("ask", "item" to id, "text" to message.trim())) {
                    asking = false
                    pages.go("chat/" + it.getString("thread"))
                }
            }, enabled = !market.busy && message.isNotBlank()) { Text("发送申请") }
        })
    }
}
