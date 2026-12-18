package com.lostf1sh.pixelplayeross.data.musicsearch

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class MusicSearchSource { LIBRARY, YOUTUBE_MUSIC, SOUNDCLOUD }

internal data class OnlineTrack(
    val title: String,
    val artist: String,
    val artwork: String?,
    val url: String,
    val youtubeVideoId: String? = null,
    val durationMs: Long = 0,
    val soundCloudTrackId: Long? = null,
    val artistRef: OnlineArtistRef? = null,
)

internal fun OnlineTrack.roomSongId(source: MusicSearchSource): Long? = when (source) {
    MusicSearchSource.YOUTUBE_MUSIC -> youtubeVideoId?.let(YouTubeMusicPlayback::roomId)
    MusicSearchSource.SOUNDCLOUD -> soundCloudTrackId?.let(SoundCloudPlayback::roomId)
    MusicSearchSource.LIBRARY -> null
}

internal data class OnlineArtist(val browseId: String, val name: String, val artwork: String?)

internal data class OnlineArtistProfile(
    val artist: OnlineArtist,
    val popular: List<OnlineTrack> = emptyList(),
    val catalogue: ArtistTrackPage = ArtistTrackPage(),
    val popularUnavailable: Boolean = false,
)

internal data class ArtistTrackPage(
    val tracks: List<OnlineTrack> = emptyList(),
    val next: ArtistTrackCursor? = null,
)

internal sealed interface ArtistTrackCursor {
    data class YouTubeBrowse(val browseId: String, val params: String?) : ArtistTrackCursor
    data class YouTubeContinuation(val token: String) : ArtistTrackCursor
    data class SoundCloud(val url: String) : ArtistTrackCursor
}

internal fun orderedArtistTracks(
    source: MusicSearchSource, popular: List<OnlineTrack>, catalogue: List<OnlineTrack>,
): List<OnlineTrack> = (popular.asSequence() + catalogue.asSequence()).distinctBy { track ->
    when (source) {
        MusicSearchSource.YOUTUBE_MUSIC -> track.youtubeVideoId
        MusicSearchSource.SOUNDCLOUD -> track.soundCloudTrackId
        MusicSearchSource.LIBRARY -> null
    }
}.filter { track ->
    when (source) {
        MusicSearchSource.YOUTUBE_MUSIC -> track.youtubeVideoId != null
        MusicSearchSource.SOUNDCLOUD -> track.soundCloudTrackId != null
        MusicSearchSource.LIBRARY -> false
    }
}.toList()

internal data class OnlineSearchResults(
    val tracks: List<OnlineTrack>,
    val artists: List<OnlineArtist> = emptyList(),
    val next: OnlineCursor? = null,
)

internal class OnlineMusicSearch(private val client: OkHttpClient = defaultClient) {

    suspend fun search(source: MusicSearchSource, query: String): OnlineSearchResults = when (source) {
        MusicSearchSource.LIBRARY -> error("Use local library search")
        MusicSearchSource.YOUTUBE_MUSIC -> searchProviders({ youtubeSongs(query, null) },
            { parseYouTubeArtists(youtubeSearch(query, "EgWKAQIgAWoMEA4QChADEAQQCRAF")) })
        MusicSearchSource.SOUNDCLOUD -> searchProviders({ SoundCloudPlayback.searchSongs(query, null) },
            { SoundCloudPlayback.searchArtists(query) })
    }

    suspend fun moreSongs(query: String, cursor: OnlineCursor): OnlinePage<OnlineTrack> = when (cursor) {
        is OnlineCursor.YouTube -> youtubeSongs(query, cursor)
        is OnlineCursor.SoundCloud -> SoundCloudPlayback.searchSongs(query, cursor)
    }

    private suspend fun youtubeSongs(query: String, cursor: OnlineCursor.YouTube?): OnlinePage<OnlineTrack> =
        parseYouTubeSongPage(youtubeSearch(query, "EgWKAQIIAWoKEAkQBRAKEAMQBA==", cursor), cursor != null)

