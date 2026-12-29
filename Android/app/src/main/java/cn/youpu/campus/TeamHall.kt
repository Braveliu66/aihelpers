package cn.youpu.campus

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

@Composable
internal fun TeamPanel(accent:Boolean=false,content:@Composable ColumnScope.()->Unit){
    val c=MaterialTheme.colorScheme
    val top=if(accent)c.primaryContainer else c.surface
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(top,c.surface)),RoundedCornerShape(22.dp))
        .animateContentSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}

@Composable
internal fun TeamChoices(values:List<String>,active:String,select:(String)->Unit){
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
        values.forEach { v -> FilterChip(v==active,{select(v)},{ Text(v) },shape=RoundedCornerShape(20.dp),
                colors=FilterChipDefaults.filterChipColors(selectedContainerColor=MaterialTheme.colorScheme.primary,
                    selectedLabelColor=MaterialTheme.colorScheme.onPrimary)) }
    }
}

@Composable
internal fun TeamSmall(text:String){
    Text(text,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp,lineHeight=19.sp)
}

@Composable
internal fun TeamHeading(text:String){
    Text(text,fontSize=18.sp,fontWeight=FontWeight.Bold,lineHeight=24.sp)
}

@Composable
private fun TeamCard(t:JSONObject,button:String,enabled:Boolean,open:()->Unit){
    val c=MaterialTheme.colorScheme
    val kind=t.str("kind")
    val size=t.optInt("count")
    val cap=t.optInt("capacity")
    val progress by animateFloatAsState(size.toFloat()/cap.coerceAtLeast(1),label="组队进度")
    TeamPanel {
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("${teamTypes[kind]}  $kind",color=c.primary,fontWeight=FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text(when{
                t.optLong("finish")<=nowTeam() -> "已结束"
                t.optBoolean("closed") || t.optLong("deadline")<=nowTeam() -> "招募已结束"
                cap<=size -> "已满员"
                else -> "还差 ${cap-size} 人"
            },Modifier.background(c.tertiaryContainer,RoundedCornerShape(12.dp)).padding(horizontal=10.dp,vertical=4.dp),
                color=c.onTertiaryContainer,fontSize=13.sp)
        }
        TeamHeading(t.str("title"))
        t.optJSONObject("byline")?.let { PublishedBy(it) } ?: TeamSmall(t.str("captain"))
        Text(teamTime(t.optLong("start"))+" — "+teamTime(t.optLong("end")),fontSize=14.sp)
        TeamSmall(t.strings("fields").drop(if(kind=="拼车")2 else 1).joinToString(" · "))
        TeamSmall(teamTime(t.optLong("deadline"))+" 截止申请  ·  "+t.strings("colleges").joinToString("、").ifEmpty{"全校"})
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            if(cap<=6) Text("●".repeat(size.coerceIn(0,6))+"○".repeat((cap-size).coerceIn(0,6)),color=c.primary)
            else LinearProgressIndicator({progress},Modifier.weight(1f))
            Text("$size/$cap",fontWeight=FontWeight.Bold,fontSize=13.sp)
            if(cap<=6) Spacer(Modifier.weight(1f))
            Button(open,enabled=enabled){Text(button)}
        }
    }
}

