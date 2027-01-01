package com.hands.db

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Spotify —— 只当「曲库目录」用，不当音源用。
 *
 * 为什么不能真下：Spotify 的音频流是 Widevine / PlayPlay 加密的 Ogg/AAC 分片，
 * 要播先得用 Widevine CDM（L3 私有密钥，每台设备一份）解 license，再对 PlayPlay
 * 那层做一遍解密。这两件事都是绕 DRM，本 App 不做（和拒绝汽水 spade、ncm 解密同一条线）。
 * 网上那些「Spotify 下载器」九成是拿歌名去 YouTube 扒，跟 Spotify 一点关系没有。
 *
 * 所以这里的做法跟它们一样，但更干净：Spotify 只提供**曲目信息**
 * （歌名 / 歌手 / 专辑 / 时长 / ISRC / 封面），音频回我们自己那 8 个源里找同一首下。
 * 走 Client Credentials：只用你自己在 developer.spotify.com 免费建的 app 的
 * Client ID + Secret，不需要 Spotify 账号登录，也读不到你任何私人数据。
 */
object SpotifyApi {
    private const val PREFS = "music"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun clientId(ctx: Context): String = prefs(ctx).getString("spId", "").orEmpty().trim()
    fun secret(ctx: Context): String = prefs(ctx).getString("spSecret", "").orEmpty().trim()

    fun configured(ctx: Context) = clientId(ctx).isNotBlank() && secret(ctx).isNotBlank()

    fun setCreds(ctx: Context, id: String, sec: String) {
        prefs(ctx).edit().putString("spId", id.trim()).putString("spSecret", sec.trim()).apply()
        token = null; tokenExp = 0L
    }

    fun hasCreds(ctx: Context) = clientId(ctx).isNotBlank() && secret(ctx).isNotBlank()

    @Volatile private var token: String? = null
    @Volatile private var tokenExp: Long = 0L

    /** Client Credentials 换 token；Spotify 只发 1 小时，过期自己再换。 */
    private fun accessToken(ctx: Context): String {
        token?.let { if (System.currentTimeMillis() < tokenExp - 60_000) return it }
        val id = clientId(ctx); val sec = secret(ctx)
        if (id.isBlank() || sec.isBlank()) throw SourceError("Spotify：先在「Spotify…」里填 Client ID / Secret")
        val basic = Base64.encodeToString("$id:$sec".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val c = URL("https://accounts.spotify.com/api/token").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 15000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Authorization", "Basic $basic")
            // 这个端点只认 form-encoded，发 JSON 会 400
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write("grant_type=client_credentials".toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val why = if (code == 400 || code == 401) "Client ID / Secret 不对" else "HTTP $code"
                throw SourceError("Spotify 授权失败：$why")
            }
            val o = JSONObject(txt)
            val tk = o.optString("access_token")
            if (tk.isBlank()) throw SourceError("Spotify 授权失败：没拿到 token")
            token = tk
            tokenExp = System.currentTimeMillis() + o.optLong("expires_in", 3600L) * 1000
            return tk
        } finally { c.disconnect() }
    }

    private fun get(ctx: Context, path: String): JSONObject {
        val c = URL("https://api.spotify.com/v1$path").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 15000
            c.setRequestProperty("Authorization", "Bearer ${accessToken(ctx)}")
            c.setRequestProperty("Accept", "application/json")
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 401) { token = null; tokenExp = 0L }
            if (code == 429) throw SourceError("Spotify 限流了，歇一分钟再搜")
            if (code !in 200..299) throw SourceError("Spotify HTTP $code")
            return JSONObject(txt)
        } finally { c.disconnect() }
    }

    // ==================== 曲目 ====================

    private fun toTrack(o: JSONObject?): MTrack? {
        if (o == null || o.optString("id").isBlank()) return null
        if (o.optBoolean("is_local")) return null
        val ar = o.optJSONArray("artists")
        val names = (0 until (ar?.length() ?: 0)).mapNotNull { ar?.optJSONObject(it)?.optString("name") }
        val albumObj = o.optJSONObject("album")
        val imgs = albumObj?.optJSONArray("images")
        // Spotify 的 images 数组是「大到小」排序，取第一张（640×640）就够糊背景
        val pic = if ((imgs?.length() ?: 0) > 0) imgs!!.optJSONObject(0)?.optString("url").orEmpty() else ""
        val isrc = o.optJSONObject("external_ids")?.optString("isrc").orEmpty()
        return MTrack(
            src = "spotify",
            id = o.optString("id"),
            title = o.optString("name"),
            artist = names.filter { it.isNotBlank() }.joinToString("/"),
            album = albumObj?.optString("name").orEmpty(),
            durationSec = (o.optLong("duration_ms") / 1000).toInt(),
            pic = pic,
            extra = isrc
        )
    }

    fun search(ctx: Context, keyword: String, limit: Int = 10): List<MTrack> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val o = get(ctx, "/search?q=$kw&type=track&limit=${limit.coerceIn(1, 20)}")
        val items = o.optJSONObject("tracks")?.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<MTrack>()
        for (i in 0 until items.length()) toTrack(items.optJSONObject(i))?.let { out.add(it) }
        return out
    }

    fun track(ctx: Context, id: String): MTrack? {
        val o = try { get(ctx, "/tracks/$id") } catch (e: Exception) { return null }
        return toTrack(o)
    }

    /** 歌单最多抓 [max] 首；Spotify 单页 100，翻页到拿够或没有 next。 */
    fun playlistTracks(ctx: Context, id: String, max: Int = 300): List<MTrack> {
        val out = ArrayList<MTrack>()
        var offset = 0
        while (out.size < max) {
            val o = get(ctx, "/playlists/$id/tracks?limit=100&offset=$offset")
            val items = o.optJSONArray("items") ?: break
            if (items.length() == 0) break
            for (i in 0 until items.length()) {
                toTrack(items.optJSONObject(i)?.optJSONObject("track"))?.let { out.add(it) }
            }
            offset += items.length()
            if (o.optString("next").isBlank() || o.isNull("next")) break
        }
        return out.distinctBy { it.key }.take(max)
    }

    // ==================== 链接 ====================

    private val PLAYLIST = Regex("open\\.spotify\\.com/playlist/([A-Za-z0-9]{16,})")
    private val TRACK = Regex("open\\.spotify\\.com/track/([A-Za-z0-9]{16,})")
    private val ALBUM = Regex("open\\.spotify\\.com/album/([A-Za-z0-9]{16,})")

    fun playlistId(url: String): String? = PLAYLIST.find(url)?.groupValues?.get(1)
    fun trackId(url: String): String? = TRACK.find(url)?.groupValues?.get(1)
    fun albumId(url: String): String? = ALBUM.find(url)?.groupValues?.get(1)

    fun albumTracks(ctx: Context, id: String, max: Int = 100): List<MTrack> {
        val o = get(ctx, "/albums/$id/tracks?limit=${max.coerceIn(1, 50)}")
        val items = o.optJSONArray("items") ?: return emptyList()
        val albumName = get(ctx, "/albums/$id").optString("name")
        val out = ArrayList<MTrack>()
        for (i in 0 until items.length()) {
            val t = toTrack(items.optJSONObject(i)) ?: continue
            out.add(t.copy(album = t.album.ifBlank { albumName }))
        }
        return out
    }
}
