package dev.haider.resona

internal enum class Section(val title: String) {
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

private fun Track.matches(text: String) = text.isEmpty() || title.contains(text, true) ||
    artist.contains(text, true) || album.contains(text, true) || folder.contains(text, true) ||
    genre.contains(text, true) || composer.contains(text, true)

internal data class LibraryView(
    val tracks: List<Track> = emptyList(),
    val groups: List<Map.Entry<String, List<Track>>> = emptyList()
)

// The exact list rendered by the page is passed to Media3 on selection.
internal fun browse(tab: Section, detail: String?, query: String, songs: List<Track>,
                    byId: Map<String, Track>, favorites: Set<String>,
                    playlists: Map<String, List<String>>): LibraryView {
    val grouped = tab == Section.PLAYLISTS || tab.ordinal >= 3
    if (grouped && detail == null) {
        val groups = if (tab == Section.PLAYLISTS)
            playlists.mapValues { (_, ids) -> ids.mapNotNull(byId::get) }
        else songs.groupBy(tab::group)
        return LibraryView(groups = groups.entries.filter { (name, tracks) ->
            query.isBlank() || name.contains(query, true) || tracks.any { it.matches(query) }
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key }))
    }
    val base = when {
        tab == Section.FAVORITES -> songs.filter { it.id in favorites }
        tab == Section.PLAYLISTS -> playlists[detail].orEmpty().mapNotNull(byId::get)
        grouped -> songs.filter { tab.group(it) == detail }
        else -> songs
    }
    return LibraryView(if (query.isEmpty() || detail?.contains(query, true) == true) base
        else base.filter { it.matches(query) })
}
