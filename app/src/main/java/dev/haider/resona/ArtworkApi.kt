package dev.haider.resona

import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONException
import java.io.IOException
import java.net.*
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

enum class ArtworkSource(val label: String, val description: String) {
    ITUNES("iTunes", "Album and single covers from Apple iTunes"),
    DEEZER("Deezer", "Album and single covers from Deezer")
}

data class ResultImage(val label: String, val thumb: String, val source: String,
                       val credit: String = "", val rendition: String? = null)
data class SearchPage(val images: List<ResultImage>, val next: Map<String, String> = emptyMap())
open class ProviderError(val feedback: String, val code: Int = 0) : IOException(feedback)
private fun invalid(): Nothing = throw ProviderError("Invalid response from the artwork provider. Retry or switch sources.")

fun feedback(e: Exception) = when (e) {
    is ProviderError -> e.feedback
    is SocketTimeoutException, is TimeoutCancellationException -> "Connection timed out. Try again."
    is UnknownHostException, is ConnectException, is NoRouteToHostException -> "Offline or provider unreachable. Check your connection."
    is JSONException -> "Invalid response from the artwork provider. Retry or switch sources."
    else -> "Could not load artwork. Check your connection or choose from device."
}

fun address(base: String, parameters: Map<String, String>): String {
    fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    return base + parameters.entries.joinToString("&", "?") { encode(it.key) + "=" + encode(it.value) }
}
fun browserSearch(query: String) = address("https://www.google.com/search", mapOf("udm" to "2", "q" to query.trim()))

private fun mzstatic(host: String) = host == "mzstatic.com" || host.endsWith(".mzstatic.com")
fun checkedUrl(value: String): URL {
    val uri = try { URI(value) } catch (_: Exception) { invalid() }
    val host = uri.host?.lowercase() ?: invalid()
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443) ||
        !(mzstatic(host) || host in setOf("itunes.apple.com", "api.deezer.com", "cdn-images.dzcdn.net"))) invalid()
    return uri.toURL()
}

fun redirect(from: URL, location: String): String {
    val target = URI(from.toString()).resolve(location)
    val host = target.host?.lowercase() ?: invalid()
    if (host != from.host.lowercase() && !(mzstatic(from.host.lowercase()) && mzstatic(host))) invalid()
    return checkedUrl(target.toString()).toString()
}

data class Reply(val status: Int, val bytes: ByteArray = byteArrayOf(),
                 val location: String? = null, val retry: String? = null)

class ArtworkHttp(private val transport: suspend (URL, Int) -> Reply,
                  private val clock: () -> Long = System::currentTimeMillis) {
    private val blocked = ConcurrentHashMap<String, Long>()

    suspend fun get(url: String, limit: Int): ByteArray {
        var current = checkedUrl(url)
        repeat(6) {
            currentCoroutineContext().ensureActive()
            val host = current.host.lowercase()
            suspend fun request(): Reply {
                val wait = (blocked[host] ?: 0) - clock()
                if (wait > 0) throttled(wait)
                val reply = transport(current, limit)
                if (reply.status == 429 || (reply.status == 503 && reply.retry != null)) {
                    val seconds = reply.retry?.trim()?.toLongOrNull()
                    val date = runCatching { ZonedDateTime.parse(reply.retry, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() }.getOrNull()
                    val delay = (seconds?.coerceIn(1, Long.MAX_VALUE / 2000)?.times(1000)
                        ?: date?.minus(clock()) ?: 60000).coerceAtLeast(1000)
                    blocked.merge(host, clock() + delay, ::maxOf)
                    throttled(delay)
                }
                return reply
            }
            val reply = request()
            when (reply.status) {
                200 -> return reply.bytes
                301, 302, 303, 307, 308 -> current = checkedUrl(redirect(current, reply.location ?: invalid()))
                400 -> throw ProviderError("Invalid search (HTTP 400). Try fewer terms or switch sources.", 400)
                403 -> throw ProviderError("Access denied (HTTP 403). Try a different source or Google Images.", 403)
                424 -> throw ProviderError("The original image host is unavailable.", 424)
                404 -> throw ProviderError("Artwork unavailable. Try another image.", 404)
                in 500..599 -> throw ProviderError("Artwork server error. Try again later.", reply.status)
                else -> throw ProviderError("Provider rejected this request (${reply.status}). Try another source.", reply.status)
            }
        }
        invalid()
    }
    private fun throttled(ms: Long): Nothing =
        throw ProviderError("Provider rate limit. Retry in ${(ms + 999) / 1000} seconds.", 429)
}

class ArtworkApi(private val http: ArtworkHttp) {
    private suspend fun json(url: String): JSONObject {
        val root = JSONObject(String(http.get(url, 2 * 1024 * 1024), Charsets.UTF_8))
        if (root.has("error")) throw ProviderError("Artwork provider returned an error. Try fewer terms or switch source.")
        return root
    }

    private fun JSONObject.field(key: String) = if (isNull(key)) "" else optString(key).trim()
    private fun label(title: String, artist: String, album: String) =
        listOf(title, artist, album.takeUnless { it == title }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")

    suspend fun itunes(query: String): SearchPage {
        val root = json(address("https://itunes.apple.com/search", mapOf(
            "term" to query, "country" to "US", "entity" to "song", "limit" to "15")))
        val entries = root.getJSONArray("results")
        val images = buildList {
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                val art = item.field("artworkUrl100")
                if (!art.startsWith("https://")) continue
                val artist = item.field("artistName").take(120)
                val name = item.field("trackName").take(120)
                val album = item.field("collectionName").take(120)
                add(ResultImage(label(name, artist, album), art.replace("100x100bb", "600x600bb"),
                    item.field("trackViewUrl").ifBlank { "https://itunes.apple.com" },
                    credit = "iTunes · $artist", rendition = art.replace("100x100bb", "1200x1200bb")))
            }
        }
        return SearchPage(images.distinctBy { it.thumb })
    }

    suspend fun deezer(query: String): SearchPage {
        val root = json(address("https://api.deezer.com/search", mapOf("q" to query, "limit" to "15")))
        val entries = root.getJSONArray("data")
        val images = buildList {
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                val record = item.optJSONObject("album") ?: continue
                val full = record.field("cover_xl").ifBlank { record.field("cover_big") }
                val thumb = record.field("cover_medium").ifBlank { full }
                if (!full.startsWith("https://") || !thumb.startsWith("https://")) continue
                val artist = item.optJSONObject("artist")?.field("name").orEmpty().take(120)
                val title = item.field("title").take(120)
                val album = record.field("title").take(120)
                val id = record.optLong("id")
                add(ResultImage(label(title, artist, album), thumb, "https://www.deezer.com/album/$id",
                    credit = "Deezer · $artist", rendition = full))
            }
        }
        return SearchPage(images.distinctBy { it.thumb })
    }

    fun preview(image: ResultImage): String = image.rendition ?: image.thumb

    suspend fun <T> image(url: String, pixels: Int, decode: (ByteArray, Int) -> T): T {
        val bytes = http.get(url, 16 * 1024 * 1024)
        currentCoroutineContext().ensureActive()
        return try { decode(bytes, pixels) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw ProviderError("Invalid image. Try another result.") }
    }
}
