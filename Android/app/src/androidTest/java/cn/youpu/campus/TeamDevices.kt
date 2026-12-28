package cn.youpu.campus

import android.app.Instrumentation
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

// Emulator-only. The isolated harness supplies one disposable synthetic session per device.
internal fun Instrumentation.verifyTeamDevices(role:String){
    val folder=targetContext.cacheDir
    val ca=File(folder,"teams-test-ca.pem")
    val session=File(folder,"teams-test-session")
    val cert=ca.inputStream().use{CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate}
    val api=CampusApi(lazy{CampusTransport("127.0.0.1:30779",cert,null,student=true)})
    val token=session.readText().trim()
    session.delete()
    ca.delete()
    runBlocking {
        withTimeout(150000L){
            suspend fun get(query:String)=api.authenticated("teams$query","GET",null,token)
            var id=""
            suspend fun send(op:String,block:JSONObject.()->Unit={}):JSONObject{
                val body=teamAction(op).apply{if(id.isNotEmpty())put("id",id);block()}
                return api.authenticated("teams","POST",body,token)
            }
            suspend fun waitFor(query:String,test:(JSONObject)->Boolean):JSONObject{
                while(true){
                    val pkt=get(query)
                    if(test(pkt))return pkt
                    delay(600)
                }
            }
            val profile=AccountAppearance(if(role=="captain")"队长甲" else "同学乙").encode()
            if(role=="captain"){
                val at=nowTeam()+3600
                val info=JSONObject().put("kind","运动").put("capacity",2).put("custom","").put("note","")
                    .put("deadline",at-600).put("start",at).put("end",at+3600)
                    .put("fields",JSONArray(listOf("羽毛球","体育馆","进阶","休闲","自带装备")))
                id=send("create"){put("colleges",JSONArray());put("info",info);put("profile",profile)}.getString("id")
                send("chat"){put("nonce",UUID.randomUUID().toString());put("body","入队前")}
                send("pin"){put("nonce",UUID.randomUUID().toString());put("body","虚构集合点")}
                val req=waitFor("?id=$id&view=requests"){it.getJSONObject("team").rows("requests").isNotEmpty()}
                    .getJSONObject("team").rows("requests").single()
                send("accept"){put("target",req.getString("id"))}
                val replay=waitFor("?id=$id&view=chat"){it.rows("posts").size==2}
                check(replay.rows("posts").last().getString("body")=="入队后")
                waitFor("?id=$id&view=members"){it.getJSONObject("team").rows("members").all{m->m.optBoolean("confirmed")}}
                send("end")
            }else{
                id=waitFor("?kind=%E8%BF%90%E5%8A%A8"){it.rows("items").isNotEmpty()}.rows("items").first().getString("id")
                check(!get("?id=$id").has("pin"))
                send("apply"){put("profile",profile);put("consent",true);put("role","队友");put("experience","第一次参加");put("note","")}
                val pkt=waitFor("?id=$id&view=chat"){it.getJSONObject("team").optBoolean("joined")}
                check(pkt.getJSONObject("pin").getString("body")=="虚构集合点"&&pkt.rows("posts").isEmpty())
                val key=UUID.randomUUID().toString()
                repeat(2){send("chat"){put("nonce",key);put("body","入队后")}}
                check(get("?id=$id&view=chat").rows("posts").size==1)
                send("confirm"){put("seq",pkt.getJSONObject("pin").getLong("seq"))}
            }
        }
    }
}
