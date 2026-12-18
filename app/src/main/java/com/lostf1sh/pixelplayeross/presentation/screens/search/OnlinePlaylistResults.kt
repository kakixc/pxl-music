package com.lostf1sh.pixelplayeross.presentation.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineCursor
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineMusicSearch
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlinePage
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlinePlaylist
import com.lostf1sh.pixelplayeross.data.musicsearch.OnlineTrack
import com.lostf1sh.pixelplayeross.data.musicsearch.orderedArtistTracks
import com.lostf1sh.pixelplayeross.data.musicsearch.roomSongId

internal class OnlinePaging {
    var pending by mutableStateOf<OnlineCursor?>(null)
    var failed by mutableStateOf(false)
    val seen = mutableSetOf<OnlineCursor>()
}

@Composable
internal fun <T> PageRequest(
    paging: OnlinePaging,
    request: suspend (OnlineCursor) -> OnlinePage<T>,
    onSuccess: (OnlinePage<T>, OnlineCursor?) -> Unit,
) {
    LaunchedEffect(paging, paging.pending) {
        val cursor = paging.pending ?: return@LaunchedEffect
        when (val result = load { request(cursor) }) {
            is LoadState.Ready -> {
                paging.seen += cursor
                onSuccess(result.value, result.value.next?.takeUnless { it in paging.seen })
                paging.failed = false
            }
            else -> paging.failed = true
        }
        paging.pending = null
    }
}

@Composable
internal fun PageFooter(paging: OnlinePaging, cursor: OnlineCursor) {
    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        when {
            paging.pending != null -> CircularProgressIndicator()
            paging.failed -> LoadFailure(R.string.pxl_online_more_error, { paging.pending = cursor })
            else -> TextButton(onClick = { paging.pending = cursor }) {
                Text(stringResource(R.string.pxl_online_load_more))
            }
        }
    }
}

@Composable
internal fun PlaylistSearchRow(playlist: OnlinePlaylist, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(playlist.artwork, RoundedCornerShape(10.dp))
            Column(Modifier.weight(1f)) {
                Text(playlist.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                playlist.author?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun OnlinePlaylistProfile(
    search: OnlineMusicSearch,
    playlist: OnlinePlaylist,
    topPadding: Dp,
    playError: Int,
    onBack: () -> Unit,
    onPlay: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
    trackControls: OnlineTrackControls,
) {
    var queue by remember { mutableStateOf(emptyList<OnlineTrack>()) }
    var next by remember { mutableStateOf<OnlineCursor?>(null) }
    var finished by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableStateOf(0) }
    var repeatedCursor by remember { mutableStateOf(false) }
    val loaded = remember { mutableSetOf<OnlineCursor>() }
    LaunchedEffect(playlist, retry) {
        loading = true
        while (!finished && !repeatedCursor) {
            val cursor = next
            when (val page = load { search.playlistTracks(playlist, cursor) }) {
                is LoadState.Ready -> {
                    queue = orderedArtistTracks(playlist.source, queue, page.value.items)
                    if (cursor != null) loaded += cursor
                    next = page.value.next
                    finished = next == null
                    repeatedCursor = next in loaded
                }
                else -> break
            }
        }
        loading = false
    }
    PlaylistProfileContent(playlist, queue, loading, finished, topPadding, playError, onBack,
        onRetry = if (repeatedCursor) null else { { retry++ } }, onPlay = onPlay, trackControls = trackControls)
}

@Composable
private fun PlaylistProfileContent(
    playlist: OnlinePlaylist,
    queue: List<OnlineTrack>,
    loading: Boolean,
    finished: Boolean,
    topPadding: Dp,
    playError: Int,
    onBack: () -> Unit,
    onRetry: (() -> Unit)?,
    onPlay: suspend (List<OnlineTrack>, OnlineTrack, Boolean) -> Unit,
    trackControls: OnlineTrackControls,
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
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (playlist.artwork != null) Artwork(playlist.artwork, RoundedCornerShape(10.dp))
                        Text(playlist.title, modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineLarge)
                        playlist.author?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Button(enabled = finished && queue.isNotEmpty() && pending == null,
                            onClick = { requestPlay(queue.first(), true) }) {
                            Text(stringResource(R.string.pxl_artist_play_all))
                        }
                    }
                }
                items(queue, key = { it.roomSongId(playlist.source)?.toString() ?: it.url }) { track ->
                    TrackRow(playlist.source, track, track == pending, track == failedTrack, playError, trackControls) {
                        requestPlay(track, true)
                    }
                }
                item {
                    when {
                        loading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        !finished && onRetry != null -> LoadFailure(R.string.pxl_online_playlist_error, onRetry)
                        !finished -> Text(stringResource(R.string.pxl_online_playlist_error))
                        queue.isEmpty() -> Text(stringResource(R.string.pxl_online_playlist_empty))
                    }
                }
            }
        }
    }
}
