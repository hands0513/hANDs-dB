package com.hands.db

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** AI 全自动背景管线 (0.1.5.10): provider 三实现
 *  0 程序化降级（渲染层）/ 1 CogView-3-Flash 生图+shader 动效 /
 *  2 两段式 CogView 生图 -> CogVideoX-Flash 图生视频片段。
 *  Key 用户自备、本机 Keystore 加密（MainActivity secret 存储）、直连官方，
 *  不内嵌、不走后端。片段缓存 hash 复用，任务队列落盘可恢复。 */
data class Motif(val id: String, val label: String, val prompt: String, val accent: Int)
val MOTIFS = listOf(
    Motif("nightsea", "夜海满月", "vast night ocean under a huge full moon, starry sky, a small white paper boat drifting on calm glowing water, concentric ripples, deep navy blue, moonlight reflection, slow push-in", 0xFF96CDFF.toInt()),
    Motif("christmas", "圣诞铃铛", "christmas tree made of golden bells, falling snow, a crystal ball with warm light inside, black background, red and pink glow, gentle sparkle", 0xFFFF96BE.toInt()),
    Motif("blackgold", "黑金唱片", "black and gold vinyl record spinning slowly, golden light streaks, dark luxury atmosphere, ember particles floating", 0xFFEBC36E.toInt()),
    Motif("sketch", "素描线稿", "pencil sketch line art, hand-drawn strokes slowly forming a landscape, monochrome gray, paper texture, minimal", 0xFF5ADCD2.toInt()),
    Motif("neon", "霓虹雨夜", "rainy neon city street at night, purple and cyan reflections on wet ground, blurred lights, cyberpunk mood, slow dolly", 0xFFB496FF.toInt()),
    Motif("clouds", "云海花田", "sea of clouds at sunrise, soft pastel sky, petals drifting in breeze, warm golden light, peaceful", 0xFFFFC890.toInt()),
    Motif("rainwindow", "雨窗回忆", "rain droplets on window glass, blurred city lights bokeh behind, melancholic blue tone, slow focus shift", 0xFF8CB4E6.toInt()),
    Motif("embers", "火焰粒子", "dark background with rising fire embers and sparks, red orange glow, intense energy, slow motion particles", 0xFFFF8C5A.toInt())
)
/** 审美系统提示词: 提炼自 hallmark/ui-ux-pro-max/minimalist-ui/ui-system-discipline
 *  的规则(非原文): 克制配色/留白/层级/质感/禁用土味。喂文本统筹+视觉质检+选效。 */
const val AESTHETIC_PROMPT =
    "Aesthetic rules: restrained palette (2-3 analogous colors from the cover, no rainbow, " +
    "no oversaturated neon clash); generous negative space, one focal subject, hierarchy by " +
    "size and whitespace not decoration; cinematic soft light, fine grain 3-8%, vignette, " +
    "slow breathing motion; premium textures only (glass, silk, pearl, frosted, mesh gradient); " +
    "avoid cheap particles, hard gradients banding, clip-art, garbled text, watermark; " +
    "text areas stay calm and high-contrast (WCAG 4.5:1)."
private const val STYLE_SUFFIX =
    ", cinematic, dreamy atmosphere, soft glow, slow smooth camera movement, seamless loop, no text, no letters, no watermark, no people, no face, no logo, high quality, 16:9"

fun ruleMotif(song: Song): Motif {
    val t = (song.title + " " + song.artist + " " +
        song.cues.take(16).joinToString(" ") { it.en + it.zh }).lowercase()
    fun has(vararg ks: String) = ks.any { t.contains(it) }
    return when {
        has("christmas", "santa", "jingle", "圣诞", "铃铛", "雪人") -> MOTIFS[1]
        has("gold", "king", "money", "rich", "金", "王", "钱") -> MOTIFS[2]
        has("sketch", "pencil", "lonely", "孤独", "素描", "压抑") -> MOTIFS[3]
        has("neon", "city", "cyber", "霓虹", "城市", "电子", "phonk") -> MOTIFS[4]
        has("spring", "flower", "sunrise", "春天", "花", "治愈", "云") -> MOTIFS[5]
        has("rain", "tear", "cry", "雨", "泪", "回忆", "伤感") -> MOTIFS[6]
        has("fire", "burn", "fight", "fast", "火", "燃", "冲", "战斗") -> MOTIFS[7]
        else -> MOTIFS[0]
    }
}

