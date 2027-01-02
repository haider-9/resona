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

private suspend fun mixedAudio(tmp: File) {
    val types = mapOf("mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac",
        "flac" to "audio/flac", "wav" to "audio/raw", "ogg" to "audio/vorbis",
        "opus" to "audio/opus", "webm" to "audio/opus", "mka" to "audio/flac")
    val jpg = File(tmp, "cover.jpg").readBytes()
    val entries = types.keys.mapIndexed { index, ext ->
        val file = File(tmp, "input.$ext")
        check(file.length() > 0)
        if (ext != "mp3") {
            check(runCatching { CoverTag.replace(file, File(tmp, "bad-output.mp3"), jpg) }.isFailure)
        }
        doc(index).copy(name = file.name.uppercase(), mime = "application/octet-stream")
    }
    check(doc(50).copy(name = "no.ext", mime = "audio/opus").candidate())
    check(!doc(51).copy(name = "stuff.jpg", mime = "image/jpeg").candidate())
    check(!doc(52).copy(directory = true).candidate())
    check(runCatching { audioStream(listOf("audio/aac", "video/avc")) }.exceptionOrNull() is UnsupportedAudio)
    val files = entries + doc(53).copy(name = "video.mp4") + doc(54).copy(name = "note.txt")
    val index = LibraryIndex(emptyList())
    val stats = index.batch(files, "tree", read = { d ->
        val type = types[d.name.substringAfterLast('.').lowercase()] ?: "video/avc"
        meta(d).copy(audioMime = audioStream(listOf(type)))
    })
    check(stats.added == types.size && stats.unsupported == 2)
    val tracks = index.restart().live()
    check(tracks.map { it.audioMime } == types.values.toList())
    check(tracks.filter { it.canEditCover }.single().title == "INPUT.MP3")
    check(queueIndex(tracks[4].id, tracks.map { it.id }) == 4)
    check(migrateLibrary("""[{"uri":"old","title":"existing"}]""") { it }.single().track.canEditCover)
    println("Passed mixed-format imports, restart, queue order, video rejection and MP3-only editing")
}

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
    var stage = 0
    val fallback = ArtworkApi(ArtworkHttp({ url, _ ->
        val params = params(url.toString())
        val answer = when (++stage) {
            1 -> """{"error":{"code":"badvalue"}}"""
            2 -> {
                check(params["list"] == "search" && params["srnamespace"] == "6")
                """{"query":{"search":[{"pageid":7}]}}"""
            }
            else -> {
                check(params["pageids"] == "7" && params["iiprop"] == "url|mime")
                page
            }
        }
        Reply(200, answer.toByteArray())
    }))
    check(fallback.images("mountain sunset").images.single().page == 7L && stage == 3)
    var attempts = 0
    val limited = ArtworkApi(ArtworkHttp({ _, _ ->
        attempts++
        Reply(200, """{"error":{"code":"ratelimited"}}""".toByteArray())
    }))
    check((runCatching { limited.images("test") }.exceptionOrNull() as ProviderError).code == 429 && attempts == 1)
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
    val recording = """{"recordings":[{"artist-credit":[{"name":"Test"}],"releases":[{"id":"$mbid","title":"Song collection"}]}]}"""
    val albumArt = body
    val lookup = ArtworkApi(ArtworkHttp({ url, _ ->
        val data = when (url.host) {
            "musicbrainz.org" -> {
                check(url.path == "/ws/2/recording/" && params(url.toString()).getValue("query").contains("recording:"))
                recording
            }
            else -> {
                check(url.path == "/release/$mbid")
                albumArt
            }
        }
        Reply(200, data.toByteArray())
    }))
    val fromSong = lookup.albums("Over the Horizon Samsung", recordings = true).images.single()
    check(fromSong.release && lookup.resolve(fromSong)?.thumb == verified.thumb)
    body = """{"query":{"pages":[{"title":"Test","pageid":12,"thumbnail":{"source":"https://upload.wikimedia.org/example.jpg"}},{"pageid":13,"thumbnail":{"source":"https://other.test/bad.jpg"}}]}}"""
    val article = api.articles("mountain sunset").images.single()
    check(article.article && params(last)["pilicense"] == "free")
    check(api.preview(article).endsWith("example.jpg") && params(last)["pithumbsize"] == "960")
    println("Passed recording-to-release artwork resolution and Wikipedia thumbnails, preview and host restrictions")
    val link = verified.thumb
    check(link == "https://coverartarchive.org/thumb.jpg")
    val jpeg = File(tmp, "cover.jpg").readBytes()
    body = """{"page_count":2,"results":[
        {"id":"$mbid","title":"Dawn","creator":"Artist","license":"by","license_version":"4.0","source":"flickr","url":"https://invalid.test/image"},
        {"id":"01234567-89ab-cdef-0123-456789abcdef","mature":true},{"id":"../escape"}]}"""
    val open = api.openverse("پہاڑ + 日")
    check(URI(last).host == "api.openverse.org" && params(last)["q"] == "پہاڑ + 日")
    val photo = open.images.single()
    check(photo.credit.contains("Artist") && photo.credit.contains("BY 4.0"))
    check(photo.thumb == "https://api.openverse.org/v1/images/$mbid/thumb/")
    check(api.preview(photo) == photo.thumb + "?full_size=true")
    api.openverse("پہاڑ + 日", open.next)
    check(params(last)["page"] == "2")
    check(params(browserSearch("C++ & music")) == mapOf("udm" to "2", "q" to "C++ & music"))
    check(runCatching { redirect(URL(photo.thumb), "https://invalid.test/image") }.isFailure)
    println("Passed Openverse search, attribution, paging, preview, redirects and Google Images query encoding")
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

