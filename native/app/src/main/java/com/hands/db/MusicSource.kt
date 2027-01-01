package com.hands.db

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 音源层：从 LenoMusic 移植的不是它的协议实现（那部分 2026-12-29 起被搬到独立仓库
 * LenoMusicSources、编译成加密模块 plugins/sources.bin，主仓已不含源码），而是它的
 * **契约**：主程序只认 MusicProvider，具体协议可换、可外挂（对应它的 mode=local/remote）。
 *
 * 本文件内置两个自实现 provider：
 *   netease  —— 搜索 / 歌词 / 免费曲直链，实测可用（VIP 曲返回 302→/404，如实报错）
 *   tencent  —— 搜索可用；直链要游客 vkey，实测 purl 为空（101404），搜索保留、直链返回 null
 *   kuwo / kugou —— 接口已变更（403 / TLS），保留同样的调用形状，改这里就能修好
 *   remote   —— 可配置聚合接口：设置里填 BaseURL，search/url/lyric 三个动作走 HTTP JSON
 */

/** 各音源统一成这一种行；下载、歌词、命名、去重都只认它。 */
data class MTrack(
    val src: String,
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSec: Int = 0,
    val fee: Int = 0,        // 0 免费 / 1 会员 / 8 试听（各家口径不同，只做提示用）
    val brHint: String = "", // "320k" / "flac" 之类，能拿到才填
    val sizeHint: Long = 0,  // 字节，拿不到填 0
    val pic: String = "",    // 专辑封面 URL，搜索结果列表直接显示
    val extra: String = ""   // 各源自己的私货（咪咕的 copyrightId、5sing 的 songtype 之类）
) {
    val key: String get() = "$src:$id"
    fun display(): String = if (artist.isBlank()) title else "$title - $artist"
    val vip: Boolean get() = fee == 1
}

/** 音源不可用（接口变更、风控、证书问题）时抛这个，UI 直接显示 note。 */
class SourceError(note: String) : Exception(note)

/**
 * 网易云封面：搜索接口只给数字 picId，不给 URL，得自己算。
 * enc = base64(md5(picId 逐字节 XOR 固定 key))，再把 '/' 换成 '_'、'+' 换成 '-'，
 * 拼成 https://p1.music.126.net/{enc}/{picId}.jpg?param=300y300（已实测 200 拿到真图）。
 */
internal fun neteasePicUrl(picId: Long): String {
    if (picId <= 0L) return ""
    val key = "3go8&$8*3*3h0k(2)2"
    val src = picId.toString().toByteArray(Charsets.UTF_8)
    val k = key.toByteArray(Charsets.UTF_8)
    val x = ByteArray(src.size) { i -> (src[i].toInt() xor k[i % k.size].toInt()).toByte() }
    val md = java.security.MessageDigest.getInstance("MD5").digest(x)
    val b64 = android.util.Base64.encodeToString(md, android.util.Base64.NO_WRAP)
    return "https://p1.music.126.net/${b64.replace('/', '_').replace('+', '-')}/$picId.jpg?param=300y300"
}

/** QQ 音乐封面：搜索给 albummid，直接拼 T002 封面图。 */
internal fun qqPicUrl(albumMid: String): String =
    if (albumMid.isBlank()) "" else "https://y.qq.com/music/photo_new/T002R300x300M000$albumMid.jpg"

interface MusicProvider {
    val id: String
    val name: String
    fun search(keyword: String, limit: Int): List<MTrack>

    /** 直链；拿不到返回 null（调用方给用户一句人话，不要假装成功）。 */
    fun directUrl(t: MTrack): String?

    /** 原始 LRC 文本；没歌词返回 null。译文按 "[原文 / 译文]" 合并，复用 Core.parseLRC 的分行规则。 */
    fun lyric(t: MTrack): String? = null

    /** 该源下载时要带的头（UA / Referer 之类），Range 分片逐片复用。 */
    fun headers(t: MTrack): Map<String, String> = emptyMap()

    /** 给 UI 的提示（"游客直链不可用" 这类），空串表示正常。 */
    fun note(): String = ""
}

// ==================== HTTP 小工具（不引第三方库，和 Core.kt 同一风格） ====================

internal const val UA_DESKTOP =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

internal fun mConn(
    url: String,
    headers: Map<String, String>,
    range: String? = null,
    timeout: Int = 15000,
    method: String = "GET",
    body: String? = null
): HttpURLConnection {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = timeout
    c.readTimeout = timeout
    c.requestMethod = method
    c.instanceFollowRedirects = false
    c.setRequestProperty("User-Agent", headers["User-Agent"] ?: UA_DESKTOP)
    for ((k, v) in headers) if (!k.equals("User-Agent", true)) c.setRequestProperty(k, v)
    if (range != null) c.setRequestProperty("Range", range)
    if (body != null) {
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
        c.outputStream.use { it.write(body.toByteArray()) }
    }
    return c
}

/** 跟随 30x 拿最终 URL（http→https 跨协议自己跟，HttpURLConnection 不会自动跳）。 */
internal fun mResolve(url: String, headers: Map<String, String> = emptyMap(),
                     timeout: Int = 15000, hop: Int = 6): String {
    var cur = url
    repeat(hop) {
        val c = mConn(cur, headers, timeout = timeout)
        val code = try { c.responseCode } catch (e: Exception) { return cur }
        if (code in 300..399) {
            val loc = c.getHeaderField("Location") ?: return cur
            c.disconnect()
            cur = if (loc.startsWith("http")) loc
                  else URL(URL(cur), loc).toString()
        } else { c.disconnect(); return cur }
    }
    return cur
}

internal fun mFetchText(url: String, headers: Map<String, String> = emptyMap(),
                        timeout: Int = 15000, range: String? = null): String {
    val c = mConn(url, headers, range = range, timeout = timeout)
    val code = c.responseCode
    if (code !in 200..299) {
        c.disconnect()
        throw SourceError("HTTP $code")
    }
    val txt = c.inputStream.bufferedReader().use { it.readText() }
    c.disconnect()
    return txt
}

internal fun mFetchBytes(url: String, headers: Map<String, String> = emptyMap(),
                         timeout: Int = 15000, range: String? = null): ByteArray {
    val c = mConn(url, headers, range = range, timeout = timeout)
    val code = c.responseCode
    if (code !in 200..299) { c.disconnect(); throw SourceError("HTTP $code") }
    val b = c.inputStream.use { it.readBytes() }
    c.disconnect()
    return b
}