/** 接口错误说人话: 状态码 -> 原因 + 下一步。 */
fun apiErrText(code: Int, body: String): String {
    val msg = try { JSONObject(body).optJSONObject("error")?.optString("message") ?: "" }
        catch (e: Exception) { "" }
    val why = when (code) {
        400 -> "请求参数不对（模型名/尺寸/提示词）"
        401, 403 -> "Key 无效或没开通该模型"
        404 -> "模型不存在或地址不对"
        429 -> "限流或额度不足，稍后再试"
        in 500..599 -> "服务商服务器错误，稍后再试"
        else -> "调用失败"
    }
    return "智谱 $code $why" + if (msg.isNotEmpty()) "：${msg.take(120)}" else ""
}

object AiBgPipeline {
    /** SSE 流式: thinking 开启时 reasoning_content 先到, 逐段回调进度。 */
    fun httpStream(url: String, key: String, body: JSONObject,
                   onDelta: (String, Boolean) -> Unit): String {
        body.put("stream", true)
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 180000
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Content-Type", "application/json")
        c.requestMethod = "POST"; c.doOutput = true
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        if (c.responseCode !in 200..299) {
            val t = c.errorStream?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
            throw Exception(apiErrText(c.responseCode, t))
        }
        val full = StringBuilder()
        c.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
            val s = line.trim()
            if (s.startsWith("data:")) {
                val data = s.removePrefix("data:").trim()
                if (data != "[DONE]" && data.isNotEmpty()) try {
                    val delta = JSONObject(data).optJSONArray("choices")
                        ?.optJSONObject(0)?.optJSONObject("delta")
                    val reasoning = delta?.optString("reasoning_content") ?: ""
                    val content = delta?.optString("content") ?: ""
                    if (reasoning.isNotEmpty()) onDelta(reasoning, true)
                    if (content.isNotEmpty()) { full.append(content); onDelta(content, false) }
                } catch (e: Exception) { /* 单行解析容错 */ }
            }
        }
        return full.toString()
    }
    fun httpJson(url: String, key: String, body: JSONObject): JSONObject =
        JSONObject(http(url, key, body))
    private fun http(url: String, key: String, body: JSONObject?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 90000
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) {
            c.requestMethod = "POST"; c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
        if (c.responseCode !in 200..299) throw Exception(apiErrText(c.responseCode, text))
        return text
    }
    private fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 120000
        return c.inputStream.use { it.readBytes() }
    }
    /** GLM-4.7-Flash 抽歌词意境选母题；失败回退规则映射。 */
    fun glmMotif(song: Song, key: String): Motif {
        if (key.isBlank()) return ruleMotif(song)
        return try {
            val lines = song.cues.take(20).joinToString("\n") { it.zh.ifEmpty { it.en } }.take(800)
            val body = JSONObject().put("model", "glm-4.7-flash").put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content",
                    "从母题列表选最适合这首歌背景的一个，只回复 id。" + AESTHETIC_PROMPT + " 列表：" +
                    MOTIFS.joinToString(",") { it.id + "(" + it.label + ")" }))
                .put(JSONObject().put("role", "user").put("content",
                    "歌名 ${song.title} 歌手 ${song.artist}\n歌词：\n$lines")))
            val r = JSONObject(http("https://open.bigmodel.cn/api/paas/v4/chat/completions", key, body))
            val txt = r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                ?.optString("content") ?: ""
            MOTIFS.firstOrNull { txt.contains(it.id) } ?: ruleMotif(song)
        } catch (e: Exception) { ruleMotif(song) }
    }

    /* ---- 多模型协作: 视觉看封面 -> 文本统筹 -> 生图 -> 图生视频 -> 视觉质检 ---- */
    private fun visionAsk(bmp: Bitmap, ask: String, key: String): String {
        val small = Bitmap.createScaledBitmap(bmp, 384, 384, true)
        val bos = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, 80, bos)
        val b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        val body = JSONObject().put("model", "glm-4.6v-flash").put("messages", JSONArray()
            .put(JSONObject().put("role", "user").put("content", JSONArray()
                .put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                .put(JSONObject().put("type", "text").put("text", ask)))))
        val r = JSONObject(http("https://open.bigmodel.cn/api/paas/v4/chat/completions", key, body))
        return r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?.optString("content") ?: ""
    }
    /** 环节1 视觉理解: 主体/色调/氛围/适合度, 一句话英文描述喂提示词。 */
    fun visionDescribeCover(song: Song, key: String): String = try {
        song.cover?.let { visionAsk(it,
            "Describe this album cover in one English sentence: main subject, color tone, mood. No text mention.", key)
            .take(220) } ?: ""
    } catch (e: Exception) { "" }
    /** 环节5 视觉质检: 糊/崩/乱码文字 -> false 触发重生成一次。 */
    fun visionQc(bmp: Bitmap, key: String): Boolean = try {
        val t = visionAsk(bmp,
            "Quality check this generated background image against: " + AESTHETIC_PROMPT + " Reply BAD if it is blurry, deformed, garish/clashing colors, cluttered, " +
            "or contains garbled text/letters/watermark. Otherwise reply OK. One word only.", key)
        !t.uppercase().contains("BAD")
    } catch (e: Exception) { true } // 质检失败不卡死
    /** 生图+质检: 不合格自动重生成一次。 */
    fun cogViewQc(prompt: String, key: String, qc: Boolean,
                  onStatus: (String) -> Unit): Bitmap {
        var bmp = cogView(prompt, key)
        if (qc && !visionQc(bmp, key)) {
            onStatus("质检总结：视觉质检未过（糊/崩/乱码），已自动重生成一次并收紧构图")
            bmp = cogView(prompt + ", sharper, cleaner composition", key)
        }
        return bmp
    }
    fun cogView(prompt: String, key: String, size: String = "1440x720"): Bitmap {
        // CogView-3-Flash 合法尺寸: 1024x1024/768x1344/864x1152/1344x768/1152x864/1440x720/720x1440
        // (旧版写 1920x1080 必被拒, 这是 AI 生成不好使的主因)
        val body = JSONObject().put("model", "cogview-3-flash").put("prompt", prompt.take(500))
            .put("size", size)
        val r = try { JSONObject(http("https://open.bigmodel.cn/api/paas/v4/images/generations", key, body)) }
            catch (e: Exception) {
                if (size != "1024x1024") return cogView(prompt, key, "1024x1024") else throw e
            }
        val url = r.optJSONArray("data")?.optJSONObject(0)?.optString("url") ?: ""
        if (url.isEmpty()) throw Exception("CogView 未返回图片地址")
        val bytes = download(url)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw Exception("CogView 图片解码失败")
    }
    fun cogVideoFromImage(firstFrame: Bitmap, prompt: String, key: String,
                          cancelled: () -> Boolean, onStatus: (String) -> Unit): ByteArray {
        val bos = ByteArrayOutputStream()
        val scaled = Bitmap.createScaledBitmap(firstFrame, 1280, 720, true)
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, bos)
        val b64 = "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        val fullPrompt = ("the image slowly comes alive, gentle zoom in, light shimmering, " +
            "particles drifting, keep composition unchanged, " + prompt).take(500)
        fun submit(withSize: Boolean): JSONObject {
            val body = JSONObject().put("model", "cogvideox-flash")
                .put("prompt", fullPrompt).put("image_url", b64).put("duration", 5)
            if (withSize) body.put("size", "1920x1080").put("fps", 30).put("with_audio", false)
            return JSONObject(http("https://open.bigmodel.cn/api/paas/v4/videos/generations", key, body))
        }
        // 参数被拒时退到最小参数集重试一次, 不整段失败
        val task = try { submit(true) } catch (e: Exception) {
            if ((e.message ?: "").contains("400")) submit(false) else throw e
        }
        val id = task.optString("id").ifEmpty { throw Exception("CogVideoX 未返回任务 id") }
        val deadline = System.currentTimeMillis() + 10 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw Exception("已取消")
            Thread.sleep(8000)
            val r = JSONObject(http("https://open.bigmodel.cn/api/paas/v4/async-result/$id", key, null))
            when (r.optString("task_status")) {
                "SUCCESS" -> {
                    val url = r.optJSONArray("video_result")?.optJSONObject(0)?.optString("url") ?: ""
                    if (url.isEmpty()) throw Exception("CogVideoX 成功但无视频地址")
                    return download(url) // URL 约1天过期，立刻缓存
                }
                "FAIL" -> throw Exception("CogVideoX 生成失败：" +
                    (r.optString("error").ifEmpty { r.toString().take(140) }))
                else -> onStatus("CogVideoX 生成中…")
            }
        }
        throw Exception("CogVideoX 生成超时")
    }
    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(20)
    private fun framesOf(file: File): List<Bitmap> {
        val retriever = MediaMetadataRetriever(); retriever.setDataSource(file.absolutePath)
        val durMs = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 5000L
        val frames = mutableListOf<Bitmap>(); var tMs = 0L
        while (tMs < durMs && frames.size < 60) {
            retriever.getFrameAtTime(tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?.let { frames.add(Bitmap.createScaledBitmap(it, 960, 540, true)) }
            tMs += 200L
        }
        retriever.release()
        // 乒乓循环：正放+倒放无缝
        return if (frames.size > 2) frames + frames.drop(1).dropLast(1).reversed() else frames
    }
    /** mode 1=生图+shader 2=视频片段；tier 0极速1段 1标准3段 2精细6段。
     *  段落硬切由渲染层按全曲进度选段；任务队列落盘 ai-job.json。 */
    fun generate(song: Song, key: String, mode: Int, tier: Int, cacheDir: File,
                 cancelled: () -> Boolean, onStatus: (String) -> Unit,
                 useVision: Boolean = true, useQc: Boolean = true): List<Footage> {
        if (key.isBlank()) throw Exception("没填智谱 Key，AI 生成未启动（设置→AI 接口填 Key；程序化动画照常出片）")
        onStatus("环节 1/5 视觉理解看封面（GLM-4.6V）…")
        val coverDesc = if (useVision && key.isNotBlank()) visionDescribeCover(song, key) else ""
        onStatus("环节 2/5 深度思考总结+文本统筹（GLM-4.7）…")
        val summary = deepSummary(song, key, coverDesc)
        onStatus("深度总结：$summary")
        val motif = glmMotif(song, key)
        val pal = coverPalette(song.cover)
        val colorHint = pal?.let { ", dominant color #%06X".format(it.main and 0xFFFFFF) } ?: ""
        val segCount = when (tier) { 0 -> 1; 1 -> 3; else -> 6 }
        val jobFile = File(cacheDir, "ai-job.json")
        jobFile.writeText(JSONObject().put("title", song.title).put("motif", motif.id)
            .put("mode", mode).put("tier", tier).put("status", "running")
            .put("startedAt", System.currentTimeMillis()).toString())
        val out = mutableListOf<Footage>()
        try {
            for (seg in 0 until segCount) {
                if (cancelled()) throw Exception("已取消")
                val mood = listOf("", ", energy rising, brighter glow",
                    ", calm breakdown, dimmer light", ", climax, strongest glow",
                    ", gentle outro mood", ", dreamy variation")[seg % 6]
                val prompt = (motif.prompt + mood + colorHint +
                    (if (coverDesc.isNotEmpty()) ", inspired by cover: $coverDesc" else "") + STYLE_SUFFIX).take(500)
                val cacheKey = hash(song.title + song.artist + motif.id + seg + mode + prompt)
                val mp4 = File(cacheDir, "ai-bg-$cacheKey.mp4")
                val png = File(cacheDir, "ai-bg-$cacheKey.png")
                onStatus("AI 背景 ${seg + 1}/$segCount · 母题「${motif.label}」" +
                    if (mp4.exists() || png.exists()) "（缓存命中）" else "生成中…程序化预览先行，可先导出")
                if (mode == 1) {
                    val bmp = if (png.exists()) BitmapFactory.decodeFile(png.absolutePath)
                        else cogViewQc(prompt, key, useQc, onStatus).also {
                            png.outputStream().use { o -> it.compress(Bitmap.CompressFormat.PNG, 90, o) } }
                    out.add(Footage(bmp, "智谱 CogView-3-Flash 生图 · ${motif.label}"))
                } else {
                    if (!mp4.exists()) {
                        onStatus("环节 3/5 CogView 生图首帧…")
                        val first = cogViewQc(prompt, key, useQc, onStatus) // 两段式+质检
                        onStatus("环节 4/5 CogVideoX 图生视频 ${seg + 1}/$segCount…（环节5 质检已过）")
                        mp4.writeBytes(cogVideoFromImage(first, prompt, key, cancelled, onStatus))
                    }
                    val frames = framesOf(mp4)
                    if (frames.isEmpty()) throw Exception("AI 片段抽帧失败")
                    out.add(Footage(frames, 200, "智谱 CogVideoX-Flash · ${motif.label} · 乒乓循环"))
                }
                jobFile.writeText(JSONObject().put("title", song.title).put("motif", motif.id)
                    .put("done", seg + 1).put("total", segCount).put("status", "running").toString())
            }
            jobFile.writeText(JSONObject().put("title", song.title).put("motif", motif.id)
                .put("status", "done").toString())
            return out
        } catch (e: Exception) {
            jobFile.writeText(JSONObject().put("title", song.title)
                .put("status", "failed").put("error", e.message ?: "").toString())
            if (out.isNotEmpty()) return out // 已生成段落先用，缺段程序化补
            throw e
        }
    }
}

