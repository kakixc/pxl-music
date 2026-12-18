package com.lostf1sh.pixelplayeross.presentation.screens

import com.lostf1sh.pixelplayeross.presentation.components.scrollMotionBlur

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import coil.size.Size
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.data.database.SourceType
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.presentation.components.MiniPlayerHeight
import com.lostf1sh.pixelplayeross.presentation.components.SmartImage
import com.lostf1sh.pixelplayeross.presentation.viewmodel.PlayerViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun LikedMusicScreen(playerViewModel: PlayerViewModel, bottomPadding: Dp, onBack: () -> Unit) {
    val favoriteIds by playerViewModel.favoriteSongIds.collectAsStateWithLifecycle()
    val favoriteSongsFlow: Flow<List<Song>?> = remember(playerViewModel, favoriteIds) {
        if (favoriteIds.isEmpty()) flowOf(emptyList()) else playerViewModel.observeSongs(favoriteIds.toList())
    }
    val observedSongs by favoriteSongsFlow.collectAsStateWithLifecycle(initialValue = null)
    val songs = remember(observedSongs, favoriteIds) { observedSongs.orEmpty().filter { it.id in favoriteIds } }
    val streamingSongs = remember(songs) {
        songs.filter { song ->
            when (SourceType.fromContentUri(song.contentUriString)) {
                SourceType.YOUTUBE_MUSIC, SourceType.SOUNDCLOUD -> true
                else -> false
            }
        }
    }
    val player by playerViewModel.stablePlayerState.collectAsStateWithLifecycle()
    val queueName = stringResource(R.string.queue_name_liked_songs)
    val mixName = stringResource(R.string.pxl_liked_streaming_mix)
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(queueName) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.pxl_back))
                }
            },
        )
    }) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(top = insets.calculateTopPadding()).scrollMotionBlur(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 8.dp,
                bottom = maxOf(bottomPadding, insets.calculateBottomPadding()) +
                    if (player.currentSong != null) MiniPlayerHeight + 16.dp else 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (favoriteIds.isNotEmpty() && observedSongs == null) {
                item { LoadingIndicator(Modifier.padding(24.dp)) }
            } else if (songs.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(vertical = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                if (favoriteIds.isEmpty()) R.string.lib_empty_liked_all_title
                                else R.string.pxl_liked_unavailable,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (favoriteIds.isEmpty()) {
                            Text(
                                stringResource(R.string.lib_empty_liked_all_subtitle),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                item {
                    Column(
                        modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { playerViewModel.playSongs(songs, songs.first(), queueName) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(painterResource(R.drawable.rounded_play_arrow_24), null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.action_play_all))
                            }
                            FilledTonalButton(
                                onClick = {
                                    val shuffled = streamingSongs.shuffled()
                                    shuffled.firstOrNull()?.let { playerViewModel.playSongs(shuffled, it, mixName) }
                                },
                                enabled = streamingSongs.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(painterResource(R.drawable.rounded_shuffle_24), null)
                                Spacer(Modifier.width(8.dp))
                                Text(mixName)
                            }
                        }
                        Text(
                            stringResource(
                                if (streamingSongs.isEmpty()) R.string.pxl_liked_streaming_mix_empty
                                else R.string.pxl_liked_streaming_mix_description,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(songs, key = { it.id }) { song ->
                val playSong = { playerViewModel.showAndPlaySong(song, songs, queueName) }
                Surface(
                    onClick = playSong,
                    modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    ListItem(
                        headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(song.displayArtist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = {
                            SmartImage(
                                model = song.albumArtUriString?.takeIf { it.isNotBlank() },
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                shape = RoundedCornerShape(8.dp),
                                targetSize = Size(192, 192),
                            )
                        },
                        trailingContent = {
                            FilledTonalIconButton(onClick = playSong, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    painterResource(R.drawable.rounded_play_arrow_24),
                                    stringResource(R.string.pxl_liked_play_track, song.title),
                                )
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    )
                }
            }
        }
    }
}
