package com.hands.db

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.security.SecureRandom
import java.net.URL
import kotlin.math.*

/**
 * Community （社区） frontend, local-first.
 *
 * Backend: https://hands-community.go.altare.global by default (Altare
 * container). No bundled fake posts/messages: plaza/works/chat show real
 * server data merged with the user's own local copies; empty means empty.
 *
 * [CommunityApi] talks to that backend; the base URL stays configurable in
 * the UI (blank = local-only). Calls really go out over HTTP.
 */

// ---------------------------------------------------------------- models

/** kind: 0 = template share （广场）, 1 = work （作品）, 2 = discussion （讨论）. */
data class CommunityPost(
    val id: String,
    val kind: Int,
    val author: String,
    val title: String,
    val body: String,
    val createdAt: Long,
    val baseLikes: Int,
    val seedReplies: Int = 0,
    val tags: List<String> = emptyList(),
    // Template config snapshot (kind 0; kind 1 records what the work used).
    val template: Int = 0,
    val spectrumStyle: Int = 0,
    val fontFamily: Int = 0,
    val aspect: Int = 0,
    val showTrans: Boolean = true,
    val showSpectrum: Boolean = true,
    val showIntroDots: Boolean = true,
    // Work metadata (kind 1).
    val songTitle: String = "",
    val songArtist: String = "",
    val mine: Boolean = false,
    /** Custom editor layout JSON (kind 0 shares from the drag editor); empty = preset template. */
    val layoutJson: String = "",
    val authorAvatar: String = "",
    /** Market cover preview (tiny base64 JPEG); empty = drawn thumb. */
    val coverImage: String = "",
    /** Mock weekly movement for the chart: +n up, -n down, 99 = new entry. */
    val weeklyDelta: Int = 0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind); put("author", author)
        put("title", title); put("body", body); put("createdAt", createdAt)
        put("baseLikes", baseLikes); put("seedReplies", seedReplies)
        put("tags", JSONArray(tags))
        put("template", template); put("spectrumStyle", spectrumStyle)
        put("fontFamily", fontFamily); put("aspect", aspect)
        put("showTrans", showTrans); put("showSpectrum", showSpectrum)
        put("showIntroDots", showIntroDots)
        put("songTitle", songTitle); put("songArtist", songArtist)
        put("mine", mine); put("weeklyDelta", weeklyDelta); put("layoutJson", layoutJson)
        put("authorAvatar", authorAvatar); put("coverImage", coverImage)
    }

    companion object {
        fun fromJson(o: JSONObject): CommunityPost {
            val tags = mutableListOf<String>()
            val arr = o.optJSONArray("tags")
            if (arr != null) for (i in 0 until arr.length()) tags.add(arr.optString(i))
            return CommunityPost(
                id = o.optString("id"), kind = o.optInt("kind"),
                author = o.optString("author"), title = o.optString("title"),
                body = o.optString("body"), createdAt = o.optLong("createdAt"),
                baseLikes = o.optInt("baseLikes"), seedReplies = o.optInt("seedReplies"),
                tags = tags,
                template = o.optInt("template"), spectrumStyle = o.optInt("spectrumStyle"),
                fontFamily = o.optInt("fontFamily"), aspect = o.optInt("aspect"),
                showTrans = o.optBoolean("showTrans", true),
                showSpectrum = o.optBoolean("showSpectrum", true),
                showIntroDots = o.optBoolean("showIntroDots", true),
                songTitle = o.optString("songTitle"), songArtist = o.optString("songArtist"),
                mine = o.optBoolean("mine"), weeklyDelta = o.optInt("weeklyDelta"),
                layoutJson = o.optString("layoutJson"),
                authorAvatar = o.optString("authorAvatar"),
                coverImage = o.optString("coverImage")
            )
        }
    }
}

/**
 * Template-market definition (schema handsdb-template/1) carried in
 * layoutJson: parameterized template data that can ship via the plaza
 * backend or hotupdate.json without a new APK. Fields: schema/id/name/
 * version/renderer ("builtin" = native renderer id in `template`),
 * aspect/spectrumStyle/showTrans/showSpectrum, and `params` describing
 * background (type/colors/glow), cover (shape/glow/spin/position),
 * title (case/tracking/align), label, lyric, spectrum (style) and
 * footer (pageNo) so future templates reuse the same shape.
 */
fun CommunityPost.isMarketTemplate(): Boolean =
    kind == 0 && layoutJson.contains("\"handsdb-template/1\"")
fun CommunityPost.marketId(): String = try {
    JSONObject(layoutJson).optString("id")
} catch (e: Exception) { "" }

/** Builtin official market entry (offline fallback; hotupdate/server win). */
fun officialNightTemplatePost(): CommunityPost = CommunityPost(
    id = "official-deep-blue-night", kind = 0, author = "hANDs#dB 官方",
    title = "深蓝夜幕",
    body = "深海军蓝夜幕 + 右侧蓝辉光圆封面，左上小标签、超大写标题，歌词克制居下，细线频谱，底部小字 + 页码。适合慢歌、夜晚、氛围感英文歌。",
    createdAt = 1798732800000L, baseLikes = 0,
    tags = listOf("官方", "深蓝", "极简", "氛围感", "16:9"),
    template = 34, spectrumStyle = 1, fontFamily = 0, aspect = 0,
    showTrans = true, showSpectrum = true, showIntroDots = false,
    layoutJson = NIGHT_TEMPLATE_JSON)

fun officialSeaTemplatePost(): CommunityPost = CommunityPost(
    id = "official-night-sea-db", kind = 0, author = "hANDs#dB 官方",
    title = "夜海 dB",
    body = "全自动风格模板：程序化夜海/满月/星空/纸船涟漪背景按歌词意境与曲风能量演化，左上歌名、右上 BPM、右侧计数随拍跳变、中文大字幕卡点高亮、底部三组分频 dB HUD + 波形段落线。AI MV 页一键全自动生成就是它。",
    createdAt = 1798732800000L, baseLikes = 0,
    tags = listOf("官方", "夜海", "phonk", "全自动", "16:9"),
    template = 35, spectrumStyle = 2, fontFamily = 0, aspect = 0,
    showTrans = true, showSpectrum = true, showIntroDots = false,
    layoutJson = SEA_TEMPLATE_JSON)


val OFFICIAL_CARD_POST = CommunityPost(
    id = "official-purple-card", author = "hANDs#dB 官方", title = "紫夜卡片",
    body = "THIS FEELING 式片头：紫色模糊噪点+中央封面卡+BPM+大写歌名，随后骨架版式，背景单卡/网格墙/叠卡三态，右侧底鼓计数、解说字幕、dB HUD。封面自动分析选效。",
    kind = 0, template = 36, aspect = 0, showTrans = true, showSpectrum = true,
    tags = listOf("官方", "片头", "封面卡", "phonk"), createdAt = 1798732800000L, baseLikes = 0,
    layoutJson = CARD_TEMPLATE_JSON)
const val CARD_TEMPLATE_JSON = "{\"schema\":\"handsdb-template/1\",\"id\":\"purple-card\",\"name\":\"紫夜卡片\",\"version\":1,\"renderer\":\"builtin\",\"template\":36,\"aspect\":0,\"showTrans\":true,\"showSpectrum\":true,\"params\":{\"intro\":{\"seconds\":3,\"bg\":\"purple-blur-noise\",\"cardH\":0.45,\"bpm\":true,\"titleCase\":\"upper\"},\"bgStates\":[\"single-card\",\"grid-wall\",\"stacked-cards\"],\"coverDriven\":true,\"counter\":{\"label\":\"下底鼓\",\"cumulative\":true},\"subtitle\":{\"type\":\"structure-commentary\"},\"hud\":{\"groups\":[\"底鼓\",\"低音\",\"人声\"],\"rotate\":true},\"timeline\":{\"sections\":[\"低音抽\",\"鼓进\",\"人声让\",\"三连\",\"亮\"]},\"animLibrary\":true}}"

