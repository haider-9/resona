package dev.haider.resona

import java.io.IOException
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.*

internal data class Verse(val ms: Long, val words: String)
internal data class LyricsResult(val lines: List<Verse> = emptyList(), val message: String = "", val retry: Boolean = false)
internal data class LyricsQuery(val title: String, val artist: String, val album: String, val seconds: Long)

private val stamp = Regex("""\[(\d{1,4}):([0-5]\d)(?:[.:](\d{1,3}))?]""")
private val offset = Regex("""(?i)\[offset:\s*([+-]?\d+)]""")
internal fun parseLrc(raw: String): List<Verse> {
    val shift = offset.find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val groups = sortedMapOf<Long, MutableSet<String>>()
    for (line in raw.lineSequence()) {
        val words = line.replace(stamp, "").replace(offset, "").trim()
        for (match in stamp.findAll(line)) {
            val (m,s,f) = match.destructured
            val ms = (m.toLong()*60+s.toLong())*1000 + f.padEnd(3,'0').toLong() - shift
            if (groups.size >= 5000) break
            groups.getOrPut(ms.coerceAtLeast(0)) { linkedSetOf() }.add(words)
        }
    }
    return groups.map { (ms, words) -> Verse(ms, words.filter(String::isNotEmpty).joinToString("\n")) }
}
internal fun List<Verse>.currentVerse(ms: Long): Int {
    val index = binarySearchBy(ms) { it.ms }
    return if (index >= 0) index else -index - 2
}

internal fun decodeLyrics(obj: JSONObject): LyricsResult? {
    fun field(key: String) = if (obj.isNull(key)) "" else obj.optString(key).trim()
    val timed = parseLrc(field("syncedLyrics"))
    if (timed.any { it.words.isNotEmpty() }) return LyricsResult(timed)
    val plain = field("plainLyrics")
    if (plain.isNotEmpty()) return LyricsResult(plain.lines().map { Verse(-1, it) })
    return if (obj.optBoolean("instrumental")) LyricsResult(message = "Instrumental track") else null
}

internal fun matchLyrics(query: LyricsQuery, results: JSONArray): LyricsResult? =
    (0 until results.length()).mapNotNull { results.optJSONObject(it) }
        .filter { it.optString("trackName").trim().equals(query.title,true) &&
            it.optString("artistName").trim().equals(query.artist,true) &&
            (query.seconds <= 0 || abs(it.optDouble("duration") - query.seconds) <= 3) }
        .sortedByDescending { it.optString("albumName").equals(query.album,true) }
        .mapNotNull(::decodeLyrics).maxByOrNull { if ((it.lines.firstOrNull()?.ms ?: -1) >= 0) 1 else 0 }

internal object LyricsSource {
    private val cache = object : LinkedHashMap<LyricsQuery,LyricsResult>(20,0.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LyricsQuery,LyricsResult>) = size > 20
    }
    private class Limited : IOException()
    private suspend fun fetch(path: String, params: Map<String,String>): String? {
        val conn = URL(address("https://lrclib.net/api/$path", params)).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 6000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent","Resona (https://github.com/haider-9/resona)")
            conn.setRequestProperty("Accept","application/json")
            when (conn.responseCode) {
                404 -> return null
                429 -> throw Limited()
                200 -> Unit
                else -> throw IOException()
            }
            return conn.inputStream.bufferedReader().use { input ->
                val out = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.length + n > 2000000) throw IOException()
                    out.append(buf,0,n)
                }
                out.toString()
            }
        } finally { conn.disconnect() }
    }

    suspend fun load(q: LyricsQuery, request: suspend (String, Map<String, String>) -> String? = ::fetch): LyricsResult = withContext(Dispatchers.IO) {
        synchronized(cache) { cache[q] }?.let { return@withContext it }
        val params = mapOf("track_name" to q.title, "artist_name" to q.artist)
        try {
            val exact = if (q.album.isNotBlank() && q.seconds > 0)
                request("get", params + mapOf("album_name" to q.album, "duration" to q.seconds.toString()))
                    ?.let { decodeLyrics(JSONObject(it)) } else null
            currentCoroutineContext().ensureActive()
            val result = exact ?: request("search", params)?.let { matchLyrics(q, JSONArray(it)) }
            if (result != null) synchronized(cache) { cache[q] = result }
            result ?: LyricsResult(message = "No matching lyrics on LRCLIB", retry = true)
        } catch (e: CancellationException) { throw e }
        catch (e: Limited) { LyricsResult(message = "LRCLIB is busy. Try again later.", retry = true) }
        catch (e: Exception) { LyricsResult(message = "Couldn’t load lyrics. Check your connection.", retry = true) }
    }
}

internal data class SavedLyrics(val title: String, val artist: String, val result: LyricsResult)

internal class LyricsStore(private val directory: File) {
    // Playback duration can be unknown when reopening a track.
    private fun file(track: Track): File {
        val key = JSONArray(listOf(track.id, track.title, track.artist, track.album)).toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(directory, digest.joinToString("") { "%02x".format(it) } + ".json")
    }

    suspend fun read(track: Track): SavedLyrics? = withContext(Dispatchers.IO) {
        try {
            val source = file(track)
            if (!source.isFile) return@withContext null
            val data = JSONObject(source.readText())
            val rows = data.getJSONArray("lines")
            val lines = List(rows.length()) { index ->
                val row = rows.getJSONArray(index)
                Verse(row.getLong(0), row.getString(1))
            }
            if (lines.isEmpty()) return@withContext null
            SavedLyrics(data.getString("title"), data.getString("artist"), LyricsResult(lines))
        } catch (_: IOException) { null }
        catch (_: org.json.JSONException) { null }
    }

    suspend fun load(track: Track, query: LyricsQuery): LyricsResult = withContext(Dispatchers.IO) {
        val result = LyricsSource.load(query)
        if (result.lines.isEmpty()) return@withContext result
        try {
            directory.mkdirs()
            val rows = JSONArray()
            for (line in result.lines) rows.put(JSONArray().put(line.ms).put(line.words))
            val data = JSONObject().put("title", query.title).put("artist", query.artist).put("lines", rows)
            val temp = File.createTempFile("lyrics", ".tmp", directory)
            try {
                temp.writeText(data.toString())
                Files.move(temp.toPath(), file(track).toPath(), StandardCopyOption.ATOMIC_MOVE)
            } finally {
                temp.delete()
            }
        } catch (_: IOException) {
            // Still display the download if the device is out of space.
        }
        result
    }
}
