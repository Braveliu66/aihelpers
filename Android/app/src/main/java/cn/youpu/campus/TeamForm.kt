package cn.youpu.campus

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant

@Composable
private fun TeamDateInput(label:String,value:Long,change:(Long)->Unit){
    val context=androidx.compose.ui.platform.LocalContext.current
    val at=Instant.ofEpochSecond(value).atZone(teamZone)
    Row(Modifier.fillMaxWidth().clickable{
        android.app.DatePickerDialog(context,{_,year,month,day->
            android.app.TimePickerDialog(context,{_,hour,min->
                change(java.time.LocalDateTime.of(year,month+1,day,hour,min).atZone(teamZone).toEpochSecond())
            },at.hour,at.minute,true).show()
        },at.year,at.monthValue-1,at.dayOfMonth).show()
    }.padding(vertical=9.dp)){
        Text(label,Modifier.weight(1f))
        Text(teamTime(value)+"  ›",color=MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun TeamIdentity(profile:AccountAppearance,change:(AccountAppearance)->Unit){
    val local=LocalAccountAppearance.current
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        AccountAvatar(profile,"队友",40)
        OutlinedTextField(profile.nickname,{if(validAccountNickname(it))change(profile.copy(nickname=it))},
            Modifier.weight(1f),label={Text("组队化名")},singleLine=true)
        if(local!=AccountAppearance())TextButton({change(local.copy(nickname=local.nickname.ifBlank{profile.nickname}))}){Text("带入资料")}
    }
    TeamSmall("头像和化名仅用于申请和队内展示，大厅使用队长代号。")
}

@Composable
internal fun TeamForm(h:TeamHub){
    val editing=h.id.isNotEmpty()
    val base=h.room.optJSONObject("draft")?:h.room
    var kind by remember{mutableStateOf(base.str("kind").ifEmpty{"比赛"})}
    val groups=h.setup.optJSONObject("templates")?.optJSONArray(kind)?:return
    val labels=when(kind){
        "比赛" -> listOf("赛事","需要的角色","参赛经验","目标")
        "课设" -> listOf("课程","分工","协作方式","专业")
        "运动" -> listOf("项目","区域","水平","强度","装备")
        else -> listOf("出发区域","目的区域","行李","出发时间弹性")
    }
    val stamp=remember{(nowTeam()/3600+2)*3600}
    var start by remember{mutableLongStateOf(base.optLong("start",stamp))}
    var end by remember(kind){mutableLongStateOf(base.optLong("end",stamp+if(kind=="课设"||kind=="比赛")604800 else 7200))}
    var deadline by remember{mutableLongStateOf(base.optLong("deadline",stamp-1800))}
    var capacity by remember(kind){mutableIntStateOf(base.optInt("capacity",if(kind=="比赛")3 else 4))}
    var fields by remember(kind){mutableStateOf(base.strings("fields").ifEmpty{labels.indices.map{groups.getJSONArray(it).getString(0)}})}
    var custom by remember(kind){mutableStateOf(base.str("custom"))}
    var note by remember(kind){mutableStateOf(base.str("note"))}
    var colleges by remember{mutableStateOf(h.room.strings("colleges"))}
    var limited by remember{mutableStateOf(colleges.isNotEmpty())}
    var preview by remember{mutableStateOf(false)}
    var profile by remember{mutableStateOf(AccountAppearance("同学"+h.setup.str("me").takeLast(4)))}
    val review=custom.isNotBlank() || note.isNotBlank()
    val problem=when{
        deadline<=nowTeam()||deadline>start||start>=end -> "请确保招募截止早于或等于开始时间，结束晚于开始时间"
        limited && colleges.isEmpty() -> "请至少选择一个学院"
        kind=="拼车" && fields[0]==fields[1] -> "请选择不同的出发和目的区域"
        profile.nickname.isBlank() -> "请填写组队化名"
        else -> ""
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        if(!editing)TeamChoices(teamTypes.keys.toList(),kind){kind=it}
        TeamPanel(true){
            Column(Modifier.animateContentSize()){
                labels.forEachIndexed{i,label->
                    TeamSmall(label)
                    val a=groups.getJSONArray(i)
                    TeamChoices(List(a.length()){a.getString(it)},fields[i]){fields=fields.toMutableList().apply{set(i,it)}}
                }
            }
            if(kind!="拼车")OutlinedTextField(custom,{custom=it.take(60)},Modifier.fillMaxWidth(),label={Text("自定义名称（选填，替代预设名称）")})
            else TeamSmall("仅约同行。具体集合点请入队后发布，平台不叫车、不收款。")
        }
        TeamPanel{
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("人数（含队长）",Modifier.weight(1f))
                TextButton({capacity--},enabled=capacity>maxOf(2,h.room.optInt("count"))){Text("−")}
                TeamHeading("$capacity")
                TextButton({capacity++},enabled=capacity<50){Text("＋")}
            }
            TeamDateInput("招募截止",deadline){deadline=it}
            TeamDateInput(if(kind=="拼车")"出发时间" else "开始时间",start){start=it}
            TeamDateInput(if(kind=="课设")"项目截止" else "结束时间",end){end=it}
        }
        TeamPanel {
            TeamSmall("可见范围 · 发布后锁定")
            if(editing)Text(colleges.joinToString("、").ifEmpty{"全校"})
            else{
                TeamChoices(listOf("全校","指定学院"),if(limited)"指定学院" else "全校"){limited=it=="指定学院";if(!limited)colleges=emptyList()}
                if(limited)h.setup.strings("colleges").forEach{c->
                    val selected=c in colleges
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(selected,{colleges=if(selected)colleges-c else colleges+c})
                        Text(c)
                    }
                }
                TeamIdentity(profile){profile=it}
            }
            OutlinedTextField(note,{note=it.take(500)},Modifier.fillMaxWidth(),label={Text("补充说明 · 不要填写联系方式和精确地点")})
            TeamSmall(if(review)"公开自填内容需审核，原版本在审核期间保持可见。" else "仅使用预设内容，可以立即发布。")
        }
        if(problem.isNotEmpty())Text(problem,color=MaterialTheme.colorScheme.error)
        Button({preview=true},Modifier.fillMaxWidth(),enabled=problem.isEmpty()&&!h.sending){Text("预览并发布")}
    }
    if(preview) AlertDialog(onDismissRequest={preview=false},title={Text("确认招募信息")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            TeamSmall("公开 · "+colleges.joinToString("、").ifBlank{"全校"})
            TeamHeading(custom.ifBlank{if(kind=="拼车")fields.take(2).joinToString(" → ") else fields.first()})
            Text("$kind · $capacity 人 · "+fields.drop(if(kind=="拼车")2 else 1).joinToString(" · "))
            Text(teamTime(start)+" — "+teamTime(end)+"\n"+teamTime(deadline)+" 截止")
            if(note.isNotBlank()) Text(note)
            HorizontalDivider()
            TeamSmall("队内可见 · 成员化名与头像、公告、留言和集合点。群聊从各自入队时开始。")
        }
    },confirmButton={Button({
        val info=JSONObject().put("kind",kind).put("fields",org.json.JSONArray(fields)).put("custom",custom)
            .put("deadline",deadline).put("start",start).put("end",end).put("capacity",capacity).put("note",note)
        preview=false
        h.send(teamAction(if(editing)"edit" else "create").put("info",info).put("profile",profile.encode()).put("colleges",org.json.JSONArray(colleges)))
    },enabled=!h.sending){Text(if(review)"提交审核" else "立即发布")}},dismissButton={TextButton({preview=false}){Text("修改")}})
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TeamApply(h:TeamHub){
    var profile by remember{mutableStateOf(AccountAppearance("同学"+h.setup.str("me").takeLast(4)))}
    var role by remember{mutableStateOf("")}
    var experience by remember{mutableStateOf("第一次参加")}
    var note by remember{mutableStateOf("")}
    var consent by remember{mutableStateOf(false)}
    ModalBottomSheet(onDismissRequest={h.showForm=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            TeamHeading("申请加入 · "+h.room.str("title"))
            TeamIdentity(profile){profile=it}
            Text("在读认证 · "+listOf("college","grade").joinToString(" · "){h.setup.str(it).ifBlank{"未核验"}})
            OutlinedTextField(role,{role=it.take(80)},Modifier.fillMaxWidth(),label={Text("角色或技能（选填）")})
            TeamChoices(listOf("第一次参加","有相关经验"),experience){experience=it}
            OutlinedTextField(note,{note=it.take(200)},Modifier.fillMaxWidth(),label={Text("给队长的话（选填）")})
            Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(consent,{consent=it})
                Text("同意仅向队长展示学院、年级和申请说明")
            }
            if(h.error.isNotBlank())Text(h.error,color=MaterialTheme.colorScheme.error)
            Button({h.send(teamAction("apply").put("consent",consent).put("role",role).put("experience",experience)
                .put("note",note).put("profile",profile.encode())){h.showForm=false}},
                Modifier.fillMaxWidth(),enabled=consent && profile.nickname.isNotBlank()&&!h.sending){Text("提交申请")}
        }
    }
}