/** 音频魔数判定。空串 = 不是音频（拿到的是提示音/html/试听 404 页）。 */
internal fun sniffAudio(b: ByteArray): String {
    if (b.size < 4) return ""
    val ascii = String(b, 0, 4, Charsets.ISO_8859_1)
    if (ascii.startsWith("fLaC")) return "flac"
    if (ascii.startsWith("OggS")) return "ogg"
    if (ascii.startsWith("RIFF")) return "wav"
    if (b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte()) return "mp3"
    if (b.size >= 8 && b[4] == 'f'.code.toByte() && b[5] == 't'.code.toByte()
        && b[6] == 'y'.code.toByte() && b[7] == 'p'.code.toByte()) return "m4a"
    if ((b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xE0) == 0xE0) return "mp3"
    return ""
}

/** 探一次头：返回 (容器格式, 总字节数)。格式空 = 该直链不是音频，别下。 */
internal fun probeAudio(url: String, headers: Map<String, String>): Pair<String, Long> {
    val c = try { mConn(url, headers, range = "bytes=0-15") } catch (e: Exception) { return "" to 0L }
    val code = try { c.responseCode } catch (e: Exception) { 0 }
    if (code !in 200..299) { c.disconnect(); return "" to 0L }
    val total = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
        ?: c.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L
    val head = try { c.inputStream.use { it.readBytes() } } catch (e: Exception) { ByteArray(0) }
    c.disconnect()
    return sniffAudio(head) to total
}

// ==================== 网易云 ====================

class NeteaseProvider : MusicProvider {
    override val id = "netease"
    override val name = "网易云"

    private var lastNote = ""
    override fun note(): String = lastNote

    /** 只带 UA/Referer 的裸头，CDN 取文件用，别把账号 cookie 发给歌库 CDN。 */
    private val h = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Referer" to "https://music.163.com/"
    )

    /**
     * 接口头。`appver=2.0.2` 是 h5 端的老口味（outer/url 认它），
     * 后面接用户自己的 MUSIC_U —— 有它才是 VIP，没有就是游客。
     */
    private fun api(): Map<String, String> {
        val ck = MusicSources.neCookie
        val cookie = if (ck.isBlank()) "appver=2.0.2; os=pc" else "appver=2.0.2; os=pc; $ck"
        return h + mapOf("Cookie" to cookie)
    }

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val url = "https://music.163.com/api/search/get/web?csrf_token=&s=$kw&type=1&limit=$limit&offset=0"
        val root = JSONObject(mFetchText(url, api()))
        val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        val out = ArrayList<MTrack>(songs.length())
        for (i in 0 until songs.length()) {
            val o = songs.optJSONObject(i) ?: continue
            val artists = o.optJSONArray("artists") ?: JSONArray()
            val names = (0 until artists.length()).mapNotNull { artists.optJSONObject(it)?.optString("name") }
            val album = o.optJSONObject("album")?.optString("name") ?: ""
            val picId = o.optJSONObject("album")?.optLong("picId") ?: 0L
            out.add(
                MTrack(
                    src = id,
                    id = o.optString("id"),
                    title = o.optString("name"),
                    artist = names.filter { it.isNotBlank() }.joinToString("/"),
                    album = album,
                    durationSec = (o.optLong("duration") / 1000).toInt(),
                    fee = o.optInt("fee", 0),
                    pic = neteasePicUrl(picId)
                )
            )
        }
        return out
    }

    override fun headers(t: MTrack) = h

    /**
     * 三条路按质量从高到低试，全挂才算失败：
     *  ① `enhance/player/url` br=320000 —— 实测给 exhigh 320k（10.8MB 那种），最优先；
     *  ② 同接口降到 192k / 128k —— 有些曲只发标准码率；
     *  ③ `song/media/outer/url` —— 老 h5 直链，302 到 CDN，免费曲必过，会员曲 302 到 /404。
     * 会员曲（fee=1）游客一律拿不到 url，这时把原因写进 note，让 UI 去换源或提示填账号。
     */
    override fun directUrl(t: MTrack): String? {
        val hh = api()
        // ① 有登录态就先要无损：vip 账号下这首歌若有无损档，直接给 .flac，省得后面再转码
        if (MusicSources.neCookie.isNotBlank()) {
            val d = try {
                JSONObject(
                    mFetchText(
                        "https://music.163.com/api/song/enhance/player/url/v1" +
                                "?ids=[${t.id}]&level=lossless&encodeType=flac",
                        hh, timeout = 12000
                    )
                ).optJSONArray("data")?.optJSONObject(0)
            } catch (e: Exception) { null }
            val u = d?.optString("url").orEmpty()
            if (u.startsWith("http") && d!!.optString("type").contains("flac")) {
                lastNote = "网易云 无损"
                return u
            }
        }
        for (br in intArrayOf(320000, 192000, 128000)) {
            val d = try {
                JSONObject(
                    mFetchText(
                        "https://music.163.com/api/song/enhance/player/url?ids=[${t.id}]&br=$br",
                        hh, timeout = 12000
                    )
                ).optJSONArray("data")?.optJSONObject(0)
            } catch (e: Exception) { null } ?: continue
            val u = d.optString("url")
            if (u.startsWith("http")) {
                val brk = d.optLong("br") / 1000
                if (brk > 0) lastNote = "网易云 ${brk}k"
                return u
            }
        }
        // ③ 兜底
        val fin = try { mResolve("https://music.163.com/song/media/outer/url?id=${t.id}.mp3", hh) }
        catch (e: Exception) { "" }
        if (fin.startsWith("http") && !fin.contains("/404")) {
            val https = fin.replaceFirst("^http://", "https://")
            if (probeAudio(https, h).first.isNotEmpty()) return https
            if (probeAudio(fin, h).first.isNotEmpty()) return fin
        }
        lastNote = if (MusicSources.neCookie.isBlank())
            "网易云：会员曲，游客不给直链（想下就在「账号…」里填自己的 MUSIC_U）"
        else "网易云：会员曲这次也没下发直链（cookie 过期了？）"
        return null
    }

    override fun lyric(t: MTrack): String? {
        val url = "https://music.163.com/api/song/lyric?os=pc&id=${t.id}&lv=-1&kv=-1&tv=-1"
        val root = try { JSONObject(mFetchText(url, api())) } catch (e: Exception) { return null }
        val orig = root.optJSONObject("lrc")?.optString("lyric").orEmpty()
        if (orig.isBlank()) return null
        val trans = root.optJSONObject("tlyric")?.optString("lyric").orEmpty()
        return mergeTranslation(orig, trans)
    }
}

