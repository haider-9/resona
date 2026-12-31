package dev.haider.resona

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONException
import java.io.IOException
import java.net.*
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

data class ResultImage(val label: String, val thumb: String, val source: String,
                       val group: String? = null, val page: Long? = null, val credit: String = "",
                       val rendition: String? = null)
data class SearchPage(val images: List<ResultImage>, val next: Map<String, String> = emptyMap())
class ProviderError(val feedback: String, val code: Int = 0) : IOException(feedback)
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
fun browserSearch(query: String) = address("https://www.google.com/search", mapOf("tbm" to "isch", "q" to query.trim()))

private fun archive(host: String) = host == "archive.org" || host.endsWith(".archive.org")
fun checkedUrl(value: String): URL {
    val uri = try { URI(value) } catch (_: Exception) { invalid() }
    val host = uri.host?.lowercase() ?: invalid()
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443) ||
        !(archive(host) || host in setOf("musicbrainz.org", "coverartarchive.org",
            "commons.wikimedia.org", "upload.wikimedia.org"))) invalid()
    return uri.toURL()
}

fun redirect(from: URL, location: String): String {
    val target = URI(from.toString()).resolve(location)
    val host = target.host?.lowercase() ?: invalid()
    val art = from.host == "coverartarchive.org" || archive(from.host)
    if (host != from.host && !(art && archive(host))) invalid()
    // Some CAA Location headers still use legacy HTTP links. Never request them over HTTP.
    val next = if (art && (archive(host) || host == "coverartarchive.org") && target.scheme == "http")
        "https" + target.toString().removePrefix("http") else target.toString()
    return checkedUrl(next).toString()
}

data class Reply(val status: Int, val bytes: ByteArray = byteArrayOf(),
                 val location: String? = null, val retry: String? = null)

