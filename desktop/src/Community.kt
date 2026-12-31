package com.hands.db.desktop

import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.swing.*
import javax.swing.border.EmptyBorder
import kotlin.concurrent.thread
import kotlin.math.*

/**
 * Community frontend (Android parity): plaza / chatroom / works /
 * discussion / likes / weekly chart. Backend default:
 * https://hands-community.go.altare.global (direct connect). No fake
 * posts/chat/works: only real server data + the user's own, cached in
 * ~/.hands-db-community.json. Flat animated like the rest of the app.
 */

data class CPost(val id: String, val author: String, val text: String,
                 val time: Long, var likes: Int, var liked: Boolean, val tag: String = "",
                 val authorAvatar: String = "")
data class CWork(val id: String, val title: String, val artist: String, val author: String,
                 val template: String, var likes: Int, var liked: Boolean,
                 var plays: Int, var weekLikes: Int)
data class CMsg(val author: String, val text: String, val time: Long, val mine: Boolean = false,
                val authorAvatar: String = "", val id: String = "", val clientId: String = "")
data class CThread(val id: String, val title: String, val author: String, val body: String,
                   val time: Long, var likes: Int, var liked: Boolean,
                   val replies: MutableList<CMsg> = mutableListOf())

data class CAsset(val id: String, val name: String, val kind: String, val desc: String,
                  val applyKey: String, var likes: Int, var liked: Boolean,
                  var collected: Boolean)

private val FAKE_IDS = setOf("p1","p2","p3","p4","p5","p6","w1","w2","w3","w4","w5","w6","w7","t1","t2","t3")
private val FAKE_AUTHORS = setOf("霓虹旅人","深夜电台DJ","磁带收藏家","合成器浪潮")
const val COMMUNITY_DEFAULT_BASE = "https://hands-community.go.altare.global"

class CommunityStore(private val file: File) {
    val posts = mutableListOf<CPost>()
    val works = mutableListOf<CWork>()
    val chat = mutableListOf<CMsg>()
    val threads = mutableListOf<CThread>()
    val assets = mutableListOf<CAsset>()
    // account: username + password only (local salted hash; API stub optional)
    var accountUser: String = ""
    var accountSalt: String = ""
    var accountHash: String = ""
    var loggedInUser: String = ""
    var customId: String = ""
    var avatarBase64: String = "" // tiny JPEG base64, auto-compressed to a few KB
    var clientId: String = "" // stable per-device id stamped on sent chat
    fun ensureClientId(): String {
        if (clientId.isEmpty()) { clientId = java.util.UUID.randomUUID().toString(); save() }
        return clientId
    }
    fun myNames(): Set<String> =
        setOf(customId, loggedInUser, accountUser).filter { it.isNotBlank() }.toSet()
    fun hashPassword(salt: String, password: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest((salt + "|" + password).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
    fun register(username: String, password: String): String {
        if (username.length < 2) return "用户名至少 2 个字符"
        if (password.length < 4) return "密码至少 4 位"
        accountUser = username
        accountSalt = System.nanoTime().toString(16)
        accountHash = hashPassword(accountSalt, password)
        loggedInUser = username
        save()
        return "注册成功，已登录：$username"
    }
    fun login(username: String, password: String): String {
        if (accountUser.isEmpty()) return "还没有账号，先注册（用户名+密码）"
        if (username != accountUser ||
            hashPassword(accountSalt, password) != accountHash) return "用户名或密码不对"
        loggedInUser = username; save()
        return "已登录：$username"
    }
    fun logout() { loggedInUser = ""; save() }

    init { load() }

    fun load() {
        posts.clear(); works.clear(); chat.clear(); threads.clear(); assets.clear()
        if (file.exists()) {
            try {
                val root = Json.parse(file.readText()).asObj()
                root?.get("posts").asArr()?.forEach { it.asObj()?.let { o ->
                    posts.add(CPost(o.optString("id"), o.optString("author"), o.optString("text"),
                        o.optDouble("time").toLong(), o.optDouble("likes").toInt(),
                        o["liked"] as? Boolean ?: false, o.optString("tag")))
                } }
                root?.get("works").asArr()?.forEach { it.asObj()?.let { o ->
                    works.add(CWork(o.optString("id"), o.optString("title"), o.optString("artist"),
                        o.optString("author"), o.optString("template"),
                        o.optDouble("likes").toInt(), o["liked"] as? Boolean ?: false,
                        o.optDouble("plays").toInt(), o.optDouble("weekLikes").toInt()))
                } }
                root?.get("chat").asArr()?.forEach { it.asObj()?.let { o ->
                    chat.add(CMsg(o.optString("author"), o.optString("text"),
                        o.optDouble("time").toLong(), o["mine"] as? Boolean ?: false,
                        o.optString("authorAvatar"), o.optString("id"), o.optString("clientId")))
                } }
                root?.get("threads").asArr()?.forEach { it.asObj()?.let { o ->
                    val th = CThread(o.optString("id"), o.optString("title"), o.optString("author"),
                        o.optString("body"), o.optDouble("time").toLong(),
                        o.optDouble("likes").toInt(), o["liked"] as? Boolean ?: false)
                    o.get("replies").asArr()?.forEach { r -> r.asObj()?.let { ro ->
                        th.replies.add(CMsg(ro.optString("author"), ro.optString("text"),
                            ro.optDouble("time").toLong(), ro["mine"] as? Boolean ?: false))
                    } }
                    threads.add(th)
                } }
                root?.get("assets").asArr()?.forEach { it.asObj()?.let { o ->
                    assets.add(CAsset(o.optString("id"), o.optString("name"), o.optString("kind"),
                        o.optString("desc"), o.optString("applyKey"),
                        o.optDouble("likes").toInt(), o["liked"] as? Boolean ?: false,
                        o["collected"] as? Boolean ?: false))
                } }
                root?.get("account").asObj()?.let { o ->
                    accountUser = o.optString("user"); accountSalt = o.optString("salt")
                    accountHash = o.optString("hash"); loggedInUser = o.optString("loggedIn")
                    customId = o.optString("customId"); avatarBase64 = o.optString("avatarBase64")
                    clientId = o.optString("clientId")
                }
                // clear bundled fake data from older versions
                posts.removeAll { it.id in FAKE_IDS }; works.removeAll { it.id in FAKE_IDS }
                threads.removeAll { it.id in FAKE_IDS }
                chat.removeAll { it.author in FAKE_AUTHORS && !it.mine }
                // dedupe left/right copies of the same message + own = mine
                val seenChat = mutableListOf<CMsg>()
                for (m in chat) {
                    val dup = seenChat.any { s ->
                        (m.id.isNotEmpty() && s.id == m.id) ||
                        (m.clientId.isNotEmpty() && s.clientId == m.clientId) ||
                        (s.author == m.author && s.text == m.text &&
                            kotlin.math.abs(s.time - m.time) <= 300_000)
                    }
                    if (!dup) seenChat.add(m.copy(mine =
                        (m.clientId.isNotEmpty() && m.clientId == clientId) ||
                        m.author in myNames() || m.mine && m.author in myNames()))
                }
                chat.clear(); chat.addAll(seenChat)
                if (assets.isEmpty()) seedAssets()
                return
            } catch (_: Exception) { /* empty start, no fake data */ }
        }
        seedAssets(); save()
    }

    fun clearLocal() { posts.clear(); works.clear(); chat.clear(); threads.clear(); save() }

    private fun seedAssets() {
        assets.clear()
        assets.addAll(listOf(
            CAsset("a1", "波形舞台", "模板", "聚光灯 + 大频谱 + 地面倒影", "template:27", 0, false, true),
            CAsset("a2", "圆点星云", "模板", "星云圆点绕封面核心", "template:28", 0, false, false),
            CAsset("a3", "镜像剧场", "模板", "幕布 + 左右镜像频谱", "template:29", 0, false, false),
            CAsset("a4", "极光幕", "模板", "极光丝带 + 星空月亮", "template:30", 0, false, true),
            CAsset("a5", "拍立得", "模板", "白边相纸 + 手写标题", "template:31", 0, false, false),
            CAsset("a6", "电台调频", "模板", "FM 刻度盘针随进度走", "template:32", 0, false, false),
            CAsset("a7", "霓虹线频谱", "频谱", "发光波形线，电子乐绝配", "spectrum:5", 0, false, false),
            CAsset("a8", "环形波点频谱", "频谱", "波点环绕黑胶", "spectrum:7", 0, false, false),
            CAsset("a9", "双色渐变柱", "频谱", "封面双色渐变柱", "spectrum:6", 0, false, false),
            CAsset("a10", "宋体歌词", "字体", "衬线优雅，抒情歌", "font:1", 0, false, false),
            CAsset("a11", "手写歌词", "字体", "手写感标题歌词", "font:4", 0, false, false),
            CAsset("a12", "模糊转场", "转场", "AI MV 逐句模糊揭示", "transition:5", 0, false, false),
            CAsset("a13", "滑动转场", "转场", "AI MV 整幅滑入", "transition:4", 0, false, false)))
    }
    private fun seed() { // fake community data cleared
        posts.clear(); works.clear(); chat.clear(); threads.clear()
        if (assets.isEmpty()) seedAssets()
    }

    fun save() {
        fun q(s: String) = "\"${jsonEsc(s)}\""
        val sb = StringBuilder("{\n\"posts\": [")
        sb.append(posts.joinToString(",") {
            "{\"id\":${q(it.id)},\"author\":${q(it.author)},\"text\":${q(it.text)}," +
                "\"time\":${it.time},\"likes\":${it.likes},\"liked\":${it.liked},\"tag\":${q(it.tag)}}"
        })
        sb.append("],\n\"works\": [")
        sb.append(works.joinToString(",") {
            "{\"id\":${q(it.id)},\"title\":${q(it.title)},\"artist\":${q(it.artist)}," +
                "\"author\":${q(it.author)},\"template\":${q(it.template)},\"likes\":${it.likes}," +
                "\"liked\":${it.liked},\"plays\":${it.plays},\"weekLikes\":${it.weekLikes}}"
        })
        sb.append("],\n\"chat\": [")
        sb.append(chat.takeLast(200).joinToString(",") {
            "{\"author\":${q(it.author)},\"text\":${q(it.text)},\"time\":${it.time},\"mine\":${it.mine},\"id\":${q(it.id)},\"clientId\":${q(it.clientId)},\"authorAvatar\":${q(it.authorAvatar)}}"
        })
        sb.append("],\n\"threads\": [")
        sb.append(threads.joinToString(",") { th ->
            "{\"id\":${q(th.id)},\"title\":${q(th.title)},\"author\":${q(th.author)}," +
                "\"body\":${q(th.body)},\"time\":${th.time},\"likes\":${th.likes},\"liked\":${th.liked}," +
                "\"replies\":[${th.replies.joinToString(",") { r ->
                    "{\"author\":${q(r.author)},\"text\":${q(r.text)},\"time\":${r.time},\"mine\":${r.mine}}"
                }}]}"
        })
        sb.append("],\n\"assets\": [")
        sb.append(assets.joinToString(",") {
            "{\"id\":${q(it.id)},\"name\":${q(it.name)},\"kind\":${q(it.kind)}," +
                "\"desc\":${q(it.desc)},\"applyKey\":${q(it.applyKey)},\"likes\":${it.likes}," +
                "\"liked\":${it.liked},\"collected\":${it.collected}}"
        })
        sb.append("],\n\"account\": {\"user\":${q(accountUser)},\"salt\":${q(accountSalt)}," +
            "\"hash\":${q(accountHash)},\"loggedIn\":${q(loggedInUser)},\"customId\":${q(customId)},\"avatarBase64\":${q(avatarBase64)},\"clientId\":${q(clientId)}}")
        sb.append("\n}")
        try { file.writeText(sb.toString()) } catch (_: Exception) {}
    }
}

