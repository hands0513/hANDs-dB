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
 * discussion / likes / weekly chart. Local-first: seeded mock data,
 * persisted to ~/.hands-db-community.json; an optional API base can be
 * configured (stub sync/test) and the UI clearly badges offline local
 * mode whenever no server answers. Flat animated like the rest of the app.
 */

data class CPost(val id: String, val author: String, val text: String,
                 val time: Long, var likes: Int, var liked: Boolean, val tag: String = "")
data class CWork(val id: String, val title: String, val artist: String, val author: String,
                 val template: String, var likes: Int, var liked: Boolean,
                 var plays: Int, var weekLikes: Int)
data class CMsg(val author: String, val text: String, val time: Long, val mine: Boolean = false)
data class CThread(val id: String, val title: String, val author: String, val body: String,
                   val time: Long, var likes: Int, var liked: Boolean,
                   val replies: MutableList<CMsg> = mutableListOf())

data class CAsset(val id: String, val name: String, val kind: String, val desc: String,
                  val applyKey: String, var likes: Int, var liked: Boolean,
                  var collected: Boolean)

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
        return "注册成功，已登录：$username（本地账号）"
    }
    fun login(username: String, password: String): String {
        if (accountUser.isEmpty()) return "本地还没有账号，先注册（用户名+密码）"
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
                        o.optDouble("time").toLong(), o["mine"] as? Boolean ?: false))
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
                }
                if (assets.isEmpty()) seedAssets()
                if (posts.isNotEmpty() || works.isNotEmpty()) return
            } catch (_: Exception) { /* fall through to seed */ }
        }
        seed(); save()
    }

    fun clearLocal() { seed(); save() }

    private fun seedAssets() {
        assets.clear()
        assets.addAll(listOf(
            CAsset("a1", "波形舞台", "模板", "聚光灯 + 大频谱 + 地面倒影", "template:27", 512, false, true),
            CAsset("a2", "圆点星云", "模板", "星云圆点绕封面核心", "template:28", 438, false, false),
            CAsset("a3", "镜像剧场", "模板", "幕布 + 左右镜像频谱", "template:29", 391, false, false),
            CAsset("a4", "极光幕", "模板", "极光丝带 + 星空月亮", "template:30", 467, true, true),
            CAsset("a5", "拍立得", "模板", "白边相纸 + 手写标题", "template:31", 529, false, false),
            CAsset("a6", "电台调频", "模板", "FM 刻度盘针随进度走", "template:32", 604, false, false),
            CAsset("a7", "霓虹线频谱", "频谱", "发光波形线，电子乐绝配", "spectrum:5", 356, true, false),
            CAsset("a8", "环形波点频谱", "频谱", "波点环绕黑胶", "spectrum:7", 298, false, false),
            CAsset("a9", "双色渐变柱", "频谱", "封面双色渐变柱", "spectrum:6", 274, false, false),
            CAsset("a10", "宋体歌词", "字体", "衬线优雅，抒情歌", "font:1", 187, false, false),
            CAsset("a11", "手写歌词", "字体", "手写感标题歌词", "font:4", 203, false, false),
            CAsset("a12", "模糊转场", "转场", "AI MV 逐句模糊揭示", "transition:5", 241, false, false),
            CAsset("a13", "滑动转场", "转场", "AI MV 整幅滑入", "transition:4", 176, false, false)))
    }
    private fun seed() {
        posts.clear(); works.clear(); chat.clear(); threads.clear()
        if (assets.isEmpty()) seedAssets()
        val now = System.currentTimeMillis()
        fun h(hours: Double) = now - (hours * 3600_000).toLong()
        posts.addAll(listOf(
            CPost("p1", "霓虹旅人", "用波形舞台模板给张蔷的歌做了个视频，频谱选霓虹线，舞台感拉满。", h(1.2), 128, false, "模板"),
            CPost("p2", "深夜电台DJ", "AI MV 逐句配实景图之后，歌词和画面终于对得上了。大家转场喜欢自动轮换还是模糊？", h(3.5), 96, true, "AI MV"),
            CPost("p3", "小叶子", "片头倒数点开着，首句 hold 住，抖音发出去完播率明显好一点。", h(6.0), 74, false, "技巧"),
            CPost("p4", "磁带收藏家", "拍立得模板配老歌绝了，白边手写标题那味儿对了。", h(11.0), 61, false, "模板"),
            CPost("p5", "合成器浪潮", "电台调频的针跟着进度走，副歌正好扫到 98.7，强迫症狂喜。", h(20.0), 143, false, "模板"),
            CPost("p6", "hands", "社区先本地跑起来，之后接服务器。作品都发上来看看。", h(26.0), 58, true, "公告")))
        works.addAll(listOf(
            CWork("w1", "Bye Bye Disco", "张蔷", "霓虹旅人", "波形舞台", 842, true, 5210, 214),
            CWork("w2", "Midnight City", "M83", "深夜电台DJ", "极光幕", 731, false, 4680, 187),
            CWork("w3", "Silver Lines", "ANOTR", "合成器浪潮", "电台调频", 655, false, 4102, 156),
            CWork("w4", "夜来香", "邓丽君", "磁带收藏家", "拍立得", 590, true, 3890, 121),
            CWork("w5", "Blue Monday", "New Order", "小叶子", "圆点星云", 512, false, 3305, 98),
            CWork("w6", "窗外", "李琛", "hands", "镜像剧场", 438, false, 2710, 76),
            CWork("w7", "Levitating", "Dua Lipa", "霓虹旅人", "频谱环", 401, false, 2544, 64)))
        chat.addAll(listOf(
            CMsg("霓虹旅人", "有人试了镜像剧场吗，幕布晃起来好有仪式感", h(0.8)),
            CMsg("小叶子", "试了，歌词在中间，频谱在两边镜像，绝了", h(0.7)),
            CMsg("深夜电台DJ", "今晚电台放合成器浪潮，歌单我发广场了", h(0.5)),
            CMsg("磁带收藏家", "老歌配拍立得，你们都用什么字体？", h(0.3)),
            CMsg("合成器浪潮", "手写体，标题在白边上像真的拍立得", h(0.2))))
        threads.addAll(listOf(
            CThread("t1", "频谱样式你最爱哪个？", "霓虹旅人",
                "八种频谱我轮着用，霓虹线配电子乐，阶梯块配复古，环形波点配黑胶。你们呢？",
                h(5.0), 88, false, mutableListOf(
                    CMsg("小叶子", "双色渐变柱，封面什么色它什么色", h(4.5)),
                    CMsg("磁带收藏家", "经典柱，耐看", h(4.0)))),
            CThread("t2", "AI MV 逐句实景图，素材来源怎么标？", "深夜电台DJ",
                "画面左下角有署名，导出栏还能复制完整署名。发布时保留就好，都是 CC 授权的真实图片/视频。",
                h(9.0), 64, true, mutableListOf(
                    CMsg("hands", "绝不生成图片，只找真实素材", h(8.0)))),
            CThread("t3", "竖屏抖音安全区避坑", "合成器浪潮",
                "歌词别贴底，底部是标题和操作栏。模板都按安全区排的，自己加水印注意右下角。",
                h(16.0), 112, false, mutableListOf())))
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
            "{\"author\":${q(it.author)},\"text\":${q(it.text)},\"time\":${it.time},\"mine\":${it.mine}}"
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
            "\"hash\":${q(accountHash)},\"loggedIn\":${q(loggedInUser)}}")
        sb.append("\n}")
        try { file.writeText(sb.toString()) } catch (_: Exception) {}
    }
}

