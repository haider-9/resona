package dev.haider.resona

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.channelFlow
import org.json.JSONArray
import org.json.JSONObject

class PlayerModel(app: Application) : AndroidViewModel(app), Player.Listener {
    internal val updates by lazy { AppUpdates(app, viewModelScope) }
    val library = LibraryRepository.get(app)
    val store = library.store
    var snapshot by mutableStateOf(library.state.value)
        private set
    val songs get() = snapshot.songs
    val recovery get() = snapshot.recovery
    val revision get() = snapshot.revision
    var viewAll by mutableStateOf(false)
    private val preferences = app.getSharedPreferences("player", 0)
    private val connection = MediaController.Builder(app,
        SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    var waves by mutableStateOf(WaveSettings.load(preferences))
        private set
    var appearance by mutableStateOf(AppearanceSettings.load(preferences))
        private set

    fun saveWaves(value: WaveSettings) {
        waves = value
        value.save(preferences)
    }

    fun saveAppearance(value: AppearanceSettings) {
        appearance = value
        value.save(preferences)
    }

    var player by mutableStateOf<MediaController?>(null)
        private set
    var playlists by mutableStateOf(readPlaylists())
        private set
    var hiddenTabs by mutableStateOf(preferences.getStringSet("hiddenTabs", emptySet()).orEmpty().toSet())
        private set
    var current by mutableStateOf<Track?>(null)
        private set
    var playing by mutableStateOf(false)
    var playbackState by mutableIntStateOf(Player.STATE_IDLE)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    var shuffle by mutableStateOf(false)
    var favorites by mutableStateOf(preferences.getStringSet("favorites", emptySet()).orEmpty().toSet())
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var editing by mutableStateOf<Track?>(null)
    var preview by mutableStateOf<Bitmap?>(null)
    var source by mutableStateOf<ResultImage?>(null)
    var query by mutableStateOf("")
    var artworkSource by mutableStateOf(ArtworkSource.OPENVERSE)
    var searchStatus by mutableStateOf("")
    var results by mutableStateOf<List<Tile>>(emptyList())
    var more by mutableStateOf<Map<String, String>>(emptyMap())
    var writable by mutableStateOf<Uri?>(null)
    var checking by mutableStateOf(false)
    private var accessJob: Job? = null
    private var request = 0L
    private var previewRequest = 0L
    private var retry: (() -> Unit)? = null
    fun retrySearch() { retry?.invoke() ?: search() }
    var searching by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    private var searchJob: Job? = null
    private var imageJob: Job? = null
    private var closed = false

    init {
        viewModelScope.launch {
            library.state.collect { state ->
                val previous = snapshot
                snapshot = state
                if (state.ready && state.aliases.isNotEmpty() && (previous.aliases != state.aliases || previous === state)) {
                    favorites = canonical(favorites).toSet()
                    playlists = playlists.mapValues { canonical(it.value) }
                }
                if (previous.songs !== state.songs) player?.let(::sync)
            }
        }
        connection.addListener({
            if (!closed) try {
                val controller = connection.get()
                player = controller
                controller.addListener(this)
                sync(controller)
            } catch (_: Exception) { error = "Could not connect to playback. Reopen Resona." }
        }, app.mainExecutor)
    }

    private fun readPlaylists(): Map<String, List<String>> {
        val json = JSONObject(preferences.getString("playlists", "{}")!!)
        return json.keys().asSequence().associateWith { name ->
            val ids = json.getJSONArray(name)
            List(ids.length()) { ids.getString(it) }
        }
    }

    fun putPlaylist(previous: String?, name: String?, ids: List<String>) {
        val next = playlists.toMutableMap()
        if (previous != null) next.remove(previous)
        if (name != null) next[name] = ids.distinct()
        val json = JSONObject()
        next.forEach { (title, items) -> json.put(title, JSONArray(items)) }
        preferences.edit().putString("playlists", json.toString()).apply()
        playlists = next
    }

    fun hideTabs(names: Set<String>) {
        hiddenTabs = names.toSet()
        preferences.edit().putStringSet("hiddenTabs", hiddenTabs).apply()
    }

    private fun sync(p: Player) {
        val id = p.currentMediaItem?.mediaId
        current = snapshot.byId[id] ?: current?.takeIf { it.id == id }
        playing = p.isPlaying
        playbackState = p.playbackState
        repeat = p.repeatMode
        shuffle = p.shuffleModeEnabled
    }

    override fun onEvents(player: Player, events: Player.Events) {
        sync(player)
        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
            getApplication<Application>().traceCounts("timeline", "items=${player.mediaItemCount} index=${player.currentMediaItemIndex}")
        }
    }
    override fun onPlayerError(error: PlaybackException) {
        this.error = when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
                "This device can’t play this audio format. Try another file."
            else -> "Playback failed. Check the file or reopen it from Files."
        }
    }
    override fun onCleared() {
        closed = true
        player?.removeListener(this)
        MediaController.releaseFuture(connection)
    }

    private fun item(track: Track) = MediaItem.Builder()
        .setUri(track.uri).setMediaId(track.id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title)
            .setArtist(track.artist).setAlbumTitle(track.album).build()).build()

    fun select(track: Track, play: Boolean = true, position: Long = 0,
               queue: List<Track> = songs) {
        if (recovery != null) return
        val p = player ?: return
        val index = queueIndex(track.id, queue.map { it.id })
        if (index < 0) return
        library.queueChanged(queue.mapTo(hashSetOf()) { it.location })
        p.setMediaItems(queue.map(::item), index, position)
        getApplication<Application>().traceCounts("queue", "requested=${queue.size} index=$index actual=${p.mediaItemCount}")
        p.playWhenReady = play
        p.prepare()
    }

    fun toggle() {
        val p = player ?: return
        when {
            p.isPlaying -> p.pause()
            p.mediaItemCount == 0 -> songs.firstOrNull()?.let { select(it) }
            else -> {
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                p.play()
            }
        }
    }

    private fun canonical(ids: Collection<String>) = ids.map { snapshot.aliases[it] ?: it }.distinct()

    fun refreshPreferences() {
        waves = WaveSettings.load(preferences)
        favorites = canonical(preferences.getStringSet("favorites", emptySet()).orEmpty()).toSet()
    }

    fun favorite(track: Track) {
        val key = track.id
        val existing = canonical(preferences.getStringSet("favorites", emptySet()).orEmpty()).toSet()
        favorites = if (key in existing) existing - key else existing + key
        preferences.edit().putStringSet("favorites", favorites).apply()
    }

    fun startEdit(track: Track) {
        if (!track.canEditCover) return
        closeEdit()
        editing = track
        query = track.suggestion().take(180)
        artworkSource = ArtworkSource.OPENVERSE
        checking = true
        accessJob = viewModelScope.launch {
            try { writable = library.writable(track) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { writable = null }
            finally { if (isActive) checking = false }
        }
    }

    fun closeEdit() {
        accessJob?.cancel()
        writable = null
        resetResults()
        editing = null
    }

    fun resetResults() {
        request++
        previewRequest++
        imageJob?.cancel()
        searchJob?.cancel()
        preview = null
        source = null
        results = emptyList()
        more = emptyMap()
        retry = null
        loading = false
        searching = false
        message = null
    }

    fun search(append: Boolean = false) {
        val phrase = query.trim()
        val track = editing ?: return
        if (phrase.isBlank() || loading || searching) return
        if (!append) resetResults()
        val version = ++request
        val token = more
        val selected = artworkSource
        val catalogue = selected == ArtworkSource.ALBUMS
        val provider = if (catalogue) "MusicBrainz" else selected.label
        searchStatus = "Searching $provider…"
        fun valid() = request == version && track == editing && phrase == query.trim() && selected == artworkSource
        searching = true
        message = null
        retry = { search(append) }
        searchJob = viewModelScope.launch {
            try {
                val loaded = mutableListOf<Tile>()
                suspend fun loadPage(recordings: Boolean): SearchPage {
                    val page = CoverSearch.search(phrase, selected, token, recordings)
                    ensureActive()
                    getApplication<Application>().traceCounts("art", "candidates=${page.images.size}")
                    var completed = 0
                    // Deliver each finished thumbnail immediately, even when the first host stalls.
                    channelFlow {
                        page.images.forEach { candidate -> launch { send(CoverSearch.tile(candidate)) } }
                    }.collect { tile ->
                        if (!valid()) return@collect
                        completed++
                        searchStatus = "Checked $completed of ${page.images.size} images"
                        if (tile != null) {
                            loaded.add(tile)
                            results = (results + tile).distinctBy { it.result.thumb }.takeLast(60)
                        }
                    }
                    return page
                }
                val bySong = catalogue && track.album.isBlank() && phrase == track.suggestion().trim()
                var page = loadPage(bySong)
                if (valid() && catalogue && loaded.isEmpty()) {
                    searchStatus = if (bySong) "Checking albums…" else "Checking song titles…"
                    page = loadPage(!bySong)
                }
                if (!valid()) return@launch
                more = page.next
                val failed = loaded.filter { it.bitmap == null }
                message = when {
                    page.images.isEmpty() -> "No matches on $provider. Try fewer words or switch sources."
                    loaded.isEmpty() -> "No album covers available. Try Openverse or Google Images."
                    failed.size == loaded.size -> "All $provider previews failed. ${failed.first().failure}"
                    failed.isNotEmpty() -> "${failed.size} previews failed. ${failed.first().failure}"
                    else -> null
                }
                getApplication<Application>().traceCounts("art", "decoded=${loaded.size - failed.size} failed=${failed.size}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (valid()) message = "$provider · ${feedback(e)}" }
            finally { if (valid()) searching = false }
        }
    }

    fun choose(uri: Uri? = null, result: ResultImage? = null) {
        val track = editing ?: return
        val version = ++previewRequest
        imageJob?.cancel()
        loading = true
        message = null
        retry = { choose(uri, result) }
        imageJob = viewModelScope.launch {
            try {
                val bitmap = if (uri != null) withContext(Dispatchers.IO) { store.image(uri) }
                    else CoverSearch.preview(requireNotNull(result))
                ensureActive()
                if (version == previewRequest && editing == track) {
                    preview = bitmap
                    source = result
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (version == previewRequest) message = if (uri == null) feedback(e)
                    else "Could not open this image. Choose a supported image up to 16 MiB."
            } finally { if (version == previewRequest) loading = false }
        }
    }

    fun write(restore: Boolean = false) {
        if (busy) return
        val target = (if (restore) recovery else writable) ?: return
        val image = preview
        if (!restore && (image == null || editing?.canEditCover != true)) return
        val p = player
        if (p == null && !restore) return
        val id = p?.currentMediaItem?.mediaId
        val position = p?.currentPosition ?: 0
        val resume = p?.playWhenReady == true
        busy = true
        // Stop releases the open data source while retaining the exact Media3 timeline.
        p?.pause()
        p?.stop()
        viewModelScope.launch {
            try {
                library.edit(target, image, restore)
                closeEdit()
                error = if (restore) "Original MP3 restored." else "Cover saved to the MP3."
            } catch (e: Exception) {
                error = if (restore) "Restore failed. Reconnect the original location and retry."
                    else e.message ?: "Unable to update the MP3."
            } finally {
                busy = false
                if (store.recovery != null) closeEdit()
                if (!closed && p != null && id != null && p.currentMediaItem?.mediaId == id && store.recovery == null) {
                    p.seekTo(position)
                    p.prepare()
                    p.playWhenReady = resume
                }
            }
        }
    }
}
