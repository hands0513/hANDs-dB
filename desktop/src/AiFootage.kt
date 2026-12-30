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

data class AiConfig(val baseUrl: String = "", val model: String = "", val apiKey: String = "") {
    val valid: Boolean get() = baseUrl.startsWith("http") && model.isNotBlank() && apiKey.isNotBlank()
}

fun aiChat(ai: AiConfig, prompt: String): String? {
    val url = if (ai.baseUrl.trimEnd('/').endsWith("/chat/completions")) ai.baseUrl.trim()
        else ai.baseUrl.trimEnd('/') + "/chat/completions"
    val body = "{\"model\":\"${jsonEsc(ai.model)}\",\"messages\":[{\"role\":\"user\",\"content\":\"${jsonEsc(prompt)}\"}]}"
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.setRequestProperty("Content-Type", "application/json")
    conn.setRequestProperty("Authorization", "Bearer ${ai.apiKey}")
    conn.connectTimeout = 30000; conn.readTimeout = 90000
    conn.doOutput = true
    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
    val code = conn.responseCode
    val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
        ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
    if (code !in 200..299) error("AI 接口 $code: ${text.take(200)}")
    val root = Json.parse(text).asObj()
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

data class Footage(val img: BufferedImage, val credit: String)

/** Style preset -> English search keywords (selection); grade in Render. */
fun footageStyleKeywords(style: String): String = when {
    style.contains("夜景") || style.contains("霓虹") -> "neon night city"
    style.contains("海边") || style.contains("日落") -> "ocean sunset beach"
    style.contains("雨") -> "rainy street"
    style.contains("山野") || style.contains("公路") -> "mountain road"
    style.contains("复古") || style.contains("胶片") -> "vintage film street"
    style.contains("黑白") || style.contains("极简") -> "minimal architecture"
    style.contains("森林") || style.contains("晨雾") -> "forest fog"
    style.contains("天台") || style.contains("城市") -> "city skyline rooftop"
    style.isNotBlank() && style.all { it.code < 128 } -> style.trim()
    else -> ""
}

private fun licenseOk(name: String): Boolean {
    val n = name.lowercase()
    if (n.contains("nc") || n.contains("nd") || n.contains("sa")) return false
    return n.contains("cc0") || n.contains("public domain") || n.contains("cc by")
}
private fun stripHtml(s: String): String =
    s.replace(Regex("<[^>]+>"), "").replace("&amp;", "&").trim()

private fun wikimediaFootage(kw: String, video: Boolean): Footage? {
    val q = kw + if (video) " filetype:video" else " filetype:bitmap"
    val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json" +
        "&generator=search&gsrnamespace=6&gsrlimit=10&gsrsearch=" + enc(q) +
        "&prop=imageinfo&iiprop=" + enc("url|size|mime|extmetadata") + "&iiurlwidth=1280"
    val pages = Json.parse(httpText(url)).asObj()?.get("query").asObj()?.get("pages").asObj() ?: return null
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
            return Footage(img, "Wikimedia Commons · $title · $artist · $license · $descUrl")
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
                return Footage(frame, "Wikimedia Commons · $title · $artist · $license · $descUrl（视频帧）")
            } finally { tmp.delete() }
        }
    }
    return null
}

private fun openverseFootage(kw: String): Footage? {
    val url = "https://api.openverse.org/v1/images/?q=" + enc(kw) +
        "&license=cc0,pdm,by&page_size=8&size=large"
    val results = Json.parse(httpText(url)).asObj()?.get("results").asArr() ?: return null
    for (r in results) {
        val o = r.asObj()
        val imgUrl = o.optString("url")
        if (imgUrl.isEmpty()) continue
        val img = loadImage(imgUrl) ?: continue
        if (img.width < 640) continue
        val credit = "Openverse · ${o.optString("title")} · ${o.optString("creator")} · " +
            "CC ${o.optString("license").uppercase()} · ${o.optString("foreign_landing_url")}"
        return Footage(img, credit)
    }
    return null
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
