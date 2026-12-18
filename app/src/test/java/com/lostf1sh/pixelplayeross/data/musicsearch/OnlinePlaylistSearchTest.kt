package com.lostf1sh.pixelplayeross.data.musicsearch

import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class OnlinePlaylistSearchTest {
    @Test
    fun `YouTube playlist search forwards the provider cursor with the same filter`() {
        runBlocking {
            val bodies = mutableListOf<JSONObject>()
            val urls = mutableListOf<HttpUrl>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val buffer = Buffer()
                request.body!!.writeTo(buffer)
                bodies += JSONObject(buffer.readUtf8())
                urls += request.url
                val body = if (urls.size == 1) {
                    """{"contents":[{"musicShelfRenderer":{"contents":[],"continuations":[
                      {"nextContinuationData":{"continuation":"opaque+value="}}]}}]}"""
                } else {
                    """{"continuationContents":{"musicShelfContinuation":{"contents":[]}}}"""
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }.build()
            try {
                val search = OnlineMusicSearch(client)
                val first = search.playlists(MusicSearchSource.YOUTUBE_MUSIC, "test", null)
                assertEquals(OnlineCursor.YouTube("opaque+value="), first.next)
                assertNull(search.playlists(MusicSearchSource.YOUTUBE_MUSIC, "test", first.next).next)
                assertEquals(listOf("/youtubei/v1/search", "/youtubei/v1/search"), urls.map { it.encodedPath })
                assertEquals("opaque+value=", urls[1].queryParameter("continuation"))
                assertEquals("opaque+value=", urls[1].queryParameter("ctoken"))
                assertEquals(listOf("test", "test"), bodies.map { it.getString("query") })
                assertEquals(bodies[0].getString("params"), bodies[1].getString("params"))
                assertEquals("opaque+value=", bodies[1].getString("continuation"))
            } finally {
                client.dispatcher.executorService.shutdown()
            }
        }
    }

    @Test
    fun `YouTube songs keep all returned tracks and use continuation tokens`() {
        val rows = (1..30).joinToString(",") { song(it.toString().padStart(11, '0')) }
        val first = parseYouTubeSongPage(JSONObject("""{"contents":[{"musicShelfRenderer":{
            "contents":[$rows],"continuations":[{"nextContinuationData":{"continuation":"songs+next="}}]
        }}]}"""), continued = false)
        assertEquals(30, first.items.size)
        assertEquals(OnlineCursor.YouTube("songs+next="), first.next)
        val next = parseYouTubeSongPage(JSONObject("""{"continuationContents":{"musicShelfContinuation":{
            "contents":[${song("FGBhQbmPwH8")}]
        }}}"""), continued = true)
        assertEquals("FGBhQbmPwH8", next.items.single().youtubeVideoId)
        assertNull(next.next)
    }

    @Test
    fun `YouTube filters search hits to playlist browse IDs and accepts action pagination`() {
        fun result(id: String, type: String) = """{"musicResponsiveListItemRenderer":{
          "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":
            {"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_$type"}}}},
          "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"A playlist"}}}]
        }}"""
        val page = parseYouTubePlaylistPage(JSONObject("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{
          "continuationItems":[${result("VLPL123", "PLAYLIST")},${result("MPREb123", "ALBUM")},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"more"}}}}]
        }}]}"""), continued = true)
        assertEquals(listOf("VLPL123"), page.items.map { it.id })
        assertEquals(OnlineCursor.YouTube("more"), page.next)
    }

    @Test
    fun `YouTube playlist profile only reads its playlist shelf`() {
        val first = parseYouTubePlaylistTracks(JSONObject("""{"contents":{"twoColumnBrowseResultsRenderer":{
          "secondaryContents":{"sectionListRenderer":{"contents":[
            {"musicPlaylistShelfRenderer":{"contents":[${song("FGBhQbmPwH8")},${song("AxBmqKl5s40")},
              {"continuationItemRenderer":{"continuationEndpoint":{"commandExecutorCommand":{"commands":[
                {"continuationCommand":{"request":"CONTINUATION_REQUEST_TYPE_BROWSE","token":"page2"}}]
              }}}}]}},
            {"musicShelfRenderer":{"contents":[${song("a2345678901")}]}}
          ]}}}}}"""), continued = false)
        assertEquals(listOf("FGBhQbmPwH8", "AxBmqKl5s40"), first.items.map { it.youtubeVideoId })
        assertEquals(OnlineCursor.YouTube("page2"), first.next)
    }

    @Test
    fun `SoundCloud uses next href without credential or an inferred offset`() {
        val json = JSONObject().put("collection", JSONArray((1..30).map(::scTrack))).put("next_href",
            "https://api-v2.soundcloud.com/search/tracks?q=test&cursor=opaque%2Btoken&client_id=discard")
        val page = parseSoundCloudSearchPage(json, "/search/tracks", ::parseSoundCloudTracks)
        assertEquals(30, page.items.size)
        assertEquals(OnlineCursor.SoundCloud("https://api-v2.soundcloud.com/search/tracks?q=test&cursor=opaque%2Btoken"), page.next)
        assertNull(parseSoundCloudSearchPage(json.apply { remove("next_href"); put("total_results", 999) },
            "/search/tracks", ::parseSoundCloudTracks).next)
        json.put("next_href", "https://api-v2.soundcloud.com.example.org/search/tracks?cursor=abc")
        assertThrows(IOException::class.java) { parseSoundCloudSearchPage(json, "/search/tracks", ::parseSoundCloudTracks) }
        json.put("next_href", "https://api-v2.soundcloud.com/search/playlists?cursor=abc")
        assertThrows(IOException::class.java) { parseSoundCloudSearchPage(json, "/search/tracks", ::parseSoundCloudTracks) }
    }

    @Test
    fun `SoundCloud playlist search omits private sets and follows its own continuation`() {
        val page = parseSoundCloudSearchPage(JSONObject("""{"collection":[
          {"id":9,"kind":"playlist","title":"Public set","sharing":"public","user":{"username":"DJ"}},
          {"id":10,"kind":"playlist","title":"Private set","sharing":"private"},
          {"id":11,"kind":"track","title":"Not a playlist"}
        ],"next_href":"https://api-v2.soundcloud.com/search/playlists?cursor=opaque"}"""),
            "/search/playlists", ::parseSoundCloudPlaylists)
        assertEquals(listOf(OnlinePlaylist(MusicSearchSource.SOUNDCLOUD, "9", "Public set", "DJ", null)), page.items)
        assertEquals(OnlineCursor.SoundCloud("https://api-v2.soundcloud.com/search/playlists?cursor=opaque"), page.next)
    }

    @Test
    fun `SoundCloud playlist hydration restores the original mixed track order`() {
        runBlocking {
            val rows = JSONArray().put(JSONObject().put("id", 2)).put(scTrack(1)).put(JSONObject().put("id", 3))
            val tracks = soundCloudPlaylistTracks(rows) { ids ->
                assertEquals(listOf(2L, 3L), ids)
                parseSoundCloudTracks(JSONObject().put("collection", JSONArray().put(scTrack(3)).put(scTrack(2))))
            }
            assertEquals(listOf(2L, 1L, 3L), tracks.map { it.soundCloudTrackId })
        }
    }

    private fun song(id: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
      "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"Song $id"}}}]}}"""

    private fun scTrack(id: Int) = JSONObject().put("kind", "track").put("id", id).put("title", "Track $id")
        .put("permalink_url", "https://soundcloud.com/user/track-$id")
}