const val SEA_TEMPLATE_JSON = "{\"schema\":\"handsdb-template/1\",\"id\":\"night-sea-db\",\"name\":\"夜海 dB\",\"version\":1,\"renderer\":\"builtin\",\"template\":35,\"aspect\":0,\"spectrumStyle\":2,\"showTrans\":true,\"showSpectrum\":true,\"params\":{\"bg\":{\"type\":\"procedural-night-sea\",\"motifs\":[\"full-moon\",\"stars\",\"paper-boat\",\"ripples\",\"fog\"],\"lyricMoodScene\":true,\"energyMotion\":true,\"scenes\":[\"night-sea\",\"festive\",\"black-gold\",\"sketch-invert\"]},\"title\":{\"pos\":\"top-left\",\"case\":\"upper\"},\"bpm\":{\"pos\":\"top-right\",\"source\":\"estimated\"},\"counter\":{\"pos\":\"right-middle\",\"label\":\"下底鼓\",\"beatPulse\":true},\"subtitle\":{\"y\":0.62,\"highlight\":\"karaoke-progress\"},\"hud\":{\"groups\":[\"底鼓\",\"低音\",\"旋律\"],\"unit\":\"dB\"},\"timeline\":{\"waveform\":true,\"sections\":[\"前奏\",\"主歌\",\"副歌\",\"间奏\",\"尾声\"]},\"aiAuto\":{\"fixedTemplate\":true,\"provider\":\"procedural\",\"cogvideoxOptional\":true}}}"

const val NIGHT_TEMPLATE_JSON = "{\"schema\":\"handsdb-template/1\",\"id\":\"deep-blue-night\",\"name\":\"深蓝夜幕\",\"version\":1,\"renderer\":\"builtin\",\"template\":34,\"aspect\":0,\"spectrumStyle\":1,\"showTrans\":true,\"showSpectrum\":true,\"params\":{\"bg\":{\"type\":\"navy-radial\",\"top\":\"#0A1428\",\"bottom\":\"#02040A\",\"glow\":\"#2E5CA8\",\"glowAlpha\":0.42},\"cover\":{\"shape\":\"circle\",\"glow\":\"#4078D2\",\"spinSec\":60,\"x\":0.795,\"y\":0.435,\"r\":0.205},\"label\":{\"source\":\"artist-duration\",\"tracking\":0.32,\"color\":\"#9DB8DC\"},\"title\":{\"case\":\"upper\",\"tracking\":0.04,\"align\":\"left\",\"maxLines\":2},\"lyric\":{\"align\":\"left\",\"transColor\":\"#8FA8C8\",\"showNext\":true},\"spectrum\":{\"style\":\"thin-line\",\"color\":\"#6E96CC\"},\"footer\":{\"meta\":\"artist-album-title\",\"pageNo\":true,\"tracking\":0.32}}}"

data class CommunityReply(val postId: String, val author: String, val text: String, val createdAt: Long, val mine: Boolean = false, val authorAvatar: String = "") {
    fun toJson(): JSONObject = JSONObject().apply {
        put("postId", postId); put("author", author); put("text", text)
        put("createdAt", createdAt); put("mine", mine); put("authorAvatar", authorAvatar)
    }
    companion object {
        fun fromJson(o: JSONObject) = CommunityReply(
            o.optString("postId"), o.optString("author"), o.optString("text"),
            o.optLong("createdAt"), o.optBoolean("mine"), o.optString("authorAvatar"))
    }
}

data class ChatMessage(val id: String, val author: String, val text: String, val createdAt: Long, val mine: Boolean = false, val authorAvatar: String = "", val clientId: String = "") {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("clientMsgId", id); put("clientId", clientId)
        put("author", author); put("text", text)
        put("createdAt", createdAt); put("mine", mine); put("authorAvatar", authorAvatar)
    }
    companion object {
        fun fromJson(o: JSONObject) = ChatMessage(
            o.optString("id"), o.optString("author"), o.optString("text"),
            o.optLong("createdAt"), o.optBoolean("mine"), o.optString("authorAvatar"),
            o.optString("clientId"))
    }
}

// ---------------------------------------------------------------- store

/**
 * Local persistence for everything the user does in the community tab:
 * their posts, replies, chat messages, likes, nickname and the (future)
 * backend base URL. Sample/seed content lives in code, never in prefs, so
 * it can evolve between versions without stale copies.
 */
class CommunityStore(ctx: Context) {
    companion object { const val DEFAULT_BASE_URL = "https://hands-community.go.altare.global" }
    private val prefs = ctx.getSharedPreferences("community_v1", Context.MODE_PRIVATE)

    var nickname: String
        get() = prefs.getString("nickname", "") ?: ""
        set(v) { prefs.edit().putString("nickname", v).apply() }

    // No local mode: community always talks to the server (default direct).
    var baseUrl: String
        get() = (prefs.getString("baseUrl", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL)
            .takeIf { it.startsWith("http") } ?: DEFAULT_BASE_URL
        set(v) { prefs.edit().putString("baseUrl",
            v.trim().trimEnd('/').takeIf { it.startsWith("http") } ?: DEFAULT_BASE_URL).apply() }
    /** Custom display ID shown on posts/chat (defaults to account username). */
    var customId: String
        get() = prefs.getString("customId", "") ?: ""
        set(v) { prefs.edit().putString("customId", v.trim().take(24)).apply() }
    /** Avatar as tiny base64 JPEG (auto-compressed to a few KB on upload). */
    var avatarBase64: String
        get() = prefs.getString("avatarBase64", "") ?: ""
        set(v) { prefs.edit().putString("avatarBase64", v).apply() }
    /** Stable per-device id stamped on sent chat messages so our own
     *  server copies can be recognised (right side) and deduped. */
    val clientId: String get() {
        var v = prefs.getString("clientId", "") ?: ""
        if (v.isEmpty()) { v = java.util.UUID.randomUUID().toString()
            prefs.edit().putString("clientId", v).apply() }
        return v
    }
    fun setAvatarFromBitmap(bmp: Bitmap): Int {
        val b64 = compressAvatarBase64(bmp)
        avatarBase64 = b64
        pushAsync { api.pushProfile(displayName, b64) }
        return b64.length * 3 / 4
    }

    var section: Int
        get() = prefs.getInt("section", 0)
        set(v) { prefs.edit().putInt("section", v).apply() }

    val api: CommunityApi get() = CommunityApi(baseUrl)
    val serverConfigured: Boolean get() = api.configured

    private fun loadArray(key: String): JSONArray =
        try { JSONArray(prefs.getString(key, "[]") ?: "[]") } catch (e: Exception) { JSONArray() }

    private fun saveArray(key: String, arr: JSONArray) {
        prefs.edit().putString(key, arr.toString()).apply()
    }

    // -- user posts -------------------------------------------------------
    fun userPosts(): List<CommunityPost> {
        val arr = loadArray("userPosts"); val out = mutableListOf<CommunityPost>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(CommunityPost.fromJson(it)) }
        return out
    }

    fun addPost(postIn: CommunityPost) {
        val post = if (postIn.authorAvatar.isEmpty()) postIn.copy(authorAvatar = avatarBase64) else postIn
        val arr = loadArray("userPosts"); arr.put(post.toJson()); saveArray("userPosts", arr)
        pushAsync { api.createPost(post) }
    }

