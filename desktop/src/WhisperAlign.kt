package com.hands.db.desktop

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.*

// Desktop AI lyric alignment, parity with the Android accuracy upgrade.
// Pipeline: 16k mono (mid channel) -> VAD windows (30s, 4s overlap, silence
// skipped) -> Whisper ONNX (log-mel 80, n_fft 400, hop 160, Hann, Slaney mel)
// greedy decode with KV cache, language token from lyric script, confidence
// (avg logprob + no-speech) filtering with one temperature-0.4 retry ->
// pass 1 global DTW between transcript words and cue words (CJK per char,
// latin edit similarity, monotonic, interpolated, per-cue confidence) ->
// pass 2 teacher-forced lyric tokens, word timestamps from the expected
// value of the timestamp-token distribution at word boundaries, accepted
// only when the forced logprob is not much worse than free decode ->
// monotonic clamp, onset snap +-0.35s on the waveform envelope,
// low-confidence cues fall back to original/interpolated times,
// cue.words rebuilt from real word times.
// Models: tiny bundled in the jar (extracted to ~/.handsdb/models on first
// use); base (~77MB) / small (~249MB) downloaded once from Hugging Face
// (hf-mirror fallback, .part + rename), failure falls back to tiny.
// Audio is the user's local file only; nothing leaves the machine except
// the model download itself.

object WhisperAlign {
    data class Tier(val id: String, val label: String, val layers: Int, val heads: Int,
                    val downloadMb: Int)
    val tiers = listOf(
        Tier("tiny", "快速 tiny", 4, 6, 0),
        Tier("base", "准确 base", 6, 8, 77),
        Tier("small", "最准 small", 12, 12, 249))

    private const val EOT = 50257
    private const val SOT = 50258
    private const val TRANSCRIBE = 50359
    private const val NO_SPEECH = 50362
    private const val NO_TIMESTAMPS = 50363
    private const val TS_BEGIN = 50364
    private const val TS_END = 51863 // inclusive, each step 0.02s
    private const val HEAD_DIM = 64

    private val modelsRoot = File(System.getProperty("user.home"), ".handsdb/models")

    // ---------------- model files / download ----------------
    private class ModelFiles(val tier: Tier, val enc: File, val dec: File,
                             val vocab: File, val note: String)

    private fun extractResource(res: String, dst: File): Boolean {
        if (dst.isFile && dst.length() > 0) return true
        val input = WhisperAlign::class.java.getResourceAsStream(res) ?: return false
        dst.parentFile?.mkdirs()
        val part = File(dst.path + ".part")
        input.use { i -> part.outputStream().use { i.copyTo(it) } }
        if (dst.exists()) dst.delete()
        return part.renameTo(dst)
    }

    private fun tinyFiles(note: String): ModelFiles {
        val dir = File(modelsRoot, "whisper-tiny")
        val enc = File(dir, "encoder_model_quantized.onnx")
        val dec = File(dir, "decoder_model_merged_quantized.onnx")
        val vocab = File(dir, "vocab.json")
        check(extractResource("/models/whisper-tiny/onnx/encoder_model_quantized.onnx", enc)) {
            "内置 tiny 模型缺失" }
        check(extractResource("/models/whisper-tiny/onnx/decoder_model_merged_quantized.onnx", dec)) {
            "内置 tiny 模型缺失" }
        check(extractResource("/models/whisper-tiny/vocab.json", vocab)) { "内置词表缺失" }
        return ModelFiles(tiers[0], enc, dec, vocab, note)
    }

