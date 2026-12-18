package com.lostf1sh.pixelplayeross.data.offline

import com.lostf1sh.pixelplayeross.data.database.OfflineTrackEntity
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.worker.CloudTrackDownloadWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistOfflineStateTest {
    private val saved = song("jellyfin://saved")
    private val failed = song("navidrome://failed")
    private val pending = song("jellyfin://pending")
    private val unsupported = song("ytmusic://temporary")
    private val local = song("content://media/audio/1")

    @Test
    fun mixedPlaylistReportsPartialReadinessAndCanRetryOnlyMissingDownloads() {
        val playlist = listOf(saved, failed, unsupported, pending, local, saved)
        val downloads = listOf(
            download(saved, OfflineDownloadStatus.COMPLETE),
            download(failed, OfflineDownloadStatus.FAILED),
            download(pending, OfflineDownloadStatus.QUEUED)
        )
        val state = summarizePlaylistOffline(playlist, downloads, setOf(local.contentUriString))
        assertEquals(PlaylistOfflineState(6, 2, 1, 1, 1, 1, 0), state)
        assertTrue(state.canQueue)
        assertEquals(0.5f, state.readyFraction, 0f)
        assertEquals(listOf(saved, failed, pending), CloudOfflineRepository.downloadCandidates(playlist))
        assertFalse(CloudOfflineRepository.shouldStartNewAttempt("complete", completedFileAvailable = true))
        assertFalse(CloudOfflineRepository.shouldStartNewAttempt("queued", completedFileAvailable = false))
        assertTrue(CloudOfflineRepository.shouldStartNewAttempt("failed", completedFileAvailable = false))
        assertTrue(CloudOfflineRepository.shouldStartNewAttempt("complete", completedFileAvailable = false))
    }

    @Test
    fun offlineSelectionPreservesPlaylistOrderAndRepeatedEntries() {
        val playlist = listOf(unsupported, saved, pending, local, failed, saved)
        assertEquals(
            listOf(saved, local, saved),
            selectOfflinePlaylistSongs(playlist, setOf(local.contentUriString, saved.contentUriString))
        )
    }

    @Test
    fun recoveryRestoresMissingAndStaleWorkWithoutDuplicatingCurrentOrLegacyWork() {
        val missing = entity("missing")
        val current = entity("current")
        val stale = entity("stale")
        val legacy = entity("legacy")
        val active = listOf(
            setOf(CloudOfflineRepository.workName(current.downloadId), CloudOfflineRepository.attemptWorkTag(current.attemptId)),
            setOf(CloudOfflineRepository.workName(stale.downloadId), CloudOfflineRepository.attemptWorkTag("old-attempt")),
            setOf(CloudOfflineRepository.workName(legacy.downloadId))
        )
        assertEquals(
            listOf(missing, stale),
            CloudOfflineRepository.findMissingDownloadWork(listOf(missing, current, stale, legacy), active)
        )
    }

    @Test
    fun providerDownloadRejectsHlsPlaylistEvenWhenServedAsAudio() {
        assertFalse(CloudTrackDownloadWorker.isDownloadableAudioType("audio/x-mpegurl; charset=utf-8"))
        assertFalse(CloudTrackDownloadWorker.isDownloadableAudioType("application/json"))
        assertTrue(CloudTrackDownloadWorker.isDownloadableAudioType("audio/flac"))
    }

    private fun song(uri: String) = Song.emptySong().copy(id = uri, contentUriString = uri)

    private fun download(song: Song, status: OfflineDownloadStatus) = OfflineDownload(
        song.id, song.contentUriString, status, 0, null, null, null
    )

    private fun entity(id: String) = OfflineTrackEntity(
        downloadId = id,
        attemptId = "attempt-$id",
        sourceUri = "jellyfin://$id",
        songId = id,
        provider = "jellyfin",
        title = id,
        mimeType = "audio/mpeg",
        localPath = null,
        state = "queued",
        createdAt = 0L,
        updatedAt = 0L
    )
}