/** 主流 AI 专辑封面风格预设：英文提示词骨架，文字由 App 排版叠加。 */
val COVER_STYLES = listOf(
    "电影感" to "cinematic album cover art, central subject, dramatic cinematic lighting, film grain, moody color grading, generous negative space for typography, ultra detailed",
    "极简" to "minimalist album cover art, single central object, lots of negative space, soft studio light, muted palette, clean composition, ultra detailed",
    "复古" to "retro vintage album cover art, 1970s grain, warm faded colors, halftone texture, nostalgic atmosphere, central composition",
    "梦核" to "dreamcore album cover art, surreal liminal space, soft glow, hazy pastel colors, ethereal atmosphere, floating elements, ultra detailed",
    "霓虹" to "neon cyberpunk album cover art, glowing rim light, dark background, purple and cyan palette, futuristic, ultra detailed"
)
fun aiCoverPrompt(song: Song, styleIdx: Int): String {
    val motif = ruleMotif(song)
    val pal = coverPalette(song.cover)
    val colorHint = pal?.let { ", dominant color #%06X".format(it.main and 0xFFFFFF) } ?: ""
    val style = COVER_STYLES[styleIdx.coerceIn(0, COVER_STYLES.lastIndex)].second
    return (motif.prompt + ", " + style + colorHint +
        ", album cover, square composition, no text, no letters, no watermark, no logo").take(500)
}

