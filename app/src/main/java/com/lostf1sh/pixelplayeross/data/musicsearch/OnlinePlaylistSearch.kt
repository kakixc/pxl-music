package com.lostf1sh.pixelplayeross.data.musicsearch

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal data class OnlinePlaylist(
    val source: MusicSearchSource,
    val id: String,
    val title: String,
    val author: String?,
    val artwork: String?,
)

internal data class OnlinePage<T>(val items: List<T> = emptyList(), val next: OnlineCursor? = null)

internal sealed interface OnlineCursor {
    data class YouTube(val token: String) : OnlineCursor
    data class SoundCloud(val url: String) : OnlineCursor
}

internal fun parseYouTubeSongPage(json: JSONObject, continued: Boolean): OnlinePage<OnlineTrack> {
    val shelves = youtubeSearchShelves(json, continued)
    val tracks = if (continued) shelves.flatMap { parseYouTubeTracks(it.pageItems()) }
        .distinctBy { it.youtubeVideoId } else parseYouTubeMusic(json)
    return OnlinePage(tracks, shelves.firstNotNullOfOrNull { it.youtubeCursor() })
}

internal fun parseYouTubePlaylistPage(json: JSONObject, continued: Boolean): OnlinePage<OnlinePlaylist> {
    val shelves = youtubeSearchShelves(json, continued)
    val rows = if (continued) shelves.map { it.pageItems() } else listOf(json.opt("contents"))
    val playlists = rows.flatMap { node ->
        renderers(node, "musicResponsiveListItemRenderer", "musicCardShelfRenderer").mapNotNull { (_, row) ->
            val title = row.column(0) ?: row.optJSONObject("title")
            val endpoint = row.obj("navigationEndpoint", "browseEndpoint")
                ?: row.obj("onTap", "browseEndpoint")
                ?: title?.optJSONArray("runs")?.optJSONObject(0)?.obj("navigationEndpoint", "browseEndpoint")
                ?: return@mapNotNull null
            val type = endpoint.obj("browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig")
                ?.text("pageType")
            if (type != null && type != "MUSIC_PAGE_TYPE_PLAYLIST") return@mapNotNull null
            val id = endpoint.text("browseId")?.let(::youtubePlaylistBrowseId) ?: return@mapNotNull null
            val name = title.displayText().trim().ifBlank { return@mapNotNull null }
            val subtitle = (row.column(1) ?: row.optJSONObject("subtitle")).displayText()
            OnlinePlaylist(MusicSearchSource.YOUTUBE_MUSIC, id, name, subtitle.trim().ifBlank { null },
                row.artwork(square = true))
        }.toList()
    }.distinctBy { it.id }
    return OnlinePage(playlists, shelves.firstNotNullOfOrNull { it.youtubeCursor() })
}

internal fun youtubePlaylistBrowseId(id: String): String? = when {
    Regex("VL[A-Za-z0-9_-]{2,100}").matches(id) -> id
    Regex("RDCLAK[A-Za-z0-9_-]{1,94}").matches(id) -> "VL$id"
    else -> null
}

internal fun parseYouTubePlaylistTracks(json: JSONObject, continued: Boolean): OnlinePage<OnlineTrack> {
    val shelves = if (continued) youtubeContinuationShelves(json, "musicPlaylistShelfContinuation")
        else renderers(json.opt("contents"), "musicPlaylistShelfRenderer").map { it.second }.toList()
    if (shelves.isEmpty()) throw IOException("YouTube Music did not return playlist tracks")
    return OnlinePage(shelves.flatMap { parseYouTubeTracks(it.pageItems()) }.distinctBy { it.youtubeVideoId },
        shelves.firstNotNullOfOrNull { it.youtubeCursor() })
}

private fun youtubeSearchShelves(json: JSONObject, continued: Boolean): List<JSONObject> = if (continued) {
    youtubeContinuationShelves(json, "musicShelfContinuation").ifEmpty {
        throw IOException("YouTube Music did not return a search continuation")
    }
} else {
    renderers(json.opt("contents"), "musicShelfRenderer").map { it.second }.toList()
}

