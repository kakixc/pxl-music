package com.lostf1sh.pixelplayeross.presentation.components.subcomps

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.lostf1sh.pixelplayeross.R

@Composable
internal fun SongRowPlaybackButton(isCurrent: Boolean, isPlaying: Boolean, onClick: () -> Unit) {
    val pause = isCurrent && isPlaying
    val state = if (isCurrent) {
        stringResource(if (pause) R.string.pxl_track_playing else R.string.pxl_track_paused)
    } else null
    IconButton(onClick = onClick, modifier = if (state != null) {
        Modifier.semantics { stateDescription = state }
    } else Modifier) {
        Icon(
            painterResource(if (pause) R.drawable.rounded_pause_24 else R.drawable.rounded_play_arrow_24),
            contentDescription = stringResource(if (pause) R.string.cd_pause else R.string.cd_play),
        )
    }
}

@Composable
internal fun SongRowLikeButton(isLiked: Boolean, onClick: () -> Unit) {
    IconToggleButton(checked = isLiked, onCheckedChange = { onClick() }) {
        Icon(
            if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = stringResource(
                if (isLiked) R.string.cd_remove_from_favorites else R.string.cd_add_to_favorites
            ),
        )
    }
}