    private fun download(url: String, dst: File, label: String,
                         onProgress: (String) -> Unit): Boolean {
        val part = File(dst.path + ".part")
        return try {
            // honor https_proxy/http_proxy env (Java ignores them by default)
            val proxyEnv = System.getenv("https_proxy") ?: System.getenv("HTTPS_PROXY")
                ?: System.getenv("http_proxy") ?: System.getenv("HTTP_PROXY")
            val proxy = proxyEnv?.let {
                try {
                    val u = URL(if (it.contains("://")) it else "http://$it")
                    u.userInfo?.let { ui ->
                        val parts = ui.split(":", limit = 2)
                        java.net.Authenticator.setDefault(object : java.net.Authenticator() {
                            override fun getPasswordAuthentication() =
                                java.net.PasswordAuthentication(parts[0],
                                    (parts.getOrNull(1) ?: "").toCharArray())
                        })
                    }
                    java.net.Proxy(java.net.Proxy.Type.HTTP,
                        java.net.InetSocketAddress(u.host, if (u.port > 0) u.port else 8080))
                } catch (e: Exception) { null }
            }
            val c = (if (proxy != null) URL(url).openConnection(proxy)
                     else URL(url).openConnection()) as HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 60000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 hANDs-dB-desktop")
            c.instanceFollowRedirects = true
            if (c.responseCode !in 200..299) return false
            val total = c.contentLengthLong
            dst.parentFile?.mkdirs()
            var done = 0L; var lastPct = -1
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct && pct % 2 == 0) {
                                lastPct = pct
                                onProgress("下载 $label $pct%（${done / 1048576}/${total / 1048576}MB）…")
                            }
                        }
                    }
                }
            }
            if (total > 0 && done < total) { part.delete(); return false }
            if (dst.exists()) dst.delete()
            part.renameTo(dst)
        } catch (e: Exception) {
            try { part.delete() } catch (_: Exception) {}
            false
        }
    }

    private fun ensureModel(tierIdx: Int, onProgress: (String) -> Unit): ModelFiles {
        val tier = tiers[tierIdx.coerceIn(0, tiers.size - 1)]
        if (tier.id == "tiny") return tinyFiles("")
        val dir = File(modelsRoot, "whisper-${tier.id}")
        val enc = File(dir, "encoder_model_quantized.onnx")
        val dec = File(dir, "decoder_model_merged_quantized.onnx")
        val vocab = File(dir, "vocab.json")
        val wanted = listOf(
            Triple(enc, "onnx/encoder_model_quantized.onnx", "${tier.label} 编码器"),
            Triple(dec, "onnx/decoder_model_merged_quantized.onnx", "${tier.label} 解码器"),
            Triple(vocab, "vocab.json", "${tier.label} 词表"))
        for ((file, rel, label) in wanted) {
            if (file.isFile && file.length() > 100_000) continue
            onProgress("首次使用${tier.label}，下载模型约 ${tier.downloadMb}MB…")
            val ok = download("https://huggingface.co/onnx-community/whisper-${tier.id}/resolve/main/$rel",
                              file, label, onProgress) ||
                     download("https://hf-mirror.com/onnx-community/whisper-${tier.id}/resolve/main/$rel",
                              file, label, onProgress)
            if (!ok) return tinyFiles("${tier.label}下载失败，已退回快速 tiny；")
        }
        return ModelFiles(tier, enc, dec, vocab, "")
    }

    // ---------------- vocab + GPT-2 BPE ----------------
    private var vocabById: Map<Int, String>? = null
    private var vocabByToken: Map<String, Int>? = null
    private var mergeRanks: Map<Pair<String, String>, Int>? = null

    private fun loadVocab(file: File) {
        val obj = Json.parse(file.readText(Charsets.UTF_8)).asObj()
            ?: error("词表解析失败")
        val byId = HashMap<Int, String>(); val byTok = HashMap<String, Int>()
        for ((k, v) in obj) {
            val id = (v as? Number)?.toInt() ?: continue
            byId[id] = k; byTok[k] = id
        }
        vocabById = byId; vocabByToken = byTok
        if (mergeRanks == null) {
            val ranks = HashMap<Pair<String, String>, Int>()
            val stream = WhisperAlign::class.java
                .getResourceAsStream("/models/whisper-tiny/merges.txt")
                ?: error("merges.txt 缺失")
            stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                var rank = 0
                for (line in lines) {
                    if (line.startsWith("#") || line.isBlank()) continue
                    val parts = line.split(" ")
                    if (parts.size == 2) ranks[parts[0] to parts[1]] = rank++
                }
            }
            mergeRanks = ranks
        }
    }

    // GPT-2 byte <-> unicode mapping (same as Android Whisper.kt byteDec).
    private val byteEnc: Map<Int, Char> by lazy {
        val bs = mutableListOf<Int>()
        for (b in 33..126) bs.add(b)
        for (b in 161..172) bs.add(b)
        for (b in 174..255) bs.add(b)
        val cs = bs.toMutableList(); var n = 0
        for (b in 0..255) if (b !in bs) { bs.add(b); cs.add(256 + n); n++ }
        bs.indices.associate { bs[it] to cs[it].toChar() }
    }
    private val byteDec: Map<Char, Int> by lazy {
        byteEnc.entries.associate { (b, c) -> c to b } }

    fun decodeTokens(ids: List<Int>): String {
        val v = vocabById ?: return ""
        val bytes = mutableListOf<Byte>()
        for (id in ids) {
            if (id >= EOT) continue
            val tok = v[id] ?: continue
            for (ch in tok) byteDec[ch]?.let { bytes.add(it.toByte()) }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private val preToken = Regex(
        "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+")

    /** GPT-2 BPE encode (merges.txt ranks), for teacher-forced lyric tokens. */
    fun encodeText(text: String): List<Int> {
        val byTok = vocabByToken ?: return emptyList()
        val ranks = mergeRanks ?: return emptyList()
        val out = mutableListOf<Int>()
        for (m in preToken.findAll(text)) {
            val chunk = m.value
            if (chunk.isEmpty()) continue
            var word = chunk.toByteArray(Charsets.UTF_8)
                .map { byteEnc[it.toInt() and 0xff]!!.toString() }
            while (word.size > 1) {
                var bestRank = Int.MAX_VALUE; var bestPair: Pair<String, String>? = null
                for (i in 0 until word.size - 1) {
                    val r = ranks[word[i] to word[i + 1]] ?: continue
                    if (r < bestRank) { bestRank = r; bestPair = word[i] to word[i + 1] }
                }
                val pair = bestPair ?: break
                val merged = mutableListOf<String>(); var i = 0
                while (i < word.size) {
                    if (i < word.size - 1 && word[i] == pair.first && word[i + 1] == pair.second) {
                        merged.add(pair.first + pair.second); i += 2
                    } else { merged.add(word[i]); i++ }
                }
                word = merged
            }
            for (tok in word) byTok[tok]?.let { out.add(it) }
        }
        return out
    }

    // ---------------- language from lyric script ----------------
    fun languageToken(cues: List<Cue>): Int {
        var han = 0; var kana = 0; var hangul = 0; var latin = 0
        for (c in cues) for (ch in c.en) when {
            ch in '\u4e00'..'\u9fff' -> han++
            ch in '\u3040'..'\u30ff' -> kana++
            ch in '\uac00'..'\ud7af' -> hangul++
            ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
        }
        return when {
            kana > 0 && kana >= han / 4 -> 50266 // ja (kana present => Japanese)
            hangul > han && hangul > latin -> 50264 // ko
            han >= latin && han > 0 -> 50260 // zh
            else -> 50259 // en
        }
    }

    // ---------------- log-mel (ported from Android Whisper.kt) ----------------
    private val cosT = DoubleArray(201 * 400) { cos(-2 * PI * (it / 400) * (it % 400) / 400) }
    private val sinT = DoubleArray(201 * 400) { sin(-2 * PI * (it / 400) * (it % 400) / 400) }
    private fun dft(re: DoubleArray, im: DoubleArray) {
        val outR = DoubleArray(201); val outI = DoubleArray(201)
        for (b in 0 until 201) {
            var sr = 0.0; var si = 0.0; val base = b * 400
            for (i in 0 until 400) { sr += re[i] * cosT[base + i]; si += re[i] * sinT[base + i] }
            outR[b] = sr; outI[b] = si
        }
        for (b in 0 until 201) { re[b] = outR[b]; im[b] = outI[b] }
    }

    private val melFilters: Array<FloatArray> by lazy {
        val nFft = 400; val nMel = 80; val nBins = nFft / 2 + 1
        fun hzToMel(f: Double): Double {
            val fSp = 200.0 / 3; val minLogHz = 1000.0; val minLogMel = minLogHz / fSp
            val logStep = ln(6.4) / 27
            return if (f < minLogHz) f / fSp else minLogMel + ln(f / minLogHz) / logStep
        }
        fun melToHz(m: Double): Double {
            val fSp = 200.0 / 3; val minLogHz = 1000.0; val minLogMel = minLogHz / fSp
            val logStep = ln(6.4) / 27
            return if (m < minLogMel) m * fSp else minLogHz * exp(logStep * (m - minLogMel))
        }
        val melMin = hzToMel(0.0); val melMax = hzToMel(8000.0)
        val melPts = DoubleArray(nMel + 2) { melMin + (melMax - melMin) * it / (nMel + 1) }
        val hzPts = DoubleArray(nMel + 2) { melToHz(melPts[it]) }
        val binPts = DoubleArray(nMel + 2) { hzPts[it] * nFft / 16000 }
        Array(nMel) { m ->
            val f = FloatArray(nBins)
            val left = binPts[m]; val center = binPts[m + 1]; val right = binPts[m + 2]
            val enorm = 2.0 / (hzPts[m + 2] - hzPts[m])
            for (b in 0 until nBins) {
                val w = when {
                    b.toDouble() in left..center -> (b - left) / max(1e-9, center - left)
                    b.toDouble() in center..right -> (right - b) / max(1e-9, right - center)
                    else -> 0.0
                }
                f[b] = (w * enorm).toFloat()
            }
            f
        }
    }

    /** log-mel for one 30s window starting at sample [offset]: [80][3000]. */
    private fun logMel(samples: FloatArray, offset: Int): FloatArray {
        val nFft = 400; val hop = 160; val nMel = 80; val frames = 3000
        val hann = FloatArray(nFft) { (0.5 - 0.5 * cos(2 * PI * it / nFft)).toFloat() }
        val chunk = FloatArray(480000)
        for (i in chunk.indices) {
            val idx = offset + i
            if (idx < samples.size) chunk[i] = samples[idx]
        }
        val padded = FloatArray(chunk.size + nFft)
        for (i in padded.indices) {
            val idx = i - nFft / 2
            padded[i] = when {
                idx < 0 -> chunk[min(-idx, chunk.size - 1)]
                idx >= chunk.size -> chunk[max(0, 2 * chunk.size - 2 - idx)]
                else -> chunk[idx]
            }
        }
        val nBins = nFft / 2 + 1
        val mags = FloatArray(frames * nBins)
        val re = DoubleArray(nFft); val im = DoubleArray(nFft)
        for (fr in 0 until frames) {
            val start = fr * hop
            for (i in 0 until nFft) { re[i] = padded[start + i] * hann[i].toDouble(); im[i] = 0.0 }
            dft(re, im)
            for (b in 0 until nBins) mags[fr * nBins + b] = (re[b] * re[b] + im[b] * im[b]).toFloat()
        }
        val out = FloatArray(nMel * frames)
        var maxLog = -1e9
        for (m in 0 until nMel) {
            val filt = melFilters[m]
            for (fr in 0 until frames) {
                var s = 0.0; val base = fr * nBins
                for (b in 0 until nBins) if (filt[b] != 0f) s += filt[b] * mags[base + b]
                val v = log10(max(s, 1e-10))
                out[m * frames + fr] = v.toFloat()
                if (v > maxLog) maxLog = v
            }
        }
        val floor = (maxLog - 8.0).toFloat()
        for (i in out.indices) out[i] = (max(out[i], floor) + 4f) / 4f
        return out
    }

    // ---------------- VAD windows ----------------
    data class Window(val startSec: Double, val endSec: Double) {
        val startSample get() = (startSec * 16000).toInt()
    }

    /** 20ms RMS voice activity, adaptive threshold, merge gaps <0.7s,
     *  pad 0.25s, split into 30s windows with 4s overlap, skip silence. */
    fun vadWindows(samples: FloatArray): List<Window> {
        val frame = 320 // 20ms @16k
        val nFrames = samples.size / frame
        if (nFrames == 0) return emptyList()
        val rms = FloatArray(nFrames) { f ->
            var s = 0.0
            for (i in 0 until frame) { val v = samples[f * frame + i]; s += v * v }
            sqrt(s / frame).toFloat()
        }
        val sorted = rms.sortedArray()
        val noise = sorted[(nFrames * 0.2).toInt().coerceIn(0, nFrames - 1)]
        val peak = sorted[(nFrames * 0.95).toInt().coerceIn(0, nFrames - 1)]
        val thr = max(noise + 0.16f * (peak - noise), 0.004f)
        // active regions, merging gaps < 0.7s (35 frames)
        val regions = mutableListOf<Pair<Double, Double>>()
        var start = -1; var lastActive = -1
        for (f in 0 until nFrames) {
            if (rms[f] >= thr) {
                if (start < 0) start = f
                lastActive = f
            } else if (start >= 0 && f - lastActive > 35) {
                regions.add(start * 0.02 to (lastActive + 1) * 0.02)
                start = -1
            }
        }
        if (start >= 0) regions.add(start * 0.02 to (lastActive + 1) * 0.02)
        val dur = samples.size / 16000.0
        val windows = mutableListOf<Window>()
        for ((a, b) in regions) {
            var s = max(0.0, a - 0.25)
            val e = min(dur, b + 0.25)
            if (e - s < 0.4) continue
            while (true) {
                val wEnd = min(e, s + 30.0)
                windows.add(Window(s, wEnd))
                if (wEnd >= e - 0.01) break
                s += 26.0 // 30s window, 4s overlap
            }
        }
        return windows
    }

    // ---------------- ONNX decode engine ----------------
    private class Engine(val tier: Tier, encFile: File, decFile: File) : AutoCloseable {
        val env: OrtEnvironment = OrtEnvironment.getEnvironment()
        private val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(max(2, Runtime.getRuntime().availableProcessors() / 2))
        }
        val encoder: OrtSession = env.createSession(encFile.absolutePath, opts)
        val decoder: OrtSession = env.createSession(decFile.absolutePath, opts)
        override fun close() {
            try { encoder.close() } catch (_: Exception) {}
            try { decoder.close() } catch (_: Exception) {}
        }
    }

    /** One decoder run sequence (free or teacher-forced) over one window.
     *  Holds every Result until close so present.* KV tensors stay valid. */
    private class DecodeSession(private val engine: Engine,
                                private val hidden: OnnxTensor) : AutoCloseable {
        private var past: Map<String, OnnxTensor>? = null
        private val results = mutableListOf<OrtSession.Result>()
        private val inputs = mutableListOf<OnnxTensor>()

        /** Feed tokens, return logits (vocab-sized copy) for the next token. */
        fun step(ids: LongArray): FloatArray {
            val e = engine.env; val tier = engine.tier
            val map = HashMap<String, OnnxTensor>()
            val idTensor = OnnxTensor.createTensor(
                e, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
            inputs.add(idTensor); map["input_ids"] = idTensor
            map["encoder_hidden_states"] = hidden
            val cacheTensor = OnnxTensor.createTensor(e, booleanArrayOf(past != null))
            inputs.add(cacheTensor); map["use_cache_branch"] = cacheTensor
            if (past == null) {
                for (l in 0 until tier.layers)
                    for (kind in listOf("decoder", "encoder"))
                        for (kv in listOf("key", "value")) {
                            val t = OnnxTensor.createTensor(e, FloatBuffer.wrap(FloatArray(0)),
                                longArrayOf(1, tier.heads.toLong(), 0, HEAD_DIM.toLong()))
                            inputs.add(t); map["past_key_values.$l.$kind.$kv"] = t
                        }
            } else map.putAll(past!!)
            val out = engine.decoder.run(map)
            results.add(out)
            // Optimum merged decoder: on cache-branch steps the present
            // encoder KV outputs are dummies ([0,heads,1,64]); feeding them
            // back breaks the encoder-attention reshape. Keep the encoder
            // KV from the first step, update only decoder KV.
            val newPast = HashMap<String, OnnxTensor>()
            for (l in 0 until tier.layers)
                for (kv in listOf("key", "value")) {
                    val dec = out.get("present.$l.decoder.$kv").orElse(null) as? OnnxTensor
                    if (dec != null) newPast["past_key_values.$l.decoder.$kv"] = dec
                    val encKey = "past_key_values.$l.encoder.$kv"
                    val enc = if (past == null)
                        out.get("present.$l.encoder.$kv").orElse(null) as? OnnxTensor
                    else past!![encKey]
                    if (enc != null) newPast[encKey] = enc
                }
            past = newPast
            val logits = out[0] as OnnxTensor
            val shape = logits.info.shape
            val seq = shape[1].toInt(); val vocabSize = shape[2].toInt()
            val buf = logits.floatBuffer
            val base = (seq - 1) * vocabSize
            return FloatArray(vocabSize) { buf.get(base + it) }
        }

        override fun close() {
            results.forEach { try { it.close() } catch (_: Exception) {} }
            inputs.forEach { try { it.close() } catch (_: Exception) {} }
        }
    }

    private fun logSoftmax(logits: FloatArray): FloatArray {
        var maxV = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > maxV) maxV = v
        var sum = 0.0
        for (v in logits) sum += exp((v - maxV).toDouble())
        val lse = maxV + ln(sum).toFloat()
        return FloatArray(logits.size) { logits[it] - lse }
    }

    private fun suppressed(id: Int, lang: Int): Boolean =
        id == SOT || id == NO_TIMESTAMPS || id == NO_SPEECH || id == TRANSCRIBE ||
        id == 50358 || id == 50360 || id == 50361 ||
        (id in 50259..50357 && id != lang)

    data class SegWord(val text: String, val start: Double, val end: Double)
    data class WindowResult(val window: Window, val words: List<SegWord>,
                            val avgLogprob: Double, val noSpeechProb: Double,
                            val text: String)

    /** Free decode of one window. temperature 0 = greedy. */
    private fun freeDecode(engine: Engine, samples: FloatArray, window: Window,
                           lang: Int, temperature: Double): WindowResult {
        val mel = logMel(samples, window.startSample)
        val melTensor = OnnxTensor.createTensor(
            engine.env, FloatBuffer.wrap(mel), longArrayOf(1, 80, 3000))
        val encOut = engine.encoder.run(mapOf("input_features" to melTensor))
        try {
            val hidden = encOut[0] as OnnxTensor
            val generated = mutableListOf<Int>()
            var logprobSum = 0.0; var logprobCount = 0
            var noSpeechProb = 0.0
            val rng = Random(12345)
            DecodeSession(engine, hidden).use { dec ->
                var logits = dec.step(longArrayOf(SOT.toLong(), lang.toLong(), TRANSCRIBE.toLong()))
                var step = 0
                while (step < 224) {
                    step++
                    val lp = logSoftmax(logits)
                    if (step == 1) noSpeechProb = exp(lp[NO_SPEECH].toDouble())
                    val pick: Int = if (temperature <= 0.0) {
                        var best = EOT; var bestV = Float.NEGATIVE_INFINITY
                        for (i in logits.indices) {
                            if (suppressed(i, lang)) continue
                            if (logits[i] > bestV) { bestV = logits[i]; best = i }
                        }
                        best
                    } else {
                        // sample from temperature-scaled distribution
                        var maxV = Float.NEGATIVE_INFINITY
                        for (i in logits.indices) if (!suppressed(i, lang) && logits[i] > maxV) maxV = logits[i]
                        var sum = 0.0
                        val weights = DoubleArray(logits.size)
                        for (i in logits.indices) {
                            if (suppressed(i, lang)) continue
                            val w = exp(((logits[i] - maxV) / temperature).toDouble())
                            weights[i] = w; sum += w
                        }
                        var r = rng.nextDouble() * sum; var chosen = EOT
                        for (i in weights.indices) {
                            r -= weights[i]
                            if (r <= 0) { chosen = i; break }
                        }
                        chosen
                    }
                    if (pick == EOT) break
                    generated.add(pick)
                    logprobSum += lp[pick]; logprobCount++
                    logits = dec.step(longArrayOf(pick.toLong()))
                }
            }
            // parse timestamp tokens into segments, words interpolated inside
            val winDur = window.endSec - window.startSec
            val words = mutableListOf<SegWord>()
            var curStart: Double? = null
            val curTokens = mutableListOf<Int>()
            fun flush(endT: Double) {
                val s = curStart ?: return
                val text = decodeTokens(curTokens).trim()
                curTokens.clear()
                if (text.isEmpty() || endT <= s) return
                // drop non-speech annotations: [BLANK_AUDIO], (whistling), ♪
                if (text.matches(Regex("^[\\[\\(].*[\\]\\)]$")) ||
                    text.all { !it.isLetterOrDigit() }) return
                val parts = splitUnits(text)
                if (parts.isEmpty()) return
                val total = parts.sumOf { it.length.coerceAtLeast(1) }.toDouble()
                var acc = window.startSec + s
                val span = endT - s
                for (p in parts) {
                    val d = span * p.length.coerceAtLeast(1) / total
                    words.add(SegWord(p, acc, acc + d)); acc += d
                }
            }
            for (id in generated) {
                if (id >= TS_BEGIN) {
                    val t = ((id - TS_BEGIN) * 0.02).coerceIn(0.0, 30.0)
                    if (curStart == null) curStart = t
                    else { flush(t); curStart = t }
                } else curTokens.add(id)
            }
            flush(min(30.0, winDur))
            if (curStart == null && generated.isNotEmpty()) {
                val text = decodeTokens(generated).trim()
                val parts = splitUnits(text)
                if (parts.isNotEmpty()) {
                    val total = parts.sumOf { it.length.coerceAtLeast(1) }.toDouble()
                    var acc = window.startSec
                    for (p in parts) {
                        val d = winDur * p.length.coerceAtLeast(1) / total
                        words.add(SegWord(p, acc, acc + d)); acc += d
                    }
                }
            }
            val avg = if (logprobCount > 0) logprobSum / logprobCount else -99.0
            return WindowResult(window, words, avg, noSpeechProb,
                                decodeTokens(generated).trim())
        } finally {
            try { encOut.close() } catch (_: Exception) {}
            try { melTensor.close() } catch (_: Exception) {}
        }
    }

    /** Split lyric/transcript text into alignment units: CJK per char,
     *  latin words (punctuation stripped, lowercased for matching). */
    fun splitUnits(text: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        fun flushLatin() {
            val w = sb.toString().trim().lowercase()
                .trim { !it.isLetterOrDigit() && it != '\'' }
            if (w.isNotEmpty()) out.add(w)
            sb.clear()
        }
        for (ch in text) {
            if (ch in '\u4e00'..'\u9fff' || ch in '\u3040'..'\u30ff' ||
                ch in '\uac00'..'\ud7af') {
                flushLatin(); out.add(ch.toString())
            } else if (ch.isWhitespace()) flushLatin()
            else sb.append(ch)
        }
        flushLatin()
        return out
    }

    // ---------------- pass 1: global DTW ----------------
    private fun editSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.length == 1 && b.length == 1) return 0.0 // CJK chars: exact or not
        if (isCjk(a) || isCjk(b)) return 0.0
        val la = a.length; val lb = b.length
        var prev = IntArray(lb + 1) { it }
        for (i in 1..la) {
            val cur = IntArray(lb + 1); cur[0] = i
            for (j in 1..lb) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1,
                               prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return 1.0 - prev[lb].toDouble() / max(la, lb)
    }

    data class DtwResult(val cueStart: DoubleArray, val cueConf: DoubleArray,
                         val anchors: Int,
                         // per-cue matched word times (null when too few hits)
                         val wordTimes: Array<List<Pair<Double, Double>>?> =
                             arrayOfNulls(cueStart.size))

    /** Monotonic DTW transcript-words vs cue-words. Returns per-cue start
     *  estimate (interpolated/extrapolated where unmatched) + confidence. */
    fun dtwAlign(cues: List<Cue>, transcript: List<SegWord>): DtwResult {
        val cueUnits = cues.map { splitUnits(it.en) }
        val flatCue = mutableListOf<Pair<Int, Int>>() // cue idx, unit idx
        cueUnits.forEachIndexed { ci, units -> units.indices.forEach { flatCue.add(ci to it) } }
        val n = transcript.size; val m = flatCue.size
        val starts = DoubleArray(cues.size) { cues[it].t }
        val conf = DoubleArray(cues.size)
        if (n == 0 || m == 0) return DtwResult(starts, conf, 0)
        // similarity matrix on the fly in DP; sizes are lyric-scale (<= ~2000)
        val inf = 1e18
        val cost = Array(n + 1) { DoubleArray(m + 1) { inf } }
        val move = Array(n + 1) { ByteArray(m + 1) } // 0 diag, 1 up (skip transcript), 2 left (skip cue)
        cost[0][0] = 0.0
        for (i in 1..n) { cost[i][0] = i * 1.0; move[i][0] = 1 }
        for (j in 1..m) { cost[0][j] = j * 1.0; move[0][j] = 2 }
        val cueWordText = flatCue.map { (ci, ui) -> cueUnits[ci][ui] }
        for (i in 1..n) {
            val tw = transcript[i - 1].text
            for (j in 1..m) {
                val sim = editSimilarity(tw, cueWordText[j - 1])
                val diag = cost[i - 1][j - 1] + (1.0 - sim)
                val up = cost[i - 1][j] + 1.0
                val left = cost[i][j - 1] + 1.0
                when {
                    diag <= up && diag <= left -> { cost[i][j] = diag; move[i][j] = 0 }
                    up <= left -> { cost[i][j] = up; move[i][j] = 1 }
                    else -> { cost[i][j] = left; move[i][j] = 2 }
                }
            }
        }
        // backtrack: anchors = diagonal matches with sim >= 0.5
        val matchedTime = HashMap<Pair<Int, Int>, Double>()
        val matchedEnd = HashMap<Pair<Int, Int>, Double>()
        val matchedSim = HashMap<Pair<Int, Int>, Double>()
        var i = n; var j = m
        while (i > 0 || j > 0) {
            when {
                i > 0 && j > 0 && move[i][j].toInt() == 0 -> {
                    val sim = editSimilarity(transcript[i - 1].text, cueWordText[j - 1])
                    if (sim >= 0.5) {
                        matchedTime[flatCue[j - 1]] = transcript[i - 1].start
                        matchedEnd[flatCue[j - 1]] = transcript[i - 1].end
                        matchedSim[flatCue[j - 1]] = sim
                    }
                    i--; j--
                }
                i > 0 && (j == 0 || move[i][j].toInt() == 1) -> i--
                else -> j--
            }
        }
        var anchors = 0
        val anchored = BooleanArray(cues.size)
        for (ci in cues.indices) {
            val units = cueUnits[ci]
            if (units.isEmpty()) continue
            val hits = units.indices.filter { matchedTime.containsKey(ci to it) }
            if (hits.isEmpty()) continue
            anchors++
            anchored[ci] = true
            val firstHit = hits.first()
            // extrapolate back over unmatched leading units (~0.28s each)
            starts[ci] = matchedTime[ci to firstHit]!! - firstHit * 0.28
            val avgSim = hits.sumOf { matchedSim[ci to it]!! } / hits.size
            conf[ci] = (hits.size.toDouble() / units.size) * avgSim
        }
        // interpolate unanchored cues between anchored neighbours by
        // original-time proportion; extrapolate ends by neighbour shift.
        val orig = DoubleArray(cues.size) { cues[it].t }
        for (ci in cues.indices) {
            if (anchored[ci]) continue
            var prev = ci - 1; while (prev >= 0 && !anchored[prev]) prev--
            var next = ci + 1; while (next < cues.size && !anchored[next]) next++
            starts[ci] = when {
                prev >= 0 && next < cues.size -> {
                    val span = orig[next] - orig[prev]
                    val f = if (span > 0.01) (orig[ci] - orig[prev]) / span
                            else (ci - prev).toDouble() / (next - prev)
                    starts[prev] + f * (starts[next] - starts[prev])
                }
                prev >= 0 -> orig[ci] + (starts[prev] - orig[prev])
                next < cues.size -> orig[ci] + (starts[next] - orig[next])
                else -> orig[ci]
            }
            conf[ci] = 0.15
        }
        // per-cue word times from matched transcript words; unmatched units
        // interpolated between matched neighbours. Only when display parts
        // line up 1:1 with alignment units and at least half matched.
        val wordTimes = arrayOfNulls<List<Pair<Double, Double>>>(cues.size)
        for (ci in cues.indices) {
            val units = cueUnits[ci]
            if (units.isEmpty() || displayParts(cues[ci].en).size != units.size) continue
            val hits = units.indices.filter { matchedTime.containsKey(ci to it) }
            if (hits.size * 2 < units.size) continue
            val ws = DoubleArray(units.size) { Double.NaN }
            val we = DoubleArray(units.size) { Double.NaN }
            for (h in hits) { ws[h] = matchedTime[ci to h]!!; we[h] = matchedEnd[ci to h]!! }
            // leading/trailing unmatched: extrapolate at 0.28s per unit
            val first = hits.first(); val last = hits.last()
            for (k in first - 1 downTo 0) { ws[k] = ws[k + 1] - 0.28; we[k] = ws[k + 1] }
            for (k in last + 1 until units.size) { ws[k] = we[k - 1]; we[k] = ws[k] + 0.28 }
            // interior gaps: linear interpolation
            var k = first
            while (k < last) {
                if (!ws[k + 1].isNaN()) { k++; continue }
                var nxt = k + 1; while (ws[nxt].isNaN()) nxt++
                val span = ws[nxt] - we[k]; val gap = nxt - k
                for (g in k + 1 until nxt) {
                    ws[g] = we[k] + span * (g - k) / gap
                    we[g] = we[k] + span * (g - k + 1) / gap
                }
                k = nxt
            }
            wordTimes[ci] = units.indices.map { ws[it] to max(we[it], ws[it] + 0.05) }
        }
        return DtwResult(starts, conf, anchors, wordTimes)
    }

    // ---------------- pass 2: teacher-forced alignment ----------------
    data class ForcedCue(val cueIdx: Int, val wordTimes: List<Pair<Double, Double>>,
                         val avgLogprob: Double)

    /** Teacher-force the lyric tokens of [cueIdxs] (in order) over one window.
     *  Word boundary times = expected value of the timestamp-token
     *  distribution in the logits after each word's last token.
     *  Returns null when encoding produced no tokens. */
    private fun forcedAlign(engine: Engine, samples: FloatArray, window: Window,
                            lang: Int, cues: List<Cue>, cueIdxs: List<Int>,
                            estStarts: DoubleArray): List<ForcedCue>? {
        // per-cue display words + BPE tokens per word
        data class W(val cueIdx: Int, val text: String, val tokens: List<Int>)
        val words = mutableListOf<W>()
        for (ci in cueIdxs) {
            val parts = displayParts(cues[ci].en)
            for ((pi, part) in parts.withIndex()) {
                val text = if (isCjk(part)) part
                           else if (pi == 0 && words.isEmpty()) part else " $part"
                val toks = encodeText(text)
                if (toks.isNotEmpty()) words.add(W(ci, part, toks))
            }
        }
        if (words.isEmpty()) return null
        val mel = logMel(samples, window.startSample)
        val melTensor = OnnxTensor.createTensor(
            engine.env, FloatBuffer.wrap(mel), longArrayOf(1, 80, 3000))
        val encOut = engine.encoder.run(mapOf("input_features" to melTensor))
        try {
            val hidden = encOut[0] as OnnxTensor
            val firstEst = estStarts[cueIdxs.first()]
            val relStart = (firstEst - window.startSec).coerceIn(0.0, 29.98)
            val tsToken = TS_BEGIN + (relStart / 0.02).roundToInt()
            var logprobSum = 0.0; var logprobCount = 0
            val boundary = DoubleArray(words.size) { Double.NaN } // end time per word
            val winDur = window.endSec - window.startSec
            var prevRel = relStart
            DecodeSession(engine, hidden).use { dec ->
                var logits = dec.step(longArrayOf(
                    SOT.toLong(), lang.toLong(), TRANSCRIBE.toLong(), tsToken.toLong()))
                for ((wi, w) in words.withIndex()) {
                    for ((ti, tok) in w.tokens.withIndex()) {
                        val lp = logSoftmax(logits)
                        logprobSum += lp[tok]; logprobCount++
                        logits = dec.step(longArrayOf(tok.toLong()))
                        if (ti == w.tokens.size - 1) {
                            // Timestamp-token distribution at the word
                            // boundary: the raw expectation is useless (the
                            // distribution is diffuse/multimodal, mean lands
                            // mid-window), so take the mode within the
                            // plausible range [prev boundary, window end]
                            // and average locally (+-0.5s) around it.
                            val loTok = TS_BEGIN + ((prevRel - 0.1).coerceAtLeast(0.0) / 0.02).toInt()
                            val hiTok = TS_BEGIN + ((winDur + 0.5).coerceAtMost(30.0) / 0.02).toInt()
                            var mode = loTok; var modeV = Float.NEGATIVE_INFINITY
                            for (t in loTok..hiTok) if (logits[t] > modeV) {
                                modeV = logits[t]; mode = t
                            }
                            var sum = 0.0; var expect = 0.0
                            for (t in max(loTok, mode - 25)..min(hiTok, mode + 25)) {
                                val p = exp((logits[t] - modeV).toDouble())
                                sum += p; expect += p * (t - TS_BEGIN) * 0.02
                            }
                            if (sum > 0) {
                                val rel = expect / sum
                                boundary[wi] = window.startSec + rel
                                prevRel = max(prevRel, rel)
                            }
                        }
                    }
                }
            }
            val avg = if (logprobCount > 0) logprobSum / logprobCount else -99.0
            // word starts: first word = estimate, later = previous boundary
            val starts = DoubleArray(words.size)
            var prev = firstEst
            for (wi in words.indices) {
                starts[wi] = if (wi == 0) firstEst else prev
                val b = boundary[wi]
                prev = if (b.isNaN()) starts[wi] + 0.3 else max(b, starts[wi] + 0.05)
            }
            val out = mutableListOf<ForcedCue>()
            var wi = 0
            for (ci in cueIdxs) {
                val times = mutableListOf<Pair<Double, Double>>()
                while (wi < words.size && words[wi].cueIdx == ci) {
                    val end = if (boundary[wi].isNaN()) starts[wi] + 0.3
                              else max(boundary[wi], starts[wi] + 0.05)
                    times.add(starts[wi] to end); wi++
                }
                if (times.isNotEmpty()) out.add(ForcedCue(ci, times, avg))
            }
            return out
        } finally {
            try { encOut.close() } catch (_: Exception) {}
            try { melTensor.close() } catch (_: Exception) {}
        }
    }

    private fun isCjk(s: String): Boolean = s.any {
        it in '\u4e00'..'\u9fff' || it in '\u3040'..'\u30ff' || it in '\uac00'..'\ud7af' }

    /** Display words for karaoke: CJK per char, latin per whitespace word
     *  (original casing/punctuation kept). */
    fun displayParts(text: String): List<String> {
        if (mostlyHan(text) || (isCjk(text) && !text.contains(' ')))
            return text.filter { !it.isWhitespace() }.map { it.toString() }
        val out = mutableListOf<String>()
        for (chunk in text.split(Regex("\\s+"))) {
            if (chunk.isEmpty()) continue
            if (isCjk(chunk) && chunk.length > 1 && chunk.none { it.isLetter() && it.code < 128 })
                chunk.forEach { out.add(it.toString()) }
            else out.add(chunk)
        }
        return out
    }

    // ---------------- onset snap ----------------
    /** Snap a start time to the strongest envelope onset within +-0.35s. */
    private fun onsetSnap(t: Double, env: FloatArray?): Double {
        if (env == null || env.isEmpty()) return t
        val center = (t * 100).toInt()
        var best = -1; var bestScore = 0f
        for (i in max(2, center - 35)..min(env.size - 3, center + 35)) {
            val score = (env[i] + env[i + 1]) - (env[i - 1] + env[i - 2])
            if (score > bestScore) { bestScore = score; best = i }
        }
        if (best < 0 || bestScore <= 0.02f) return t
        val delta = (best / 100.0 - t).coerceIn(-0.35, 0.35)
        return if (abs(delta) > 0.03) max(0.0, t + delta * 0.7) else t
    }

    // ---------------- main entry ----------------
    /** Align [cues] against 16k mono [samples]. [env] is the 100Hz waveform
     *  envelope for onset snap (may be null). Returns a status message;
     *  throws on hard failure so the caller can fall back to waveform align. */
    fun align(cues: MutableList<Cue>, samples: FloatArray, tierIdx: Int,
              env: FloatArray?, onProgress: (String) -> Unit): String {
        if (cues.isEmpty()) return "没有歌词"
        if (samples.size < 16000) return "音频太短，AI 对齐跳过"
        val model = ensureModel(tierIdx, onProgress)
        loadVocab(model.vocab)
        val lang = languageToken(cues)
        val windows = vadWindows(samples)
        if (windows.isEmpty()) return "AI 没识别出人声，已保留原时间"
        val origStarts = DoubleArray(cues.size) { cues[it].t }
        Engine(model.tier, model.enc, model.dec).use { engine ->
            // pass 1: free transcribe every VAD window
            val results = mutableListOf<WindowResult>()
            for ((wi, window) in windows.withIndex()) {
                onProgress("AI 对齐中 ${wi + 1}/${windows.size} 段（${model.tier.label}）…")
                var r = freeDecode(engine, samples, window, lang, 0.0)
                val lowConf = r.avgLogprob < -1.0 ||
                    (r.words.isNotEmpty() &&
                     r.words.map { it.text }.distinct().size < r.words.size * 0.35)
                if (lowConf) {
                    val retry = freeDecode(engine, samples, window, lang, 0.4)
                    if (retry.avgLogprob > r.avgLogprob) r = retry
                }
                // confidence / no-speech filtering
                if (r.noSpeechProb > 0.8 && r.avgLogprob < -1.0) continue
                if (r.avgLogprob < -2.2) continue
                results.add(r)
            }
            // merge transcript, dedupe the 4s overlap zones by confidence:
            // a word is kept from the window whose unique zone contains it;
            // if both windows claim it, the higher-confidence window wins.
            val transcript = mutableListOf<SegWord>()
            for ((ri, r) in results.withIndex()) {
                val prev = results.getOrNull(ri - 1)
                val next = results.getOrNull(ri + 1)
                for (w in r.words) {
                    val mid = (w.start + w.end) / 2
                    if (prev != null && mid < r.window.startSec + 2.0 &&
                        mid < prev.window.endSec && prev.avgLogprob >= r.avgLogprob) continue
                    if (next != null && mid > r.window.endSec - 2.0 &&
                        mid > next.window.startSec && next.avgLogprob > r.avgLogprob) continue
                    transcript.add(w)
                }
            }
            transcript.sortBy { it.start }
            if (transcript.isEmpty())
                return "${model.note}AI 没识别出人声，已保留原时间"
            val dtw = dtwAlign(cues, transcript)
            val est = dtw.cueStart.copyOf()
            val conf = dtw.cueConf.copyOf()
            val dtwUsable = dtw.anchors >= max(2, cues.size / 8)
            if (!dtwUsable) {
                // transcript didn't match the lyrics: keep original times as
                // estimates, forced pass must prove itself strictly.
                for (i in cues.indices) { est[i] = origStarts[i]; conf[i] = 0.1 }
            }
            // pass 2: teacher-forced per window
            val finalStarts = est.copyOf()
            val finalWords = arrayOfNulls<List<Word>>(cues.size)
            if (dtwUsable) for (ci in cues.indices) {
                val wt = dtw.wordTimes[ci] ?: continue
                val parts = displayParts(cues[ci].en)
                if (parts.size == wt.size)
                    finalWords[ci] = parts.mapIndexed { pi, p ->
                        Word(p, wt[pi].first, wt[pi].second) }
            }
            val forcedDone = BooleanArray(cues.size)
            var forcedAccepted = 0
            for ((wi, window) in windows.withIndex()) {
                val inWindow = cues.indices.filter { ci ->
                    !forcedDone[ci] && est[ci] >= window.startSec - 0.5 &&
                    est[ci] < window.endSec - 0.2
                }
                if (inWindow.isEmpty()) continue
                onProgress("AI 精修对齐 ${wi + 1}/${windows.size} 段…")
                val freeAvg = results.firstOrNull { it.window == window }?.avgLogprob
                val forced = try {
                    forcedAlign(engine, samples, window, lang, cues, inWindow, est)
                } catch (e: Exception) { null } ?: continue
                val forcedAvg = forced.firstOrNull()?.avgLogprob ?: -99.0
                val margin = if (dtwUsable) 2.0 else 1.0
                // sanity: every forced word time inside the window (with a
                // little slack) and monotonic — otherwise the timestamp
                // distribution was garbage and DTW times are safer.
                val plausible = forced.all { fc ->
                    fc.wordTimes.all { (s, e) ->
                        s >= window.startSec - 0.6 && e <= window.endSec + 1.0 && e >= s } &&
                    fc.wordTimes.zipWithNext().all { (a, b) -> b.first >= a.first - 0.01 }
                } && forced.all { fc ->
                    // The timestamp distribution after a word token can be
                    // diffuse garbage (tiny especially: mode jumps seconds
                    // ahead). Only trust forced boundaries that roughly
                    // agree with the DTW estimate for that word.
                    val parts = displayParts(cues[fc.cueIdx].en)
                    val cueEnd = if (fc.cueIdx + 1 < cues.size) est[fc.cueIdx + 1]
                                 else est[fc.cueIdx] + 4.0
                    val total = parts.sumOf { it.length.coerceAtLeast(1) }.toDouble()
                    var acc = est[fc.cueIdx]; var ok = true
                    for ((pi, p) in parts.withIndex()) {
                        val estWord = acc
                        acc += (cueEnd - est[fc.cueIdx]).coerceIn(0.3, 12.0) *
                            p.length.coerceAtLeast(1) / total
                        val forcedStart = fc.wordTimes.getOrNull(pi)?.first
                        if (forcedStart != null && pi > 0 &&
                            abs(forcedStart - estWord) > 1.5) ok = false
                    }
                    ok
                }
                val accept = plausible && forcedAvg > -4.0 &&
                    (freeAvg == null || forcedAvg >= freeAvg - margin)
                if (!accept) continue
                for (fc in forced) {
                    val parts = displayParts(cues[fc.cueIdx].en)
                    if (parts.size != fc.wordTimes.size) continue
                    finalWords[fc.cueIdx] = parts.mapIndexed { pi, p ->
                        Word(p, fc.wordTimes[pi].first, fc.wordTimes[pi].second) }
                    // first cue of a window keeps its DTW estimate (its forced
                    // start is that same estimate); later cues get the real
                    // boundary time from the previous word.
                    finalStarts[fc.cueIdx] = fc.wordTimes.first().first
                    conf[fc.cueIdx] = max(conf[fc.cueIdx], 0.85)
                    forcedDone[fc.cueIdx] = true
                    forcedAccepted++
                }
            }
            // finalize: confidence fallback, onset snap, monotonic clamp
            var moved = 0
            for (ci in cues.indices) {
                var t = finalStarts[ci]
                if (conf[ci] < 0.2 && !forcedDone[ci]) {
                    // low confidence: blend toward original, don't jump far
                    t = if (dtwUsable) t else origStarts[ci]
                    if (abs(t - origStarts[ci]) > 6.0) t = origStarts[ci]
                }
                t = onsetSnap(t, env)
                // intro: never snap the first lyric earlier into the
                // instrumental intro (music onsets there are not vocals);
                // the held first line + countdown dots cover the intro.
                if (ci == 0) t = max(t, finalStarts[0] - 0.05)
                if (abs(t - origStarts[ci]) > 0.05) moved++
                cues[ci].t = max(0.0, t)
                finalWords[ci]?.let { ws ->
                    // shift word times by the same snap delta as the cue
                    val delta = cues[ci].t - finalStarts[ci]
                    cues[ci].words = ws.map { Word(it.text, it.start + delta, it.end + delta) }
                }
            }
            // cues without accepted forced words get fresh interpolated
            // words at their new times (never keep stale word times)
            for (ci in cues.indices) if (finalWords[ci] == null) cues[ci].words = emptyList()
            cues.sortBy { it.t }
            // monotonic: each cue at least 0.1s after the previous
            for (i in 1 until cues.size)
                if (cues[i].t < cues[i - 1].t + 0.1) cues[i].t = cues[i - 1].t + 0.1
            buildWords(cues, preserve = true)
            val anchoredPct = if (cues.isEmpty()) 0 else dtw.anchors * 100 / cues.size
            val introSec = cues.firstOrNull()?.t ?: 0.0
            return "${model.note}AI 对齐完成（${model.tier.label}）：匹配 ${dtw.anchors}/${cues.size} 句" +
                "（$anchoredPct%），精修 $forcedAccepted 句，移动 $moved 句" +
                if (introSec >= 1.2) "，片头 ${"%.1f".format(introSec)}s（首句 hold + 倒数点）" else ""
        }
    }

    /** Parse a PCM16 wav (any rate/channels) to 16k mono mid-channel samples. */
    fun readWav16k(file: File): FloatArray {
        val bytes = file.readBytes()
        require(bytes.size > 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") {
            "不是 wav 文件" }
        var channels = 1; var sampleRate = 16000; var bits = 16
        var dataOff = -1; var dataLen = 0
        var off = 12
        while (off + 8 <= bytes.size) {
            val id = String(bytes, off, 4, Charsets.US_ASCII)
            val size = (bytes[off + 4].toInt() and 0xff) or
                ((bytes[off + 5].toInt() and 0xff) shl 8) or
                ((bytes[off + 6].toInt() and 0xff) shl 16) or
                ((bytes[off + 7].toInt() and 0xff) shl 24)
            when (id) {
                "fmt " -> {
                    channels = (bytes[off + 10].toInt() and 0xff) or
                        ((bytes[off + 11].toInt() and 0xff) shl 8)
                    sampleRate = (bytes[off + 12].toInt() and 0xff) or
                        ((bytes[off + 13].toInt() and 0xff) shl 8) or
                        ((bytes[off + 14].toInt() and 0xff) shl 16) or
                        ((bytes[off + 15].toInt() and 0xff) shl 24)
                    bits = (bytes[off + 22].toInt() and 0xff) or
                        ((bytes[off + 23].toInt() and 0xff) shl 8)
                }
                "data" -> { dataOff = off + 8; dataLen = min(size, bytes.size - dataOff) }
            }
            if (dataOff >= 0 && id == "data") break
            off += 8 + size + (size % 2)
        }
        require(dataOff >= 0 && bits == 16) { "只支持 PCM16 wav" }
        val frames = dataLen / (2 * channels)
        val mono = FloatArray(frames)
        for (f in 0 until frames) {
            var s = 0f
            for (c in 0 until channels) {
                val idx = dataOff + (f * channels + c) * 2
                s += ((bytes[idx + 1].toInt() shl 8) or
                      (bytes[idx].toInt() and 0xff)).toShort() / 32768f
            }
            mono[f] = s / channels // mid channel: vocals sit in the center
        }
        if (sampleRate == 16000) return mono
        val outLen = (frames.toDouble() * 16000 / sampleRate).toInt()
        val out = FloatArray(outLen)
        val ratio = sampleRate.toDouble() / 16000
        for (i in 0 until outLen) {
            val pos = i * ratio; val i0 = pos.toInt(); val frac = (pos - i0).toFloat()
            val a = mono.getOrElse(i0) { 0f }; val b = mono.getOrElse(i0 + 1) { a }
            out[i] = a + (b - a) * frac
        }
        return out
    }

    /** Headless self-test: BPE roundtrip, DTW synthetic, tiny model load +
     *  transcribe silence/tone (and a real wav when given). Prints PASS/FAIL. */
    fun selfTest(wavPath: String?, tierIdx: Int = 0) {
        val model = ensureModel(tierIdx) { println(it) }
        loadVocab(model.vocab)
        val samplesText = listOf(
            "Hello world, this is a test!",
            "Don't run away from me tonight",
            "银线从你眼里落下来",
            "夜に駆ける 君と夏の終わり",
            "  leading and  double  spaces 123")
        var bpeOk = true
        for (s in samplesText) {
            val ids = encodeText(s)
            val back = decodeTokens(ids)
            val ok = back == s
            if (!ok) bpeOk = false
            println("BPE ${if (ok) "OK " else "FAIL"}: '$s' -> $ids -> '$back'")
        }
        println("BPE roundtrip: ${if (bpeOk) "PASS" else "FAIL"}")
        val langOk = languageToken(listOf(Cue(0.0, "银线从你眼里落下来"))) == 50260 &&
            languageToken(listOf(Cue(0.0, "夜に駆ける君と"))) == 50266 &&
            languageToken(listOf(Cue(0.0, "사랑해요 그대"))) == 50264 &&
            languageToken(listOf(Cue(0.0, "silver lines fall down"))) == 50259
        println("language token zh/ja/ko/en: ${if (langOk) "PASS" else "FAIL"}")
        // DTW synthetic: transcript shifted +2.5s from cue times
        val cues = mutableListOf(
            Cue(0.0, "silver lines fall down"),
            Cue(4.0, "don't run away tonight"),
            Cue(8.0, "we were dancing neon"))
        val transcript = mutableListOf<SegWord>()
        var t = 2.5
        for (c in cues) for (u in splitUnits(c.en)) {
            transcript.add(SegWord(u, t, t + 0.4)); t += 0.45
        }
        val dtw = dtwAlign(cues, transcript)
        val dtwOk = dtw.anchors == 3 && abs(dtw.cueStart[0] - 2.5) < 0.3 &&
            dtw.cueStart[1] > dtw.cueStart[0] && dtw.cueStart[2] > dtw.cueStart[1]
        println("DTW synthetic: anchors=${dtw.anchors} starts=${dtw.cueStart.toList()} " +
            "conf=${dtw.cueConf.toList()} ${if (dtwOk) "PASS" else "FAIL"}")
        // VAD synthetic: 3s silence, 4s tone burst, 3s silence
        val vadSamples = FloatArray(16000 * 10)
        for (i in 16000 * 3 until 16000 * 7)
            vadSamples[i] = (0.3 * sin(2 * PI * 220 * i / 16000)).toFloat()
        val wins = vadWindows(vadSamples)
        println("VAD synthetic: windows=$wins ${if (wins.size == 1 && wins[0].startSec in 2.4..3.1) "PASS" else "FAIL"}")
        // model load + transcribe silence and tone (must not crash / hallucinate much)
        Engine(model.tier, model.enc, model.dec).use { engine ->
            val silence = FloatArray(16000 * 6)
            val r1 = freeDecode(engine, silence, Window(0.0, 6.0), 50259, 0.0)
            println("tiny silence: words=${r1.words.size} avgLogprob=${"%.2f".format(r1.avgLogprob)} " +
                "noSpeech=${"%.3f".format(r1.noSpeechProb)} text='${r1.text}' PASS(no crash)")
            val tone = FloatArray(16000 * 6) {
                (0.25 * sin(2 * PI * 440 * it / 16000)).toFloat() }
            val r2 = freeDecode(engine, tone, Window(0.0, 6.0), 50259, 0.0)
            println("tiny tone: words=${r2.words.size} avgLogprob=${"%.2f".format(r2.avgLogprob)} " +
                "noSpeech=${"%.3f".format(r2.noSpeechProb)} text='${r2.text}' PASS(no crash)")
            if (wavPath != null) {
                val samples = readWav16k(File(wavPath))
                println("wav $wavPath: ${samples.size / 16000.0}s")
                val ws = vadWindows(samples)
                println("vad windows: $ws")
                for (w in ws) {
                    val r = freeDecode(engine, samples, w, 50259, 0.0)
                    println("window $w avgLogprob=${"%.2f".format(r.avgLogprob)} " +
                        "noSpeech=${"%.3f".format(r.noSpeechProb)} text='${r.text}'")
                    println("  words: ${r.words.take(40)}")
                }
            }
        }
        if (wavPath != null) {
            // end-to-end align: demo cues deliberately offset, expect them
            // pulled onto the speech in the wav
            val samples = readWav16k(File(wavPath))
            val cues = mutableListOf(
                Cue(10.0, "Silver lines fall from your eyes"),
                Cue(14.0, "Do not run away from me tonight"),
                Cue(18.0, "We were dancing in the neon light"))
            val msg = align(cues, samples, tierIdx, null) { println(it) }
            println("align e2e: $msg")
            for (c in cues) println("  cue ${"%.2f".format(c.t)}s '${c.en}' words=${c.words}")
        }
        println("selftest done")
    }
}
