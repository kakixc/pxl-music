package com.lostf1sh.pixelplayeross.data.musicsearch

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal object SoundCloudPlayback {
    const val SCHEME = "soundcloud"
    private const val PREFIX = "$SCHEME://track/"
    const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val MAX_ID = 0x0fff_ffff_ffff_ffffL
    private val api = "https://api-v2.soundcloud.com/".toHttpUrl()
    private val client = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false).build()
    private val clientIdLock = Mutex()
    private var lastClientId: String? = null
    private val scripts = Regex("""<script[^>]+src=["'](https://a-v2\.sndcdn\.com/assets/[^"'\s]+\.js)["']""")
    private val clientIdPattern = Regex("""client_id\s*[:=]\s*["']([a-zA-Z0-9]{32})["']""")
    private val cache = object : LinkedHashMap<Long, Pair<HttpUrl, Long>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<HttpUrl, Long>>?) = size > 32
    }

    fun uri(trackId: Long): String = "$PREFIX$trackId"

    fun trackId(uri: String): Long? = if (uri.startsWith(PREFIX)) {
        numericId(uri.substring(PREFIX.length))?.takeIf { uri == this.uri(it) }
    } else null

    // A disjoint negative Room ID range from YouTube Music; the provider ID is preserved losslessly.
    fun roomId(trackId: Long): Long {
        require(trackId in 1..MAX_ID)
        return Long.MIN_VALUE + trackId
    }

    internal fun numericId(value: String?): Long? = value?.toLongOrNull()?.takeIf { it in 1..MAX_ID }

    suspend fun searchSongs(query: String, cursor: OnlineCursor.SoundCloud?): OnlinePage<OnlineTrack> =
        searchPage("/search/tracks", query, cursor, ::parseSoundCloudTracks)

    suspend fun searchPlaylists(query: String, cursor: OnlineCursor.SoundCloud?): OnlinePage<OnlinePlaylist> =
        searchPage("/search/playlists", query, cursor, ::parseSoundCloudPlaylists)

    private suspend fun <T> searchPage(
        path: String, query: String, cursor: OnlineCursor.SoundCloud?, parse: (JSONObject) -> List<T>,
    ): OnlinePage<T> {
        val url = if (cursor == null) api.newBuilder().encodedPath(path).addQueryParameter("q", query)
            .addQueryParameter("limit", "50").addQueryParameter("linked_partitioning", "1").build()
        else soundCloudSearchUrl(cursor.url, path) ?: throw IOException("Invalid SoundCloud search continuation")
        return parseSoundCloudSearchPage(getObject(url), path, parse)
    }

    suspend fun playlistTracks(playlistId: String): List<OnlineTrack> {
        val id = numericId(playlistId) ?: throw IOException("Invalid SoundCloud playlist")
        val playlist = getObject(api.newBuilder().addPathSegments("playlists/$id")
            .addQueryParameter("representation", "compact").build())
        if (numericId(playlist.optString("id")) != id || playlist.string("sharing") == "private") {
            throw IOException("SoundCloud did not return this public playlist")
        }
        val tracks = playlist.optJSONArray("tracks") ?: throw IOException("Invalid SoundCloud playlist tracks")
        return soundCloudPlaylistTracks(tracks) { ids ->
            val url = api.newBuilder().addPathSegment("tracks").addQueryParameter("ids", ids.joinToString(",")).build()
            apiRequest(url) { parseSoundCloudTracks(JSONObject().put("collection", JSONArray(it))) }
        }
    }

    suspend fun searchArtists(query: String): List<OnlineArtist> = getObject(
        api.newBuilder().addPathSegments("search/users").addQueryParameter("q", query)
            .addQueryParameter("limit", "5").build(),
    ).optJSONArray("collection").objects().mapNotNull(::parseArtist)
        .distinctBy { it.browseId }.take(3).toList()

    suspend fun artistProfile(artist: OnlineArtist): OnlineArtistProfile = coroutineScope {
        val id = numericId(artist.browseId) ?: throw IOException("Invalid SoundCloud artist")
        val user = api.newBuilder().addPathSegments("users/$id").build()
        val popular = async {
            try {
                val url = user.newBuilder().addPathSegment("toptracks").addQueryParameter("limit", "10").build()
                readTrackPage(url).tracks to false
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                emptyList<OnlineTrack>() to (e !is HttpError || e.code !in setOf(404, 405, 501))
            }
        }
        val profile = parseArtist(getObject(user))?.takeIf { it.browseId == artist.browseId } ?: artist
        val tracks = user.newBuilder().addPathSegment("tracks").addQueryParameter("limit", "50")
            .addQueryParameter("linked_partitioning", "1").build()
        val (topTracks, topFailed) = popular.await()
        OnlineArtistProfile(profile.copy(artwork = profile.artwork ?: artist.artwork), topTracks,
            ArtistTrackPage(next = ArtistTrackCursor.SoundCloud(tracks.toString())), topFailed)
    }

    suspend fun artistTracks(artist: OnlineArtist, cursor: ArtistTrackCursor.SoundCloud): ArtistTrackPage {
        val id = numericId(artist.browseId) ?: throw IOException("Invalid SoundCloud artist")
        val url = safeHttps(cursor.url)?.takeIf { it.host == api.host && it.encodedPath == "/users/$id/tracks" }
            ?: throw IOException("Invalid SoundCloud artist page")
        return readTrackPage(url)
    }

    private suspend fun readTrackPage(url: HttpUrl): ArtistTrackPage = apiRequest(url) { body ->
        val page = if (body.trimStart().startsWith('[')) JSONObject().put("collection", JSONArray(body))
        else JSONObject(body)
        if (page.optJSONArray("collection") == null) throw IOException("Invalid SoundCloud track page")
        val next = page.string("next_href")?.let {
            val candidate = safeHttps(it)?.takeIf { next -> next.host == api.host && next.encodedPath == url.encodedPath }
                ?: throw IOException("Invalid SoundCloud artist continuation")
            ArtistTrackCursor.SoundCloud(candidate.newBuilder().removeAllQueryParameters("client_id").build().toString())
        }
        ArtistTrackPage(parseSoundCloudTracks(page), next)
    }

    suspend fun resolve(trackId: Long, verify: Boolean = false): String {
        if (trackId !in 1..MAX_ID) throw IOException("Invalid SoundCloud track")
        val now = System.nanoTime()
        if (!verify) synchronized(cache) { cache[trackId] }
            ?.takeIf { now - it.second < TimeUnit.MINUTES.toNanos(2) }?.let { return it.first.toString() }
        if (verify) synchronized(cache) { cache.remove(trackId) }

        val track = getObject(api.newBuilder().addPathSegments("tracks/$trackId").build())
        if (numericId(track.optString("id")) != trackId || !track.optBoolean("streamable") ||
            track.optString("policy") !in setOf("ALLOW", "MONETIZE") ||
            track.optString("access") in setOf("preview", "blocked")) {
            throw IOException("SoundCloud did not provide full playback for this track")
        }
        val authorization = track.string("track_authorization")
        var lastFailure: IOException? = null
        for (endpoint in fullHlsEndpoints(track)) {
            try {
                val requestUrl = endpoint.newBuilder().apply {
                    if (authorization != null) setQueryParameter("track_authorization", authorization)
                }.build()
                val stream = getObject(requestUrl).string("url")?.let(::streamUrl)
                    ?: throw IOException("Invalid SoundCloud audio URL")
                if (!isFullAudioPlaylist(fetch(stream, maxBytes = 1024 * 1024L), track.optLong("duration"))) {
                    throw IOException("SoundCloud did not return a complete clear audio playlist")
                }
                synchronized(cache) { cache[trackId] = stream to System.nanoTime() }
                return stream.toString()
            } catch (e: IOException) {
                if (e is HttpError && e.code == 429) throw e
                lastFailure = e
            }
        }
        throw IOException("SoundCloud did not provide a compatible full audio stream", lastFailure)
    }

    internal fun fullHlsEndpoints(track: JSONObject): List<HttpUrl> =
        track.optJSONObject("media")?.optJSONArray("transcodings").objects().mapNotNull { item ->
            if (item.optBoolean("snipped")) return@mapNotNull null
            val format = item.optJSONObject("format") ?: return@mapNotNull null
            if (format.optString("protocol") != "hls") return@mapNotNull null
            val mime = format.optString("mime_type").lowercase()
            val preset = item.optString("preset").lowercase()
            // Media3 HLS supports AAC/fragmented MP4 and MP3. Do not select encrypted or Ogg/Opus HLS.
            if (!mime.startsWith("audio/mp4") && !mime.startsWith("audio/mpeg") &&
                !mime.startsWith("audio/aac")) return@mapNotNull null
            val endpoint = safeHttps(item.string("url"))?.takeIf {
                it.host == api.host && it.encodedPath.startsWith("/media/") && !it.previewPath() &&
                    it.pathSegments.none { part -> part.contains("encrypted", ignoreCase = true) }
            } ?: return@mapNotNull null
            val quality = Regex("(\\d+)k(?:_|$)").find(preset)?.groupValues?.get(1)?.toIntOrNull()
                ?: if (mime.startsWith("audio/mpeg")) 128 else 96
            endpoint to quality
        }.sortedByDescending { it.second }.map { it.first }.distinct().toList()

    private fun HttpUrl.previewPath(): Boolean = pathSegments.any { it.equals("preview", ignoreCase = true) } ||
        Regex("/playlist/0/30(?:/|$)").containsMatchIn(encodedPath)

    internal fun streamUrl(value: String): HttpUrl? = safeHttps(value)?.takeIf {
        (it.host.endsWith(".sndcdn.com") || it.host == "playback.media-streaming.soundcloud.cloud") && !it.previewPath()
    }

    internal fun isFullAudioPlaylist(manifest: String, durationMs: Long): Boolean {
        val lines = manifest.lineSequence().map(String::trim).toList()
        if (lines.firstOrNull() != "#EXTM3U" || "#EXT-X-ENDLIST" !in lines ||
            lines.any { it.startsWith("#EXT-X-KEY:") || it.startsWith("#EXT-X-SESSION-KEY:") }) return false
        val seconds = lines.asSequence().filter { it.startsWith("#EXTINF:") }
            .mapNotNull { it.substringAfter(':').substringBefore(',').toDoubleOrNull() }.sum()
        return seconds > 0 && (durationMs <= 0 || kotlin.math.abs(seconds * 1000 - durationMs) <= 2_000)
    }

    private suspend fun getObject(url: HttpUrl): JSONObject = apiRequest(url, ::JSONObject)

    private suspend fun <T> apiRequest(url: HttpUrl, parse: (String) -> T): T {
        val id = clientId()
        fun requestUrl(clientId: String) = url.newBuilder().setQueryParameter("client_id", clientId).build()
        val body = try {
            fetch(requestUrl(id))
        } catch (e: HttpError) {
            if (e.code != 401 && e.code != 403) throw e
            fetch(requestUrl(clientId(rejected = id)))
        }
        return try { parse(body) } catch (e: JSONException) { throw IOException("Invalid SoundCloud response", e) }
    }

    private suspend fun clientId(rejected: String? = null): String = clientIdLock.withLock {
        lastClientId?.takeIf { it != rejected }?.let { return@withLock it }
        val page = fetch("https://soundcloud.com/".toHttpUrl())
        val assets = scripts.findAll(page).map { it.groupValues[1] }.distinct().toList().asReversed().take(8)
        for (asset in assets) {
            val bundle = try { fetch(asset.toHttpUrl(), maxBytes = 8L * 1024 * 1024) }
            catch (_: IOException) { continue }
            val id = clientIdPattern.find(bundle)?.groupValues?.get(1) ?: continue
            if (id == rejected) continue
            lastClientId = id
            return@withLock id
        }
        throw IOException("SoundCloud web client is unavailable")
    }

    private suspend fun fetch(url: HttpUrl, maxBytes: Long = 2L * 1024 * 1024): String =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val body = response.use {
                            if (!it.isSuccessful) throw HttpError(it.code)
                            val source = it.body.source()
                            if (source.request(maxBytes + 1)) throw IOException("SoundCloud response too large")
                            source.readUtf8()
                        }
                        continuation.resume(body)
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }

    private class HttpError(val code: Int) : IOException("SoundCloud HTTP $code")
}