    suspend fun playlists(source: MusicSearchSource, query: String, cursor: OnlineCursor?): OnlinePage<OnlinePlaylist> = when (source) {
        MusicSearchSource.LIBRARY -> error("Use local playlists")
        MusicSearchSource.YOUTUBE_MUSIC -> parseYouTubePlaylistPage(
            youtubeSearch(query, "Eg-KAQwIABAAGAAgACgBMABqChAEEAMQCRAFEAo%3D", cursor as OnlineCursor.YouTube?),
            cursor != null,
        )
        MusicSearchSource.SOUNDCLOUD -> SoundCloudPlayback.searchPlaylists(query, cursor as OnlineCursor.SoundCloud?)
    }

    suspend fun playlistTracks(playlist: OnlinePlaylist, cursor: OnlineCursor?): OnlinePage<OnlineTrack> = when (playlist.source) {
        MusicSearchSource.LIBRARY -> error("Use local playlists")
        MusicSearchSource.YOUTUBE_MUSIC -> {
            val id = youtubePlaylistBrowseId(playlist.id) ?: throw IOException("Invalid YouTube Music playlist")
            val token = (cursor as OnlineCursor.YouTube?)?.token
            val body = if (token == null) JSONObject().put("browseId", id) else JSONObject().put("continuation", token)
            parseYouTubePlaylistTracks(youtubeRequest("browse", body, continuation = token), continued = token != null)
        }
        MusicSearchSource.SOUNDCLOUD -> {
            require(cursor == null)
            OnlinePage(SoundCloudPlayback.playlistTracks(playlist.id))
        }
    }

    private suspend fun searchProviders(
        loadTracks: suspend () -> OnlinePage<OnlineTrack>,
        loadArtists: suspend () -> List<OnlineArtist>,
    ): OnlineSearchResults = supervisorScope {
        val songs = async { loadTracks() }
        val artists = async { loadArtists() }
        val trackResult = songs.awaitSearchResult()
        val artistResult = artists.awaitSearchResult()
        val tracks = trackResult.getOrDefault(OnlinePage())
        val matches = artistResult.getOrDefault(emptyList())
        if (tracks.items.isEmpty() && tracks.next == null && matches.isEmpty()) {
            trackResult.getOrThrow()
            artistResult.getOrThrow()
        }
        OnlineSearchResults(tracks.items, matches, tracks.next)
    }

    suspend fun artistProfile(source: MusicSearchSource, artist: OnlineArtist): OnlineArtistProfile = when (source) {
        MusicSearchSource.LIBRARY -> error("Use local library profiles")
        MusicSearchSource.YOUTUBE_MUSIC -> parseYouTubeArtistProfile(
            youtubeRequest("browse", JSONObject().put("browseId", artist.browseId), artistBrowse = true), artist,
        )
        MusicSearchSource.SOUNDCLOUD -> SoundCloudPlayback.artistProfile(artist)
    }

    suspend fun artistTracks(artist: OnlineArtist, cursor: ArtistTrackCursor): ArtistTrackPage = when (cursor) {
        is ArtistTrackCursor.YouTubeBrowse -> parseYouTubeArtistTracks(
            youtubeRequest("browse", JSONObject().put("browseId", cursor.browseId).apply {
                cursor.params?.let { put("params", it) }
            }, artistBrowse = true), artist.name,
        )
        is ArtistTrackCursor.YouTubeContinuation -> parseYouTubeArtistTracks(
            youtubeRequest("browse", JSONObject().put("continuation", cursor.token),
                artistBrowse = true, continuation = cursor.token), artist.name,
        )
        is ArtistTrackCursor.SoundCloud -> SoundCloudPlayback.artistTracks(artist, cursor)
    }

    private suspend fun youtubeSearch(query: String, params: String, cursor: OnlineCursor.YouTube? = null): JSONObject =
        youtubeRequest("search", JSONObject().put("query", query).put("params", params).apply {
            cursor?.let { put("continuation", it.token) }
        }, continuation = cursor?.token)

