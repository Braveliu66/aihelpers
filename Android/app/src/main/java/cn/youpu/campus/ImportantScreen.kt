package cn.youpu.campus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime

internal class ImportantView(val now: LocalDateTime, val items: List<ImportantItem>, val hidden: Set<String>, val undo: List<ImportantItem>,
    val update: (List<ImportantItem>,Boolean) -> Unit) {
    val active = items.filterNot { it.key in hidden }
}

@Composable
internal fun rememberImportant(model: CampusModel, journal: JournalSession, records: HomeRecords, enabled: Boolean): ImportantView {
    val owner = journal.owner
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val now = homeClock()
    var events by remember(owner) { mutableStateOf(emptyList<ImportantItem>()) }
    var hidden by remember(owner) { mutableStateOf(emptySet<String>()) }
    var undo by remember(owner) { mutableStateOf(emptyList<ImportantItem>()) }
    LaunchedEffect(undo) {
        if (undo.isNotEmpty()) { delay(5000); undo = emptyList() }
    }
    val valid = enabled && owner != GUEST && model.reader == owner && model.account?.canUse(owner,Instant.now().epochSecond) == true
    LaunchedEffect(valid,owner,records,model.weeks,model.live?.revision("campus"),now.toLocalDate()) {
        if (!valid) {
            events = emptyList()
            undo = emptyList()
            return@LaunchedEffect
        }
        try {
            val fresh = loadImportant(model,owner,records.await()) { academic, dismissed ->
                if (model.reader == owner) {
                    if (events.isEmpty()) hidden = dismissed
                    val next = mergeAcademic(events,academic)
                    if (!sameEvents(events,next)) events = next
                }
            }
            val saved = insightState(context,owner).data.optJSONObject("eventHidden")
            if (model.reader == owner) {
                hidden = saved?.keys()?.asSequence()?.toSet().orEmpty()
                if (!sameEvents(events,fresh)) events = fresh
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            if (events.isEmpty()) android.widget.Toast.makeText(context,"重要事情暂未能核实",android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    return ImportantView(now,if (valid) rankImportant(events,now.atZone(beijing).toInstant().toEpochMilli()) else emptyList(),hidden,undo) { rows, hide ->
        scope.launch {
            journal.attempt {
                val saved = insightState(context,owner) { state ->
                    val keys = state.data.optJSONObject("eventHidden") ?: JSONObject()
                    for (item in rows) if (hide) keys.put(item.key,true) else keys.remove(item.key)
                    state.data.put("eventHidden",keys)
                }
                undo = if (hide) rows else emptyList()
                hidden = saved.data.getJSONObject("eventHidden").keys().asSequence().toSet()
            }
        }
    }
}

@Composable
internal fun ImportantUndo(view: ImportantView) {
    if (view.undo.isNotEmpty()) TextButton({ view.update(view.undo,false) }) {
        Text("已收起 ${view.undo.size} 条 · 撤销")
    }
}

@Composable
internal fun ImportantPanel(view: ImportantView, all: Boolean, open: (String)->Unit, compact: Boolean = false, hero: Boolean = false) {
    val c = MaterialTheme.colorScheme
    var archive by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    val rows = if (archive) view.items.filter { it.key in view.hidden } else view.active
    Column(Modifier.fillMaxWidth().then(if (hero) Modifier else Modifier.background(c.surface,RoundedCornerShape(20.dp))).padding(12.dp)) {
        if (all) Row {
            FilterChip(!archive,{ archive = false },{ Text("待查看 ${view.active.size}") })
            Spacer(Modifier.width(8.dp))
            FilterChip(archive,{ archive = true },{ Text("已收起 ${view.items.size-view.active.size}") })
        } else Row(Modifier.fillMaxWidth().clickable { open("重要事情") }.padding(6.dp),verticalAlignment = Alignment.CenterVertically) {
            Text("重要事情",Modifier.weight(1f),fontWeight = FontWeight.Bold)
            Text(if (compact) "${rows.size} ›" else "全部 ${rows.size} ›",color = c.primary,fontSize = 13.sp)
        }
        @Composable fun entry(item: ImportantItem) {
            Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
                IconButton({ view.update(listOf(item),!archive) }, Modifier.semantics {
                    contentDescription = (if (archive) "恢复 " else "关闭事项 ") + item.title
                }) {
                    Text(if (archive) "↶" else "✓",Modifier.border(1.dp,c.primary,RoundedCornerShape(50))
                        .padding(horizontal = 6.dp),color = c.primary)
                }
                Column(Modifier.weight(1f).clickable {
                    if (all) selected = item.key else open("重要事情")
                }.padding(vertical = 10.dp)) {
                    Text(item.title,fontWeight = FontWeight.SemiBold,maxLines = if (all) 4 else 2,overflow = TextOverflow.Ellipsis)
                    Text(item.summary(view.now),fontSize = 13.sp,lineHeight = 19.sp,color = c.onSurfaceVariant,
                        maxLines = if (all) 4 else 2,overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (all) {
            if (rows.isEmpty()) Text(if (archive) "还没有收起的事件" else "暂时没有新的重要事情",Modifier.padding(16.dp))
            LazyColumn(Modifier.weight(1f)) { items(rows,key = { it.key }) { entry(it) } }
        } else rows.take(2).forEach { entry(it) }
        if (all) ImportantUndo(view)
        if (!archive && rows.isNotEmpty()) TextButton({ view.update(rows,true) },Modifier.align(Alignment.End)) { Text("一键清空") }
    }
    view.items.find { it.key == selected }?.let { event ->
        val closed = event.key in view.hidden
        AlertDialog(onDismissRequest = { selected = null },title = { Text(event.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(event.content ?: event.summary(view.now))
                    TextButton({
                        selected = null
                        view.update(listOf(event),!closed)
                    }) { Text(if (closed) "恢复此事项" else "关闭此事项") }
                }
            },
            confirmButton = { TextButton({ selected = null; open(event.target) }) { Text(event.target.substringBefore(':')) } },
            dismissButton = { TextButton({ selected = null }) { Text("返回列表") } })
    }
}

@Composable
internal fun ImportantScreen(view: ImportantView,back: ()->Unit,open: (String)->Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
        MintTopBar("重要事情",back)
        ImportantPanel(view,true,open)
    }
}
