package com.lostf1sh.pixelplayeross.data.musicsearch

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SoundCloudPlaybackTest {
    @Test
    fun `canonical URI and Room identity support IDs above Int and do not overlap YouTube`() {
        val id = 2_396_373_942L
        assertEquals(id, SoundCloudPlayback.trackId(SoundCloudPlayback.uri(id)))
        assertTrue(SoundCloudPlayback.roomId(id) < -0x7000_0000_0000_0000L)
        assertFalse(SoundCloudPlayback.roomId(id) == SoundCloudPlayback.roomId(id + 1))
        assertNull(SoundCloudPlayback.trackId("soundcloud://track/0"))
        assertNull(SoundCloudPlayback.trackId("soundcloud://track/0001"))
        assertNull(SoundCloudPlayback.trackId("soundcloud://track/$id?token=example"))
    }

    @Test
    fun `search tracks use stable ID duration and provider artwork and skip snippet-only tracks`() {
        val rows = parseSoundCloudTracks(JSONObject("""
            {"collection":[
              {"id":2396373942,"kind":"track","title":"First","duration":143206,"permalink_url":"https://soundcloud.com/one/first",
               "artwork_url":"https://i1.sndcdn.com/artworks-example-large.jpg","user":{"username":"Uploader"},
               "publisher_metadata":{"artist":"Artist"}},
              {"id":2396373942,"kind":"track","title":"Duplicate","permalink_url":"https://soundcloud.com/two/second"},
              {"id":2,"kind":"track","title":"Snippet","policy":"SNIP","permalink_url":"https://soundcloud.com/two/preview"},
              {"id":3,"kind":"track","title":"Blocked","access":"blocked","permalink_url":"https://soundcloud.com/two/blocked"}
            ]}
        """))
        val row = rows.single()
        assertEquals(2_396_373_942L, row.soundCloudTrackId)
        assertEquals(143206L, row.durationMs)
        assertEquals("Artist", row.artist)
        assertEquals("https://i1.sndcdn.com/artworks-example-t500x500.jpg", row.artwork)
        assertEquals("https://i1.sndcdn.com/artworks-example-original.jpg",
            soundCloudArtwork("https://i1.sndcdn.com/artworks-example-original.jpg"))
    }

    @Test
    fun `only compatible full clear authorizations are ranked by quality`() {
        val media = JSONObject("""
            {"media":{"transcodings":[
              {"url":"https://api-v2.soundcloud.com/media/a/96","preset":"aac_96k","format":{"protocol":"hls","mime_type":"audio/mp4"}},
              {"url":"https://api-v2.soundcloud.com/media/b/preview","preset":"aac_320k","snipped":true,"format":{"protocol":"hls","mime_type":"audio/mp4"}},
              {"url":"https://api-v2.soundcloud.com/media/c/secure","preset":"aac_256k","format":{"protocol":"cbc-encrypted-hls","mime_type":"audio/mp4"}},
              {"url":"https://bad.example/media/d/320","preset":"aac_320k","format":{"protocol":"hls","mime_type":"audio/mp4"}},
              {"url":"https://api-v2.soundcloud.com/media/e/160","preset":"aac_160k","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=aac"}}
            ]}}
        """)
        assertEquals(listOf("/media/e/160", "/media/a/96"),
            SoundCloudPlayback.fullHlsEndpoints(media).map { it.encodedPath })
        assertTrue(SoundCloudPlayback.streamUrl("https://playback.media-streaming.soundcloud.cloud/playlist/0/251/example.m3u8") != null)
        assertNull(SoundCloudPlayback.streamUrl("https://playback.media-streaming.soundcloud.cloud/playlist/0/30/example.m3u8"))
        assertNull(SoundCloudPlayback.streamUrl("https://playback.media-streaming.soundcloud.cloud.invalid/audio"))
    }

    @Test
    fun `manifest verification rejects a shortened or encrypted playlist`() {
        val playlist = "#EXTM3U\n#EXTINF:10.0,\nsegment.m4a\n#EXT-X-ENDLIST\n"
        assertTrue(SoundCloudPlayback.isFullAudioPlaylist(playlist, 10_000L))
        assertFalse(SoundCloudPlayback.isFullAudioPlaylist(playlist, 30_000L))
        assertFalse(SoundCloudPlayback.isFullAudioPlaylist(
            playlist.replace("#EXTINF:", "#EXT-X-KEY:METHOD=AES-128\n#EXTINF:"), 10_000L))
    }
}
