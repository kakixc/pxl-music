package com.lostf1sh.pixelplayeross.data.network.lyrics

import com.lostf1sh.pixelplayeross.data.model.Lyrics
import com.lostf1sh.pixelplayeross.data.model.SyncedLine
import com.lostf1sh.pixelplayeross.data.musicsearch.YouTubeMusicPlayback
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

internal object YouTubeMusicLyrics {
    private const val ORIGIN = "https://music.youtube.com"
    private val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS)
        .followRedirects(false).build()

    suspend fun fetch(videoId: String): Lyrics? = withTimeoutOrNull(7_000L) {
        val watchBody = JSONObject().put("videoId", videoId).put("playlistId", "RDAMVM$videoId")
            .put("enablePersistentPlaylistPanel", true).put("isAudioOnly", true)
        val watch = request("next", watchBody) ?: return@withTimeoutOrNull null
        val browseId = findYouTubeMusicLyricsBrowseId(watch) ?: return@withTimeoutOrNull null
        val browseBody = JSONObject().put("browseId", browseId)
        val mobile = request("browse", browseBody, mobile = true)?.let(::parseYouTubeMusicLyrics)
        mobile ?: request("browse", browseBody)?.let(::parseYouTubeMusicLyrics)
    }

    private suspend fun request(endpoint: String, body: JSONObject, mobile: Boolean = false): JSONObject? {
        val locale = Locale.getDefault()
        val profile = JSONObject()
            .put("clientName", if (mobile) "ANDROID_MUSIC" else "WEB_REMIX")
            .put("clientVersion", if (mobile) "7.21.50" else "1.20241127.01.00")
            .put("hl", locale.language).put("gl", locale.country.ifBlank { "US" })
        body.put("context", JSONObject().put("client", profile))
        val request = Request.Builder().url("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            .header("Origin", ORIGIN).header("User-Agent", YouTubeMusicPlayback.USER_AGENT)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            suspendCancellableCoroutine { continuation ->
                val call = client.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val json = response.use {
                                if (!it.isSuccessful) return@use null
                                val source = it.body.source()
                                if (source.request(2L * 1024 * 1024 + 1)) return@use null
                                JSONObject(source.readUtf8())
                            }
                            continuation.resume(json)
                        } catch (e: IOException) {
                            continuation.resumeWithException(e)
                        } catch (e: JSONException) {
                            continuation.resumeWithException(e)
                        }
                    }
                })
            }
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
    }
}

internal fun findYouTubeMusicLyricsBrowseId(response: JSONObject): String? {
    val tabs = response.objectAt(
        "contents", "singleColumnMusicWatchNextResultsRenderer", "tabbedRenderer", "watchNextTabbedResultsRenderer"
    )?.optJSONArray("tabs") ?: return null
    for (index in 0 until tabs.length()) {
        val endpoint = tabs.optJSONObject(index)?.objectAt("tabRenderer", "endpoint", "browseEndpoint") ?: continue
        val pageType = endpoint.objectAt("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig")
            ?.stringAt("pageType")
        val id = endpoint.stringAt("browseId") ?: continue
        if ((pageType == null || pageType == "MUSIC_PAGE_TYPE_TRACK_LYRICS") && lyricsBrowseId.matches(id)) return id
    }
    return null
}

private val lyricsBrowseId = Regex("MPLY[A-Za-z0-9_-]{1,200}")

internal fun parseYouTubeMusicLyrics(response: JSONObject): Lyrics? {
    val contents = response.optJSONObject("contents") ?: return null
    val timed = contents.objectAt(
        "elementRenderer", "newElement", "type", "componentType", "model", "timedLyricsModel", "lyricsData"
    )?.optJSONArray("timedLyricsData")
    if (timed != null) {
        val lines = (0 until timed.length()).mapNotNull { index ->
            val item = timed.optJSONObject(index) ?: return@mapNotNull null
            val text = item.stringAt("lyricLine")?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val time = item.optJSONObject("cueRange")?.optString("startTimeMilliseconds")?.toIntOrNull()
            text to time?.takeIf { it >= 0 }
        }
        if (lines.isNotEmpty()) {
            val synced = if (lines.all { it.second != null }) {
                lines.map { (text, time) -> SyncedLine(checkNotNull(time), text) }.sortedBy { it.time }
            } else null
            return Lyrics(plain = lines.map { it.first }, synced = synced, areFromRemote = true)
        }
    }

    val shelves = contents.optJSONObject("sectionListRenderer")?.optJSONArray("contents") ?: return null
    for (index in 0 until shelves.length()) {
        val description = shelves.optJSONObject(index)?.objectAt("musicDescriptionShelfRenderer", "description")
            ?: continue
        val runs = description.optJSONArray("runs")
        val text = if (runs == null) description.stringAt("simpleText").orEmpty() else buildString {
            for (run in 0 until runs.length()) append(runs.optJSONObject(run)?.stringAt("text").orEmpty())
        }
        if (text.isNotBlank()) return Lyrics(plain = text.trim().lines(), areFromRemote = true)
    }
    return null
}

private fun JSONObject.objectAt(vararg keys: String): JSONObject? =
    keys.fold(this as JSONObject?) { parent, key -> parent?.optJSONObject(key) }

private fun JSONObject.stringAt(key: String): String? = opt(key) as? String
