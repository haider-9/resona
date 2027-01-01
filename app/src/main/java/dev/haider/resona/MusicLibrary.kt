package dev.haider.resona

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
internal fun MusicLibrary(model: PlayerModel, active: Track, add: ImportActions, appearance: () -> Unit, open: () -> Unit) {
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
    var navigation by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(model.viewAll) {
        if (model.viewAll) {
            closeSearch()
            navigation++
            pager.scrollToPage(tabs.indexOf(Section.TRACKS))
            model.viewAll = false
        }
    }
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
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (searching) {
                OutlinedTextField(
                    query, { query = it }, singleLine = true, modifier = Modifier.weight(1f),
                    placeholder = { Text("Search your music") }, shape = controlShape,
                    trailingIcon = { GlyphButton(Icons.Rounded.Close, "Close search", onClick = closeSearch) },
                )
            } else {
                Text("Resona", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f), maxLines = 1)
                Action(Icons.Rounded.Search, "Search library") { searching = true }
                Action(Icons.Rounded.Palette, "Appearance", onClick = appearance)
                AddMenu(add)
                Box {
                    Action(Icons.Rounded.MoreVert, "More options") { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, shape = panelShape) {
                        DropdownMenuItem(text = { Text("App updates") }, onClick = { menu = false; model.updates.visible = true })
                        DropdownMenuItem(text = { Text("Manage tabs") }, onClick = { menu = false; manage = true })
                    }
                }
            }
        }

        val selected = pager.currentPage.coerceIn(tabs.indices)
        ScrollableTabRow(selectedTabIndex = selected, edgePadding = 12.dp, containerColor = Color.Transparent, divider = {}, indicator = {}) {
            tabs.forEachIndexed { i, tab ->
                val chosen = selected == i
                Tab(
                    selected = chosen,
                    onClick = { scope.launch { pager.animateScrollToPage(i) } },
                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 6.dp).clip(controlShape)
                        .background(if (chosen) c.primaryContainer else c.surfaceContainerLow),
                    selectedContentColor = c.onPrimaryContainer,
                    unselectedContentColor = c.onSurfaceVariant,
                ) {
                    Text(tab.title, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }

        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), key = { tabs[it].name + navigation }, verticalAlignment = Alignment.Top) { index ->
            LibraryPage(model, tabs[index], query.trim(), open)
        }
        MiniPlayer(model, active, open)
    }
}

