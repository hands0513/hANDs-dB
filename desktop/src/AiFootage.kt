package com.hands.db.desktop

import java.awt.image.BufferedImage
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.imageio.ImageIO

/** Custom OpenAI-compatible AI endpoint. Used ONLY for text: lyric-section
 *  keyword analysis and title/intro copy. It never generates images;
 *  AI MV footage is always real internet photos/video frames. */
fun jsonEsc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")

data class AiConfig(val baseUrl: String = "", val model: String = "", val apiKey: String = "",
                    val provider: String = "custom") {
    val valid: Boolean get() = baseUrl.startsWith("http") && model.isNotBlank() && apiKey.isNotBlank()
}

/** AI provider presets (Android parity): official API endpoints only.
 *  The user's own official API key stays local (never uploaded anywhere
 *  except the chosen provider's official endpoint) and is used for TEXT
 *  analysis only — images are never generated. Claude uses Anthropic's
 *  native Messages API; the rest are OpenAI-compatible chat completions. */
data class AiProvider(val id: String, val label: String, val baseUrl: String,
                      val models: List<String>, val keyHint: String,
                      val anthropic: Boolean = false) {
    val defaultModel: String get() = models.firstOrNull() ?: ""
}
val aiProviders = listOf(
    AiProvider("openai", "OpenAI", "https://api.openai.com/v1",
        listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini"), "sk-…"),
    AiProvider("claude", "Claude", "https://api.anthropic.com/v1",
        listOf("claude-3-5-haiku-latest", "claude-3-5-sonnet-latest", "claude-3-opus-latest"),
        "sk-ant-…", anthropic = true),
    AiProvider("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai",
        listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-pro"), "AIza…"),
    AiProvider("deepseek", "DeepSeek", "https://api.deepseek.com",
        listOf("deepseek-chat", "deepseek-reasoner"), "sk-…"),
    AiProvider("qwen", "Qwen 通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1",
        listOf("qwen-plus", "qwen-turbo", "qwen-max"), "sk-…"),
    AiProvider("kimi", "Kimi 月之暗面", "https://api.moonshot.cn/v1",
        listOf("moonshot-v1-8k", "moonshot-v1-32k", "moonshot-v1-128k"), "sk-…"),
    AiProvider("glm", "GLM 智谱", "https://open.bigmodel.cn/api/paas/v4",
        listOf("glm-4-flash", "glm-4-air", "glm-4-plus"), "…"),
    AiProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1",
        listOf("openai/gpt-4o-mini", "deepseek/deepseek-chat", "anthropic/claude-3.5-haiku"),
        "sk-or-…"),
    AiProvider("custom", "自定义", "", emptyList(), "sk-…")
)
fun aiProvider(id: String): AiProvider =
    aiProviders.firstOrNull { it.id == id } ?: aiProviders.last()

fun aiChat(ai: AiConfig, prompt: String): String? {
    val anthropic = aiProvider(ai.provider).anthropic
    val url = when {
        anthropic -> ai.baseUrl.trimEnd('/') + "/messages"
        ai.baseUrl.trimEnd('/').endsWith("/chat/completions") -> ai.baseUrl.trim()
        else -> ai.baseUrl.trimEnd('/') + "/chat/completions"
    }
    val body = if (anthropic)
        "{\"model\":\"${jsonEsc(ai.model)}\",\"max_tokens\":1024," +
            "\"messages\":[{\"role\":\"user\",\"content\":\"${jsonEsc(prompt)}\"}]}"
    else "{\"model\":\"${jsonEsc(ai.model)}\",\"messages\":[{\"role\":\"user\",\"content\":\"${jsonEsc(prompt)}\"}]}"
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.setRequestProperty("Content-Type", "application/json")
    if (anthropic) {
        conn.setRequestProperty("x-api-key", ai.apiKey)
        conn.setRequestProperty("anthropic-version", "2023-06-01")
    } else conn.setRequestProperty("Authorization", "Bearer ${ai.apiKey}")
    conn.connectTimeout = 30000; conn.readTimeout = 90000
    conn.doOutput = true
    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
    val code = conn.responseCode
    val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
        ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
    if (code !in 200..299) error("AI 接口 $code: ${text.take(200)}")
    val root = Json.parse(text).asObj()
    if (anthropic) {
        val blocks = root?.get("content").asArr() ?: return null
        val joined = blocks.mapNotNull { it.asObj() }
            .filter { it.optString("type") == "text" }
            .joinToString("") { it.optString("text") }
        return joined.ifEmpty { null }
    }
    return root?.get("choices").asArr()?.firstOrNull().asObj()?.get("message").asObj()
        .optString("content").ifEmpty { null }
}

/** Custom AI first, free Pollinations text fallback. Text only. */
fun aiText(ai: AiConfig?, prompt: String): String {
    if (ai != null && ai.valid) {
        try { aiChat(ai, prompt)?.let { if (it.isNotBlank()) return it } } catch (_: Exception) {}
    }
    val url = "https://text.pollinations.ai/" + URLEncoder.encode(prompt, "UTF-8")
    return httpText(url)
}

data class Footage(val img: BufferedImage, val credit: String,
                   val frames: List<BufferedImage> = emptyList(), // real video/gif loop frames
                   val frameMs: Int = 167)

/** Style preset -> English search keywords (selection); grade in Render. */
fun footageStyleKeywords(style: String): String = when {
    style.contains("夜海") -> "deep blue night sea full moon stars paper boat ripples moonlight slow push-in low saturation no people"
    style.contains("夜景") || style.contains("霓虹") -> "neon night city"
    style.contains("海边") || style.contains("日落") -> "ocean sunset beach"
    style.contains("雨") -> "rainy street"
    style.contains("山野") || style.contains("公路") -> "mountain road"
    style.contains("复古") || style.contains("胶片") -> "vintage film street"
    style.contains("黑白") || style.contains("极简") -> "minimal architecture"
    style.contains("森林") || style.contains("晨雾") -> "forest fog"
    style.contains("天台") || style.contains("城市") -> "city skyline rooftop"
    style.contains("人像") || style.contains("写真") || style.contains("肖像") -> "portrait person photography"
    style.contains("动漫") || style.contains("动画") || style.contains("二次元") -> "anime illustration ukiyo-e"
    style.contains("街头") || style.contains("纪实") -> "street photography people"
    style.contains("建筑") || style.contains("空间") -> "architecture building interior"
    style.contains("自然") || style.contains("风光") -> "nature landscape scenery"
    style.contains("抽象") || style.contains("纹理") -> "abstract texture pattern"
    style.contains("赛博") -> "cyberpunk neon futuristic city"
    style.contains("水墨") || style.contains("国风") -> "chinese ink painting landscape"
    style.contains("油画") || style.contains("艺术") -> "oil painting art"
    style.contains("海报") -> "vintage poster art"
    style.contains("星空") || style.contains("宇宙") -> "nebula stars galaxy"
    style.contains("美食") -> "food photography"
    style.contains("动物") || style.contains("猫") -> "animal cat photography"
    style.isNotBlank() && style.all { it.code < 128 } -> style.trim()
    else -> ""
}


/** Extra REAL asset sites (no key, free license only, never generated):
 *  NASA (public domain), Met Open Access (CC0), Library of Congress
 *  (unrestricted). Portrait/anime/art/vintage styles route here. */
private fun nasaFootage(kw: String): Footage? {
    val url = "https://images-api.nasa.gov/search?q=" + enc(kw) + "&media_type=image&page_size=6"
    val items = Json.parse(httpText(url)).asObj()?.get("collection").asObj()
        ?.get("items").asArr() ?: return null
    for (v in items) {
        val item = v.asObj() ?: continue
        val data = item.get("data").asArr()?.firstOrNull().asObj()
        val link = item.get("links").asArr()?.firstOrNull().asObj().optString("href")
        if (link.isEmpty()) continue
        val img = loadImage(link) ?: continue
        if (img.width < 480) continue
        return Footage(img, "NASA Image Library · ${data.optString("title").ifEmpty { kw }} · " +
            "${data.optString("center").ifEmpty { "NASA" }} · Public domain · https://images.nasa.gov")
    }
    return null
}
private fun metFootage(kw: String): Footage? {
    val search = "https://collectionapi.metmuseum.org/public/collection/v1.1/search" +
        "?hasImages=true&limit=6&q=" + enc(kw)
    val ids = Json.parse(httpText(search)).asObj()?.get("objectIDs").asArr() ?: return null
    for (v in ids.take(6)) {
        val id = (v as? Number)?.toInt() ?: continue
        val o = Json.parse(httpText(
            "https://collectionapi.metmuseum.org/public/collection/v1/objects/$id")).asObj() ?: continue
        if (o["isPublicDomain"] != true) continue
        val imgUrl = o.optString("primaryImageSmall").ifEmpty { o.optString("primaryImage") }
        if (imgUrl.isEmpty()) continue
        val img = loadImage(imgUrl) ?: continue
        if (img.width < 480) continue
        return Footage(img, "Met Museum Open Access · ${o.optString("title")} · " +
            "${o.optString("artistDisplayName").ifEmpty { "Unknown" }} · CC0 · ${o.optString("objectURL")}")
    }
    return null
}
private fun locFootage(kw: String): Footage? {
    val url = "https://www.loc.gov/photos/?q=" + enc(kw) + "&fo=json&c=6"
    val results = Json.parse(httpText(url)).asObj()?.get("results").asArr() ?: return null
    for (v in results) {
        val o = v.asObj() ?: continue
        if (o["access_restricted"] == true && o["unrestricted"] != true) continue
        val thumb = o.get("image_url").asArr()?.firstOrNull() as? String ?: continue
        val large = thumb.substringBefore("#").replace("_150px.jpg", "r.jpg")
        val img = loadImage(large) ?: continue
        if (img.width < 480) continue
        return Footage(img, "Library of Congress · ${o.optString("title")} · " +
            "Public domain / unrestricted · ${o.optString("url")}")
    }
    return null
}
private fun extraFootage(kw: String, styleHint: String): Footage? {
    val st = styleHint + " " + kw
    val order: List<(String) -> Footage?> = when {
        listOf("动漫","水墨","油画","海报","艺术","anime","ink","painting","poster")
            .any { st.contains(it, true) } -> listOf(::metFootage, ::nasaFootage, ::locFootage)
        listOf("复古","胶片","街头","人像","写真","vintage","street","portrait")
            .any { st.contains(it, true) } -> listOf(::locFootage, ::metFootage, ::nasaFootage)
        else -> listOf(::nasaFootage, ::metFootage, ::locFootage)
    }
    for (fn in order) try { fn(kw)?.let { return it } } catch (_: Exception) {}
    return null
}
private fun extraFootageList(kw: String, styleHint: String, limit: Int): List<Footage> =
    listOfNotNull(extraFootage(kw, styleHint)).take(limit)

private fun licenseOk(name: String): Boolean {
    val n = name.lowercase()
    if (n.contains("nc") || n.contains("nd") || n.contains("sa")) return false
    return n.contains("cc0") || n.contains("public domain") || n.contains("cc by")
}
private fun stripHtml(s: String): String =
    s.replace(Regex("<[^>]+>"), "").replace("&amp;", "&").trim()

private fun wikimediaFootage(kw: String, video: Boolean): Footage? =
    wikimediaFootageList(kw, video, 1).firstOrNull()

private fun wikimediaFootageList(kw: String, video: Boolean, limit: Int): List<Footage> {
    val q = kw + if (video) " filetype:video" else " filetype:bitmap"
    val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
        "&generator=search&gsrnamespace=6&gsrlimit=10&gsrsearch=" + enc(q) +
        "&prop=imageinfo&iiprop=" + enc("url|size|mime|extmetadata") + "&iiurlwidth=1280"
    val pages = Json.parse(httpText(url)).asObj()?.get("query").asObj()?.get("pages").asObj() ?: return emptyList()
    val out = mutableListOf<Footage>()
    for ((_, v) in pages) {
        val page = v.asObj()
        val info = page?.get("imageinfo").asArr()?.firstOrNull().asObj()
        val mime = info.optString("mime")
        val meta = info?.get("extmetadata").asObj()
        val license = meta?.get("LicenseShortName").asObj().optString("value")
        if (!licenseOk(license)) continue
        val title = page.optString("title").removePrefix("File:")
        val artist = stripHtml(meta?.get("Artist").asObj().optString("value")).ifEmpty { "Unknown" }
        val descUrl = info.optString("descriptionurl")
        if (!video) {
            if (mime != "image/jpeg" && mime != "image/png") continue
            if (info.optLong("width") < 800) continue
            val thumb = info.optString("thumburl").ifEmpty { info.optString("url") }
            val img = loadImage(thumb) ?: continue
            if (img.width < 640) continue
            out.add(Footage(img, "Wikimedia Commons · $title · $artist · $license · $descUrl"))
            if (out.size >= limit) return out
        } else {
            if (!mime.startsWith("video/")) continue
            val size = info.optLong("size")
            if (size < 1_000_000 || size > 12_000_000) continue
            val tmp = File.createTempFile("footage", ".video")
            try {
                URL(info.optString("url")).openStream().use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                val frame = Ffmpeg.extractFrame(tmp) ?: continue
                out.add(Footage(frame, "Wikimedia Commons · $title · $artist · $license · $descUrl（视频帧）"))
                if (out.size >= limit) return out
            } finally { tmp.delete() }
        }
    }
    return out
}

private fun openverseFootage(kw: String): Footage? = openverseFootageList(kw, 1).firstOrNull()

private fun openverseFootageList(kw: String, limit: Int): List<Footage> {
    val url = "https://api.openverse.org/v1/images/?q=" + enc(kw) +
        "&license=cc0,pdm,by&page_size=8&size=large"
    val results = Json.parse(httpText(url)).asObj()?.get("results").asArr() ?: return emptyList()
    val out = mutableListOf<Footage>()
    for (r in results) {
        val o = r.asObj()
        val imgUrl = o.optString("url")
        if (imgUrl.isEmpty()) continue
        val img = loadImage(imgUrl) ?: continue
        if (img.width < 640) continue
        val credit = "Openverse · ${o.optString("title")} · ${o.optString("creator")} · " +
            "CC ${o.optString("license").uppercase()} · ${o.optString("foreign_landing_url")}"
        out.add(Footage(img, credit))
        if (out.size >= limit) return out
    }
    return out
}

/** Real-footage montage source: AI (custom or free) only writes English
 *  stock-search keywords per lyric section; images come from Wikimedia
 *  Commons / Openverse (CC0, public domain, CC BY only), cached with
 *  credit lines. Pexels/Pixabay APIs need a personal key, so they are not
 *  embedded. Video sources contribute an extracted frame (playing clips
 *  inside the export is not implemented). Never generates images. */
fun realFootageImages(song: Song, cacheDir: File?, ai: AiConfig? = null,
                      styleHint: String = "",
                      onProgress: (String) -> Unit = {}): List<Footage> {
    val sections = 4
    val keyBase = (song.title + "|" + song.artist + "|" + styleHint).hashCode().toUInt().toString(16)
    val dir = cacheDir?.let { File(it, "real-footage").apply { mkdirs() } }
    val cached = (0 until sections).map { i ->
        val f = dir?.let { File(it, "$keyBase-$i.jpg") }
        val t = dir?.let { File(it, "$keyBase-$i.txt") }
        if (f != null && f.exists() && t != null && t.exists()) {
            try { Footage(ImageIO.read(f), t.readText()) } catch (_: Exception) { null }
        } else null
    }
    if (cached.all { it != null }) return cached.filterNotNull()

    val cues = song.cues.filter { it.en.isNotBlank() }
    val per = if (cues.isEmpty()) 1 else maxOf(1, cues.size / sections)
    val sectionText = (0 until sections).joinToString("\n") { s ->
        "Section ${s + 1}: " + cues.drop(s * per).take(per).joinToString(" / ") { it.en }.take(300)
    }
    val prompt = "Song: ${song.title} by ${song.artist}. Lyrics by section:\n$sectionText\n" +
        (if (styleHint.isNotBlank()) "Visual style requirement: $styleHint. Bias every line toward it.\n" else "") +
        "For each section output ONE line of 2-4 English stock-photo search keywords " +
        "for real footage that fits the lyric mood and genre. Output exactly $sections lines, keywords only."
    val keywords = try {
        aiText(ai, prompt).lines().map { it.trim().trim('-', '*', ' ') }
            .filter { it.isNotEmpty() && it.length < 80 }
    } catch (_: Exception) { emptyList() }
    val fallbackKw = listOf("night city lights", "ocean sunset waves",
        "rain window street", "mountain road sky")
    val out = mutableListOf<Footage>()
    for (i in 0 until sections) {
        val cachedHit = cached[i]
        if (cachedHit != null) { out.add(cachedHit); continue }
        val styleKw = footageStyleKeywords(styleHint)
        val kw = listOfNotNull(keywords.getOrNull(i), styleKw.ifEmpty { null })
            .joinToString(" ").ifEmpty { fallbackKw[(keyBase.hashCode() + i).mod(fallbackKw.size)] }
        onProgress("找实景素材 ${i + 1}/$sections：$kw")
        val hit = try { wikimediaFootage(kw, video = false) } catch (_: Exception) { null }
            ?: try { openverseFootage(kw) } catch (_: Exception) { null }
            ?: extraFootage(kw, styleHint)
            ?: try { wikimediaFootage(kw, video = true) } catch (_: Exception) { null }
            ?: try { wikimediaFootage(fallbackKw[i % fallbackKw.size], video = false) } catch (_: Exception) { null }
        if (hit != null) {
            out.add(hit)
            if (dir != null) try {
                ImageIO.write(hit.img, "jpg", File(dir, "$keyBase-$i.jpg"))
                File(dir, "$keyBase-$i.txt").writeText(hit.credit)
            } catch (_: Exception) {}
        }
    }
    return out
}

/* ---- AI MV v2: one real image per lyric line, by line mood/meaning ---- */

/** Mood/meaning lexicon fallback (EN + ZH) when no AI keywords arrive. */
private val moodLexicon: List<Pair<List<String>, String>> = listOf(
    listOf("night", "moon", "star", "midnight", "夜", "月亮", "星星", "星空") to "night sky stars",
    listOf("rain", "storm", "雨", "雷") to "rainy street window",
    listOf("sea", "ocean", "wave", "beach", "海", "浪", "沙滩") to "ocean waves beach",
    listOf("sun", "summer", "sunshine", "阳光", "夏天", "太阳") to "sunny summer field",
    listOf("snow", "winter", "cold", "雪", "冬天", "寒冷") to "snow winter landscape",
    listOf("city", "street", "neon", "城市", "街道", "霓虹") to "city street neon",
    listOf("love", "heart", "kiss", "爱", "心动", "拥抱") to "couple sunset silhouette",
    listOf("dream", "sleep", "梦", "睡") to "dreamy clouds sky",
    listOf("fire", "burn", "flame", "火", "燃烧") to "fire flames dark",
    listOf("wind", "breeze", "风") to "wind grass field",
    listOf("flower", "rose", "bloom", "花", "玫瑰") to "flowers bloom garden",
    listOf("road", "drive", "car", "highway", "公路", "开车", "远方") to "open road journey",
    listOf("dance", "party", "club", "跳舞", "派对", "舞池") to "dance party lights",
    listOf("lonely", "alone", "孤单", "寂寞", "一个人") to "lonely person window",
    listOf("happy", "smile", "joy", "快乐", "微笑", "开心") to "happy people sunshine",
    listOf("tear", "cry", "sad", "眼泪", "哭", "难过", "悲伤") to "rain window melancholy",
    listOf("sky", "cloud", "天空", "云") to "sky clouds sunset",
    listOf("mountain", "山") to "mountain landscape",
    listOf("river", "lake", "河", "湖") to "river lake reflection",
    listOf("forest", "tree", "森林", "树") to "forest trees light",
    listOf("home", "house", "家", "房间") to "cozy home interior",
    listOf("memory", "remember", "yesterday", "回忆", "记得", "昨天") to "old photograph nostalgia",
    listOf("light", "shine", "glow", "光", "闪耀") to "golden light bokeh",
    listOf("dark", "shadow", "黑暗", "影子") to "dark shadow moody",
    listOf("time", "forever", "时间", "永远") to "clock time passing",
    listOf("fly", "wings", "bird", "飞", "翅膀", "鸟") to "birds flying sky",
    listOf("wine", "drunk", "酒", "醉") to "wine glass evening",
    listOf("coffee", "cafe", "咖啡") to "coffee cafe window",
    listOf("train", "station", "火车", "车站") to "train station journey",
    listOf("autumn", "fall", "秋天", "落叶") to "autumn leaves park",
    listOf("spring", "春天", "樱花") to "spring cherry blossom"
)
private val fallbackScenes = listOf("night city lights", "ocean sunset waves",
    "rain window street", "mountain road sky", "golden field sunset", "city skyline dusk")

fun lineKeywordsHeuristic(line: String, index: Int): String {
    val low = line.lowercase()
    for ((words, kw) in moodLexicon) if (words.any { low.contains(it) }) return kw
    return fallbackScenes[index.mod(fallbackScenes.size)]
}

/** AI keywords per line, chunked; missing lines fall back to the lexicon.
 *  AI only writes search keywords — images are always real photos. */
private fun aiLineKeywords(song: Song, ai: AiConfig?, styleHint: String): List<String> {
    val cues = song.cues
    val out = MutableList(cues.size) { lineKeywordsHeuristic(cues[it].en + " " + cues[it].zh, it) }
    val chunk = 24
    var start = 0
    while (start < cues.size) {
        val part = cues.subList(start, minOf(cues.size, start + chunk))
        val numbered = part.mapIndexed { i, c ->
            "${start + i + 1}. ${c.en.ifBlank { c.zh }}${if (c.zh.isNotBlank() && c.en.isNotBlank()) " (${c.zh})" else ""}"
        }.joinToString("\n")
        val prompt = "Song: ${song.title} by ${song.artist}. Lyric lines:\n$numbered\n" +
            (if (styleHint.isNotBlank()) "Visual style requirement: $styleHint. Bias every line toward it.\n" else "") +
            "For EACH numbered line, output the same number then 2-4 English stock-photo " +
            "search keywords for a REAL photo matching that line's mood and meaning " +
            "(concrete scene, no people names, no text). Format: \"1. keywords\". " +
            "Output exactly ${part.size} lines, nothing else."
        try {
            val text = aiText(ai, prompt)
            for (raw in text.lines()) {
                val m = Regex("""^\s*(\d+)[.)、:：]\s*(.+)$""").find(raw) ?: continue
                val idx = m.groupValues[1].toInt() - 1
                val kw = m.groupValues[2].trim().trim('-', '*', '"')
                if (idx in out.indices && kw.isNotEmpty() && kw.length < 80 &&
                    kw.all { it.code < 128 }) out[idx] = kw
            }
        } catch (_: Exception) { /* lexicon fallback already in place */ }
        start += chunk
    }
    return out
}

private fun downscale(img: BufferedImage, maxW: Int): BufferedImage {
    if (img.width <= maxW) return img
    val nh = (img.height.toFloat() * maxW / img.width).toInt().coerceAtLeast(1)
    val out = BufferedImage(maxW, nh, BufferedImage.TYPE_INT_RGB)
    out.createGraphics().apply {
        setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
            java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        drawImage(img, 0, 0, maxW, nh, null); dispose()
    }
    return out
}

/** One real image per lyric line (mood/meaning matched), with credits.
 *  Real photos only: Wikimedia Commons / Openverse CC0, public domain or
 *  CC BY; AI (custom or free) only writes search keywords, never images.
 *  Cached per line; concurrent fetch (4 workers); a line whose search
 *  fails reuses the nearest fetched image so every line still has one. */
fun realFootagePerLine(song: Song, cacheDir: File?, ai: AiConfig? = null,
                       styleHint: String = "",
                       onProgress: (String) -> Unit = {}): List<Footage> {
    if (song.cues.isEmpty()) return realFootageImages(song, cacheDir, ai, styleHint, onProgress)
    val n = song.cues.size
    val keyBase = (song.title + "|" + song.artist + "|" + styleHint + "|lines" + n + "|" +
        (song.cues.firstOrNull()?.en ?: "")).hashCode().toUInt().toString(16)
    val dir = cacheDir?.let { File(it, "real-footage").apply { mkdirs() } }
    fun cacheFile(i: Int, ext: String) = dir?.let { File(it, "$keyBase-line-$i.$ext") }
    val results = arrayOfNulls<Footage>(n)
    for (i in 0 until n) {
        val f = cacheFile(i, "jpg"); val t = cacheFile(i, "txt")
        if (f != null && f.exists() && t != null && t.exists()) {
            try {
                val frames = mutableListOf<BufferedImage>()
                var j = 0
                while (true) {
                    val ff = cacheFile(i, "f$j.jpg") ?: break
                    if (!ff.exists()) break
                    frames.add(ImageIO.read(ff)); j++
                }
                results[i] = Footage(ImageIO.read(f), t.readText(), frames)
            } catch (_: Exception) {}
        }
    }
    if (results.all { it != null }) return results.filterNotNull()
    onProgress("AI MV：逐句分析歌词情绪/含义（$n 句）…")
    val keywords = aiLineKeywords(song, ai, styleHint)
    val styleKw = footageStyleKeywords(styleHint)
    // group lines by keyword so repeated moods get different photos from one search
    val byKw = (0 until n).filter { results[it] == null }
        .groupBy { listOf(keywords[it], styleKw).filter { s -> s.isNotEmpty() }.joinToString(" ") }
    val done = java.util.concurrent.atomic.AtomicInteger(results.count { it != null })
    val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
    val futures = byKw.entries.map { (kw, idxs) ->
        pool.submit {
            val need = idxs.size
            // real video/gif first (loops per line), real stills fill the rest
            var hits = try { wikimediaAnimatedList(kw, limit = need) } catch (_: Exception) { emptyList() }
            if (hits.size < need) hits = hits +
                (try { wikimediaFootageList(kw, video = false, limit = need - hits.size) } catch (_: Exception) { emptyList() })
                    .ifEmpty { try { openverseFootageList(kw, limit = need - hits.size) } catch (_: Exception) { emptyList() } }
                    .ifEmpty { extraFootageList(kw, styleHint, need - hits.size) }
            if (hits.isEmpty()) hits =
                try { wikimediaFootageList(fallbackScenes[idxs[0].mod(fallbackScenes.size)], video = false, limit = need) } catch (_: Exception) { emptyList() }
            idxs.forEachIndexed { j, i ->
                val hit = hits.getOrNull(j) ?: hits.lastOrNull()
                if (hit != null) {
                    val scaled = Footage(downscale(hit.img, 1100), hit.credit, hit.frames, hit.frameMs)
                    results[i] = scaled
                    val f = cacheFile(i, "jpg"); val t = cacheFile(i, "txt")
                    if (f != null && t != null) try {
                        ImageIO.write(scaled.img, "jpg", f); t.writeText(scaled.credit)
                        scaled.frames.forEachIndexed { j, fr ->
                            cacheFile(i, "f$j.jpg")?.let { ImageIO.write(fr, "jpg", it) }
                        }
                    } catch (_: Exception) {}
                }
                val d = done.incrementAndGet()
                onProgress("逐句实景素材 $d/$n：第 ${i + 1} 句「${keywords[i]}」")
            }
        }
    }
    futures.forEach { try { it.get() } catch (_: Exception) {} }
    pool.shutdown()
    // fill gaps with nearest fetched image (every line keeps an image + credit)
    var last: Footage? = results.firstOrNull { it != null }
    for (i in 0 until n) {
        if (results[i] != null) last = results[i] else results[i] = last
    }
    last = results.lastOrNull { it != null }
    for (i in n - 1 downTo 0) {
        if (results[i] != null) last = results[i] else results[i] = last
    }
    return results.filterNotNull()
}

/** Decode an animated GIF's frames (composited, downscaled, capped). */
private fun gifFrames(bytes: ByteArray, maxFrames: Int = 18): List<BufferedImage> {
    return try {
        val readers = ImageIO.getImageReadersByFormatName("gif")
        if (!readers.hasNext()) return emptyList()
        val reader = readers.next()
        reader.input = ImageIO.createImageInputStream(bytes.inputStream())
        val count = reader.getNumImages(true)
        if (count < 2) return emptyList()
        val step = maxOf(1, count / maxFrames)
        val w = reader.getWidth(0); val h = reader.getHeight(0)
        val canvas = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val out = mutableListOf<BufferedImage>()
        var i = 0
        while (i < count && out.size < maxFrames) {
            val frame = reader.read(i)
            canvas.createGraphics().apply { drawImage(frame, 0, 0, null); dispose() }
            if (i % step == 0) {
                val copy = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                copy.createGraphics().apply { drawImage(canvas, 0, 0, null); dispose() }
                out.add(downscale(copy, 720))
            }
            i++
        }
        reader.dispose()
        if (out.size >= 3) out else emptyList()
    } catch (_: Exception) { emptyList() }
}

/** Real animated footage per keyword: Wikimedia GIFs first, then real
 *  video clips (frames extracted with ffmpeg). Same license filter
 *  (CC0 / public domain / CC BY). Never generated imagery. */
private fun wikimediaAnimatedList(kw: String, limit: Int): List<Footage> {
    val out = mutableListOf<Footage>()
    for (kind in listOf("gif", "video")) {
        if (out.size >= limit) break
        val q = kw + if (kind == "video") " filetype:video" else " filetype:bitmap"
        val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
            "&generator=search&gsrnamespace=6&gsrlimit=10&gsrsearch=" + enc(q) +
            "&prop=imageinfo&iiprop=" + enc("url|size|mime|extmetadata") + "&iiurlwidth=720"
        val pages = try {
            Json.parse(httpText(url)).asObj()?.get("query").asObj()?.get("pages").asObj()
        } catch (_: Exception) { null } ?: continue
        for ((_, v) in pages) {
            if (out.size >= limit) break
            val page = v.asObj()
            val info = page?.get("imageinfo").asArr()?.firstOrNull().asObj()
            val mime = info.optString("mime")
            val meta = info?.get("extmetadata").asObj()
            val license = meta?.get("LicenseShortName").asObj().optString("value")
            if (!licenseOk(license)) continue
            val title = page.optString("title").removePrefix("File:")
            val artist = stripHtml(meta?.get("Artist").asObj().optString("value")).ifEmpty { "Unknown" }
            val descUrl = info.optString("descriptionurl")
            val size = info.optLong("size")
            try {
                if (kind == "gif") {
                    if (mime != "image/gif" || size < 50_000 || size > 8_000_000) continue
                    val conn = URL(info.optString("url")).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000; conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB-desktop")
                    val bytes = conn.inputStream.use { it.readBytes() }
                    val frames = gifFrames(bytes)
                    if (frames.isEmpty()) continue
                    out.add(Footage(frames[0],
                        "Wikimedia Commons · $title · $artist · $license · $descUrl（GIF）",
                        frames))
                } else {
                    if (!mime.startsWith("video/") || size < 300_000 || size > 12_000_000) continue
                    val tmp = File.createTempFile("footage", ".video")
                    try {
                        val conn = URL(info.optString("url")).openConnection() as HttpURLConnection
                        conn.connectTimeout = 15000; conn.readTimeout = 60000
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB-desktop")
                        conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                        val frames = Ffmpeg.extractFrames(tmp)
                        if (frames.size < 4) continue
                        out.add(Footage(frames[0],
                            "Wikimedia Commons · $title · $artist · $license · $descUrl（真实视频）",
                            frames))
                    } finally { tmp.delete() }
                }
            } catch (_: Exception) { continue }
        }
    }
    return out
}

/** Switchable AI video-background provider (Android parity). Default is the
 *  offline procedural engine; CogVideoX-Flash optional with user's own key. */
interface VideoBgProvider {
    val label: String
    fun generate(prompt: String, apiKey: String, cancelled: () -> Boolean,
                 onStatus: (String) -> Unit): ByteArray?
}
fun seaBgPrompt(song: Song): String {
    val lines = song.cues.take(6).joinToString(" ") { it.zh.ifEmpty { it.en } }.take(120)
    return ("深蓝夜海，巨大满月，星空，海面纸船与涟漪，冷蓝月光，慢推镜漂移，" +
        "低饱和，高对比，无人物，无文字，无水印，16:9。歌词意境：$lines").take(500)
}
object CogVideoXProvider : VideoBgProvider {
    override val label = "智谱 CogVideoX-Flash"
    private fun http(url: String, key: String, body: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
        if (c.responseCode !in 200..299) throw Exception("CogVideoX ${c.responseCode}：${text.take(160)}")
        return text
    }
    override fun generate(prompt: String, apiKey: String, cancelled: () -> Boolean,
                          onStatus: (String) -> Unit): ByteArray? {
        if (apiKey.isBlank()) return null
        onStatus("CogVideoX 提交生成任务…")
        val body = """{"model":"cogvideox-flash","prompt":"${jsonEsc(prompt.take(500))}","quality":"quality","with_audio":false,"size":"1920x1080","fps":30}"""
        val task = Json.parse(http("https://open.bigmodel.cn/api/paas/v4/videos/generations", apiKey, body)).asObj()
        val id = task?.optString("id")?.ifEmpty { null } ?: throw Exception("CogVideoX 未返回任务 id")
        val deadline = System.currentTimeMillis() + 10 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) { onStatus("已取消 AI 背景生成，用程序化动画"); return null }
            Thread.sleep(8000)
            val r = Json.parse(http("https://open.bigmodel.cn/api/paas/v4/async-result/$id", apiKey, null)).asObj()
            when (r?.optString("task_status")) {
                "SUCCESS" -> {
                    val url = r["video_result"].asArr()?.firstOrNull()?.asObj()?.optString("url") ?: ""
                    if (url.isEmpty()) throw Exception("CogVideoX 成功但无视频地址")
                    onStatus("CogVideoX 生成完成，下载背景片段…")
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 20000; c.readTimeout = 120000
                    return c.inputStream.use { it.readBytes() }
                }
                "FAIL" -> throw Exception("CogVideoX 生成失败")
                else -> onStatus("CogVideoX 排队/生成中…（可取消，失败自动降级程序化动画）")
            }
        }
        throw Exception("CogVideoX 生成超时")
    }
}
