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

internal fun firstFriendGap(items: List<JSONObject>, answers: JSONObject) =
    items.indexOfFirst { answers.isNull(it.getString("id")) }.let { if (it < 0) items.size else it }

internal fun friendExtraQuestions(items: List<JSONObject>, answers: JSONObject, core: Int): List<Int> {
    if (firstFriendGap(items,answers) < core) return emptyList()
    return items.indices.filter { items[it].optBoolean("weekly",true) && answers.isNull(items[it].getString("id")) }.take(2)
}

internal fun friendGroupEnd(items: List<JSONObject>, index: Int) =
    index == 3 || index == 7 || index == items.lastIndex ||
        items[index].field("group") != items[index + 1].field("group")

internal fun friendPriorities(answers: JSONObject, marked: List<String>) =
    marked.distinct().filterNot { answers.isNull(it) }.take(2)

internal fun friendOpeners(chat: JSONObject): List<String> = buildList {
    val activity = chat.rows("commonActivities").firstOrNull()?.field("name").orEmpty()
    if (activity.isNotBlank()) add("你平时喜欢在哪里参加「$activity」活动？")
    val peer = chat.obj("peer")
    if (peer.optBoolean("showInterests", true)) {
        peer.strings("interests").firstOrNull { it.isNotBlank() && it != activity }?.let {
            add("你是怎么喜欢上「$it」的？")
        }
    }
    val answer = chat.field("weeklyAnswer").trim()
    if (answer.isNotEmpty()) add("看到你本周写的「${answer.take(30)}${if (answer.length > 30) "…" else ""}」，愿意多聊聊吗？")
    addAll(listOf("最近食堂有什么好吃的推荐吗？", "学校里你最喜欢哪个角落？", "如果明天放假，你想怎么过？"))
}.take(3)