/** API stub: health + feed sync against a configurable base URL.
 *  Any failure means offline local mode (clearly badged in the UI). */
object CommunityApi {
    fun test(base: String): String {
        if (base.isBlank()) return "未配置 API 地址，本地离线模式"
        val conn = URL(base.trimEnd('/') + "/api/community/health")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 3000; conn.readTimeout = 3000
        conn.setRequestProperty("User-Agent", "hANDs-dB-desktop")
        val code = conn.responseCode
        if (code !in 200..299) error("服务器返回 $code")
        return "已连接社区服务器：$base"
    }
    /** Username+password only account against the stub API. */
    fun account(base: String, action: String, username: String, password: String): String {
        val conn = URL(base.trimEnd('/') + "/api/community/" + action)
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
    /** Pull plaza posts if the server speaks the stub shape; returns count. */
    fun syncFeed(base: String, store: CommunityStore): Int {
        if (base.isBlank()) return 0
        val text = httpText(base.trimEnd('/') + "/api/community/feed", 4000)
        val arr = Json.parse(text).asObj()?.get("posts").asArr()
            ?: Json.parse(text).asArr() ?: return 0
        var added = 0
        for (item in arr) {
            val o = item.asObj() ?: continue
            val id = o.optString("id").ifEmpty { "srv-${o.optString("text").hashCode()}" }
            if (store.posts.any { it.id == id }) continue
            store.posts.add(0, CPost(id, o.optString("author").ifEmpty { "社区用户" },
                o.optString("text"), o.optDouble("time", System.currentTimeMillis().toDouble()).toLong(),
                o.optDouble("likes").toInt(), false, o.optString("tag")))
            added++
        }
        if (added > 0) store.save()
        return added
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

/** Round avatar with the author's first character. */
private class Avatar(name: String, size: Int = 40) : JComponent() {
    private val ch = name.firstOrNull()?.toString() ?: "?"
    private val col = hueColor(name)
    init { preferredSize = Dimension(size, size); minimumSize = Dimension(size, size); isOpaque = false }
    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D; g2.aa()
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
    }
    return store
}

fun App.currentUser(): String =
    communityStore().loggedInUser.ifEmpty { "hands" }

fun App.refreshCommunity() {
    if (tab != 4) return
    centerHost.removeAll()
    centerHost.add(buildCommunityCenter(), BorderLayout.CENTER)
    centerHost.revalidate(); centerHost.repaint()
}

private fun App.offlineBadge(): JComponent {
    val online = communityOnline
    val text = if (online) "● 已连接社区服务器" else "○ 离线 · 本地演示数据（本机保存）"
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
    head.add(Avatar(post.author), BorderLayout.WEST)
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
            if (store.posts.isEmpty()) col.add(wrapLabel("广场还空着，去右边发第一条动态。"))
            for (post in store.posts) { col.add(postCard(post)); col.add(Box.createVerticalStrut(12)) }
        }
        1 -> { // 聊天室
            col.add(wrapLabel("社区聊天室 · 本地演示（接服务器后实时同步）", 13f)); col.add(Box.createVerticalStrut(10))
            for (msg in store.chat) {
                val card = CardPanel()
                val head = JPanel(BorderLayout(10, 0)).apply {
                    isOpaque = false; alignmentX = Component.LEFT_ALIGNMENT
                }
                head.add(Avatar(msg.author, 34), BorderLayout.WEST)
                head.add(colOf(
                    flatLabel(if (msg.mine) "我" else msg.author, 14f, true),
                    flatLabel(relTime(msg.time), 11.5f, false, true)), BorderLayout.CENTER)
                card.add(head); card.gap(6)
                card.add(wrapLabel(msg.text, 14.5f, muted = false))
                col.add(card); col.add(Box.createVerticalStrut(10))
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
                    head.add(Avatar(r.author, 34), BorderLayout.WEST)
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
    pHead.add(Avatar(currentUser(), 48), BorderLayout.WEST)
    pHead.add(colOf(flatLabel(currentUser(), 18f, true),
        flatLabel(when {
            store.loggedInUser.isNotEmpty() && communityOnline -> "已登录 · 社区已连接"
            store.loggedInUser.isNotEmpty() -> "已登录 · 本地账号（离线）"
            else -> "未登录 · 本地模式，数据只存本机"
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
                status("社区服务器${if (action == "register") "注册" else "登录"}中…")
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
                        "服务器连不上，已用本地账号：$local"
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
        profile.add(wrapLabel("只要用户名+密码，不用邮箱/手机号。密码加盐哈希只存本机" +
            "（配了服务器则发往你填的地址）。", 12f))
        profile.gap(10)
    } else {
        profile.add(rowOf(SmallButton("退出登录") {
            store.logout(); status("已退出登录")
            refreshCommunity(); rebuildControl(animate = false)
        }))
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
                store.chat.add(CMsg(currentUser(), text, now, mine = true)); store.save()
                input.text = ""; refreshCommunity(); status("已发送（本地聊天室）")
                val replies = listOf("说得对，这个我也试过", "哈哈同感", "求模板名！",
                    "今晚我也做一个发广场", "这个角度可以")
                Timer(1100, null).apply {
                    isRepeats = false
                    addActionListener {
                        store.chat.add(CMsg(
                            listOf("小叶子", "霓虹旅人", "深夜电台DJ").random(),
                            replies.random(), System.currentTimeMillis()))
                        store.save(); refreshCommunity()
                    }
                    start()
                }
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
                store.save(); input.text = ""
                communitySection = 0; refreshCommunity(); status("动态已发布到广场（本地）")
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
        "把《${song.title}》发到作品页（本地演示）。", 13f))
    publish.gap(8)
    publish.add(FlatButton("发布当前作品", false) {
        if (song.title.isEmpty()) { status("先生成歌曲再发布作品"); return@FlatButton }
        val now = System.currentTimeMillis()
        store.works.add(0, CWork("w$now", song.title, song.artist.ifEmpty { "未知歌手" },
            currentUser(), templateName(), 0, false, 0, 0))
        store.save(); communitySection = 2; refreshCommunity()
        status("作品已发布到社区（本地）")
    })
    col.add(publish); col.add(Box.createVerticalStrut(14))

    // API stub config + offline management
    val api = CardPanel()
    api.add(fieldLabel("社区服务器 API（可选）"))
    api.add(wrapLabel("填服务器地址后可同步广场；不填或连不上就是离线本地模式，" +
        "数据只存本机 ~/.hands-db-community.json。", 12.5f))
    api.gap(8)
    val apiEt = FlatField("https://community.example.com", communityApiBase)
    api.add(apiEt); api.gap(8)
    api.add(rowOf(
        SmallButton("保存并测试") {
            communityApiBase = apiEt.text.trim(); saveProps()
            status("社区服务器测试中…")
            thread {
                val msg = try {
                    val r = CommunityApi.test(communityApiBase)
                    val added = CommunityApi.syncFeed(communityApiBase, store)
                    communityOnline = communityApiBase.isNotBlank()
                    if (added > 0) "$r，同步 $added 条动态" else r
                } catch (e: Exception) {
                    communityOnline = false
                    "连不上社区服务器，已切离线本地模式（${e.message}）"
                }
                SwingUtilities.invokeLater { status(msg); refreshCommunity(); rebuildControl(animate = false) }
            }
        },
        SmallButton("清除本地数据") {
            store.clearLocal(); communityThreadId = null
            refreshCommunity(); status("本地社区数据已清除并恢复演示数据")
        }))
    col.add(api)
    return col
}
