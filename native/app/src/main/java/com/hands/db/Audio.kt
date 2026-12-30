package com.hands.db

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import kotlin.math.*

class Pcm(val sampleRate: Int, val channels: Int, val data: ShortArray) {
    val duration get() = data.size.toDouble() / channels / sampleRate
    // mono envelope, 100 bins/sec, RMS
    fun envelope(): FloatArray {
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
        return out
    }
    fun loudnessGainDb(targetDb: Double = -14.0): Double {
        var sum = 0.0; var peak = 0.0
        for (s in data) { val v = s / 32768.0; sum += v * v; peak = max(peak, abs(v)) }
        if (data.isEmpty()) return 0.0
        val rmsDb = 10 * log10(sum / data.size + 1e-12)
        var gain = targetDb - rmsDb
        val peakDb = 20 * log10(peak + 1e-9)
        if (peakDb + gain > -1.0) gain = -1.0 - peakDb
        return gain.coerceIn(-12.0, 12.0)
    }
}

fun decodePcm(ctx: Context, uri: Uri): Pcm? {
    val ex = MediaExtractor()
    ex.setDataSource(ctx, uri, null)
    var track = -1; var fmt: MediaFormat? = null
    for (i in 0 until ex.trackCount) {
        val f = ex.getTrackFormat(i)
        if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; fmt = f; break }
    }
    if (track < 0 || fmt == null) return null
    ex.selectTrack(track)
    val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
    codec.configure(fmt, null, null, 0); codec.start()
    val sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    val chunks = mutableListOf<ShortArray>(); var total = 0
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
        if (outIdx >= 0) {
            val buf = codec.getOutputBuffer(outIdx)!!
            buf.position(info.offset); buf.limit(info.offset + info.size)
            val shorts = ShortArray(info.size / 2); buf.asShortBuffer().get(shorts)
            chunks.add(shorts); total += shorts.size
            codec.releaseOutputBuffer(outIdx, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
        }
    }
    codec.stop(); codec.release(); ex.release()
    val data = ShortArray(total); var pos = 0
    for (c in chunks) { c.copyInto(data, pos); pos += c.size }
    return Pcm(sr, ch, data)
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
    var snapped = 0
    for (c in cues) {
        val center = (c.t * 100).toInt()
        var best = -1; var bestScore = 0f
        for (i in max(2, center - 120)..min(env.size - 3, center + 120)) {
            val score = (env[i] + env[i + 1]) - (env[i - 1] + env[i - 2])
            if (score > bestScore) { bestScore = score; best = i }
        }
        if (best >= 0 && bestScore > 0.02f) {
            val target = best / 100.0
            val delta = (target - c.t).coerceIn(-0.8, 0.8)
            if (abs(delta) > 0.03) { c.t += delta * 0.7; snapped++ }
        }
    }
    cues.sortBy { it.t }; buildWords(cues)
    return (if (msg.isEmpty()) "波形对齐" else msg) + "，贴起音 $snapped 句"
}
