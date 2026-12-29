package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.youpu.campus.R.drawable as Art
import java.time.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.window.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun EventFeature(board: EventBoard,choice: EventChoice,pick: EventPick?,open: ()->Unit) {
    val night = isSystemInDarkTheme()
    val ink = if (night) Color(0xFFEAFAFF) else Color(0xFF113F4B)
    val backdrop = if (night) listOf(Color(0xFF153A47),Color(0xFF255B65)) else listOf(Color(0xFFDBF7F0),Color(0xFFABE3E9))
    Box(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(25.dp)).background(Brush.linearGradient(backdrop))
        .clickable(onClick=open).mintEnter(choice.key to pick)) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val sun = Offset(.87f*w,.41f*h)
            val r = minOf(w*.091f,h*.22f)
            drawCircle(Color(0xFFFFF1B0).copy(alpha=.3f),r*1.24f,sun)
            drawCircle(Color(0xFFFFD68E),r,sun)
            for (i in 0..2) {
                val y = (.6f+i*.1f)*h
                val wave = Path().apply {
                    moveTo(w*.51f,h)
                    cubicTo(w*.68f,h*.91f,w*.71f,y-h*.18f,w*.88f,y)
                    quadraticTo(w*.94f,y+.05f*h,w,y-.08f*h)
                    lineTo(w,h)
                    close()
                }
                drawPath(wave,Color(0xFF017989).copy(alpha=.17f+i*.12f))
            }
            for (i in 0..2) {
                val x = w*(.68f+i*.06f)
                val y = h*(if (i==1) .23f else .17f)
                drawLine(ink.copy(.65f),Offset(x,y),Offset(x+.014f*w,y+.018f*h),1.3.dp.toPx())
                drawLine(ink.copy(.65f),Offset(x+.014f*w,y+.018f*h),Offset(x+.033f*w,y-.015f*h),1.3.dp.toPx())
            }
        }
        Column(Modifier.fillMaxWidth(.78f).padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                Glyph(Art.mint_sparkles,tint=ink,size=17)
                Text((if (pick==null) "为你推荐" else "奶蛙推荐")+"  /  "+choice.event.kind,fontSize=13.sp,fontWeight=FontWeight.Bold,color=ink)
            }
            Text(choice.event.title,fontSize=23.sp,lineHeight=31.sp,fontWeight=FontWeight.Bold,color=ink,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text(choice.session.start.format(eventStamp),color=ink,fontWeight=FontWeight.SemiBold)
            if (choice.session.end==null) Text("结束时间待核对",color=ink,style=MaterialTheme.typography.bodySmall)
            Text(pick?.reason ?: choice.reason.takeUnless { it==choice.event.kind } ?: choice.session.place.ifBlank { "地点待定" },
                color=ink,style=MaterialTheme.typography.bodySmall)
            if (choice.event.benefits.isNotEmpty()) Text(choice.event.benefits.first().name+" · "+choice.event.evidence,
                color=ink,style=MaterialTheme.typography.bodySmall)
            EventAuthor(board,choice.event)
        }
    }
}

@Composable
internal fun EventAuthor(board: EventBoard,event: CampusEvent) {
    val c = MaterialTheme.colorScheme
    if (event.byline != null && event.avatar.isBlank()) {
        PublishedBy(event.byline,large = true)
        return
    }
    val name = event.nickname.ifBlank { if (event.source=="school") "校方公开信息" else "校园同学" }
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
        if (event.avatar.isNotBlank()) EventImage(board,event.avatar,"发布者头像",Modifier.size(31.dp).clip(CircleShape),avatar=true)
        else AccountAvatar(AccountAppearance(name),name,31)
        Text(name,Modifier.weight(1f,fill=false),fontSize=14.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
        if (event.byline?.revoked == true) {
            Text("发布时已认证",style=MaterialTheme.typography.bodySmall,color=c.onSurfaceVariant)
        } else if (event.verified) {
            Glyph(Art.mint_badge_check,"认证组织",c.primary,17)
            Text("认证组织",style=MaterialTheme.typography.bodySmall,color=c.primary)
        }
    }
}