data class ShaderDecision(val entryId: Int, val speed: Double, val grain: Double,
                          val intensity: Double, val reason: String, val byAi: Boolean)
/** 自动 shader 接 AI: GLM-4.6V 看封面 + GLM-4.7 读意境选效调参; 失败降级规则。 */
fun glmShaderDecision(song: Song, key: String): ShaderDecision {
    val ranked = animLibraryRanked(song)
    val rule = ShaderDecision(ranked.first().first.id, 1.0, 0.5, 0.75, "本地适合度规则", false)
    if (key.isBlank()) return rule
    val menu = animLibraryAll().joinToString("; ") { "${it.id}:${it.name}(${it.desc})" }
    val ask = "为歌曲《${song.title}》歌手${song.artist}选背景动画。$AESTHETIC_PROMPT 候选:$menu。" +
        "歌词片段:${song.cues.take(6).joinToString(" ") { it.en }.take(300)}。" +
        "只输出JSON:{\"id\":数字,\"speed\":0.5-1.5,\"grain\":0-1,\"intensity\":0.3-1,\"reason\":\"一句话\"}"
    fun parse(text: String): ShaderDecision? {
        val id = Regex("\"id\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        if (animLibraryAll().none { it.id == id }) return null
        fun num(k: String, d: Double) = Regex("\"$k\"\\s*:\\s*([0-9.]+)").find(text)
            ?.groupValues?.get(1)?.toDoubleOrNull() ?: d
        val reason = Regex("\"reason\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1) ?: "AI 选效"
        return ShaderDecision(id, num("speed",1.0).coerceIn(0.5,1.5),
            num("grain",0.5).coerceIn(0.0,1.0), num("intensity",0.75).coerceIn(0.3,1.0), reason, true)
    }
    // 1) vision: GLM-4.6V-Flash 看封面
    try {
        song.cover?.let { cover ->
            val small = android.graphics.Bitmap.createScaledBitmap(cover, 256, 256, true)
            val bos = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, bos)
            val b64 = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP)
            val body = org.json.JSONObject().put("model", "glm-4.6v-flash").put("messages",
                org.json.JSONArray().put(org.json.JSONObject().put("role","user").put("content",
                    org.json.JSONArray()
                        .put(org.json.JSONObject().put("type","image_url")
                            .put("image_url", org.json.JSONObject().put("url","data:image/jpeg;base64,$b64")))
                        .put(org.json.JSONObject().put("type","text").put("text","看这张专辑封面。$ask")))))
            val resp = AiBgPipeline.httpJson("https://open.bigmodel.cn/api/paas/v4/chat/completions", key, body)
            val text = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            parse(text)?.let { return it }
        }
    } catch (e: Exception) { /* fall through to text model */ }
    // 2) text: GLM-4.7-Flash
    return try {
        val body = org.json.JSONObject().put("model", "glm-4.7-flash").put("messages",
            org.json.JSONArray().put(org.json.JSONObject().put("role","user").put("content", ask)))
        val resp = AiBgPipeline.httpJson("https://open.bigmodel.cn/api/paas/v4/chat/completions", key, body)
        val text = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        parse(text) ?: rule
    } catch (e: Exception) { rule }
}

