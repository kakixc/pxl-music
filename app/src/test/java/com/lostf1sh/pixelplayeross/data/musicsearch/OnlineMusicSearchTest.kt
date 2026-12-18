package com.lostf1sh.pixelplayeross.data.musicsearch

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OnlineMusicSearchTest {
    @Test
    fun `YouTube Music joins text runs, deduplicates results and ignores invalid IDs`() {
        fun result(id: String) = """
            {"musicResponsiveListItemRenderer": {
                "playlistItemData":{"videoId":"$id"},
                "flexColumns":[
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"One "},{"text":"More Time"}]}}},
                    {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Daft Punk"}]}}}
                ]
            }}
        """.trimIndent()
        val valid = result("FGBhQbmPwH8")
        val tracks = parseYouTubeMusic(JSONObject("""{"contents":[$valid,${result("invalid")},$valid]}"""))

        assertEquals(listOf(OnlineTrack(
            "One More Time", "Daft Punk", "https://i.ytimg.com/vi/FGBhQbmPwH8/hqdefault.jpg",
            "https://music.youtube.com/watch?v=FGBhQbmPwH8",
            youtubeVideoId = "FGBhQbmPwH8",
        )), tracks)
    }

    @Test
    fun `artist search resolves artist browse IDs but ignores non-artist results`() {
        val channel = "UC1234567890123456789012"
        fun match(id: String, type: String) = """{"musicResponsiveListItemRenderer":{
          "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":
            {"browseEndpointContextMusicConfig":{"pageType":"$type"}}}},
          "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Daft Punk"}]}}}]
        }}"""
        val genuine = match("MPLA$channel", "MUSIC_PAGE_TYPE_ARTIST")
        val other = match("UC0123456789012345678901", "MUSIC_PAGE_TYPE_PLAYLIST")
        val same = match(channel, "MUSIC_PAGE_TYPE_ARTIST")
        assertEquals(listOf(OnlineArtist(channel, "Daft Punk", null)),
            parseYouTubeArtists(JSONObject("""{"contents":[$genuine,$other,$same]}""")))
    }

    @Test
    fun `artist profile selects ordered songs and delivers square Google artwork to playback`() {
        val json = JSONObject("""{
          "header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"Daft Punk"}]}}},
          "contents":[{"musicShelfRenderer":{"title":{"runs":[{"text":"Songs"}]},
          "bottomEndpoint":{"browseEndpoint":{"browseId":"VLPL123","params":"provider-params"}},
          "contents":[{"musicResponsiveListItemRenderer":{
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"One More Time",
               "navigationEndpoint":{"watchEndpoint":{"videoId":"FGBhQbmPwH8"}}}]}}}],
            "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"5:20"}]}}}],
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[
              {"url":"https://lh3.googleusercontent.com/cover=w60-h60-l90-rj","width":60,"height":60},
              {"url":"https://i.ytimg.com/vi/FGBhQbmPwH8/hqdefault.jpg","width":480,"height":360}
            ]}}}
          }}]}}]
        }""")
        val artist = OnlineArtist("UC1234567890123456789012", "Daft Punk", null)
        val profile = parseYouTubeArtistProfile(json, artist)
        val track = profile.popular.single()
        assertEquals(ArtistTrackCursor.YouTubeBrowse("VLPL123", "provider-params"), profile.catalogue.next)
        assertEquals("FGBhQbmPwH8", track.youtubeVideoId)
        assertEquals("Daft Punk", track.artist)
        assertEquals(320_000L, track.durationMs)
        assertEquals("https://lh3.googleusercontent.com/cover=w640-h640-l90-rj", track.artwork)
    }

    @Test
    fun `artist queues use provider identity with popular first and ignore other providers`() {
        val top = OnlineTrack("Top", "Artist", null, "first-url", youtubeVideoId = "FGBhQbmPwH8")
        val duplicate = top.copy(title = "Other metadata", url = "other-url")
        val second = top.copy(title = "Second", youtubeVideoId = "AxBmqKl5s40")
        val soundCloud = top.copy(youtubeVideoId = null, soundCloudTrackId = 42)
        assertEquals(listOf(top, second), orderedArtistTracks(MusicSearchSource.YOUTUBE_MUSIC,
            listOf(top), listOf(duplicate, second, soundCloud)))
    }

    @Test
    fun `YouTube catalogue keeps continuations and has no search result limit`() {
        val tracks = (1..30).joinToString(",") { n ->
            """{"musicResponsiveListItemRenderer":{
                  "playlistItemData":{"videoId":"${n.toString().padStart(11, '0')}"},
                  "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"Track $n"}}}]
               }}"""
        }
        val json = JSONObject("""{"continuationContents":{"musicPlaylistShelfContinuation":{
            "contents":[$tracks],"continuations":[{"nextContinuationData":{"continuation":"next-page"}}]
        }}}""")
        val page = parseYouTubeArtistTracks(json, "Artist")
        assertEquals(30, page.tracks.size)
        assertEquals("Track 30", page.tracks.last().title)
        assertEquals(ArtistTrackCursor.YouTubeContinuation("next-page"), page.next)
    }

    @Test
    fun `YouTube ignores unrelated shelves when popular data is absent`() {
        val json = JSONObject("""{"contents":[{"musicShelfRenderer":{"title":{"simpleText":"Similar tracks"},
            "contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"FGBhQbmPwH8"},
                "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"Other"}}}]}}]}}]}""")
        assertEquals(emptyList<OnlineTrack>(), parseYouTubeArtistProfile(json,
            OnlineArtist("UC1234567890123456789012", "Artist", null)).popular)
    }

    @Test
    fun `online tracks keep an exact artist reference only for an unambiguous credit`() {
        fun artist(credit: String, id: String) = """{"text":"$credit","navigationEndpoint":{
            "browseEndpoint":{"browseId":"$id"}}}"""
        fun result(artists: String) = parseYouTubeMusic(JSONObject("""{
            "contents":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"FGBhQbmPwH8"},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"Track"}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[$artists]}}}]}}]
            }""")).single()
        val id = "UC1234567890123456789012"
        val linked = artist("Same name", id)
        assertEquals(OnlineArtistRef(MusicSearchSource.YOUTUBE_MUSIC, OnlineArtist(id, "Same name", null)),
            result(linked).artistRef)
        assertEquals(null, result("$linked,${artist("Same name", "UC0123456789012345678901")}").artistRef)
    }

    @Test
    fun `SoundCloud uses artist and avatar fallbacks and ignores foreign or non-track links`() {
        val json = JSONObject("""
            {"collection":[
              {"kind":"track","id":42,"title":"Track","permalink_url":"https://soundcloud.com/artist/track",
               "artwork_url":null,"user":{"username":"Artist","avatar_url":"https://i1.sndcdn.com/avatar.jpg"}},
              {"kind":"playlist","title":"Playlist","permalink_url":"https://soundcloud.com/artist/sets/songs"},
              {"kind":"track","id":43,"title":"Wrong host","permalink_url":"https://soundcloud.com.example/track"}
            ]}
        """.trimIndent())

        assertEquals(listOf(OnlineTrack(
            "Track", "Artist", "https://i1.sndcdn.com/avatar.jpg", "https://soundcloud.com/artist/track",
            soundCloudTrackId = 42L,
        )), parseSoundCloud(json))
    }
}