/** 把译文按时间戳并进原文行：`[t]原文 / 译文`，交给 Core.splitTrans 拆成 en/zh。 */
internal fun mergeTranslation(orig: String, trans: String): String {
    if (trans.isBlank()) return orig
    val re = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]")
    val zhByTime = HashMap<String, String>()
    for (line in trans.split("\n")) {
        val m = re.find(line) ?: continue
        val text = line.replace(re, "").trim()
        if (text.isNotEmpty()) zhByTime["${m.groupValues[1]}:${m.groupValues[2]}"] = text
    }
    if (zhByTime.isEmpty()) return orig
    val sb = StringBuilder()
    for (line in orig.split("\n")) {
        val m = re.find(line)
        if (m != null) {
            val text = line.replace(re, "").trim()
            val zh = zhByTime["${m.groupValues[1]}:${m.groupValues[2]}"]
            if (!zh.isNullOrBlank() && text.isNotEmpty() && !text.contains(zh)) {
                sb.append(line.trimEnd()).append(" / ").append(zh).append('\n')
                continue
            }
        }
        sb.append(line).append('\n')
    }
    return sb.toString()
}

// ==================== QQ 音乐 ====================

class QQProvider : MusicProvider {
    override val id = "tencent"
    override val name = "QQ 音乐"

    private val h = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Referer" to "https://y.qq.com/portal/player.html"
    )
    private var lastNote = ""

    override fun note(): String = lastNote

    /** 带登录态的头：填了 cookie 才可能拿到会员 vkey。 */
    private fun api(): Map<String, String> {
        val ck = MusicSources.qqCookie
        return if (ck.isBlank()) h else h + mapOf("Cookie" to ck)
    }

    /** 从 cookie 里抠数字 uin（`uin=o0123456789` → `123456789`）。 */
    private fun uinFromCookie(): String {
        val ck = MusicSources.qqCookie
        val m = Regex("(?:^|;)\\s*(?:uin|p_uin)=o?0*([0-9]{3,})").find(ck)
        return m?.groupValues?.get(1).orEmpty()
    }

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val url = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp" +
                "?w=$kw&format=json&n=$limit&p=1&cr=1&new_json=1&t=0"
        val root = JSONObject(mFetchText(url, h))
        val list = root.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
            ?: return emptyList()
        val out = ArrayList<MTrack>(list.length())
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val singers = o.optJSONArray("singer") ?: JSONArray()
            val names = (0 until singers.length()).mapNotNull { singers.optJSONObject(it)?.optString("name") }
            val pay = o.optJSONObject("pay")
            val fee = when {
                pay == null -> 0
                pay.optInt("payplay", 0) == 1 -> 1
                pay.optInt("paydownload", 0) == 1 -> 1
                else -> 0
            }
            out.add(
                MTrack(
                    src = id,
                    id = o.optString("mid").ifBlank { o.optString("songmid") },
                    title = o.optString("title").ifBlank { o.optString("songname") },
                    artist = names.filter { it.isNotBlank() }.joinToString("/"),
                    album = o.optJSONObject("album")?.optString("name") ?: o.optString("albumname"),
                    durationSec = o.optInt("interval", 0),
                    fee = fee,
                    pic = qqPicUrl(o.optString("albummid").ifBlank {
                        o.optJSONObject("album")?.optString("mid").orEmpty()
                    })
                )
            )
        }
        return out
    }

    override fun headers(t: MTrack) = h

    /** 游客 vkey：实测 purl 为空（result 101404），所以这里如实返回 null。 */
    override fun directUrl(t: MTrack): String? {
        val uin = uinFromCookie()
        val req = JSONObject().apply {
            put("comm", JSONObject().apply {
                put("uin", uin.ifBlank { "0" }); put("format", "json"); put("ct", 24); put("cv", 0)
            })
            put("req_0", JSONObject().apply {
                put("module", "vkey.GetVkeyServer"); put("method", "CgiGetVkey")
                put("param", JSONObject().apply {
                    put("guid", "10000")
                    put("songmid", JSONArray().put(t.id))
                    put("songtype", JSONArray().put(0))
                    put("uin", uin.ifBlank { "0" }); put("loginflag", 1); put("platform", "20")
                })
            })
        }
        val url = "https://u.y.qq.com/cgi-bin/musicu.fcg?format=json&data=" +
                URLEncoder.encode(req.toString(), "UTF-8")
        val root = try { JSONObject(mFetchText(url, api())) } catch (e: Exception) {
            lastNote = "QQ 直链请求失败：${e.message}"
            return null
        }
        val data = root.optJSONObject("req_0")?.optJSONObject("data")
        val purl = data?.optJSONArray("midurlinfo")?.optJSONObject(0)?.optString("purl").orEmpty()
        val sip = data?.optJSONArray("sip")?.optString(0).orEmpty()
        if (purl.isBlank() || sip.isBlank()) {
            lastNote = if (uin.isBlank())
                "QQ：游客不给 vkey（搜得到、下不了；去「账号…」登 QQ 音乐）"
            else "QQ：登录了但没发 vkey（这首要绿钻/付费专辑？）"
            return null
        }
        lastNote = ""
        return sip + purl
    }

    override fun lyric(t: MTrack): String? = null // 实测 retcode -1901，需 g_tk/cookie，留给 remote 源
}

// ==================== 酷我 / 酷狗（接口已变，保留同样的形状，改这两个类即可修） ====================

// ==================== 酷我 ====================

/**
 * 酷我（kuwo）。2027-01-01 实测复活：
 *   · 带 token 的 www api（`/api/www/search/...`）依旧 403，不用它；
 *   · 老公开搜索 `search.kuwo.cn/r.s?all=&ft=music&itemset=web_2013&client=kt&rformat=json` 还能用，
 *     返回的是 python-repr 风格的单引号伪 JSON（`{'ARTISTPIC':''...}`），只能按字段抠；
 *   · 取直链走 `antiserver.kuwo.cn/anti.s?type=convert_url3&rid=MUSIC_x&format=mp3&response=url`，
 *     **匿名就发**，实测《晴天》原版 4,318,872 字节、Range 206、ID3 头；
 *   · 请求 `format=flac` 一律 `{"code":-1,"msg":"refuse request!"}`，
 *     要 2000k 无损得在服务端持账号换 F 前缀资源，客户端做不到，所以这里只做 mp3。
 *   · `br=320kmp3` 对很多歌会被静默降级成 128k（返回同一串地址），因此如实把 brHint 标成 128k，
 *     不吹 320k。
 */
class KuwoProvider : MusicProvider {
    override val id = "kuwo"
    override val name = "酷我"

    private var lastNote = ""
    override fun note() = lastNote

    private val h = mapOf("User-Agent" to UA_DESKTOP, "Referer" to "https://www.kuwo.cn/")