/** API stub: health + feed sync against a configurable base URL.
 *  Any failure means offline local mode (clearly badged in the UI). */
object CommunityApi {
    fun test(base: String): String {
        if (base.isBlank()) return "云端未连接"
        val conn = URL(base.trimEnd('/') + "/api/health")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 3000; conn.readTimeout = 3000
        conn.setRequestProperty("User-Agent", "hANDs-dB-desktop")
        val code = conn.responseCode
        if (code !in 200..299) error("服务器返回 $code")
        return "☁ 已连接"
    }
    /** Username+password only account against the stub API. */
    fun account(base: String, action: String, username: String, password: String): String {
        val conn = URL(base.trimEnd('/') + "/api/" + action)
            .openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 4000; conn.readTimeout = 4000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.doOutput = true
        val body = "{\"username\":\"${jsonEsc(username)}\",\"password\":\"${jsonEsc(password)}\"}"
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) error("服务器返回 $code")
        return "服务器账号已${if (action == "register") "注册" else "登录"}：$username"
    }
    /** Pull real plaza/works/chat from the backend; returns added count. */
    fun syncFeed(base: String, store: CommunityStore): Int {
        if (base.isBlank()) return 0
        var added = 0
        fun arr(path: String): List<Map<String, Any?>> {
            val text = httpText(base.trimEnd('/') + path, 5000)
            val parsed = Json.parse(text)
            return (parsed.asArr() ?: parsed.asObj()?.get("posts").asArr()
                ?: parsed.asObj()?.get("messages").asArr() ?: emptyList())
                .mapNotNull { it.asObj() }
        }
        for (o in arr("/api/templates")) {
            val id = o.optString("id"); if (id.isEmpty()) continue
            if (store.posts.any { it.id == id }) continue
            store.posts.add(0, CPost(id,
                o.optString("author").ifEmpty { o.optString("username").ifEmpty { "社区用户" } },
                listOf(o.optString("title"), o.optString("body").ifEmpty { o.optString("text") })
                    .filter { it.isNotBlank() }.joinToString(" · "),
                o.optDouble("createdAt").toLong().takeIf { it > 0 }
                    ?: (o.optDouble("ts") * 1000).toLong(),
                o.optDouble("likes").toInt(), false, "模板", o.optString("authorAvatar"))); added++
        }
        for (o in arr("/api/works")) {
            val id = o.optString("id"); if (id.isEmpty()) continue
            if (store.works.any { it.id == id }) continue
            store.works.add(0, CWork(id, o.optString("title").ifEmpty { o.optString("songTitle").ifEmpty { "作品" } },
                o.optString("songArtist"), o.optString("author").ifEmpty { "社区用户" },
                o.optString("template"), o.optDouble("likes").toInt(), false, 0,
                o.optDouble("likes").toInt())); added++
        }
        try {
            for (o in arr("/api/discussions")) {
                val id = o.optString("id"); if (id.isEmpty()) continue
                if (store.threads.any { it.id == id }) continue
                store.threads.add(0, CThread(id, o.optString("title"),
                    o.optString("author").ifEmpty { "社区用户" }, o.optString("body"),
                    o.optDouble("createdAt").toLong().takeIf { it > 0 }
                        ?: (o.optDouble("ts") * 1000).toLong(),
                    o.optDouble("likes").toInt(), false)); added++
            }
        } catch (_: Exception) {}
        val msgs = arr("/api/chat/messages").map { o ->
            val author = o.optString("author").ifEmpty { o.optString("username").ifEmpty { "社区用户" } }
            val cid = o.optString("clientId").ifEmpty { o.optString("clientMsgId") }
            CMsg(author,
                o.optString("text").ifEmpty { o.optString("body") },
                o.optDouble("createdAt").toLong().takeIf { it > 0 }
                    ?: (o.optDouble("ts") * 1000).toLong(),
                // own = stamped clientId or my name; never trust echoed "mine"
                (cid.isNotEmpty() && cid == store.clientId) || author in store.myNames(),
                o.optString("authorAvatar"), o.optString("id"), cid)
        }
        for (m in msgs) {
            val idx = store.chat.indexOfFirst { s ->
                (m.id.isNotEmpty() && s.id == m.id) ||
                (m.clientId.isNotEmpty() && (s.clientId == m.clientId || s.id == m.clientId)) ||
                (s.author == m.author && s.text == m.text &&
                    kotlin.math.abs(s.time - m.time) <= 300_000)
            }
            if (idx >= 0) {
                // replace local copy with server copy (keeps one, right side)
                if (store.chat[idx].id != m.id) store.chat[idx] = m
            } else { store.chat.add(m); added++ }
        }
        store.chat.sortBy { it.time }
        if (added > 0) store.save()
        return added
    }
    fun push(base: String, path: String, jsonBody: String) {
        if (base.isBlank()) return
        thread { try {
            val conn = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"; conn.connectTimeout = 4000; conn.readTimeout = 4000
            conn.setRequestProperty("Content-Type", "application/json"); conn.doOutput = true
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            conn.responseCode
        } catch (_: Exception) {} }
    }
}

