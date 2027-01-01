package com.hands.db

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import kotlin.math.*

class Pcm(val sampleRate: Int, val channels: Int, val data: ShortArray,
          val sourceBitrate: Int = 0, val floatData: FloatArray? = null) {
    // Source sample rate / channels are kept as-is (never downsampled);
    // floatData preserves float/hi-res decoder output for export encoding.
    val duration get() = data.size.toDouble() / channels / sampleRate

    // Precompute caches (批次A): feature table / LUFS / envelope are
    // computed once per decoded (or trimmed) PCM and then only read by
    // preview + export, so both see identical values. A trimmed copy is
    // a new Pcm, so its caches start empty and measure the kept range.
    @Volatile internal var featuresCache: AudioFeatures? = null
    @Volatile private var lufsCache: Double = Double.NaN
    @Volatile private var peakDbCache: Double = Double.NaN
    @Volatile private var envelopeCache: FloatArray? = null

    // mono envelope, 100 bins/sec, RMS (cached; callers must not mutate)
    fun envelope(): FloatArray {
        envelopeCache?.let { return it }
        val bin = sampleRate / 100
        val n = (data.size / channels + bin - 1) / bin
        val out = FloatArray(n)
        for (i in 0 until n) {
            var sum = 0.0; var cnt = 0
            val start = i * bin * channels
            var j = start
            while (j < min(data.size, start + bin * channels)) { val v = data[j] / 32768.0; sum += v * v; cnt++; j += channels }
            out[i] = if (cnt > 0) sqrt(sum / cnt).toFloat() else 0f
        }
        envelopeCache = out
        return out
    }

    /** Integrated loudness (BS.1770 gated LUFS), cached. NEGATIVE_INFINITY
     *  for silence. O(n) K-weighting pass: call off the UI thread. */
    fun integratedLufs(): Double {
        val cached = lufsCache
        if (!cached.isNaN()) return cached
        val v = measureIntegratedLufs(this)
        lufsCache = v
        return v
    }

    /** Sample peak in dBFS (float source measured before 16-bit clamp).
     *  Used as the true-peak guard with a -1 dB ceiling in gain calc. */
    fun peakDb(): Double {
        val cached = peakDbCache
        if (!cached.isNaN()) return cached
        var peak = 0.0
        val fd = floatData
        if (fd != null) { for (v in fd) peak = max(peak, abs(v.toDouble())) }
        else { for (s in data) peak = max(peak, abs(s / 32768.0)) }
        val v = if (peak <= 0.0) Double.NEGATIVE_INFINITY else 20 * log10(peak)
        peakDbCache = v
        return v
    }

    /** Gain (dB) to reach [targetLufs], capped so the sample peak stays
     *  at or below -1 dBFS. Boost is clamped to +12 dB (a very quiet
     *  source is not lifted further into its noise floor); cut may go
     *  to -24 dB so a loud source can still reach the -23 LUFS tier.
     *  Silence / already-on-target returns ~0. */
    fun loudnessGainDb(targetLufs: Double = -14.0): Double {
        if (data.isEmpty()) return 0.0
        val lufs = integratedLufs()
        if (!lufs.isFinite()) return 0.0
        var gain = targetLufs - lufs
        val peak = peakDb()
        if (peak.isFinite() && peak + gain > -1.0) gain = -1.0 - peak
        return gain.coerceIn(-24.0, 12.0)
    }

    /** Gain (dB) for a selectable mastering tier; OFF keeps original. */
    fun loudnessGainDb(tier: LoudnessTier): Double =
        tier.targetLufs?.let { loudnessGainDb(it) } ?: 0.0
}

fun decodePcm(ctx: Context, uri: Uri): Pcm? = decodePcmFrom { ex -> ex.setDataSource(ctx, uri, null) }

/** 下载目录里的本地文件（.mp3/.flac/.m4a）按路径解码：不经过 ContentResolver，少一层。 */
fun decodePcmFile(path: String): Pcm? = decodePcmFrom { ex -> ex.setDataSource(path) }

