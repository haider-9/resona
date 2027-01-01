package dev.haider.resona

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class LibraryState(
    val songs: List<Track> = emptyList(), val byId: Map<String, Track> = emptyMap(),
    val aliases: Map<String, String> = emptyMap(), val sources: List<Source> = emptyList(),
    val ready: Boolean = false, val status: String? = null, val summary: String? = null,
    val revision: Long = 0, val recovery: Uri? = null, val loadError: Boolean = false
)

// Application-scoped because the player and the library have separate Activity view models.
class LibraryRepository private constructor(private val app: Application) {
    companion object {
        @Volatile private var shared: LibraryRepository? = null
        fun get(app: Application) = shared ?: synchronized(this) {
            shared ?: LibraryRepository(app).also { shared = it }
        }
    }
    val store = CoverStore(app)
    val state = MutableStateFlow(LibraryState(recovery = store.recovery))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val access = DocumentAccess(app)
    private val database = LibraryDatabase(app)
    private lateinit var index: LibraryIndex
    private val roots = linkedMapOf<String, Source>()
    private val sessionGrants = hashSetOf<String>()
    private var grants = emptyMap<String, Boolean>()
    @Volatile private var worker: Job? = null
    private val prefs = app.getSharedPreferences("library", 0)

    private val initialized = CompletableDeferred<Unit>()
    private var queuedLocations = emptySet<String>()
    private val deferredReleases = hashSetOf<String>()

    init { reload() }

    // A removed source may still be needed by the currently playing timeline.
    fun queueChanged(locations: Set<String>) {
        scope.launch { gate.withLock {
            queuedLocations = locations
            deferredReleases.toList().forEach(::releaseUnused)
        } }
    }

    private fun releaseUnused(root: String) {
        if (root in roots) { deferredReleases.remove(root); return }
        val prefix = "$root/"
        if (store.recovery != null || queuedLocations.any { it.startsWith(prefix) } ||
            index.records.values.any { r -> r.routes.any { it.available && it.uri.startsWith(prefix) } }) {
            deferredReleases.add(root)
        } else {
            runCatching { access.release(Uri.parse(root)) }.onSuccess { deferredReleases.remove(root) }
        }
    }

    fun reload() {
        scope.launch { gate.withLock {
            try {
                index = database.load(access::key)
                grants = access.grants()
                roots.clear()
                database.roots().forEach { source ->
                    val status = when {
                        source.uri !in grants -> "Reconnect to restore access"
                        source.status == "Scanning" -> "Interrupted · Rescan to retry"
                        else -> source.status
                    }
                    roots[source.uri] = source.copy(status = status)
                }
                val note = when {
                    prefs.getBoolean("importing", false) -> "Import interrupted. Choose the files again to retry."
                    roots.values.any { it.status.startsWith("Interrupted") } -> "Scan interrupted. Retry from Manage folders."
                    roots.values.any { it.uri !in grants } -> "Folder access expired. Open Manage folders to reconnect."
                    index.records.values.any { r -> r.routes.any { it.available && it.root.isEmpty() && it.uri !in grants } } ->
                        "Some file permissions may have expired. Choose those audio files again."
                    else -> null
                }
                publish(note)
            } catch (_: Exception) {
                state.value = state.value.copy(loadError = true, ready = false, status = null,
                    summary = "Could not load the library. Your saved data was kept.")
            } finally { initialized.complete(Unit) }
        } }
    }

    private fun publish(summary: String? = null, status: String? = null, artworkChanged: Boolean = false) {
        val aliases = hashMapOf<String, String>()
        val counts = hashMapOf<String, Int>()
        val songs = index.records.values.mapNotNull { record ->
            record.routes.forEach { if (it.available) counts[it.root] = (counts[it.root] ?: 0) + 1 }
            record.routes.forEach { route -> if (route.uri != record.track.id) aliases[route.uri] = record.track.id }
            record.visible { route ->
                val grant = route.root.ifEmpty { route.uri }
                (grant in grants || grant in sessionGrants) &&
                    roots[route.root]?.status?.startsWith("Access lost") != true
            }
        }
        state.value = LibraryState(songs, songs.associateBy { it.id }, aliases,
            roots.values.map { it.copy(count = counts[it.uri] ?: 0) }, true, status, summary,
            state.value.revision + if (artworkChanged) 1 else 0, store.recovery)
    }

