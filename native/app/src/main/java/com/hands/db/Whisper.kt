package com.hands.db

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.*

// Native Whisper-tiny alignment: bundled ONNX models (assets/models/whisper-tiny)
// + ONNX Runtime, fully offline, audio never leaves device.
// Pipeline: resample 16k mono -> log-mel (80, n_fft 400, hop 160, Hann, Slaney mel)
// -> encoder -> greedy decoder with KV cache and timestamp tokens
// -> transcript segments -> match words against existing cues, shift cue times.
object Whisper {
    private var env: OrtEnvironment? = null
    private var enc: OrtSession? = null
    private var dec: OrtSession? = null
    private var vocab: Map<Int, String>? = null

    private fun assetFile(ctx: Context, path: String): File {
        val f = File(ctx.filesDir, path.substringAfterLast('/'))
        if (!f.exists() || f.length() == 0L) {
            ctx.assets.open(path).use { input -> f.outputStream().use { input.copyTo(it) } }
        }
        return f
    }

    private fun ensure(ctx: Context) {
        if (enc != null) return
        val e = OrtEnvironment.getEnvironment(); env = e
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
        enc = e.createSession(assetFile(ctx, "models/whisper-tiny/onnx/encoder_model_quantized.onnx").absolutePath, opts)
        dec = e.createSession(assetFile(ctx, "models/whisper-tiny/onnx/decoder_model_merged_quantized.onnx").absolutePath, opts)
        val v = JSONObject(ctx.assets.open("models/whisper-tiny/vocab.json").bufferedReader().readText())
        val map = HashMap<Int, String>()
        val keys = v.keys()
        while (keys.hasNext()) { val k = keys.next(); map[v.getInt(k)] = k }
        vocab = map
    }