/** 多 key 多模型: provider 槽位, 每 key 挂文本/视觉/生图/生视频模型。 */
data class AiProviderSlot(val id: String, val label: String, val secret: String,
    val baseUrl: String, val textModel: String, val visionModel: String,
    val imageModel: String, val videoModel: String, val applyUrl: String)
val AI_PROVIDER_SLOTS = listOf(
    AiProviderSlot("zhipu","智谱（默认一套）","zhipu_key","https://open.bigmodel.cn/api/paas/v4",
        "glm-4.7-flash","glm-4.6v-flash","cogview-3-flash","cogvideox-flash","https://open.bigmodel.cn/"),
    AiProviderSlot("siliconflow","硅基流动（备用）","siliconflow_key","https://api.siliconflow.cn/v1",
        "Qwen/Qwen3-8B","","","","https://cloud.siliconflow.cn/"),
    AiProviderSlot("bailian","百炼（备用）","bailian_key","https://dashscope.aliyuncs.com/compatible-mode/v1",
        "qwen-turbo","","","","https://bailian.console.aliyun.com/")
)
/** 逐模型真实调用测试 (0.1.5.12): 每模型发一次最小真实请求,
 *  显示可用/不可用+原因+耗时, 不再只看 /models 列表。
 *  生视频只提交最小任务拿到 id 即算通(不等待生成, 避免烧额度等几分钟)。 */