    private fun fld(block: String, key: String): String? =
        Regex("'$key':'([^']*)'").find(block)?.groupValues?.get(1)

    private fun un(s: String): String = s
        .replace("\\\\u0026", "&")
        .replace("\\u0026", "&")
        .replace("&nbsp;", " ")
        .replace("&&", "&")
        .trim()

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val url = "http://search.kuwo.cn/r.s?all=$kw&ft=music&itemset=web_2013&client=kt" +
                "&pn=0&rn=$limit&rformat=json&encoding=utf8"
        val txt = try {
            mFetchText(url, h, timeout = 12000)
        } catch (e: Exception) {
            lastNote = "酷我搜索失败：${e.message}"
            return emptyList()
        }
        val out = ArrayList<MTrack>()
        val blocks = txt.split("{'AARTIST'")
        for (b in blocks.drop(1)) {
            val rid = fld(b, "DC_TARGETID")?.trim().orEmpty()
            if (rid.isEmpty()) continue
            val name = un(fld(b, "SONGNAME").orEmpty())
            if (name.isEmpty()) continue
            val minfo = fld(b, "MINFO").orEmpty()
            val brHint = when {
                minfo.contains("bitrate:320") -> "320k"
                minfo.contains("format:flac") -> "128k"
                else -> ""
            }
            var pic = un(fld(b, "web_albumpic_short").orEmpty())
            if (pic.isNotBlank() && !pic.startsWith("http")) {
                pic = "https://img1.kuwo.cn/star/albumcover/$pic"
            }
            out.add(
                MTrack(
                    src = id,
                    id = rid,
                    title = name,
                    artist = un(fld(b, "ARTIST").orEmpty())
                        .replace("\\\\u0026", "&").replace("&", "/"),
                    album = un(fld(b, "ALBUM").orEmpty()),
                    durationSec = fld(b, "DURATION")?.trim()?.toIntOrNull() ?: 0,
                    fee = if ((fld(b, "PAY")?.trim()?.toIntOrNull() ?: 0) != 0) 1 else 0,
                    brHint = brHint,
                    pic = pic
                )
            )
            if (out.size >= limit) break
        }
        if (out.isEmpty()) lastNote = "酷我：请求通了但没解析出结果（返回格式可能变了）"
        return out
    }

    override fun headers(t: MTrack) = h

    override fun directUrl(t: MTrack): String? {
        for (q in arrayOf("format=mp3&br=320kmp3", "format=mp3")) {
            val u = "https://antiserver.kuwo.cn/anti.s?type=convert_url3" +
                    "&rid=MUSIC_${t.id}&$q&response=url"
            val txt = try { mFetchText(u, h, timeout = 12000) } catch (e: Exception) { continue }
            val s = if (txt.trim().startsWith("{")) {
                runCatching { JSONObject(txt).optString("url") }.getOrNull().orEmpty()
            } else txt.trim()
            if (s.startsWith("http")) return s
        }
        lastNote = "酷我：没给直链（这首可能只剩试听）"
        return null
    }

    override fun lyric(t: MTrack): String? = null
}

// ==================== 酷狗 ====================

/**
 * 酷狗（kugou）。2027-01-01 实测：
 *   · 搜索走 `songsearch.kugou.com/song_search_v2`（公开，不用签名），返回 FileHash / MixSongID；
 *   · 老 `mobilecdn.kugou.com` 那条本机 TLS 证书对不上，弃用；
 *   · 取直链走 `m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=`，
 *     免费曲直接给 url；**付费曲回 `{"error":"需要付费","privilege":10}` 且 url 为空**，
 *     只有 `hash_offset.clip_hash`（60 秒片段）。
 *   所以酷狗是「免费曲能下，会员曲不行」，如实写在 note 里，不再假装未实现。
 */
class KugouProvider : MusicProvider {
    override val id = "kugou"
    override val name = "酷狗"

    private var lastNote = ""
    override fun note() = lastNote

    private val h = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Referer" to "https://www.kugou.com/"
    )

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val url = "https://songsearch.kugou.com/song_search_v2" +
                "?keyword=$kw&page=1&pagesize=$limit&platform=WebFilter&userid=0&clientver=2000"
        val list = try {
            JSONObject(mFetchText(url, h, timeout = 12000))
                .optJSONObject("data")?.optJSONArray("lists")
        } catch (e: Exception) {
            lastNote = "酷狗搜索失败：${e.message}"
            null
        } ?: return emptyList()
        val out = ArrayList<MTrack>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val hash = o.optString("FileHash")
            if (hash.isBlank()) continue
            val pay = o.optInt("PayType", 0)
            out.add(
                MTrack(
                    src = id,
                    id = hash,
                    title = o.optString("SongName"),
                    artist = o.optString("SingerName"),
                    album = o.optString("AlbumName"),
                    durationSec = o.optInt("Duration", 0),
                    fee = if (pay != 0) 1 else 0,
                    brHint = if (o.optString("SQFileHash").isNotBlank()) "flac" else
                        if (o.optString("HQFileHash").isNotBlank()) "320k" else "128k",
                    sizeHint = o.optLong("FileSize", 0L),
                    // 酷狗给的封面是带 {size} 占位的模板，换成 400 直接能拉；https 才不会被 MIUI 拦
                    pic = o.optString("Image").replace("{size}", "400")
                        .replace("http://", "https://"),
                    extra = o.optString("AlbumID")
                )
            )
        }
        return out
    }

    override fun headers(t: MTrack) = h

    override fun directUrl(t: MTrack): String? {
        val url = "https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=${t.id}"
        val root = try { JSONObject(mFetchText(url, h, timeout = 12000)) } catch (e: Exception) {
            lastNote = "酷狗直链失败：${e.message}"
            return null
        }
        val u = root.optString("url")
        if (u.startsWith("http")) return u
        val why = root.optString("error").ifBlank { "没给 url" }
        lastNote = if (why.contains("付费")) "酷狗：这首要付费，匿名只给 60 秒片段" else "酷狗：$why"
        return null
    }

    override fun lyric(t: MTrack): String? = null
}

internal fun parseDuration(mmss: String): Int {
    val p = mmss.split(":")
    return try {
        when (p.size) {
            2 -> p[0].toInt() * 60 + p[1].toInt()
            3 -> p[0].toInt() * 3600 + p[1].toInt() * 60 + p[2].toInt()
            else -> 0
        }
    } catch (e: Exception) { 0 }
}

// ==================== 可配置聚合接口（对应 LenoMusic 的 mode=remote 口子） ====================

