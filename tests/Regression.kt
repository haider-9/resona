package dev.haider.resona

import java.io.*
import java.net.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.json.JSONObject

private fun doc(i: Int, root: String = "tree") = Document("id$i", "$root/$i",
    if (i == 10) "TRACK.MP3" else "track.mp3", modified = 100, bytes = 4096)
private fun meta(d: Document): Track {
    if (d.name == "corrupt.mp3") throw InvalidAudio()
    return Track(d.uri, d.name, folder = d.folder, taggedTitle = false)
}

private suspend fun LibraryIndex.batch(entries: List<Document>, root: String = "",
                                       read: suspend (Document) -> Track = ::meta,
                                       save: (List<Record>, ScanCounts) -> Unit = { _, _ -> }) =
    scan(root, enumerate = { send, _ -> entries.forEach { send(it) } }, metadata = read,
        progress = {}, checkpoint = save)

private fun LibraryIndex.restart() = LibraryIndex(records.values.map { Record.decode(it.key, JSONObject(it.encode())) })
private fun LibraryIndex.live() = records.values.mapNotNull { it.visible { true } }

private suspend fun libraryChecks() {
    val direct = LibraryIndex(emptyList())
    check(direct.batch((1..5).map { doc(it) }).added == 5)
    check(direct.batch((6..12).map { doc(it) }).added == 7)
    check(direct.restart().live().size == 12)
    val old = """[{"uri":"direct/1","title":"legacy","artist":"Artist","album":"Record","folder":"Music"}]"""
    val migrated = LibraryIndex(migrateLibrary(old) { "id1" })
    migrated.batch(listOf(doc(1)), "tree")
    check(migrated.restart().live().single().id == "direct/1")
    check(migrated.records.getValue("id1").visible { it.root == "tree" }!!.location == "tree/1")
    check(runCatching { migrateLibrary("[{}]") { it } }.isFailure)
    check(doc(1).copy(name = "untitled", mime = "application/octet-stream").candidate())
    check(!meta(doc(7)).suggestion().contains(".mp3"))
    val library = LibraryIndex(emptyList())
    fun dir(key: String) = Document(key, key, key, folder = key, directory = true)
    val root = dir("Music")
    val nested = dir("First")
    val deep = dir("Second")
    val tree = mutableMapOf(
        root.key to ((1..3).map { doc(it) } + nested + doc(10) +
            doc(90).copy(name = "readme.txt", mime = "text/plain") + doc(91).copy(name = "corrupt.mp3")),
        nested.key to ((4..7).map { doc(it) } + deep),
        deep.key to (listOf(doc(8), doc(9), root)))
    var denied = false
    suspend fun scan(recursive: Boolean = true, idx: LibraryIndex = library) =
        idx.scan("tree", enumerate = { send, report ->
            walkTree(root, recursive, { d, emit ->
                if (denied && d == root) throw SecurityException()
                tree.getValue(d.key).forEach { emit(it) }
            }, send, report)
        }, metadata = ::meta, progress = {}, checkpoint = { _, _ -> })
    val first = scan()
    check(first.added == 10 && first.corrupt == 1 && first.unsupported == 1 && first.folders == 3)
    check(scan(false, LibraryIndex(emptyList())).added == 4)
    check(library.live().last().folder == "Music/First/Second")
    check(library.live().map { it.id }.distinct().size == 10)
    check(scan().unchanged == 10)
    val favorites = setOf("tree/4")
    val playlist = listOf("tree/5", "tree/4")
    check(library.batch((4..9).map { doc(it, "child") }, "child").duplicate == 6)
    val restored = library.restart().live().associateBy { it.id }
    check(restored.size == 10 && restored.keys.containsAll(favorites) && playlist.mapNotNull(restored::get).size == 2)
    denied = true
    check(scan().denied == 1 && library.live().size == 10)
    denied = false
    tree[root.key] = tree.getValue(root.key).filter { it.key != "id1" } + doc(11) + doc(12)
    check(scan().added == 2 && library.restart().live().size == 11)
    check(library.records.containsKey("id1"))
    check(library.batch(emptyList(), "tree").failed == 1 && library.live().size == 11)
    val cancelled = runCatching {
        library.scan("tree", enumerate = { send, _ ->
            (10..42).forEach { send(doc(it)) }
            throw CancellationException()
        }, metadata = ::meta, progress = {}, checkpoint = { _, _ -> })
    }
    check(cancelled.exceptionOrNull() is CancellationException && library.live().any { it.id == "tree/2" })
    library.unlink("tree")
    check(library.restart().live().size == 6 && library.live().all { it.location.startsWith("child/") })
    check(library.live().map { it.id }.containsAll(playlist))
    val queue = direct.live().take(10).map { it.id }
    val index = queueIndex("tree/3", queue)
    check(index == 2 && queue[index + 1] == "tree/4" && queue[index - 1] == "tree/2")
    check(queueIndex(playlist.first(), playlist) == 0 && queueIndex(playlist.last(), playlist) == 1)
    check(queueIndex(queue.random(), queue) in queue.indices)
    val tracks = direct.live().mapIndexed { i, t ->
        t.copy(title = "Song $i", folder = if (i < 5) "Music/Rock" else "Music/Film")
    }
    fun visible(tab: Section, detail: String? = null, query: String = "") =
        browse(tab, detail, query, tracks, tracks.associateBy { it.id }, favorites, mapOf("Mix" to playlist)).tracks.map { it.id }
    check(visible(Section.TRACKS, query = "Song 10") == listOf("tree/11"))
    check(visible(Section.FAVORITES) == favorites.toList())
    check(visible(Section.PLAYLISTS, "Mix") == playlist)
    check(visible(Section.FOLDERS, "Music/Rock") == queue.take(5))
    val active = AtomicInteger()
    val peak = AtomicInteger()
    var batches = 0
    val large = LibraryIndex(emptyList())
    val entries = (1..1000).map { doc(it) }
    large.batch(entries, "tree", { d ->
        peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
        delay(1)
        active.decrementAndGet()
        meta(d)
    }, { dirty, _ -> if (dirty.isNotEmpty()) { check(dirty.size <= 32); batches++ } })
    check(peak.get() in 1..3 && batches == 32 && large.restart().live().size == 1000)
    check(large.batch(entries, "tree", { error("Unchanged tags read") }).unchanged == 1000)
    check(large.batch(entries.dropLast(1) + doc(1000).copy(modified = 101), "tree").updated == 1)
    println("Passed migration, 5+7, nested 10 to 11, overlapping sources, revoked access, restart, cancellation and queue ordering")
    println("Passed 1000 entries, $batches durable batches, at most ${peak.get()} simultaneous readers")
}

