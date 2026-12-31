package com.janeluo.tuneunseal.designsystem.model

/** Results of a case-insensitive local library search. */
data class SearchResults(
    val tracks: List<TrackUiModel>,
    val albums: List<AlbumUiModel>,
    val artists: List<ArtistUiModel>,
) {
    val isEmpty: Boolean get() = tracks.isEmpty() && albums.isEmpty() && artists.isEmpty()
}

fun String.containsIgnoreCase(query: String): Boolean = contains(query, ignoreCase = true)

/**
 * Search local tracks, albums and artists. Blank queries return empty results;
 * matching is case-insensitive `contains` on title/artist/album (tracks) and
 * name/artist (albums).
 */
fun searchLibrary(
    tracks: List<TrackUiModel>,
    albums: List<AlbumUiModel>,
    artists: List<ArtistUiModel>,
    query: String,
): SearchResults {
    val q = query.trim()
    if (q.isEmpty()) return SearchResults(emptyList(), emptyList(), emptyList())
    return SearchResults(
        tracks = tracks.filter {
            it.title.containsIgnoreCase(q) || it.artist.containsIgnoreCase(q) || it.album.containsIgnoreCase(q)
        },
        albums = albums.filter { it.name.containsIgnoreCase(q) || it.artist.containsIgnoreCase(q) },
        artists = artists.filter { it.name.containsIgnoreCase(q) },
    )
}
