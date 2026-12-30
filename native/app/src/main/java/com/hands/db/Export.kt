package com.hands.db

import android.graphics.Canvas
import android.media.*
import java.io.File
import kotlin.math.*

// Offline export: MediaCodec H.264 via input Surface (fast, idea from Kirakara/L1MV
// WebCodecs pipelines) + AAC from decoded PCM with loudness gain and fades.
fun exportMp4(out: File, song: Song, st: Style, pcm: Pcm?, width: Int, height: Int, fps: Int,
              normalize: Boolean, fadeIn: Double = 1.0, fadeOut: Double = 1.5,
              spectrumAt: (Double) -> FloatArray?, cancelled: () -> Boolean = { false }, progress: (Float) -> Unit): String {
    val duration = pcm?.duration ?: if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 60.0) + 4
    val vFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, (width * height * fps * 0.12).toInt().coerceIn(2_800_000, 60_000_000))
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
    }
    val vCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    vCodec.configure(vFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    val surface = vCodec.createInputSurface()
    vCodec.start()

    var aCodec: MediaCodec? = null
    if (pcm != null) {
        val aFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.sampleRate, pcm.channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        aCodec.configure(aFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); aCodec.start()
    }

    val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var vTrack = -1; var aTrack = -1; var muxStarted = false
    val vInfo = MediaCodec.BufferInfo(); val aInfo = MediaCodec.BufferInfo()
    val totalFrames = (duration * fps).toInt()
    var frame = 0; var audioPos = 0; var vDone = false; var aDone = pcm == null
    val gain = if (pcm != null && normalize) 10.0.pow(pcm.loudnessGainDb() / 20.0) else 1.0

    fun tryStartMuxer() {
        if (!muxStarted && vTrack >= 0 && (pcm == null || aTrack >= 0)) { muxer.start(); muxStarted = true }
    }
    fun drainVideo(end: Boolean) {
        while (true) {
            val idx = vCodec.dequeueOutputBuffer(vInfo, if (end) 10000 else 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { vTrack = muxer.addTrack(vCodec.outputFormat); tryStartMuxer() }
                idx >= 0 -> {
                    val buf = vCodec.getOutputBuffer(idx)!!
                    if (vInfo.size > 0 && muxStarted) muxer.writeSampleData(vTrack, buf, vInfo)
                    val eos = vInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    vCodec.releaseOutputBuffer(idx, false)
                    if (eos) { vDone = true; return }
                }
                else -> return
            }
        }
    }
    fun drainAudio(end: Boolean) {
        val codec = aCodec ?: return
        while (true) {
            val idx = codec.dequeueOutputBuffer(aInfo, if (end) 10000 else 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { aTrack = muxer.addTrack(codec.outputFormat); tryStartMuxer() }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)!!
                    if (aInfo.size > 0 && muxStarted) muxer.writeSampleData(aTrack, buf, aInfo)
                    val eos = aInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(idx, false)
                    if (eos) { aDone = true; return }
                }
                else -> return
            }
        }
    }

    try {
    while (!vDone || !aDone) {
        if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
        // feed audio ahead
        if (pcm != null && aCodec != null && !aDone) {
            val idx = aCodec.dequeueInputBuffer(0)
            if (idx >= 0) {
                val buf = aCodec.getInputBuffer(idx)!!
                buf.clear()
                val chunk = 4096 * pcm.channels
                if (audioPos >= pcm.data.size) {
                    aCodec.queueInputBuffer(idx, 0, 0, (duration * 1e6).toLong(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                } else {
                    val n = min(chunk, pcm.data.size - audioPos)
                    val sb = buf.asShortBuffer()
                    for (i in 0 until n) {
                        val t = (audioPos + i).toDouble() / pcm.channels / pcm.sampleRate
                        var g = gain
                        if (t < fadeIn) g *= t / fadeIn
                        if (t > duration - fadeOut) g *= max(0.0, (duration - t) / fadeOut)
                        sb.put((pcm.data[audioPos + i] * g).toInt().coerceIn(-32768, 32767).toShort())
                    }
                    val pts = (audioPos.toDouble() / pcm.channels / pcm.sampleRate * 1e6).toLong()
                    aCodec.queueInputBuffer(idx, 0, n * 2, pts, 0)
                    audioPos += n
                }
            }
            drainAudio(false)
        }
        if (frame <= totalFrames) {
            val t = frame.toDouble() / fps
            val canvas: Canvas = surface.lockCanvas(null)
            try {
                val fade = when {
                    t < fadeIn -> (t / fadeIn).toFloat()
                    t > duration - fadeOut -> max(0.0, (duration - t) / fadeOut).toFloat()
                    else -> 1f
                }
                drawFrame(canvas, width, height, song, t, st, spectrumAt(t), fade)
            } finally { surface.unlockCanvasAndPost(canvas) }
            frame++
            if (frame % fps == 0) progress(frame.toFloat() / totalFrames)
            drainVideo(false)
        } else if (!vDone) {
            vCodec.signalEndOfInputStream()
            drainVideo(true)
        }
        if (frame > totalFrames && pcm != null) drainAudio(true)
    }
    progress(1f)
    } finally {
        try { vCodec.stop() } catch (e: Exception) { }
        try { vCodec.release() } catch (e: Exception) { }
        try { surface.release() } catch (e: Exception) { }
        try { aCodec?.stop() } catch (e: Exception) { }
        try { aCodec?.release() } catch (e: Exception) { }
        try { if (muxStarted) muxer.stop() } catch (e: Exception) { }
        try { muxer.release() } catch (e: Exception) { }
    }
    return out.absolutePath
}
