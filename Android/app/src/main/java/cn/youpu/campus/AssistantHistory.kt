package cn.youpu.campus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class ChatThread(
    val isolated: Boolean,
    val id: String = UUID.randomUUID().toString(),
    val turns: List<Exchange> = emptyList(),
    val summary: ChatSummary? = null
) {
    val title get() = turns.firstOrNull()?.question?.replace('\n',' ')?.take(24) ?: "新对话"
}

internal fun encodeChats(chats: List<ChatThread>): JSONObject {
    val entries = JSONArray()
    for (chat in chats) {
        val turns = JSONArray()
        for (turn in chat.turns) {
            turns.put(JSONObject().put("q",turn.question).put("a",turn.answer.text)
                .put("origin",turn.origin).put("day",turn.day?.toString()).put("goal",turn.goalId)
                .put("forgotten",turn.forgotten).put("refs",JSONArray(turn.references.toList()))
                .put("links",JSONArray(turn.answer.sources)).put("tokens",turn.answer.tokens)
                .put("service",turn.service).put("mode",turn.mode.name).put("search",turn.search))
        }
        val summary = chat.summary?.let {
            JSONObject().put("service",it.service).put("covered",it.covered).put("text",it.text).put("method",it.method)
        }
        entries.put(JSONObject().put("id",chat.id).put("isolated",chat.isolated).put("turns",turns).put("summary",summary))
    }
    return JSONObject().put("items",entries)
}

internal fun decodeChats(value: JSONObject): List<ChatThread> = value.items().map { entry ->
    val turns = entry.getJSONArray("turns")
    ChatThread(entry.getBoolean("isolated"),entry.getString("id"),List(turns.length()) { i ->
        val turn = turns.getJSONObject(i)
        val links = turn.getJSONArray("links")
        val answer = Answer(turn.getString("a"),List(links.length(),links::getString).filter(::publicLink),turn.getInt("tokens"))
        val refs = turn.optJSONArray("refs")
        Exchange(turn.getString("q"),answer,turn.getString("service"),
            Thinking.valueOf(turn.getString("mode")),turn.getBoolean("search"),
            turn.optString("origin").ifBlank { entry.getString("id") + "/" + i },
            turn.optional("day")?.let(java.time.LocalDate::parse),turn.optString("goal"),
            turn.optBoolean("forgotten"),if (refs == null) emptySet() else List(refs.length(),refs::getString).toSet())
    },entry.optJSONObject("summary")?.let {
        ChatSummary(it.getString("service"),it.getInt("covered"),it.getString("text"),it.getString("method"))
    })
}
