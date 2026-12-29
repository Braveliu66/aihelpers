package cn.youpu.campus

import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.json.JSONObject

internal val friendModes = linkedMapOf("friendship" to "交朋友", "partner" to "找搭子", "combined" to "综合")
internal val genders = linkedMapOf("male" to "男生", "female" to "女生", "any" to "不限")
internal val campusZone: ZoneId = ZoneId.of("Asia/Shanghai")
internal fun friendDate(ms: Long, format: String = "MM-dd HH:mm"): String =
    DateTimeFormatter.ofPattern(format).withZone(campusZone).format(Instant.ofEpochMilli(ms))
internal fun matchGender(mode: String, own: String, selected: String?): String = selected ?: when {
    own != "female" && own != "male" -> "any"
    mode == "partner" -> own
    mode == "combined" -> if (own == "female") "male" else "female"
    else -> "any"
}

internal fun friendshipFile(owner: String, bucket: String) = "friends-" + readOwner(owner, bucket)
internal fun invitationOrigin(id: String) = "friend:" + UUID.fromString(id)
internal fun compatibleModelUrl(address: String) = runCatching {
    val uri = URI(address)
    uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
        uri.query == null && uri.fragment == null && uri.port <= 65535
}.getOrDefault(false)

internal fun friendJson(vararg values: Pair<String,Any?>) =
    JSONObject().apply { values.forEach { (key,value) -> put(key,value) } }
internal fun JSONObject.field(key: String, fallback: String = "") =
    if (isNull(key)) fallback else optString(key, fallback)
internal fun JSONObject.obj(key: String) = optJSONObject(key) ?: JSONObject()
internal fun JSONObject.cloneJson() = JSONObject(toString())

internal val friendSources = linkedMapOf("profile" to "个人介绍", "questionnaire" to "性格问答",
    "interests" to "兴趣爱好", "journal" to "每日复盘", "focus" to "专注记录", "tasks" to "本地待办",
    "activities" to "搭子需求")
internal val traitNames = linkedMapOf("values" to "价值观", "communication" to "沟通方式",
    "socialPreference" to "相处偏好", "activityGoals" to "活动目的", "pace" to "生活节奏", "interests" to "兴趣")
internal fun traitGroup(key: String) = when (key) {
    "interests" -> ""
    "activityGoals", "pace" -> "partner"
    else -> "friendship"
}
internal fun JSONObject.trait(key: String) = if (key == "interests") strings(key) else obj(traitGroup(key)).strings(key)

internal fun shouldNotifyFriend(kind: String, ref: String?, thread: String?, visible: Boolean) =
    kind != "message" || thread == null || ref != thread || !visible

internal fun enoughFriendAnswers(items:List<JSONObject>,answers:JSONObject):Boolean {
    val answered=items.filter{!answers.isNull(it.getString("id"))}
    return answered.size>=4 && answered.map{it.getString("dimension")}.distinct().size>=2
}
