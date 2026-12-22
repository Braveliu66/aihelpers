package cn.aihelper.campus

import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import java.util.concurrent.TimeUnit

data class Article(
    val title: String,
    val published_on: String,
    val publisher: String?,
    val url: String
)
data class Section(val status: String, val last_success: String?, val items: List<Article>)
data class Feed(val notices: Section, val lectures: Section)

interface CampusApi {
    @GET("api/v1/feed")
    suspend fun feed(): Feed
}

fun isArticle(url: String) =
    Regex("""https://today\.hitwh\.edu\.cn/\d{4}/\d{4}/c\d+a\d+/page\.htm""").matches(url)

fun isLocalHost(host: String): Boolean {
    val ip = host.split(".").map { part ->
        val number = part.toIntOrNull() ?: return false
        if (number !in 0..255 || number.toString() != part) return false
        number
    }
    return ip.size == 4 && (host == "127.0.0.1" || ip[0] == 10 ||
        (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 192 && ip[1] == 168))
}

private val client = OkHttpClient.Builder()
    .callTimeout(8, TimeUnit.SECONDS)
    .followRedirects(false)
    .build()

fun campusApi(host: String): CampusApi {
    require(isLocalHost(host))
    return Retrofit.Builder()
        .client(client)
        .baseUrl("https://$host:8443/")
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(CampusApi::class.java)
}