private fun relTime(t: Long): String {
    val diff = System.currentTimeMillis() - t
    return when {
        diff < 60_000 -> "刚刚"
        diff < 3600_000 -> "${diff / 60_000} 分钟前"
        diff < 86400_000 -> "${diff / 3600_000} 小时前"
        else -> "${diff / 86400_000} 天前"
    }
}
private fun hueColor(seed: String, sat: Float = 0.62f, bri: Float = 0.72f): Color =
    Color.getHSBColor((abs(seed.hashCode()) % 360) / 360f, sat, bri)

/** Auto-compress avatar to a few KB: center-crop, 128px, JPEG quality
 *  stepped down (then 96/64px) until <= 6KB. Returns base64. */
fun compressAvatarBase64(src: java.awt.image.BufferedImage): String {
    val side = minOf(src.width, src.height)
    val cropped = src.getSubimage((src.width - side) / 2, (src.height - side) / 2, side, side)
    for (px in listOf(128, 96, 64, 48)) {
        val scaled = java.awt.image.BufferedImage(px, px, java.awt.image.BufferedImage.TYPE_INT_RGB)
        scaled.createGraphics().apply {
            setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(cropped, 0, 0, px, px, null); dispose()
        }
        for (q in listOf(0.82f, 0.70f, 0.58f, 0.46f, 0.34f, 0.24f)) {
            val out = java.io.ByteArrayOutputStream()
            val writer = javax.imageio.ImageIO.getImageWritersByFormatName("jpg").next()
            val param = writer.defaultWriteParam.apply {
                compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT
                compressionQuality = q
            }
            javax.imageio.ImageIO.createImageOutputStream(out).use { ios ->
                writer.output = ios
                writer.write(null, javax.imageio.IIOImage(scaled, null, null), param)
            }
            writer.dispose()
            if (out.size() <= 6144)
                return java.util.Base64.getEncoder().encodeToString(out.toByteArray())
        }
    }
    return ""
}
fun decodeAvatarBase64(b64: String): java.awt.image.BufferedImage? = try {
    if (b64.isEmpty()) null
    else javax.imageio.ImageIO.read(java.util.Base64.getDecoder().decode(b64).inputStream())
} catch (_: Exception) { null }

/** Round avatar: uploaded image if present, else author's first character. */
private class Avatar(name: String, size: Int = 40, avatarBase64: String = "") : JComponent() {
    private val avatarImg = decodeAvatarBase64(avatarBase64)
    private val ch = name.firstOrNull()?.toString() ?: "?"
    private val col = hueColor(name)
    init { preferredSize = Dimension(size, size); minimumSize = Dimension(size, size); isOpaque = false }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        val img = avatarImg
        if (img != null) {
            val clip = g2.clip
            g2.clip = java.awt.geom.Ellipse2D.Float(0f, 0f, width.toFloat(), height.toFloat())
            g2.drawImage(img, 0, 0, width, height, null); g2.clip = clip; return
        }
        g2.color = col; g2.fillOval(0, 0, width, height)
        g2.color = Color.WHITE; g2.font = uiFont(width * 0.42f, true)
        val fm = g2.fontMetrics
        g2.drawString(ch, (width - fm.stringWidth(ch)) / 2, height / 2 + fm.ascent / 2 - 2)
    }
}

/** Animated like button: heart pops (overshoot) and count rolls in place. */
private class LikeButton(likedIn: Boolean, countIn: Int,
                         private val onToggle: (Boolean) -> Int) : JComponent() {
    private var liked = likedIn
    private var count = countIn
    private var pop = 1f
    private var anim: Anim? = null
    init {
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        preferredSize = Dimension(86, 34); maximumSize = Dimension(86, 34)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                liked = !liked
                count = onToggle(liked)
                anim?.cancel()
                anim = Anim(340, ::easeOvershoot) { f ->
                    pop = 1f + 0.55f * sin(f * PI).toFloat(); repaint()
                }
                repaint()
            }
        })
    }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 17f,
            if (liked) Pal.rose else Pal.inset)
        g2.color = if (liked) Color.WHITE else Pal.muted
        g2.font = uiFont(15f * pop, true)
        g2.drawString(if (liked) "♥" else "♡", 14, height / 2 + 6)
        g2.font = uiFont(13f, true)
        g2.drawString(count.toString(), 40, height / 2 + 5)
    }
}

val communitySections = listOf("广场", "聊天室", "作品", "讨论", "点赞", "周榜", "素材库")