    fun deletePost(id: String) {
        val kept = JSONArray()
        val arr = loadArray("userPosts")
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) kept.put(o)
        }
        saveArray("userPosts", kept)
    }

    // -- server cache (real backend data, refreshed on community tab open) --
    fun serverPosts(): List<CommunityPost> {
        val arr = loadArray("serverPosts"); val out = mutableListOf<CommunityPost>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(CommunityPost.fromJson(it)) }
        return out
    }
    fun serverMessages(): List<ChatMessage> {
        val arr = loadArray("serverMessages"); val out = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(ChatMessage.fromJson(it)) }
        return out
    }
    /** True when the last successful sync actually changed cached data.
     *  UI refreshes only then — identical polls touch nothing (no flash). */
    var lastSyncChanged = false
        private set

    /** Pull templates/works/discussions/chat from the backend into cache.
     *  Blocking; call on a background thread. Returns true if server answered. */
    fun syncFromServer(): Boolean {
        if (!serverConfigured) return false
        return try {
            val posts = mutableListOf<CommunityPost>()
            posts += api.fetchPosts("/api/templates", 0)
            posts += api.fetchPosts("/api/works", 1)
            try { posts += api.fetchPosts("/api/discussions", 2) } catch (_: Exception) {}
            val newPosts = JSONArray(posts.map { it.toJson() }).toString()
            val msgs = api.fetchMessages()
            val newMsgs = JSONArray(msgs.map { it.toJson() }).toString()
            val oldPosts = prefs.getString("serverPosts", "[]") ?: "[]"
            val oldMsgs = prefs.getString("serverMessages", "[]") ?: "[]"
            lastSyncChanged = newPosts != oldPosts || newMsgs != oldMsgs
            if (lastSyncChanged) {
                prefs.edit().putString("serverPosts", newPosts)
                    .putString("serverMessages", newMsgs).apply()
            }
            true
        } catch (_: Exception) { lastSyncChanged = false; false }
    }
    private fun pushAsync(block: () -> Unit) {
        if (!serverConfigured) return
        kotlin.concurrent.thread { try { block() } catch (_: Exception) {} }
    }

    /** All posts of a kind: server + user's own, deduped. No fake data. */
    fun posts(kind: Int): List<CommunityPost> =
        (serverPosts() + userPosts()).filter { it.kind == kind }
            .distinctBy { it.id }.sortedByDescending { it.createdAt }

    fun allPosts(): List<CommunityPost> =
        (serverPosts() + userPosts()).distinctBy { it.id }

    // -- replies ----------------------------------------------------------
    fun replies(postId: String): List<CommunityReply> {
        val arr = loadArray("replies"); val out = mutableListOf<CommunityReply>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("postId") == postId) out.add(CommunityReply.fromJson(o))
        }
        return out
    }

    fun replyCount(post: CommunityPost): Int = post.seedReplies + replies(post.id).size

    fun addReply(replyIn: CommunityReply) {
        val reply = if (replyIn.authorAvatar.isEmpty()) replyIn.copy(authorAvatar = avatarBase64) else replyIn
        val arr = loadArray("replies"); arr.put(reply.toJson()); saveArray("replies", arr)
        pushAsync { api.createReply(reply) }
    }

    // -- chat -------------------------------------------------------------
    fun messages(): List<ChatMessage> {
        val arr = loadArray("messages"); val local = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { local.add(ChatMessage.fromJson(it)) }
        // Own messages: stamped clientId, or (legacy) author is one of my names.
        // Never trust the stored "mine" flag on server copies: the server
        // echoes back whatever the sender sent.
        val myNames = setOf(displayName, accountUsername, customId, nickname)
            .filter { it.isNotBlank() }.toSet()
        val server = serverMessages().distinctBy { it.id }.map {
            it.copy(mine = (it.clientId.isNotEmpty() && it.clientId == clientId) ||
                it.author in myNames)
        }
        // Local copies carry a local id ("m<ts>") while the server assigns
        // its own uuid, so id-only dedupe showed every own message twice
        // (left = server copy, right = local copy). Consume one matching
        // server message per local copy: same id / clientMsgId, or same
        // author+text within 5 minutes. Unmatched local = not yet synced.
        val pool = server.toMutableList()
        val pending = local.filter { lm ->
            val idx = pool.indexOfFirst { sm ->
                sm.id == lm.id || (lm.id.isNotEmpty() && sm.clientId == lm.id) ||
                (sm.author == lm.author && sm.text == lm.text &&
                    kotlin.math.abs(sm.createdAt - lm.createdAt) <= 300_000)
            }
            if (idx >= 0) { pool.removeAt(idx); false } else true
        }.map { it.copy(mine = true) }
        return (server + pending).distinctBy { it.id }.sortedBy { it.createdAt }
    }

    fun addMessage(msgIn: ChatMessage) {
        var msg = if (msgIn.authorAvatar.isEmpty()) msgIn.copy(authorAvatar = avatarBase64) else msgIn
        if (msg.clientId.isEmpty()) msg = msg.copy(clientId = clientId)
        val arr = loadArray("messages"); arr.put(msg.toJson()); saveArray("messages", arr)
        pushAsync { api.sendMessage(msg) }
    }

    fun clearMyMessages() = saveArray("messages", JSONArray())

    // -- likes ------------------------------------------------------------
    fun likedIds(): MutableSet<String> {
        val arr = loadArray("liked"); val out = mutableSetOf<String>()
        for (i in 0 until arr.length()) out.add(arr.optString(i))
        return out
    }

    fun isLiked(id: String): Boolean = id in likedIds()

    /** Returns the new liked state. */
    fun toggleLike(id: String): Boolean {
        val set = likedIds()
        val now = if (id in set) { set.remove(id); false } else { set.add(id); true }
        saveArray("liked", JSONArray(set.toList()))
        if (now) pushAsync { api.toggleLike(id) }
        return now
    }

    fun likeCount(post: CommunityPost): Int = post.baseLikes + if (isLiked(post.id)) 1 else 0

    // -- account (username + password only) ------------------------------
    // Local stub until the Altare backend exists: credentials never leave
    // the device, the password is stored only as salt + SHA-256 hash, and
    // no email or phone is asked for anywhere. When the backend lands,
    // register/login switch to CommunityApi.authRegister/authLogin.
    val accountUsername: String get() = prefs.getString("accountUser", "") ?: ""
    val loggedIn: Boolean get() = accountUsername.isNotEmpty() &&
        prefs.getBoolean("accountSession", false)
    /** Display name for posts/messages: account first, legacy nickname, then 我. */
    val displayName: String get() = when {
        customId.isNotBlank() -> customId
        loggedIn -> accountUsername
        nickname.isNotBlank() -> nickname
        else -> "我"
    }

    private fun hashPassword(salt: String, password: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$salt:$password".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Returns null on success, or a user-facing error message. */
    fun register(username: String, password: String): String? {
        val u = username.trim()
        validateCredentials(u, password)?.let { return it }
        if (prefs.getString("accountUser", "") == u &&
            prefs.getString("accountHash", "")!!.isNotEmpty())
            return "这个用户名已在本机注册，直接登录就行"
        val saltBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val salt = saltBytes.joinToString("") { "%02x".format(it) }
        prefs.edit()
            .putString("accountUser", u)
            .putString("accountSalt", salt)
            .putString("accountHash", hashPassword(salt, password))
            .putBoolean("accountSession", true)
            .apply()
        pushAsync { api.authRegister(u, password) }
        return null
    }

    /** Returns null on success, or a user-facing error message. */
    fun login(username: String, password: String): String? {
        val u = username.trim()
        if (u.isEmpty() || password.isEmpty()) return "填用户名和密码"
        val savedUser = prefs.getString("accountUser", "") ?: ""
        if (savedUser.isEmpty()) return "本机还没有账号，先注册一个"
        if (savedUser != u) return "本机账号是「$savedUser」，用户名对不上"
        val salt = prefs.getString("accountSalt", "") ?: ""
        val hash = prefs.getString("accountHash", "") ?: ""
        if (hashPassword(salt, password) != hash) return "密码不对"
        prefs.edit().putBoolean("accountSession", true).apply()
        pushAsync { api.authLogin(u, password) }
        return null
    }

    fun logout() { prefs.edit().putBoolean("accountSession", false).apply() }

    private fun validateCredentials(u: String, password: String): String? = when {
        u.length !in 2..16 -> "用户名 2–16 个字"
        !u.all { it.isLetterOrDigit() || it == '_' || it == '-' } ->
            "用户名只能用文字、字母、数字、_ 和 -"
        password.length < 6 -> "密码至少 6 位"
        else -> null
    }

    // -- custom template editor ------------------------------------------
    fun editorDraft(): EditorTemplate? =
        try {
            val raw = prefs.getString("editorDraft", "") ?: ""
            if (raw.isEmpty()) null else EditorTemplate.fromJson(JSONObject(raw))
        } catch (e: Exception) { null }

    fun saveEditorDraft(t: EditorTemplate) {
        prefs.edit().putString("editorDraft", t.toJson().toString()).apply()
    }

    fun savedTemplates(): List<EditorTemplate> {
        val arr = loadArray("editorTemplates"); val out = mutableListOf<EditorTemplate>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(EditorTemplate.fromJson(it)) }
        return out.sortedByDescending { it.createdAt }
    }

    fun saveTemplate(t: EditorTemplate) {
        val kept = JSONArray()
        val arr = loadArray("editorTemplates")
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != t.id) kept.put(o)
        }
        kept.put(t.toJson()); saveArray("editorTemplates", kept)
    }

    fun deleteTemplate(id: String) {
        val kept = JSONArray()
        val arr = loadArray("editorTemplates")
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) kept.put(o)
        }
        saveArray("editorTemplates", kept)
    }
}

