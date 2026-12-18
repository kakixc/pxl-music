package com.lostf1sh.pixelplayeross.presentation.screens.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.musicsearch.ArtistTrackCursor
import com.lostf1sh.pixelplayeross.data.musicsearch.FollowedOnlineArtists
import com.lostf1sh.pixelplayeross.data.musicsearch.MusicSearchSource
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineMusicSearch
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineTrack
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineArtist
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineArtistProfile
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineArtistRef
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineSearchResults
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineCursor
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlinePage
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlinePlaylist
import com.lostf1sh.pixelplayeross.data.musicsearch.orderedArtistTracks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun MusicSearchSourceChips(
    selected: MusicSearchSource,
    onSelect: (MusicSearchSource) -> Unit,
    onOpenFollowing: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MusicSearchSource.entries.forEach { source ->
                FilterChip(selected = selected == source, onClick = { onSelect(source) }, label = {
                    Text(stringResource(source.labelRes))
                })
            }
        }
        TextButton(onClick = onOpenFollowing) { Text(stringResource(R.string.pxl_artist_follows)) }
    }
}

private val MusicSearchSource.labelRes: Int
    get() = when (this) {
        MusicSearchSource.LIBRARY -> R.string.pxl_search_library
        MusicSearchSource.YOUTUBE_MUSIC -> R.string.pxl_search_youtube
        MusicSearchSource.SOUNDCLOUD -> R.string.pxl_search_soundcloud
    }

internal sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data object Error : LoadState<Nothing>
    data class Ready<T>(val value: T) : LoadState<T>
}

