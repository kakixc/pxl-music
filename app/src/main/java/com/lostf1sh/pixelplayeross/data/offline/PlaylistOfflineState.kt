package com.lostf1sh.pixelplayeross.data.offline

import com.lostf1sh.pixelplayeross.data.model.Song
import java.util.Locale

data class PlaylistOfflineState(
    val total: Int,
    val downloaded: Int,
    val local: Int,
    val active: Int,
    val failed: Int,
    val unavailable: Int,
    val remaining: Int
) {
    val ready: Int get() = downloaded + local
    val readyFraction: Float get() = if (total == 0) 0f else ready.toFloat() / total
    val canQueue: Boolean get() = remaining > 0 || failed > 0
}

internal fun summarizePlaylistOffline(
    songs: List<Song>,
    downloads: List<OfflineDownload>,
    availableLocalUris: Set<String> = emptySet()
): PlaylistOfflineState {
    val statusByUri = downloads.associate { it.sourceUri to it.status }
    var downloaded = 0
    var local = 0
    var active = 0
    var failed = 0
    var unavailable = 0
    var remaining = 0
    for (song in songs) {
        val uri = song.contentUriString
        when {
            uri in availableLocalUris -> local++
            !CloudOfflineRepository.isCloudSong(song) -> unavailable++
            else -> when (statusByUri[uri]) {
                OfflineDownloadStatus.COMPLETE -> downloaded++
                OfflineDownloadStatus.QUEUED, OfflineDownloadStatus.DOWNLOADING -> active++
                OfflineDownloadStatus.FAILED -> failed++
                null -> remaining++
            }
        }
    }
    return PlaylistOfflineState(songs.size, downloaded, local, active, failed, unavailable, remaining)
}

internal fun isLocalPlaybackUri(uri: String): Boolean =
    uri.substringBefore(':', "").lowercase(Locale.ROOT) in setOf("content", "file")

internal fun selectOfflinePlaylistSongs(songs: List<Song>, availableUris: Set<String>): List<Song> =
    songs.filter { it.contentUriString in availableUris }
