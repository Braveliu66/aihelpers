package cn.youpu.campus

internal enum class CompanionScene { Idle, Thinking, Reply, Advice, Focus, Celebrate, Rest, Listen, Explain }

// 只选本轮表情，不推断心情、不标记任务，也不改变自动提醒策略。
internal fun replyScene(question: String): CompanionScene = when {
    listOf("听我说", "听我讲", "想倾诉", "别给建议", "只想聊聊").any(question::contains) -> CompanionScene.Listen
    listOf("想休息", "要休息", "歇一会", "晚安").any(question::contains) -> CompanionScene.Rest
    listOf("讲解", "解释一下", "怎么解", "教教我", "怎么做这道题").any(question::contains) -> CompanionScene.Explain
    (question.startsWith("我完成了") || question.startsWith("我做完了")) &&
        question.none { it in "吗？?" } -> CompanionScene.Celebrate
    else -> CompanionScene.Reply
}