/**
 * 设置里填 BaseURL 就行，三个动作全走 GET：
 *   {base}?type=search&kw=晴天&limit=30
 *   {base}?type=url&id=123&source=netease
 *   {base}?type=lyric&id=123&source=netease
 * search 返回数组，或 {"songs":[...]}；单曲字段下列别名都认：
 *   id/songid/rid  title/name/songname  artist/singer/singername  album/albumname
 *   duration/interval/second  fee  br  size  cover/pic
 * 返回体不规整也能用，解析失败就当这个源没结果，不抛异常。
 */
class RemoteProvider(private val base: String, private val label: String = "自定义") : MusicProvider {
    override val id = "remote"
    override val name = label
    private var lastNote = ""

    override fun note() = lastNote

    private fun call(query: String): String? = try {
        val sep = if (base.contains("?")) "&" else "?"
        mFetchText(base + sep + query, mapOf("User-Agent" to UA_DESKTOP), timeout = 20000)
    } catch (e: Exception) { lastNote = "自定义接口失败：${e.message}"; null }

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val txt = call("type=search&kw=${URLEncoder.encode(keyword, "UTF-8")}&limit=$limit") ?: return emptyList()
        val arr = try {
            val t = txt.trim()
            when {
                t.startsWith("[") -> JSONArray(t)
                t.startsWith("{") -> JSONObject(t).optJSONArray("songs")
                    ?: JSONObject(t).optJSONArray("data") ?: JSONArray()
                else -> JSONArray()
            }
        } catch (e: Exception) { JSONArray() }
        val out = ArrayList<MTrack>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            fun pick(vararg keys: String): String {
                for (k in keys) { val v = o.optString(k); if (v.isNotBlank() && v != "null") return v }
                return ""
            }
            val idv = pick("id", "songid", "rid", "mid", "hash")
            if (idv.isBlank()) continue
            out.add(
                MTrack(
                    src = id,
                    id = idv,
                    title = pick("title", "name", "songname"),
                    artist = pick("artist", "singer", "singername", "artists"),
                    album = pick("album", "albumname", "album_name"),
                    durationSec = pick("duration", "interval", "second").let {
                        it.toDoubleOrNull()?.toInt() ?: 0
                    }.let { if (it > 10000) it / 1000 else it },
                    fee = pick("fee").toIntOrNull() ?: 0,
                    brHint = pick("br", "bitrate"),
                    sizeHint = pick("size", "filesize").toLongOrNull() ?: 0L,
                    pic = pick("pic", "cover", "coverUrl", "picUrl", "albumPic", "image")
                )
            )
        }
        return out
    }

    override fun directUrl(t: MTrack): String? {
        val txt = call("type=url&id=${URLEncoder.encode(t.id, "UTF-8")}&source=$id") ?: return null
        val s = txt.trim()
        if (s.startsWith("http")) return s
        val o = try { JSONObject(s) } catch (e: Exception) { return null }
        val u = o.optString("url").ifBlank { o.optString("data") }
        return u.takeIf { it.startsWith("http") }
    }

    override fun lyric(t: MTrack): String? {
        val txt = call("type=lyric&id=${URLEncoder.encode(t.id, "UTF-8")}&source=$id") ?: return null
        return txt.takeIf { it.trimStart().startsWith("[") }
    }
}

// ==================== 咪咕 ====================

/**
 * 咪咕音乐。2027-01-01 本机实测：
 *   search_all.do —— 明文 JSON，不要 cookie；
 *   listen-url/h5/v2.4 —— 响应被 AB CD 01 包了一层逐字节移码，解出来才是带 url 的 JSON；
 *   直链落在 freetyst.nf.migu.cn，Range 206、ID3 头，PQ(4.3MB) / HQ(10.8MB) 都实测可下。
 * MP3_128 → MP3_320 只是同一个 CDN 路径上的一段，替换后实测 206 回 320 版本。
 */
class MiguProvider : MusicProvider {
    override val id = "migu"
    override val name = "咪咕"

    private var lastNote = ""
    override fun note() = lastNote

    private val KEY = "Jk8qzuePiJ1qE3mDYhLQ3T73DtDoAhLP".toByteArray(Charsets.UTF_8)

    private val h = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Accept" to "application/json, text/plain, */*",
        "Origin" to "https://h5.nf.migu.cn",
        "Referer" to "https://h5.nf.migu.cn/",
        "ua" to "Android_migu",
        "version" to "6.8.8",
        "channel" to "014021I",
        "subchannel" to "014021I"
    )

    private val hUrl = h + mapOf(
        "Content-Type" to "application/json;charset=UTF-8",
        "birth" to "h5page",
        "signature" to "1"
    )

    /** 响应体：正常 JSON，或被 AB CD 01 包了一层移码。两种都吃。 */
    private fun decode(raw: ByteArray): String {
        if (raw.size > 4 && (raw[0].toInt() and 0xFF) == 0xAB && (raw[1].toInt() and 0xFF) == 0xCD) {
            val seed = raw[3].toInt() and 0xFF
            val out = ByteArray(raw.size - 4)
            for (i in out.indices) {
                val k = KEY[i % KEY.size].toInt() and 0xFF
                out[i] = ((raw[i + 4].toInt() and 0xFF) + seed - k).toByte()
            }
            return String(out, Charsets.UTF_8)
        }
        return String(raw, Charsets.UTF_8)
    }

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val sw = "{\"song\":1,\"album\":0,\"singer\":0,\"tagSong\":1,\"mvSong\":0,\"bestShow\":1}"
        val url = "https://c.musicapp.migu.cn/v1.0/content/search_all.do?text=" +
                URLEncoder.encode(keyword, "UTF-8") +
                "&pageNo=1&pageSize=$limit&isCopyright=1&sort=1&searchSwitch=" +
                URLEncoder.encode(sw, "UTF-8")
        val root = JSONObject(mFetchText(url, h, timeout = 12000))
        val arr = root.optJSONObject("songResultData")?.optJSONArray("result") ?: return emptyList()
        val out = ArrayList<MTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val contentId = o.optString("contentId")
            if (contentId.isBlank()) continue
            val singers = o.optJSONArray("singers")
            val artist = if (singers == null) "" else
                (0 until singers.length()).mapNotNull { singers.optJSONObject(it)?.optString("name") }
                    .filter { it.isNotBlank() }.joinToString("/")
            val albums = o.optJSONArray("albums")
            val album = albums?.optJSONObject(0)?.optString("name") ?: ""
            val imgs = o.optJSONArray("imgItems")
            val pic = imgs?.optJSONObject(imgs.length() - 1)?.optString("img") ?: ""
            out.add(
                MTrack(
                    src = id,
                    id = contentId,
                    title = o.optString("name"),
                    artist = artist,
                    album = album,
                    fee = if (o.optString("vipType") == "1") 1 else 0,
                    pic = pic,
                    extra = o.optString("copyrightId") + "|" + o.optString("lyricUrl")
                )
            )
        }
        return out
    }

    override fun directUrl(t: MTrack): String? {
        val copyId = t.extra.substringBefore('|')
        if (copyId.isBlank()) { lastNote = "咪咕：这首没给 copyrightId"; return null }
        for ((flag, rt) in listOf("SQ" to "E", "PQ" to "2", "HQ" to "2")) {
            val u = "https://c.musicapp.migu.cn/strategy/listen-url/h5/v2.4?contentId=${t.id}" +
                    "&copyrightId=$copyId&resourceType=$rt&netType=01&toneFlag=$flag" +
                    "&scene=&lowerQualityContentId=${t.id}"
            val txt = try { decode(mFetchBytes(u, hUrl, timeout = 15000)) } catch (e: Exception) { continue }
            val url = try { JSONObject(txt).optJSONObject("data")?.optString("url").orEmpty() }
                      catch (e: Exception) { "" }
            if (!url.startsWith("http")) continue
            return url.replace("MP3_128_16_Stero", "MP3_320_16_Stero")
        }
        lastNote = "咪咕：这档没吐直链"
        return null
    }

    override fun lyric(t: MTrack): String? {
        val lrcUrl = t.extra.substringAfter('|', "")
        if (lrcUrl.isBlank() || !lrcUrl.startsWith("http")) return null
        return try {
            mFetchText(lrcUrl, mapOf("User-Agent" to UA_DESKTOP, "Referer" to "https://y.migu.cn/"))
                .takeIf { it.contains("[") }
        } catch (e: Exception) { null }
    }

    override fun headers(t: MTrack) = mapOf("User-Agent" to UA_DESKTOP, "Referer" to "https://music.migu.cn/")
}

