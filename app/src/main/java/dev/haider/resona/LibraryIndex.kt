package dev.haider.resona

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque

// IDs are immutable (including the URI strings from the original library).
// A location is an access route and can change without breaking a playlist.
data class Track(
    val id: String, val title: String, val artist: String = "", val album: String = "",
    val genre: String = "", val composer: String = "", val folder: String = "",
    val location: String = id, val taggedTitle: Boolean = true, val revision: Long = 0,
    val audioMime: String = "audio/mpeg"
) {
    val canEditCover get() = audioMime == "audio/mpeg"
    fun suggestion() = listOf(album.ifBlank { if (taggedTitle) title else "" }, artist)
        .filter { it.isNotBlank() }.joinToString(" ")
}

data class Source(val uri: String, val name: String, val recursive: Boolean, val status: String,
                  val durable: Boolean, val writable: Boolean, val count: Int = 0)
data class Document(val key: String, val uri: String, val name: String, val mime: String = "",
                    val folder: String = "", val modified: Long = 0, val bytes: Long = -1,
                    val directory: Boolean = false, val documentId: String = "") {
    fun candidate(): Boolean {
        if (directory) return false
        val type = mime.substringBefore(';').trim().lowercase()
        val extension = name.substringAfterLast('.', "").lowercase()
        return type.startsWith("audio/") || type == "application/ogg" || extension in audioExtensions ||
            (type in genericTypes && (extension.isEmpty() || extension == "bin"))
    }
}

// A name or a provider MIME is a discovery hint only. Probe the actual streams before indexing.
private val audioExtensions = setOf(
    "mp3", "mp2", "mp1", "mpa", "m4a", "m4b", "m4p", "mp4", "aac", "adts", "alac", "flac",
    "ogg", "oga", "opus", "wav", "wave", "rf64", "webm", "weba", "mka", "mkv", "amr", "awb",
    "3gp", "3gpp", "3ga", "3g2", "ac3", "ec3", "eac3", "ac4", "dts", "dtshd", "mid", "midi",
    "aif", "aiff", "aifc", "wma", "ape", "wv", "caf", "au", "m4s", "ts", "m2ts", "flv", "mov"
)
private val genericTypes = setOf("", "application/octet-stream", "application/binary", "binary/octet-stream", "*/*")

internal fun audioStream(types: List<String>): String {
    if (types.any { it.startsWith("video/") }) throw UnsupportedAudio()
    return types.firstOrNull { it.startsWith("audio/") } ?: throw UnsupportedAudio()
}

data class Route(val root: String, val uri: String, val folder: String, val modified: Long,
                 val bytes: Long, val available: Boolean = true)
data class Record(val key: String, val track: Track, val routes: List<Route>) {
    fun visible(readable: (Route) -> Boolean): Track? {
        val live = routes.filter { it.available }
        val route = live.firstOrNull(readable) ?: live.firstOrNull() ?: return null
        val path = live.firstOrNull { it.root.isNotEmpty() }?.folder ?: route.folder
        return track.copy(location = route.uri, folder = path)
    }

    fun encode(): String {
        val paths = JSONArray()
        routes.forEach { paths.put(JSONArray(listOf(it.root, it.uri, it.folder, it.modified, it.bytes, it.available))) }
        return JSONObject().put("uri", track.id).put("title", track.title).put("artist", track.artist)
            .put("album", track.album).put("genre", track.genre).put("composer", track.composer)
            .put("audioMime", track.audioMime).put("tagged", track.taggedTitle).put("revision", track.revision).put("routes", paths).toString()
    }

    companion object {
        fun decode(key: String, json: JSONObject): Record {
            val id = json.getString("uri")
            require(id.isNotBlank())
            val track = Track(id, json.getString("title"), json.optString("artist"), json.optString("album"),
                json.optString("genre"), json.optString("composer"), taggedTitle = json.optBoolean("tagged", false),
                revision = json.optLong("revision"),
                // All entries written before this field was introduced were MP3 imports.
                audioMime = json.optString("audioMime", "audio/mpeg"))
            val paths = json.optJSONArray("routes")
            val links = if (paths == null) listOf(Route("", id, json.optString("folder"), 0, -1))
            else List(paths.length()) { i ->
                val a = paths.getJSONArray(i)
                Route(a.getString(0), a.getString(1), a.getString(2), a.getLong(3), a.getLong(4), a.getBoolean(5))
            }
            return Record(key, track, links)
        }
    }
}