fun App.communityStore(): CommunityStore {
    var store = communityStoreRef
    if (store == null) {
        store = CommunityStore(File(System.getProperty("user.home"), ".hands-db-community.json"))
        communityStoreRef = store
        // direct-connect default backend: pull real data once, refresh in place
        thread {
            // auto-sync on open, then every 15s; no dialog, refresh in place
            while (true) {
                try {
                    CommunityApi.test(communityApiBase)
                    val added = CommunityApi.syncFeed(communityApiBase, store)
                    val wasOnline = communityOnline
                    communityOnline = true
                    if (added > 0 || !wasOnline) SwingUtilities.invokeLater {
                        val focus = java.awt.KeyboardFocusManager
                            .getCurrentKeyboardFocusManager().focusOwner
                        if (tab == 4 && focus !is javax.swing.text.JTextComponent)
                            refreshCommunity()
                    }
                } catch (_: Exception) { communityOnline = false }
                Thread.sleep(15_000)
            }
        }
    }
    return store
}

fun App.currentUser(): String =
    communityStore().customId.ifEmpty { communityStore().loggedInUser.ifEmpty { "hands" } }

fun App.refreshCommunity() {
    if (tab != 4) return
    // In place: keep the scroll position, never flash back to the top.
    val old = if (centerHost.componentCount > 0) centerHost.getComponent(0) as? JScrollPane else null
    val y = old?.viewport?.viewPosition?.y ?: 0
    val scroll = scrollOf(buildCommunityCenter())
    scroll.viewport.background = Pal.bg
    centerHost.removeAll()
    centerHost.add(scroll, BorderLayout.CENTER)
    centerHost.revalidate(); centerHost.repaint()
    SwingUtilities.invokeLater {
        val maxY = max(0, scroll.viewport.view.height - scroll.viewport.height)
        scroll.viewport.viewPosition = Point(0, y.coerceIn(0, maxY))
    }
}

private fun App.offlineBadge(): JComponent {
    val online = communityOnline
    val text = if (online) "● ☁ 已连接" else "☁ 未连接"
    return object : JComponent() {
        init { preferredSize = Dimension(300, 30); maximumSize = Dimension(Int.MAX_VALUE, 30); isOpaque = false }
        override fun paintComponent(g: Graphics) {
            val g2 = g as Graphics2D; g2.aa()
            g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 15f,
                if (online) Color(24, 68, 44) else Pal.inset)
            g2.font = uiFont(12.5f, true)
            g2.color = if (online) Color(120, 230, 160) else Pal.muted
            val fm = g2.fontMetrics
            g2.drawString(text, (width - fm.stringWidth(text)) / 2, height / 2 + fm.ascent / 2 - 1)
        }
    }
}

private fun App.postCard(post: CPost): JPanel {
    val store = communityStore()
    val card = CardPanel()
    val head = JPanel(BorderLayout(10, 0)).apply { isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT }
    head.add(Avatar(post.author, 40, post.authorAvatar), BorderLayout.WEST)
    head.add(colOf(
        flatLabel(post.author, 15f, true),
        flatLabel("${relTime(post.time)}${if (post.tag.isNotEmpty()) " · #${post.tag}" else ""}",
            12f, false, true)), BorderLayout.CENTER)
    card.add(head); card.gap(8)
    card.add(wrapLabel(post.text, 14.5f, muted = false)); card.gap(8)
    card.add(rowOf(LikeButton(post.liked, post.likes) { liked ->
        post.liked = liked; post.likes += if (liked) 1 else -1; store.save(); post.likes
    }, SmallButton("评论") {
        communitySection = 3; status("去讨论区聊聊这条动态"); refreshCommunity()
    }))
    return card
}

private fun App.workCard(work: CWork, rank: Int = -1): JPanel {
    val store = communityStore()
    val card = CardPanel()
    val cover = object : JComponent() {
        init {
            preferredSize = Dimension(120, 120); minimumSize = Dimension(120, 120); isOpaque = false
        }
        override fun paintComponent(g: Graphics) {
            val g2 = g as Graphics2D; g2.aa()
            val clip = g2.clip
            g2.clip = RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), 18f, 18f)
            g2.paint = GradientPaint(0f, 0f, hueColor(work.title + work.artist),
                width.toFloat(), height.toFloat(), hueColor(work.author, 0.7f, 0.45f))
            g2.fillRect(0, 0, width, height)
            g2.color = Color(255, 255, 255, 200)
            g2.font = uiFont(30f, true)
            g2.drawString("♪", 14, 44)
            g2.clip = clip
        }
    }
    val row = JPanel(BorderLayout(14, 0)).apply { isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT }
    row.add(cover, BorderLayout.WEST)
    val texts = colOf(
        flatLabel((if (rank > 0) "#$rank " else "") + work.title, 17f, true),
        flatLabel("${work.artist} · by ${work.author}", 13f, false, true),
        flatLabel("模板 ${work.template} · ▶ ${work.plays} · 本周 ♥ ${work.weekLikes}", 12.5f, false, true))
    texts.add(Box.createVerticalStrut(8))
    texts.add(rowOf(LikeButton(work.liked, work.likes) { liked ->
        work.liked = liked
        work.likes += if (liked) 1 else -1
        work.weekLikes += if (liked) 1 else -1
        store.save(); work.likes
    }, SmallButton("用这个模板") {
        val tpl = templateCats.flatMap { it.second }.firstOrNull { it.second == work.template }
        if (tpl != null) {
            style = style.copy(template = tpl.third); saveProps()
            switchTab(0); transitionPreview(); status("模板：${work.template}，生成你的版本")
        } else status("模板 ${work.template} 不在本地目录")
    }))
    row.add(texts, BorderLayout.CENTER)
    card.add(row)
    return card
}

private val dailyChallenges = listOf(
    "下雨天一个人听的歌", "凌晨三点的歌", "夏天骑车吹风的歌", "开口第一句就抓人的歌",
    "老歌新听", "迪斯科复兴之夜", "失恋但要跳舞的歌", "城市夜景配乐",
    "一首歌讲一个故事", "副歌必须大合唱", "冷门小众宝藏", "电影片尾曲气质",
    "起床第一首提神歌", "只用黑白画面剪一首")

