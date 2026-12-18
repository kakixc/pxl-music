package com.lostf1sh.pixelplayeross.data.musicsearch

import android.content.Context
import org.json.JSONObject

internal data class OnlineArtistRef(val source: MusicSearchSource, val artist: OnlineArtist) {
    val key: String get() = "${source.name}:${artist.browseId}"
}

internal class FollowedOnlineArtists(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("followed_online_artists", Context.MODE_PRIVATE)

    fun list(): List<OnlineArtistRef> = preferences.all.mapNotNull { (key, value) ->
        val source = MusicSearchSource.entries.firstOrNull { key.startsWith("${it.name}:") }
            ?.takeUnless { it == MusicSearchSource.LIBRARY } ?: return@mapNotNull null
        val id = key.substringAfter(':').takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val saved = (value as? String)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@mapNotNull null
        val name = saved.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val artwork = saved.optString("artwork").takeIf { it.isNotBlank() }
        OnlineArtistRef(source, OnlineArtist(id, name, artwork))
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { ref: OnlineArtistRef -> ref.artist.name }
        .thenBy { it.key })

    fun setFollowed(ref: OnlineArtistRef, followed: Boolean): List<OnlineArtistRef> {
        require(ref.source != MusicSearchSource.LIBRARY)
        val editor = preferences.edit()
        if (followed) {
            val data = JSONObject().put("name", ref.artist.name).put("artwork", ref.artist.artwork)
            editor.putString(ref.key, data.toString())
        } else editor.remove(ref.key)
        editor.apply()
        return list()
    }
}
