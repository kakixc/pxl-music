package com.lostf1sh.pixelplayeross.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lostf1sh.pixelplayeross.data.DailyMixManager
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.YourMixSource
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.data.repository.MusicRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject

@HiltViewModel
class YourMixViewModel @Inject constructor(holder: YourMixStateHolder) : ViewModel() {
    val songs = holder.observeSongs().stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
        initialValue = null
    )
}

class YourMixStateHolder @Inject constructor(
    private val dailyMixManager: DailyMixManager,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val musicRepository: MusicRepository
) {
    /** Null means rebuilding; an empty list means the selected sources have no songs. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSongs(): Flow<ImmutableList<Song>?> = combine(
        userPreferencesRepository.yourMixSourceFlow,
        musicRepository.getFavoriteSongIdsFlow(),
        musicRepository.getAudioFiles(),
        ::YourMixInput
    ).transformLatest<YourMixInput, ImmutableList<Song>?> { (source, likedIds, songs) ->
        emit(null)
        val candidates = selectYourMixCandidates(songs, likedIds, source)
        emit(dailyMixManager.generateYourMix(candidates, likedIds).toImmutableList())
    }.flowOn(Dispatchers.Default)

    private data class YourMixInput(val source: YourMixSource, val likedIds: Set<String>, val songs: List<Song>)
}

internal fun selectYourMixCandidates(
    songs: List<Song>,
    likedIds: Set<String>,
    source: YourMixSource
): List<Song> = songs.asSequence().filter { song ->
    val isLiked = song.id in likedIds
    val isLocal = song.contentUriString.substringBefore(':', "").let {
        it.equals("content", ignoreCase = true) || it.equals("file", ignoreCase = true)
    }
    when (source) {
        YourMixSource.LIKED_AND_LOCAL -> isLiked || isLocal
        YourMixSource.LIKED_ONLY -> isLiked
        YourMixSource.LOCAL_ONLY -> isLocal
    }
}.distinctBy(Song::id).toList()
