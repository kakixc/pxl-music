package com.lostf1sh.pixelplayeross.presentation.viewmodel

import com.lostf1sh.pixelplayeross.data.DailyMixManager
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.model.YourMixSource
import com.lostf1sh.pixelplayeross.data.preferences.UserPreferencesRepository
import com.lostf1sh.pixelplayeross.data.repository.MusicRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class YourMixStateHolderTest {
    private val local = song("1", "content://media/audio/1")
    private val likedLocal = song("2", "file:///music/2.mp3")
    private val youtube = song("-1", "ytmusic://track1")
    private val soundCloud = song("-2", "soundcloud://track2")
    private val unlikedOnline = song("-3", "https://example.com/song.mp3")
    private val library = listOf(local, likedLocal, youtube, soundCloud, unlikedOnline, likedLocal)
    private val likes = setOf(likedLocal.id, youtube.id, soundCloud.id)

    @Test
    fun `mode membership includes local and online likes without duplicates`() {
        fun songs(source: YourMixSource) = selectYourMixCandidates(library, likes, source).map { it.id }
        assertEquals(listOf("1", "2", "-1", "-2"), songs(YourMixSource.LIKED_AND_LOCAL))
        assertEquals(listOf("2", "-1", "-2"), songs(YourMixSource.LIKED_ONLY))
        assertEquals(listOf("1", "2"), songs(YourMixSource.LOCAL_ONLY))
    }

    @Test
    fun `preference defaults to liked and local and round trips each mode`() {
        assertEquals(YourMixSource.LIKED_AND_LOCAL, YourMixSource.fromStorageKey(null))
        assertEquals(YourMixSource.LIKED_AND_LOCAL, YourMixSource.fromStorageKey("unknown"))
        YourMixSource.entries.forEach { assertEquals(it, YourMixSource.fromStorageKey(it.storageKey)) }
    }

    @Test
    fun `changing mode and likes immediately rebuilds without invoking Daily Mix`() = runTest {
        val mode = MutableStateFlow(YourMixSource.LIKED_AND_LOCAL)
        val favoriteIds = MutableStateFlow(likes)
        val preferences = mockk<UserPreferencesRepository> {
            every { yourMixSourceFlow } returns mode
        }
        val music = mockk<MusicRepository> {
            every { getFavoriteSongIdsFlow() } returns favoriteIds
            every { getAudioFiles() } returns MutableStateFlow(library)
        }
        val ranker = mockk<DailyMixManager> {
            coEvery { generateYourMix(any(), any(), any()) } answers { firstArg<List<Song>>() }
        }
        val holder = YourMixStateHolder(ranker, preferences, music)
        val results = Channel<List<String>>(Channel.UNLIMITED)
        backgroundScope.launch {
            holder.observeSongs().filterNotNull().collect { songs -> results.send(songs.map { it.id }) }
        }

        assertEquals(listOf("1", "2", "-1", "-2"), results.receive())
        mode.value = YourMixSource.LOCAL_ONLY
        assertEquals(listOf("1", "2"), results.receive())
        mode.value = YourMixSource.LIKED_ONLY
        assertEquals(listOf("2", "-1", "-2"), results.receive())
        favoriteIds.value = emptySet()
        assertEquals(emptyList<String>(), results.receive())
        coVerify(exactly = 0) { ranker.generateDailyMix(any(), any(), any(), any()) }
    }

    private fun song(id: String, uri: String): Song = Song.emptySong().copy(id = id, contentUriString = uri)
}
