package com.lostf1sh.pixelplayeross.data.offline

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import com.lostf1sh.pixelplayeross.data.database.OfflineTrackDao
import com.lostf1sh.pixelplayeross.data.database.OfflineTrackEntity
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.worker.CloudTrackDownloadWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class OfflineDownloadStatus(val storageValue: String) {
    QUEUED("queued"),
    DOWNLOADING("downloading"),
    COMPLETE("complete"),
    FAILED("failed");

    companion object {
        fun fromStorage(value: String): OfflineDownloadStatus =
            entries.firstOrNull { it.storageValue == value } ?: FAILED
    }
}

data class OfflineDownload(
    val downloadId: String,
    val sourceUri: String,
    val status: OfflineDownloadStatus,
    val bytesDownloaded: Long,
    val totalBytes: Long?,
    val localPath: String?,
    val errorMessage: String?,
    val title: String = "",
    val provider: String = ""
) {
    val progress: Float?
        get() = totalBytes?.takeIf { it > 0L }
            ?.let { (bytesDownloaded.toDouble() / it.toDouble()).coerceIn(0.0, 1.0).toFloat() }
}

@Singleton
class CloudOfflineRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: OfflineTrackDao,
    private val workManager: WorkManager
) {
    private val mutationMutex = Mutex()

    fun observe(song: Song): Flow<OfflineDownload?> = observe(song.contentUriString)

    fun observe(sourceUri: String): Flow<OfflineDownload?> =
        dao.observeBySourceUri(sourceUri).map { it?.toVerifiedModel() }.flowOn(Dispatchers.IO)

    fun observeCompleted(): Flow<List<OfflineDownload>> =
        dao.observeCompleted().map { rows -> rows.map(OfflineTrackEntity::toModel) }

    fun observeAll(): Flow<List<OfflineDownload>> =
        dao.observeAll().map { rows -> rows.map(OfflineTrackEntity::toModel) }

    fun observePlaylist(songs: List<Song>): Flow<PlaylistOfflineState> = flow {
        val playlistUris = downloadCandidates(songs).mapTo(hashSetOf(), Song::contentUriString)
        val availableLocalUris = findReadableLocalUris(songs)
        emitAll(dao.observeAll().map { rows ->
            val downloads = rows.asSequence().filter { it.sourceUri in playlistUris }
                .mapNotNull(OfflineTrackEntity::toVerifiedModel).toList()
            summarizePlaylistOffline(songs, downloads, availableLocalUris)
        })
    }.flowOn(Dispatchers.IO)

    suspend fun selectOfflinePlaylist(songs: List<Song>): List<Song> = withContext(Dispatchers.IO) {
        val savedUris = downloadCandidates(songs).map(Song::contentUriString)
            .chunked(QUEUE_BATCH_SIZE)
            .flatMap { dao.getBySourceUris(it) }
            .filter { it.state == OfflineDownloadStatus.COMPLETE.storageValue && it.hasCompleteFile() }
            .mapTo(hashSetOf(), OfflineTrackEntity::sourceUri)
        selectOfflinePlaylistSongs(songs, savedUris + findReadableLocalUris(songs))
    }

    private fun findReadableLocalUris(songs: List<Song>): Set<String> = songs.asSequence()
        .map(Song::contentUriString).distinct().filter(::isLocalPlaybackUri)
        .filter { uri ->
            runCatching { context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.use { true } }
                .getOrNull() == true
        }.toSet()

    suspend fun enqueue(song: Song) {
        enqueueAll(listOf(song))
    }

    suspend fun enqueueAll(songs: Collection<Song>): Int = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            var queued = 0
            for (batch in downloadCandidates(songs).chunked(QUEUE_BATCH_SIZE)) {
                val existingByUri = dao.getBySourceUris(batch.map(Song::contentUriString))
                    .associateBy(OfflineTrackEntity::sourceUri)
                val now = System.currentTimeMillis()
                val attempts = batch.mapNotNull { song ->
                    val sourceUri = song.contentUriString
                    val provider = providerFor(sourceUri) ?: return@mapNotNull null
                    val existing = existingByUri[sourceUri]
                    val completedFileAvailable = existing?.hasCompleteFile() == true
                    if (!shouldStartNewAttempt(existing?.state, completedFileAvailable)) {
                        return@mapNotNull null
                    }
                    existing?.let {
                        it.localPath?.let(::File)?.delete()
                        deleteAttemptFiles(context, it.downloadId, it.attemptId)
                    }
                    OfflineTrackEntity(
                        downloadId = existing?.downloadId ?: downloadId(sourceUri),
                        attemptId = UUID.randomUUID().toString(),
                        songId = song.id,
                        sourceUri = sourceUri,
                        provider = provider,
                        title = song.title,
                        mimeType = song.mimeType,
                        localPath = null,
                        state = OfflineDownloadStatus.QUEUED.storageValue,
                        createdAt = existing?.createdAt ?: now,
                        updatedAt = now
                    )
                }
                if (attempts.isEmpty()) continue
                withContext(NonCancellable) {
                    dao.upsertAll(attempts)
                    try {
                        workManager.enqueue(attempts.map { attempt ->
                            downloadRequest(attempt.downloadId, attempt.attemptId, attempt.sourceUri)
                        }).await()
                    } catch (error: Exception) {
                        attempts.forEach { attempt ->
                            dao.updateState(
                                downloadId = attempt.downloadId,
                                attemptId = attempt.attemptId,
                                state = OfflineDownloadStatus.FAILED.storageValue,
                                bytesDownloaded = 0L,
                                totalBytes = null,
                                localPath = null,
                                errorMessage = null,
                                updatedAt = System.currentTimeMillis()
                            )
                        }
                        throw error
                    }
                }
                queued += attempts.size
            }
            queued
        }
    }

    /** WorkManager restores accepted requests; repair rows committed before it accepted the work. */
    suspend fun restorePending() = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val pending = dao.getPending()
            if (pending.isEmpty()) return@withLock
            val activeTags = workManager.getWorkInfosByTagFlow(CloudTrackDownloadWorker.TAG).first()
                .filterNot { it.state.isFinished }
                .map { it.tags }
            val missing = findMissingDownloadWork(pending, activeTags)
            for (batch in missing.chunked(QUEUE_BATCH_SIZE)) {
                workManager.enqueue(batch.map { downloadRequest(it.downloadId, it.attemptId, it.sourceUri) }).await()
            }
        }
    }

    suspend fun retry(sourceUri: String) = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val existing = dao.getBySourceUri(sourceUri) ?: return@withLock
            if (existing.state != OfflineDownloadStatus.FAILED.storageValue) return@withLock

            existing.localPath?.let(::File)?.delete()
            deleteAttemptFiles(context, existing.downloadId, existing.attemptId)

            val attemptId = UUID.randomUUID().toString()
            val request = downloadRequest(
                downloadId = existing.downloadId,
                attemptId = attemptId,
                sourceUri = sourceUri
            )
            withContext(NonCancellable) {
                dao.upsert(
                    existing.copy(
                        attemptId = attemptId,
                        localPath = null,
                        state = OfflineDownloadStatus.QUEUED.storageValue,
                        bytesDownloaded = 0L,
                        totalBytes = null,
                        updatedAt = System.currentTimeMillis(),
                        errorMessage = null
                    )
                )
                try {
                    workManager.enqueueUniqueWork(
                        workName(existing.downloadId), ExistingWorkPolicy.REPLACE, request
                    ).await()
                } catch (error: Exception) {
                    dao.upsert(existing)
                    throw error
                }
            }
        }
    }

    suspend fun remove(song: Song) = remove(song.contentUriString)

    suspend fun remove(sourceUri: String) = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val entity = dao.getBySourceUri(sourceUri) ?: return@withLock
            // Remove ownership first. Any in-flight worker update after this point is a no-op.
            if (dao.deleteBySourceUriForAttempt(sourceUri, entity.attemptId) == 0) {
                return@withLock
            }

            try {
                workManager.cancelAllWorkByTag(workName(entity.downloadId)).await()
            } finally {
                entity.localPath?.let(::File)?.takeIf { it.exists() }?.delete()
                deleteAttemptFiles(context, entity.downloadId, entity.attemptId)
            }
        }
    }

    /** Called on ExoPlayer's loading thread; Room I/O is dispatched by the caller. */
    suspend fun resolveLocalUri(sourceUri: String): Uri? = withContext(Dispatchers.IO) {
        val entity = dao.getBySourceUri(sourceUri) ?: return@withContext null
        if (entity.state != OfflineDownloadStatus.COMPLETE.storageValue) return@withContext null
        val file = entity.localPath?.let(::File)
        if (file != null && entity.hasCompleteFile()) {
            Uri.fromFile(file)
        } else {
            dao.deleteBySourceUriForAttempt(sourceUri, entity.attemptId)
            null
        }
    }

    companion object {
        private const val QUEUE_BATCH_SIZE = 100

        fun isCloudSong(song: Song): Boolean = providerFor(song.contentUriString) != null

        fun downloadCandidates(songs: Iterable<Song>): List<Song> = songs.asSequence()
            .filter { isCloudSong(it) }
            .distinctBy(Song::contentUriString)
            .toList()

        fun providerFor(sourceUri: String): String? = when (
            sourceUri.substringBefore(':', "").lowercase(Locale.ROOT)
        ) {
            "navidrome" -> "navidrome"
            "jellyfin" -> "jellyfin"
            else -> null
        }

        fun downloadId(sourceUri: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(sourceUri.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun workName(downloadId: String): String = "cloud_track_download_$downloadId"

        internal fun attemptWorkTag(attemptId: String) = "cloud_download_attempt_$attemptId"

        internal fun findMissingDownloadWork(
            pending: List<OfflineTrackEntity>,
            activeTags: List<Set<String>>
        ): List<OfflineTrackEntity> {
            val currentAttemptTags = activeTags.flatten().toSet()
            // Requests from before attempt-specific tagging still carry the track tag.
            val legacyTags = activeTags.filter { tags -> tags.none { it.startsWith("cloud_download_attempt_") } }
                .flatten().toSet()
            return pending.filter { row ->
                attemptWorkTag(row.attemptId) !in currentAttemptTags && workName(row.downloadId) !in legacyTags
            }
        }

        /**
         * Album, playlist, and selection actions can all target the same track. Preserve an
         * in-flight attempt instead of replacing it and discarding already-downloaded bytes.
         */
        internal fun shouldStartNewAttempt(
            existingState: String?,
            completedFileAvailable: Boolean
        ): Boolean = when (existingState) {
            OfflineDownloadStatus.QUEUED.storageValue,
            OfflineDownloadStatus.DOWNLOADING.storageValue -> false
            OfflineDownloadStatus.COMPLETE.storageValue -> !completedFileAvailable
            else -> true
        }

        internal fun attemptFileStem(downloadId: String, attemptId: String): String =
            "$downloadId.$attemptId"

        internal fun deleteAttemptFiles(context: Context, downloadId: String, attemptId: String) {
            val prefix = "${attemptFileStem(downloadId, attemptId)}."
            downloadDirectory(context).listFiles()
                ?.asSequence()
                ?.filter { it.name.startsWith(prefix) }
                ?.forEach(File::delete)
        }

        fun downloadDirectory(context: Context): File =
            File(context.filesDir, "cloud_downloads").apply { mkdirs() }
    }

    private fun downloadRequest(
        downloadId: String,
        attemptId: String,
        sourceUri: String
    ) = OneTimeWorkRequestBuilder<CloudTrackDownloadWorker>()
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresStorageNotLow(true)
                .build()
        )
        .setInputData(
            workDataOf(
                CloudTrackDownloadWorker.KEY_DOWNLOAD_ID to downloadId,
                CloudTrackDownloadWorker.KEY_ATTEMPT_ID to attemptId,
                CloudTrackDownloadWorker.KEY_SOURCE_URI to sourceUri
            )
        )
    .addTag(CloudTrackDownloadWorker.TAG)
    .addTag(workName(downloadId))
    .addTag(attemptWorkTag(attemptId))
    .build()
}

private fun OfflineTrackEntity.hasCompleteFile(): Boolean = localPath?.let(::File)
    ?.let { it.isFile && it.length() > 0L } == true

private fun OfflineTrackEntity.toVerifiedModel(): OfflineDownload? =
    if (state == OfflineDownloadStatus.COMPLETE.storageValue && !hasCompleteFile()) null else toModel()

private fun OfflineTrackEntity.toModel() = OfflineDownload(
    downloadId = downloadId,
    sourceUri = sourceUri,
    status = OfflineDownloadStatus.fromStorage(state),
    bytesDownloaded = bytesDownloaded,
    totalBytes = totalBytes,
    localPath = localPath,
    errorMessage = errorMessage,
    title = title,
    provider = provider
)
