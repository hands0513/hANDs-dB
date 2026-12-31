package com.hands.db

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.*
import kotlin.random.Random

// Native Whisper lyric alignment (fully on-device; audio never leaves it).
//
// Model tiers: tiny is bundled in the APK; base / small are downloaded once
// from HuggingFace (onnx-community quantized ONNX, our model — not music)
// into filesDir/models/<tier>/ and then work offline. Download failure falls
// back to bundled tiny and says so in the result message.
//
// Pipeline (accuracy upgrade):
//  1. center-emphasized mono 16k -> energy VAD -> 30s windows (4s overlap)
//     starting at speech regions, silence/intro skipped
//  2. free transcription per window (greedy; temperature retry when the
//     window looks like a hallucination), language token from lyric script,
//     per-segment avg-logprob + no-speech confidence, overlap dedupe
//  3. global monotonic DTW of transcript words vs lyric words (CJK per char)
//  4. forced-alignment pass: teacher-force the known lyric tokens window by
//     window, read the timestamp-token distribution at each word boundary
//     (local expectation around the DTW prediction) as the word start;
//     accepted only when forced confidence is not much worse than free
//  5. monotonic clamp, onset snap to envelope rising edge, low-confidence
//     cues keep original/interpolated times, per-word karaoke times from
//     forced/DTW word times with energy-valley boundary snapping.
object Whisper {

    enum class Tier(val index: Int, val id: String, val label: String,
                    val layers: Int, val heads: Int, val approxMb: Int) {
        TINY(0, "tiny", "快速 tiny", 4, 6, 0),
        BASE(1, "base", "准确 base", 6, 8, 77),
        SMALL(2, "small", "最准 small", 12, 12, 249);
        companion object { fun fromIndex(i: Int) = values().firstOrNull { it.index == i } ?: BASE }
    }

    private const val ENC_FILE = "encoder_model_quantized.onnx"
    private const val DEC_FILE = "decoder_model_merged_quantized.onnx"
    private const val VOCAB_FILE = "vocab.json"
    private const val HEAD_DIM = 64
    private const val TS_BASE = 50364          // first timestamp token (<|0.00|>)
    private const val TS_MAX = 51863           // <|30.00|>
    private const val EOT = 50257
    private const val SOT = 50258
    private const val TRANSCRIBE = 50359
    private const val NO_SPEECH = 50362
    private const val NO_TIMESTAMPS = 50363

    private var env: OrtEnvironment? = null
    private var enc: OrtSession? = null
    private var dec: OrtSession? = null
    private var loadedTier: Tier? = null
    private var vocabFwd: Map<String, Int>? = null   // token -> id (BPE encode)
    private var vocabRev: Map<Int, String>? = null   // id -> token (decode)
    private var bpe: BpeEncoder? = null

    // ------------------------------------------------------------ models ---
    private fun tierDir(ctx: Context, tier: Tier) =
        File(ctx.filesDir, "models/${tier.id}").apply { mkdirs() }

    fun isCached(ctx: Context, tier: Tier): Boolean {
        if (tier == Tier.TINY) return true
        val dir = tierDir(ctx, tier)
        return listOf(ENC_FILE, DEC_FILE, VOCAB_FILE).all {
            val f = File(dir, it); f.exists() && f.length() > 1_000_000L
        }
    }

    /** Extract a bundled asset to [dst] if missing/short. */
    private fun extractAsset(ctx: Context, asset: String, dst: File): File {
        if (!dst.exists() || dst.length() == 0L) {
            dst.parentFile?.mkdirs()
            val part = File(dst.parentFile, dst.name + ".part")
            ctx.assets.open(asset).use { input -> part.outputStream().use { input.copyTo(it) } }
            if (!part.renameTo(dst)) { part.copyTo(dst, overwrite = true); part.delete() }
        }
        return dst
    }

    private fun bundledFiles(ctx: Context): Triple<File, File, File> {
        val dir = tierDir(ctx, Tier.TINY)
        return Triple(
            extractAsset(ctx, "models/whisper-tiny/onnx/$ENC_FILE", File(dir, ENC_FILE)),
            extractAsset(ctx, "models/whisper-tiny/onnx/$DEC_FILE", File(dir, DEC_FILE)),
            extractAsset(ctx, "models/whisper-tiny/$VOCAB_FILE", File(dir, VOCAB_FILE))
        )
    }

