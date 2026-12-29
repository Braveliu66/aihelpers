package cn.youpu.campus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal data class PublicAuthor(
    val name: String, val avatarVersion: String = "", val orgId: String = "", val verified: Boolean = false
) {
    val revoked get() = orgId.isNotBlank() && !verified
    override fun toString() = "PublicAuthor"
}

internal fun publicAuthor(row: JSONObject?, fallback: String) = PublicAuthor(
    row?.optString("nickname") ?: fallback,
    if (row == null || row.isNull("avatarVersion")) "" else row.getString("avatarVersion"),
    if (row == null || row.isNull("orgId")) "" else row.getString("orgId"),
    row?.optBoolean("orgVerified") == true
)

@Composable
internal fun PublisherAvatar(author: PublicAuthor, size: Int) {
    val store = LocalPublisher.current
    var image by remember(store, author.avatarVersion) { mutableStateOf("") }
    LaunchedEffect(store, author.avatarVersion) {
        if (store != null && author.avatarVersion.isNotEmpty()) {
            try {
                image = store.avatar(author.avatarVersion)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { image = "" }
        }
    }
    val profile = AccountAppearance(if (author.name == "校园同学") "" else author.name, image)
    AccountAvatar(profile,author.name,size)
}

@Composable
internal fun PublishedBy(byline: JSONObject, modifier: Modifier = Modifier, large: Boolean = false) =
    PublishedBy(publicAuthor(byline, "校园同学"), modifier, large)

@Composable
internal fun PublishedBy(author: PublicAuthor, modifier: Modifier = Modifier, large: Boolean = false) {
    Row(modifier,verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        PublisherAvatar(author,if (large) 34 else 22)
        Text(author.name,Modifier.weight(1f,fill=false),fontWeight = FontWeight.SemiBold,
            fontSize = if (large) 15.sp else 12.sp,maxLines = 1,overflow = TextOverflow.Ellipsis)
        if (author.orgId.isNotEmpty()) {
            Text(if (author.verified) "认证组织" else "发布时已认证", fontSize = 11.sp,
                color = if (author.verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun NewPublisher(selected: String, change: (String) -> Unit) {
    val store = LocalPublisher.current ?: return
    LaunchedEffect(store) { store.publishers() }
    if (store.organizations.isNotEmpty() || selected.isNotEmpty()) {
        PublisherChoice(store.organizations, selected, change)
        if (selected.isNotEmpty() && selected !in store.organizations)
            Text("该组织的发布权限已变化，请重新选择身份。",color=MaterialTheme.colorScheme.error)
    }
}