class ArtworkHttp(private val transport: suspend (URL, Int) -> Reply,
                  private val clock: () -> Long = System::currentTimeMillis) {
    private val blocked = ConcurrentHashMap<String, Long>()
    private val brainz = Mutex()
    private var next = 0L

    suspend fun get(url: String, limit: Int): ByteArray {
        var current = checkedUrl(url)
        repeat(6) {
            currentCoroutineContext().ensureActive()
            val host = current.host.lowercase()
            val service = if (archive(host)) "coverartarchive.org" else host
            suspend fun request(): Reply {
                val wait = (blocked[service] ?: 0) - clock()
                if (wait > 0) throttled(wait)
                val reply = transport(current, limit)
                if (reply.status == 429 || (reply.status == 503 && (reply.retry != null || service == "coverartarchive.org"))) {
                    val seconds = reply.retry?.trim()?.toLongOrNull()
                    val date = runCatching { ZonedDateTime.parse(reply.retry, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() }.getOrNull()
                    val delay = (seconds?.coerceIn(1, Long.MAX_VALUE / 2000)?.times(1000)
                        ?: date?.minus(clock()) ?: 60000).coerceAtLeast(1000)
                    blocked.merge(service, clock() + delay, ::maxOf)
                    throttled(delay)
                }
                return reply
            }
            val reply = if (host == "musicbrainz.org") brainz.withLock {
                delay((next - clock()).coerceAtLeast(0))
                next = clock() + 1050
                request()
            } else request()
            when (reply.status) {
                200 -> return reply.bytes
                301, 302, 303, 307, 308 -> current = checkedUrl(redirect(current, reply.location ?: invalid()))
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
    private val commons = "https://commons.wikimedia.org/w/api.php"
    private val fields = mapOf("action" to "query", "format" to "json", "formatversion" to "2",
        "prop" to "imageinfo", "iiprop" to "url|mime|extmetadata",
        "iiextmetadatafilter" to "Artist|Credit|LicenseShortName")
    private suspend fun json(url: String): JSONObject {
        val root = JSONObject(String(http.get(url, 2 * 1024 * 1024), Charsets.UTF_8))
        if (root.has("error") || root.has("errors")) {
            if (root.optJSONObject("error")?.optString("code") in setOf("ratelimited", "maxlag"))
                throw ProviderError("Provider is busy. Wait before retrying.", 429)
            throw ProviderError("The provider rejected this search. Try simpler terms or another source.")
        }
        return root
    }
    private fun thumbnail(info: JSONObject, preview: Boolean = false): String? {
        val uri = info.optString("thumburl")
        if (!info.optString("mime").startsWith("image/") || (!preview && uri == info.optString("url"))) return null
        return uri.takeIf { runCatching { checkedUrl(it).host == "upload.wikimedia.org" }.getOrDefault(false) }
    }
    suspend fun images(query: String, continuation: Map<String, String> = emptyMap()): SearchPage {
        val root = json(address(commons, fields + mapOf("generator" to "search", "gsrnamespace" to "6",
            "gsrsearch" to query, "gsrlimit" to "12", "iiurlwidth" to "250") + continuation))
        val pages = root.optJSONObject("query")?.optJSONArray("pages")
            ?: if (root.has("batchcomplete") && !root.has("query")) return SearchPage(emptyList()) else invalid()
        val results = buildList {
            for (i in 0 until pages.length()) {
                val page = pages.optJSONObject(i) ?: continue
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val url = thumbnail(info) ?: continue
                val id = page.optLong("pageid", -1).takeIf { it > 0 } ?: continue
                val details = info.optJSONObject("extmetadata")
                fun detail(name: String) = details?.optJSONObject(name)?.optString("value").orEmpty()
                    .take(2048).replace(Regex("<[^>]*>"), "").replace("&amp;", "&").trim().take(260)
                val credit = listOf(detail("Artist").ifBlank { detail("Credit") }, detail("LicenseShortName"))
                    .filter(String::isNotEmpty).joinToString(" · ")
                val source = info.optString("descriptionurl").takeIf {
                    runCatching { checkedUrl(it).host == "commons.wikimedia.org" }.getOrDefault(false)
                } ?: "https://commons.wikimedia.org/?curid=$id"
                add(ResultImage(page.optString("title", "Commons image").removePrefix("File:"), url, source,
                    page = id, credit = credit))
            }
        }
        val token = root.optJSONObject("continue")
        val more = listOf("gsroffset", "continue", "iicontinue").mapNotNull { key ->
            token?.optString(key)?.takeIf(String::isNotBlank)?.let { key to it }
        }.toMap()
        if (pages.length() > 0 && results.isEmpty() && more.isEmpty())
            throw ProviderError("No usable Wikimedia thumbnails. Try another search.")
        return SearchPage(results, more)
    }
    suspend fun albums(query: String): SearchPage {
        val terms = query.trim().split(Regex("\\s+")).joinToString(" AND ") { word ->
            val escaped = word.map { if (it in "+-&|!(){}[]^\"~*?:\\/") "\\$it" else "$it" }.joinToString("")
            "(releasegroup:\"$escaped\" OR artist:\"$escaped\")"
        }
        val root = json(address("https://musicbrainz.org/ws/2/release-group/",
            mapOf("query" to terms, "fmt" to "json", "limit" to "12")))
        val groups = root.getJSONArray("release-groups")
        val results = buildList {
            for (i in 0 until groups.length()) {
                val group = groups.optJSONObject(i) ?: continue
                val id = group.optString("id")
                if (!id.matches(Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))) continue
                val artist = group.optJSONArray("artist-credit")?.optJSONObject(0)?.optString("name").orEmpty()
                val label = listOf(group.optString("title"), artist).filter(String::isNotBlank).joinToString(" · ")
                add(ResultImage(label, "",
                    "https://musicbrainz.org/release-group/$id", group = id, credit = "Cover Art Archive · MusicBrainz"))
            }
        }
        if (groups.length() > 0 && results.isEmpty()) invalid()
        return SearchPage(results.distinctBy { it.group })
    }
    // A MusicBrainz match is only a candidate. Resolve actual front art before offering it.
    suspend fun resolve(image: ResultImage): ResultImage? {
        val id = image.group ?: return image
        val root = json("https://coverartarchive.org/release-group/$id")
        val images = root.getJSONArray("images")
        val front = (0 until images.length()).mapNotNull { images.optJSONObject(it) }
            .firstOrNull { it.optBoolean("front") } ?: return null
        val thumbnails = front.optJSONObject("thumbnails") ?: return null
        fun rendition(vararg sizes: String) = sizes.firstNotNullOfOrNull { key ->
            val url = thumbnails.optString(key)
            if (url.isBlank()) null else runCatching {
                redirect(URL("https://coverartarchive.org/"), url)
            }.getOrNull()
        }
        val thumb = rendition("250", "small", "500", "large") ?: return null
        return image.copy(thumb = thumb, rendition = rendition("1200", "500", "large") ?: thumb)
    }

    suspend fun <T> image(url: String, pixels: Int, decode: (ByteArray, Int) -> T): T {
        val bytes = http.get(url, 16 * 1024 * 1024)
        currentCoroutineContext().ensureActive()
        return try { decode(bytes, pixels) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw ProviderError("Invalid image. Try another result.") }
    }

    suspend fun preview(image: ResultImage): String {
        image.rendition?.let { return it }
        val root = json(address(commons, fields + mapOf("pageids" to image.page.toString(), "iiurlwidth" to "960")))
        val pages = root.getJSONObject("query").getJSONArray("pages")
        val page = (0 until pages.length()).mapNotNull { pages.optJSONObject(it) }
            .firstOrNull { it.optLong("pageid", -1) == image.page } ?: return image.thumb
        val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return image.thumb
        return thumbnail(info, preview = true) ?: image.thumb
    }
}