fun documentKey(authority: String?, documentId: String?, uri: String) =
    if (authority.isNullOrBlank() || documentId.isNullOrBlank()) "uri:$uri"
    else "doc:${authority.length}:$authority$documentId"

fun migrateLibrary(json: String, identity: (String) -> String): List<Record> {
    val old = JSONArray(json)
    val index = linkedMapOf<String, Record>()
    for (i in 0 until old.length()) {
        val item = old.getJSONObject(i)
        val key = identity(item.getString("uri"))
        val record = Record.decode(key, item)
        val previous = index[key]
        index[key] = previous?.copy(routes = (previous.routes + record.routes).distinctBy { it.uri }) ?: record
    }
    return index.values.toList()
}

data class ScanCounts(
    val added: Int = 0, val updated: Int = 0, val unchanged: Int = 0, val duplicate: Int = 0,
    val unsupported: Int = 0, val failed: Int = 0, val transient: Int = 0, val folders: Int = 0,
    val denied: Int = 0, val corrupt: Int = 0
) {
    val accepted get() = added + updated + unchanged
    val total get() = accepted + duplicate + unsupported + failed
    fun summary() = "$added added · $updated updated · $unchanged unchanged · $duplicate duplicate · " +
        "$unsupported unsupported · $failed failed" +
        (if (corrupt > 0) " ($corrupt invalid audio)" else "") +
        (if (denied > 0) " · $denied access errors" else "") +
        (if (transient > 0) "\nAccess may expire. Reselect from Files to keep access." else "")
}

class CheckpointFailure(cause: Exception) : Exception(cause)
class UnsupportedAudio : Exception()
class InvalidAudio : Exception()

// Only the scan owner mutates records. Readers receive immutable snapshots after durable batches.
class LibraryIndex(initial: List<Record>) {
    val records = initial.associateByTo(linkedMapOf()) { it.key }
    fun count(root: String) = records.values.count { it.routes.any { r -> r.root == root && r.available } }

    fun unlink(root: String, missingFrom: Set<String>? = null): List<Record> {
        require(root.isNotEmpty())
        val dirty = mutableListOf<Record>()
        for ((key, item) in records) {
            if (missingFrom?.contains(key) == true || item.routes.none { it.root == root && it.available }) continue
            val changed = item.copy(routes = item.routes.map { if (it.root == root) it.copy(available = false) else it })
            records[key] = changed
            dirty.add(changed)
        }
        return dirty
    }

