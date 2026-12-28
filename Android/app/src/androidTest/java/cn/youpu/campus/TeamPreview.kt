package cn.youpu.campus

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

// Only on a disposable emulator. No session, real profile or school data.
internal fun Instrumentation.previewTeams(){
    val activity = startActivitySync(Intent(targetContext,MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    val mode=mutableIntStateOf(0)
    val at=(nowTeam()/86400+1)*86400+39600
    fun sample(title:String,kind:String,total:Int,fields:List<String>)=JSONObject()
        .put("id",kind).put("title",title).put("kind",kind).put("count",total-1).put("capacity",total)
        .put("start",at).put("end",at+7200).put("finish",at+7200).put("deadline",at-1800)
        .put("fields",JSONArray(fields))
    val sport=sample("羽毛球双打","运动",4,listOf("羽毛球","体育馆","进阶","休闲","自带装备"))
    val competition=sample("数学建模","比赛",3,listOf("数学建模","编程","有参赛经验","冲击奖项"))
    runOnMainSync{
        activity.setContent{
            val scope=rememberCoroutineScope()
            val hub=remember{TeamHub(activity.application,"synthetic",scope,null).apply {
                list=listOf(sport,competition)
                setup=JSONObject("""{"templates":{"运动":[["羽毛球","篮球","乒乓球"],["体育馆","球场"],["水平不限","进阶"],["休闲","高强度"],["自带装备","可借装备"]]}}""")
                ready=true
            }}
            val journal=remember{JournalSession(activity,GUEST){false}}
            DisposableEffect(Unit){onDispose{journal.close()}}
            MintTheme{
                Surface(color=MaterialTheme.colorScheme.background){
                    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=12.dp)){
                        MintTopBar(listOf("临时组队","修改招募","详情")[mode.intValue],{}){
                            if(mode.intValue==0)TextButton({}){Text("我的队伍")}
                            TextButton({}){Text("刷新")}
                        }
                        when(mode.intValue){
                            0->TeamHall(hub,rememberLazyListState())
                            1->TeamForm(hub)
                            else->TeamRoom(hub,journal)
                        }
                    }
                }
            }
            LaunchedEffect(mode.intValue){
                hub.id="sample"
                hub.room=JSONObject(sport.toString()).put("joined",true).put("captain","队长·小林")
                    .put("members",JSONArray("""[{"confirmed":true},{"confirmed":true},{}]"""))
                hub.pin=JSONObject().put("body","提前十分钟到体育馆入口集合，3 号场。").put("seq",1)
                hub.posts=listOf(JSONObject().put("name","小林").put("created",at-7200).put("seq",2).put("body","我带羽毛球，大家带好球拍。"))
            }
        }
    }
    for(i in 0..2){
        runOnMainSync{mode.intValue=i}
        Thread.sleep(if(i==0)4500 else 2000)
        waitForIdleSync()
        lateinit var bitmap:Bitmap
        runOnMainSync{
            val view=activity.window.decorView
            bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
        }
        File(targetContext.cacheDir,"teams-$i.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
    }
    runOnMainSync{activity.finish()}
}