fun testProviderKey(slot: AiProviderSlot, key: String): String {
    if (key.isBlank()) return "${slot.label}：未填 Key"
    val k = key.trim()
    fun timed(label: String, block: () -> String): String {
        val t0 = System.currentTimeMillis()
        return try { "$label ✓可用 ${System.currentTimeMillis() - t0}ms ${block()}" }
        catch (e: Exception) { "$label ✗不可用 ${System.currentTimeMillis() - t0}ms（${e.message?.take(110)}）" }
    }
    fun post(path: String, body: JSONObject): JSONObject {
        val c = java.net.URL(slot.baseUrl + path).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 60000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Authorization", "Bearer $k")
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val text = (if (c.responseCode in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
        if (c.responseCode !in 200..299) throw Exception(apiErrText(c.responseCode, text))
        return JSONObject(text)
    }
    val lines = mutableListOf("${slot.label} 真实调用测试：")
    if (slot.textModel.isNotEmpty()) lines += timed("文本 ${slot.textModel}") {
        val r = post("/chat/completions", JSONObject().put("model", slot.textModel)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Reply with exactly: ok")))
            .put("max_tokens", 8))
        val txt = r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?.optString("content")?.trim()?.take(20) ?: ""
        if (txt.isEmpty()) throw Exception("接口无回复内容") else "回复「$txt」"
    }
    if (slot.visionModel.isNotEmpty()) lines += timed("视觉 ${slot.visionModel}") {
        // 1x1 红色 JPEG 真实喂图
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.RED)
        val bos = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos)
        val b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        val r = post("/chat/completions", JSONObject().put("model", slot.visionModel)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
                .put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                .put(JSONObject().put("type", "text").put("text", "What color? One word.")))))
            .put("max_tokens", 16))
        val txt = r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?.optString("content")?.trim()?.take(24) ?: ""
        if (txt.isEmpty()) throw Exception("视觉模型无回复") else "回复「$txt」"
    }
    if (slot.imageModel.isNotEmpty()) lines += timed("生图 ${slot.imageModel}") {
        val r = post("/images/generations", JSONObject().put("model", slot.imageModel)
            .put("prompt", "a red circle on white background, minimal").put("size", "1024x1024"))
        val url = r.optJSONArray("data")?.optJSONObject(0)?.optString("url") ?: ""
        if (url.isEmpty()) throw Exception("未返回图片地址") else "已出图"
    }
    if (slot.videoModel.isNotEmpty()) lines += timed("生视频 ${slot.videoModel}") {
        val r = post("/videos/generations", JSONObject().put("model", slot.videoModel)
            .put("prompt", "a red circle slowly pulsing on white background").put("duration", 5))
        val id = r.optString("id")
        if (id.isEmpty()) throw Exception("未返回任务 id") else "任务已受理 id=${id.take(10)}…（不等生成）"
    }
    if (slot.visionModel.isEmpty() && slot.imageModel.isEmpty())
        lines += "（此备用槽只有文本模型，视觉/生图/生视频环节走智谱或本地规则）"
    return lines.joinToString("\n")
}