    suspend fun scan(
        root: String, initialCounts: ScanCounts = ScanCounts(),
        enumerate: suspend (suspend (Document) -> Unit, (Exception?) -> Unit) -> Unit,
        metadata: suspend (Document) -> Track,
        progress: (ScanCounts) -> Unit, checkpoint: (List<Record>, ScanCounts) -> Unit
    ): ScanCounts {
        val seen = hashSetOf<String>()
        var stats = initialCounts
        val pending = ArrayList<Document>(32)
        val readers = Semaphore(3)
        fun failure(e: Exception) {
            if (e is CancellationException) throw e
            stats = when (e) {
                is UnsupportedAudio -> stats.copy(unsupported = stats.unsupported + 1)
                else -> stats.copy(failed = stats.failed + 1, denied = stats.denied + if (e is SecurityException) 1 else 0,
                    corrupt = stats.corrupt + if (e is InvalidAudio) 1 else 0)
            }
        }
        suspend fun flush() {
            if (pending.isEmpty()) return
            val batch = coroutineScope {
                pending.map { doc -> async(Dispatchers.IO) {
                    val prior = records[doc.key]
                    val route = prior?.routes?.find { it.root == root && it.uri == doc.uri }
                    val cached = route != null && route.available && doc.modified > 0 && doc.bytes >= 0 &&
                        doc.modified == route.modified && doc.bytes == route.bytes && route.folder == doc.folder
                    if (cached) Result.success<Track?>(null) else readers.withPermit {
                        try { Result.success<Track?>(metadata(doc)) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { Result.failure(e) }
                    }
                } }.awaitAll()
            }
            currentCoroutineContext().ensureActive()
            val dirty = mutableListOf<Record>()
            batch.forEachIndexed { i, result ->
                val doc = pending[i]
                val prior = records[doc.key]
                if (result.isFailure) {
                    failure(result.exceptionOrNull() as Exception)
                    return@forEachIndexed
                }
                val fresh = result.getOrNull()
                if (fresh == null) {
                    stats = stats.copy(unchanged = stats.unchanged + 1)
                    return@forEachIndexed
                }
                val link = Route(root, doc.uri, fresh.folder, doc.modified, doc.bytes)
                val routes = prior?.routes.orEmpty()
                val old = routes.find { it.root == root && it.uri == doc.uri }
                val normalized = fresh.copy(id = prior?.track?.id ?: doc.uri, location = prior?.track?.id ?: doc.uri,
                    folder = "", revision = prior?.track?.revision ?: 0)
                val changed = prior != null && (prior.track != normalized ||
                    (old != null && (old.modified != doc.modified || old.bytes != doc.bytes)))
                val updated = Record(doc.key, if (changed) normalized.copy(revision = normalized.revision + 1) else normalized,
                    if (old == null) routes + link else routes.map { if (it == old) link else it })
                if (updated != prior) {
                    records[doc.key] = updated
                    dirty.add(updated)
                }
                stats = when {
                    prior == null || routes.none { it.available } -> stats.copy(added = stats.added + 1)
                    old == null -> stats.copy(duplicate = stats.duplicate + 1)
                    updated != prior -> stats.copy(updated = stats.updated + 1)
                    else -> stats.copy(unchanged = stats.unchanged + 1)
                }
            }
            pending.clear()
            try { checkpoint(dirty, stats) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw CheckpointFailure(e) }
            progress(stats)
        }
        enumerate({ doc ->
            currentCoroutineContext().ensureActive()
            when {
                !seen.add(doc.key) -> stats = stats.copy(duplicate = stats.duplicate + 1)
                !doc.candidate() -> stats = stats.copy(unsupported = stats.unsupported + 1)
                else -> pending.add(doc)
            }
            if (pending.size == 32) flush()
            else if (stats.total % 32 == 0 && pending.isEmpty()) progress(stats)
        }, { error ->
            if (error == null) stats = stats.copy(folders = stats.folders + 1)
            else failure(error)
            progress(stats)
        })
        flush()
        currentCoroutineContext().ensureActive()
        // A corrupt file still has a known ID. Only trust a complete enumeration.
        // A detached volume can return a successful but empty cursor.
        if (root.isNotEmpty() && stats.failed == stats.corrupt) {
            if (seen.isEmpty() && count(root) > 0) return stats.copy(failed = stats.failed + 1)
            try { checkpoint(unlink(root, seen), stats) }
            catch (e: Exception) { throw CheckpointFailure(e) }
        }
        return stats
    }
}

suspend fun walkTree(root: Document, recursive: Boolean,
                     children: suspend (Document, suspend (Document) -> Unit) -> Unit,
                     emit: suspend (Document) -> Unit, report: (Exception?) -> Unit) {
    val queue = ArrayDeque<Document>()
    val visited = hashSetOf(root.key)
    queue.add(root)
    while (queue.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val dir = queue.removeFirst()
        report(null)
        try {
            children(dir) { entry ->
                currentCoroutineContext().ensureActive()
                if (entry.directory) {
                    if (recursive && visited.add(entry.key))
                        queue.add(entry.copy(folder = dir.folder + "/" + entry.name))
                } else emit(entry.copy(folder = dir.folder))
            }
        } catch (e: CancellationException) { throw e }
        catch (e: CheckpointFailure) { throw e }
        catch (e: Exception) { report(e) }
    }
}

fun queueIndex(selected: String, ids: List<String>) = ids.indexOf(selected)