// ==================== 5sing ====================

/**
 * 5sing（原创/翻唱社区，挂在酷狗下）。2027-01-01 实测：
 *   search.5sing.kugou.com/home/json —— 明文 JSON，带 Referer 即可；
 *   mobileapi.5sing.kugou.com/song/getSongUrl —— 给 sq/hq/lq 三条直链 + 字节数；
 *   直链在 wsaudiobssdlbig.kugou.com，Range 206、ID3 头，8.1MB 实测可下。
 * 这里是网友自己上传的原创和翻唱，本来就是公开可下的，不涉及会员。
 */
class FiveSingProvider : MusicProvider {
    override val id = "fivesing"
    override val name = "5sing"

    private var lastNote = ""
    override fun note() = lastNote

    private val h = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Referer" to "https://5sing.kugou.com/"
    )

    private fun stripTags(s: String): String =
        s.replace(Regex("<[^>]*>"), "")
            .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").trim()

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val url = "http://search.5sing.kugou.com/home/json?keyword=" +
                URLEncoder.encode(keyword, "UTF-8") + "&sort=1&page=1&filter=0&type=0"
        val arr = try { JSONObject(mFetchText(url, h, timeout = 12000)).optJSONArray("list") }
                  catch (e: Exception) { null } ?: return emptyList()
        val out = ArrayList<MTrack>()
        for (i in 0 until minOf(arr.length(), limit)) {
            val o = arr.optJSONObject(i) ?: continue
            val songId = o.optString("songId")
            if (songId.isBlank()) continue
            val songtype = o.optString("typeEname")
            if (songtype.isBlank()) continue
            out.add(
                MTrack(
                    src = id,
                    id = songId,
                    title = stripTags(o.optString("songName")),
                    artist = stripTags(o.optString("singer")),
                    album = stripTags(o.optString("typeName")),
                    brHint = o.optString("ext"),
                    sizeHint = o.optString("songSize").toLongOrNull() ?: 0L,
                    extra = songtype
                )
            )
        }
        return out
    }

    override fun directUrl(t: MTrack): String? {
        val type = t.extra.ifBlank { "yc" }
        val url = "http://mobileapi.5sing.kugou.com/song/getSongUrl?songid=${t.id}&songtype=$type"
        val d = try { JSONObject(mFetchText(url, h, timeout = 15000)).optJSONObject("data") }
                catch (e: Exception) { null } ?: run { lastNote = "5sing：直链接口没通"; return null }
        for (k in listOf("squrl", "hqurl", "lqurl")) {
            val v = d.optString(k)
            if (v.startsWith("http")) return v
        }
        lastNote = "5sing：这首没公开直链（可能要登录）"
        return null
    }

    override fun lyric(t: MTrack): String? {
        val type = t.extra.ifBlank { "yc" }
        val url = "http://mobileapi.5sing.kugou.com/song/newget?songid=${t.id}" +
                "&songtype=$type&songfields=&userfields="
        return try {
            val d = JSONObject(mFetchText(url, h, timeout = 12000)).optJSONObject("data")
            d?.optString("dynamicWords")?.takeIf { it.contains("[") }
        } catch (e: Exception) { null }
    }

    override fun headers(t: MTrack) = mapOf("User-Agent" to UA_DESKTOP)
}

// ==================== B 站 ====================

/**
 * B 站（取视频音轨）。2027-01-01 实测：
 *   search/type 不带 wbi 签名、不带 cookie 也能出结果；
 *   view?bvid= 拿 cid，player/playurl?fnval=16 拿 dash.audio（30216/30232/30280 三档）；
 *   CDN 直链带 Referer 才给，Range 206，内容是 fMP4（头 4 字节后是 'ftyp'），
 *   落盘存成 .m4a，MediaExtractor 认。
 * 注意：一条视频就是一整段音频，不是"一首歌"，标题常常带一堆装饰，搜出来自己挑。
 */
class BiliProvider : MusicProvider {
    override val id = "bilibili"
    override val name = "B站"

    private var lastNote = ""
    override fun note() = lastNote

