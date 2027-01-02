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
    val link = "https://is1-ssl.mzstatic.com/image/thumb/Test/100x100bb.jpg"
    val source = "https://music.apple.com/album/1?i=2"
    val song = """{"trackName":"Sunset","artistName":"Test","collectionName":"Hills",
        "artworkUrl100":"$link","trackViewUrl":"$source"}"""
    var body = """{"resultCount":2,"results":[$song,{"artworkUrl100":"http://is1-ssl.mzstatic.com/bad"}]}"""
    var last = ""
    val api = ArtworkApi(ArtworkHttp({ url, limit ->
        check(limit == 2 * 1024 * 1024)
        last = url.toString()
        Reply(200, body.toByteArray())
    }))
    fun params(url: String) = URI(url).rawQuery.split('&').associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }
    val query = "山の夕日"
    val apple = api.itunes(query)
    check(URI(last).host == "itunes.apple.com" && URI(last).path == "/search")
    check(params(last) == mapOf("term" to query, "country" to "US", "entity" to "song", "limit" to "15"))
    val image = apple.images.single()
    check(apple.next.isEmpty() && image.thumb.endsWith("600x600bb.jpg"))
    check(image.rendition?.endsWith("1200x1200bb.jpg") == true && api.preview(image) == image.rendition)
    check(image.source == source && image.label == "Sunset · Test · Hills" && image.credit == "iTunes · Test")
    check(api.preview(image.copy(rendition = null)) == image.thumb)
    body = """{"results":[$song,$song]}"""
    check(api.itunes(query).images == apple.images)

    val medium = "https://cdn-images.dzcdn.net/images/cover/abc/250x250.jpg"
    val xl = "https://cdn-images.dzcdn.net/images/cover/abc/1000x1000.jpg"
    val record = """{"title":"Song","artist":{"name":"Test"},"album":{"id":123,"title":"Record",
        "cover_medium":"$medium","cover_xl":"$xl"}}"""
    body = """{"data":[$record,{"album":{"cover_medium":"","cover_xl":""}}]}"""
    val phrase = "C++ & music"
    val deezer = api.deezer(phrase)
    check(URI(last).host == "api.deezer.com" && URI(last).path == "/search")
    check(params(last) == mapOf("q" to phrase, "limit" to "15"))
    val cover = deezer.images.single()
    check(deezer.next.isEmpty() && cover.thumb == medium && cover.rendition == xl && api.preview(cover) == xl)
    check(cover.source == "https://www.deezer.com/album/123" && cover.credit == "Deezer · Test")
    check(cover.label == "Song · Test · Record")
    body = """{"data":[$record,$record,{"album":{"id":124,"cover_xl":null,"cover_big":"$xl"}}]}"""
    val fallback = api.deezer(phrase).images
    check(fallback.size == 2 && fallback.last().thumb == xl && fallback.last().rendition == xl)
    check(params(browserSearch(phrase)) == mapOf("udm" to "2", "q" to phrase))
    body = """{"error":{"message":"Invalid request"}}"""
    check(runCatching { api.deezer("bad") }.exceptionOrNull() is ProviderError)
    body = "{"
    check(runCatching { api.itunes("bad") }.exceptionOrNull() is org.json.JSONException)
    println("Passed iTunes and Deezer requests, Unicode, labels, deduplication, previews, fallback, browser encoding and JSON errors")

    listOf("is1-ssl.mzstatic.com/a.jpg", "mzstatic.com/a.jpg", "cdn-images.dzcdn.net/a.jpg",
        "itunes.apple.com/search", "api.deezer.com/search").forEach { checkedUrl("https://$it") }
    // Host checks must also reject former domains regardless of case.
    listOf("MUSICBRAINZ.ORG", "Api.Openverse.Org", "COMMONS.WIKIMEDIA.ORG", "UPLOAD.WIKIMEDIA.ORG",
        "EN.WIKIPEDIA.ORG", "COVERARTARCHIVE.ORG", "archive.org", "sub.archive.org",
        "mzstatic.com.evil.test", "evil@is1-ssl.mzstatic.com", "is1-ssl.mzstatic.com:8443").forEach {
        check(runCatching { checkedUrl("https://$it/") }.isFailure)
    }
    check(runCatching { checkedUrl("http://is1-ssl.mzstatic.com/a.jpg") }.isFailure)
    val next = "https://is3-ssl.mzstatic.com/a.jpg"
    check(redirect(URL(link), next) == next && redirect(URL(medium), "1000x1000.jpg") == xl)
    for ((from, target) in listOf(link to medium, medium to link, medium to "https://api.deezer.com/",
        link to "http://is1-ssl.mzstatic.com/a.jpg", link to "https://evil@is3-ssl.mzstatic.com/",
        link to "https://is3-ssl.mzstatic.com:8443/", medium to "file:///tmp/image")) {
        check(runCatching { redirect(URL(from), target) }.isFailure)
    }
    val jpeg = File(tmp, "cover.jpg").readBytes()
    val binary = ArtworkApi(ArtworkHttp({ _, limit ->
        check(limit == 16 * 1024 * 1024)
        Reply(200, jpeg)
    }))
    check(binary.image(link, 320) { bytes, size ->
        javax.imageio.ImageIO.read(bytes.inputStream()).width <= size
    })
    var now = 4000L
    var calls = 0
    val http = ArtworkHttp({ _, _ ->
        calls++
        when (calls) {
            1 -> Reply(429, retry = "8")
            2 -> Reply(404)
            3 -> Reply(302, location = "https://is2-ssl.mzstatic.com/asset.jpg")
            else -> Reply(200, byteArrayOf(1))
        }
    }, { now })
    suspend fun code() = (runCatching { http.get(link, 100) }.exceptionOrNull() as ProviderError).code
    check(code() == 429 && code() == 429 && calls == 1)
    now += 8001
    check(code() == 404 && http.get(link, 100).single().toInt() == 1)
    check(feedback(UnknownHostException()).contains("Offline"))
    check(feedback(SocketTimeoutException()).contains("timed out"))
    coroutineScope {
        var obsolete = false
        val slow = ArtworkApi(ArtworkHttp({ _, _ -> delay(2000); Reply(200, """{"resultCount":0,"results":[]}""".toByteArray()) }))
        val job = launch(start = CoroutineStart.UNDISPATCHED) { slow.itunes("old"); obsolete = true }
        job.cancelAndJoin()
        check(!obsolete)
    }
    println("Passed cover host restrictions, redirects, JPEG decoding, cancellation, offline, timeout, 429 and 404")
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

private suspend fun lyricsChecks(tmp: File) {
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
    val folder = File(tmp, "lyrics")
    val track = Track("content://music/1", "untagged.mp3", taggedTitle = false)
    check(LyricsStore(folder).load(track, q) == result)
    check(LyricsStore(folder).read(track) == SavedLyrics(q.title, q.artist, result))
    check(LyricsStore(folder).read(track.copy(id = "other")) == null)
    val manual = q.copy(title = "Corrected")
    val text = LyricsSource.load(manual) { _, _ -> plain.toString() }
    check(LyricsStore(folder).load(track, manual) == text)
    check(LyricsStore(folder).read(track) == SavedLyrics(manual.title, manual.artist, text))
    folder.listFiles()!!.single().writeText("{")
    check(LyricsStore(folder).read(track) == null)
    check(LyricsSource.load(q.copy(album = "")) { _, _ -> throw IOException() }.retry)
}

fun main(args: Array<String>) = runBlocking {
    lyricsChecks(File(args.single()))
    updates()
    mixedAudio(File(args.single()))
    libraryChecks()
    providerChecks(File(args.single()))
    edits(File(args.single()))
}