private val sizedSoundCloudArt = Regex("-(?:mini|tiny|small|badge|large|t(?:\\d{1,3})x(?:\\d{1,3}))\\.(jpg|png)$")

internal fun soundCloudArtwork(value: String?): String? {
    val url = safeHttps(value) ?: return null
    if (!url.host.endsWith(".sndcdn.com") || url.query != null || url.fragment != null) return url.toString()
    val size = sizedSoundCloudArt.find(url.encodedPath) ?: return url.toString()
    val existingPixels = size.value.substringAfter("-t", "").substringBefore('x').toIntOrNull() ?: 0
    if (existingPixels >= 500) return url.toString()
    return url.newBuilder().encodedPath(url.encodedPath.substring(0, size.range.first) + "-t500x500.jpg")
        .build().toString()
}

internal fun parseSoundCloudTracks(json: JSONObject): List<OnlineTrack> = json.optJSONArray("collection")
    .objects().mapNotNull { track ->
        if (track.string("kind") != "track" || track.opt("streamable") == false ||
            track.string("policy")?.let { it !in setOf("ALLOW", "MONETIZE") } == true ||
            track.string("access") in setOf("preview", "blocked") ||
            (track.optJSONObject("media")?.has("transcodings") == true &&
                SoundCloudPlayback.fullHlsEndpoints(track).isEmpty())) return@mapNotNull null
        val id = SoundCloudPlayback.numericId(track.optString("id")) ?: return@mapNotNull null
        val url = safeHttps(track.string("permalink_url"))
            ?.takeIf { it.host == "soundcloud.com" || it.host == "www.soundcloud.com" } ?: return@mapNotNull null
        val title = track.string("title")?.trim() ?: return@mapNotNull null
        val user = track.optJSONObject("user")
        val artist = track.optJSONObject("publisher_metadata")?.string("artist") ?: user?.string("username").orEmpty()
        OnlineTrack(title, artist, soundCloudArtwork(track.string("artwork_url"))
            ?: soundCloudArtwork(user?.string("avatar_url")), url.toString(),
            durationMs = track.optLong("duration", 0L).coerceAtLeast(0), soundCloudTrackId = id,
            artistRef = user?.let(::parseArtist)?.takeIf { it.name.equals(artist.trim(), ignoreCase = true) }
                ?.let { OnlineArtistRef(MusicSearchSource.SOUNDCLOUD, it) })
    }.distinctBy { it.soundCloudTrackId }.toList()

private fun parseArtist(user: JSONObject): OnlineArtist? {
    val id = SoundCloudPlayback.numericId(user.optString("id")) ?: return null
    val name = user.string("username")?.trim() ?: return null
    return OnlineArtist(id.toString(), name, soundCloudArtwork(user.string("avatar_url")))
}

private fun JSONObject.string(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotBlank() }

private fun safeHttps(value: String?): HttpUrl? = value?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty()
}
