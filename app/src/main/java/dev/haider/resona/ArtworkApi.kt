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

enum class ArtworkSource(val label: String, val description: String) {
    OPENVERSE("Openverse", "Openverse · openly licensed images"),
    ALBUMS("Albums", "MusicBrainz and Cover Art Archive"),
    COMMONS("Commons", "Wikimedia Commons"),
    WIKIPEDIA("Wikipedia", "Free images from English Wikipedia articles")
}

data class ResultImage(val label: String, val thumb: String, val source: String,
                       val group: String? = null, val page: Long? = null, val credit: String = "",
                       val rendition: String? = null, val release: Boolean = false, val article: Boolean = false)
data class SearchPage(val images: List<ResultImage>, val next: Map<String, String> = emptyMap())
open class ProviderError(val feedback: String, val code: Int = 0) : IOException(feedback)
private class SearchRejected(code: String) : ProviderError(
    "Search rejected ($code). Try another source or report this code."
)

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

private fun archive(host: String) = host == "archive.org" || host.endsWith(".archive.org")
fun checkedUrl(value: String): URL {
    val uri = try { URI(value) } catch (_: Exception) { invalid() }
    val host = uri.host?.lowercase() ?: invalid()
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443) ||
        !(archive(host) || host in setOf("musicbrainz.org", "coverartarchive.org",
            "commons.wikimedia.org", "upload.wikimedia.org", "en.wikipedia.org", "api.openverse.org"))) invalid()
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
    private val commons = "https://commons.wikimedia.org/w/api.php"
    private val fields = mapOf("action" to "query", "format" to "json", "formatversion" to "2",
        "prop" to "imageinfo", "iiprop" to "url|mime|extmetadata",
        "iiextmetadatafilter" to "Artist|Credit|LicenseShortName")
    private suspend fun json(url: String): JSONObject {
        val root = JSONObject(String(http.get(url, 2 * 1024 * 1024), Charsets.UTF_8))
        if (root.has("error") || root.has("errors")) {
            val error = root.optJSONObject("error") ?: root.optJSONArray("errors")?.optJSONObject(0)
            val code = error?.optString("code")?.takeIf { it.matches(Regex("[a-zA-Z0-9_.-]{1,64}")) }
                ?: "API error"
            if (code in setOf("ratelimited", "maxlag", "readonly", "actionthrottledtext"))
                throw ProviderError("Provider is busy ($code). Wait before retrying.", 429)
            if (code in setOf("permissiondenied", "readapidenied", "blocked", "ipblocked", "badaccess"))
                throw ProviderError("Provider denied access ($code). Try another source.")
            throw SearchRejected(code)
        }
        return root
    }
    suspend fun openverse(query: String, continuation: Map<String, String> = emptyMap()): SearchPage {
        val number = continuation["page"]?.toIntOrNull()?.coerceIn(1, 10) ?: 1
        val root = json(address("https://api.openverse.org/v1/images/", mapOf(
            "q" to query, "page_size" to "10", "page" to number.toString(), "mature" to "false")))
        val entries = root.getJSONArray("results")
        val images = buildList {
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                if (item.optBoolean("mature")) continue
                val id = item.optString("id")
                if (!mbid.matches(id)) continue
                // Keep both requests on the Openverse image proxy. Never fetch arbitrary original URLs.
                val thumb = "https://api.openverse.org/v1/images/$id/thumb/"
                fun field(key: String) = if (item.isNull(key)) "" else item.optString(key).trim().take(200)
                val license = listOf(field("license").uppercase(), field("license_version"))
                    .filter(String::isNotEmpty).joinToString(" ")
                val credit = listOf(field("creator"), license, field("source"), "Openverse")
                    .filter(String::isNotEmpty).joinToString(" · ")
                add(ResultImage(field("title").ifBlank { "Openverse image" }, thumb,
                    "https://openverse.org/image/$id", credit = credit, rendition = "$thumb?full_size=true"))
            }
        }.distinctBy { it.thumb }
        val next = if (number < minOf(10, root.optInt("page_count", 1)))
            mapOf("page" to (number + 1).toString()) else emptyMap()
        return SearchPage(images, next)
    }

    private fun thumbnail(info: JSONObject, preview: Boolean = false): String? {
        val uri = info.optString("thumburl")
        if (!info.optString("mime").startsWith("image/") || (!preview && uri == info.optString("url"))) return null
        return uri.takeIf { runCatching { checkedUrl(it).host == "upload.wikimedia.org" }.getOrDefault(false) }
    }
    suspend fun images(query: String, continuation: Map<String, String> = emptyMap()): SearchPage {
        val root = try {
            json(address(commons, fields + mapOf("generator" to "search", "gsrnamespace" to "6",
                "gsrsearch" to query, "gsrlimit" to "12", "iiurlwidth" to "250") + continuation))
        } catch (e: SearchRejected) {
            // Split search and imageinfo so rejection of optional metadata cannot hide the files.
            val base = mapOf("action" to "query", "format" to "json", "formatversion" to "2")
            val list = json(address(commons, base + mapOf("list" to "search", "srnamespace" to "6",
                "srsearch" to query, "srlimit" to "12", "sroffset" to (continuation["gsroffset"] ?: "0"))))
            val hits = list.getJSONObject("query").getJSONArray("search")
            val ids = (0 until hits.length()).mapNotNull { hits.optJSONObject(it)?.optLong("pageid") }
                .filter { it > 0 }.distinct().take(12)
            if (ids.isEmpty()) return SearchPage(emptyList())
            val info = json(address(commons, base + mapOf("pageids" to ids.joinToString("|"),
                "prop" to "imageinfo", "iiprop" to "url|mime", "iiurlwidth" to "250")))
            val offset = list.optJSONObject("continue")?.optInt("sroffset", -1) ?: -1
            if (offset > 0) info.put("continue", JSONObject().put("gsroffset", offset))
            info
        }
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
    private val wikipedia = "https://en.wikipedia.org/w/api.php"
    private fun articleRequest(size: Int) = mapOf("action" to "query", "format" to "json",
        "formatversion" to "2", "prop" to "pageimages", "piprop" to "thumbnail",
        "pithumbsize" to size.toString(), "pilimit" to "12", "pilicense" to "free")

    private fun articleImage(page: JSONObject): String? {
        val url = page.optJSONObject("thumbnail")?.optString("source") ?: return null
        return url.takeIf { runCatching { checkedUrl(it).host == "upload.wikimedia.org" }.getOrDefault(false) }
    }

    suspend fun articles(query: String): SearchPage {
        val root = json(address(wikipedia, articleRequest(250) + mapOf("generator" to "search",
            "gsrsearch" to query, "gsrlimit" to "12")))
        val pages = root.optJSONObject("query")?.optJSONArray("pages")
            ?: if (root.has("batchcomplete")) return SearchPage(emptyList()) else invalid()
        val matches = (0 until pages.length()).mapNotNull { index ->
            val page = pages.optJSONObject(index) ?: return@mapNotNull null
            val id = page.optLong("pageid", -1).takeIf { it > 0 } ?: return@mapNotNull null
            val thumb = articleImage(page) ?: return@mapNotNull null
            ResultImage(page.optString("title"), thumb, "https://en.wikipedia.org/?curid=$id",
                page = id, credit = "Wikipedia · See the article image for credits and license", article = true)
        }
        return SearchPage(matches.distinctBy { it.thumb })
    }

    private val mbid = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    suspend fun albums(query: String, recordings: Boolean = false): SearchPage {
        val field = if (recordings) "recording" else "releasegroup"
        val endpoint = if (recordings) "recording" else "release-group"
        val terms = query.trim().split(Regex("\\s+")).joinToString(" AND ") { word ->
            val escaped = word.map { if (it in "+-&|!(){}[]^\"~*?:\\/") "\\$it" else "$it" }.joinToString("")
            "($field:\"$escaped\" OR artist:\"$escaped\")"
        }
        suspend fun lookup(expression: String) = json(address("https://musicbrainz.org/ws/2/$endpoint/",
            mapOf("query" to expression, "fmt" to "json", "limit" to "12")))
        val root = try { lookup(terms) } catch (e: SearchRejected) {
            val simple = query.replace(Regex("[^\\p{L}\\p{M}\\p{N} ]+"), " ").trim()
            if (simple.isBlank()) throw e
            lookup(simple.split(Regex("\\s+")).joinToString(" ") { "\"$it\"" })
        }
        if (recordings) {
            val songs = root.getJSONArray("recordings")
            val matches = linkedMapOf<String, ResultImage>()
            for (i in 0 until songs.length()) {
                val song = songs.optJSONObject(i) ?: continue
                val releases = song.optJSONArray("releases") ?: continue
                val artist = song.optJSONArray("artist-credit")?.optJSONObject(0)?.optString("name").orEmpty()
                for (j in 0 until releases.length()) {
                    val release = releases.optJSONObject(j) ?: continue
                    val id = release.optString("id")
                    if (!mbid.matches(id)) continue
                    matches[id] = ResultImage(listOf(release.optString("title"), artist)
                        .filter(String::isNotBlank).joinToString(" · "), "",
                        "https://musicbrainz.org/release/$id", group = id, release = true,
                        credit = "Cover Art Archive · MusicBrainz")
                    if (matches.size == 12) break
                }
                if (matches.size == 12) break
            }
            return SearchPage(matches.values.toList())
        }
        val groups = root.getJSONArray("release-groups")
        val results = buildList {
            for (i in 0 until groups.length()) {
                val group = groups.optJSONObject(i) ?: continue
                val id = group.optString("id")
                if (!mbid.matches(id)) continue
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
        val type = if (image.release) "release" else "release-group"
        val root = json("https://coverartarchive.org/$type/$id")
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
        if (image.article) {
            val root = json(address(wikipedia, articleRequest(960) + mapOf("pageids" to image.page.toString())))
            val page = root.optJSONObject("query")?.optJSONArray("pages")?.optJSONObject(0)
            return page?.let(::articleImage) ?: image.thumb
        }
        val root = json(address(commons, (fields - "iiextmetadatafilter") +
            mapOf("pageids" to image.page.toString(), "iiprop" to "url|mime", "iiurlwidth" to "960")))
        val pages = root.getJSONObject("query").getJSONArray("pages")
        val page = (0 until pages.length()).mapNotNull { pages.optJSONObject(it) }
            .firstOrNull { it.optLong("pageid", -1) == image.page } ?: return image.thumb
        val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return image.thumb
        return thumbnail(info, preview = true) ?: image.thumb
    }
}
