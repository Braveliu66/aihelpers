package cn.youpu.campus

fun accountError(name: String, password: String, confirmation: String?): String? {
    val username = name.trim().lowercase()
    return when {
        username.codePointCount(0, username.length) !in 3..32 -> "用户名需 3–32 个字符。"
        !username.matches(Regex("[\\p{L}\\p{N}_-]+")) -> "用户名只能包含汉字、字母、数字、下划线或短横线。"
        password.codePointCount(0, password.length) !in 8..128 || password.isBlank() -> "请输入 8–128 个字符的密码，不能全是空格。"
        confirmation != null && password != confirmation -> "两次输入的密码不一致。"
        else -> null
    }
}