    fun dismiss() { state.update { it.copy(summary = null) } }
    fun cancel() { worker?.cancel() }

    fun start(files: Picked? = null, source: Source? = null, flags: Int? = null) {
        if (files != null && files.uris.isEmpty()) return
        val task = scope.launch(start = CoroutineStart.LAZY) {
            initialized.await()
            gate.withLock {
                if (!state.value.ready || store.recovery != null) {
                    state.value = state.value.copy(summary = "Finish recovery and choose your music again.")
                    return@withLock
                }
                worker = currentCoroutineContext()[Job]
                state.value = state.value.copy(status = "Preparing scan…", summary = null)
                var root = source
                var last = ScanCounts()
                var note = ""
                var temporary = 0
                var storageFailure = false
                var lastPublish = 0L
                var lastProgress = 0L
                try {
                    var dir: Document? = null
                    if (root != null) {
                        val tree = Uri.parse(root.uri)
                        val persistent = if (flags == null) tree.toString() in access.grants() else access.persist(tree, flags)
                        if (!persistent && !access.canRead(root.uri)) throw SecurityException()
                        sessionGrants.add(root.uri)
                        grants = access.grants()
                        dir = access.root(tree)
                        val name = roots[root.uri]?.name ?: generateSequence(1) { it + 1 }
                            .map { if (it == 1) dir.folder else "${dir.folder} ($it)" }
                            .first { label -> roots.values.none { it.name == label } }
                        root = root.copy(name = name, durable = persistent, writable = grants[root.uri] == true, status = "Scanning")
                        roots[root.uri] = root
                        database.save(emptyList(), root)
                        if (!persistent) temporary++ else sessionGrants.remove(root.uri)
                    } else {
                        check(prefs.edit().putBoolean("importing", true).commit())
                        app.traceCounts("picker", "received=${files!!.count} distinct=${files.uris.size}")
                    }
                    val selected = root
                    val directory = dir
                    val initial = ScanCounts(duplicate = files?.let { (it.count - it.uris.size).coerceAtLeast(0) } ?: 0)
                    last = index.scan(selected?.uri.orEmpty(), initial, enumerate = { emit, report ->
                        if (selected != null && directory != null) {
                            val tree = Uri.parse(selected.uri)
                            walkTree(directory.copy(folder = selected.name), selected.recursive,
                                { parent, send -> access.children(tree, parent, send) }, emit, report)
                            // A lost mount can look like an empty cursor. Confirm the root is still open.
                            currentCoroutineContext().ensureActive()
                            access.root(tree)
                        } else {
                            for (uri in files!!.uris) {
                                currentCoroutineContext().ensureActive()
                                val doc = try {
                                    if (!access.persist(uri, files.flags)) {
                                        temporary++
                                        sessionGrants.add(uri.toString())
                                    }
                                    access.direct(uri)
                                } catch (e: Exception) { report(e); continue }
                                emit(doc)
                            }
                        }
                    }, metadata = store::readTrack, progress = { stats ->
                        last = stats
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (lastProgress == 0L || now - lastProgress > 120) {
                            state.value = state.value.copy(status = "${stats.total} checked · ${stats.folders} folders")
                            lastProgress = now
                        }
                    }, checkpoint = { dirty, counts ->
                        if (dirty.isNotEmpty()) {
                            database.save(dirty)
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (lastPublish == 0L || now - lastPublish >= 250) {
                                publish(status = "${counts.total} checked · ${counts.folders} folders")
                                lastPublish = now
                            }
                        }
                    })
                    last = last.copy(transient = temporary)
                    note = last.summary()
                    if (root != null && last.failed > last.corrupt)
                        note += "\nIncomplete scan. Check access and rescan from Manage folders."
                    root = root?.copy(status = when {
                        !root.durable -> "Temporary access · Reconnect"
                        last.failed > 0 -> "Partial · ${last.failed} failed · Rescan"
                        else -> "Up to date"
                    })
                } catch (_: CancellationException) {
                    note = "Cancelled · " + last.summary()
                    root = root?.copy(status = "Cancelled · Rescan to retry")
                } catch (_: CheckpointFailure) {
                    storageFailure = true
                    note = "Could not save this batch. Free some space and retry."
                } catch (e: Exception) {
                    note = if (source != null) "Folder unavailable. Reconnect a selectable Music subfolder in Files."
                        else "Import interrupted. Choose the files again."
                    root = root?.let { (roots[it.uri] ?: it).copy(status =
                        if (e is SecurityException) "Access lost · Reconnect" else "Interrupted · Rescan to retry") }
                } finally {
                    worker = null
                    try {
                        if (storageFailure) {
                            index = database.load(access::key)
                            root = root?.copy(status = "Interrupted · Rescan to retry")
                        }
                        if (root != null) {
                            roots[root.uri] = root
                            database.save(emptyList(), root)
                        } else prefs.edit().remove("importing").commit()
                        grants = access.grants()
                        if (files != null && files.uris.any { it.toString() !in grants } && temporary == 0)
                            note += "\nSome access may expire. Add the containing folder for durable access."
                        publish(note)
                        app.traceCounts("index", "accepted=${last.accepted} persisted=${index.records.size} visible=${state.value.songs.size} duplicate=${last.duplicate} unsupported=${last.unsupported} failed=${last.failed} denied=${last.denied} corrupt=${last.corrupt}")
                    } catch (_: Exception) {
                        state.value = state.value.copy(ready = false, status = null, summary = "Library storage unavailable. Retry loading.", loadError = true)
                    }
                }
            }
        }
        task.start()
    }

