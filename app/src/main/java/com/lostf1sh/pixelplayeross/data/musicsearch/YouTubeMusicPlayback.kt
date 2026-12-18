package com.lostf1sh.pixelplayeross.data.musicsearch

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal object YouTubeMusicPlayback {
    const val SCHEME = "ytmusic"
    private const val PREFIX = "$SCHEME://track/"
    private val validVideoId = Regex("[A-Za-z0-9_-]{11}")
    const val USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
        "(KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    private const val ORIGIN = "https://www.youtube.com"
    private const val VERSION = "1.02"
    private val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false).build()
    private val visitorPattern = Regex("\"(Cg[A-Za-z0-9_%-]{10,}={0,2})\"")
    @Volatile private var visitor: Pair<String, Long>? = null
    private val cache = object : LinkedHashMap<String, Pair<String, Long>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, Long>>?) = size > 32
    }

    fun uri(videoId: String): String = "$PREFIX$videoId"

    fun videoId(uri: String): String? =
        uri.takeIf { it.startsWith(PREFIX) }?.substring(PREFIX.length)?.takeIf(validVideoId::matches)

    // The canonical URI preserves the full source identity. Room's integer schema uses a
    // reserved negative range; persistence checks the URI before accepting an existing row.
    fun roomId(videoId: String): Long {
        require(validVideoId.matches(videoId))
        val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(uri(videoId).toByteArray())
        return (java.nio.ByteBuffer.wrap(bytes).long and 0x0fff_ffff_ffff_ffffL) or -0x7000_0000_0000_0000L
    }

    @Throws(IOException::class)
    fun resolve(videoId: String, verify: Boolean = false): String {
        if (!validVideoId.matches(videoId)) throw IOException("Invalid YouTube Music track")
        val now = System.currentTimeMillis()
        if (!verify) synchronized(cache) { cache[videoId] }?.takeIf { it.second > now }?.let { return it.first }
        if (verify) synchronized(cache) { cache.remove(videoId) }
        val locale = Locale.getDefault()
        val seen = visitorId(now)
        val profile = JSONObject().put("clientName", "VISIONOS").put("clientVersion", VERSION)
            .put("hl", locale.language).put("gl", locale.country.ifBlank { "US" }).put("userAgent", USER_AGENT)
        if (seen != null) profile.put("visitorData", seen)
        val body = JSONObject().put("context", JSONObject().put("client", profile)).put("videoId", videoId)
        val request = Request.Builder().url("$ORIGIN/youtubei/v1/player?prettyPrint=false")
            .header("Origin", ORIGIN).header("User-Agent", USER_AGENT)
            .header("X-YouTube-Client-Name", "101").header("X-YouTube-Client-Version", VERSION)
            .apply { if (seen != null) header("X-Goog-Visitor-Id", seen) }
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val stream = try { selectAudio(JSONObject(fetch(request, 2L * 1024 * 1024))) }
        catch (e: org.json.JSONException) { throw IOException("Invalid YouTube Music response", e) }
        if (verify) {
            val probe = Request.Builder().url(stream).header("User-Agent", USER_AGENT)
                .header("Range", "bytes=0-2047").build()
            client.newCall(probe).execute().use { response ->
                if (!response.isSuccessful || response.header("Content-Type")?.startsWith("audio/") != true ||
                    !response.body.source().request(1)) throw IOException("YouTube Music audio unavailable (HTTP ${response.code})")
            }
        }
        synchronized(cache) { cache[videoId] = stream to (now + 5 * 60_000L) }
        return stream
    }

    private fun visitorId(now: Long): String? {
        visitor?.takeIf { it.second > now }?.let { return it.first }
        return try {
            val request = Request.Builder().url("$ORIGIN/sw.js_data").header("User-Agent", USER_AGENT).build()
            val match = visitorPattern.find(fetch(request, 2L * 1024 * 1024))?.groupValues?.get(1)
            match?.let { java.net.URLDecoder.decode(it, "UTF-8") }?.also { visitor = it to (now + 60 * 60_000L) }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    private fun fetch(request: Request, limit: Long): String = client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("YouTube Music HTTP ${response.code}")
        val source = response.body.source()
        if (source.request(limit + 1)) throw IOException("YouTube Music response too large")
        source.readUtf8()
    }

    internal fun selectAudio(answer: JSONObject): String {
        val status = answer.optJSONObject("playabilityStatus")
        if (status?.optString("status") != "OK") throw IOException("YouTube Music track unavailable")
        val formats = answer.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
            ?: throw IOException("YouTube Music did not provide audio")
        return (0 until formats.length()).mapNotNull { index ->
            val format = formats.optJSONObject(index) ?: return@mapNotNull null
            val mime = format.optString("mimeType").substringBefore(';')
            if (mime != "audio/mp4" && mime != "audio/webm") return@mapNotNull null
            val url = format.optString("url").toHttpUrlOrNull()?.takeIf {
                it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
                    it.host.endsWith(".googlevideo.com") && it.encodedPath == "/videoplayback"
            } ?: return@mapNotNull null
            Triple(url.toString(), mime == "audio/mp4", format.optInt("bitrate"))
        }.maxWithOrNull(compareBy({ it.second }, { it.third }))?.first
            ?: throw IOException("YouTube Music did not provide compatible audio")
    }
}