private suspend fun updates() {
    val item = Release("0.1.10", 3)
    val feed = JSONObject("""{"tag_name":"v0.1.10","assets":[
        {"name":"${item.name}","size":3,"browser_download_url":"${item.url}"},
        {"name":"${item.name}.sha256","browser_download_url":"${item.url}.sha256"}]}""")
    check(latestRelease(feed, "0.1.9") == item)
    check(latestRelease(feed, "0.1.10") == null && latestRelease(feed, "0.2.0") == null)
    check(latestRelease(feed.put("prerelease", true), "0.1.9") == null)
    feed.put("prerelease", false).getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://other.test/a.apk")
    check(runCatching { latestRelease(feed, "0.1.9") }.isFailure)
    check(trustedDownload(URI(item.url)))
    check(!trustedDownload(URI("https://github.com.example.net/bad")))
    check(!trustedDownload(URI("http://github.com/bad")))
    val sum = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad  ${item.name}"
    suspend fun verify(text: String) = verifyCopy(text.byteInputStream(), ByteArrayOutputStream(), item, sum) {}
    verify("abc")
    for (bad in listOf("ab", "abd", "abcd")) check(runCatching { verify(bad) }.exceptionOrNull() is UpdateFailure)
    println("Passed GitHub release selection, version ordering, host, checksum and size checks")
}

private suspend fun lyricsChecks() {
    val timed = parseLrc("""
        [ar:Testing]
        [offset:+100]
        [00:03.123][00:01.2]alpha
        [00:02.45]beta
        [00:02.45]gamma
        [00:04]
        [00:99]invalid
    """.trimIndent())
    check(timed.map { it.ms } == listOf(1100L, 2350L, 3023L, 3900L))
    check(timed[1].words == "beta\ngamma" && timed.last().words.isEmpty())
    check(listOf(0L, 1100L, 3022L, 9999L, 1200L).map(timed::currentVerse) == listOf(-1,0,1,3,0))
    check(parseLrc("[offset:250]\n[00:00.1]start").single().ms == 0L)
    check(decodeLyrics(JSONObject().put("instrumental", true))?.message == "Instrumental track")
    val q = LyricsQuery("A & B", "Test", "Album", 120)
    val plain = JSONObject().put("trackName", q.title).put("artistName", q.artist)
        .put("duration", 121).put("plainLyrics", "one\ntwo").put("syncedLyrics", JSONObject.NULL)
    check(decodeLyrics(plain)?.lines?.last() == Verse(-1, "two"))
    val synced = JSONObject(plain.toString()).put("syncedLyrics", "[00:01]one")
    val entries = org.json.JSONArray().put(plain).put(synced)
    check(matchLyrics(q.copy(seconds = 180), entries) == null)
    check(matchLyrics(q.copy(artist = "Other"), entries) == null)
    val calls = mutableListOf<String>()
    val result = LyricsSource.load(q) { path, params ->
        calls.add(path)
        check(params["track_name"] == q.title && params["artist_name"] == q.artist)
        if (path == "get") null else entries.toString()
    }
    check(calls == listOf("get", "search") && result.lines.single() == Verse(1000, "one"))
    check(LyricsSource.load(q) { _, _ -> error("Expected cache hit") } == result)
    check(LyricsSource.load(q.copy(album = "")) { _, _ -> throw IOException() }.retry)
}

fun main(args: Array<String>) = runBlocking {
    lyricsChecks()
    updates()
    mixedAudio(File(args.single()))
    libraryChecks()
    providerChecks(File(args.single()))
    edits(File(args.single()))
}