private fun youtubeContinuationShelves(json: JSONObject, type: String): List<JSONObject> =
    json.obj("continuationContents", type)?.let(::listOf) ?: sequenceOf(
        json.opt("onResponseReceivedActions"), json.opt("onResponseReceivedEndpoints"),
        json.opt("onResponseReceivedCommands"),
    ).flatMap { renderers(it, "appendContinuationItemsAction", "reloadContinuationItemsCommand") }
        .map { it.second }.toList()

private fun JSONObject.pageItems(): Any? = opt("contents") ?: opt("items") ?: opt("continuationItems")

private fun JSONObject.youtubeCursor(): OnlineCursor.YouTube? {
    val token = optJSONArray("continuations").objects().firstNotNullOfOrNull {
        it.obj("nextContinuationData")?.text("continuation")
    } ?: renderers(pageItems(), "continuationItemRenderer").firstNotNullOfOrNull { (_, item) ->
        val endpoint = item.obj("continuationEndpoint") ?: item.obj("button", "buttonRenderer", "command")
        endpoint?.obj("continuationCommand")?.text("token")
            ?: endpoint?.obj("commandExecutorCommand")?.optJSONArray("commands").objects()
                .firstNotNullOfOrNull { it.obj("continuationCommand")?.text("token") }
    }
    return token?.let(OnlineCursor::YouTube)
}

internal fun soundCloudSearchUrl(value: String, path: String): HttpUrl? = value.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
        it.host == "api-v2.soundcloud.com" && it.encodedPath == path && it.fragment == null
}?.newBuilder()?.removeAllQueryParameters("client_id")?.build()

internal fun <T> parseSoundCloudSearchPage(
    json: JSONObject, path: String, parse: (JSONObject) -> List<T>,
): OnlinePage<T> {
    if (json.optJSONArray("collection") == null) throw IOException("Invalid SoundCloud search page")
    val next = json.text("next_href")?.let { value ->
        val url = soundCloudSearchUrl(value, path) ?: throw IOException("Invalid SoundCloud search continuation")
        OnlineCursor.SoundCloud(url.toString())
    }
    return OnlinePage(parse(json), next)
}

internal fun parseSoundCloudPlaylists(json: JSONObject): List<OnlinePlaylist> =
    json.optJSONArray("collection").objects().mapNotNull { playlist ->
        if (playlist.text("kind") != "playlist" || playlist.text("sharing") == "private") return@mapNotNull null
        val id = SoundCloudPlayback.numericId(playlist.optString("id")) ?: return@mapNotNull null
        val title = playlist.text("title")?.trim()?.ifBlank { null } ?: return@mapNotNull null
        val user = playlist.optJSONObject("user")
        OnlinePlaylist(MusicSearchSource.SOUNDCLOUD, id.toString(), title, user?.text("username"),
            soundCloudArtwork(playlist.text("artwork_url")) ?: soundCloudArtwork(user?.text("avatar_url")))
    }.distinctBy { it.id }.toList()

internal suspend fun soundCloudPlaylistTracks(
    tracks: JSONArray, hydrate: suspend (List<Long>) -> List<OnlineTrack>,
): List<OnlineTrack> {
    val rows = tracks.objects().mapNotNull { row ->
        val id = SoundCloudPlayback.numericId(row.optString("id")) ?: return@mapNotNull null
        id to row
    }.toList()
    val embedded = JSONArray()
    rows.filter { (_, row) -> row.has("title") }.forEach { (_, row) -> embedded.put(row) }
    val byId = parseSoundCloudTracks(JSONObject().put("collection", embedded)).associateBy { it.soundCloudTrackId }.toMutableMap()
    rows.filterNot { (_, row) -> row.has("title") }.map { it.first }.distinct().chunked(15).forEach { ids ->
        hydrate(ids).forEach { track ->
            track.soundCloudTrackId?.takeIf { it in ids }?.let { byId.putIfAbsent(it, track) }
        }
    }
    return rows.mapNotNull { (id, _) -> byId[id] }.distinctBy { it.soundCloudTrackId }
}
