package cn.youpu.campus

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject

private val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
private val cardShape = RoundedCornerShape(18.dp)
private fun period(n: Int) = "${2*n-1}–${2*n}节"
private fun floorLabel(floor: Int) = if (floor == 0) "其他" else "${FLOOR_NAMES[floor]}楼"

@Composable
private fun green() = MaterialTheme.colorScheme.primary

@Composable
private fun mint() = MaterialTheme.colorScheme.primaryContainer

@Composable
private fun Segment(text: String, active: Boolean, modifier: Modifier, choose: () -> Unit) {
    val background by animateColorAsState(if (active) mint() else MaterialTheme.colorScheme.surface)
    Box(modifier.background(background).mintPress()
        .clickable(onClick = choose).heightIn(min = 44.dp).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center) {
        Text(text, color = if (active) green() else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, fontSize = 15.sp)
    }
}

@Composable
private fun Selector(label: String, options: List<String>, selected: String, choose: (String) -> Unit) {
    val surface = MaterialTheme.colorScheme.surface
    Row(Modifier.fillMaxWidth().clip(cardShape).background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f)),
        horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        Box(Modifier.width(55.dp).heightIn(min = 44.dp).background(surface), contentAlignment = Alignment.Center) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        val fixed = LocalDensity.current.fontScale < 1.25f && options.size <= 5 && options.all { it.length <= 3 }
        val scroll = rememberScrollState()
        BoxWithConstraints(Modifier.weight(1f)) {
            val width = maxOf(40.dp, (maxWidth - 6.dp) / 6)
            Row(if (fixed) Modifier.fillMaxWidth() else Modifier.horizontalScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                options.forEach { item ->
                    Segment(item, item == selected,
                        if (fixed) Modifier.weight(1f) else Modifier.widthIn(min = width)) { choose(item) }
                }
            }
        }
    }
}

@Composable
private fun Availability(free: Boolean?, modifier: Modifier = Modifier) {
    val (busyFill, busyInk) = academicTone(4)
    val icon = when (free) {
        true -> green()
        false -> busyInk
        null -> MaterialTheme.colorScheme.outline
    }
    val background = when (free) {
        true -> mint()
        false -> busyFill
        null -> MaterialTheme.colorScheme.surfaceVariant
    }
    Box(modifier.background(background), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(18.dp)) {
            fun stroke(x: Float, y: Float, u: Float, v: Float) =
                drawLine(icon, Offset(x * size.width, y * size.height), Offset(u * size.width, v * size.height),
                    2.6.dp.toPx(), cap = StrokeCap.Round)
            when (free) {
                true -> { stroke(.14f,.53f,.39f,.77f); stroke(.39f,.77f,.87f,.24f) }
                false -> { stroke(.23f,.23f,.77f,.77f); stroke(.23f,.77f,.77f,.23f) }
                null -> stroke(.23f,.5f,.77f,.5f)
            }
        }
    }
}