// ---------------------------------------------------------------- API stub

class CommunityOfflineException(message: String) : Exception(message)

/**
 * Client stub for the future Altare community backend.
 *
 * Planned endpoints (JSON):
 *   GET    {base}/health                     -> {ok:true, version}
 *   GET    {base}/api/posts?kind=0|1|2       -> {posts:[...]}
 *   POST   {base}/api/posts                  -> {post:{...}}
 *   POST   {base}/api/posts/{id}/like        -> {likes:n, liked:bool}
 *   GET    {base}/api/posts/{id}/replies     -> {replies:[...]}
 *   POST   {base}/api/posts/{id}/replies     -> {reply:{...}}
 *   GET    {base}/api/chat?after=<ts>        -> {messages:[...]}
 *   POST   {base}/api/chat                   -> {message:{...}}
 *   GET    {base}/api/weekly                 -> {week, picks:[...], chart:[...]}
 *
 * While [baseUrl] is blank (the default) every call throws
 * [CommunityOfflineException] immediately — the app stays in honest local
 * mode. With a base URL set, calls perform real HTTP and surface real
 * errors; nothing is faked either way.
 */
class CommunityApi(val baseUrl: String) {
    val configured: Boolean get() = baseUrl.startsWith("http://") || baseUrl.startsWith("https://")

    private fun requireConfigured() {
        if (!configured) throw CommunityOfflineException("未配置社区服务器地址（本地模式）")
    }

    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        requireConfigured()
        val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 6000; readTimeout = 8000
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
            if (code !in 200..299) throw CommunityOfflineException("服务器返回 $code")
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    /** Real reachability probe for the settings row. Throws when unconfigured/down. */
    fun health(): JSONObject = request("GET", "/api/health")
    private fun requestArray(path: String): JSONArray {
        requireConfigured()
        val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000; readTimeout = 8000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
            if (code !in 200..299) throw CommunityOfflineException("服务器返回 $code")
            val t = text.trim()
            return when {
                t.startsWith("[") -> JSONArray(t)
                t.startsWith("{") -> JSONObject(t).optJSONArray("posts")
                    ?: JSONObject(t).optJSONArray("messages") ?: JSONArray()
                else -> JSONArray()
            }
        } finally { conn.disconnect() }
    }
    private fun collOf(kind: Int) = when (kind) { 0 -> "templates"; 1 -> "works"; else -> "discussions" }
    fun fetchPosts(path: String, kind: Int): List<CommunityPost> {
        val arr = requestArray(path); val out = mutableListOf<CommunityPost>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val comments = o.optJSONArray("comments")
            out += CommunityPost(
                id = o.optString("id").ifEmpty { "srv-$kind-$i" }, kind = kind,
                author = o.optString("author").ifEmpty { o.optString("username", "社区用户") },
                title = o.optString("title").ifEmpty { o.optString("text").take(40) },
                body = o.optString("body").ifEmpty { o.optString("text") },
                createdAt = o.optLong("createdAt").takeIf { it > 0 }
                    ?: (o.optLong("ts") * 1000).takeIf { it > 0 } ?: System.currentTimeMillis(),
                baseLikes = o.optInt("likes", o.optInt("baseLikes")),
                seedReplies = comments?.length() ?: 0,
                template = o.optInt("template"), spectrumStyle = o.optInt("spectrumStyle"),
                fontFamily = o.optInt("fontFamily"), aspect = o.optInt("aspect"),
                songTitle = o.optString("songTitle"), songArtist = o.optString("songArtist"),
                layoutJson = o.optString("layoutJson"),
                authorAvatar = o.optString("authorAvatar"),
                coverImage = o.optString("coverImage"),
                tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
                showTrans = o.optBoolean("showTrans", true),
                showSpectrum = o.optBoolean("showSpectrum", true),
                showIntroDots = o.optBoolean("showIntroDots", true))
        }
        return out
    }
    fun fetchMessages(): List<ChatMessage> {
        val arr = requestArray("/api/chat/messages"); val out = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += ChatMessage(o.optString("id").ifEmpty { "srv-m-$i" },
                o.optString("author").ifEmpty { o.optString("username", "社区用户") },
                o.optString("text").ifEmpty { o.optString("body") },
                o.optLong("createdAt").takeIf { it > 0 }
                    ?: (o.optLong("ts") * 1000).takeIf { it > 0 } ?: System.currentTimeMillis(),
                authorAvatar = o.optString("authorAvatar"),
                clientId = o.optString("clientId").ifEmpty { o.optString("clientMsgId") })
        }
        return out
    }
    fun createPost(post: CommunityPost): JSONObject =
        request("POST", "/api/${collOf(post.kind)}", post.toJson())
    fun toggleLike(postId: String): JSONObject {
        // kind unknown here: try each collection, server 404s/ignores others
        var last: Exception? = null
        for (coll in listOf("templates", "works", "discussions")) {
            try { return request("POST", "/api/$coll/$postId/like", JSONObject()) }
            catch (e: Exception) { last = e }
        }
        throw last ?: CommunityOfflineException("点赞同步失败")
    }
    fun createReply(reply: CommunityReply): JSONObject {
        var last: Exception? = null
        for (coll in listOf("templates", "works", "discussions")) {
            try { return request("POST", "/api/$coll/${reply.postId}/comments", reply.toJson()) }
            catch (e: Exception) { last = e }
        }
        throw last ?: CommunityOfflineException("回复同步失败")
    }
    fun sendMessage(msg: ChatMessage): JSONObject =
        request("POST", "/api/chat/messages", msg.copy(mine = false).toJson())
    fun weekly(): JSONArray = requestArray("/api/weekly-picks")
    fun pushProfile(customId: String, avatarBase64: String): JSONObject =
        request("POST", "/api/profile", JSONObject()
            .put("username", customId).put("customId", customId)
            .put("avatarBase64", avatarBase64))
    // Account: username + password only, no email / phone, ever.
    //   POST {base}/api/auth/register {username, password} -> {token, username}
    //   POST {base}/api/auth/login    {username, password} -> {token, username}
    // Not called while in local mode; the local account below is the stub.
    fun authRegister(username: String, password: String): JSONObject =
        request("POST", "/api/register",
            JSONObject().put("username", username).put("password", password))
    fun authLogin(username: String, password: String): JSONObject =
        request("POST", "/api/login",
            JSONObject().put("username", username).put("password", password))
}

// ---------------------------------------------------------------- seed data

