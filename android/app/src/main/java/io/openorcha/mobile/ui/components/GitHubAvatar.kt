package io.openorcha.mobile.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import io.openorcha.mobile.domain.GitHubAvatarUrl
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pictures already read this session, by address (a failed read is not kept, so it retries later). */
private val avatarCache = ConcurrentHashMap<String, ImageBitmap>()

/**
 * A person's GitHub picture (iPhone AgentAvatar with githubLogin): GitHub serves it at
 * `https://github.com/<login>.png`. Shows the initials avatar until the picture arrives,
 * and keeps it when there is no login or the read fails.
 */
@Composable
fun GitHubAvatar(login: String?, name: String, size: Dp, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceIn(32, 256)
    val url = GitHubAvatarUrl.of(login, px)
    val image by produceState(url?.let { avatarCache[it] }, url) {
        if (url == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8_000; c.readTimeout = 8_000
                c.inputStream.use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
            }.getOrNull()
        }?.also { avatarCache[url] = it }
    }
    val img = image
    if (img == null) {
        LAvatar(name, modifier = modifier, isAI = false, size = size)
    } else {
        Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.size(size).clip(CircleShape))
    }
}
