package dev.haider.resona

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlin.math.abs

private class LyricsSearch(track: Track) {
    var title by mutableStateOf(if (track.taggedTitle) track.title.trim() else "")
    var artist by mutableStateOf(track.artist.trim())
    var editing by mutableStateOf(false)
    var checkedStorage = false
    var result by mutableStateOf<LyricsResult?>(null)
}

@Composable
internal fun RecordPages(model: PlayerModel, track: Track, disc: @Composable (Boolean) -> Unit) {
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    val search = remember(track.id, track.title, track.taggedTitle, track.artist, track.album) {
        LyricsSearch(track)
    }
    Column(Modifier.widthIn(max = 380.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(pager, Modifier.fillMaxWidth().aspectRatio(1f)) { page ->
            if (page == 0) disc(pager.settledPage == 0)
            else key(search) {
                LyricsPage(model, track, search, pager.settledPage == 1)
            }
        }
        Row(Modifier.selectableGroup()) {
            listOf("Record", "Lyrics").forEachIndexed { index, label ->
                val selected = pager.currentPage == index
                Box(Modifier.size(48.dp).clip(CircleShape)
                    .semantics { contentDescription = label }
                    .selectable(selected, role = Role.Tab) {
                        scope.launch { pager.animateScrollToPage(index) }
                    }, contentAlignment = Alignment.Center) {
                    Box(Modifier.offset(x = if (index == 0) 12.dp else (-12).dp)
                        .size(if (selected) 9.dp else 7.dp)
                        .background(LocalContentColor.current.copy(alpha = if (selected) 1f else .32f), CircleShape))
                }
            }
        }
    }
}

@Composable
private fun LyricsPage(model: PlayerModel, track: Track, search: LyricsSearch, visible: Boolean) = with(search) {
    val player = model.player
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val store = remember(context) { LyricsStore(context.filesDir.resolve("lyrics")) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(visible, attempt, editing, player, lifecycle) {
        if (!visible || editing) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (result != null) return@repeatOnLifecycle
            if (!checkedStorage) {
                val saved = store.read(track)
                checkedStorage = true
                if (saved != null) {
                    title = saved.title
                    artist = saved.artist
                    result = saved.result
                    return@repeatOnLifecycle
                }
                if (title.isBlank() || artist.isBlank()) {
                    editing = true
                    return@repeatOnLifecycle
                }
            }
            val seconds = if (player != null && player.currentMediaItem?.mediaId == track.id)
                (player.duration.coerceAtLeast(0) + 500) / 1000 else 0L
            result = store.load(track, LyricsQuery(title.trim(), artist.trim(), track.album.trim(), seconds))
        }
    }
    val data = result
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(36.dp))
        .background(LocalContentColor.current.copy(alpha = .055f)).padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        when {
            editing -> {
                Text("Search LRCLIB", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(title, { title = it }, label = { Text("Song title") }, singleLine = true)
                OutlinedTextField(artist, { artist = it }, label = { Text("Artist") }, singleLine = true)
                Button(onClick = { result = null; editing = false }, enabled = title.isNotBlank() && artist.isNotBlank()) {
                    Text("Find lyrics")
                }
            }
            data == null -> {
                CircularProgressIndicator(Modifier.size(28.dp))
                Text("Loading lyrics…", Modifier.padding(top = 12.dp))
            }
            data.lines.isEmpty() -> {
                Text(data.message, textAlign = TextAlign.Center)
                Row {
                    if (data.retry) TextButton(onClick = { result = null; attempt++ }) { Text("Retry") }
                    TextButton(onClick = { editing = true }) { Text("Edit search") }
                }
            }
            visible -> SongLines(model, track, data.lines) { editing = true }
            else -> Unit
        }
    }
}

@Composable
private fun ColumnScope.SongLines(model: PlayerModel, track: Track, lines: List<Verse>, edit: () -> Unit) {
    val player = model.player
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val timed = lines.first().ms >= 0
    val state = rememberLazyListState()
    val dragging by state.interactionSource.collectIsDraggedAsState()
    var follow by remember { mutableStateOf(true) }
    var current by remember { mutableIntStateOf(-1) }
    LaunchedEffect(dragging) { if (dragging) follow = false }
    LaunchedEffect(player, lifecycle, timed) {
        if (player == null || !timed) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                if (player.currentMediaItem?.mediaId == track.id)
                    current = lines.currentVerse(player.currentPosition.coerceAtLeast(0))
                delay(if (player.isPlaying) 120L else 400L)
            }
        }
    }
    LaunchedEffect(current, follow) {
        if (timed && follow) {
            val target = current.coerceAtLeast(0)
            if (abs(state.firstVisibleItemIndex - target) > 4) state.scrollToItem(target)
            else state.animateScrollToItem(target)
        }
    }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val inset = if (timed) maxHeight * .4f else 12.dp
        LazyColumn(Modifier.fillMaxSize(), state, contentPadding = PaddingValues(vertical = inset)) {
            itemsIndexed(lines) { index, line ->
                val active = current == index
                val seek = if (!timed || player == null) Modifier else Modifier.clickable(onClickLabel = "Seek to line") {
                    if (player.currentMediaItem?.mediaId == track.id) {
                        player.seekTo(line.ms.coerceAtLeast(0))
                        follow = true
                    }
                }
                Text(if (timed && line.words.isBlank()) "•••" else line.words,
                    Modifier.fillMaxWidth().then(seek).padding(vertical = if (timed) 10.dp else 4.dp),
                    style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = LocalContentColor.current.copy(alpha = if (active || !timed) 1f else .57f))
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (timed) "LRCLIB" else "LRCLIB · Unsynced", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.weight(1f))
        if (timed && !follow) TextButton(onClick = { follow = true }) { Text("Follow song") }
        TextButton(onClick = edit) { Text("Edit search") }
    }
}