/**
 * Bundled sample content so the frontend can be judged before the backend
 * exists. Every sample author is fictional and the UI labels the whole tab
 * as local/sample data. Timestamps are relative to first render so the feed
 * never looks abandoned; likes/replies against these ids still persist.
 */
object CommunitySeed {
    // Fake community data cleared: real backend data only.
    val posts: List<CommunityPost> = emptyList()
    val replies: Map<String, List<CommunityReply>> = emptyMap()
    val messages: List<ChatMessage> = emptyList()
}

// ---------------------------------------------------------------- views

/** Avatar: flat circle, initial glyph, shade derived from the name. B/W only. */
/** Auto-compress an avatar to a few KB: center-crop, 128px, JPEG quality
 *  stepped down (then 96/64px) until <= 6KB. Returns base64. */
fun compressAvatarBase64(src: Bitmap): String {
    val side = minOf(src.width, src.height)
    val cropped = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
    for (px in listOf(128, 96, 64)) {
        val scaled = Bitmap.createScaledBitmap(cropped, px, px, true)
        for (q in listOf(82, 70, 58, 46, 34, 24)) {
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, q, out)
            if (out.size() <= 6144)
                return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }
    }
    val out = java.io.ByteArrayOutputStream()
    Bitmap.createScaledBitmap(cropped, 48, 48, true).compress(Bitmap.CompressFormat.JPEG, 30, out)
    return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
}
fun decodeAvatarBase64(b64: String): Bitmap? = try {
    if (b64.isEmpty()) null else {
        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
} catch (_: Exception) { null }

class AvatarView(ctx: Context, private val name: String, private val dark: Boolean,
                 avatarBase64: String = "") : View(ctx) {
    private val avatarBmp: Bitmap? = decodeAvatarBase64(avatarBase64)
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val s = (MeasureSpec.getSize(wSpec)).coerceAtLeast((36 * d).toInt())
        setMeasuredDimension(s, s)
    }
    override fun onDraw(cv: Canvas) {
        val bmp = avatarBmp
        if (bmp != null) {
            val path = Path().apply {
                addCircle(width / 2f, height / 2f, min(width, height) / 2f, Path.Direction.CW)
            }
            cv.save(); cv.clipPath(path)
            cv.drawBitmap(bmp, null, RectF(0f, 0f, width.toFloat(), height.toFloat()),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            cv.restore(); return
        }
        val shade = 38 + (abs(name.hashCode()) % 5) * 14 // 38..94 gray, flat
        p.color = if (dark) Color.rgb(shade, shade, shade) else Color.rgb(255 - shade, 255 - shade, 255 - shade)
        cv.drawCircle(width / 2f, height / 2f, min(width, height) / 2f, p)
        textP.textSize = height * 0.42f
        textP.color = if (dark) Color.WHITE else Color.rgb(28, 28, 30)
        val glyph = name.trim().firstOrNull()?.toString() ?: "?"
        cv.drawText(glyph, width / 2f, height / 2f - (textP.descent() + textP.ascent()) / 2, textP)
    }
}

/**
 * Mini template/work preview, drawn flat in the app's B/W language: dark
 * stage, cover block / vinyl / spectrum bars / lyric lines abstracted from
 * the template id. Deterministic per post so cards feel distinct without
 * pretending to be real screenshots.
 */
class CommunityThumbView(ctx: Context, private val post: CommunityPost, private val dark: Boolean) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val seed = abs(post.id.hashCode())
        val base = if (dark) 16 + seed % 14 else 232 - seed % 14
        p.color = Color.rgb(base, base, base)
        cv.drawRoundRect(RectF(0f, 0f, w, h), 18 * d, 18 * d, p)
        val fg = if (dark) Color.WHITE else Color.rgb(28, 28, 30)
        val dim = withAlpha(fg, 90)
        if (post.coverImage.isNotEmpty()) {
            try {
                val bytes = android.util.Base64.decode(post.coverImage, android.util.Base64.DEFAULT)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    val scale = max(w / bmp.width, h / bmp.height)
                    val dw = bmp.width * scale; val dh = bmp.height * scale
                    cv.save()
                    val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h), 18 * d, 18 * d, Path.Direction.CW) }
                    cv.clipPath(clip)
                    cv.drawBitmap(bmp, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), p)
                    cv.restore(); return
                }
            } catch (e: Exception) { }
        }
        if (post.template == 34 || post.template == 35 || post.template == 36) { drawNightThumb(cv, w, h); return }
        if (post.layoutJson.isNotEmpty() && !post.isMarketTemplate()) { drawCustomLayout(cv, w, h, fg); return }
        val cx = w / 2f; val cy = h * 0.44f
        when {
            post.template in listOf(1, 16, 23) -> { // vinyl family
                val r = min(w, h) * 0.30f
                p.style = Paint.Style.FILL; p.color = withAlpha(fg, 235)
                cv.drawCircle(cx, cy, r, p)
                p.color = Color.rgb(base, base, base); cv.drawCircle(cx, cy, r * 0.34f, p)
                p.color = fg; cv.drawCircle(cx, cy, r * 0.10f, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f * d; p.color = dim
                cv.drawCircle(cx, cy, r * 0.68f, p); cv.drawCircle(cx, cy, r * 0.84f, p)
                if (post.template != 1) { // spectrum ring ticks
                    p.strokeWidth = 2.4f * d; p.strokeCap = Paint.Cap.ROUND; p.color = fg
                    for (i in 0 until 36) {
                        val a = i / 36.0 * 2 * PI
                        val len = (0.10 + 0.16 * abs(sin(i * 1.7 + seed % 7))) * r
                        cv.drawLine(
                            cx + cos(a).toFloat() * (r + 5 * d), cy + sin(a).toFloat() * (r + 5 * d),
                            cx + cos(a).toFloat() * (r + 5 * d + len.toFloat()),
                            cy + sin(a).toFloat() * (r + 5 * d + len.toFloat()), p)
                    }
                }
            }
            post.template in listOf(13, 17, 18) -> { // giant type family
                textP.textSize = h * 0.52f; textP.color = fg
                val glyph = (post.songTitle.ifEmpty { post.title }).trim().firstOrNull()?.toString() ?: "Aa"
                cv.drawText(glyph, cx, cy + h * 0.19f, textP)
            }
            post.template in listOf(28, 5, 6) -> { // dot nebula family
                p.style = Paint.Style.FILL
                var s = seed
                for (i in 0 until 90) {
                    s = (s * 1103515245 + 12345) and 0x7fffffff
                    val x = (s % 1000) / 1000f * w
                    s = (s * 1103515245 + 12345) and 0x7fffffff
                    val y = (s % 1000) / 1000f * h * 0.78f
                    val dist = hypot(x - cx, y - cy) / (w * 0.55f)
                    p.color = withAlpha(fg, (235 * (1f - dist.coerceIn(0f, 1f)) + 30).toInt())
                    cv.drawCircle(x, y, (1.2f + (s % 5) * 0.7f) * d, p)
                }
            }
            else -> { // cover block family
                val cw = min(w * 0.44f, h * 0.62f)
                p.style = Paint.Style.FILL; p.color = withAlpha(fg, 225)
                cv.drawRoundRect(RectF(cx - cw / 2, cy - cw / 2, cx + cw / 2, cy + cw / 2), 12 * d, 12 * d, p)
                textP.textSize = cw * 0.44f
                textP.color = Color.rgb(base, base, base)
                val glyph = (post.songTitle.ifEmpty { post.title }).trim().firstOrNull()?.toString() ?: "♪"
                cv.drawText(glyph, cx, cy - (textP.descent() + textP.ascent()) / 2, textP)
            }
        }
        // spectrum bars along the bottom when the config shows them
        if (post.showSpectrum) {
            p.style = Paint.Style.FILL; p.color = withAlpha(fg, 200)
            val n = 28; val step = w / (n + 2); val bw = step * 0.45f
            for (i in 0 until n) {
                val bh = (0.25f + 0.75f * abs(sin(i * 0.9 + seed % 11)).toFloat()) * h * 0.13f
                val x = step * (i + 1) - bw / 2
                cv.drawRoundRect(RectF(x, h - 12 * d - bh, x + bw, h - 12 * d), bw / 2, bw / 2, p)
            }
        }
        // lyric lines
        p.color = withAlpha(fg, 150)
        val lw = w * 0.52f
        cv.drawRoundRect(RectF(cx - lw / 2, h - 34 * d, cx + lw / 2, h - 29 * d), 2.5f * d, 2.5f * d, p)
        if (post.showTrans) {
            p.color = withAlpha(fg, 80)
            val tw = w * 0.36f
            cv.drawRoundRect(RectF(cx - tw / 2, h - 25 * d, cx + tw / 2, h - 21 * d), 2f * d, 2f * d, p)
        }
        p.style = Paint.Style.FILL
    }

    /** 深蓝夜幕 market preview: navy radial, left micro-label + big title,
     *  right glowing circle cover, thin spectrum, footer page number. */
    private fun drawNightThumb(cv: Canvas, w: Float, h: Float) {
        p.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(10, 20, 40), Color.rgb(2, 4, 10), Shader.TileMode.CLAMP)
        p.style = Paint.Style.FILL
        cv.drawRoundRect(RectF(0f, 0f, w, h), 18 * d, 18 * d, p); p.shader = null
        val cx = w * 0.795f; val cy = h * 0.435f; val r = h * 0.205f
        p.shader = RadialGradient(cx, cy, r * 2.4f,
            intArrayOf(Color.argb(110, 64, 120, 210), Color.argb(0, 64, 120, 210)),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        cv.drawCircle(cx, cy, r * 2.4f, p); p.shader = null
        p.color = Color.rgb(16, 32, 64); cv.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * d
        p.color = Color.argb(200, 130, 170, 225); cv.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.FILL; p.color = Color.rgb(190, 212, 242)
        cv.drawCircle(cx, cy, 2.2f * d, p)
        textP.textAlign = Paint.Align.LEFT
        textP.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textP.textSize = h * 0.055f; textP.color = Color.rgb(157, 184, 220)
        textP.letterSpacing = 0.32f
        cv.drawText("ARTIST · 3:34", w * 0.055f, h * 0.36f, textP)
        textP.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textP.textSize = h * 0.16f; textP.color = Color.WHITE; textP.letterSpacing = 0.04f
        cv.drawText("SLOW MOTION", w * 0.055f, h * 0.52f, textP)
        textP.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textP.textSize = h * 0.07f; textP.color = Color.argb(220, 230, 238, 250)
        textP.letterSpacing = 0f
        cv.drawText("Hold on to the feeling", w * 0.055f, h * 0.72f, textP)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f * d
        p.color = Color.argb(200, 110, 150, 204)
        val path = Path()
        for (i in 0..40) {
            val x = w * 0.055f + (w * 0.44f) * i / 40f
            val y = h * 0.815f + sin(i * 0.7f) * h * 0.012f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        cv.drawPath(path, p); p.style = Paint.Style.FILL
        textP.textSize = h * 0.05f; textP.color = Color.rgb(120, 144, 178)
        textP.letterSpacing = 0.32f
        cv.drawText("ARTIST · ALBUM · TITLE", w * 0.055f, h * 0.94f, textP)
        textP.textAlign = Paint.Align.RIGHT
        cv.drawText("03 / 05", w * 0.945f, h * 0.94f, textP)
        textP.textAlign = Paint.Align.CENTER; textP.letterSpacing = 0f
    }

    /** Shared custom-editor layout, drawn mini from its JSON. */
    private fun drawCustomLayout(cv: Canvas, w: Float, h: Float, fg: Int) {
        val els = try {
            EditorTemplate.fromJson(JSONObject(post.layoutJson)).elements
        } catch (e: Exception) { emptyList() }
        val unit = min(w, h)
        for (el in els) {
            val cx = el.x * w; val cy = el.y * h; val s = el.scale
            when (el.kind) {
                "cover" -> {
                    p.style = Paint.Style.FILL; p.color = withAlpha(fg, 225)
                    val r = unit * 0.20f * s
                    if (el.variant == 0)
                        cv.drawRoundRect(RectF(cx - r, cy - r, cx + r, cy + r), 10 * d, 10 * d, p)
                    else cv.drawCircle(cx, cy, r, p)
                    textP.textSize = r * 0.8f
                    textP.color = if (dark) Color.BLACK else Color.WHITE
                    cv.drawText("♪", cx, cy - (textP.descent() + textP.ascent()) / 2, textP)
                }
                "title", "lyric" -> {
                    textP.textSize = unit * (if (el.kind == "title") 0.085f else 0.07f) * s
                    textP.color = fg
                    cv.drawText(el.text.ifEmpty { editorKindLabel(el.kind) }, cx,
                        cy - (textP.descent() + textP.ascent()) / 2, textP)
                }
                "spectrum" -> {
                    p.style = Paint.Style.FILL; p.color = withAlpha(fg, 210)
                    val hw = w * 0.34f * s; val hh = unit * 0.07f * s
                    val n = 22; val step = hw * 2 / n; val bw = step * 0.45f
                    for (i in 0 until n) {
                        val bh = (0.22f + 0.78f * abs(sin(i * 0.85f + 1f))) * hh * 2
                        val x = cx - hw + step * i + (step - bw) / 2
                        cv.drawRoundRect(RectF(x, cy - bh / 2, x + bw, cy + bh / 2), bw / 2, bw / 2, p)
                    }
                }
                "ring" -> {
                    p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d
                    p.color = withAlpha(fg, 190)
                    cv.drawCircle(cx, cy, unit * 0.17f * s, p)
                }
                else -> {
                    textP.textSize = unit * 0.10f * s; textP.color = withAlpha(fg, 220)
                    cv.drawText(el.text.ifEmpty { "♪" }, cx,
                        cy - (textP.descent() + textP.ascent()) / 2, textP)
                }
            }
        }
        p.style = Paint.Style.FILL
    }
}