/** 今日挑战 + 灵感骰子 (same as Android): daily theme + random combo. */
private fun App.commFunCard(): JPanel {
    val card = CardPanel()
    val day = java.time.LocalDate.now().toEpochDay()
    card.add(flatLabel("🎯 今日挑战", 16f, true)); card.gap(4)
    card.add(wrapLabel("今天的主题：${dailyChallenges[(day % dailyChallenges.size).toInt()]}。" +
        "做一支发到作品墙，看看谁的选曲最对味。", 13.5f, muted = false))
    card.gap(10)
    card.add(flatLabel("🎲 灵感骰子", 16f, true)); card.gap(4)
    val diceLabel = wrapLabel("不知道用什么模板？摇一下，模板/频谱/字体/画幅随机组合。", 13.5f, muted = false)
    card.add(diceLabel); card.gap(8)
    var dice: IntArray? = null
    val tplFlat = templateCats.flatMap { it.second }
    val fontFlat = fontCats.firstOrNull { it.first == "中文" }?.second ?: emptyList()
    card.add(rowOf(
        SmallButton("🎲 摇一下") {
            val rnd = java.util.Random()
            var ticks = 0
            val timer = Timer(60, null)
            timer.addActionListener {
                ticks++
                val t = tplFlat[rnd.nextInt(tplFlat.size)]
                val sp = spectrumStyles[rnd.nextInt(spectrumStyles.size)]
                val ft = if (fontFlat.isEmpty()) null else fontFlat[rnd.nextInt(fontFlat.size)]
                val asp = rnd.nextInt(3)
                dice = intArrayOf(t.third, spectrumStyles.indexOf(sp), ft?.id ?: 0, asp)
                diceLabel.text = "<html>模板 ${t.second} · 频谱 ${sp.second} · 字体 ${ft?.label ?: "黑体"} · " +
                    "${listOf("16:9", "9:16", "1:1", "安全 9:16")[asp.coerceIn(0,3)]}</html>"
                if (ticks >= 9) timer.stop() else timer.delay = 60 + ticks * 25
            }
            timer.start()
        },
        SmallButton("应用去生成") {
            val d = dice
            if (d == null) status("先摇一下骰子")
            else {
                style = style.copy(template = d[0], spectrumStyle = d[1],
                    fontFamily = d[2], aspect = d[3], vertical = d[3] == 1 || d[3] == 3)
                saveProps(); switchTab(0); transitionPreview()
                status("已应用骰子组合，去生成页粘链接")
            }
        }))
    return card
}

/** Official template-market card (handsdb-template/1, same definition the
 *  plaza backend + hotupdate.json carry): 深蓝夜幕 pinned at plaza top,
 *  drawn preview + one-tap apply. Future market templates reuse this. */
