package com.hands.db

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.*
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.*

// Offline export: MediaCodec H.264 via input Surface + AAC from decoded PCM.
// Speed: render thread only draws frames; video drain and audio feed/encode
// run on parallel threads; encoder told to run faster than realtime
// (KEY_OPERATING_RATE) with High profile when the hardware supports it.
// Bitrate formula and AAC quality are unchanged-or-higher: video bitrate
// identical to before, audio keeps source sample rate/channels (no
// downsample) at 256-320 kbps AAC-LC (float PCM in when source was float).

/** Normalizes encoder timestamps to a 0-based, strictly increasing timeline.
 *  Surface-input video timestamps are monotonic-clock based (device uptime),
 *  which previously produced files whose duration read as e.g. 14:46:30 and
 *  whose audio (0-based) appeared missing. First sample becomes t=0. */
class PtsNormalizer(private val stepUs: Long) {
    private var base = -1L
    private var last = -1L
    fun normalize(ptsUs: Long): Long {
        if (base < 0) base = ptsUs
        var v = ptsUs - base
        if (v < 0) v = 0
        if (last >= 0 && v <= last) v = last + stepUs
        last = v
        return v
    }
}

/** Renders bitmap frames into the encoder input Surface via GLES with an
 *  explicit presentation time per frame. Surface.lockCanvas() is not a
 *  supported way to feed MediaCodec and yields black frames on some devices. */
private class GlFrameRenderer(surface: Surface, private val width: Int, private val height: Int) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texture = 0
    private var texReady = false
    private val posBuf = java.nio.ByteBuffer.allocateDirect(8 * 4)
        .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).apply { position(0) }
    private val texBuf = java.nio.ByteBuffer.allocateDirect(8 * 4)
        .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        .put(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)).apply { position(0) }

    init {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "no EGL display" }
        val ver = IntArray(2)
        check(EGL14.eglInitialize(display, ver, 0, ver, 1)) { "eglInitialize failed" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1); val num = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) {
            "no recordable EGL config" }
        val config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        eglSurface = EGL14.eglCreateWindowSurface(display, config, surface,
            intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
        makeCurrent()
        val vs = compile(GLES20.GL_VERTEX_SHADER,
            "attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex;" +
            "void main(){ gl_Position=aPos; vTex=aTex; }")
        val fs = compile(GLES20.GL_FRAGMENT_SHADER,
            "precision mediump float; varying vec2 vTex; uniform sampler2D uTex;" +
            "void main(){ gl_FragColor=texture2D(uTex,vTex); }")
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs); GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "GL program link failed" }
        val tex = IntArray(1); GLES20.glGenTextures(1, tex, 0); texture = tex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }
    private fun compile(type: Int, src: String): Int {
        val sh = GLES20.glCreateShader(type)
        GLES20.glShaderSource(sh, src); GLES20.glCompileShader(sh)
        val ok = IntArray(1); GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "GL shader compile failed: " + GLES20.glGetShaderInfoLog(sh) }
        return sh
    }
    private fun makeCurrent() {
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }
    }
    fun draw(bitmap: Bitmap, ptsNs: Long) {
        makeCurrent()
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        if (!texReady) { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0); texReady = true }
        else GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        val aPos = GLES20.glGetAttribLocation(program, "aPos")
        val aTex = GLES20.glGetAttribLocation(program, "aTex")
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aTex)
        EGLExt.eglPresentationTimeANDROID(display, eglSurface, ptsNs)
        check(EGL14.eglSwapBuffers(display, eglSurface)) { "eglSwapBuffers failed" }
    }
    fun release() {
        try {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
        } catch (_: Exception) { }
        display = EGL14.EGL_NO_DISPLAY; context = EGL14.EGL_NO_CONTEXT; eglSurface = EGL14.EGL_NO_SURFACE
    }
}

