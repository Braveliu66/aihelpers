package cn.youpu.campus

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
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
    val key=mutableStateOf("")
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
                        MintTopBar(listOf("临时组队","修改招募","羽毛球双打（3人）","模型设置")[mode.intValue],{}){
                            if(mode.intValue==0)TextButton({}){Text("我的队伍")}
                            if(mode.intValue!=3)TextButton({}){Text(if(mode.intValue==2)"详情" else "刷新")}
                        }
                        when(mode.intValue){
                            0->TeamHall(hub,rememberLazyListState())
                            1->TeamForm(hub)
                            3->ModelKeyField(key.value,"API Key"){key.value=it}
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
                hub.tab="群聊"
                val now=nowTeam()
                fun post(seq:Int, name:String, body:String, ago:Long)=JSONObject().put("name",name)
                    .put("created",now-ago).put("seq",seq).put("own",name=="小夏").put("body",body)
                hub.posts=listOf(
                    post(2,"小林","我带羽毛球，大家带好球拍。",440).put("isInitiator",true),
                    post(3,"小夏","好",415),
                    post(4,"小陈","",98).put("recalled",true),
                    post(5,"小夏","时间按公告来吧。",78).put("reply",4),
                    post(6,"小林","好，明天见！",60).put("isInitiator",true),
                    post(7,"小夏","明天见",10)
                )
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
    try {
        previewStep("long-press")
        val last=previewNode { it.text?.toString()=="明天见" }
        var bubble=last
        while(!bubble.isLongClickable) bubble=checkNotNull(bubble.parent)
        check(bubble.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
        previewStep("chat-actions")
        for(label in listOf("复制","回复","撤回")) previewNode { it.text?.toString()==label }
        waitForIdleSync()
        Thread.sleep(400)
        val menu=checkNotNull(uiAutomation.takeScreenshot())
        File(targetContext.cacheDir,"teams-actions.png").outputStream().use{menu.compress(Bitmap.CompressFormat.PNG,100,it)}
        menu.recycle()
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        previewNode { it.text?.toString()=="明天见" }
        previewStep("chat-actions-closed")
        runOnMainSync{mode.intValue=3}
        verifyKeyField(activity,key)
    } catch(error:Exception) {
        val line=error.stackTrace.firstOrNull{it.fileName=="TeamPreview.kt"}?.lineNumber
        previewStep("TeamPreview.kt-$line")
        throw error
    } finally {
        runOnMainSync{activity.finish()}
    }
}

private fun Instrumentation.previewStep(step:String){
    sendStatus(0,Bundle().apply { putString(Instrumentation.REPORT_KEY_STREAMRESULT,"\nPREVIEW $step\n") })
}

internal fun Instrumentation.previewNode(match:(AccessibilityNodeInfo)->Boolean):AccessibilityNodeInfo {
    fun find(item:AccessibilityNodeInfo):AccessibilityNodeInfo? {
        if(match(item)) return item
        for(i in 0 until item.childCount) item.getChild(i)?.let { find(it)?.let { found -> return found } }
        return null
    }
    repeat(32){
        Thread.sleep(160)
        uiAutomation.rootInActiveWindow?.let { find(it)?.let { found -> return found } }
    }
    error("Preview control unavailable")
}

// 仅限一次性离线模拟器。输入和剪贴板都是虚构数据，密钥页不截图。
private fun Instrumentation.verifyKeyField(activity:MainActivity,key:State<String>){
    fun click(text:String){
        var target=previewNode { it.text?.toString()==text }
        while (!target.isClickable) target=checkNotNull(target.parent)
        check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        Thread.sleep(400)
        waitForIdleSync()
    }
    // 只比较输入区左半边，不包含按钮、系统栏和光标。临时缓冲区不会写入文件。
    val bounds=android.graphics.Rect()
    fun pixels():Bitmap {
        val image=Bitmap.createBitmap(bounds.width()/2,bounds.height(),Bitmap.Config.ARGB_8888)
        runOnMainSync {
            val canvas=Canvas(image)
            canvas.translate(-bounds.left.toFloat(),-bounds.top.toFloat())
            activity.window.decorView.draw(canvas)
        }
        return image
    }
    fun matches(mask:Bitmap):Boolean {
        val current=pixels()
        return try { current.sameAs(mask) } finally { current.recycle() }
    }
    try {
        previewStep("masked-default")
        previewNode { it.isPassword }
        runOnMainSync { copyChatText(targetContext,"   synthetic-preview-42  ") }
        previewStep("paste")
        click("粘贴")
        check(key.value=="synthetic-preview-42")
        previewStep("masked-paste")
        previewNode { it.isPassword }.getBoundsInScreen(bounds)
        val mask=pixels()
        try {
            click("显示")
            previewStep("visible")
            previewNode { it.text?.toString()=="隐藏" }
            check(!matches(mask) && key.value=="synthetic-preview-42")
            click("隐藏")
            previewStep("masked-toggle")
            previewNode { it.isPassword }
            check(matches(mask))
        } finally { mask.recycle() }
        runOnMainSync { copyChatText(targetContext,"invalid key") }
        previewStep("invalid-paste")
        click("粘贴")
        previewNode { it.text?.contains("请输入单行密钥")==true }
        check(key.value=="synthetic-preview-42")
        previewStep("key-checks-ok")
    } finally {
        runOnMainSync {
            if(android.os.Build.VERSION.SDK_INT>=28)
                targetContext.getSystemService(ClipboardManager::class.java).clearPrimaryClip()
        }
    }
}
