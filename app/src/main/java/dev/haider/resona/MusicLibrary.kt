package dev.haider.resona

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private enum class Section(val title: String) {
    FAVORITES("Favorites"), PLAYLISTS("Playlists"), TRACKS("Tracks"), ALBUMS("Albums"),
    ARTISTS("Artists"), FOLDERS("Folders"), GENRES("Genres"), COMPOSERS("Composers");

    fun group(track: Track) = when (this) {
        ALBUMS -> track.album.ifBlank { "Unknown album" }
        ARTISTS -> track.artist.ifBlank { "Unknown artist" }
        FOLDERS -> track.folder.ifBlank { "Unknown folder" }
        GENRES -> track.genre.ifBlank { "Unknown genre" }
        COMPOSERS -> track.composer.ifBlank { "Unknown composer" }
        else -> ""
    }
}

@Composable
internal fun MusicLibrary(model: PlayerModel, active: Track, add: () -> Unit,
                          waves: () -> Unit, open: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var manage by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val tabs = Section.entries.filter { it.ordinal < 3 || it.name !in model.hiddenTabs }
    var lastTab by rememberSaveable { mutableStateOf(Section.TRACKS) }
    val pager = rememberPagerState(initialPage = tabs.indexOf(lastTab).takeIf { it >= 0 } ?: 2) { tabs.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager.settledPage, tabs) { lastTab = tabs.getOrNull(pager.settledPage) ?: Section.TRACKS }
    val closeSearch = { searching = false; query = "" }
    BackHandler(searching, onBack = closeSearch)
    if (manage) {
        ManageTabs(model.hiddenTabs, { manage = false }) { hidden ->
            val target = Section.entries.filterNot { it.name in hidden }.indexOf(lastTab)
            model.hideTabs(hidden)
            manage = false
            scope.launch { pager.scrollToPage(if (target < 0) 2 else target) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (searching) {
                OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.weight(1f),
                    placeholder = { Text("Search your music") }, shape = RoundedCornerShape(24.dp),
                    trailingIcon = { Glyph(Icons.Rounded.Close, "Close search", closeSearch) })
            } else {
                Text("Resona", fontWeight = FontWeight.Bold, fontSize = 28.sp, letterSpacing = (-1).sp,
                    modifier = Modifier.weight(1f), maxLines = 1)
                Glyph(Icons.Rounded.Search, "Search library") { searching = true }
                Glyph(Icons.Rounded.GraphicEq, "Organic waves", waves)
                Glyph(Icons.Rounded.Add, "Add MP3s", add)
                Box {
                    Glyph(Icons.Rounded.MoreVert, "More options") { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Manage tabs") }, onClick = { menu = false; manage = true })
                        DropdownMenuItem(text = { Text("Open lock player") }, onClick = {
                            menu = false
                            if (model.current == null) model.select(active, false)
                            open()
                        })
                    }
                }
            }
        }
        val selected = pager.currentPage.coerceIn(tabs.indices)
        ScrollableTabRow(selectedTabIndex = selected, edgePadding = 8.dp,
            containerColor = Color.Transparent, divider = {}, indicator = {}) {
            tabs.forEachIndexed { i, tab ->
                val chosen = selected == i
                Tab(selected = chosen, onClick = { scope.launch { pager.animateScrollToPage(i) } },
                    modifier = Modifier.padding(horizontal = 2.dp).clip(RoundedCornerShape(24.dp))
                        .background(if (chosen) accent.copy(alpha = .18f) else Color.Transparent),
                    selectedContentColor = accent, unselectedContentColor = quiet) {
                    Text(tab.title, modifier = Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
                        fontSize = 16.sp, maxLines = 1, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(),
            key = { tabs[it].name }, verticalAlignment = Alignment.Top) { index ->
            LibraryPage(model, tabs[index], query.trim(), open)
        }
        MiniPlayer(model, active, open)
    }
}

@Composable
private fun ManageTabs(hidden: Set<String>, dismiss: () -> Unit, save: (Set<String>) -> Unit) {
    var draft by remember { mutableStateOf(hidden) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Manage tabs") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for (tab in Section.entries) {
                val optional = tab.ordinal >= 3
                val checked = !optional || tab.name !in draft
                Row(Modifier.fillMaxWidth().clickable(enabled = optional) {
                    draft = if (checked) draft + tab.name else draft - tab.name
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tab.title, Modifier.weight(1f))
                    Checkbox(checked, onCheckedChange = null, enabled = optional)
                }
            }
        }
    }, confirmButton = { Button(onClick = { save(draft) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
private fun MiniPlayer(model: PlayerModel, track: Track, open: () -> Unit) {
    var tint by remember(track.uri) { mutableStateOf<Color?>(null) }
    val p = model.player
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize()) {
            OrganicAura(tint, model.playing && !model.busy, model.waves, compact = true)
        }
        Row(Modifier.padding(horizontal = 13.dp, vertical = 19.dp).fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)).background(Color(0xFF24232E))
            .clickable(enabled = p != null) {
                if (model.current == null) model.select(track, false)
                open()
            }.padding(start = 10.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Artwork(model, track.uri, 46.dp) { tint = it }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(track.artist.ifBlank { "Unknown artist" }, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = quiet)
            }
            if (LocalConfiguration.current.screenWidthDp >= 380)
                Glyph(Icons.Rounded.SkipPrevious, "Previous") { p?.seekToPrevious() }
            Glyph(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if (model.playing) "Pause" else "Play", model::toggle)
            Glyph(Icons.Rounded.SkipNext, "Next") { p?.seekToNext() }
        }
    }
}

private fun Track.matches(text: String) = text.isEmpty() ||
    listOf(title, artist, album, folder, genre, composer).any { it.contains(text, ignoreCase = true) }

@Composable
private fun LibraryPage(model: PlayerModel, tab: Section, query: String, open: () -> Unit) {
    var detail by rememberSaveable(tab) { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val playlists = tab == Section.PLAYLISTS
    val grouped = tab.ordinal >= 3 || playlists
    val songs = model.songs
    val favorites = model.favorites
    val collections = remember(tab, songs, model.playlists) {
        when {
            playlists -> {
                val byId = songs.associateBy { it.uri.toString() }
                model.playlists.mapValues { (_, ids) -> ids.mapNotNull { byId[it] } }
            }
            grouped -> songs.groupBy(tab::group)
            else -> emptyMap()
        }.toSortedMap(compareBy<String> { it.lowercase() }.thenBy { it })
    }
    val current = detail
    BackHandler(current != null) { detail = null }
    if (editing) {
        PlaylistEditor(model, current, dismiss = { editing = false }) { name, ids ->
            model.putPlaylist(current, name, ids)
            editing = false
            detail = name
        }
    }
    if (deleting && current != null) {
        AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete playlist?") },
            text = { Text("Remove “$current” from playlists? The MP3 files will stay on your phone.") },
            confirmButton = { TextButton(onClick = {
                model.putPlaylist(current, null, emptyList())
                deleting = false
                detail = null
            }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    }
    if (grouped && current == null) {
        val groups = remember(collections, query) {
            collections.entries.filter { (name, tracks) ->
                name.contains(query, true) || tracks.any { it.matches(query) }
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (playlists) {
                TextButton(onClick = { editing = true }, modifier = Modifier.padding(start = 10.dp, top = 8.dp)) {
                    Icon(Icons.Rounded.Add, null)
                    Text("Create playlist")
                }
            }
            if (groups.isEmpty()) EmptyText(if (query.isNotEmpty()) "No matches" else "Create a playlist to group your tracks.")
            else if (tab == Section.ALBUMS) {
                LazyVerticalGrid(GridCells.Adaptive(135.dp), contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(groups, key = { it.key }) { (name, tracks) ->
                        Column(Modifier.clickable { detail = name }) {
                            BoxWithConstraints(Modifier.fillMaxWidth()) { Artwork(model, tracks.first().uri, maxWidth) }
                            Text(name, Modifier.padding(top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold)
                            Count(tracks.size)
                        }
                    }
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(vertical = 10.dp)) {
                    items(groups, key = { it.key }) { (name, tracks) ->
                        Row(Modifier.fillMaxWidth().clickable { detail = name }.padding(horizontal = 18.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (tracks.isNotEmpty()) Artwork(model, tracks.first().uri, 50.dp)
                            else Icon(Icons.Rounded.QueueMusic, null, Modifier.size(50.dp), tint = accent)
                            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                Count(tracks.size)
                            }
                            Icon(Icons.Rounded.ChevronRight, null, tint = quiet)
                        }
                    }
                }
            }
        }
        return
    }
    val list = remember(query, current, collections, songs, favorites) {
        val base = when {
            current != null -> collections[current].orEmpty()
            tab == Section.FAVORITES -> songs.filter { it.uri.toString() in favorites }
            else -> songs
        }
        base.filter { it.matches(query) || current?.contains(query, true) == true }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = if (current == null) 20.dp else 4.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (current != null) Glyph(Icons.AutoMirrored.Rounded.ArrowBack, "Back to ${tab.title}") { detail = null }
            Column(Modifier.weight(1f)) {
                if (current != null) Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold)
                Count(list.size)
            }
            if (playlists) {
                Glyph(Icons.Rounded.Edit, "Edit playlist") { editing = true }
                Glyph(Icons.Rounded.DeleteOutline, "Delete playlist") { deleting = true }
            }
            if (list.isNotEmpty()) {
                Glyph(Icons.Rounded.Shuffle, "Shuffle tracks") {
                    model.player?.shuffleModeEnabled = true
                    model.select(list.random(), queue = list)
                    open()
                }
                Glyph(Icons.Rounded.PlayCircle, "Play all") {
                    model.player?.shuffleModeEnabled = false
                    model.select(list.first(), queue = list)
                    open()
                }
            }
        }
        if (list.isEmpty()) EmptyText(when {
            query.isNotBlank() -> "No matches"
            playlists -> "Tap the pencil to add tracks."
            else -> "Tap a heart to save a favorite."
        })
        else LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
            items(list, key = { it.uri.toString() }) { track ->
                Row(Modifier.fillMaxWidth().clickable(enabled = model.player != null) {
                    model.select(track, queue = list)
                    open()
                }.padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Artwork(model, track.uri, 50.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                        Text(track.title, color = if (track.uri == model.current?.uri) accent else Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(track.artist.ifBlank { "Unknown artist" }, color = quiet, fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val liked = track.uri.toString() in favorites
                    IconButton(onClick = { model.favorite(track) }) {
                        Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if (liked) "Remove favorite" else "Add favorite", tint = if (liked) accent else quiet)
                    }
                    Glyph(Icons.Rounded.Edit, "Change cover for ${track.title}") { model.startEdit(track) }
                }
            }
        }
    }
}

@Composable
private fun Count(size: Int) {
    Text(if (size == 1) "1 track" else "$size tracks", color = quiet, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun EmptyText(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { Text(text, color = quiet) }
}

@Composable
private fun PlaylistEditor(model: PlayerModel, existing: String?, dismiss: () -> Unit,
                           save: (String, List<String>) -> Unit) {
    var name by rememberSaveable { mutableStateOf(existing.orEmpty()) }
    var ids by remember { mutableStateOf(model.playlists[existing].orEmpty()) }
    val duplicate = model.playlists.keys.any { it != existing && it.equals(name.trim(), true) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (existing == null) "New playlist" else "Edit playlist") },
        text = {
            Column {
                OutlinedTextField(name, { name = it.take(80) }, label = { Text("Playlist name") },
                    singleLine = true, isError = duplicate)
                if (duplicate) Text("Playlist already exists.", color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(12.dp))
                Count(ids.size)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(model.songs, key = { it.uri.toString() }) { song ->
                        val id = song.uri.toString()
                        val checked = id in ids
                        Row(Modifier.fillMaxWidth().clickable { ids = if (checked) ids - id else ids + id }
                            .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, null)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = quiet)
                            }
                        }
                    }
                }
            }
        }, confirmButton = {
            Button(onClick = { save(name.trim(), ids) }, enabled = !duplicate && name.isNotBlank()) { Text("Save") }
        }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
