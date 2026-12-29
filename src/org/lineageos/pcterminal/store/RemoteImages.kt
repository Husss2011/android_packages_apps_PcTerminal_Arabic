package org.lineageos.pcterminal.store

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Icons and screenshots from Flathub's media server, decoded once and kept while the store is open. */
object RemoteImages {
    private const val TIMEOUT_MS = 20_000
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val CACHE_BYTES = 48 * 1024 * 1024

    private val cache = object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    /** [maxSide] caps the decoded size: icons need little, screenshots more. */
    fun load(url: String, maxSide: Int): ImageBitmap? = cache.get(url) ?: runCatching { fetch(url, maxSide) }.getOrNull()?.also { cache.put(url, it) }

    fun peek(url: String): ImageBitmap? = cache.get(url)

    private fun fetch(url: String, maxSide: Int): ImageBitmap? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        val bytes = try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            connection.inputStream.use { it.readNBytes(MAX_BYTES) }
        } finally {
            connection.disconnect()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }
}

/** The image at [url] once it is loaded; null while it loads, when it fails, or without a url. */
@Composable
fun rememberRemoteImage(url: String?, maxSide: Int): State<ImageBitmap?> =
    produceState(url?.let(RemoteImages::peek), url) {
        if (url != null && value == null) value = withContext(Dispatchers.IO) { RemoteImages.load(url, maxSide) }
    }