@Composable
internal fun EventImage(board: EventBoard,id: String,label: String,modifier: Modifier,avatar: Boolean=false) {
    var retry by remember(id) { mutableIntStateOf(0) }
    var large by remember(id) { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(null,id,retry,board.page) {
        value = null
        failed = false
        try {
            if (board.guest || board.page==null) return@produceState
            val bytes = board.photo(id)
            value = withContext(Dispatchers.Default) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds=true; inSampleSize=1 }
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
                opts.inJustDecodeBounds=false
                while (maxOf(opts.outHeight,opts.outWidth)/opts.inSampleSize > if (avatar) 192 else 1800) opts.inSampleSize*=2
                requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts))
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed=true }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant).clickable {
        if (failed) retry++ else if (!avatar) large=true
    },contentAlignment=Alignment.Center) {
        val image = bitmap?.asImageBitmap()
        if (image!=null) {
            Image(image,label,Modifier.fillMaxSize(),contentScale=if (avatar) ContentScale.Crop else ContentScale.Fit)
            if (large) Dialog(onDismissRequest={ large=false }) {
                Image(image,label,Modifier.fillMaxWidth().clickable { large=false },contentScale=ContentScale.Fit)
            }
        } else if (avatar) Glyph(Art.mint_user_round,size=16)
        else EventCaption(if (failed) "加载失败 · 点按重试" else "读取$label…")
    }
}

@Composable
internal fun EventCard(board: EventBoard,item: EventChoice,open: ()->Unit) {
    val e = item.event
    val s = item.session
    val c = MaterialTheme.colorScheme
    val m = item.mark
    val color = if (!item.primary && !m.registered && !m.attended) c.tertiary else c.primary
    Row(Modifier.fillMaxWidth().mintPress().clip(RoundedCornerShape(21.dp)).background(c.surface)
        .clickable(onClick=open).padding(14.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.widthIn(min=48.dp).background(if (color==c.primary) c.primaryContainer else c.tertiaryContainer,
            RoundedCornerShape(15.dp)).padding(horizontal=6.dp,vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Text("${s.start.monthValue}月",fontSize=12.sp,lineHeight=17.sp,color=color)
            Text("${s.start.dayOfMonth}",fontWeight=FontWeight.Bold,fontSize=23.sp,lineHeight=28.sp,color=color)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(if (board.publications) e.stateText else e.kind,Modifier.weight(1f),fontSize=13.sp,color=color)
                if (m.followed) Glyph(Art.mint_heart,"已关注",size=15)
                if (m.remind) Glyph(Art.mint_bell,"已设提醒",size=15)
                Glyph(Art.mint_chevron_right,tint=c.onSurfaceVariant,size=15)
            }
            Text(e.title,style=MaterialTheme.typography.titleMedium,maxLines=3,overflow=TextOverflow.Ellipsis)
            if (item.alsoSchool) EventCaption("同场次亦见校方原文")
            Text("${s.start.toLocalTime()}   ·   ${s.place.ifBlank { "地点待定" }}",
                style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
            if (s.end==null) EventCaption("结束时间待核对")
            if (e.benefits.isNotEmpty()) {
                Text(e.benefits.first().name+"  /  "+e.evidence,style=MaterialTheme.typography.bodySmall,color=c.tertiary)
            }
            if (item.reason!=e.kind && !board.publications) Text(item.reason,color=color,style=MaterialTheme.typography.bodySmall)
            if (e.note.isNotBlank() && board.publications) EventCaption(e.note)
            if (m.watched && m.version!=0 && m.version!=e.version) Text("场次信息有变化，请核对",color=c.tertiary)
            HorizontalDivider(color=c.outlineVariant)
            EventAuthor(board,e)
        }
    }
}