    /**
     * Download one model file: HuggingFace first, hf-mirror fallback,
     * .part temp + rename, size verified. Returns false on any failure.
     */
    private fun downloadFile(tier: Tier, remotePath: String, dst: File,
                             label: String, onProgress: (String) -> Unit): Boolean {
        if (dst.exists() && dst.length() > 1_000_000L) return true
        val hosts = listOf(
            "https://huggingface.co/onnx-community/whisper-${tier.id}/resolve/main/$remotePath",
            "https://hf-mirror.com/onnx-community/whisper-${tier.id}/resolve/main/$remotePath"
        )
        for ((hi, url) in hosts.withIndex()) {
            val part = File(dst.parentFile, dst.name + ".part")
            try {
                onProgress("下载 ${tier.label} 模型：$label" + if (hi > 0) "（镜像重试）…" else "…")
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000; conn.readTimeout = 60_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "hANDs-dB")
                if (conn.responseCode !in 200..299) { conn.disconnect(); continue }
                val total = conn.contentLengthLong
                var done = 0L; var lastPct = -1
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val r = input.read(buf); if (r < 0) break
                            out.write(buf, 0, r); done += r
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct >= lastPct + 5) {
                                    lastPct = pct
                                    onProgress("下载 ${tier.label} 模型：$label $pct%（${done / 1048576}/${total / 1048576}MB）")
                                }
                            }
                        }
                    }
                }
                conn.disconnect()
                if (part.length() <= 1_000_000L) { part.delete(); continue }
                if (total > 0 && part.length() != total) { part.delete(); continue }
                if (dst.exists()) dst.delete()
                if (!part.renameTo(dst)) { part.copyTo(dst, overwrite = true); part.delete() }
                return dst.length() > 1_000_000L
            } catch (e: Exception) {
                runCatching { part.delete() }
            }
        }
        return false
    }

    /** Ensure tier files exist locally; null if download failed. */
    private fun ensureTierFiles(ctx: Context, tier: Tier,
                                onProgress: (String) -> Unit): Triple<File, File, File>? {
        if (tier == Tier.TINY) return bundledFiles(ctx)
        val dir = tierDir(ctx, tier)
        val encF = File(dir, ENC_FILE); val decF = File(dir, DEC_FILE); val vocF = File(dir, VOCAB_FILE)
        if (!downloadFile(tier, "onnx/$ENC_FILE", encF, "编码器", onProgress)) return null
        if (!downloadFile(tier, "onnx/$DEC_FILE", decF, "解码器", onProgress)) return null
        if (!downloadFile(tier, VOCAB_FILE, vocF, "词表", onProgress)) return null
        return Triple(encF, decF, vocF)
    }

    @Synchronized
    private fun loadTier(ctx: Context, tier: Tier, files: Triple<File, File, File>) {
        if (loadedTier == tier && enc != null && dec != null) return
        // Sessions must reload when the tier changes: close the old pair.
        runCatching { enc?.close() }; runCatching { dec?.close() }
        enc = null; dec = null; loadedTier = null
        val e = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
        enc = e.createSession(files.first.absolutePath, opts)
        dec = e.createSession(files.second.absolutePath, opts)
        val v = JSONObject(files.third.readText())
        val fwd = HashMap<String, Int>(); val rev = HashMap<Int, String>()
        val keys = v.keys()
        while (keys.hasNext()) { val k = keys.next(); val id = v.getInt(k); fwd[k] = id; rev[id] = k }
        vocabFwd = fwd; vocabRev = rev
        // vocab is identical across tiers, but rebuild to stay exact
        val mergesText = ctx.assets.open("models/merges.txt").bufferedReader().readText()
        bpe = BpeEncoder(fwd, BpeEncoder.parseMerges(mergesText))
        loadedTier = tier
    }

    // ------------------------------------------------------------- audio ---
    /**
     * 16k mono with center-channel emphasis: for stereo, mid = (L+R)/2 is
     * kept at full level and the side signal (L-R)/2 (wide accompaniment)
     * is attenuated to 25%, which pushes centered vocals forward.
     */
    private fun resample16kCenter(pcm: Pcm): FloatArray {
        val frames = pcm.data.size / pcm.channels
        val mono = FloatArray(frames)
        if (pcm.channels >= 2) {
            for (i in 0 until frames) {
                val l = pcm.data[i * pcm.channels] / 32768f
                val r = pcm.data[i * pcm.channels + 1] / 32768f
                val mid = (l + r) / 2f; val side = (l - r) / 2f
                mono[i] = mid + side * 0.25f
            }
        } else {
            for (i in 0 until frames) mono[i] = pcm.data[i] / 32768f
        }
        if (pcm.sampleRate == 16000) return mono
        val outLen = (frames.toDouble() * 16000 / pcm.sampleRate).toInt()
        val out = FloatArray(outLen)
        val ratio = pcm.sampleRate.toDouble() / 16000
        for (i in 0 until outLen) {
            val pos = i * ratio; val i0 = pos.toInt(); val frac = (pos - i0).toFloat()
            val a = mono.getOrElse(i0) { 0f }; val b = mono.getOrElse(i0 + 1) { a }
            out[i] = a + (b - a) * frac
        }
        return out
    }

    // log-mel spectrogram for one 30s window: [80][3000]
    private fun logMel(samples: FloatArray, offset: Int): FloatArray {
        val nFft = 400; val hop = 160; val nMel = 80; val frames = 3000
        val hann = FloatArray(nFft) { (0.5 - 0.5 * cos(2 * PI * it / nFft)).toFloat() }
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
        val nBins = nFft / 2 + 1
        val filters = Array(nMel) { m ->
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
        val chunk = FloatArray(480000)
        for (i in chunk.indices) {
            val idx = offset + i
            if (idx in samples.indices) chunk[i] = samples[idx]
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
        val out = FloatArray(nMel * frames)
        val re = DoubleArray(nFft); val im = DoubleArray(nFft)
        var maxLog = -1e9
        val mags = FloatArray(frames * nBins)
        for (fr in 0 until frames) {
            val start = fr * hop
            for (i in 0 until nFft) { re[i] = padded[start + i] * hann[i].toDouble(); im[i] = 0.0 }
            fft(re, im)
            for (b in 0 until nBins) {
                val mm = re[b] * re[b] + im[b] * im[b]
                mags[fr * nBins + b] = mm.toFloat()
            }
        }
        for (m in 0 until nMel) {
            val filt = filters[m]
            for (fr in 0 until frames) {
                var s = 0.0
                val base = fr * nBins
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

    // Direct DFT (n_fft=400 is not a power of two), precomputed trig tables.
    private val cosT = DoubleArray(201 * 400) { cos(-2 * PI * (it / 400) * (it % 400) / 400) }
    private val sinT = DoubleArray(201 * 400) { sin(-2 * PI * (it / 400) * (it % 400) / 400) }
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val outR = DoubleArray(201); val outI = DoubleArray(201)
        for (b in 0 until 201) {
            var sr = 0.0; var si = 0.0; val base = b * 400
            for (i in 0 until 400) { sr += re[i] * cosT[base + i]; si += re[i] * sinT[base + i] }
            outR[b] = sr; outI[b] = si
        }
        for (b in 0 until 201) { re[b] = outR[b]; im[b] = outI[b] }
    }

    // ----------------------------------------------------------- decoder ---
    /** One decoder session run state: KV cache + last-position logits. */
    private class DecoderState(
        private val tier: Tier,
        private val hidden: OnnxTensor,
        langToken: Int
    ) {
        private var past: Map<String, OnnxTensor>? = null
        private var pending: LongArray = longArrayOf(SOT.toLong(), langToken.toLong(), TRANSCRIBE.toLong())
        var steps = 0; private set

        /**
         * Feed [pending] tokens, return a copy of the last-position logits.
         * Caller then decides the next token and calls [advance].
         */
        fun logits(): FloatArray {
            val e = env!!; val decoder = dec!!
            val inputs = HashMap<String, OnnxTensor>()
            val idsTensor = OnnxTensor.createTensor(
                e, LongBuffer.wrap(pending), longArrayOf(1, pending.size.toLong()))
            inputs["input_ids"] = idsTensor
            inputs["encoder_hidden_states"] = hidden
            val cacheTensor = OnnxTensor.createTensor(e, booleanArrayOf(past != null))
            inputs["use_cache_branch"] = cacheTensor
            val emptyPast = mutableListOf<OnnxTensor>()
            if (past == null) {
                for (l in 0 until tier.layers) for (kind in listOf("decoder", "encoder"))
                    for (kv in listOf("key", "value")) {
                        val t = OnnxTensor.createTensor(
                            e, FloatBuffer.wrap(FloatArray(0)),
                            longArrayOf(1, tier.heads.toLong(), 0, HEAD_DIM.toLong()))
                        emptyPast.add(t)
                        inputs["past_key_values.$l.$kind.$kv"] = t
                    }
            } else inputs.putAll(past!!)
            val out = decoder.run(inputs)
            steps++
            val logitsTensor = out[0] as OnnxTensor
            val shape = logitsTensor.info.shape // [1, seq, vocab]
            val seq = shape[1].toInt(); val vocabSize = shape[2].toInt()
            val buf = logitsTensor.floatBuffer
            val base = (seq - 1) * vocabSize
            val copy = FloatArray(vocabSize)
            for (i in 0 until vocabSize) copy[i] = buf.get(base + i)
            // Optimum merged decoder: on cache-branch steps the returned
            // present.*.encoder.* KV are dummies ([0,heads,1,64]) — feeding
            // them back crashes reshape on step 3 (verified on desktop ORT).
            // Keep the first step's encoder KV for the whole window and
            // only roll the decoder KV forward.
            val firstStep = past == null
            val newPast = HashMap<String, OnnxTensor>()
            if (!firstStep) {
                for ((k, v) in past!!) if (k.contains(".encoder.")) newPast[k] = v
            }
            for (l in 0 until tier.layers) for (kv in listOf("key", "value")) {
                val t = out.get("present.$l.decoder.$kv").orElse(null) as? OnnxTensor
                if (t != null) newPast["past_key_values.$l.decoder.$kv"] = t
                if (firstStep) {
                    val et = out.get("present.$l.encoder.$kv").orElse(null) as? OnnxTensor
                    if (et != null) newPast["past_key_values.$l.encoder.$kv"] = et
                }
            }
            // Closing a Result closes its tensors: pin the first Result
            // (owns encoder KV) for the window, keep only the latest other.
            if (firstStep) firstResult = out else {
                pastResults.add(out)
                if (pastResults.size > 1) {
                    val old = pastResults.removeAt(0)
                    runCatching { old.close() }
                }
            }
            past = newPast
            runCatching { idsTensor.close() }; runCatching { cacheTensor.close() }
            emptyPast.forEach { runCatching { it.close() } }
            return copy
        }

        private val pastResults = mutableListOf<OrtSession.Result>()
        private var firstResult: OrtSession.Result? = null

        fun advance(token: Int) { pending = longArrayOf(token.toLong()) }

        fun close() {
            pastResults.forEach { runCatching { it.close() } }
            pastResults.clear()
            runCatching { firstResult?.close() }; firstResult = null; past = null
        }
    }

    private fun logSumExp(logits: FloatArray): Double {
        var mx = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > mx) mx = v
        var s = 0.0
        for (v in logits) s += exp((v - mx).toDouble())
        return mx + ln(s)
    }

    private fun logProb(logits: FloatArray, token: Int): Double =
        logits[token] - logSumExp(logits)

    private fun allowedFree(token: Int, lastTs: Int): Boolean = when {
        token == EOT -> true
        token >= TS_BASE -> token >= lastTs // timestamps non-decreasing
        token >= EOT -> false               // sot/lang/task/no-speech/no-ts
        else -> true
    }

    data class FreeResult(
        val segments: List<SegInfo>,
        val avgLogprob: Double,
        val noSpeechProb: Double,
        val tokenCount: Int,
        val repetition: Double
    )

    /** Free transcription of one 30s window. [temperature] 0 = greedy. */
    private fun decodeFree(tier: Tier, hidden: OnnxTensor, langToken: Int,
                           windowStart: Double, windowDur: Double,
                           temperature: Double, seed: Long): FreeResult {
        val state = DecoderState(tier, hidden, langToken)
        val rng = Random(seed)
        val generated = mutableListOf<Int>()
        val genLogprobs = mutableListOf<Double>() // aligned with generated, text tokens only count later
        var noSpeech = 0.0
        var lastTs = TS_BASE
        try {
            var step = 0
            while (step < 320) {
                step++
                val logits = state.logits()
                if (step == 1) noSpeech = exp(logProb(logits, NO_SPEECH)).coerceIn(0.0, 1.0)
                val pick: Int = if (temperature <= 0.0) {
                    var best = EOT; var bestV = Float.NEGATIVE_INFINITY
                    for (i in logits.indices) {
                        if (!allowedFree(i, lastTs)) continue
                        if (logits[i] > bestV) { bestV = logits[i]; best = i }
                    }
                    best
                } else {
                    // top-50 temperature sampling, seeded for reproducibility
                    val sortedCopy = logits.copyOf().also { it.sortDescending() }
                    val threshold = sortedCopy[min(60, sortedCopy.size - 1)]
                    val cand = logits.indices
                        .filter { allowedFree(it, lastTs) && logits[it] >= threshold }
                        .sortedByDescending { logits[it] }.take(50)
                    val mx = logits[cand[0]].toDouble()
                    val weights = cand.map { exp((logits[it] - mx) / temperature) }
                    var r = rng.nextDouble() * weights.sum()
                    var chosen = cand.last()
                    for (k in cand.indices) { r -= weights[k]; if (r <= 0) { chosen = cand[k]; break } }
                    chosen
                }
                if (pick == EOT) break
                generated.add(pick)
                genLogprobs.add(logProb(logits, pick))
                if (pick >= TS_BASE) lastTs = pick
                state.advance(pick)
            }
        } finally { state.close() }

        // Parse timestamp-delimited segments with per-segment confidence.
        val segs = mutableListOf<SegInfo>()
        var curStart: Double? = null
        val curTokens = mutableListOf<Int>(); val curLps = mutableListOf<Double>()
        fun flush(endT: Double) {
            val s = curStart ?: return
            val text = bpe!!.decode(curTokens, vocabRev!!).trim()
            if (text.isNotEmpty()) {
                val avg = if (curLps.isEmpty()) -3.0 else curLps.average()
                segs.add(SegInfo(windowStart + s, windowStart + max(endT, s + 0.05),
                    text, avg, noSpeech))
            }
            curTokens.clear(); curLps.clear()
        }
        for ((idx, id) in generated.withIndex()) {
            if (id >= TS_BASE) {
                val t = ((id - TS_BASE) * 0.02).coerceIn(0.0, 30.0)
                if (curStart == null) {
                    // text before the first timestamp: segment from window start
                    if (curTokens.isNotEmpty()) { curStart = 0.0; flush(t) }
                    curStart = t
                } else { flush(t); curStart = t }
            } else { curTokens.add(id); curLps.add(genLogprobs[idx]) }
        }
        flush(min(30.0, windowDur))
        if (curStart == null && generated.any { it < EOT }) {
            val text = bpe!!.decode(generated, vocabRev!!).trim()
            if (text.isNotEmpty()) {
                val lps = generated.indices.filter { generated[it] < EOT }.map { genLogprobs[it] }
                segs.add(SegInfo(windowStart, windowStart + min(30.0, windowDur),
                    text, if (lps.isEmpty()) -3.0 else lps.average(), noSpeech))
            }
        }
        val textLps = generated.indices.filter { generated[it] < EOT }.map { genLogprobs[it] }
        return FreeResult(
            segments = segs,
            avgLogprob = if (textLps.isEmpty()) -9.0 else textLps.average(),
            noSpeechProb = noSpeech,
            tokenCount = textLps.size,
            repetition = repetitionRatio(generated.filter { it < EOT })
        )
    }

    /**
     * Expected timestamp (seconds, relative to window) from the timestamp
     * token distribution: argmax inside ±[searchRadius] of [predicted],
     * then local expectation over ±0.5s around that argmax.
     * Returns (time, peakProbWithinSearch) — low peak = unreliable.
     */
    private fun expectedTimestamp(logits: FloatArray, predicted: Double,
                                  searchRadius: Double = 3.0): Pair<Double, Double> {
        val lo = max(TS_BASE, TS_BASE + ((predicted - searchRadius) / 0.02).roundToInt())
        val hi = min(TS_MAX, TS_BASE + ((predicted + searchRadius) / 0.02).roundToInt())
        var best = lo; var bestV = Float.NEGATIVE_INFINITY
        for (t in lo..hi) if (logits[t] > bestV) { bestV = logits[t]; best = t }
        val eLo = max(TS_BASE, best - 25); val eHi = min(TS_MAX, best + 25)
        var mx = Float.NEGATIVE_INFINITY
        for (t in eLo..eHi) if (logits[t] > mx) mx = logits[t]
        var sum = 0.0; var wsum = 0.0
        for (t in eLo..eHi) {
            val w = exp((logits[t] - mx).toDouble())
            sum += w; wsum += w * (t - TS_BASE) * 0.02
        }
        val expected = if (sum > 0) wsum / sum else (best - TS_BASE) * 0.02
        // peak probability mass of the argmax within the searched range
        var sMx = Float.NEGATIVE_INFINITY
        for (t in lo..hi) if (logits[t] > sMx) sMx = logits[t]
        var sSum = 0.0
        for (t in lo..hi) sSum += exp((logits[t] - sMx).toDouble())
        val peak = if (sSum > 0) exp((bestV - sMx).toDouble()) / sSum else 0.0
        return expected to peak
    }

    data class ForcedWord(val wordIdx: Int, val tokens: List<Int>, val predictedStart: Double)
    data class ForcedResult(
        val wordStarts: Map<Int, Double>, // wordIdx -> absolute start
        val avgLogprob: Double,
        val meanPeak: Double
    )

    /**
     * Teacher-force known lyric words in one window:
     *   prompt, <|t1|>, word1 tokens, <|t2|>, word2 tokens, ...
     * At each word boundary the timestamp distribution gives the word start;
     * the forced word tokens' logprobs give the confidence.
     */
    private fun decodeForced(tier: Tier, hidden: OnnxTensor, langToken: Int,
                             windowStart: Double, words: List<ForcedWord>): ForcedResult {
        val state = DecoderState(tier, hidden, langToken)
        val starts = HashMap<Int, Double>()
        val lps = mutableListOf<Double>()
        var peakSum = 0.0; var peakCount = 0
        var lastRel = 0.0
        try {
            for (w in words) {
                if (w.tokens.isEmpty()) continue
                // boundary: read timestamp distribution
                val logits = state.logits()
                val predictedRel = (w.predictedStart - windowStart).coerceIn(0.0, 29.9)
                val (rel, peak) = expectedTimestamp(logits, predictedRel)
                val relClamped = rel.coerceIn(max(0.0, lastRel), 29.98)
                starts[w.wordIdx] = windowStart + relClamped
                peakSum += peak; peakCount++
                lastRel = relClamped
                val tsToken = (TS_BASE + (relClamped / 0.02).roundToInt()).coerceIn(TS_BASE, TS_MAX)
                state.advance(tsToken)
                // teacher-force the word tokens
                for (tok in w.tokens) {
                    val lg = state.logits()
                    lps.add(logProb(lg, tok))
                    state.advance(tok)
                }
            }
        } finally { state.close() }
        return ForcedResult(
            wordStarts = starts,
            avgLogprob = if (lps.isEmpty()) -9.0 else lps.average(),
            meanPeak = if (peakCount == 0) 0.0 else peakSum / peakCount
        )
    }

    // ------------------------------------------------------------ encode ---
    private class EncodedWindow(val start: Double, val result: OrtSession.Result,
                                val melTensor: OnnxTensor) {
        val hidden: OnnxTensor get() = result[0] as OnnxTensor
        fun close() { runCatching { result.close() }; runCatching { melTensor.close() } }
    }

    private fun encodeWindow(samples: FloatArray, startSec: Double): EncodedWindow {
        val e = env!!; val encoder = enc!!
        val mel = logMel(samples, (startSec * 16000).roundToInt())
        val melTensor = OnnxTensor.createTensor(e, FloatBuffer.wrap(mel), longArrayOf(1, 80, 3000))
        val out = encoder.run(mapOf("input_features" to melTensor))
        return EncodedWindow(startSec, out, melTensor)
    }

    // -------------------------------------------------------------- main ---
    /**
     * Align [cues] against [pcm] with the selected tier. Returns a summary
     * message. Throws on hard failure (caller falls back to waveform align).
     */
    @Synchronized
    fun alignWithWhisper(ctx: Context, cues: MutableList<Cue>, pcm: Pcm,
                         tierIndex: Int, onProgress: (String) -> Unit): String {
        if (cues.isEmpty()) return "没有歌词"
        val requested = Tier.fromIndex(tierIndex)
        var fellBack = false
        var tier = requested
        var files = ensureTierFiles(ctx, tier, onProgress)
        if (files == null) {
            // download failed: bundled tiny, and say so in the result
            tier = Tier.TINY; fellBack = true
            onProgress("${requested.label} 模型下载失败，改用内置 tiny…")
            files = bundledFiles(ctx)
        }
        loadTier(ctx, tier, files)

        val originalTimes = DoubleArray(cues.size) { cues[it].t }
        val lyricText = cues.joinToString("\n") { it.en }
        val langToken = langTokenFor(lyricText)
        val samples = resample16kCenter(pcm)
        val duration = samples.size / 16000.0
        val envelope = pcm.envelope()

        // ---- pass 1: VAD windows + free transcription
        val regions = vadRegions(samples)
        if (regions.isEmpty()) return "AI 没识别出人声（疑似静音），已保留原时间"
        val windows = planWindows(regions, duration)
        val encoded = mutableListOf<EncodedWindow>()
        val allSegs = mutableListOf<SegInfo>()
        val windowLogprob = mutableListOf<Pair<Region, Double>>()
        try {
            windows.forEachIndexed { wi, win ->
                onProgress("AI 对齐中（${tier.label}）${wi + 1}/${windows.size} 段…")
                val ew = encodeWindow(samples, win.start)
                val retain = windows.size <= 14
                if (retain) encoded.add(ew)
                var res = decodeFree(tier, ew.hidden, langToken, win.start,
                    min(30.0, duration - win.start), 0.0, seed = 0)
                // hallucination check: very low confidence or heavy repetition
                if ((res.avgLogprob < -1.0 || res.repetition > 0.35) && res.noSpeechProb < 0.9) {
                    onProgress("AI 对齐中（${tier.label}）${wi + 1}/${windows.size} 段置信低，重试…")
                    val retry = decodeFree(tier, ew.hidden, langToken, win.start,
                        min(30.0, duration - win.start), 0.4,
                        seed = (win.start * 100).toLong() + 7919)
                    if (retry.tokenCount > 0 && retry.avgLogprob > res.avgLogprob) res = retry
                }
                if (!retain) ew.close()
                windowLogprob.add(win to res.avgLogprob)
                for (seg in res.segments) {
                    // drop very-low-confidence / high no-speech segments
                    val drop = (seg.noSpeechProb > 0.6 && seg.avgLogprob < -1.0) ||
                        seg.avgLogprob < -2.2 ||
                        seg.text.none { it.isLetterOrDigit() }
                    if (!drop) allSegs.add(seg)
                }
            }
            val segs = dedupeSegments(allSegs)
            if (segs.isEmpty()) {
                return "AI（${tier.label}）没识别出人声，已保留原时间" +
                    if (fellBack) "（${requested.label} 下载失败，已用内置 tiny）" else ""
            }

            // ---- pass 2: DTW transcript words vs lyric words
            val (lyric, displayWords) = lyricUnits(cues.map { it.en })
            val transcript = segs.flatMap { transcriptUnits(it.text, it.start, it.end, it.conf) }
                .sortedBy { it.time }
            val dtw = dtwAlign(lyric, transcript, cues.size, originalTimes)

            // predicted start per display word from DTW unit times
            val wordPredicted = DoubleArray(displayWords.size) { wi ->
                val w = displayWords[wi]
                if (w.unitIdx.isNotEmpty()) dtw.unitTimes[w.unitIdx.first()]
                else dtw.cueTimes[w.cueIdx]
            }

            // ---- pass 3: forced alignment per cue group / window
            // BPE tokens per display word: latin words get a leading space
            // (as after a timestamp token in real Whisper text), CJK per char.
            val encoder = bpe!!
            val wordTokens: List<List<Int>> = displayWords.map { w ->
                val cjkWord = w.text.any { isCjk(it) }
                encoder.encode(if (cjkWord) w.text else " " + w.text)
            }
            // group consecutive cues into <=26s spans with a token budget
            data class Group(val cueFrom: Int, val cueTo: Int, val windowStart: Double)
            val groups = mutableListOf<Group>()
            var gFrom = 0
            while (gFrom < cues.size) {
                var gTo = gFrom
                var budget = 0
                while (gTo + 1 < cues.size) {
                    val nextCuesWords = displayWords.indices.filter { displayWords[it].cueIdx == gTo + 1 }
                    val nextBudget = budget + nextCuesWords.sumOf { wordTokens[it].size + 1 }
                    val span = dtw.cueTimes[gTo + 1] - dtw.cueTimes[gFrom]
                    if (span > 25.0 || nextBudget > 340) break
                    gTo++; budget = nextBudget
                }
                val firstT = dtw.cueTimes[gFrom]
                val lastT = dtw.cueTimes[gTo]
                var wStart = max(0.0, firstT - 0.75)
                if (lastT > wStart + 28.5) wStart = max(0.0, lastT - 28.5)
                groups.add(Group(gFrom, gTo, wStart))
                gFrom = gTo + 1
            }

            val forcedStarts = HashMap<Int, Double>()
            var forcedCues = 0
            groups.forEachIndexed { gi, g ->
                val wordsInGroup = displayWords.indices
                    .filter { displayWords[it].cueIdx in g.cueFrom..g.cueTo && wordTokens[it].isNotEmpty() }
                if (wordsInGroup.isEmpty()) return@forEachIndexed
                onProgress("强制对齐中（${tier.label}）${gi + 1}/${groups.size} 组…")
                // reuse a cached encoder output when a free window starts close
                val cached = encoded.minByOrNull { abs(it.start - g.windowStart) }
                    ?.takeIf { abs(it.start - g.windowStart) < 0.6 }
                val ew = cached ?: encodeWindow(samples, g.windowStart)
                try {
                    val forced = decodeForced(tier, ew.hidden, langToken, ew.start,
                        wordsInGroup.map { wi -> ForcedWord(wi, wordTokens[wi], wordPredicted[wi]) })
                    // free-pass confidence for the overlapping window(s)
                    val freeLp = windowLogprob
                        .filter { it.first.start < ew.start + 30 && it.first.end > ew.start }
                        .map { it.second }.maxOrNull() ?: -1.0
                    val deviations = forced.wordStarts.entries
                        .map { abs(it.value - wordPredicted[it.key]) }.sorted()
                    val medianDev = if (deviations.isEmpty()) 99.0 else deviations[deviations.size / 2]
                    val accept = forced.wordStarts.isNotEmpty() &&
                        forced.avgLogprob >= freeLp - 1.2 &&
                        forced.avgLogprob > -2.5 &&
                        medianDev <= 2.0
                    if (accept) {
                        // per-word guard: a single wild word keeps its DTW time
                        for ((wi, t) in forced.wordStarts) {
                            if (abs(t - wordPredicted[wi]) <= 3.0) forcedStarts[wi] = t
                        }
                        forcedCues += (g.cueTo - g.cueFrom + 1)
                    }
                } finally {
                    if (ew !== cached) ew.close()
                }
            }

            // ---- assemble final cue / word times
            val confidentShifts = cues.indices
                .filter { dtw.cueConf[it] >= 0.34 || displayWords.indices.any { wi ->
                    displayWords[wi].cueIdx == it && forcedStarts.containsKey(wi) } }
                .map { dtw.cueTimes[it] - originalTimes[it] }.sorted()
            val medianShift = if (confidentShifts.isEmpty()) 0.0
                else confidentShifts[confidentShifts.size / 2]

            val finalCueTimes = DoubleArray(cues.size)
            var matchedCues = 0; var fallbackCues = 0
            for (c in cues.indices) {
                val firstWord = displayWords.indexOfFirst { it.cueIdx == c }
                val forcedT = if (firstWord >= 0) forcedStarts[firstWord] else null
                val conf = dtw.cueConf[c]
                finalCueTimes[c] = when {
                    forcedT != null -> { matchedCues++; forcedT }
                    conf >= 0.30 -> { matchedCues++; dtw.cueTimes[c] }
                    conf >= 0.12 -> {
                        // weak match: blend DTW with original+median shift
                        fallbackCues++
                        dtw.cueTimes[c] * 0.5 + (originalTimes[c] + medianShift) * 0.5
                    }
                    else -> {
                        // low confidence: keep original (shifted by the global
                        // median) unless DTW interpolation is anchored nearby
                        fallbackCues++
                        val prevConf = (c - 1 downTo 0).firstOrNull { dtw.cueConf[it] >= 0.30 }
                        val nextConf = (c + 1 until cues.size).firstOrNull { dtw.cueConf[it] >= 0.30 }
                        if (prevConf != null && nextConf != null &&
                            dtw.cueTimes[nextConf] - dtw.cueTimes[prevConf] < 20.0) dtw.cueTimes[c]
                        else originalTimes[c] + medianShift
                    }
                }
            }
            // onset snap cue starts (damped), then monotonic clamp
            for (c in cues.indices) {
                if (dtw.cueConf[c] >= 0.12 || displayWords.indices.any {
                        displayWords[it].cueIdx == c && forcedStarts.containsKey(it) }) {
                    finalCueTimes[c] = onsetSnap(finalCueTimes[c], envelope)
                }
            }
            // Intro guard: respect a known intro — without confident vocal
            // evidence for the first cue, never collapse it toward 0 onto
            // intro instruments; keep it near the original first-cue time.
            var introNote = ""
            if (originalTimes[0] >= 2.0) {
                val firstWord0 = displayWords.indexOfFirst { it.cueIdx == 0 }
                val hasEvidence = dtw.cueConf[0] >= 0.30 ||
                    (firstWord0 >= 0 && forcedStarts.containsKey(firstWord0))
                val floor = max(0.8, originalTimes[0] - 1.5)
                if (!hasEvidence && finalCueTimes[0] < floor) {
                    finalCueTimes[0] = floor
                    introNote = "，前奏保留首句 ${"%.1f".format(floor)}s"
                }
            }
            monotonicClamp(finalCueTimes, 0.05)

            // per-word times: forced start > DTW unit time > proportional;
            // boundaries valley-snapped, then clamped inside the cue span.
            for (c in cues.indices) {
                val cue = cues[c]
                cue.t = finalCueTimes[c]
                val wordsOfCue = displayWords.indices.filter { displayWords[it].cueIdx == c }
                if (wordsOfCue.isEmpty()) { cue.words = emptyList(); continue }
                val cueEnd = if (c + 1 < cues.size) finalCueTimes[c + 1] else cue.t + 4.0
                val starts = DoubleArray(wordsOfCue.size)
                var anyReal = false
                wordsOfCue.forEachIndexed { k, wi ->
                    val w = displayWords[wi]
                    val real = forcedStarts[wi]
                        ?: w.unitIdx.firstOrNull()?.let { ui ->
                            if (dtw.matched[ui] || dtw.cueConf[c] >= 0.30) dtw.unitTimes[ui] else null
                        }
                    if (real != null) { starts[k] = real; anyReal = true }
                    else starts[k] = Double.NaN
                }
                if (!anyReal) {
                    // proportional inside cue span (fallback cues)
                    val span = (cueEnd - cue.t).coerceIn(0.3, 12.0)
                    val total = wordsOfCue.sumOf { displayWords[it].text.length.coerceAtLeast(1) }.toDouble()
                    var acc = cue.t
                    cue.words = wordsOfCue.map { wi ->
                        val w = displayWords[wi]
                        val d = span * w.text.length.coerceAtLeast(1) / total
                        Word(w.text, acc, acc + d).also { acc += d }
                    }
                } else {
                    // fill gaps by interpolation, anchor first word at cue start
                    if (starts[0].isNaN()) starts[0] = cue.t
                    var lastKnown = 0
                    for (k in 1 until starts.size) {
                        if (!starts[k].isNaN()) {
                            for (g in lastKnown + 1 until k) {
                                val f = (g - lastKnown).toDouble() / (k - lastKnown)
                                starts[g] = starts[lastKnown] + (starts[k] - starts[lastKnown]) * f
                            }
                            lastKnown = k
                        }
                    }
                    for (k in lastKnown + 1 until starts.size) {
                        starts[k] = starts[lastKnown] +
                            (cueEnd - starts[lastKnown]) * (k - lastKnown) / (starts.size - lastKnown)
                    }
                    starts[0] = cue.t
                    // energy-valley snap on internal boundaries, then clamp
                    for (k in 1 until starts.size) starts[k] = valleySnap(starts[k], envelope)
                    monotonicClamp(starts, 0.03)
                    cue.words = wordsOfCue.mapIndexed { k, wi ->
                        val end = if (k + 1 < starts.size) starts[k + 1]
                            else max(starts[k] + 0.15, min(cueEnd, starts[k] + 1.2))
                        Word(displayWords[wi].text, starts[k], max(end, starts[k] + 0.03))
                    }
                }
            }
            cues.sortBy { it.t }
            buildWords(cues, preserve = true)

            val forcedNote = "强制精修 $forcedCues 句"
            val fallbackNote = if (fallbackCues > 0) "，低置信保留 $fallbackCues 句" else ""
            val downloadNote = if (fellBack) "（${requested.label} 下载失败，已用内置 tiny）" else ""
            return "AI 对齐完成（${tier.label}）：匹配 $matchedCues/${cues.size} 句，" +
                "中位偏移 ${"%.2f".format(medianShift)}s，$forcedNote$fallbackNote$introNote$downloadNote"
        } finally {
            encoded.forEach { it.close() }
        }
    }
}