private fun App.officialMarketCard(): JPanel {
    val card = CardPanel()
    val preview = object : JComponent() {
        init { preferredSize = Dimension(640, 190); maximumSize = Dimension(Int.MAX_VALUE, 190)
               alignmentX = Component.LEFT_ALIGNMENT }
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val w = width.toFloat(); val h = height.toFloat()
            g2.paint = GradientPaint(0f, 0f, Color(10, 20, 40), 0f, h, Color(2, 4, 10))
            g2.fillRoundRect(0, 0, width, height, 24, 24)
            val cx = w * 0.795f; val cy = h * 0.435f; val r = h * 0.205f
            g2.paint = RadialGradientPaint(cx, cy, r * 2.4f, floatArrayOf(0f, 1f),
                arrayOf(Color(64, 120, 210, 110), Color(64, 120, 210, 0)))
            g2.fillOval((cx - r * 2.4f).toInt(), (cy - r * 2.4f).toInt(), (r * 4.8f).toInt(), (r * 4.8f).toInt())
            g2.color = Color(16, 32, 64)
            g2.fillOval((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt())
            g2.color = Color(130, 170, 225, 200); g2.stroke = BasicStroke(1.2f)
            g2.drawOval((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt())
            g2.color = Color(190, 212, 242); g2.fillOval((cx - 2).toInt(), (cy - 2).toInt(), 4, 4)
            fun tracked(text: String, x: Float, y: Float, size: Float, color: Color, bold: Boolean, tracking: Float) {
                g2.font = Font("SansSerif", if (bold) Font.BOLD else Font.PLAIN, size.toInt())
                g2.color = color
                var xx = x
                for (ch in text) { g2.drawString(ch.toString(), xx, y)
                    xx += g2.fontMetrics.stringWidth(ch.toString()) + size * tracking }
            }
            tracked("ARTIST · 3:34", w * 0.055f, h * 0.36f, h * 0.055f, Color(157, 184, 220), false, 0.32f)
            tracked("SLOW MOTION", w * 0.055f, h * 0.54f, h * 0.15f, Color.WHITE, true, 0.04f)
            tracked("Hold on to the feeling", w * 0.055f, h * 0.72f, h * 0.07f, Color(230, 238, 250, 220), false, 0f)
            g2.color = Color(110, 150, 204, 200); g2.stroke = BasicStroke(1.4f)
            var px = w * 0.055f; var py = h * 0.815f
            for (i in 1..40) {
                val x = w * 0.055f + w * 0.44f * i / 40f
                val y = h * 0.815f + sin(i * 0.7f) * h * 0.012f
                g2.drawLine(px.toInt(), py.toInt(), x.toInt(), y.toInt()); px = x; py = y
            }
            tracked("ARTIST · ALBUM · TITLE", w * 0.055f, h * 0.94f, h * 0.05f, Color(120, 144, 178), false, 0.32f)
            tracked("03 / 05", w * 0.88f, h * 0.94f, h * 0.05f, Color(120, 144, 178), false, 0.32f)
            g2.dispose()
        }
    }
    card.add(preview); card.gap(12)
    card.add(flatLabel("hANDs#dB 官方 · 模板市场置顶", 12.5f, false, true)); card.gap(4)
    card.add(flatLabel("深蓝夜幕", 17.5f, true)); card.gap(4)
    card.add(wrapLabel("深海军蓝夜幕 + 右侧蓝辉光圆封面，左上小标签、超大写标题，歌词克制居下，细线频谱，底部小字 + 页码。适合慢歌、夜晚、氛围感英文歌。", 14f, muted = false)); card.gap(6)
    card.add(wrapLabel("官方 · 深蓝 · 极简 · 氛围感 · 16:9（9:16/1:1 自动适配）", 12.5f)); card.gap(10)
    card.add(rowOf(SmallButton("应用模板") {
        style = style.copy(template = 34, spectrumStyle = 1, aspect = 0, vertical = false,
            showTrans = true, showSpectrum = true, showIntroDots = false)
        saveProps(); switchTab(0); transitionPreview()
        status("已应用「深蓝夜幕」，去生成页看预览")
    }))
    return card
}


private fun App.officialSeaCard(): JPanel {
    val card = CardPanel()
    card.add(flatLabel("hANDs#dB 官方 · 模板市场置顶", 12.5f, false, true)); card.gap(4)
    card.add(flatLabel("夜海 dB", 17.5f, true)); card.gap(4)
    card.add(wrapLabel("全自动风格模板：程序化夜海/满月/星空/纸船涟漪背景按歌词意境与曲风能量演化，左上歌名、右上 BPM、右侧计数随拍跳变、中文大字幕卡点高亮、底部三组分频 dB HUD + 波形段落线。AI MV 页一键全自动生成就是它。", 14f, muted = false)); card.gap(6)
    card.add(wrapLabel("官方 · 夜海 · phonk · 全自动 · 16:9", 12.5f)); card.gap(10)
    card.add(rowOf(SmallButton("应用模板") {
        style = style.copy(template = 35, spectrumStyle = 2, aspect = 0, vertical = false,
            showTrans = true, showSpectrum = true, showIntroDots = false)
        saveProps(); switchTab(0); transitionPreview()
        status("已应用「夜海 dB」，去生成页看预览")
    }))
    return card
}


private fun App.officialPurpleCard(): JPanel {
    val card = CardPanel()
    card.add(flatLabel("hANDs#dB 官方 · 模板市场置顶", 12.5f, false, true)); card.gap(4)
    card.add(flatLabel("紫夜卡片", 17.5f, true)); card.gap(4)
    card.add(wrapLabel("片头：紫色模糊噪点 + 中央方形封面卡 + BPM + 大写粗体歌名；3 秒切骨架版式，背景单卡/网格墙亮行/叠卡三态，右侧底鼓计数、结构解说字幕、dB HUD + 段落时间线。封面自动分析选效，浅色像素封面自动切浅底针脚扩散。", 14f, muted = false)); card.gap(6)
    card.add(wrapLabel("官方 · 片头 · 封面卡 · phonk · 16:9", 12.5f)); card.gap(10)
    card.add(rowOf(SmallButton("应用模板") {
        style = style.copy(template = 36, aspect = 0, vertical = false,
            showTrans = true, showSpectrum = true, showIntroDots = false)
        saveProps(); switchTab(0); transitionPreview()
        status("已应用「紫夜卡片」，去生成页看预览（片头在 0-3 秒）")
    }))
    return card
}

fun App.buildCommunityCenter(): JComponent {
    val store = communityStore()
    val col = ScrollablePanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS); background = Pal.bg
        border = EmptyBorder(16, 22, 24, 22)
    }
    col.add(Segmented(communitySections, communitySection) { i ->
        communitySection = i; communityThreadId = null; refreshCommunity()
    })
    col.add(Box.createVerticalStrut(10))
    col.add(offlineBadge())
    col.add(Box.createVerticalStrut(14))
    when (communitySection) {
        0 -> { // 广场
            col.add(officialPurpleCard()); col.add(Box.createVerticalStrut(12))
            col.add(officialSeaCard()); col.add(Box.createVerticalStrut(12))
            col.add(officialMarketCard()); col.add(Box.createVerticalStrut(12))
            col.add(commFunCard()); col.add(Box.createVerticalStrut(12))
            if (store.posts.isEmpty()) col.add(wrapLabel("广场还空着，去右边发第一条动态。"))
            for (post in store.posts) { col.add(postCard(post)); col.add(Box.createVerticalStrut(12)) }
        }
        1 -> { // 聊天室：定高聊天框，内部滚动，不无限扩张整页
            col.add(wrapLabel("社区聊天室 · 服务器同步（只显示最近 120 条）", 13f))
            col.add(Box.createVerticalStrut(10))
            val chatCol = ScrollablePanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS); background = Pal.card
                border = EmptyBorder(14, 16, 14, 16)
            }
            if (store.chat.isEmpty())
                chatCol.add(wrapLabel("还没有人说话，右边输入框发第一条。"))
            for (msg in store.chat.takeLast(120)) {
                val mine = msg.mine || msg.author in store.myNames() ||
                    (msg.clientId.isNotEmpty() && msg.clientId == store.clientId)
                val card = CardPanel()
                val head = JPanel(BorderLayout(10, 0)).apply {
                    isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                }
                head.add(Avatar(msg.author, 34, msg.authorAvatar), BorderLayout.WEST)
                head.add(colOf(
                    flatLabel(if (msg.mine) "我" else msg.author, 14f, true),
                    flatLabel(relTime(msg.time), 11.5f, false, true)), BorderLayout.CENTER)
                card.add(head); card.gap(6)
                // Bubble width follows the message: measure the text, cap at
                // 420px and wrap beyond that; short messages stay narrow
                // instead of the old fixed 380px label width.
                val fm = card.getFontMetrics(uiFont(14.5f))
                val textW = msg.text.lines().maxOfOrNull { fm.stringWidth(it) } ?: 0
                val bubbleW = textW.coerceIn(48, 420)
                val esc = msg.text.replace("&", "&amp;").replace("<", "&lt;")
                    .replace(">", "&gt;").replace("\n", "<br>")
                card.add(JLabel("<html><body style='width:${bubbleW}px'>$esc</body></html>").apply {
                    font = uiFont(14.5f); foreground = Pal.text
                    alignmentX = Component.LEFT_ALIGNMENT
                })
                card.maximumSize = Dimension(bubbleW + 40, card.preferredSize.height)
                val row = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.X_AXIS); isOpaque = false
                    alignmentX = Component.LEFT_ALIGNMENT
                    maximumSize = Dimension(Int.MAX_VALUE, card.preferredSize.height)
                }
                if (mine) { row.add(Box.createHorizontalGlue()); row.add(card) }
                else { row.add(card); row.add(Box.createHorizontalGlue()) }
                chatCol.add(row); chatCol.add(Box.createVerticalStrut(10))
            }
        
            val chatBox = scrollOf(chatCol).apply {
                viewport.background = Pal.card
                preferredSize = Dimension(600, 460)
                maximumSize = Dimension(Int.MAX_VALUE, 460)
                minimumSize = Dimension(200, 460)
                alignmentX = Component.LEFT_ALIGNMENT
            }
            col.add(chatBox)
            SwingUtilities.invokeLater {
                val bar = chatBox.verticalScrollBar
                bar.value = bar.maximum
            }
        }
        2 -> { // 作品
            for (work in store.works) { col.add(workCard(work)); col.add(Box.createVerticalStrut(12)) }
        }
        3 -> { // 讨论
            val open = store.threads.firstOrNull { it.id == communityThreadId }
            if (open == null) {
                for (th in store.threads) {
                    val card = CardPanel()
                    card.add(flatLabel(th.title, 17f, true)); card.gap(4)
                    card.add(flatLabel("${th.author} · ${relTime(th.time)} · ${th.replies.size} 回复",
                        12.5f, false, true)); card.gap(8)
                    card.add(wrapLabel(th.body, 14f, muted = false)); card.gap(8)
                    card.add(rowOf(
                        LikeButton(th.liked, th.likes) { liked ->
                            th.liked = liked; th.likes += if (liked) 1 else -1
                            store.save(); th.likes
                        },
                        SmallButton("打开讨论") { communityThreadId = th.id; refreshCommunity() }))
                    col.add(card); col.add(Box.createVerticalStrut(12))
                }
            } else {
                col.add(rowOf(SmallButton("← 返回讨论列表") {
                    communityThreadId = null; refreshCommunity()
                }))
                col.add(Box.createVerticalStrut(10))
                val card = CardPanel()
                card.add(flatLabel(open.title, 19f, true)); card.gap(4)
                card.add(flatLabel("${open.author} · ${relTime(open.time)}", 12.5f, false, true))
                card.gap(8); card.add(wrapLabel(open.body, 14.5f, muted = false))
                col.add(card); col.add(Box.createVerticalStrut(12))
                for (r in open.replies) {
                    val rc = CardPanel()
                    val head = JPanel(BorderLayout(10, 0)).apply {
                        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                    }
                    head.add(Avatar(r.author, 34, r.authorAvatar), BorderLayout.WEST)
                    head.add(colOf(flatLabel(if (r.mine) "我" else r.author, 14f, true),
                        flatLabel(relTime(r.time), 11.5f, false, true)), BorderLayout.CENTER)
                    rc.add(head); rc.gap(6); rc.add(wrapLabel(r.text, 14.5f, muted = false))
                    col.add(rc); col.add(Box.createVerticalStrut(10))
                }
                if (open.replies.isEmpty()) col.add(wrapLabel("还没有回复，右边输入框抢沙发。"))
            }
        }
        4 -> { // 点赞
            val likedWorks = store.works.filter { it.liked }
            val likedPosts = store.posts.filter { it.liked }
            col.add(flatLabel("我点赞的作品（${likedWorks.size}）", 16f, true))
            col.add(Box.createVerticalStrut(10))
            if (likedWorks.isEmpty()) col.add(wrapLabel("还没有点赞的作品，去作品页逛逛。"))
            for (work in likedWorks) { col.add(workCard(work)); col.add(Box.createVerticalStrut(12)) }
            col.add(flatLabel("我点赞的动态（${likedPosts.size}）", 16f, true))
            col.add(Box.createVerticalStrut(10))
            if (likedPosts.isEmpty()) col.add(wrapLabel("还没有点赞的动态。"))
            for (post in likedPosts) { col.add(postCard(post)); col.add(Box.createVerticalStrut(12)) }
        }
        6 -> { // 素材库: templates / spectrum / fonts / transitions, collect + apply
            val kinds = listOf("全部", "模板", "频谱", "字体", "转场", "我的收藏")
            col.add(rowOf(*kinds.map { k ->
                SmallButton(if (communityAssetKind == k) "✓ $k" else k) {
                    communityAssetKind = k; refreshCommunity()
                }
            }.toTypedArray()))
            col.add(Box.createVerticalStrut(12))
            val shown = store.assets.filter {
                communityAssetKind == "全部" || it.kind == communityAssetKind ||
                    (communityAssetKind == "我的收藏" && it.collected)
            }
            if (shown.isEmpty()) col.add(wrapLabel("这个分类还没有素材。"))
            for (asset in shown) {
                val card = CardPanel()
                val head = JPanel(BorderLayout(12, 0)).apply {
                    isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                }
                head.add(Avatar(asset.name, 44), BorderLayout.WEST)
                head.add(colOf(
                    flatLabel("${asset.name} · ${asset.kind}", 16f, true),
                    flatLabel(asset.desc, 13f, false, true)), BorderLayout.CENTER)
                card.add(head); card.gap(8)
                card.add(rowOf(
                    LikeButton(asset.liked, asset.likes) { liked ->
                        asset.liked = liked; asset.likes += if (liked) 1 else -1
                        store.save(); asset.likes
                    },
                    SmallButton(if (asset.collected) "★ 已收藏" else "☆ 收藏") {
                        asset.collected = !asset.collected; store.save(); refreshCommunity()
                        status(if (asset.collected) "已收藏素材：${asset.name}" else "已取消收藏")
                    },
                    SmallButton("应用") {
                        val (kind, v) = asset.applyKey.split(":").let { it[0] to it[1].toInt() }
                        style = when (kind) {
                            "template" -> style.copy(template = v)
                            "spectrum" -> style.copy(spectrumStyle = v, showSpectrum = true)
                            "font" -> style.copy(fontFamily = v)
                            "transition" -> style.copy(footageTransition = v)
                            else -> style
                        }
                        saveProps(); transitionPreview()
                        status("素材已应用：${asset.name}（去生成页看预览）")
                    }))
                col.add(card); col.add(Box.createVerticalStrut(12))
            }
        }
        else -> { // 周榜
            col.add(flatLabel("本周作品榜 · 按本周点赞", 16f, true))
            col.add(Box.createVerticalStrut(12))
            val ranked = store.works.sortedByDescending { it.weekLikes }
            val maxWeek = max(1, ranked.maxOfOrNull { it.weekLikes } ?: 1)
            ranked.forEachIndexed { i, work ->
                col.add(workCard(work, rank = i + 1))
                val bar = object : JComponent() {
                    var f = 0f
                    init {
                        preferredSize = Dimension(300, 10); maximumSize = Dimension(Int.MAX_VALUE, 10)
                        alignmentX = Component.LEFT_ALIGNMENT; isOpaque = false
                        Anim(620, ::easeOvershoot) { f = it; repaint() }
                    }
                    override fun paintComponent(g: Graphics) {
                        val g2 = g as Graphics2D; g2.aa()
                        g2.roundFill(0f, 0f, width.toFloat(), height.toFloat(), 5f, Pal.inset)
                        val w = width * (work.weekLikes.toFloat() / maxWeek) *
                            f.coerceIn(0f, 1f)
                        if (w > 4) g2.roundFill(0f, 0f, w, height.toFloat(), 5f,
                            if (i == 0) Pal.rose else hueColor(work.title))
                    }
                }
                col.add(Box.createVerticalStrut(6)); col.add(bar)
                col.add(Box.createVerticalStrut(14))
            }
        }
    }
    val scroll = scrollOf(col)
    scroll.viewport.background = Pal.bg
    return scroll
}

