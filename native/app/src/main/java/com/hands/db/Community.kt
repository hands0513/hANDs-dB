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
 * Honesty contract: there is NO community backend yet. Everything shown is
 * either bundled sample data (marked 示例 in the UI) or the user's own
 * posts / messages / likes persisted on this device only. Nothing is
 * uploaded, nobody else can see it, and the UI says so plainly.
 *
 * [CommunityApi] is the client stub for the future Altare backend: the base
 * URL is configurable in the UI; while it is blank every call fails fast as
 * "not configured" instead of pretending to be online. Once a base URL is
 * set, calls really go out over HTTP to the documented endpoints.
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
                layoutJson = o.optString("layoutJson")
            )
        }
    }
}

data class CommunityReply(val postId: String, val author: String, val text: String, val createdAt: Long, val mine: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("postId", postId); put("author", author); put("text", text)
        put("createdAt", createdAt); put("mine", mine)
    }
    companion object {
        fun fromJson(o: JSONObject) = CommunityReply(
            o.optString("postId"), o.optString("author"), o.optString("text"),
            o.optLong("createdAt"), o.optBoolean("mine"))
    }
}

data class ChatMessage(val id: String, val author: String, val text: String, val createdAt: Long, val mine: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("author", author); put("text", text)
        put("createdAt", createdAt); put("mine", mine)
    }
    companion object {
        fun fromJson(o: JSONObject) = ChatMessage(
            o.optString("id"), o.optString("author"), o.optString("text"),
            o.optLong("createdAt"), o.optBoolean("mine"))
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
    private val prefs = ctx.getSharedPreferences("community_v1", Context.MODE_PRIVATE)

    var nickname: String
        get() = prefs.getString("nickname", "") ?: ""
        set(v) { prefs.edit().putString("nickname", v).apply() }

    var baseUrl: String
        get() = prefs.getString("baseUrl", "") ?: ""
        set(v) { prefs.edit().putString("baseUrl", v.trim().trimEnd('/')).apply() }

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

    fun addPost(post: CommunityPost) {
        val arr = loadArray("userPosts"); arr.put(post.toJson()); saveArray("userPosts", arr)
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

    /** All posts of a kind: user's own (newest first) merged with samples. */
    fun posts(kind: Int): List<CommunityPost> =
        (userPosts().filter { it.kind == kind } + CommunitySeed.posts.filter { it.kind == kind })

    fun allPosts(): List<CommunityPost> = userPosts() + CommunitySeed.posts

    // -- replies ----------------------------------------------------------
    fun replies(postId: String): List<CommunityReply> {
        val arr = loadArray("replies"); val out = mutableListOf<CommunityReply>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("postId") == postId) out.add(CommunityReply.fromJson(o))
        }
        return (CommunitySeed.replies[postId] ?: emptyList()) + out
    }

    fun replyCount(post: CommunityPost): Int = post.seedReplies + replies(post.id).size -
        (CommunitySeed.replies[post.id]?.size ?: 0)

    fun addReply(reply: CommunityReply) {
        val arr = loadArray("replies"); arr.put(reply.toJson()); saveArray("replies", arr)
    }

    // -- chat -------------------------------------------------------------
    fun messages(): List<ChatMessage> {
        val arr = loadArray("messages"); val out = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(ChatMessage.fromJson(it)) }
        return CommunitySeed.messages + out
    }

    fun addMessage(msg: ChatMessage) {
        val arr = loadArray("messages"); arr.put(msg.toJson()); saveArray("messages", arr)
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
    fun health(): JSONObject = request("GET", "/health")
    fun listPosts(kind: Int): JSONObject = request("GET", "/api/posts?kind=$kind")
    fun createPost(post: CommunityPost): JSONObject = request("POST", "/api/posts", post.toJson())
    fun toggleLike(postId: String): JSONObject = request("POST", "/api/posts/$postId/like", JSONObject())
    fun listReplies(postId: String): JSONObject = request("GET", "/api/posts/$postId/replies")
    fun createReply(reply: CommunityReply): JSONObject =
        request("POST", "/api/posts/${reply.postId}/replies", reply.toJson())
    fun listMessages(afterTs: Long = 0): JSONObject = request("GET", "/api/chat?after=$afterTs")
    fun sendMessage(msg: ChatMessage): JSONObject = request("POST", "/api/chat", msg.toJson())
    fun weekly(): JSONObject = request("GET", "/api/weekly")
    // Account: username + password only, no email / phone, ever.
    //   POST {base}/api/auth/register {username, password} -> {token, username}
    //   POST {base}/api/auth/login    {username, password} -> {token, username}
    // Not called while in local mode; the local account below is the stub.
    fun authRegister(username: String, password: String): JSONObject =
        request("POST", "/api/auth/register",
            JSONObject().put("username", username).put("password", password))
    fun authLogin(username: String, password: String): JSONObject =
        request("POST", "/api/auth/login",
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
    private fun hoursAgo(h: Double): Long = System.currentTimeMillis() - (h * 3600_000).toLong()

    val posts: List<CommunityPost> = listOf(
        // ---- 广场 · 模板分享 (kind 0) ----
        CommunityPost(
            id = "seed-t1", kind = 0, author = "夜航船", title = "深夜黑胶 · 只留频谱和一行词",
            body = "大封面太吵的时候用这个：黑胶居中，频谱环绕，翻译开，前奏点开。配慢歌和 city pop 都稳，导出 2K60 不糊。",
            createdAt = hoursAgo(5.0), baseLikes = 342, seedReplies = 18,
            tags = listOf("黑胶", "深夜", "慢歌"), template = 16, spectrumStyle = 7,
            fontFamily = 0, aspect = 0, weeklyDelta = 2),
        CommunityPost(
            id = "seed-t2", kind = 0, author = "momo酱", title = "Brat 绿字墙 ·  hyperpop 专用",
            body = "巨字模板改的：字号拉满、翻译关掉只留原文，频谱用阶梯块。发抖音竖屏版把画幅切 9:16 就行。",
            createdAt = hoursAgo(11.0), baseLikes = 287, seedReplies = 24,
            tags = listOf("hyperpop", "竖屏", "大字"), template = 17, spectrumStyle = 4,
            fontFamily = 5, aspect = 1, showTrans = false, weeklyDelta = 99),
        CommunityPost(
            id = "seed-t3", kind = 0, author = "老唱片行", title = "Apple Music 模糊封面 · 粤语老歌",
            body = "模糊封面 + 宋体 + 双色渐变柱，八九十年代的歌一放就有那味儿了。水印记得改成自己的。",
            createdAt = hoursAgo(26.0), baseLikes = 198, seedReplies = 9,
            tags = listOf("粤语", "怀旧"), template = 12, spectrumStyle = 6,
            fontFamily = 1, aspect = 0, weeklyDelta = -1),
        CommunityPost(
            id = "seed-t4", kind = 0, author = "KAI", title = "圆点星云 · 电子乐呼吸感",
            body = "原创模板里最耐看的一个。圆点频谱 + 前奏点，intro 段落不会空。BPM 120 以上的歌效果最好。",
            createdAt = hoursAgo(49.0), baseLikes = 156, seedReplies = 7,
            tags = listOf("电子", "原创"), template = 28, spectrumStyle = 3,
            fontFamily = 0, aspect = 0, weeklyDelta = 1),
        CommunityPost(
            id = "seed-t5", kind = 0, author = "粉笔灰", title = "粉笔手绘 · 民谣和独立",
            body = "粉笔模板配手写体，歌词像写在黑板上。频谱关掉更干净，只留翻译。",
            createdAt = hoursAgo(74.0), baseLikes = 121, seedReplies = 5,
            tags = listOf("民谣", "手绘"), template = 21, spectrumStyle = 0,
            fontFamily = 4, aspect = 0, showSpectrum = false, weeklyDelta = 0),
        CommunityPost(
            id = "seed-t6", kind = 0, author = "调频员", title = "电台调频 · 深夜电台感拉满",
            body = "调频刻度 + 波形线频谱，配张蔷和迪斯科老歌绝了。导出前把 hook 填一句电台口号。",
            createdAt = hoursAgo(120.0), baseLikes = 264, seedReplies = 13,
            tags = listOf("迪斯科", "电台"), template = 32, spectrumStyle = 2,
            fontFamily = 0, aspect = 0, weeklyDelta = 3),

        // ---- 作品 (kind 1) ----
        CommunityPost(
            id = "seed-w1", kind = 1, author = "夜航船", title = "用黑胶模板剪的深夜版",
            body = "前奏点对齐了鼓点，副歌频谱环刚好转起来。自己看了十遍。",
            createdAt = hoursAgo(8.0), baseLikes = 428, seedReplies = 31,
            tags = listOf("黑胶", "深夜"), template = 16, spectrumStyle = 7,
            songTitle = "Bye Bye Disco", songArtist = "张蔷", weeklyDelta = 1),
        CommunityPost(
            id = "seed-w2", kind = 1, author = "momo酱", title = "竖屏 hyperpop 混剪",
            body = "9:16 导出直接发抖音，字大到不用暂停都能看清歌词。",
            createdAt = hoursAgo(19.0), baseLikes = 356, seedReplies = 22,
            tags = listOf("竖屏", "hyperpop"), template = 17, spectrumStyle = 4, aspect = 1,
            songTitle = "stupid horse", songArtist = "100 gecs", weeklyDelta = 99),
        CommunityPost(
            id = "seed-w3", kind = 1, author = "老唱片行", title = "粤语黄金年代 · 一镜到底",
            body = "模糊封面慢慢推近，宋体歌词一句一句浮出来，老歌就该这么听。",
            createdAt = hoursAgo(38.0), baseLikes = 233, seedReplies = 11,
            tags = listOf("粤语", "怀旧"), template = 12, spectrumStyle = 6, fontFamily = 1,
            songTitle = "千千阙歌", songArtist = "陈慧娴", weeklyDelta = -2),
        CommunityPost(
            id = "seed-w4", kind = 1, author = "KAI", title = "AI MV 实景混剪试作",
            body = "逐句实景图全是真照片，AI 只挑关键词。有一句海边对得特别准。",
            createdAt = hoursAgo(63.0), baseLikes = 189, seedReplies = 16,
            tags = listOf("AI MV", "实景"), template = 0, spectrumStyle = 0,
            songTitle = "海边", songArtist = "（示例）", weeklyDelta = 0),

        // ---- 讨论 (kind 2) ----
        CommunityPost(
            id = "seed-d1", kind = 2, author = "调频员", title = "你们导出都用 2K60 还是 1080p？",
            body = "我发 B 站一直 2K60，文件大但歌词边缘干净。发抖音是不是 1080p 就够了？求实测经验。",
            createdAt = hoursAgo(3.0), baseLikes = 47, seedReplies = 26,
            tags = listOf("导出", "画质")),
        CommunityPost(
            id = "seed-d2", kind = 2, author = "粉笔灰", title = "翻译放原文下面还是上面？",
            body = "日文歌我习惯翻译在下，英文歌反过来。你们呢？有没有一首歌两种排法都试过的。",
            createdAt = hoursAgo(16.0), baseLikes = 38, seedReplies = 19,
            tags = listOf("排版", "翻译")),
        CommunityPost(
            id = "seed-d3", kind = 2, author = "KAI", title = "Whisper 对齐哪档最划算？",
            body = "tiny 快但偶尔串行，base 慢一点稳很多。small 我还没下，值不值得占空间？",
            createdAt = hoursAgo(41.0), baseLikes = 29, seedReplies = 14,
            tags = listOf("对齐", "Whisper")),
        CommunityPost(
            id = "seed-d4", kind = 2, author = "夜航船", title = "前奏点要不要开？",
            body = "长前奏的歌开着不冷场，短前奏反而显得忙。我现在按前奏长度手动切，你们有更省事的办法吗？",
            createdAt = hoursAgo(90.0), baseLikes = 21, seedReplies = 8,
            tags = listOf("前奏", "细节"))
    )

    val replies: Map<String, List<CommunityReply>> = mapOf(
        "seed-t1" to listOf(
            CommunityReply("seed-t1", "KAI", "频谱环配黑胶确实绝，昨晚套了直接导出。", hoursAgo(4.0)),
            CommunityReply("seed-t1", "momo酱", "慢歌 +1，快歌建议换经典柱。", hoursAgo(2.0))),
        "seed-w1" to listOf(
            CommunityReply("seed-w1", "调频员", "张蔷这首就该这么剪，迪斯科魂。", hoursAgo(6.0))),
        "seed-d1" to listOf(
            CommunityReply("seed-d1", "夜航船", "B 站 2K60，抖音 1080p 竖屏，亲测够用。", hoursAgo(2.5)),
            CommunityReply("seed-d1", "KAI", "码率选主流就行，极致文件翻倍画质没差。", hoursAgo(1.0)))
    )

    val messages: List<ChatMessage> = listOf(
        ChatMessage("seed-m1", "夜航船", "有人试过新出的圆点星云吗，电子乐绝配", hoursAgo(2.2)),
        ChatMessage("seed-m2", "momo酱", "试了！前奏点一起跳，氛围拉满", hoursAgo(2.1)),
        ChatMessage("seed-m3", "调频员", "今晚剪张蔷，电台调频模板走起", hoursAgo(1.4)),
        ChatMessage("seed-m4", "老唱片行", "粤语老歌还是模糊封面 + 宋体最对味", hoursAgo(0.7)),
        ChatMessage("seed-m5", "KAI", "周榜第一那个黑胶模板我已经套上了", hoursAgo(0.3))
    )
}

// ---------------------------------------------------------------- views

/** Avatar: flat circle, initial glyph, shade derived from the name. B/W only. */
class AvatarView(ctx: Context, private val name: String, private val dark: Boolean) : View(ctx) {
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
        if (post.layoutJson.isNotEmpty()) { drawCustomLayout(cv, w, h, fg); return }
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
