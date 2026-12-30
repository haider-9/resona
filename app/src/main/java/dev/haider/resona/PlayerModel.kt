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

class PlayerModel(app: Application) : AndroidViewModel(app), Player.Listener {
    val store = CoverStore(app)
    private val preferences = app.getSharedPreferences("player", 0)
    private val connection = MediaController.Builder(app,
        SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    var waves by mutableStateOf(WaveSettings.load(preferences))
        private set

    fun saveWaves(value: WaveSettings) {
        waves = value
        value.save(preferences)
    }

    var player by mutableStateOf<MediaController?>(null)
        private set
    var songs by mutableStateOf(store.library())
        private set
    var current by mutableStateOf<Track?>(null)
        private set
    var playing by mutableStateOf(false)
    var playbackState by mutableIntStateOf(Player.STATE_IDLE)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    var shuffle by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var favorites by mutableStateOf(preferences.getStringSet("favorites", emptySet()).orEmpty().toSet())
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var recovery by mutableStateOf(store.recovery)
    var editing by mutableStateOf<Track?>(null)
    var preview by mutableStateOf<Bitmap?>(null)
    var source by mutableStateOf<ResultImage?>(null)
    var query by mutableStateOf("")
    var albums by mutableStateOf(true)
    var results by mutableStateOf<List<ResultImage>>(emptyList())
    var searching by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    private var searchJob: Job? = null
    private var imageJob: Job? = null
    private var closed = false

    init {
        connection.addListener({
            if (!closed) try {
                val controller = connection.get()
                player = controller
                controller.addListener(this)
                sync(controller)
            } catch (_: Exception) { error = "Could not connect to playback. Reopen Resona." }
        }, app.mainExecutor)
    }

    private fun sync(p: Player) {
        val id = p.currentMediaItem?.mediaId
        current = songs.find { it.uri.toString() == id }
        playing = p.isPlaying
        playbackState = p.playbackState
        repeat = p.repeatMode
        shuffle = p.shuffleModeEnabled
    }

    override fun onEvents(player: Player, events: Player.Events) = sync(player)
    override fun onPlayerError(error: PlaybackException) {
        this.error = "Playback failed. Check the file or reopen it from Files."
    }
    override fun onCleared() {
        closed = true
        player?.removeListener(this)
        MediaController.releaseFuture(connection)
    }

    private fun item(track: Track) = MediaItem.Builder()
        .setUri(track.uri).setMediaId(track.uri.toString())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title)
            .setArtist(track.artist).setAlbumTitle(track.album).build()).build()

    fun add(uris: List<Uri>) {
        if (uris.isEmpty() || busy) return
        busy = true
        viewModelScope.launch {
            try {
                val imports = withContext(Dispatchers.IO) {
                    uris.distinct().mapNotNull { uri -> runCatching { store.import(uri) }.getOrNull() }
                }
                if (imports.size < uris.distinct().size) error = "Some files could not be opened as MP3s."
                val added = imports.filter { track -> songs.none { it.uri == track.uri } }
                songs = (songs + imports).associateBy { it.uri }.values.toList()
                store.persist(songs)
                if ((player?.mediaItemCount ?: 0) > 0) player?.addMediaItems(added.map(::item))
                if (imports.isNotEmpty() && current == null) select(imports.first(), false)
            } finally { busy = false }
        }
    }

    fun select(track: Track, play: Boolean = true, position: Long = 0) {
        if (recovery != null) return
        val p = player ?: return
        val index = songs.indexOfFirst { it.uri == track.uri }
        if (index < 0) return
        p.setMediaItems(songs.map(::item), index, position)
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

    fun refreshPreferences() {
        waves = WaveSettings.load(preferences)
        favorites = preferences.getStringSet("favorites", emptySet()).orEmpty().toSet()
    }

    fun favorite(track: Track) {
        val key = track.uri.toString()
        val existing = preferences.getStringSet("favorites", emptySet()).orEmpty()
        favorites = if (key in existing) existing - key else existing + key
        preferences.edit().putStringSet("favorites", favorites).apply()
    }

    fun startEdit(track: Track) {
        closeEdit()
        editing = track
        query = listOf(track.album.ifBlank { track.title }, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        albums = true
    }

    fun closeEdit() {
        imageJob?.cancel()
        resetResults()
        preview = null
        source = null
        editing = null
        loading = false
    }

    fun resetResults() {
        searchJob?.cancel()
        results = emptyList()
        searching = false
        message = null
    }

    fun search() {
        resetResults()
        if (query.isBlank()) return
        val phrase = query
        val albumSearch = albums
        searching = true
        searchJob = viewModelScope.launch {
            try {
                results = CoverSearch.search(phrase, albumSearch)
                if (results.isEmpty()) message = "No matches. Try another search or choose a local photo."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "Search unavailable. Check your connection or use a local photo." }
            finally { if (isActive) searching = false }
        }
    }

    fun choose(uri: Uri? = null, result: ResultImage? = null) {
        if (editing == null) return
        imageJob?.cancel()
        loading = true
        message = null
        imageJob = viewModelScope.launch {
            try {
                preview = if (uri != null) withContext(Dispatchers.IO) { store.image(uri) }
                    else CoverSearch.bitmap(requireNotNull(result).image, 1200)
                source = result
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "Could not open this image. Choose another one." }
            finally { if (isActive) loading = false }
        }
    }

    fun write(restore: Boolean = false) {
        if (busy) return
        val target = if (restore) recovery else editing?.uri
        if (target == null) return
        val image = preview
        if (!restore && image == null) return
        val p = player ?: return
        val track = current
        val position = p.currentPosition
        val resume = p.isPlaying
        busy = true
        p.pause()
        p.clearMediaItems()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO + NonCancellable) {
                    if (restore) store.restore() else store.save(target, requireNotNull(image))
                }
                revision++
                closeEdit()
                error = if (restore) "Original MP3 restored." else "Cover saved to the MP3."
            } catch (e: Exception) {
                error = e.message?.takeIf { it.isNotBlank() } ?: "Unable to update the MP3."
            } finally {
                recovery = store.recovery
                busy = false
                if (recovery != null) closeEdit()
                if (!closed && track != null && recovery == null) select(track, resume, position)
            }
        }
    }
}