fun App.buildCommunityControl(): JPanel {
    val store = communityStore()
    val col = ScrollablePanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS); background = Pal.bg
        border = EmptyBorder(16, 16, 24, 16)
    }
    // profile + stats
    val profile = CardPanel()
    val pHead = JPanel(BorderLayout(12, 0)).apply {
        isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
    }
    pHead.add(Avatar(currentUser(), 48, store.avatarBase64), BorderLayout.WEST)
    pHead.add(colOf(flatLabel(currentUser(), 18f, true),
        flatLabel(when {
            store.loggedInUser.isNotEmpty() && communityOnline -> "已登录 · ☁ 已连接"
            store.loggedInUser.isNotEmpty() -> "已登录"
            else -> "未登录 · 注册只要用户名+密码"
        }, 12.5f, false, true)), BorderLayout.CENTER)
    profile.add(pHead); profile.gap(10)
    if (store.loggedInUser.isEmpty()) {
        profile.add(fieldLabel("账号（用户名 + 密码）"))
        val userEt = FlatField("用户名", store.accountUser)
        val passEt = FlatPassword("密码", "")
        profile.add(userEt); profile.gap(8); profile.add(passEt); profile.gap(8)
        fun accountAction(action: String) {
            val user = userEt.text.trim(); val pass = String(passEt.password)
            if (user.isEmpty() || pass.isEmpty()) { status("填用户名和密码"); return }
            if (communityApiBase.isNotBlank()) {
                status("云端${if (action == "register") "注册" else "登录"}中…")
                thread {
                    val msg = try {
                        val r = CommunityApi.account(communityApiBase, action, user, pass)
                        communityOnline = true
                        // mirror locally so offline keeps working
                        if (action == "register") store.register(user, pass)
                        else { store.accountUser = user; store.loggedInUser = user; store.save() }
                        r
                    } catch (e: Exception) {
                        communityOnline = false
                        val local = if (action == "register") store.register(user, pass)
                                    else store.login(user, pass)
                        "服务器连不上：$local"
                    }
                    SwingUtilities.invokeLater {
                        status(msg); refreshCommunity(); rebuildControl(animate = false)
                    }
                }
            } else {
                val msg = if (action == "register") store.register(user, pass)
                          else store.login(user, pass)
                status(msg); refreshCommunity(); rebuildControl(animate = false)
            }
        }
        profile.add(rowOf(
            SmallButton("登录") { accountAction("login") },
            SmallButton("注册") { accountAction("register") }))
        profile.gap(6)
        profile.add(wrapLabel("只要用户名+密码，不用邮箱/手机号。注册/登录同步到云端。", 12f))
        profile.gap(10)
    } else {
        profile.add(fieldLabel("自定义 ID"))
        val idEt = FlatField("社区里显示的 ID", store.customId.ifEmpty { store.loggedInUser })
        profile.add(idEt); profile.gap(8)
        profile.add(rowOf(
            SmallButton("保存 ID") {
                store.customId = idEt.text.trim().take(24); store.save()
                CommunityApi.push(communityApiBase, "/api/profile",
                    "{\"username\":\"${jsonEsc(currentUser())}\",\"customId\":\"${jsonEsc(store.customId)}\",\"avatarBase64\":\"${store.avatarBase64}\"}")
                status("ID 已改为 ${currentUser()}"); refreshCommunity(); rebuildControl(animate = false)
            },
            SmallButton("上传头像") {
                val chooser = JFileChooser().apply { dialogTitle = "选择头像图片" }
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    thread {
                        val img = try { javax.imageio.ImageIO.read(chooser.selectedFile) }
                            catch (_: Exception) { null }
                        SwingUtilities.invokeLater {
                            if (img == null) status("头像读取失败")
                            else {
                                store.avatarBase64 = compressAvatarBase64(img); store.save()
                                CommunityApi.push(communityApiBase, "/api/profile",
                                    "{\"username\":\"${jsonEsc(currentUser())}\",\"customId\":\"${jsonEsc(store.customId)}\",\"avatarBase64\":\"${store.avatarBase64}\"}")
                                status("头像已上传（压缩到约 ${store.avatarBase64.length * 3 / 4096} KB）")
                                refreshCommunity(); rebuildControl(animate = false)
                            }
                        }
                    }
                }
            },
            SmallButton("退出登录") {
                store.logout(); status("已退出登录")
                refreshCommunity(); rebuildControl(animate = false)
            }))
        profile.add(wrapLabel(
            if (store.avatarBase64.isEmpty()) "头像会自动压缩到几 KB 再上传。"
            else "头像约 ${store.avatarBase64.length * 3 / 4096} KB（自动压缩）。", 12f))
        profile.gap(10)
    }
    val myLikes = store.works.count { it.liked } + store.posts.count { it.liked }
    profile.add(wrapLabel("动态 ${store.posts.size} · 作品 ${store.works.size} · " +
        "讨论 ${store.threads.size} · 我点赞 $myLikes", 13f, muted = false))
    col.add(profile); col.add(Box.createVerticalStrut(14))

    // composer (plaza post / chat / discussion reply by section)
    val composer = CardPanel()
    val hint = when (communitySection) {
        1 -> "发到聊天室…"
        3 -> if (communityThreadId != null) "回复这个讨论…" else "新讨论标题…"
        else -> "发一条广场动态…"
    }
    composer.add(fieldLabel(when (communitySection) {
        1 -> "聊天室发言"; 3 -> if (communityThreadId != null) "回复讨论" else "发起讨论"
        else -> "发布动态"
    }))
    val input = FlatField(hint, "")
    composer.add(input); composer.gap(8)
    fun send() {
        val text = input.text.trim()
        if (text.isEmpty()) { status("先写点什么"); return }
        val now = System.currentTimeMillis()
        when (communitySection) {
            1 -> {
                val mid = "m$now"
                store.chat.add(CMsg(currentUser(), text, now, mine = true,
                    store.avatarBase64, mid, store.ensureClientId())); store.save()
                CommunityApi.push(communityApiBase, "/api/chat/messages",
                    "{\"id\":\"$mid\",\"clientMsgId\":\"$mid\",\"clientId\":\"${store.clientId}\",\"author\":\"${jsonEsc(currentUser())}\",\"text\":\"${jsonEsc(text)}\",\"createdAt\":$now,\"authorAvatar\":\"${store.avatarBase64}\"}")
                input.text = ""; refreshCommunity(); status("已发送")
            }
            3 -> {
                val open = store.threads.firstOrNull { it.id == communityThreadId }
                if (open != null) {
                    open.replies.add(CMsg(currentUser(), text, now, mine = true)); store.save()
                    input.text = ""; refreshCommunity(); status("已回复讨论")
                } else {
                    val th = CThread("t$now", text, currentUser(), "（新讨论，欢迎回复）", now, 0, false)
                    store.threads.add(0, th); store.save()
                    communityThreadId = th.id
                    input.text = ""; refreshCommunity(); status("讨论已发起")
                }
            }
            else -> {
                store.posts.add(0, CPost("p$now", currentUser(), text, now, 0, false, "动态"))
                CommunityApi.push(communityApiBase, "/api/templates",
                    "{\"author\":\"${jsonEsc(currentUser())}\",\"title\":\"${jsonEsc(text.take(40))}\",\"body\":\"${jsonEsc(text)}\",\"createdAt\":$now,\"authorAvatar\":\"${store.avatarBase64}\"}")
                store.save(); input.text = ""
                communitySection = 0; refreshCommunity(); status("动态已发布到广场")
            }
        }
    }
    input.addActionListener { send() }
    composer.add(FlatButton("发送", true) { send() })
    col.add(composer); col.add(Box.createVerticalStrut(14))

    // publish current work
    val publish = CardPanel()
    publish.add(fieldLabel("发布作品"))
    publish.add(wrapLabel(if (song.title.isEmpty())
        "先在生成页生成一首歌，再把作品发到社区。" else
        "把《${song.title}》发到作品页。", 13f))
    publish.gap(8)
    publish.add(FlatButton("发布当前作品", false) {
        if (song.title.isEmpty()) { status("先生成歌曲再发布作品"); return@FlatButton }
        val now = System.currentTimeMillis()
        store.works.add(0, CWork("w$now", song.title, song.artist.ifEmpty { "未知歌手" },
            currentUser(), templateName(), 0, false, 0, 0))
        CommunityApi.push(communityApiBase, "/api/works",
            "{\"author\":\"${jsonEsc(currentUser())}\",\"title\":\"${jsonEsc(song.title)}\",\"songTitle\":\"${jsonEsc(song.title)}\",\"songArtist\":\"${jsonEsc(song.artist)}\",\"createdAt\":$now,\"authorAvatar\":\"${store.avatarBase64}\"}")
        store.save(); communitySection = 2; refreshCommunity()
        status("作品已发布到社区")
    })
    col.add(publish); col.add(Box.createVerticalStrut(14))

    // API stub config + offline management
    val api = CardPanel()
    api.add(fieldLabel("☁ 云端"))
    api.add(wrapLabel("广场/作品/聊天室自动同步。", 12.5f))
    api.gap(8)
    api.add(rowOf(
        SmallButton("测试连接") {
            status("云端连接测试中…")
            thread {
                val msg = try {
                    val r = CommunityApi.test(communityApiBase)
                    val added = CommunityApi.syncFeed(communityApiBase, store)
                    communityOnline = communityApiBase.isNotBlank()
                    if (added > 0) "$r，同步 $added 条动态" else r
                } catch (e: Exception) {
                    communityOnline = false
                    "连不上云端（${e.message}）"
                }
                SwingUtilities.invokeLater { status(msg); refreshCommunity(); rebuildControl(animate = false) }
            }
        },
        SmallButton("清除缓存") {
            store.clearLocal(); communityThreadId = null
            refreshCommunity(); status("社区缓存已清除")
        }))
    col.add(api)
    return col
}
