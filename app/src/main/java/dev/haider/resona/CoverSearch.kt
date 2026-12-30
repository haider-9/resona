package dev.haider.resona

import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ResultImage(val label: String, val thumb: String, val image: String, val source: String)

object CoverSearch {
    private val musicRequests = Mutex()
    private var lastRequest = 0L
    private val pool = java.util.concurrent.Semaphore(3)

    private fun download(address: String, maxBytes: Int = 16 * 1024 * 1024): ByteArray {
        var url = URL(address)
        repeat(6) {
            val host = url.host.lowercase()
            require(url.protocol == "https" && (host in setOf("commons.wikimedia.org", "upload.wikimedia.org",
                "musicbrainz.org", "coverartarchive.org", "archive.org") || host.endsWith(".archive.org")))
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 8000
                connection.readTimeout = 12000
                connection.setRequestProperty("User-Agent", "Resona/0.1.0 (https://github.com/haider-9/resona)")
                when (connection.responseCode) {
                    200 -> return connection.inputStream.use { it.limitedBytes(maxBytes) }
                    in 301..308 -> url = URL(url, connection.getHeaderField("Location") ?: error("Missing URL"))
                    429 -> throw IOException("Search is busy. Try again in a moment.")
                    else -> throw IOException("Image or search unavailable. Try a different result.")
                }
            } finally { connection.disconnect() }
        }
        throw IOException("Too many redirects.")
    }

    suspend fun bitmap(address: String, size: Int) = withContext(Dispatchers.IO) {
        pool.acquire()
        try { decode(download(address), size) } finally { pool.release() }
    }

    suspend fun search(text: String, albums: Boolean): List<ResultImage> = withContext(Dispatchers.IO) {
        val query = Uri.encode(text.trim())
        if (albums) musicRequests.withLock {
            val now = android.os.SystemClock.elapsedRealtime()
            delay((1100 - (now - lastRequest)).coerceAtLeast(0))
            lastRequest = android.os.SystemClock.elapsedRealtime()
            val url = "https://musicbrainz.org/ws/2/release-group/?query=$query&fmt=json&limit=18"
            val groups = JSONObject(String(download(url, 1024 * 1024), Charsets.UTF_8)).getJSONArray("release-groups")
            List(groups.length()) { index ->
                val group = groups.getJSONObject(index)
                val id = group.getString("id")
                val base = "https://coverartarchive.org/release-group/$id/front"
                val artist = group.optJSONArray("artist-credit")?.optJSONObject(0)?.optString("name")
                ResultImage(listOfNotNull(group.getString("title"), artist).joinToString(" · "),
                    "$base-250", "$base-500", "https://musicbrainz.org/release-group/$id")
            }
        } else {
            val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2" +
                "&generator=search&gsrnamespace=6&gsrlimit=24&gsrsearch=$query%20filetype%3Abitmap" +
                "&prop=imageinfo&iiprop=url%7Cmime&iiurlwidth=960"
            val json = JSONObject(String(download(url, 1024 * 1024), Charsets.UTF_8))
            if (json.has("error")) throw IOException("Search failed. Try a different phrase.")
            val pages = json.optJSONObject("query")?.optJSONArray("pages") ?: return@withContext emptyList()
            (0 until pages.length()).map { pages.getJSONObject(it) }.sortedBy { it.optInt("index") }
                .mapNotNull { page ->
                    val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return@mapNotNull null
                    val image = info.optString("thumburl").ifBlank { info.optString("url") }
                    if (!image.startsWith("https://upload.wikimedia.org/")) return@mapNotNull null
                    ResultImage(page.getString("title").removePrefix("File:").substringBeforeLast('.'),
                        image.replace("/960px-", "/250px-"), image, info.optString("descriptionurl"))
                }
        }
    }
}