@Composable
internal fun TeamHall(h:TeamHub,scroll:LazyListState){
    val f=h.filter
    var refine by remember{mutableStateOf(false)}
    val types=listOf("全部")+teamTypes.keys
    LaunchedEffect(f){if(scroll.firstVisibleItemIndex>0 && h.busy && h.list.isEmpty())scroll.scrollToItem(0)}
    Box(Modifier.fillMaxSize()){
        LazyColumn(Modifier.fillMaxSize(),state=scroll,verticalArrangement=Arrangement.spacedBy(12.dp),
            contentPadding=PaddingValues(bottom=94.dp)){
            item {
                TeamPanel(true){
                    OutlinedTextField(f.query,{h.change(f.copy(query=it.take(70)))},Modifier.fillMaxWidth(),
                        placeholder={Text("搜索比赛、课程、运动、目的地",fontSize=14.sp)},singleLine=true,shape=RoundedCornerShape(18.dp))
                    TeamChoices(types,f.kind.ifEmpty{"全部"}){h.change(f.copy(kind=if(it=="全部")"" else it))}
                    Row(verticalAlignment=Alignment.CenterVertically){
                        TextButton({refine=!refine}){Text(if(refine)"收起筛选 ↑" else "排序和筛选 ↓")}
                        Spacer(Modifier.weight(1f))
                        Text("仅看缺人",fontSize=14.sp)
                        Switch(!f.full,{h.change(f.copy(full=!it))})
                    }
                    AnimatedVisibility(refine){
                        Column {
                            val sorts=mapOf("" to "即将截止","new" to "最新发布","start" to "即将开始")
                            TeamChoices(sorts.values.toList(),sorts.getValue(f.sort)){v->h.change(f.copy(sort=sorts.entries.first{it.value==v}.key))}
                            val ranges=mapOf(0 to "不限时间",24 to "24小时内",72 to "3天内",168 to "7天内")
                            TeamChoices(ranges.values.toList(),ranges.getValue(f.hours)){v->h.change(f.copy(hours=ranges.entries.first{it.value==v}.key))}
                            TeamChoices(listOf("不限学院")+h.setup.strings("colleges"),f.college.ifBlank{"不限学院"}){
                                h.change(f.copy(college=if(it=="不限学院")"" else it))
                            }
                        }
                    }
                }
            }
            if(h.list.isEmpty() && h.ready)item{TeamPanel{TeamHeading("暂无符合条件的队伍"); TeamSmall("换个条件看看，或发起一支新队伍。")}}
            items(h.list,key={it.str("id")}){t->
                Box(Modifier.animateItem().mintPress()){
                    TeamCard(t,"查看详情",h.ready){h.open("详情",t.str("id"))}
                }
            }
            if(h.more)item{OutlinedButton({h.load(append=true)},Modifier.fillMaxWidth(),enabled=!h.busy){Text("加载更多")}}
        }
        ExtendedFloatingActionButton({h.open("编辑")},Modifier.align(Alignment.BottomEnd).padding(16.dp),
            containerColor=MaterialTheme.colorScheme.primary,contentColor=MaterialTheme.colorScheme.onPrimary){
            Text("＋ 发起组队",fontWeight=FontWeight.Bold)
        }
    }
}

@Composable
internal fun MyTeams(h:TeamHub){
    var tab by remember{mutableStateOf("我发起的")}
    var history by remember{mutableStateOf(false)}
    val labels=mapOf("pending" to "待审批","waiting" to "候补","accepted" to "已通过","rejected" to "未通过","withdrawn" to "已撤回","expired" to "已截止")
    Button({h.open("编辑")},Modifier.fillMaxWidth(),enabled=!h.sending){Text("＋ 发起组队")}
    TeamChoices(listOf("我发起的","我加入的","申请记录"),tab){tab=it}
    val list=h.mine.rows("items").filter{it.optBoolean("leader")==(tab=="我发起的")}
    val requests=h.mine.rows("requests")
    LazyColumn(Modifier.mintEnter(tab),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=24.dp)){
        if(tab=="申请记录"){
            if(requests.isEmpty() && h.ready)item{TeamSmall("还没有入队申请")}
            items(requests){a->
                TeamPanel {
                    TeamHeading(a.str("title"))
                    Text(listOfNotNull(labels[a.str("state")],a.str("reason").ifBlank{null}).joinToString(" · "))
                    if(h.ready && a.str("state") in listOf("waiting","pending")){
                        TextButton({h.send(teamAction("withdraw").put("id",a.str("room")).put("target",a.str("id")))}){Text("撤回申请")}
                    }
                }
            }
        }else{
            if(list.isEmpty() && h.ready)item{TeamSmall("这里还没有队伍，可直接发起组队。")}
            val (past,current)=list.partition {it.optLong("finish")<=nowTeam()}
            items(current){row->
                val badge=when{
                    row.optInt("waiting")>0 -> "待审批 "+row.optInt("waiting")
                    row.optInt("unread")>0 -> "未读 "+row.optInt("unread")
                    else -> "进入队伍"
                }
                val draft=row.optJSONObject("draft")
                if(draft!=null)Text(if(row.optBoolean("pending"))"招募待审核" else "已退回 · "+row.str("noteAdmin"))
                TeamCard(if(row.has("title"))row else row.optJSONObject("draft")?.let{d-> JSONObject(d.toString()).put("finish",row.optLong("finish")).put("count",row.optInt("count")).put("colleges",row.optJSONArray("colleges"))}?:row,badge,h.ready){h.open("详情",row.str("id"))}
            }
            if(past.isNotEmpty())item{TextButton({history=!history}){Text("历史队伍 · ${past.size}  "+if(history)"收起" else "展开")}}
            if(history)items(past){row->TeamCard(row,"只读回顾",h.ready){h.open("详情",row.str("id"))}}
        }
    }
}