/** Heart like button: stroke -> filled, spring pop + expanding ring on like. */
class LikeHeartView(ctx: Context, liked: Boolean, private val fg: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    var liked: Boolean = liked
        set(v) { field = v; invalidate() }
    private var pop = 1f
    private var ring = -1f // 0..1 while animating, -1 idle
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { isClickable = true; contentDescription = "点赞" }
    override fun onMeasure(wSpec: Int, hSpec: Int) =
        setMeasuredDimension((40 * d).toInt(), (40 * d).toInt())

    fun playPop() {
        ValueAnimator.ofFloat(0.55f, 1f).apply {
            duration = 380; interpolator = OvershootInterpolator(2.4f)
            addUpdateListener { pop = it.animatedValue as Float; invalidate() }; start()
        }
        if (liked) ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420; interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { ring = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { ring = -1f; invalidate() }
            }); start()
        }
    }

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        if (ring >= 0f) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * d
            p.color = withAlpha(fg, (150 * (1f - ring)).toInt())
            cv.drawCircle(cx, cy, (8 + 11 * ring) * d, p)
        }
        val s = 10.5f * d * pop
        val path = Path().apply {
            moveTo(cx, cy + s * 0.78f)
            cubicTo(cx - s * 1.25f, cy - s * 0.05f, cx - s * 0.72f, cy - s * 0.95f, cx, cy - s * 0.34f)
            cubicTo(cx + s * 0.72f, cy - s * 0.95f, cx + s * 1.25f, cy - s * 0.05f, cx, cy + s * 0.78f)
            close()
        }
        if (liked) {
            p.style = Paint.Style.FILL; p.color = fg; cv.drawPath(path, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.9f * d
            p.strokeJoin = Paint.Join.ROUND; p.color = withAlpha(fg, 165); cv.drawPath(path, p)
        }
        p.style = Paint.Style.FILL
    }
}