    private val h = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Referer" to "https://www.bilibili.com/"
    )

    /**
     * 2027-01-01 复测结论：search 直接裸打会 412（风控页），但先用桌面 UA 抓一次
     * https://www.bilibili.com/ 的 Set-Cookie 里就有 buvid3 / b_nut，带上这两个再打
     * search 立刻 200。进程内缓存一次，整场搜索只抓一次首页。
     */
    private var cookieCache: String? = null

    private fun cookieHeader(): String {
        cookieCache?.let { return it }
        val sb = StringBuilder()
        try {
            val c = mConn("https://www.bilibili.com/", mapOf("User-Agent" to UA_DESKTOP), timeout = 12000)
            try { c.responseCode } catch (e: Exception) { }
            c.headerFields?.get("Set-Cookie")?.forEach { raw ->
                val one = raw.substringBefore(';').trim()
                val nm = one.substringBefore('=')
                if (nm == "buvid3" || nm == "buvid4" || nm == "b_nut") {
                    if (sb.isNotEmpty()) sb.append("; ")
                    sb.append(one)
                }
            }
            c.disconnect()
        } catch (e: Exception) { }
        cookieCache = sb.toString()
        return sb.toString()
    }

    private fun apiHeaders(): Map<String, String> {
        val ck = cookieHeader()
        return if (ck.isBlank()) h else h + mapOf("Cookie" to ck)
    }

    private fun strip(s: String) = s.replace(Regex("<[^>]*>"), "")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").trim()

    private fun parseDur(s: String): Int {
        val p = s.split(":").mapNotNull { it.trim().toIntOrNull() }
        return when (p.size) {
            3 -> p[0] * 3600 + p[1] * 60 + p[2]
            2 -> p[0] * 60 + p[1]
            1 -> p[0]
            else -> 0
        }
    }

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val txt = try {
            mFetchText(
                "https://api.bilibili.com/x/web-interface/search/type?search_type=video&page=1&keyword=$kw",
                apiHeaders(), timeout = 12000
            )
        } catch (e: Exception) {
            val m = e.message.orEmpty()
            lastNote = if (m.contains("412")) "B站：被风控挡了(412)，等一下再搜" else "B站：$m"
            return emptyList()
        }
        val root = JSONObject(txt)
        if (root.optInt("code") != 0) {
            lastNote = "B站：${root.optString("message").ifBlank { "code ${root.optInt("code")}" }}"
            return emptyList()
        }
        val arr = root.optJSONObject("data")?.optJSONArray("result") ?: return emptyList()
        val out = ArrayList<MTrack>()
        for (i in 0 until minOf(arr.length(), limit)) {
            val o = arr.optJSONObject(i) ?: continue
            val bvid = o.optString("bvid")
            if (bvid.isBlank()) continue
            var pic = o.optString("pic")
            if (pic.startsWith("//")) pic = "https:$pic"
            out.add(
                MTrack(
                    src = id,
                    id = bvid,
                    title = strip(o.optString("title")),
                    artist = strip(o.optString("author")),
                    album = "B站视频",
                    durationSec = parseDur(o.optString("duration")),
                    pic = pic
                )
            )
        }
        return out
    }

    override fun directUrl(t: MTrack): String? {
        var cid = t.extra.toLongOrNull() ?: 0L
        if (cid <= 0L) {
            cid = try {
                JSONObject(mFetchText("https://api.bilibili.com/x/web-interface/view?bvid=${t.id}", apiHeaders(), timeout = 12000))
                    .optJSONObject("data")?.optLong("cid") ?: 0L
            } catch (e: Exception) { 0L }
        }
        if (cid <= 0L) { lastNote = "B站：取不到 cid"; return null }
        val dash = try {
            JSONObject(
                mFetchText(
                    "https://api.bilibili.com/x/player/playurl?fnval=16&bvid=${t.id}&cid=$cid",
                    apiHeaders(), timeout = 15000
                )
            ).optJSONObject("data")?.optJSONObject("dash")
        } catch (e: Exception) { null } ?: run { lastNote = "B站：没给 dash 音轨"; return null }
        val audio = dash.optJSONArray("audio") ?: return null
        var bestId = -1
        var bestUrl = ""
        for (i in 0 until audio.length()) {
            val o = audio.optJSONObject(i) ?: continue
            val q = o.optInt("id")
            // 30216=64k / 30232=132k / 30280=192k；30250 杜比、30251 无损不一定有
            if (q >= bestId) {
                val u = o.optString("baseUrl")
                if (u.startsWith("http")) { bestId = q; bestUrl = u }
            }
        }
        if (bestUrl.isBlank()) { lastNote = "B站：音轨列表是空的"; return null }
        return bestUrl
    }

    override fun headers(t: MTrack) = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Referer" to "https://www.bilibili.com/"
    )
}

// ==================== Audius ====================

/**
 * Audius：去中心化音乐平台，全是独立音乐人，官方 REST 公开、无 token、可商用下载。
 * 实测：search 直接出 JSON；stream 是 302→307→R2 预签名地址，所以必须先 mResolve 拿到最终
 * 链接再下（我们的下载器不跟跳转，收到 302 就当失败）。
 */
class AudiusProvider : MusicProvider {
    override val id = "audius"
    override val name = "Audius"

    private var lastNote = ""
    override fun note() = lastNote

    private val h = mapOf(
        "User-Agent" to UA_DESKTOP,
        "Accept" to "application/json",
        "Referer" to "https://audius.co/"
    )

    override fun search(keyword: String, limit: Int): List<MTrack> {
        val kw = URLEncoder.encode(keyword, "UTF-8")
        val txt = mFetchText(
            "https://api.audius.co/v1/tracks/search?app_name=handsdb&query=$kw&limit=$limit",
            h, timeout = 15000
        )
        val arr = try { JSONObject(txt).optJSONArray("data") } catch (e: Exception) { null }
            ?: return emptyList()
        val out = ArrayList<MTrack>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tid = o.optString("id")
            if (tid.isBlank()) continue
            val art = o.optJSONObject("artwork")
            val pic = art?.optString("480x480").orEmpty()
                .ifBlank { art?.optString("150x150").orEmpty() }
            out.add(
                MTrack(
                    src = id,
                    id = tid,
                    title = o.optString("title"),
                    artist = o.optJSONObject("user")?.optString("name").orEmpty(),
                    album = o.optString("genre"),
                    durationSec = o.optInt("duration", 0),
                    pic = pic
                )
            )
        }
        return out
    }

    override fun directUrl(t: MTrack): String? {
        val raw = "https://api.audius.co/v1/tracks/${t.id}/stream?app_name=handsdb"
        val real = try { mResolve(raw, h, timeout = 20000) } catch (e: Exception) {
            lastNote = "Audius：流地址跳转失败"; return null
        }
        if (!real.startsWith("http")) { lastNote = "Audius：没拿到流地址"; return null }
        return real
    }

    override fun headers(t: MTrack) = mapOf("User-Agent" to UA_DESKTOP)
}

/** 音源注册表：内置 + 可配置；顺序就是结果表的默认排序权重。 */
object MusicSources {
    private var cache: List<MusicProvider>? = null
    private var cacheBase = ""

    /**
     * 用户自己的网易云登录态（`MUSIC_U`）。
     * 只是拿自己的账号去取自己的播放地址，不破解、不共享；空 = 游客。
     */
    @Volatile var neCookie: String = ""