fun exportMp4(out: File, song: Song, st: Style, pcm: Pcm?, width: Int, height: Int, fps: Int,
              normalize: Boolean, videoBitrateTier: Int = 1, audioBitrateKbps: Int = 320,
              fadeIn: Double = 1.0, fadeOut: Double = 1.5,
              spectrumAt: (Double) -> FloatArray?, cancelled: () -> Boolean = { false }, progress: (Float) -> Unit): String {
    val duration = pcm?.duration ?: if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 60.0) + 4
    // Mainstream tier = platform-recommended ballpark (e.g. 2K60 ~26 Mbps,
    // 1080p60 ~15 Mbps); tiers scale it: 流畅 0.6 / 主流 1.0 / 高码率 1.6 / 极致 2.5.
    val mainstreamBitrate = (width * height * fps * 0.12).toInt().coerceIn(2_800_000, 60_000_000)
    val videoBitrate = (mainstreamBitrate * listOf(0.6, 1.0, 1.6, 2.5)[videoBitrateTier.coerceIn(0, 3)])
        .toInt().coerceIn(1_500_000, 100_000_000)

    fun videoFormat(fast: Boolean, bitrate: Int = videoBitrate) = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        if (fast) {
            // Offline: run encoder well above realtime; same bitrate/quality.
            setInteger(MediaFormat.KEY_OPERATING_RATE, fps * 8)
            setInteger(MediaFormat.KEY_PRIORITY, 1)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            setInteger(MediaFormat.KEY_LEVEL, when {
                width * height > 2560 * 1440 -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
                width * height > 1920 * 1080 -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
                else -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
            })
        }
    }
    val vCodec: MediaCodec = run {
        var lastErr: Exception? = null; var codec: MediaCodec? = null
        // If the chosen tier exceeds the hardware encoder, step down to
        // mainstream, then below, instead of failing the export.
        for (br in listOf(videoBitrate, mainstreamBitrate, (mainstreamBitrate * 0.6).toInt()).distinct()) {
            for (fast in listOf(true, false)) {
                try {
                    val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    try { c.configure(videoFormat(fast, br), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); codec = c; break }
                    catch (e: Exception) { try { c.release() } catch (_: Exception) { }; throw e }
                } catch (e: Exception) { lastErr = e }
            }
            if (codec != null) break
        }
        codec ?: throw lastErr ?: IllegalStateException("H.264 encoder unavailable")
    }
    val surface = vCodec.createInputSurface()
    vCodec.start()

    // AAC: keep source sample rate + channels, high bitrate, never downsample.
    // Only if the hardware encoder refuses the source rate do we step down.
    var aCodec: MediaCodec? = null
    if (pcm != null) {
        val selected = audioBitrateKbps.coerceIn(128, 320) * 1000
        val targetBitrate = when {
            // Default/mainstream 320k: never below source quality (cap 320k AAC-LC).
            selected >= 320_000 && pcm.sourceBitrate in 256_001..320_000 -> pcm.sourceBitrate
            selected >= 320_000 && pcm.channels < 2 -> 192_000
            else -> selected
        }
        fun audioFormat(sr: Int, bitrate: Int) =
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, pcm.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
                if (pcm.floatData != null)
                    setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_FLOAT)
            }
        val attempts = (listOf(targetBitrate, 256_000, 192_000, 128_000)
            .filter { it <= targetBitrate }.distinct()
            .flatMap { br -> listOf(pcm.sampleRate to br, min(pcm.sampleRate, 48000) to br) }).distinct()
        var lastErr: Exception? = null
        for ((sr, br) in attempts) {
            try {
                val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                c.configure(audioFormat(sr, br), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start(); aCodec = c; lastErr = null; break
            } catch (e: Exception) { lastErr = e }
        }
        if (aCodec == null) throw lastErr ?: IllegalStateException("AAC encoder unavailable")
    }

    val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val muxLock = Object()
    var vTrack = -1; var aTrack = -1; var muxStarted = false
    // Samples that arrive before both tracks are known are buffered, not dropped.
    val pendingV = ArrayDeque<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    val pendingA = ArrayDeque<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    val vPts = PtsNormalizer(1_000_000L / fps)
    val aPts = PtsNormalizer(if (pcm != null) 1024L * 1_000_000L / pcm.sampleRate else 20_000L)
    fun muxWrite(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val norm = MediaCodec.BufferInfo().apply {
            set(info.offset, info.size,
                (if (video) vPts else aPts).normalize(info.presentationTimeUs), info.flags)
        }
        muxer.writeSampleData(if (video) vTrack else aTrack, buf, norm)
    }
    fun flushPending() {
        while (pendingV.isNotEmpty()) { val (b, i) = pendingV.removeFirst(); muxWrite(true, b, i) }
        while (pendingA.isNotEmpty()) { val (b, i) = pendingA.removeFirst(); muxWrite(false, b, i) }
    }
    fun tryStartMuxer() {
        if (!muxStarted && vTrack >= 0 && (pcm == null || aTrack >= 0)) {
            muxer.start(); muxStarted = true; flushPending()
        }
    }
    fun writeSample(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0) return
        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return // csd lives in track format
        synchronized(muxLock) {
            if (muxStarted) muxWrite(video, buf, info)
            else {
                val copy = ByteBuffer.allocateDirect(info.size)
                val dup = buf.duplicate(); dup.position(info.offset); dup.limit(info.offset + info.size)
                copy.put(dup); copy.flip()
                val ci = MediaCodec.BufferInfo().apply {
                    set(0, info.size, info.presentationTimeUs, info.flags)
                }
                (if (video) pendingV else pendingA).addLast(copy to ci)
            }
        }
    }
    fun onFormat(video: Boolean, format: MediaFormat) {
        synchronized(muxLock) {
            if (video) vTrack = muxer.addTrack(format) else aTrack = muxer.addTrack(format)
            tryStartMuxer()
        }
    }

    val totalFrames = (duration * fps).toInt()
    val gain = if (pcm != null && normalize) 10.0.pow(pcm.loudnessGainDb() / 20.0) else 1.0
    val failed = AtomicBoolean(false)
    val failureRef = java.util.concurrent.atomic.AtomicReference<Exception?>(null)

    // Parallel prep: warm render caches while codecs spin up.
    val warm = thread(name = "handsdb-warm") { try { warmRenderCaches(width, height, song, st) } catch (_: Exception) { } }

    val vDone = AtomicBoolean(false)
    val drainThread = thread(name = "handsdb-vdrain") {
        val info = MediaCodec.BufferInfo()
        try {
            while (!vDone.get()) {
                if (cancelled()) break
                val idx = vCodec.dequeueOutputBuffer(info, 10000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(true, vCodec.outputFormat)
                    idx >= 0 -> {
                        val buf = vCodec.getOutputBuffer(idx)!!
                        writeSample(true, buf, info)
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        vCodec.releaseOutputBuffer(idx, false)
                        if (eos) vDone.set(true)
                    }
                }
            }
        } catch (e: Exception) {
            if (!cancelled()) { failureRef.set(e); failed.set(true) }
        }
    }

    val aDone = AtomicBoolean(pcm == null)
    val audioThread = if (pcm != null && aCodec != null) thread(name = "handsdb-audio") {
        val codec = aCodec!!
        val info = MediaCodec.BufferInfo()
        var audioPos = 0
        var inputEos = false
        val totalSamples = pcm.data.size
        val fadeInSamples = (fadeIn * pcm.sampleRate * pcm.channels).toLong()
        val fadeOutStart = totalSamples - (fadeOut * pcm.sampleRate * pcm.channels).toLong()
        fun gainAt(pos: Int): Double {
            var g = gain
            if (fadeIn > 0 && pos < fadeInSamples) g *= pos.toDouble() / max(1L, fadeInSamples)
            if (fadeOut > 0 && pos > fadeOutStart) g *= max(0.0, (totalSamples - pos).toDouble() / max(1L, totalSamples - fadeOutStart))
            return g
        }
        try {
            while (!aDone.get()) {
                if (cancelled()) break
                if (!inputEos) {
                    val idx = codec.dequeueInputBuffer(10000)
                    if (idx >= 0) {
                        val buf = codec.getInputBuffer(idx)!!
                        buf.clear()
                        if (audioPos >= totalSamples) {
                            codec.queueInputBuffer(idx, 0, 0, (duration * 1e6).toLong(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            val bytesPer = if (pcm.floatData != null) 4 else 2
                            val chunk = min(16384 * pcm.channels, buf.capacity() / bytesPer)
                            val n = min(chunk, totalSamples - audioPos)
                            val inFade = (fadeIn > 0 && audioPos < fadeInSamples) ||
                                (fadeOut > 0 && audioPos + n > fadeOutStart)
                            if (pcm.floatData != null) {
                                val fb = buf.asFloatBuffer()
                                if (!inFade && gain == 1.0) fb.put(pcm.floatData, audioPos, n)
                                else for (i in 0 until n)
                                    fb.put((pcm.floatData[audioPos + i] * gainAt(audioPos + i)).toFloat().coerceIn(-1f, 1f))
                            } else {
                                val sb = buf.asShortBuffer()
                                if (!inFade && gain == 1.0) sb.put(pcm.data, audioPos, n)
                                else if (!inFade) {
                                    val gFixed = (gain * 65536).toLong()
                                    for (i in 0 until n)
                                        sb.put(((pcm.data[audioPos + i] * gFixed) shr 16).toInt().coerceIn(-32768, 32767).toShort())
                                } else for (i in 0 until n)
                                    sb.put((pcm.data[audioPos + i] * gainAt(audioPos + i)).toInt().coerceIn(-32768, 32767).toShort())
                            }
                            val pts = (audioPos.toDouble() / pcm.channels / pcm.sampleRate * 1e6).toLong()
                            codec.queueInputBuffer(idx, 0, n * bytesPer, pts, 0)
                            audioPos += n
                        }
                    }
                }
                // drain whatever is ready without blocking the feed loop long
                while (true) {
                    val idx = codec.dequeueOutputBuffer(info, if (inputEos) 10000 else 0)
                    when {
                        idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(false, codec.outputFormat)
                        idx >= 0 -> {
                            val buf = codec.getOutputBuffer(idx)!!
                            writeSample(false, buf, info)
                            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(idx, false)
                            if (eos) { aDone.set(true); break }
                        }
                        else -> break
                    }
                }
            }
        } catch (e: Exception) {
            if (!cancelled()) { failureRef.set(e); failed.set(true) }
        }
    } else null

    var gl: GlFrameRenderer? = null
    try {
        warm.join(3000)
        gl = try { GlFrameRenderer(surface, width, height) } catch (e: Exception) { null }
        val frameBmp = if (gl != null) Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) else null
        val frameCanvas = frameBmp?.let { Canvas(it) }
        var frame = 0
        while (frame <= totalFrames) {
            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
            failureRef.get()?.let { throw it }
            val t = frame.toDouble() / fps
            val fade = when {
                fadeIn > 0 && t < fadeIn -> (t / fadeIn).toFloat()
                fadeOut > 0 && t > duration - fadeOut -> max(0.0, (duration - t) / fadeOut).toFloat()
                else -> 1f
            }
            if (gl != null && frameBmp != null && frameCanvas != null) {
                drawFrame(frameCanvas, width, height, song, t, st, spectrumAt(t), fade)
                gl.draw(frameBmp, frame * 1_000_000_000L / fps)
            } else {
                val canvas: Canvas = surface.lockCanvas(null)
                try { drawFrame(canvas, width, height, song, t, st, spectrumAt(t), fade) }
                finally { surface.unlockCanvasAndPost(canvas) }
            }
            frame++
            if (frame % fps == 0) progress(frame.toFloat() / totalFrames)
        }
        vCodec.signalEndOfInputStream()
        drainThread.join(60000)
        audioThread?.join(60000)
        if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
        failureRef.get()?.let { throw it }
        progress(1f)
    } finally {
        try { gl?.release() } catch (_: Exception) { }
        try { vCodec.stop() } catch (_: Exception) { }
        try { vCodec.release() } catch (_: Exception) { }
        try { surface.release() } catch (_: Exception) { }
        try { aCodec?.stop() } catch (_: Exception) { }
        try { aCodec?.release() } catch (_: Exception) { }
        drainThread.join(2000); audioThread?.join(2000)
        try { synchronized(muxLock) { if (muxStarted) muxer.stop() } } catch (_: Exception) { }
        try { muxer.release() } catch (_: Exception) { }
    }
    return out.absolutePath
}