@Composable
internal fun OnlineMusicResults(
    source: MusicSearchSource,
    query: String,
    bottomPadding: Dp,
    onPlayYouTubeMusic: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
    onPlaySoundCloud: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
    artistProfile: OnlineArtistRef?,
    playlistProfile: OnlinePlaylist?,
    profileTopPadding: Dp,
    isFollowed: Boolean,
    onToggleFollow: (OnlineArtistRef) -> Unit,
    onOpenArtist: (OnlineArtistRef) -> Unit,
    onCloseArtist: () -> Unit,
    onOpenPlaylist: (OnlinePlaylist) -> Unit,
    onClosePlaylist: () -> Unit,
) {
    val search = remember { OnlineMusicSearch() }
    var retry by remember(source, query) { mutableStateOf(0) }
    var results by remember(source, query, retry) { mutableStateOf<LoadState<OnlineSearchResults>>(LoadState.Loading) }
    var playlistsSelected by rememberSaveable(source) { mutableStateOf(false) }
    val songListState = key(source, query) { rememberLazyListState() }
    val playlistListState = key(source, query, "playlists") { rememberLazyListState() }
    var playlistsStarted by remember(source, query) { mutableStateOf(false) }
    var playlistRetry by remember(source, query) { mutableStateOf(0) }
    var playlists by remember(source, query, playlistRetry) {
        mutableStateOf<LoadState<OnlinePage<OnlinePlaylist>>>(LoadState.Loading)
    }
    val songPaging = remember(source, query, retry) { OnlinePaging() }
    val playlistPaging = remember(source, query, playlistRetry) { OnlinePaging() }
    val activeSource = artistProfile?.source ?: playlistProfile?.source ?: source
    val play = if (activeSource == MusicSearchSource.SOUNDCLOUD) onPlaySoundCloud else onPlayYouTubeMusic
    val playError = if (activeSource == MusicSearchSource.SOUNDCLOUD) {
        R.string.pxl_soundcloud_playback_failed
    } else R.string.pxl_youtube_playback_failed

    LaunchedEffect(source, query, retry) {
        if (source != MusicSearchSource.LIBRARY && query.isNotBlank()) results = load { search.search(source, query) }
    }
    LaunchedEffect(source, query, playlistsSelected) {
        if (playlistsSelected && query.isNotBlank() && source != MusicSearchSource.LIBRARY) playlistsStarted = true
    }
    LaunchedEffect(source, query, playlistsStarted, playlistRetry) {
        if (playlistsStarted) playlists = load { search.playlists(source, query, null) }
    }
    PageRequest(songPaging, { search.moreSongs(query, it) }) { page, next ->
        val previous = (results as? LoadState.Ready)?.value ?: return@PageRequest
        results = LoadState.Ready(previous.copy(tracks = orderedArtistTracks(source, previous.tracks, page.items), next = next))
    }
    PageRequest(playlistPaging, { search.playlists(source, query, it) }) { page, next ->
        val previous = (playlists as? LoadState.Ready)?.value ?: return@PageRequest
        playlists = LoadState.Ready(OnlinePage((previous.items + page.items).distinctBy { it.id }, next))
    }

    Box(Modifier.fillMaxSize().padding(bottom = bottomPadding), contentAlignment = Alignment.TopCenter) {
        if (artistProfile != null) {
            key(artistProfile.key) {
                OnlineArtistProfileScreen(search, artistProfile, profileTopPadding, playError, isFollowed,
                    onCloseArtist, onToggleFollow, play)
            }
        } else if (playlistProfile != null) {
            key(playlistProfile.source, playlistProfile.id) {
                OnlinePlaylistProfile(search, playlistProfile, profileTopPadding, playError, onClosePlaylist, play)
            }
        } else Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight()) {
            PrimaryTabRow(selectedTabIndex = if (playlistsSelected) 1 else 0) {
                Tab(selected = !playlistsSelected, onClick = { playlistsSelected = false },
                    text = { Text(stringResource(R.string.library_tab_songs)) })
                Tab(selected = playlistsSelected, onClick = { playlistsSelected = true },
                    text = { Text(stringResource(R.string.library_tab_playlists)) })
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                if (playlistsSelected) when (val state = playlists) {
                    LoadState.Loading -> if (query.isBlank()) {
                        Text(stringResource(R.string.pxl_online_prompt), Modifier.align(Alignment.Center).padding(24.dp))
                    } else CircularProgressIndicator(Modifier.align(Alignment.Center))
                    LoadState.Error -> LoadFailure(R.string.pxl_online_error, { playlistRetry++ }, Modifier.align(Alignment.Center))
                    is LoadState.Ready -> if (state.value.items.isEmpty() && state.value.next == null) {
                        Text(stringResource(R.string.pxl_online_empty), Modifier.align(Alignment.Center).padding(24.dp))
                    } else {
                        LazyColumn(
                            state = playlistListState,
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(state.value.items, key = { it.id }) { playlist ->
                                PlaylistSearchRow(playlist) { onOpenPlaylist(playlist) }
                            }
                            state.value.next?.let { cursor ->
                                item { PageFooter(playlistPaging, cursor) }
                            }
                        }
                    }
                } else when (val state = results) {
                    LoadState.Loading -> if (query.isBlank()) {
                        Text(
                            stringResource(if (source == MusicSearchSource.YOUTUBE_MUSIC) R.string.pxl_youtube_prompt else R.string.pxl_online_prompt),
                            Modifier.align(Alignment.Center).padding(24.dp),
                        )
                    } else CircularProgressIndicator(Modifier.align(Alignment.Center))
                    LoadState.Error -> LoadFailure(R.string.pxl_online_error, { retry++ }, Modifier.align(Alignment.Center))
                    is LoadState.Ready -> if (state.value.artists.isEmpty() && state.value.tracks.isEmpty() && state.value.next == null) {
                        Text(stringResource(R.string.pxl_online_empty), Modifier.align(Alignment.Center).padding(24.dp))
                    } else {
                        TrackPlayback(state.value.tracks, play) { pending, failed, requestPlay ->
                            LazyColumn(
                                state = songListState,
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (state.value.artists.isNotEmpty()) {
                                    item { SectionLabel(R.string.library_tab_artists) }
                                    items(state.value.artists, key = { "artist:${it.browseId}" }) { artist ->
                                        ArtistRow(artist, onClick = { onOpenArtist(OnlineArtistRef(source, artist)) })
                                    }
                                    if (state.value.tracks.isNotEmpty()) item { SectionLabel(R.string.library_tab_songs) }
                                }
                                items(state.value.tracks, key = { it.url }) { track ->
                                    TrackRow(track, track == pending, track == failed, playError) { requestPlay(track, false) }
                                }
                                state.value.next?.let { cursor ->
                                    item { PageFooter(songPaging, cursor) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal suspend fun <T> load(block: suspend () -> T): LoadState<T> = try {
    LoadState.Ready(withContext(Dispatchers.Default) { block() })
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    LoadState.Error
}

@Composable
internal fun TrackPlayback(
    queue: List<OnlineTrack>,
    onPlay: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
    content: @Composable (OnlineTrack?, OnlineTrack?, (OnlineTrack, Boolean) -> Unit) -> Unit,
) {
    var request by remember { mutableStateOf<Triple<List<OnlineTrack>, OnlineTrack, Boolean>?>(null) }
    var failed by remember { mutableStateOf<OnlineTrack?>(null) }
    val play by androidx.compose.runtime.rememberUpdatedState(onPlay)
    LaunchedEffect(request) {
        val (requestedQueue, track, ordered) = request ?: return@LaunchedEffect
        try {
            play(requestedQueue, track, ordered)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = track
        }
        request = null
    }
    content(request?.second, failed) { track, ordered ->
        if (request?.second != track) {
            failed = null
            request = Triple(queue, track, ordered)
        }
    }
}

@Composable
internal fun OnlineArtistRoute(
    ref: OnlineArtistRef,
    topPadding: Dp,
    bottomPadding: Dp,
    onPlay: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { FollowedOnlineArtists(context) }
    val search = remember { OnlineMusicSearch() }
    var isFollowed by remember(store, ref.key) { mutableStateOf(store.list().any { it.key == ref.key }) }
    val playError = if (ref.source == MusicSearchSource.SOUNDCLOUD) R.string.pxl_soundcloud_playback_failed
        else R.string.pxl_youtube_playback_failed
    Box(Modifier.fillMaxSize().padding(bottom = bottomPadding), contentAlignment = Alignment.TopCenter) {
        key(ref.key) {
            OnlineArtistProfileScreen(search, ref, topPadding, playError, isFollowed, onBack, { updated ->
                isFollowed = store.setFollowed(updated, !isFollowed).any { it.key == updated.key }
            }, onPlay)
        }
    }
}

@Composable
private fun OnlineArtistProfileScreen(
    search: OnlineMusicSearch,
    ref: OnlineArtistRef,
    topPadding: Dp,
    playError: Int,
    isFollowed: Boolean,
    onBack: () -> Unit,
    onToggleFollow: (OnlineArtistRef) -> Unit,
    onPlay: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
) {
    var profileRetry by remember { mutableStateOf(0) }
    var profile by remember { mutableStateOf<LoadState<OnlineArtistProfile>>(LoadState.Loading) }
    var catalogue by remember { mutableStateOf(emptyList<OnlineTrack>()) }
    var next by remember { mutableStateOf<ArtistTrackCursor?>(null) }
    var pageLoading by remember { mutableStateOf(false) }
    var pageFailed by remember { mutableStateOf(false) }
    var pageRetry by remember { mutableStateOf(0) }
    val loadedCursors = remember { mutableSetOf<ArtistTrackCursor>() }

    LaunchedEffect(ref, profileRetry) {
        profile = LoadState.Loading
        val result = load { search.artistProfile(ref.source, ref.artist) }
        if (result is LoadState.Ready) {
            catalogue = result.value.catalogue.tracks
            next = result.value.catalogue.next
            pageLoading = next != null
        }
        profile = result
    }
    val ready = (profile as? LoadState.Ready)?.value
    LaunchedEffect(ready, pageRetry) {
        val loadedProfile = ready ?: return@LaunchedEffect
        pageFailed = false
        pageLoading = next != null
        while (true) {
            val cursor = next ?: break
            when (val page = load { search.artistTracks(loadedProfile.artist, cursor) }) {
                is LoadState.Ready -> {
                    catalogue = orderedArtistTracks(ref.source, catalogue, page.value.tracks)
                    loadedCursors.add(cursor)
                    val following = page.value.next
                    next = following
                    if (following != null && following in loadedCursors) {
                        pageFailed = true
                        break
                    }
                }
                else -> {
                    pageFailed = true
                    break
                }
            }
        }
        pageLoading = false
    }
    val artist = ready?.artist ?: ref.artist
    val popular = ready?.popular.orEmpty()
    val queue = remember(ref.source, popular, catalogue) { orderedArtistTracks(ref.source, popular, catalogue) }
    ArtistProfileContent(artist, popular, catalogue, queue, profile == LoadState.Loading, profile == LoadState.Error,
        pageLoading, pageFailed, ready?.popularUnavailable == true, isFollowed, topPadding, playError, onBack,
        { if (profile == LoadState.Error) profileRetry++ else pageRetry++ },
        { onToggleFollow(ref.copy(artist = artist)) }, onPlay)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ArtistProfileContent(
    artist: OnlineArtist,
    popular: List<OnlineTrack>,
    catalogue: List<OnlineTrack>,
    queue: List<OnlineTrack>,
    loading: Boolean,
    failed: Boolean,
    pageLoading: Boolean,
    pageFailed: Boolean,
    popularUnavailable: Boolean,
    isFollowed: Boolean,
    topPadding: Dp,
    playError: Int,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onToggleFollow: () -> Unit,
    onPlay: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
) {
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(top = topPadding)) {
        IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.pxl_back))
        }
        TrackPlayback(queue, onPlay) { pending, failedTrack, requestPlay ->
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (artist.artwork != null) {
                            AsyncImage(
                                model = artist.artwork,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(2f)
                                    .clip(RoundedCornerShape(24.dp)),
                            )
                        }
                        Text(
                            artist.name,
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineLarge,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = queue.isNotEmpty() && !pageLoading && pending == null, onClick = {
                                queue.firstOrNull()?.let { requestPlay(it, true) }
                            }) { Text(stringResource(R.string.pxl_artist_play_all)) }
                            OutlinedButton(onClick = onToggleFollow) {
                                Text(stringResource(if (isFollowed) R.string.pxl_artist_unfollow else R.string.pxl_artist_follow))
                            }
                        }
                        if (pageFailed) {
                            Text(stringResource(R.string.pxl_artist_catalogue_partial),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = onRetry) { Text(stringResource(R.string.pxl_retry)) }
                        }
                    }
                }
                when {
                    loading -> item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                    failed -> item { LoadFailure(R.string.pxl_artist_error, onRetry, Modifier.fillMaxWidth()) }
                    else -> {
                        if (popular.isNotEmpty()) {
                            item { SectionLabel(R.string.pxl_artist_popular) }
                            items(popular, key = { "popular:${it.url}" }) { track ->
                                TrackRow(track, track == pending, track == failedTrack, playError) { requestPlay(track, false) }
                            }
                        } else if (popularUnavailable) {
                            item { Text(stringResource(R.string.pxl_artist_popular_unavailable)) }
                        }
                        item { SectionLabel(R.string.pxl_artist_catalogue) }
                        if (pageLoading) item { Text(stringResource(R.string.pxl_artist_catalogue_loading)) }
                        items(catalogue, key = { "catalogue:${it.url}" }) { track ->
                            TrackRow(track, track == pending, track == failedTrack, playError) { requestPlay(track, false) }
                        }
                        if (pageLoading) item {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        if (catalogue.isEmpty() && !pageLoading && !pageFailed) item {
                            Text(stringResource(if (popular.isEmpty()) R.string.pxl_artist_empty else R.string.pxl_artist_catalogue_no_more))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FollowedArtistsContent(
    profiles: List<OnlineArtistRef>,
    topPadding: Dp,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onOpenArtist: (OnlineArtistRef) -> Unit,
) {
    Box(Modifier.fillMaxSize().padding(top = topPadding, bottom = bottomPadding), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
            IconButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.pxl_back))
            }
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(stringResource(R.string.pxl_artist_follows), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge)
                }
                if (profiles.isEmpty()) item { Text(stringResource(R.string.pxl_artist_follows_empty)) }
                items(profiles, key = { it.key }) { ref ->
                    ArtistRow(ref.artist, onClick = { onOpenArtist(ref) }, source = ref.source)
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(label: Int) {
    Text(
        stringResource(label), Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun LoadFailure(label: Int, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(label))
        TextButton(onClick = onRetry) { Text(stringResource(R.string.pxl_retry)) }
    }
}

@Composable
private fun ArtistRow(artist: OnlineArtist, onClick: () -> Unit, source: MusicSearchSource? = null) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(artist.artwork, CircleShape)
            Column {
                Text(artist.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (source != null) Text(stringResource(source.labelRes), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun TrackRow(track: OnlineTrack, loading: Boolean, failed: Boolean, playError: Int, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(track.artwork, RoundedCornerShape(10.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (track.artist.isNotBlank()) Text(
                    track.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (failed) {
                    Text(stringResource(playError), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onClick) { Text(stringResource(R.string.pxl_retry)) }
                }
            }
            if (loading) CircularProgressIndicator(Modifier.size(24.dp))
            else Icon(painterResource(R.drawable.rounded_play_arrow_24), contentDescription = null)
        }
    }
}

@Composable
internal fun Artwork(url: String?, shape: androidx.compose.ui.graphics.Shape) {
    val placeholder = painterResource(R.drawable.rounded_play_arrow_24)
    AsyncImage(
        model = url, contentDescription = null, fallback = placeholder, error = placeholder,
        contentScale = ContentScale.Crop, modifier = Modifier.size(52.dp).clip(shape),
    )
}