@Composable
internal fun Rooms(snapshot: JSONObject?, week: Week?, calendar: List<Week>) {
    val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
    val todayLabel = today.format(DateTimeFormatter.ofPattern("MM/dd"))
    var day by rememberSaveable { mutableIntStateOf(today.dayOfWeek.value - 1) }
    var block by rememberSaveable { mutableStateOf("M楼") }
    var floor by rememberSaveable { mutableIntStateOf(1) }
    var slots by remember { mutableStateOf(IntRange.EMPTY) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    if (snapshot == null) return
    val first = maxOf(snapshot.optInt("first_week"), week?.number ?: 1)
    val last = snapshot.optInt("last_week")
    if (first !in 1..53 || last !in first..53) {
        Text("尚未取得本周空教室数据。")
        return
    }
    val active = selected.takeIf { it in first..last } ?: first
    val datesByWeek = remember(calendar, snapshot) {
        calendar.filter { it.term == snapshot.optString("term") }.associate { it.number to it.dates }
    }
    val dates = datesByWeek[active].orEmpty()
    val rooms = remember(snapshot, active) { roomEntries(roomsForWeek(snapshot, active)) }
    val blocks = remember(rooms) { rooms.map { it.block }.distinct().sorted() }
    val building = block.takeIf { it in blocks } ?: blocks.firstOrNull().orEmpty()
    val floors = remember(rooms, building) {
        rooms.filter { it.block == building }.map { it.floor }.distinct().sortedBy { if (it == 0) 100 else it }
    }
    val level = floor.takeIf { it in floors } ?: floors.firstOrNull() ?: 0
    val matches = remember(rooms, building, level, day, slots, query) {
        roomGrid(rooms, building, level, query, slots, day)
    }
    val colors = MaterialTheme.colorScheme
    var weeks by remember { mutableStateOf(false) }
    var detail by remember(snapshot, active) { mutableStateOf<RoomEntry?>(null) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton({ weeks = true }) {
                Text(roomWeekTitle(active, dates), color = colors.onSurface, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Glyph(R.drawable.mint_chevron_down, "选择教学周", size = 17)
            }
            DropdownMenu(weeks, { weeks = false }) {
                (first..last).forEach { n ->
                    val range = datesByWeek[n].orEmpty()
                    DropdownMenuItem(text = {
                        Text(roomWeekTitle(n, range) + if (todayLabel in range) " · 本周" else "",
                            color = if (n == active) green() else colors.onSurface)
                    }, onClick = { weeks = false; selected = n })
                }
            }
        }
        MintIcon(if (searching) R.drawable.mint_x else R.drawable.mint_search, if (searching) "取消" else "搜索") {
            searching = !searching
            query = ""
        }
    }
    if (searching) AcademicSearch(query, "全校搜索，如 M102 或明学楼") { query = it }
    val large = LocalDensity.current.fontScale >= 1.25f
    Row(Modifier.fillMaxWidth().clip(cardShape).background(colors.surface)
        .then(if (large) Modifier.horizontalScroll(rememberScrollState()) else Modifier)) {
        weekdays.forEachIndexed { i, text ->
            val date = dates.getOrNull(i)
            val selected = day == i
            val color = if (selected) colors.onPrimary else if (date == todayLabel) green() else colors.onSurface
            Column((if (large) Modifier.padding(horizontal = 3.dp) else Modifier.weight(1f))
                .clip(cardShape).background(if (selected) colors.primary else colors.surface).mintPress()
                .clickable { day = i }.padding(horizontal = if (large) 12.dp else 0.dp, vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (date == todayLabel) "今天" else "周$text", fontSize = 14.sp, color = color,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                if (date != null) Text(date, fontSize = 12.sp, lineHeight = 16.sp, color = color)
            }
        }
    }
    if (rooms.isEmpty()) {
        Text("所选周次暂无教室数据。")
        return
    }
    if (query.isBlank()) {
        Selector("楼号", blocks, building) { block = it; floor = 1 }
        Selector("楼层", floors.map(::floorLabel), floorLabel(level)) { item ->
            floor = floors.first { floorLabel(it) == item }
        }
    }
    val gap = 1.dp
    if (!slots.isEmpty()) Row(Modifier.fillMaxWidth().background(colors.primaryContainer, cardShape)
        .padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("第 ${slots.first*2-1}–${slots.last*2} 节空闲 · ${matches.size} 间", Modifier.weight(1f),
            color = colors.onPrimaryContainer, fontWeight = FontWeight.SemiBold)
        TextButton({ slots = IntRange.EMPTY }) { Text("清除") }
    }
    Column(Modifier.fillMaxWidth().clip(cardShape).background(colors.outlineVariant.copy(alpha = .32f)),
        verticalArrangement = Arrangement.spacedBy(gap)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Box(Modifier.weight(2f).heightIn(min = 44.dp).background(colors.surface)
                .clickable { slots = IntRange.EMPTY }, contentAlignment = Alignment.Center) {
                Text(if (large) "教室" else if (slots.isEmpty()) "教室 / 节" else "清除筛选", fontSize = 13.sp)
            }
            (1..6).forEach { n ->
                Segment(n.toString(), n in slots, Modifier.weight(1f).semantics {
                    contentDescription = "第${n}大节，${period(n)}"
                }) { slots = toggleRange(slots, n) }
            }
        }
        matches.forEach { room ->
            val known = room.known(day)
            val free = room.days[day]
            val label = when {
                !known -> "待核实"
                free.isEmpty() -> "全天占用"
                else -> "空闲 " + free.joinToString("、", transform = ::period)
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).mintPress().clickable { detail = room }
                .semantics(mergeDescendants = true) { contentDescription = label },
                horizontalArrangement = Arrangement.spacedBy(gap)) {
                Box(Modifier.weight(2f).fillMaxHeight().background(colors.surface).heightIn(min = 44.dp)
                    .padding(4.dp), contentAlignment = Alignment.Center) {
                    Text(room.shortName + if (room.ambiguous) " ＊" else "", textAlign = TextAlign.Center,
                        fontSize = if (room.shortName.length > 7) 12.sp else 15.sp, lineHeight = 18.sp)
                }
                (1..6).forEach { n ->
                    Availability(if (known) n in free else null, Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp))
                }
            }
        }
        if (matches.isEmpty()) Text("没有符合条件的教室", Modifier.fillMaxWidth().background(colors.surface)
            .padding(16.dp), textAlign = TextAlign.Center)
    }
    Column(Modifier.fillMaxWidth().clip(cardShape).background(colors.surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Availability(true, Modifier.size(22.dp).clip(RoundedCornerShape(5.dp)))
            Text("空闲", fontSize = 14.sp)
            Availability(false, Modifier.size(22.dp).clip(RoundedCornerShape(5.dp)))
            Text("占用", fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Text("周${weekdays[day]} · ${matches.size} 间", fontSize = 13.sp, color = colors.onSurfaceVariant)
        }
        Text("每列为一个大节。点列号筛选连续空闲时段，点教室看整周。",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Text("调课、考试可能临时占用，请以现场为准。", style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant)
    }
    detail?.let { room ->
        AcademicSheet(room.name, { detail = null }) {
            Text("${room.building} · 第${active}周空闲节次" + if (room.ambiguous) " · 同名场地" else "",
                color = colors.onSurfaceVariant)
            room.days.forEachIndexed { i, free ->
                val text = if (!room.known(i)) "待核实" else free.joinToString("  ", transform = ::period).ifEmpty { "无空闲节次" }
                Row(Modifier.fillMaxWidth().background(if (i == day) mint() else colors.background, cardShape)
                    .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("周${weekdays[i]} ${dates.getOrNull(i).orEmpty()}", Modifier.width(100.dp),
                        color = if (i == day) green() else colors.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
                    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