    fun remove(source: Source) {
        scope.launch { gate.withLock {
            if (!state.value.ready || store.recovery != null) return@withLock
            try {
                val updated = LibraryIndex(index.records.values.toList())
                database.save(updated.unlink(source.uri), remove = source.uri)
                index = updated
                roots.remove(source.uri)
                sessionGrants.remove(source.uri)
                releaseUnused(source.uri)
                grants = access.grants()
                publish("Folder removed from the library. Files were kept.")
            } catch (_: Exception) { state.value = state.value.copy(summary = "Could not remove this folder. Try again.") }
        } }
    }

    fun reconnectRecovery(picked: Picked, target: Uri) {
        if (picked.uris.isEmpty()) return
        scope.launch { gate.withLock {
            if (store.recovery != target) return@withLock
            val tree = DocumentsContract.isTreeUri(target)
            val expected = if (tree) DocumentsContract.buildTreeDocumentUri(
                requireNotNull(target.authority), DocumentsContract.getTreeDocumentId(target)) else target
            val connected = runCatching {
                check(picked.uris.singleOrNull() == expected)
                access.persist(expected, picked.flags)
                access.canWrite(target)
            }.getOrDefault(false)
            state.value = state.value.copy(summary = if (connected) "Reconnected. Tap Restore original."
                else "Reselect the same writable location in Files.")
        } }
    }

    suspend fun writable(track: Track): Uri? = withContext(Dispatchers.IO) { gate.withLock {
        if (!state.value.ready || !track.canEditCover) return@withLock null
        val record = index.records[access.key(track.location)] ?: return@withLock null
        record.routes.filter { it.available }.map { Uri.parse(it.uri) }.firstOrNull(access::canWrite)
    } }

    suspend fun edit(target: Uri, image: android.graphics.Bitmap?, restore: Boolean) =
        withContext(Dispatchers.IO + NonCancellable) { gate.withLock {
            try {
                if (restore) store.restore() else store.save(target, requireNotNull(image))
            } finally {
                store.invalidate()
                if (state.value.ready) publish(artworkChanged = true)
                else state.value = state.value.copy(recovery = store.recovery)
            }
        } }
}