    /** 用户自己的 QQ 音乐登录态（`uin` + `qqmusic_key`/`qm_keyst`），只为让绿钻曲走自己的账号。 */
    @Volatile var qqCookie: String = ""

    fun neteaseCookie(ctx: android.content.Context): String =
        ctx.getSharedPreferences("music", android.content.Context.MODE_PRIVATE)
            .getString("neCookie", "").orEmpty().trim()

    fun setNeteaseCookie(ctx: android.content.Context, v: String) {
        val clean = v.replace('\n', ' ').replace('\r', ' ')
            .removePrefix("Cookie:").removePrefix("cookie:").trim()
        ctx.getSharedPreferences("music", android.content.Context.MODE_PRIVATE)
            .edit().putString("neCookie", clean).apply()
        neCookie = clean
    }

    fun qqMusicCookie(ctx: android.content.Context): String =
        ctx.getSharedPreferences("music", android.content.Context.MODE_PRIVATE)
            .getString("qqCookie", "").orEmpty().trim()

    fun setQQCookie(ctx: android.content.Context, v: String) {
        val clean = v.replace('\n', ' ').replace('\r', ' ')
            .removePrefix("Cookie:").removePrefix("cookie:").trim()
        ctx.getSharedPreferences("music", android.content.Context.MODE_PRIVATE)
            .edit().putString("qqCookie", clean).apply()
        qqCookie = clean
    }

    fun all(ctx: android.content.Context): List<MusicProvider> {
        neCookie = neteaseCookie(ctx)
        qqCookie = qqMusicCookie(ctx)
        val base = remoteBase(ctx)
        if (cache != null && base == cacheBase) return cache!!
        val list = mutableListOf<MusicProvider>()
        list.add(NeteaseProvider())
        list.add(QQProvider())
        list.add(MiguProvider())
        list.add(FiveSingProvider())
        list.add(BiliProvider())
        list.add(AudiusProvider())
        list.add(KuwoProvider())
        list.add(KugouProvider())
        if (base.isNotBlank()) list.add(RemoteProvider(base))
        cache = list
        cacheBase = base
        return list
    }

    fun byId(ctx: android.content.Context, id: String): MusicProvider? =
        all(ctx).firstOrNull { it.id == id }

    fun remoteBase(ctx: android.content.Context): String =
        ctx.getSharedPreferences("music", android.content.Context.MODE_PRIVATE)
            .getString("remoteBase", "").orEmpty().trim()

    fun setRemoteBase(ctx: android.content.Context, base: String) {
        ctx.getSharedPreferences("music", android.content.Context.MODE_PRIVATE)
            .edit().putString("remoteBase", base.trim()).apply()
        cache = null
    }

    /**
     * 并发搜各源：每个源一个线程，总预算 budgetMs，先到先显示。
     * 单个源报错只记一条 note，不拖垮整次搜索（酷我 403 不该让网易云的结果出不来）。
     */
    fun searchAll(
        ctx: android.content.Context,
        keyword: String,
        limit: Int,
        budgetMs: Int = 15000,
        only: String? = null,
        onPartial: ((String, List<MTrack>, String) -> Unit)? = null
    ): Pair<List<MTrack>, Map<String, String>> {
        val providers = all(ctx).filter { only == null || it.id == only }
            .ifEmpty { all(ctx) }
        val notes = java.util.concurrent.ConcurrentHashMap<String, String>()
        val results = java.util.concurrent.ConcurrentHashMap<String, List<MTrack>>()
        val threads = providers.map { p ->
            Thread {
                try {
                    val r = p.search(keyword, limit)
                    results[p.id] = r
                    p.note().takeIf { it.isNotBlank() }?.let { notes[p.id] = it }
                    onPartial?.invoke(p.id, r, notes[p.id].orEmpty())
                } catch (e: Exception) {
                    val msg = (e as? SourceError)?.message ?: (e.message ?: "失败")
                    notes[p.id] = msg
                    results[p.id] = emptyList()
                    onPartial?.invoke(p.id, emptyList(), msg)
                }
            }.apply { isDaemon = true; start() }
        }
        val deadline = System.currentTimeMillis() + budgetMs
        for (t in threads) {
            val left = deadline - System.currentTimeMillis()
            if (left > 0) t.join(left)
        }
        // 音源顺序即权重；同名曲已由各源自己的相关度排过，这里只做稳定合并
        val merged = ArrayList<MTrack>()
        for (p in providers) merged.addAll(results[p.id].orEmpty())
        return merged to notes
    }

    /**
     * 换源：这家拿不到直链时，用「歌名 + 歌手」去别的源找同款。
     * 判定很朴素，但够用：去掉括号副标题后同名 +60、互相包含 +35、歌手有交集 +30、
     * 时长差 ≤5s +20（≤15s +8）。≥60 分才认，宁缺勿错——下载错歌比下不到更烦。
     */
    fun findAlternative(
        ctx: android.content.Context,
        t: MTrack,
        exclude: Set<String> = emptySet()
    ): MTrack? {
        val kw = "${t.title} ${t.artist}".trim()
        val (list, _) = searchAll(ctx, kw, 8, budgetMs = 9000)
        val core = coreName(t.title)
        val mine = t.artist.split('/', '&', ',', '、', ';')
            .map { it.trim() }.filter { it.isNotEmpty() }
        var best: MTrack? = null
        var bestScore = 0
        for (c in list) {
            if (c.src == t.src || exclude.contains(c.src)) continue
            val cc = coreName(c.title)
            var s = 0
            if (core.isNotEmpty() && cc == core) s += 60
            else if (core.isNotEmpty() && (cc.contains(core) || core.contains(cc))) s += 35
            if (mine.any { c.artist.isNotBlank() && (c.artist.contains(it, true) || it.contains(c.artist, true)) }) s += 30
            if (t.durationSec > 0 && c.durationSec > 0) {
                val d = kotlin.math.abs(t.durationSec - c.durationSec)
                if (d <= 5) s += 20 else if (d <= 15) s += 8
            }
            if (s > bestScore) { bestScore = s; best = c }
        }
        return if (bestScore >= 60) best else null
    }

    /** 比歌名时把 (Live)/(Remix)/【】/[ ] 和 feat. 都剥掉，再压掉标点空白。 */
    private fun coreName(s: String): String {
        var x = s.replace(Regex("（[^）]*）|\\([^)]*\\)|【[^】]*】|\\[[^\\]]*]"), "")
        x = x.replace(Regex("(?i)\\b(feat\\.?|ft\\.)\\b.*$"), "")
        x = x.replace(Regex("[-—_·~\\s　]+"), "")
        return x.lowercase()
    }
}