// ---------------------------------------------------------------- editor

/**
 * Custom template editor (drag layout). Elements are positioned by center
 * fractions (0..1) so a layout survives aspect changes and can be shared
 * to the plaza as JSON. kind: cover / lyric / title / spectrum / sticker /
 * ring / wave / film. variant picks the asset flavour within a kind.
 */
data class EditorElement(
    val id: String,
    val kind: String,
    var x: Float, var y: Float,
    var scale: Float = 1f,
    var text: String = "",
    val variant: Int = 0
) {
    /** Transient add/select pop, never persisted. */
    @Transient var animScale: Float = 1f

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("kind", kind); put("x", x.toDouble()); put("y", y.toDouble())
        put("scale", scale.toDouble()); put("text", text); put("variant", variant)
    }
    companion object {
        fun fromJson(o: JSONObject) = EditorElement(
            id = o.optString("id"), kind = o.optString("kind"),
            x = o.optDouble("x", 0.5).toFloat(), y = o.optDouble("y", 0.5).toFloat(),
            scale = o.optDouble("scale", 1.0).toFloat(),
            text = o.optString("text"), variant = o.optInt("variant"))
    }
}

data class EditorTemplate(
    val id: String,
    var name: String,
    var aspect: Int, // 0 16:9, 1 9:16, 2 1:1
    val elements: MutableList<EditorElement>,
    val createdAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("aspect", aspect)
        put("createdAt", createdAt)
        put("elements", JSONArray().also { arr -> elements.forEach { arr.put(it.toJson()) } })
    }
    fun layoutJson(): String = toJson().toString()
    companion object {
        fun fromJson(o: JSONObject): EditorTemplate {
            val els = mutableListOf<EditorElement>()
            val arr = o.optJSONArray("elements")
            if (arr != null) for (i in 0 until arr.length())
                arr.optJSONObject(i)?.let { els.add(EditorElement.fromJson(it)) }
            return EditorTemplate(
                id = o.optString("id"), name = o.optString("name"),
                aspect = o.optInt("aspect"), elements = els,
                createdAt = o.optLong("createdAt"))
        }
        fun defaultDraft(): EditorTemplate = EditorTemplate(
            id = "draft", name = "我的模板", aspect = 0,
            elements = mutableListOf(
                EditorElement("e-cover", "cover", 0.30f, 0.46f, 1.15f),
                EditorElement("e-title", "title", 0.68f, 0.34f, 1f, "歌名 · 歌手"),
                EditorElement("e-lyric", "lyric", 0.68f, 0.58f, 1f, "这一句歌词唱给你听"),
                EditorElement("e-spec", "spectrum", 0.50f, 0.86f, 1f)
            ))
    }
}

data class EditorAsset(val kind: String, val label: String, val glyph: String, val variant: Int = 0, val defaultText: String = "")

/** Asset library shown under the canvas; tapping one drops it on stage. */
val EDITOR_ASSETS: List<Pair<String, List<EditorAsset>>> = listOf(
    "核心元素" to listOf(
        EditorAsset("cover", "方封面", "▧", 0),
        EditorAsset("cover", "黑胶", "◉", 1),
        EditorAsset("cover", "圆封面", "◎", 2),
        EditorAsset("lyric", "歌词", "词", 0, "这一句歌词唱给你听"),
        EditorAsset("lyric", "双语歌词", "译", 1, "这一句歌词唱给你听"),
        EditorAsset("title", "标题", "题", 0, "歌名 · 歌手"),
        EditorAsset("spectrum", "频谱柱", "≋", 0),
        EditorAsset("spectrum", "波形线", "∿", 1),
        EditorAsset("spectrum", "圆点谱", "●", 2)
    ),
    "装饰" to listOf(
        EditorAsset("sticker", "音符", "♪", 0, "♪"),
        EditorAsset("sticker", "星星", "★", 0, "★"),
        EditorAsset("sticker", "爱心", "♥", 0, "♥"),
        EditorAsset("sticker", "水印", "@", 0, "@hANDs_dB"),
        EditorAsset("ring", "圆环", "○", 0),
        EditorAsset("wave", "波浪线", "〜", 0),
        EditorAsset("film", "胶片框", "▦", 0)
    )
)

fun editorKindLabel(kind: String): String = when (kind) {
    "cover" -> "封面"; "lyric" -> "歌词"; "title" -> "标题"; "spectrum" -> "频谱"
    "sticker" -> "贴纸"; "ring" -> "圆环"; "wave" -> "波浪线"; "film" -> "胶片框"
    else -> kind
}

/**
 * Drag canvas for the template editor. Flat pure-black stage, elements drawn
 * in the app's B/W language. Dragging snaps to center guides with a detent
 * haptic; selection pops with a spring. Positions are center fractions.
 */