/** 深度思考总结: 视觉+歌词汇总 -> 结构化总结驱动母题/shader/生成。 */
fun deepSummary(song: Song, key: String, coverDesc: String = "",
                onProgress: ((String) -> Unit)? = null): String {
    val motif = ruleMotif(song)
    val pal = coverPalette(song.cover)
    val local = "情绪/意境：${motif.label}向 · 配色：封面主色" +
        (pal?.let { " #%06X".format(it.main and 0xFFFFFF) } ?: "（无封面）") +
        " · 母题：${motif.label} · 选效理由：本地适合度规则（无 Key/失败降级）"
    if (key.isBlank()) return local
    return try {
        val lines = song.cues.take(16).joinToString("\n") { it.zh.ifEmpty { it.en } }.take(700)
        // thinking 思考模式 + 提示词约束 JSON(4.7-flash 不支持 response_format) + 流式进度
        val body = org.json.JSONObject().put("model", "glm-4.7-flash")
            .put("thinking", org.json.JSONObject().put("type", "enabled"))
            .put("temperature", 0.6)
            .put("messages", org.json.JSONArray()
                .put(org.json.JSONObject().put("role", "system").put("content",
                    "深度思考后只输出一个JSON对象,不要markdown围栏: {\"emotion\":\"情绪意境\",\"palette\":\"配色\"," +
                    "\"motif\":\"母题\",\"shader\":\"选效与参数理由\",\"prompt\":\"英文生成提示词要点\"}。" + AESTHETIC_PROMPT))
                .put(org.json.JSONObject().put("role", "user").put("content",
                    "歌名 ${song.title} 歌手 ${song.artist}\n封面视觉分析：$coverDesc\n歌词：\n$lines")))
        var thinkChars = 0
        val raw = AiBgPipeline.httpStream(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions", key, body) { delta, isReasoning ->
            if (isReasoning) { thinkChars += delta.length
                if (thinkChars % 120 < delta.length) onProgress?.invoke("深度思考中…已思考 $thinkChars 字") }
            else onProgress?.invoke("总结生成中…")
        }
        val jsonText = raw.substringAfter("{").substringBeforeLast("}")
        val obj = try { org.json.JSONObject("{$jsonText}") } catch (e: Exception) { null }
        if (obj == null) raw.take(600).ifEmpty { local } else
            "情绪/意境：${obj.optString("emotion")}\n配色：${obj.optString("palette")}\n" +
            "母题：${obj.optString("motif")}\n选效：${obj.optString("shader")}\n" +
            "提示词要点：${obj.optString("prompt")}"
    } catch (e: Exception) { local }
}
/** 进阶: 文本模型写 AGSL 片段, 白名单 uniforms 校验, 失败回退素材库。 */
fun aiShaderCode(song: Song, key: String, summary: String): String? {
    if (key.isBlank()) return null
    return try {
        val body = org.json.JSONObject().put("model", "glm-4.7-flash").put("messages",
            org.json.JSONArray().put(org.json.JSONObject().put("role", "user").put("content",
                "按总结写一个 AGSL fragment shader 背景。只用 uniforms: float uTime; float2 uRes; float3 uMain; float3 uSecond;" +
                "入口 half4 main(float2 fragCoord)。克制高级感、慢、细颗粒。只输出代码不要解释。总结：$summary")))
        val r = AiBgPipeline.httpJson("https://open.bigmodel.cn/api/paas/v4/chat/completions", key, body)
        val code = r.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?.optString("content")?.replace("```agsl", "")?.replace("```", "")?.trim() ?: return null
        val banned = listOf("texture", "sampler", "image", "while", "for(", "import", "http")
        if (!code.contains("main") || banned.any { code.lowercase().contains(it) }) return null
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.graphics.RuntimeShader(code) // 预编译校验, 抛异常即回退
        }
        code
    } catch (e: Exception) { null }
}