private fun edits(tmp: File) {
    val file = File(tmp, "input.mp3")
    val original = file.readBytes()
    val jpg = File(tmp, "cover.jpg").readBytes()
    val backup = File(tmp, "backup.mp3")
    var marked = false
    var writes = 0
    var interrupt = false
    fun transaction() = EditTransaction(backup, File(tmp, "stage.mp3"), file::inputStream, {
        writes++
        if (interrupt) { file.writeBytes(byteArrayOf(42)); throw IOException() }
        file.outputStream()
    }, { marked }, { marked = it })
    check(runCatching { transaction().save(false, jpg) }.isFailure && writes == 0)
    check(file.readBytes().contentEquals(original))
    interrupt = true
    check(runCatching { transaction().save(true, jpg) }.isFailure && marked)
    check(backup.readBytes().contentEquals(original))
    interrupt = false
    transaction().restore()
    check(!marked && !backup.exists() && file.readBytes().contentEquals(original))
    transaction().save(true, jpg)
    check(!marked && !backup.exists() && file.length() > original.size)
    println("Passed read-only refusal, interrupted write, restore after reopening and verified save")
}

private suspend fun providerChecks(tmp: File) {
    val page = """{"continue":{"continue":"-||","gsroffset":12},"query":{"pages":[{},{"pageid":7,"title":"File:Mountain.jpg","imageinfo":[{"mime":"image/jpeg","url":"https://upload.wikimedia.org/original.jpg","thumburl":"https://upload.wikimedia.org/returned.jpg","descriptionurl":"https://commons.wikimedia.org/wiki/File:Mountain.jpg","extmetadata":{"Artist":{"value":"<b>Photo</b>"},"LicenseShortName":{"value":"CC0"}}}]}]}}"""
    val mbid = "01234567-89ab-cdef-0123-456789abcdef"
    val group = """{"release-groups":[{"id":"$mbid","title":"Record","artist-credit":[{"name":"Artist"}]},{}]}"""
    var last = ""
    var body = page
    val api = ArtworkApi(ArtworkHttp({ url, _ -> last = url.toString(); Reply(200, body.toByteArray()) }))
    fun params(url: String) = URI(url).rawQuery.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }
    for (query in listOf("mountain sunset", "کیسا ہے", "山の夕日", "A+B / 50% & C: \"Live\"")) {
        val result = api.images(query)
        val image = result.images.single()
        check(params(last)["gsrsearch"] == query && params(last)["gsrnamespace"] == "6")
        check(params(browserSearch(query))["q"] == query && image.thumb.endsWith("returned.jpg"))
        check(image.credit == "Photo · CC0")
        check(result.next["gsroffset"] == "12")
        api.images(query, result.next)
        check(params(last)["gsroffset"] == "12")
        body = page.replace("returned.jpg", "large.jpg")
        check(api.preview(image).endsWith("large.jpg") && params(last)["iiurlwidth"] == "960")
        body = page
    }
    body = """{"batchcomplete":true}"""
    check(api.images("absent").images.isEmpty())
    body = """{"error":{"code":"badquery"}}"""
    check(runCatching { api.images("test") }.exceptionOrNull() is ProviderError)
    body = "{"
    check(runCatching { api.images("bad") }.exceptionOrNull() is org.json.JSONException)
    body = group
    val album = api.albums("A+B: 音楽").images.single()
    check(params(last).getValue("query").contains("A\\+B\\:"))
    body = """{"images":[{"front":false}]}"""
    check(api.resolve(album) == null)
    body = """{"images":[{"front":true,"thumbnails":{"250":"http://coverartarchive.org/thumb.jpg","1200":"https://archive.org/preview.jpg"}}]}"""
    val verified = requireNotNull(api.resolve(album))
    check(api.preview(verified) == "https://archive.org/preview.jpg")
    val link = verified.thumb
    check(link == "https://coverartarchive.org/thumb.jpg")
    val jpeg = File(tmp, "cover.jpg").readBytes()
    val binary = ArtworkApi(ArtworkHttp({ _, limit ->
        check(limit == 16 * 1024 * 1024)
        Reply(200, jpeg)
    }))
    check(binary.image(link, 320) { bytes, size ->
        javax.imageio.ImageIO.read(bytes.inputStream()).width <= size
    })
    check(redirect(URL(link), "http://archive.org/a") == "https://archive.org/a")
    listOf("https://archive.org.attacker.test/", "https://evil@archive.org/", "file:///tmp/image",
        "http://musicbrainz.org/", "https://archive.org:9999/").forEach {
        check(runCatching { redirect(URL(link), it) }.isFailure)
    }
    var now = 4000L
    var calls = 0
    val http = ArtworkHttp({ _, _ ->
        calls++
        when (calls) {
            1 -> Reply(429, retry = "8")
            2 -> Reply(404)
            3 -> Reply(302, location = "https://archive.org/asset")
            else -> Reply(200, byteArrayOf(1))
        }
    }, { now })
    suspend fun code() = (runCatching { http.get(link, 100) }.exceptionOrNull() as ProviderError).code
    check(code() == 429 && code() == 429 && calls == 1)
    now += 8001
    check(code() == 404 && http.get(link, 100).single().toInt() == 1)
    check(feedback(UnknownHostException()).contains("Offline"))
    check(feedback(SocketTimeoutException()).contains("timed out"))
    val ticks = mutableListOf<Long>()
    val paced = ArtworkApi(ArtworkHttp({ _, _ -> ticks.add(System.nanoTime()); Reply(200, group.toByteArray()) }))
    coroutineScope { repeat(2) { launch { paced.albums("artist") } } }
    check(ticks.last() - ticks.first() >= 1_000_000_000L)
    coroutineScope {
        var obsolete = false
        val slow = ArtworkApi(ArtworkHttp({ _, _ -> delay(2000); Reply(200, page.toByteArray()) }))
        val job = launch(start = CoroutineStart.UNDISPATCHED) { slow.images("old"); obsolete = true }
        job.cancelAndJoin()
        check(!obsolete)
    }
    println("Passed Commons, albums, Unicode, escaping, continuation, preview URLs, redirects, pacing, cancellation, offline, 429, 404 and invalid JSON")
}

fun main(args: Array<String>) = runBlocking {
    libraryChecks()
    providerChecks(File(args.single()))
    edits(File(args.single()))
}
