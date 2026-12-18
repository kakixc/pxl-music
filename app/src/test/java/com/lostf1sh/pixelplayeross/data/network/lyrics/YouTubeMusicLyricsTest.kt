package com.lostf1sh.pixelplayeross.data.network.lyrics

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class YouTubeMusicLyricsTest {
    @Test
    fun `finds the lyrics tab without relying on title or position`() {
        val answer = JSONObject("""{
            "contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{
                "watchNextTabbedResultsRenderer":{"tabs":[
                    {"tabRenderer":{"title":"Related","endpoint":{"browseEndpoint":{"browseId":"MPTRabc"}}}},
                    {"tabRenderer":{"title":"Paroles","endpoint":{"browseEndpoint":{"browseId":"MPLYt_AB-c"}}}}
                ]}
            }}}
        }""")
        assertEquals("MPLYt_AB-c", findYouTubeMusicLyricsBrowseId(answer))
        assertNull(findYouTubeMusicLyricsBrowseId(JSONObject()))
    }

    @Test
    fun `normalizes numeric and string milliseconds and sorts timed lines`() {
        val lyrics = parseYouTubeMusicLyrics(timedAnswer("""
            {"lyricLine":"Second line","cueRange":{"startTimeMilliseconds":"2300"}},
            {"lyricLine":"First line","cueRange":{"startTimeMilliseconds":500}}
        """))
        assertEquals(listOf(500 to "First line", 2300 to "Second line"), lyrics?.synced?.map { it.time to it.line })
        assertEquals(true, lyrics?.areFromRemote)
    }

    @Test
    fun `keeps all text as plain when a timestamp cannot be read`() {
        val lyrics = parseYouTubeMusicLyrics(timedAnswer("""
            {"lyricLine":"First line","cueRange":{"startTimeMilliseconds":"500"}},
            {"lyricLine":"Second line","cueRange":{"startTimeMilliseconds":"-20"}}
        """))
        assertEquals(listOf("First line", "Second line"), lyrics?.plain)
        assertNull(lyrics?.synced)
    }

    @Test
    fun `reads the web description runs without including provider attribution`() {
        val answer = JSONObject("""{
            "contents":{"sectionListRenderer":{"contents":[
                {"musicDescriptionShelfRenderer":{
                    "description":{"runs":[{"text":"First "},{"text":"line\n\nSecond line"}]},
                    "footer":{"runs":[{"text":"Source: provider"}]}
                }}
            ]}}
        }""")
        assertEquals(listOf("First line", "", "Second line"), parseYouTubeMusicLyrics(answer)?.plain)
        assertNull(parseYouTubeMusicLyrics(timedAnswer("")))
    }

    private fun timedAnswer(lines: String) = JSONObject("""{
        "contents":{"elementRenderer":{"newElement":{"type":{"componentType":{"model":{
            "timedLyricsModel":{"lyricsData":{"timedLyricsData":[$lines]}}
        }}}}}}
    }""")
}