    // GPT-2 byte decoder: unicode codepoints mapped back to bytes
    private val byteDec: Map<Char, Int> by lazy {
        val bs = mutableListOf<Int>()
        for (b in 33..126) bs.add(b)
        for (b in 161..172) bs.add(b)
        for (b in 174..255) bs.add(b)
        val cs = bs.toMutableList(); var n = 0
        for (b in 0..255) if (b !in bs) { bs.add(b); cs.add(256 + n); n++ }
        cs.indices.associate { cs[it].toChar() to bs[it] }
    }
    private fun decodeTokens(ids: List<Int>): String {
        val v = vocab ?: return ""
        val bytes = mutableListOf<Byte>()
        for (id in ids) {
            if (id >= 50257) continue
            val tok = v[id] ?: continue
            for (ch in tok) byteDec[ch]?.let { bytes.add(it.toByte()) }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private fun resample16k(pcm: Pcm): FloatArray {
        val frames = pcm.data.size / pcm.channels
        val mono = FloatArray(frames)
        for (i in 0 until frames) {
            var s = 0f
            for (c in 0 until pcm.channels) s += pcm.data[i * pcm.channels + c] / 32768f
            mono[i] = s / pcm.channels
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

    // log-mel spectrogram for one 30s chunk: [80][3000]
    private fun logMel(samples: FloatArray, offset: Int): FloatArray {
        val nFft = 400; val hop = 160; val nMel = 80; val frames = 3000
        val hann = FloatArray(nFft) { (0.5 - 0.5 * cos(2 * PI * it / nFft)).toFloat() }
        // Slaney mel filterbank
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
        // reflect-pad like whisper (pad n_fft/2 both sides of chunk window)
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
        val out = FloatArray(nMel * frames)
        val re = DoubleArray(nFft); val im = DoubleArray(nFft)
        var maxLog = -1e9
        val mags = FloatArray(frames * nBins)
        for (fr in 0 until frames) {
            val start = fr * hop
            for (i in 0 until nFft) { re[i] = padded[start + i] * hann[i].toDouble(); im[i] = 0.0 }
            fft(re, im)
            for (b in 0 until nBins) {
                val m = re[b] * re[b] + im[b] * im[b]
                mags[fr * nBins + b] = m.toFloat()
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

    // naive DFT via Cooley-Tukey on zero-padded 512? n_fft=400 not power of 2:
    // use direct DFT with precomputed trig (201 bins x 400) - acceptable for tiny.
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

    data class Seg(val start: Double, val end: Double, val text: String)

    fun transcribe(ctx: Context, pcm: Pcm, onProgress: (String) -> Unit): List<Seg> {
        ensure(ctx)
        val e = env!!; val encoder = enc!!; val decoder = dec!!
        val samples = resample16k(pcm)
        val segs = mutableListOf<Seg>()
        val chunkLen = 480000
        var offset = 0; var chunkIdx = 0
        val totalChunks = max(1, ceil(samples.size.toDouble() / chunkLen).toInt())
        while (offset < samples.size) {
            chunkIdx++
            onProgress("AI 对齐中 $chunkIdx/$totalChunks 段…")
            val mel = logMel(samples, offset)
            val melTensor = OnnxTensor.createTensor(e, FloatBuffer.wrap(mel), longArrayOf(1, 80, 3000))
            val encOut = encoder.run(mapOf("input_features" to melTensor))
            val hidden = encOut[0] as OnnxTensor
            // greedy decode with KV cache
            val prompt = longArrayOf(50258, 50259, 50359) // sot, en, transcribe (timestamps on)
            var past: Map<String, OnnxTensor>? = null
            var inputIds = prompt
            val generated = mutableListOf<Int>()
            var step = 0
            while (step < 224) {
                step++
                val inputs = HashMap<String, OnnxTensor>()
                inputs["input_ids"] = OnnxTensor.createTensor(e, LongBuffer.wrap(inputIds), longArrayOf(1, inputIds.size.toLong()))
                inputs["encoder_hidden_states"] = hidden
                inputs["use_cache_branch"] = OnnxTensor.createTensor(e, booleanArrayOf(past != null))
                if (past == null) {
                    for (l in 0 until 4) for (kind in listOf("decoder", "encoder")) for (kv in listOf("key", "value")) {
                        inputs["past_key_values.$l.$kind.$kv"] = OnnxTensor.createTensor(
                            e, FloatBuffer.wrap(FloatArray(0)), longArrayOf(1, 6, 0, 64))
                    }
                } else inputs.putAll(past)
                val out = decoder.run(inputs)
                val logits = out[0] as OnnxTensor
                val shape = logits.info.shape // [1, seq, vocab]
                val seq = shape[1].toInt(); val vocabSize = shape[2].toInt()
                val buf = logits.floatBuffer
                val base = (seq - 1) * vocabSize
                var best = 0; var bestV = Float.NEGATIVE_INFINITY
                for (i in 0 until vocabSize) {
                    // suppress no_timestamps / sot etc.
                    if (i == 50363 || i == 50258) continue
                    val v = buf.get(base + i)
                    if (v > bestV) { bestV = v; best = i }
                }
                // collect present.* as next past
                val newPast = HashMap<String, OnnxTensor>()
                for (l in 0 until 4) for (kind in listOf("decoder", "encoder")) for (kv in listOf("key", "value")) {
                    val name = "present.$l.$kind.$kv"
                    val t = out.get(name).orElse(null) as? OnnxTensor
                    if (t != null) newPast["past_key_values.$l.$kind.$kv"] = t
                }
                past?.values?.forEach { runCatching { it.close() } }
                past = newPast
                if (best == 50257) break // eot
                generated.add(best)
                inputIds = longArrayOf(best.toLong())
            }
            past?.values?.forEach { runCatching { it.close() } }
            encOut.close(); melTensor.close()
            // parse timestamp tokens: >=50364, each 0.02s
            val chunkStart = offset / 16000.0
            var curStart: Double? = null; val curTokens = mutableListOf<Int>()
            fun flush(endT: Double) {
                val s = curStart ?: return
                val text = decodeTokens(curTokens).trim()
                if (text.isNotEmpty()) segs.add(Seg(chunkStart + s, chunkStart + endT, text))
                curTokens.clear()
            }
            for (id in generated) {
                if (id >= 50364) {
                    val t = (id - 50364) * 0.02
                    if (curStart == null) curStart = t else { flush(t); curStart = t }
                } else curTokens.add(id)
            }
            flush(min(30.0, (samples.size - offset) / 16000.0))
            if (curStart == null && generated.isNotEmpty()) {
                val text = decodeTokens(generated).trim()
                if (text.isNotEmpty()) segs.add(Seg(chunkStart, chunkStart + 30, text))
            }
            offset += chunkLen
        }
        return segs
    }

    // Match transcript segments to cues by normalized word overlap, shift cue times.
    fun alignWithWhisper(ctx: Context, cues: MutableList<Cue>, pcm: Pcm, onProgress: (String) -> Unit): String {
        if (cues.isEmpty()) return "没有歌词"
        val segs = transcribe(ctx, pcm, onProgress)
        if (segs.isEmpty()) return "AI 没识别出人声，已保留原时间"
        fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9\\u4e00-\\u9fff ]"), " ")
            .split(Regex("\\s+")).filter { it.length > 1 }.toSet()
        var matched = 0
        val shifts = mutableListOf<Double>()
        for (cue in cues) {
            val cw = norm(cue.en); if (cw.isEmpty()) continue
            var best: Seg? = null; var bestScore = 0.0
            for (seg in segs) {
                if (abs(seg.start - cue.t) > 20) continue
                val sw = norm(seg.text); if (sw.isEmpty()) continue
                val score = cw.intersect(sw).size.toDouble() / cw.size
                if (score > bestScore) { bestScore = score; best = seg }
            }
            if (best != null && bestScore >= 0.34) {
                shifts.add(best.start - cue.t); matched++
                cue.t = best.start
                // Whisper segment timestamps -> per-word timing inside the
                // recognized segment span (karaoke fill follows the voice).
                val parts = if (mostlyHan(cue.en)) cue.en.map { it.toString() }
                            else cue.en.split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (parts.isNotEmpty() && best.end > best.start) {
                    val total = parts.sumOf { it.length.coerceAtLeast(1) }.toDouble()
                    var acc = best.start
                    cue.words = parts.map { w ->
                        val d = (best.end - best.start) * w.length.coerceAtLeast(1) / total
                        Word(w, acc, acc + d).also { acc += d }
                    }
                }
            }
        }
        if (matched == 0) return "AI 识别 ${segs.size} 段，但没匹配上歌词，保留原时间"
        // smooth: un-matched cues get median shift of neighbors (global median fallback)
        val median = shifts.sorted()[shifts.size / 2]
        cues.sortBy { it.t }; buildWords(cues, preserve = true)
        return "AI 对齐完成：匹配 $matched/${cues.size} 句，中位偏移 ${"%.2f".format(median)}s"
    }
}