private fun decodePcmFrom(setup: (MediaExtractor) -> Unit): Pcm? {
    val ex = MediaExtractor()
    setup(ex)
    var track = -1; var fmt: MediaFormat? = null
    for (i in 0 until ex.trackCount) {
        val f = ex.getTrackFormat(i)
        if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; fmt = f; break }
    }
    if (track < 0 || fmt == null) return null
    ex.selectTrack(track)
    val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
    codec.configure(fmt, null, null, 0); codec.start()
    var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    val srcBitrate = try { fmt.getInteger(MediaFormat.KEY_BIT_RATE) } catch (e: Exception) { 0 }
    var pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT
    val chunks = mutableListOf<ShortArray>(); var total = 0
    val floatChunks = mutableListOf<FloatArray>()
    val info = MediaCodec.BufferInfo(); var done = false; var inputDone = false
    while (!done) {
        if (!inputDone) {
            val idx = codec.dequeueInputBuffer(10000)
            if (idx >= 0) {
                val buf = codec.getInputBuffer(idx)!!
                val size = ex.readSampleData(buf, 0)
                if (size < 0) { codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                else { codec.queueInputBuffer(idx, 0, size, ex.sampleTime, 0); ex.advance() }
            }
        }
        val outIdx = codec.dequeueOutputBuffer(info, 10000)
        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            val of = codec.outputFormat
            try { sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE) } catch (e: Exception) { }
            try { ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } catch (e: Exception) { }
            try { pcmEncoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING) } catch (e: Exception) { }
        } else if (outIdx >= 0) {
            val buf = codec.getOutputBuffer(outIdx)!!
            buf.position(info.offset); buf.limit(info.offset + info.size)
            val shorts: ShortArray
            if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                val floats = FloatArray(info.size / 4); buf.asFloatBuffer().get(floats)
                floatChunks.add(floats)
                shorts = ShortArray(floats.size) { (floats[it] * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
            } else if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_8BIT) {
                val bytes = ByteArray(info.size); buf.get(bytes)
                shorts = ShortArray(bytes.size) { ((bytes[it].toInt() and 0xFF) - 128 shl 8).toShort() }
            } else {
                shorts = ShortArray(info.size / 2); buf.asShortBuffer().get(shorts)
            }
            chunks.add(shorts); total += shorts.size
            codec.releaseOutputBuffer(outIdx, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
        }
    }
    codec.stop(); codec.release(); ex.release()
    val data = ShortArray(total); var pos = 0
    for (c in chunks) { c.copyInto(data, pos); pos += c.size }
    val floatData = if (floatChunks.isNotEmpty()) {
        val fd = FloatArray(total); var fp = 0
        for (c in floatChunks) { c.copyInto(fd, fp); fp += c.size }
        fd
    } else null
    return Pcm(sr, ch, data, srcBitrate, floatData)
}

// Alignment pipeline (ideas from MiliKara/Versecraft: vocal-onset anchoring):
// 1) duration ratio scale/shift, 2) onset snapping per cue using envelope rising edges.
fun alignCues(cues: MutableList<Cue>, pcm: Pcm): String {
    if (cues.isEmpty()) return "没有歌词"
    val env = pcm.envelope() // 100/sec
    val audioDur = pcm.duration
    val lastCue = cues.last().t + 4
    var msg = ""
    if (lastCue > 10) {
        val ratio = audioDur / lastCue
        when {
            ratio in 0.97..1.03 -> { /* close enough */ }
            ratio in 0.6..1.6 && abs(audioDur - lastCue) > 25 -> {
                cues.forEach { it.t *= ratio }; msg = "按时长比例缩放"
            }
            abs(audioDur - lastCue) in 1.0..25.0 -> {
                val shift = (audioDur - lastCue).coerceIn(-12.0, 12.0)
                if (cues.first().t + shift >= 0) { cues.forEach { it.t += shift }; msg = "整体平移 ${"%.1f".format(shift)}s" }
            }
        }
    }
    // onset snap: search ±1.2s for strongest rising edge, move cue toward it (damped)
    // Intro guard: a known first-cue time (LRC intro) is never pulled far
    // earlier onto an intro instrument onset.
    val origFirst = cues.first().t
    var snapped = 0
    for ((ci, c) in cues.withIndex()) {
        val center = (c.t * 100).toInt()
        var best = -1; var bestScore = 0f
        for (i in max(2, center - 120)..min(env.size - 3, center + 120)) {
            val score = (env[i] + env[i + 1]) - (env[i - 1] + env[i - 2])
            if (score > bestScore) { bestScore = score; best = i }
        }
        if (best >= 0 && bestScore > 0.02f) {
            val target = best / 100.0
            val delta = (target - c.t).coerceIn(if (ci == 0 && origFirst > 1.0) -0.3 else -0.8, 0.8)
            if (abs(delta) > 0.03) { c.t += delta * 0.7; snapped++ }
        }
    }
    cues.sortBy { it.t }; buildWords(cues)
    return (if (msg.isEmpty()) "波形对齐" else msg) + "，贴起音 $snapped 句"
}