@Composable
private fun ManageTabs(hidden: Set<String>, dismiss: () -> Unit, save: (Set<String>) -> Unit) {
    var draft by remember { mutableStateOf(hidden) }
    AlertDialog(onDismissRequest = dismiss, title = { SectionTitle("Manage tabs") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for (tab in Section.entries) {
                val optional = tab.ordinal >= 3
                val checked = !optional || tab.name !in draft
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = optional) {
                    draft = if (checked) draft + tab.name else draft - tab.name
                }.padding(vertical = 10.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tab.title, Modifier.weight(1f))
                    Checkbox(checked, onCheckedChange = null, enabled = optional)
                }
            }
        }
    }, confirmButton = { Button(onClick = { save(draft) }, shape = controlShape) { Text("Apply") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
private fun MiniPlayer(model: PlayerModel, track: Track, open: () -> Unit) {
    val p = resonaPrefs
    var tint by remember(track.uri) { mutableStateOf<Color?>(null) }
    val player = model.player
    Surface(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp).fillMaxWidth(),
        shape = panelShape,
        color = c.surfaceContainerHigh,
        tonalElevation = 2.dp,
    ) {
        Box {
            Box(Modifier.matchParentSize()) { OrganicAura(tint, model.playing && !model.busy, model.waves, compact = true) }
            Row(
                Modifier.fillMaxWidth().clickable(enabled = player != null) {
                    if (model.current == null) model.select(track, false)
                    open()
                }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(model, track, 52.dp, shape = if (p.styleEnum == ResonaStyle.COOKIE) CookieShape(9, .5f) else RoundedCornerShape(14.dp)) { tint = it }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    Text(track.artist.ifBlank { "Unknown artist" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
                if (LocalConfiguration.current.screenWidthDp >= 380) Action(Icons.Rounded.SkipPrevious, "Previous") { player?.seekToPrevious() }
                Medallion(size = 46, selected = true, lobes = if (model.playing) 6 else 12, onClick = model::toggle) {
                    Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (model.playing) "Pause" else "Play")
                }
                Action(Icons.Rounded.SkipNext, "Next") { player?.seekToNext() }
            }
        }
    }
}

@Composable
private fun LibraryPage(model: PlayerModel, tab: Section, query: String, open: () -> Unit) {
    var detail by rememberSaveable(tab) { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val playlists = tab == Section.PLAYLISTS
    val grouped = tab.ordinal >= 3 || playlists
    val songs = model.songs
    val favorites = model.favorites
    val current = detail
    val saved = model.playlists
    val byId = model.snapshot.byId
    val page = if (tab == Section.TRACKS && query.isEmpty()) LibraryView(songs)
    else key(tab, current, query) {
        val data by produceState<LibraryView?>(null, songs, favorites, saved) {
            value = withContext(Dispatchers.Default) {
                browse(tab, current, query, songs, byId, favorites, saved)
            }
        }
        data
    }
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
            text = { Text("Remove “$current” from playlists? The audio files will stay on your phone.") },
            confirmButton = { TextButton(onClick = { model.putPlaylist(current, null, emptyList()); deleting = false; detail = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    }
    if (page == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (grouped && current == null) {
        val groups = page.groups
        Column(Modifier.fillMaxSize()) {
            if (playlists) {
                TextButton(onClick = { editing = true }, modifier = Modifier.padding(start = 12.dp, top = 8.dp), shape = controlShape) {
                    Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(8.dp)); Text("Create playlist")
                }
            }
            if (groups.isEmpty()) EmptyText(if (query.isNotEmpty()) "No matches" else if (playlists) "Create a playlist to group your tracks." else "Nothing here yet.")
            else if (tab == Section.ALBUMS) {
                LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(groups, key = { it.key }) { (name, tracks) ->
                        Column(Modifier.clip(RoundedCornerShape(18.dp)).clickable { detail = name }.padding(4.dp)) {
                            Artwork(model, tracks.first(), 160.dp, shape = panelShape)
                            Text(name, Modifier.padding(top = 10.dp, start = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Count(tracks.size, Modifier.padding(start = 4.dp))
                        }
                    }
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(vertical = 10.dp)) {
                    items(groups, key = { it.key }) { (name, tracks) ->
                        Row(Modifier.fillMaxWidth().clickable { detail = name }.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (tracks.isNotEmpty()) Artwork(model, tracks.first(), 52.dp) else Medallion(52, selected = false) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) }
                            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Count(tracks.size)
                            }
                            Icon(Icons.Rounded.ChevronRight, null, tint = c.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        return
    }

    val list = page.tracks
    if (tab == Section.TRACKS) LaunchedEffect(list.size) {
        model.getApplication<android.app.Application>().traceCounts("tracks", "rows=${list.size}")
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = if (current == null) 20.dp else 6.dp, end = 10.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (current != null) Action(Icons.AutoMirrored.Rounded.ArrowBack, "Back to ${tab.title}") { detail = null }
            Column(Modifier.weight(1f)) {
                if (current != null) Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Count(list.size)
            }
            if (playlists) {
                Action(Icons.Rounded.Edit, "Edit playlist") { editing = true }
                Action(Icons.Rounded.DeleteOutline, "Delete playlist") { deleting = true }
            }
            if (list.isNotEmpty()) {
                Action(Icons.Rounded.Shuffle, "Shuffle tracks") { model.player?.shuffleModeEnabled = true; model.select(list.random(), queue = list); open() }
                Action(Icons.Rounded.PlayCircle, "Play all") { model.player?.shuffleModeEnabled = false; model.select(list.first(), queue = list); open() }
            }
        }
        if (list.isEmpty()) EmptyText(when {
            query.isNotBlank() -> "No matches"
            tab == Section.FAVORITES -> "Tap a heart to save a favorite."
            playlists -> "Tap the pencil to add tracks."
            else -> "Nothing here yet."
        })
        else LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            items(list, key = { it.id }) { track ->
                val playing = track.id == model.current?.id
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = model.player != null) { model.select(track, queue = list); open() }
                        .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(model, track, 52.dp)
                    Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
                        Text(track.title, color = if (playing) c.primary else c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal)
                        Text(track.artist.ifBlank { "Unknown artist" }, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val liked = track.id in favorites
                    IconButton(onClick = { model.favorite(track) }) {
                        Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "Remove favorite" else "Add favorite", tint = if (liked) c.primary else c.onSurfaceVariant)
                    }
                    if (track.canEditCover) Action(Icons.Rounded.Edit, "Change cover for ${track.title}") { model.startEdit(track) }
                }
            }
        }
    }
}

@Composable
private fun Count(size: Int, modifier: Modifier = Modifier) {
    Text(if (size == 1) "1 track" else "$size tracks", modifier, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun EmptyText(text: String) {
    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
        Panel(Modifier.fillMaxWidth(.9f)) {
            Text(text, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun PlaylistEditor(model: PlayerModel, existing: String?, dismiss: () -> Unit, save: (String, List<String>) -> Unit) {
    var name by rememberSaveable { mutableStateOf(existing.orEmpty()) }
    var ids by remember { mutableStateOf(model.playlists[existing].orEmpty()) }
    val duplicate = model.playlists.keys.any { it != existing && it.equals(name.trim(), true) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (existing == null) "New playlist" else "Edit playlist") }, text = {
        Column {
            OutlinedTextField(name, { name = it.take(80) }, label = { Text("Playlist name") }, singleLine = true, isError = duplicate, shape = controlShape)
            if (duplicate) Text("Playlist already exists.", color = c.error, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            Count(ids.size)
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(model.songs, key = { it.id }) { song ->
                    val id = song.id
                    val checked = id in ids
                    Row(Modifier.fillMaxWidth().clickable { ids = if (checked) ids - id else ids + id }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, null)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }, confirmButton = { Button(onClick = { save(name.trim(), ids) }, enabled = !duplicate && name.isNotBlank(), shape = controlShape) { Text("Save") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