class EditorCanvasView(ctx: Context, private val dark: Boolean) : View(ctx) {
    private val d = resources.displayMetrics.density
    var elements: MutableList<EditorElement> = mutableListOf()
    var selectedId: String? = null
    var onSelect: ((EditorElement?) -> Unit)? = null
    var onChanged: (() -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var dragEl: EditorElement? = null
    private var dragOffX = 0f; private var dragOffY = 0f
    private var snappedX = false; private var snappedY = false

    fun refresh() = invalidate()

    fun popElement(el: EditorElement) {
        el.animScale = 0.55f
        ValueAnimator.ofFloat(0.55f, 1f).apply {
            duration = 380; interpolator = OvershootInterpolator(1.9f)
            addUpdateListener { el.animScale = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** Half-extents in px for hit-testing / selection box. */
    private fun halfSize(el: EditorElement): Pair<Float, Float> {
        val unit = min(width, height).toFloat().coerceAtLeast(1f)
        val s = el.scale * el.animScale
        return when (el.kind) {
            "cover" -> (unit * 0.20f * s) to (unit * 0.20f * s)
            "lyric" -> (width * 0.30f * s) to (unit * 0.075f * s)
            "title" -> (width * 0.26f * s) to (unit * 0.065f * s)
            "spectrum" -> (width * 0.34f * s) to (unit * 0.07f * s)
            "film" -> (width * 0.42f * s) to (height * 0.42f * s)
            "ring" -> (unit * 0.17f * s) to (unit * 0.17f * s)
            "wave" -> (width * 0.30f * s) to (unit * 0.05f * s)
            else -> (unit * 0.07f * s) to (unit * 0.07f * s) // sticker
        }
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val fg = if (dark) Color.WHITE else Color.rgb(28, 28, 30)
        p.style = Paint.Style.FILL
        p.color = if (dark) Color.rgb(10, 10, 10) else Color.rgb(245, 245, 247)
        cv.drawRoundRect(RectF(0f, 0f, w, h), 20 * d, 20 * d, p)
        // center guides while dragging near them
        if (dragEl != null && (snappedX || snappedY)) {
            p.color = withAlpha(fg, 110)
            if (snappedX) cv.drawRect(w / 2 - 0.75f * d, 8 * d, w / 2 + 0.75f * d, h - 8 * d, p)
            if (snappedY) cv.drawRect(8 * d, h / 2 - 0.75f * d, w - 8 * d, h / 2 + 0.75f * d, p)
        }
        for (el in elements) drawElement(cv, el, fg)
        // selection box
        elements.firstOrNull { it.id == selectedId }?.let { el ->
            val (hw, hh) = halfSize(el)
            val cx = el.x * w; val cy = el.y * h
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * d
            p.color = withAlpha(fg, 200)
            p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(6 * d, 5 * d), 0f)
            cv.drawRoundRect(RectF(cx - hw - 6 * d, cy - hh - 6 * d, cx + hw + 6 * d, cy + hh + 6 * d),
                12 * d, 12 * d, p)
            p.pathEffect = null
            p.style = Paint.Style.FILL; p.color = fg
            cv.drawCircle(cx + hw + 6 * d, cy + hh + 6 * d, 4.5f * d, p)
        }
        p.style = Paint.Style.FILL
    }

    private fun drawElement(cv: Canvas, el: EditorElement, fg: Int) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = el.x * w; val cy = el.y * h
        val (hw, hh) = halfSize(el)
        when (el.kind) {
            "cover" -> {
                if (el.variant == 1) { // vinyl
                    p.style = Paint.Style.FILL; p.color = fg
                    cv.drawCircle(cx, cy, hw, p)
                    p.color = if (dark) Color.rgb(10, 10, 10) else Color.rgb(245, 245, 247)
                    cv.drawCircle(cx, cy, hw * 0.34f, p)
                    p.color = fg; cv.drawCircle(cx, cy, hw * 0.10f, p)
                    p.style = Paint.Style.STROKE; p.strokeWidth = 1.3f * d
                    p.color = withAlpha(fg, 90)
                    cv.drawCircle(cx, cy, hw * 0.66f, p); cv.drawCircle(cx, cy, hw * 0.84f, p)
                } else if (el.variant == 2) { // round cover
                    p.style = Paint.Style.FILL; p.color = withAlpha(fg, 225)
                    cv.drawCircle(cx, cy, hw, p)
                    textP.textSize = hw * 0.8f; textP.color = if (dark) Color.BLACK else Color.WHITE
                    textP.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    cv.drawText("♪", cx, cy - (textP.descent() + textP.ascent()) / 2, textP)
                } else {
                    p.style = Paint.Style.FILL; p.color = withAlpha(fg, 225)
                    cv.drawRoundRect(RectF(cx - hw, cy - hh, cx + hw, cy + hh), 14 * d, 14 * d, p)
                    textP.textSize = hw * 0.8f; textP.color = if (dark) Color.BLACK else Color.WHITE
                    textP.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    cv.drawText("♪", cx, cy - (textP.descent() + textP.ascent()) / 2, textP)
                }
            }
            "title" -> {
                textP.textSize = hh * 1.5f; textP.color = fg
                textP.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                cv.drawText(el.text.ifEmpty { "歌名 · 歌手" }, cx,
                    cy - (textP.descent() + textP.ascent()) / 2, textP)
            }
            "lyric" -> {
                textP.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                textP.textSize = hh * 1.25f; textP.color = fg
                val mainY = if (el.variant == 1) cy - hh * 0.42f else cy
                cv.drawText(el.text.ifEmpty { "这一句歌词唱给你听" }, cx,
                    mainY - (textP.descent() + textP.ascent()) / 2, textP)
                if (el.variant == 1) {
                    textP.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    textP.textSize = hh * 0.85f; textP.color = withAlpha(fg, 150)
                    cv.drawText("this lyric, sung for you", cx,
                        cy + hh * 0.62f - (textP.descent() + textP.ascent()) / 2, textP)
                }
            }
            "spectrum" -> {
                p.style = Paint.Style.FILL; p.color = withAlpha(fg, 215)
                val n = 24; val step = hw * 2 / n; val bw = step * 0.45f
                when (el.variant) {
                    1 -> { // wave line
                        p.style = Paint.Style.STROKE; p.strokeWidth = 2.4f * d
                        p.strokeCap = Paint.Cap.ROUND
                        val path = Path()
                        for (i in 0..48) {
                            val x = cx - hw + hw * 2 * i / 48f
                            val y = cy + sin(i * 0.55f) * hh * 0.8f * (0.4f + 0.6f * abs(sin(i * 0.13f)))
                            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        cv.drawPath(path, p)
                    }
                    2 -> { // dots
                        for (i in 0 until n) {
                            val bh = (0.25f + 0.75f * abs(sin(i * 0.9f))) * hh
                            val x = cx - hw + step * i + step / 2
                            val rows = max(1, (bh / (5.5f * d)).toInt())
                            for (r in 0 until rows)
                                cv.drawCircle(x, cy + hh - r * 5.5f * d, 1.9f * d, p)
                        }
                    }
                    else -> for (i in 0 until n) { // bars
                        val bh = (0.22f + 0.78f * abs(sin(i * 0.85f + 1f))) * hh * 2
                        val x = cx - hw + step * i + (step - bw) / 2
                        cv.drawRoundRect(RectF(x, cy - bh / 2, x + bw, cy + bh / 2), bw / 2, bw / 2, p)
                    }
                }
            }
            "ring" -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f * d
                p.color = withAlpha(fg, 190)
                cv.drawCircle(cx, cy, hw, p)
                cv.drawCircle(cx, cy, hw * 0.72f, p)
            }
            "wave" -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 2.4f * d
                p.strokeCap = Paint.Cap.ROUND; p.color = withAlpha(fg, 200)
                val path = Path()
                for (i in 0..64) {
                    val x = cx - hw + hw * 2 * i / 64f
                    val y = cy + sin(i * 0.42f) * hh * 0.9f
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                cv.drawPath(path, p)
            }
            "film" -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f * d
                p.color = withAlpha(fg, 170)
                cv.drawRoundRect(RectF(cx - hw, cy - hh, cx + hw, cy + hh), 10 * d, 10 * d, p)
                p.style = Paint.Style.FILL; p.color = withAlpha(fg, 170)
                val holes = 9
                for (i in 0 until holes) {
                    val x = cx - hw + hw * 2 * (i + 0.5f) / holes
                    cv.drawRoundRect(RectF(x - 3 * d, cy - hh + 5 * d, x + 3 * d, cy - hh + 11 * d), 2 * d, 2 * d, p)
                    cv.drawRoundRect(RectF(x - 3 * d, cy + hh - 11 * d, x + 3 * d, cy + hh - 5 * d), 2 * d, 2 * d, p)
                }
            }
            else -> { // sticker glyph / watermark text
                val isWatermark = el.text.startsWith("@")
                textP.textSize = if (isWatermark) hh * 0.95f else hh * 1.7f
                textP.color = withAlpha(fg, if (isWatermark) 160 else 235)
                textP.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                cv.drawText(el.text.ifEmpty { "♪" }, cx,
                    cy - (textP.descent() + textP.ascent()) / 2, textP)
            }
        }
        p.style = Paint.Style.FILL
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = elements.asReversed().firstOrNull { el ->
                    val (hw, hh) = halfSize(el)
                    abs(ev.x - el.x * width) <= hw + 10 * d &&
                        abs(ev.y - el.y * height) <= hh + 10 * d
                }
                if (hit != null) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragEl = hit
                    dragOffX = ev.x - hit.x * width
                    dragOffY = ev.y - hit.y * height
                    snappedX = false; snappedY = false
                    if (selectedId != hit.id) {
                        selectedId = hit.id
                        Haptics.selection(context)
                        popElement(hit)
                        onSelect?.invoke(hit)
                    }
                    invalidate()
                    return true
                }
                if (selectedId != null) {
                    selectedId = null; onSelect?.invoke(null); invalidate()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val el = dragEl ?: return true
                var nx = ((ev.x - dragOffX) / width.coerceAtLeast(1)).coerceIn(0.03f, 0.97f)
                var ny = ((ev.y - dragOffY) / height.coerceAtLeast(1)).coerceIn(0.04f, 0.96f)
                val wasX = snappedX; val wasY = snappedY
                snappedX = abs(nx - 0.5f) < 0.016f
                snappedY = abs(ny - 0.5f) < 0.016f
                if (snappedX) nx = 0.5f
                if (snappedY) ny = 0.5f
                if ((snappedX && !wasX) || (snappedY && !wasY)) Haptics.detent(context)
                el.x = nx; el.y = ny
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragEl != null) {
                    dragEl = null; snappedX = false; snappedY = false
                    invalidate(); onChanged?.invoke()
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}