    private suspend fun youtubeRequest(
        endpoint: String, body: JSONObject, artistBrowse: Boolean = false, continuation: String? = null,
    ): JSONObject {
        val locale = Locale.getDefault()
        val context = JSONObject().put("client", JSONObject()
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", "1.20241127.01.00")
            // Stable names for the provider's built-in artist sections; app UI remains localized.
            .put("hl", if (artistBrowse) "en" else locale.language)
            .put("gl", locale.country.ifBlank { "US" }))
        body.put("context", context)
        val request = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false".toHttpUrl().newBuilder().apply {
                continuation?.let { addQueryParameter("ctoken", it); addQueryParameter("continuation", it) }
            }.build())
            .header("Origin", "https://music.youtube.com")
            .header("User-Agent", WEB_USER_AGENT)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return JSONObject(fetch(request))
    }

    private suspend fun fetch(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    val body = response.use {
                        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")

                        val source = it.body.source()
                        if (source.request(MAX_RESPONSE_BYTES + 1)) throw IOException("Response too large")
                        source.readUtf8()
                    }
                    continuation.resume(body)
                } catch (e: IOException) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024
        const val WEB_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val defaultClient = OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }
}

private suspend fun <T> kotlinx.coroutines.Deferred<T>.awaitSearchResult(): Result<T> = try {
    Result.success(await())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

private val youtubeVideoId = Regex("[A-Za-z0-9_-]{11}")
private val youtubeArtistId = Regex("(?:MPLA)?UC[A-Za-z0-9_-]{22}")
private val sizingSuffix = Regex("(?:w\\d+-h\\d+|s\\d+)(?:-[A-Za-z0-9]+)*")

internal fun parseYouTubeMusic(json: JSONObject): List<OnlineTrack> =
    parseYouTubeTracks(json.opt("contents"))

internal fun parseYouTubeArtists(json: JSONObject): List<OnlineArtist> =
    renderers(json.opt("contents"), "musicResponsiveListItemRenderer", "musicCardShelfRenderer")
        .mapNotNull { (_, item) ->
            val title = item.column(0) ?: item.optJSONObject("title")
            val endpoint = item.obj("navigationEndpoint", "browseEndpoint")
                ?: item.obj("onTap", "browseEndpoint")
                ?: title?.optJSONArray("runs")?.optJSONObject(0)?.obj("navigationEndpoint", "browseEndpoint")
                ?: return@mapNotNull null
            val id = endpoint.text("browseId")?.takeIf(youtubeArtistId::matches) ?: return@mapNotNull null
            val pageType = endpoint.obj("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig")
                ?.text("pageType")
            if (pageType != null && pageType !in setOf("MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL")) {
                return@mapNotNull null
            }
            val name = title.displayText().trim().ifEmpty { return@mapNotNull null }
            OnlineArtist(id.removePrefix("MPLA"), name, item.artwork(square = true))
        }.distinctBy { it.browseId }.take(3).toList()

internal fun parseYouTubeArtistProfile(json: JSONObject, artist: OnlineArtist): OnlineArtistProfile {
    val header = json.obj("header", "musicImmersiveHeaderRenderer")
        ?: json.obj("header", "musicVisualHeaderRenderer")
        ?: renderers(json.opt("contents"), "musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer")
            .firstOrNull()?.second
    val shelves = renderers(json.opt("contents"), "musicShelfRenderer").map { it.second }.toList()
    fun JSONObject.label() = optJSONObject("title").displayText().trim().lowercase(Locale.ROOT)
    val popular = shelves.firstOrNull { it.label() in setOf("songs", "top songs", "popular", "popular songs") }
    val catalogue = shelves.firstOrNull { it.label() in setOf("all songs", "all tracks") }
    val popularTracks = parseYouTubeTracks(popular?.opt("contents"), artist.name)
    return OnlineArtistProfile(
        artist.copy(
            name = header?.optJSONObject("title").displayText().trim().ifBlank { artist.name },
            artwork = header?.artwork(square = false) ?: artist.artwork,
        ),
        popular = popularTracks,
        catalogue = ArtistTrackPage(
            tracks = catalogue?.let { parseYouTubeTracks(it.opt("contents"), artist.name) }
                ?: if (popular?.nextYouTubeTracks() is ArtistTrackCursor.YouTubeContinuation) popularTracks else emptyList(),
            next = if (catalogue != null) catalogue.nextYouTubeTracks() else popular?.nextYouTubeTracks(),
        ),
    )
}

internal fun parseYouTubeArtistTracks(json: JSONObject, artistName: String): ArtistTrackPage {
    val next = json.optJSONObject("continuationContents")
    val shelves = listOfNotNull(next?.optJSONObject("musicShelfContinuation"),
        next?.optJSONObject("musicPlaylistShelfContinuation")) +
        renderers(json.opt("contents"), "musicShelfRenderer", "musicPlaylistShelfRenderer").map { it.second } +
        renderers(json.opt("onResponseReceivedActions"), "appendContinuationItemsAction").map { it.second } +
        renderers(json.opt("onResponseReceivedEndpoints"), "appendContinuationItemsAction").map { it.second }
    if (shelves.isEmpty()) throw IOException("YouTube Music did not return an artist track page")
    return ArtistTrackPage(shelves.flatMap { parseYouTubeTracks(it.opt("contents") ?: it.opt("continuationItems"), artistName) },
        shelves.firstNotNullOfOrNull { it.nextYouTubeTracks(includeBrowse = false) })
}

private fun JSONObject.nextYouTubeTracks(includeBrowse: Boolean = true): ArtistTrackCursor? {
    val continuation = optJSONArray("continuations").objects().firstNotNullOfOrNull {
        it.obj("nextContinuationData")?.text("continuation") ?: it.obj("reloadContinuationData")?.text("continuation")
    } ?: renderers(opt("contents") ?: opt("continuationItems"), "continuationItemRenderer").firstNotNullOfOrNull {
        it.second.obj("continuationEndpoint", "continuationCommand")?.text("token")
            ?: it.second.obj("button", "buttonRenderer", "command", "continuationCommand")?.text("token")
    }
    if (continuation != null) return ArtistTrackCursor.YouTubeContinuation(continuation)
    if (!includeBrowse) return null
    val endpoint = obj("bottomEndpoint", "browseEndpoint")
        ?: optJSONObject("title")?.optJSONArray("runs").objects().firstNotNullOfOrNull {
            it.obj("navigationEndpoint", "browseEndpoint")
        }
    return endpoint?.text("browseId")?.let { ArtistTrackCursor.YouTubeBrowse(it, endpoint.text("params")) }
}

internal fun parseYouTubeTracks(contents: Any?, fallbackArtist: String = ""): List<OnlineTrack> =
    renderers(contents, "musicResponsiveListItemRenderer").mapNotNull { (_, item) ->
        if (item.text("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT") {
            return@mapNotNull null
        }
        val title = item.column(0)
        val id = (item.obj("playlistItemData")?.text("videoId")
            ?: item.obj("overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer",
                "playNavigationEndpoint", "watchEndpoint")?.text("videoId")
            ?: title?.optJSONArray("runs")?.optJSONObject(0)?.obj("navigationEndpoint", "watchEndpoint")
                ?.text("videoId"))?.takeIf(youtubeVideoId::matches) ?: return@mapNotNull null
        val name = title.displayText().trim().ifEmpty { return@mapNotNull null }
        val details = item.column(1).displayText().split('•').map(String::trim)
        val detailsRuns = item.column(1)?.optJSONArray("runs").objects()
        val linkedArtists = detailsRuns.filter { run ->
            run.obj("navigationEndpoint", "browseEndpoint")?.text("browseId")?.matches(youtubeArtistId) == true
        }.mapNotNull { run ->
            val id = run.obj("navigationEndpoint", "browseEndpoint")?.text("browseId") ?: return@mapNotNull null
            val credit = run.text("text") ?: return@mapNotNull null
            OnlineArtist(id.removePrefix("MPLA"), credit, null)
        }.distinctBy { it.browseId }.toList()
        val artist = linkedArtists.joinToString(", ") { it.name }.ifBlank { details.firstOrNull().orEmpty().ifBlank { fallbackArtist } }
        val fixedDuration = item.optJSONArray("fixedColumns")?.optJSONObject(0)
            ?.obj("musicResponsiveListItemFixedColumnRenderer", "text").displayText()
        val duration = sequenceOf(fixedDuration, details.lastOrNull().orEmpty()).mapNotNull(::durationMillis)
            .firstOrNull() ?: 0L
        val cover = item.artwork(square = true) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        OnlineTrack(name, artist, cover, "https://music.youtube.com/watch?v=$id", id, duration,
            artistRef = linkedArtists.singleOrNull()?.let { OnlineArtistRef(MusicSearchSource.YOUTUBE_MUSIC, it) })
    }.distinctBy { it.youtubeVideoId }.toList()

private fun durationMillis(text: String): Long? {
    val parts = text.trim().split(':')
    if (parts.size !in 2..3) return null
    val numbers = parts.map { it.toLongOrNull() ?: return null }
    if (numbers.first() !in 0..999 || numbers.drop(1).any { it !in 0..59 }) return null
    return numbers.fold(0L) { seconds, part -> seconds * 60 + part } * 1000L
}

internal fun renderers(node: Any?, vararg names: String, depth: Int = 0): Sequence<Pair<String, JSONObject>> = sequence {
    if (depth >= 30) return@sequence
    when (node) {
        is JSONObject -> {
            names.forEach { name -> node.optJSONObject(name)?.let { yield(name to it) } }
            node.keys().forEach { yieldAll(renderers(node.opt(it), *names, depth = depth + 1)) }
        }
        is JSONArray -> for (index in 0 until node.length()) {
            yieldAll(renderers(node.opt(index), *names, depth = depth + 1))
        }
    }
}

internal fun JSONObject.obj(vararg path: String): JSONObject? =
    path.fold(this as JSONObject?) { objectAtPath, key -> objectAtPath?.optJSONObject(key) }

internal fun JSONArray?.objects(): Sequence<JSONObject> = if (this == null) emptySequence() else
    (0 until length()).asSequence().mapNotNull(::optJSONObject)

internal fun JSONObject?.displayText(): String = this?.text("simpleText")
    ?: this?.optJSONArray("runs").objects().joinToString("") { (it.opt("text") as? String).orEmpty() }

internal fun JSONObject.column(index: Int): JSONObject? = optJSONArray("flexColumns")?.optJSONObject(index)
    ?.obj("musicResponsiveListItemFlexColumnRenderer", "text")

private data class Thumbnail(val url: String, val width: Int, val height: Int)

internal fun JSONObject.artwork(square: Boolean): String? {
    val thumbnails = obj("thumbnail", "musicThumbnailRenderer", "thumbnail")?.optJSONArray("thumbnails")
        ?: obj("thumbnail")?.optJSONArray("thumbnails")
        ?: obj("foregroundThumbnail", "musicThumbnailRenderer", "thumbnail")?.optJSONArray("thumbnails")
    val best = thumbnails.objects().mapNotNull { image ->
        val url = httpsUrl(image.text("url"))?.toString() ?: return@mapNotNull null
        Thumbnail(url, image.optInt("width").coerceAtLeast(0), image.optInt("height").coerceAtLeast(0))
    }.maxWithOrNull(compareBy<Thumbnail> {
        square && it.width > 0 && it.width == it.height
    }.thenBy { minOf(it.width, it.height) }.thenBy { it.width.toLong() * it.height }) ?: return null
    // YouTube Music serves square album art from Google's image resizer, even when search requests a 60px tile.
    // Do not rewrite video thumbnails, arbitrary URLs, or a larger provider-supplied cover.
    val parsed = best.url.toHttpUrl()
    val suffix = best.url.substringAfterLast('=')
    return if (square && best.width == best.height && best.width in 1..639 &&
        (parsed.host == "googleusercontent.com" || parsed.host.endsWith(".googleusercontent.com")) &&
        parsed.query == null && parsed.fragment == null && suffix.matches(sizingSuffix)
    ) best.url.substringBeforeLast('=') + "=w640-h640-l90-rj" else best.url
}

internal fun parseSoundCloud(json: JSONObject): List<OnlineTrack> = parseSoundCloudTracks(json)

internal fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }

private fun httpsUrl(value: String?) = value?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.port == 443
}
