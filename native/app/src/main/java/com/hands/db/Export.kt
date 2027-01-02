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
// downsample) at 320 kbps AAC-LC minimum on the max tier, following
// higher-bitrate sources up to 512 kbps (float PCM in when source was float).
// 批次A: rendering reads the precomputed AudioFeatures table (real bands,
// same table as preview) and audio gain follows the selected LUFS
// mastering tier (LoudnessTier); see exportMp4 params.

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
    private var aPosLoc = 0; private var aTexLoc = 0; private var uTexLoc = 0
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
        aPosLoc = GLES20.glGetAttribLocation(program, "aPos")
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex")
        uTexLoc = GLES20.glGetUniformLocation(program, "uTex")
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(aTexLoc)
        GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glUniform1i(uTexLoc, 0)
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
        // EGL context owned by single upload thread, made current once
        // in init with viewport/program/attribs. Per frame: upload+quad+PTS+swap.
        if (!texReady) { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0); texReady = true }
        else GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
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

/** Render the intro hold frame (每日推歌 + 封面 + 歌名/歌手/专辑/曲风,
 *  fully entered, before exit) as JPEG for the MP4 embedded cover.
 *  Intro style is forced on for the cover even if the intro segment is
 *  off in the video itself — the cover is the 片头图 either way.
 *  Capped at 1280px long edge; null on any failure (export proceeds). */
private fun renderIntroCoverJpeg(song: Song, st: Style, width: Int, height: Int): ByteArray? {
    return try {
        val coverStyle = st.copy(showIntroCard = true)
        val introDur = introDurationSec(song, coverStyle)
        val holdT = when {
            introDur > 1.7 -> (0.65 + (introDur - 1.05)) / 2.0
            introDur > 0 -> introDur * 0.55
            else -> 0.8
        }
        val scale = min(1.0, 1280.0 / max(width, height))
        val cw = max(2, (width * scale).toInt() / 2 * 2)
        val ch = max(2, (height * scale).toInt() / 2 * 2)
        val bmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        try {
            drawFrame(Canvas(bmp), cw, ch, song, holdT, coverStyle, null, 1f)
            val bos = java.io.ByteArrayOutputStream()
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, 88, bos)) null
            else bos.toByteArray().takeIf { it.isNotEmpty() }
        } finally { bmp.recycle() }
    } catch (_: Exception) { null }
}

/** Source audio for passthrough: local path or an open fd (uploaded Uri).
 *  startSec/endSec are the trim range inside the source file. */
/** Last export wall-clock breakdown, for logcat + in-app display. */
object ExportTiming {
    @Volatile var lastReport: String = ""
    fun record(path: String, frames: Int, segments: Int, startNs: Long, drawNsTotal: Long) {
        val sec = (System.nanoTime() - startNs) / 1e9
        val drawMs = if (frames > 0) drawNsTotal / 1e6 / frames else 0.0
        lastReport = "%s %d帧 %.1fs %.1ffps 绘制%.1fms/帧 分段%d".format(
            path, frames, sec, if (sec > 0) frames / sec else 0.0, drawMs, segments)
        try { android.util.Log.i("hANDs#dB-export", lastReport) } catch (_: Exception) { }
    }
}

class AudioSource(val path: String?, val fd: android.os.ParcelFileDescriptor?,
                  val startSec: Double, val endSec: Double)

private fun exportMp4Legacy(out: File, song: Song, st: Style, pcm: Pcm?, width: Int, height: Int, fps: Int,
              loudnessGainDb: Double, videoBitrateTier: Int = 1, audioBitrateKbps: Int = 320,
              fadeIn: Double = 1.0, fadeOut: Double = 1.5,
              spectrumAt: (Double) -> FloatArray?, cancelled: () -> Boolean = { false },
              stageProgress: (ExportStage) -> Unit = {}, progress: (Float) -> Unit): String {
    val songDuration = pcm?.duration ?: if (song.duration > 0) song.duration else (song.cues.lastOrNull()?.t ?: 60.0) + 4
    // Intro is prepended as its own segment: silent, song clock frozen;
    // audio starts only after introDur (same offset drawFrame applies).
    val introDur = introPrependSec(song, st) // 0 when 片头带音频
    val duration = songDuration + introDur
    // Embedded cover = intro hold frame, rendered on this thread before
    // any render/codec threads start (drawFrame state is single-threaded).
    val coverJpeg = renderIntroCoverJpeg(song, st, width, height)
    // Mainstream tier = platform-recommended ballpark (e.g. 2K60 ~26 Mbps,
    // 1080p60 ~15 Mbps); tiers scale it: 流畅 0.6 / 主流 1.0 / 高码率 1.6 / 极致 2.5.
    val mainstreamBitrate = (width * height * fps * 0.12).toInt().coerceIn(2_800_000, 60_000_000)
    val videoBitrate = (mainstreamBitrate * listOf(0.6, 1.0, 1.6, 2.5)[videoBitrateTier.coerceIn(0, 3)])
        .toInt().coerceIn(1_500_000, 100_000_000)

    // 方案3 硬件编码加速: enumerate AVC encoders, hardware/vendor first
    // (software OMX.google/c2.android last), check size+rate support so
    // 高帧率 120fps negotiates down to 60/30 instead of failing export.
    val avcEncoders: List<MediaCodecInfo> = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            info.isEncoder && info.supportedTypes.any {
                it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
        }.sortedByDescending { info ->
            val n = info.name.lowercase()
            var score = 0
            if (android.os.Build.VERSION.SDK_INT >= 29 && info.isHardwareAccelerated) score += 100
            if (n.startsWith("omx.qcom") || n.startsWith("c2.qti") || n.startsWith("omx.mtk") ||
                n.startsWith("c2.mtk") || n.startsWith("omx.exynos") || n.startsWith("c2.exynos") ||
                n.startsWith("omx.hisi") || n.startsWith("c2.hisi")) score += 50
            if (n.contains("google") || n.startsWith("c2.android") || n.contains("sw")) score -= 100
            score
        }
    } catch (_: Exception) { emptyList() }
    fun rateSupported(info: MediaCodecInfo?, rate: Int): Boolean {
        if (info == null) return true
        return try {
            val vc = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
            vc == null || vc.areSizeAndRateSupported(width, height, rate.toDouble())
        } catch (_: Exception) { true }
    }
    val fpsCandidates = listOf(fps, 60, 30).filter { it in 1..fps }.distinct()
    var effFps = fps
    fun videoFormat(rate: Int, opMul: Int, bitrate: Int = videoBitrate) =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, rate)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        if (opMul > 0) {
            // Offline hardware encode: operating rate far above realtime,
            // realtime priority, zero-latency where supported. Same
            // bitrate/profile, so quality is unchanged.
            setInteger(MediaFormat.KEY_OPERATING_RATE, rate * opMul)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            // No KEY_LATENCY=0: zero-latency encoding lowers quality
            // (user-reported); offline export keeps full quality spec.
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            setInteger(MediaFormat.KEY_LEVEL, when {
                width * height > 2560 * 1440 || rate > 60 -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
                width * height > 1920 * 1080 -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
                else -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
            })
        }
    }
    val vCodec: MediaCodec = run {
        var lastErr: Exception? = null; var codec: MediaCodec? = null
        // Ladder: highest fps -> hardware encoder -> highest operating
        // rate -> bitrate tier; step down only on configure rejection.
        outer@ for (rate in fpsCandidates) {
            for (br in listOf(videoBitrate, mainstreamBitrate, (mainstreamBitrate * 0.6).toInt()).distinct()) {
                val infos: List<MediaCodecInfo?> =
                    avcEncoders.filter { rateSupported(it, rate) }.ifEmpty { listOf(null) }
                for (info in infos) {
                    for (opMul in listOf(16, 8, 0)) {
                        try {
                            val c = if (info != null) MediaCodec.createByCodecName(info.name)
                                else MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                            try {
                                c.configure(videoFormat(rate, opMul, br), null, null,
                                    MediaCodec.CONFIGURE_FLAG_ENCODE)
                                codec = c; effFps = rate; break@outer
                            } catch (e: Exception) {
                                try { c.release() } catch (_: Exception) { }; throw e
                            }
                        } catch (e: Exception) { lastErr = e }
                    }
                }
            }
        }
        codec ?: throw lastErr ?: IllegalStateException("H.264 encoder unavailable")
    }
    val surface = vCodec.createInputSurface()
    vCodec.start()

    // AAC: keep source sample rate + channels, high bitrate, never downsample.
    // Only if the hardware encoder refuses the source rate do we step down.
    var aCodec: MediaCodec? = null
    if (pcm != null) {
        // 320k tier (default) is maxed out: always at least 320 kbps AAC-LC,
        // and when the source itself is higher (e.g. FLAC/lossless) follow it
        // up to 512 kbps stereo / 320 kbps mono instead of degrading.
        // audioBitrateKbps <= 0 means "源音质" (same maxed behaviour).
        val selected = if (audioBitrateKbps <= 0) 320_000
            else audioBitrateKbps.coerceIn(128, 512) * 1000
        val cap = if (pcm.channels < 2) 320_000 else 512_000
        val targetBitrate = if (selected >= 320_000)
            maxOf(320_000, minOf(pcm.sourceBitrate, cap)).coerceAtMost(cap)
        else selected
        fun audioFormat(sr: Int, bitrate: Int) =
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, pcm.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
                if (pcm.floatData != null)
                    setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_FLOAT)
            }
        val attempts = (listOf(targetBitrate, 448_000, 384_000, 320_000, 256_000, 192_000, 128_000)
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
    val vPts = PtsNormalizer(1_000_000L / effFps)
    val aPts = PtsNormalizer(if (pcm != null) 1024L * 1_000_000L / pcm.sampleRate else 20_000L)
    var vSampleIdx = 0L
    fun muxWrite(video: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        // Video is CFR: index-based PTS. Surface timestamps (hardware
        // canvas path has no explicit presentation time) are wall-clock
        // and would stretch duration when drawing slower than realtime.
        val pts = if (video) (vSampleIdx++ * 1_000_000L / effFps)
            else aPts.normalize(info.presentationTimeUs)
        val norm = MediaCodec.BufferInfo().apply {
            set(info.offset, info.size, pts, info.flags)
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

    val totalFrames = (duration * effFps).toInt()
    val gain = if (pcm != null && loudnessGainDb != 0.0) 10.0.pow(loudnessGainDb / 20.0) else 1.0
    val failed = AtomicBoolean(false)
    val failureRef = java.util.concurrent.atomic.AtomicReference<Exception?>(null)

    val exportStartNs = System.nanoTime()
    var drawNsTotal = 0L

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
        var audioPos = 0 // virtual: intro silence first, then song samples
        var inputEos = false
        val totalSamples = pcm.data.size
        val introSamples = (introDur * pcm.sampleRate).toInt() * pcm.channels
        val virtualTotal = introSamples + totalSamples
        val zeroShorts = ShortArray(16384 * pcm.channels)
        val zeroFloats = FloatArray(16384 * pcm.channels)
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
                        if (audioPos >= virtualTotal) {
                            codec.queueInputBuffer(idx, 0, 0, (duration * 1e6).toLong(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            val bytesPer = if (pcm.floatData != null) 4 else 2
                            val chunk = min(16384 * pcm.channels, buf.capacity() / bytesPer)
                            val pts = (audioPos.toDouble() / pcm.channels / pcm.sampleRate * 1e6).toLong()
                            if (audioPos < introSamples) {
                                // intro segment: silence, song does not start yet
                                val n = min(chunk, introSamples - audioPos)
                                if (pcm.floatData != null) buf.asFloatBuffer().put(zeroFloats, 0, n)
                                else buf.asShortBuffer().put(zeroShorts, 0, n)
                                codec.queueInputBuffer(idx, 0, n * bytesPer, pts, 0)
                                audioPos += n
                            } else {
                                val songPos = audioPos - introSamples
                                val n = min(chunk, totalSamples - songPos)
                                val inFade = (fadeIn > 0 && songPos < fadeInSamples) ||
                                    (fadeOut > 0 && songPos + n > fadeOutStart)
                                if (pcm.floatData != null) {
                                    val fb = buf.asFloatBuffer()
                                    if (!inFade && gain == 1.0) fb.put(pcm.floatData, songPos, n)
                                    else for (i in 0 until n)
                                        fb.put((pcm.floatData[songPos + i] * gainAt(songPos + i)).toFloat().coerceIn(-1f, 1f))
                                } else {
                                    val sb = buf.asShortBuffer()
                                    if (!inFade && gain == 1.0) sb.put(pcm.data, songPos, n)
                                    else if (!inFade) {
                                        val gFixed = (gain * 65536).toLong()
                                        for (i in 0 until n)
                                            sb.put(((pcm.data[songPos + i] * gFixed) shr 16).toInt().coerceIn(-32768, 32767).toShort())
                                    } else for (i in 0 until n)
                                        sb.put((pcm.data[songPos + i] * gainAt(songPos + i)).toInt().coerceIn(-32768, 32767).toShort())
                                }
                                codec.queueInputBuffer(idx, 0, n * bytesPer, pts, 0)
                                audioPos += n
                            }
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

    // Parallel pipeline: this thread only draws (drawFrame state is
    // single-threaded); a GL upload thread owns the EGL context and does
    // texSubImage2D + eglSwapBuffers, which blocks on encoder
    // backpressure. Triple-buffered bitmaps overlap CPU draw with GPU
    // upload/encode wait instead of serializing them per frame.
    var glReady = false
    val uploadQueue = java.util.concurrent.ArrayBlockingQueue<Pair<Bitmap, Long>>(3)
    val freeBitmaps = java.util.concurrent.ArrayBlockingQueue<Bitmap>(3)
    val uploadDone = AtomicBoolean(false)
    val glLatch = java.util.concurrent.CountDownLatch(1)
    // Lazy: hardware-canvas direct draw is tried first (API 29+); the GL
    // upload thread (a second producer on the same Surface) only starts
    // if hardware canvas fails or is unavailable.
    var uploadThread: Thread? = null
    fun startUploadThread() {
      if (uploadThread != null) return
      uploadThread = thread(name = "handsdb-glupload") {
        var gl: GlFrameRenderer? = null
        try {
            gl = GlFrameRenderer(surface, width, height); glReady = true
        } catch (_: Exception) { glReady = false }
        glLatch.countDown()
        if (gl != null) {
            try {
                while (!uploadDone.get()) {
                    val item = uploadQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                        ?: continue
                    if (item.second < 0) break // poison pill
                    gl.draw(item.first, item.second)
                    freeBitmaps.offer(item.first)
                }
            } catch (e: Exception) {
                if (!cancelled()) { failureRef.set(e); failed.set(true) }
            } finally { try { gl.release() } catch (_: Exception) { } }
        }
      }
    }
    try {
        // Warm this thread's render caches (thread-local state now).
        try { warmRenderCaches(width, height, song, st) } catch (_: Exception) { }
        // DISABLED hardware-canvas direct draw: Surface.lockHardwareCanvas
        // has no per-frame presentation-time API, so buffers reach the
        // encoder with wall-clock timestamps a few ms apart and the
        // encoder drops/coalesces them -> exported video is a still
        // picture (user-reported 2027-01-02). GL upload path sets
        // eglPresentationTimeANDROID per frame and is the proven path.
        var hwCanvasOk = false
        val frameCanvases = HashMap<Bitmap, Canvas>()
        fun ensureGl() {
            if (uploadThread == null) {
                startUploadThread()
                glLatch.await(5000, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (glReady) repeat(3) {
                    val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    frameCanvases[b] = Canvas(b); freeBitmaps.offer(b)
                }
            }
        }
        if (!hwCanvasOk) ensureGl()
        stageProgress(ExportStage.RENDER)
        var frame = 0
        while (frame <= totalFrames) {
            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
            failureRef.get()?.let { throw it }
            val t = frame.toDouble() / effFps
            val fade = when {
                fadeIn > 0 && t < fadeIn -> (t / fadeIn).toFloat()
                fadeOut > 0 && t > duration - fadeOut -> max(0.0, (duration - t) / fadeOut).toFloat()
                else -> 1f
            }
            val spec = if (t < introDur) null else spectrumAt(t - introDur)
            // 方案1 GPU直绘: hardware canvas draws (GPU raster, AGSL
            // shaders included) straight into the encoder surface buffer
            // — no CPU bitmap, no texSubImage upload. Any failure drops
            // to the GL bitmap-upload path below for the rest of export.
            var drewHw = false
            if (hwCanvasOk) {
                try {
                    val canvas = surface.lockHardwareCanvas()
                    try { drawFrame(canvas, width, height, song, t, st, spec, fade) }
                    finally { surface.unlockCanvasAndPost(canvas) }
                    drewHw = true
                } catch (_: Exception) { hwCanvasOk = false; ensureGl() }
            }
            if (drewHw) {
                // posted directly to encoder
            } else if (glReady) {
                var bmp = freeBitmaps.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                while (bmp == null) {
                    if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
                    failureRef.get()?.let { throw it }
                    bmp = freeBitmaps.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
                val d0 = System.nanoTime()
                drawFrame(frameCanvases[bmp]!!, width, height, song, t, st, spec, fade)
                drawNsTotal += System.nanoTime() - d0
                uploadQueue.put(bmp to frame * 1_000_000_000L / effFps)
            } else {
                // Last resort only (GL unavailable): lockCanvas also has
                // no presentation time, so pace posts to realtime frame
                // spacing or the encoder drops frames into a still video.
                val canvas: Canvas = surface.lockCanvas(null)
                try { drawFrame(canvas, width, height, song, t, st, spec, fade) }
                finally { surface.unlockCanvasAndPost(canvas) }
                Thread.sleep(max(1L, 1000L / effFps))
            }
            frame++
            if (frame % effFps == 0) progress(frame.toFloat() / totalFrames)
        }
        if (glReady) {
            uploadQueue.put(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) to -1L)
            uploadThread?.join(60000)
            failureRef.get()?.let { throw it }
        }
        stageProgress(ExportStage.MUX)
        vCodec.signalEndOfInputStream()
        drainThread.join(60000)
        audioThread?.join(60000)
        if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
        failureRef.get()?.let { throw it }
        // Guard against silent frame-dropping (still-picture export):
        // encoded video samples must cover ~all submitted frames.
        if (vSampleIdx < (totalFrames + 1) * 0.9)
            throw IllegalStateException(
                "video frames dropped: encoded $vSampleIdx of ${totalFrames + 1}")
        progress(1f)
        ExportTiming.record("单段", totalFrames + 1, 1, exportStartNs, drawNsTotal)
    } finally {
        uploadDone.set(true)
        try { uploadThread?.join(2000) } catch (_: Exception) { }
        try { vCodec.stop() } catch (_: Exception) { }
        try { vCodec.release() } catch (_: Exception) { }
        try { surface.release() } catch (_: Exception) { }
        try { aCodec?.stop() } catch (_: Exception) { }
        try { aCodec?.release() } catch (_: Exception) { }
        drainThread.join(2000); audioThread?.join(2000)
        try { synchronized(muxLock) { if (muxStarted) muxer.stop() } } catch (_: Exception) { }
        try { muxer.release() } catch (_: Exception) { }
    }
    // Success only (exceptions above skip this): embed intro-frame cover
    // as MP4 covr metadata. Best-effort — failure leaves a valid video.
    if (coverJpeg != null && !cancelled()) {
        try { injectMp4Cover(out, coverJpeg) } catch (_: Exception) { }
    }
    return out.absolutePath
}

// ---------------------------------------------------------------------------
// 方案1+3+4 pipeline: GPU direct-draw into encoder surfaces, AAC audio
// passthrough (no re-encode), segmented parallel video encode + remux.
// drawFrame state is thread-local (RenderThreadLocal), so segments draw
// truly in parallel; animation inputs are pure functions of frame time t,
// so segment interleaving cannot change pixels. Failure -> legacy.
// ---------------------------------------------------------------------------

private fun avcFormat(width: Int, height: Int, fps: Int, bitrate: Int, opMul: Int) =
    MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        if (opMul > 0) {
            setInteger(MediaFormat.KEY_OPERATING_RATE, fps * opMul)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // no zero-latency: quality first
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            setInteger(MediaFormat.KEY_LEVEL, when {
                width * height > 2560 * 1440 || fps > 60 -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
                width * height > 1920 * 1080 -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
                else -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
            })
        }
    }

private fun createAvcEncoder(width: Int, height: Int, fps: Int, bitrate: Int): MediaCodec {
    var lastErr: Exception? = null
    for (opMul in listOf(16, 8, 0)) {
        try {
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                c.configure(avcFormat(width, height, fps, bitrate, opMul), null, null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE)
                return c
            } catch (e: Exception) { try { c.release() } catch (_: Exception) { }; throw e }
        } catch (e: Exception) { lastErr = e }
    }
    throw lastErr ?: IllegalStateException("H.264 encoder unavailable")
}

private fun probeEffFps(width: Int, height: Int, fps: Int, bitrate: Int): Int {
    for (rate in listOf(fps, 60, 30).filter { it in 1..fps }.distinct()) {
        try {
            val c = createAvcEncoder(width, height, rate, bitrate)
            c.release(); return rate
        } catch (_: Exception) { }
    }
    return fps // segment encode will throw -> legacy fallback negotiates
}

private fun segmentCount(duration: Double, width: Int, height: Int, fps: Int, thermal: Int): Int {
    if (duration < 18.0) return 1
    if (thermal >= 3) return 1 // THERMAL_STATUS_SEVERE+: don't cook the phone
    val cores = Runtime.getRuntime().availableProcessors()
    // Drawing is thread-isolated (RenderThreadLocal): segments truly
    // draw in parallel; cap by cores, leaving encoder/audio headroom.
    var n = when { cores >= 8 -> 4; cores >= 6 -> 3; cores >= 4 -> 2; else -> 1 }
    if (width.toLong() * height > 2560L * 1440) n = min(n, 2)
    if (fps > 60) n = min(n, 2)
    if (thermal == 2) n = min(n, 2) // MODERATE
    // Heap per segment: 2 pipeline bitmaps + ~3 cached full-frame layers + misc.
    val perSeg = width.toLong() * height * 4 * 5 + 32L * 1024 * 1024
    val rt = Runtime.getRuntime()
    val freeHeap = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
    while (n > 1 && freeHeap < n * perSeg) n--
    return n
}

/** Probe source for AAC passthrough. Returns (format, sampleRate, channels). */
private fun probeAacPassthrough(src: AudioSource, introDur: Double): Triple<MediaFormat, Int, Int>? {
    val ex = MediaExtractor()
    try {
        if (src.path != null) ex.setDataSource(src.path)
        else if (src.fd != null) ex.setDataSource(src.fd.fileDescriptor)
        else return null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC) {
                val sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (introDur > 0) {
                    // Silence splice frames are AAC-LC; only splice into LC tracks
                    val csd = try { f.getByteBuffer("csd-0") } catch (_: Exception) { null }
                    val profile = if (csd != null && csd.remaining() > 0)
                        (csd.get(csd.position()).toInt() shr 3) and 0x1F else 2
                    if (profile != 2) return null
                }
                return Triple(f, sr, ch)
            }
        }
        return null
    } catch (_: Exception) { return null } finally { try { ex.release() } catch (_: Exception) { } }
}

/** Encode intro-length silence to raw AAC-LC frames for passthrough splice. */
private fun silenceAacFrames(sampleRate: Int, channels: Int, seconds: Double): List<ByteArray> {
    if (seconds <= 0) return emptyList()
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
    }
    codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); codec.start()
    val frames = mutableListOf<ByteArray>()
    val totalSamples = (seconds * sampleRate).toInt()
    var fed = 0; var inputEos = false; var done = false
    val info = MediaCodec.BufferInfo()
    val zeros = ShortArray(16384 * channels)
    try {
        while (!done) {
            if (!inputEos) {
                val idx = codec.dequeueInputBuffer(10000)
                if (idx >= 0) {
                    if (fed >= totalSamples) {
                        codec.queueInputBuffer(idx, 0, 0, (seconds * 1e6).toLong(),
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEos = true
                    } else {
                        val buf = codec.getInputBuffer(idx)!!; buf.clear()
                        val n = min(16384, totalSamples - fed)
                        buf.asShortBuffer().put(zeros, 0, n * channels)
                        codec.queueInputBuffer(idx, 0, n * channels * 2,
                            fed * 1_000_000L / sampleRate, 0)
                        fed += n
                    }
                }
            }
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (inputEos) 10000 else 0)
                when {
                    idx >= 0 -> {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buf = codec.getOutputBuffer(idx)!!
                            val bytes = ByteArray(info.size)
                            val dup = buf.duplicate(); dup.position(info.offset)
                            dup.limit(info.offset + info.size); dup.get(bytes)
                            frames.add(bytes)
                        }
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(idx, false)
                        if (eos) { done = true; break }
                    }
                    else -> break
                }
            }
        }
    } finally { try { codec.stop() } catch (_: Exception) { }; try { codec.release() } catch (_: Exception) { } }
    // Keep exactly ceil(seconds / frameDur) frames so song start aligns
    val want = ceil(seconds * sampleRate / 1024.0).toInt()
    return frames.take(want)
}

/** AAC re-encode to a temp audio-only MP4 (parallel with video segments). */
private fun encodeAudioTemp(tmp: File, pcm: Pcm, introDur: Double, duration: Double,
                            loudnessGainDb: Double, audioBitrateKbps: Int,
                            fadeIn: Double, fadeOut: Double, cancelled: () -> Boolean) {
    val selected = if (audioBitrateKbps <= 0) 320_000 else audioBitrateKbps.coerceIn(128, 512) * 1000
    val cap = if (pcm.channels < 2) 320_000 else 512_000
    val target = if (selected >= 320_000) maxOf(320_000, minOf(pcm.sourceBitrate, cap)).coerceAtMost(cap)
        else selected
    var codec: MediaCodec? = null; var lastErr: Exception? = null
    for (br in listOf(target, 384_000, 320_000, 256_000, 192_000, 128_000).filter { it <= target }.distinct()) {
        try {
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,
                pcm.sampleRate, pcm.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, br)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
                if (pcm.floatData != null)
                    setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_FLOAT)
            }
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start()
            codec = c; break
        } catch (e: Exception) { lastErr = e }
    }
    val aCodec = codec ?: throw lastErr ?: IllegalStateException("AAC encoder unavailable")
    val muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var track = -1; var started = false
    val pending = ArrayDeque<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    val gain = if (loudnessGainDb != 0.0) 10.0.pow(loudnessGainDb / 20.0) else 1.0
    val totalSamples = pcm.data.size
    val introSamples = (introDur * pcm.sampleRate).toInt() * pcm.channels
    val virtualTotal = introSamples + totalSamples
    val fadeInSamples = (fadeIn * pcm.sampleRate * pcm.channels).toLong()
    val fadeOutStart = totalSamples - (fadeOut * pcm.sampleRate * pcm.channels).toLong()
    fun gainAt(pos: Int): Double {
        var g = gain
        if (fadeIn > 0 && pos < fadeInSamples) g *= pos.toDouble() / max(1L, fadeInSamples)
        if (fadeOut > 0 && pos > fadeOutStart)
            g *= max(0.0, (totalSamples - pos).toDouble() / max(1L, totalSamples - fadeOutStart))
        return g
    }
    var audioPos = 0; var inputEos = false; var done = false
    val info = MediaCodec.BufferInfo()
    val zeroShorts = ShortArray(16384 * pcm.channels)
    val zeroFloats = FloatArray(16384 * pcm.channels)
    val aPts = PtsNormalizer(1024L * 1_000_000L / pcm.sampleRate)
    try {
        while (!done) {
            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
            if (!inputEos) {
                val idx = aCodec.dequeueInputBuffer(10000)
                if (idx >= 0) {
                    val buf = aCodec.getInputBuffer(idx)!!; buf.clear()
                    if (audioPos >= virtualTotal) {
                        aCodec.queueInputBuffer(idx, 0, 0, (duration * 1e6).toLong(),
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEos = true
                    } else {
                        val bytesPer = if (pcm.floatData != null) 4 else 2
                        val chunk = min(16384 * pcm.channels, buf.capacity() / bytesPer)
                        val pts = (audioPos.toDouble() / pcm.channels / pcm.sampleRate * 1e6).toLong()
                        if (audioPos < introSamples) {
                            val n = min(chunk, introSamples - audioPos)
                            if (pcm.floatData != null) buf.asFloatBuffer().put(zeroFloats, 0, n)
                            else buf.asShortBuffer().put(zeroShorts, 0, n)
                            aCodec.queueInputBuffer(idx, 0, n * bytesPer, pts, 0); audioPos += n
                        } else {
                            val songPos = audioPos - introSamples
                            val n = min(chunk, totalSamples - songPos)
                            val inFade = (fadeIn > 0 && songPos < fadeInSamples) ||
                                (fadeOut > 0 && songPos + n > fadeOutStart)
                            if (pcm.floatData != null) {
                                val fb = buf.asFloatBuffer()
                                if (!inFade && gain == 1.0) fb.put(pcm.floatData, songPos, n)
                                else for (i in 0 until n)
                                    fb.put((pcm.floatData[songPos + i] * gainAt(songPos + i)).toFloat().coerceIn(-1f, 1f))
                            } else {
                                val sb = buf.asShortBuffer()
                                if (!inFade && gain == 1.0) sb.put(pcm.data, songPos, n)
                                else for (i in 0 until n)
                                    sb.put((pcm.data[songPos + i] * gainAt(songPos + i)).toInt().coerceIn(-32768, 32767).toShort())
                            }
                            aCodec.queueInputBuffer(idx, 0, n * bytesPer, pts, 0); audioPos += n
                        }
                    }
                }
            }
            while (true) {
                val idx = aCodec.dequeueOutputBuffer(info, if (inputEos) 10000 else 0)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(aCodec.outputFormat); muxer.start(); started = true
                        while (pending.isNotEmpty()) {
                            val (b, i) = pending.removeFirst()
                            muxer.writeSampleData(track, b, MediaCodec.BufferInfo().apply {
                                set(0, i.size, aPts.normalize(i.presentationTimeUs), i.flags) })
                        }
                    }
                    idx >= 0 -> {
                        val buf = aCodec.getOutputBuffer(idx)!!
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            if (started) muxer.writeSampleData(track, buf, MediaCodec.BufferInfo().apply {
                                set(info.offset, info.size, aPts.normalize(info.presentationTimeUs), info.flags) })
                            else {
                                val copy = ByteBuffer.allocateDirect(info.size)
                                val dup = buf.duplicate(); dup.position(info.offset)
                                dup.limit(info.offset + info.size); copy.put(dup); copy.flip()
                                pending.addLast(copy to MediaCodec.BufferInfo().apply {
                                    set(0, info.size, info.presentationTimeUs, info.flags) })
                            }
                        }
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        aCodec.releaseOutputBuffer(idx, false)
                        if (eos) { done = true; break }
                    }
                    else -> break
                }
            }
        }
    } finally {
        try { aCodec.stop() } catch (_: Exception) { }; try { aCodec.release() } catch (_: Exception) { }
        try { if (started) muxer.stop() } catch (_: Exception) { }
        try { muxer.release() } catch (_: Exception) { }
    }
}

/** Encode one video-only segment MP4. Frames [frameStart, frameEnd). */
private fun encodeSegment(tmp: File, song: Song, st: Style, width: Int, height: Int,
                          effFps: Int, bitrate: Int, frameStart: Int, frameEnd: Int,
                          duration: Double, introDur: Double, fadeIn: Double, fadeOut: Double,
                          spectrumAt: (Double) -> FloatArray?, cancelled: () -> Boolean,
                          framesDone: java.util.concurrent.atomic.AtomicInteger,
                          drawNsTotal: java.util.concurrent.atomic.AtomicLong) {
    val codec = createAvcEncoder(width, height, effFps, bitrate)
    val surface = codec.createInputSurface()
    codec.start()
    val muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var track = -1; var started = false
    val muxLock = Object()
    val pending = ArrayDeque<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    var sampleIdx = 0L
    val drainDone = AtomicBoolean(false)
    val drainErr = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
    fun writeBuf(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(muxLock) {
            if (started) {
                muxer.writeSampleData(track, buf, MediaCodec.BufferInfo().apply {
                    set(info.offset, info.size, sampleIdx++ * 1_000_000L / effFps, info.flags) })
            } else {
                val copy = ByteBuffer.allocateDirect(info.size)
                val dup = buf.duplicate(); dup.position(info.offset)
                dup.limit(info.offset + info.size); copy.put(dup); copy.flip()
                pending.addLast(copy to MediaCodec.BufferInfo().apply {
                    set(0, info.size, 0, info.flags) })
            }
        }
    }
    val drain = thread(name = "handsdb-segdrain") {
        val info = MediaCodec.BufferInfo()
        try {
            while (!drainDone.get()) {
                val idx = codec.dequeueOutputBuffer(info, 10000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(muxLock) {
                        track = muxer.addTrack(codec.outputFormat); muxer.start(); started = true
                        while (pending.isNotEmpty()) { val (b, i) = pending.removeFirst(); writeBuf(b, i) }
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)!!
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0)
                            writeBuf(buf, info)
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(idx, false)
                        if (eos) drainDone.set(true)
                    }
                }
            }
        } catch (e: Exception) { drainErr.set(e); drainDone.set(true) }
    }
    // Pipeline: this thread draws (thread-local render state, monotonic
    // t inside segment so spectrum smoothing matches preview), GL upload
    // thread owns EGL and blocks on encoder backpressure. Double-buffer
    // overlaps CPU draw with GPU upload/encode. Hardware-canvas direct
    // draw stays disabled (no PTS API -> dropped frames). GL only.
    val uploadQueue = java.util.concurrent.ArrayBlockingQueue<Pair<Bitmap, Long>>(2)
    val freeBitmaps = java.util.concurrent.ArrayBlockingQueue<Bitmap>(2)
    val uploadErr = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
    val glLatch = java.util.concurrent.CountDownLatch(1)
    val glReady = AtomicBoolean(false)
    val uploadThread = thread(name = "handsdb-segupload") {
        var gl: GlFrameRenderer? = null
        try { gl = GlFrameRenderer(surface, width, height); glReady.set(true) }
        catch (e: Exception) { uploadErr.set(e) }
        glLatch.countDown()
        if (gl != null) {
            try {
                while (true) {
                    val item = uploadQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                        ?: continue
                    if (item.second < 0) break
                    gl.draw(item.first, item.second)
                    freeBitmaps.offer(item.first)
                }
            } catch (e: Exception) { uploadErr.set(e) }
            finally { try { gl.release() } catch (_: Exception) { } }
        }
    }
    try {
        glLatch.await(5000, java.util.concurrent.TimeUnit.MILLISECONDS)
        uploadErr.get()?.let { throw it }
        if (!glReady.get()) throw IllegalStateException("GL upload unavailable")
        val canvases = HashMap<Bitmap, Canvas>()
        repeat(2) {
            val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            canvases[b] = Canvas(b); freeBitmaps.offer(b)
        }
        try { warmRenderCaches(width, height, song, st) } catch (_: Exception) { }
        for (frame in frameStart until frameEnd) {
            if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
            drainErr.get()?.let { throw it }
            uploadErr.get()?.let { throw it }
            val t = frame.toDouble() / effFps
            val fade = when {
                fadeIn > 0 && t < fadeIn -> (t / fadeIn).toFloat()
                fadeOut > 0 && t > duration - fadeOut -> max(0.0, (duration - t) / fadeOut).toFloat()
                else -> 1f
            }
            var bmp = freeBitmaps.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            while (bmp == null) {
                if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
                uploadErr.get()?.let { throw it }
                bmp = freeBitmaps.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            val spec = if (t < introDur) null else spectrumAt(t - introDur)
            val d0 = System.nanoTime()
            drawFrame(canvases[bmp]!!, width, height, song, t, st, spec, fade)
            drawNsTotal.addAndGet(System.nanoTime() - d0)
            uploadQueue.put(bmp to (frame - frameStart) * 1_000_000_000L / effFps)
            framesDone.incrementAndGet()
        }
        uploadQueue.put(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) to -1L)
        uploadThread.join(120000)
        uploadErr.get()?.let { throw it }
        codec.signalEndOfInputStream()
        drain.join(120000)
        drainErr.get()?.let { throw it }
        if (!drainDone.get()) throw IllegalStateException("segment drain timeout")
        val expected = frameEnd - frameStart
        if (sampleIdx < expected * 0.9)
            throw IllegalStateException(
                "segment frames dropped: encoded $sampleIdx of $expected")
    } finally {
        uploadThread.join(2000)
        try { codec.stop() } catch (_: Exception) { }
        try { codec.release() } catch (_: Exception) { }
        try { surface.release() } catch (_: Exception) { }
        drain.join(2000)
        synchronized(muxLock) { try { if (started) muxer.stop() } catch (_: Exception) { } }
        try { muxer.release() } catch (_: Exception) { }
    }
}

private class SampleCursor(val ptsUs: Long, val buf: ByteBuffer, val flags: Int, val size: Int = buf.remaining())

/** Reusable sample reader: remux previously allocateDirect(1MB) for
 *  EVERY video sample. One buffer per stream, grown only on demand;
 *  cursor consumed before next read on same reader. */
private class CursorReader(private val minBuf: Int) {
    private var buf: ByteBuffer = ByteBuffer.allocateDirect(minBuf)
    fun next(ex: MediaExtractor): SampleCursor? {
        val size = ex.sampleSize
        if (size < 0) return null
        if (buf.capacity() < size) buf = ByteBuffer.allocateDirect(size.toInt())
        buf.clear()
        val read = ex.readSampleData(buf, 0)
        if (read < 0) return null
        val pts = ex.sampleTime
        val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
            MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        ex.advance()
        return SampleCursor(pts, buf, flags, read)
    }
}

/**
 * @param normalize legacy loudness switch, kept for source compatibility:
 *   it only supplies the default [loudnessTier] (true -> -14 LUFS
 *   streaming, false -> original level). Pass [loudnessTier] explicitly
 *   for the selectable mastering tiers; it then wins over [normalize].
 * @param features precomputed feature table for the SAME time range as
 *   [pcm] (trimmed export: pass fullSongFeatures.slice(trimStart)).
 *   When present, rendering reads real bands from the table and
 *   [spectrumAt] is ignored. When null and [pcm] is present, the table
 *   is computed here on the export thread (cached on [pcm]) so export
 *   is never the fake envelope spectrum; preview must read the same
 *   table to stay identical. [spectrumAt] is only the no-PCM fallback.
 */
fun exportMp4(out: File, song: Song, st: Style, pcm: Pcm?, width: Int, height: Int, fps: Int,
              normalize: Boolean, videoBitrateTier: Int = 1, audioBitrateKbps: Int = 320,
              fadeIn: Double = 1.0, fadeOut: Double = 1.5,
              spectrumAt: (Double) -> FloatArray?, cancelled: () -> Boolean = { false },
              audioSource: AudioSource? = null, thermalStatus: Int = 0,
              loudnessTier: LoudnessTier = LoudnessTier.fromNormalize(normalize),
              features: AudioFeatures? = null,
              stageProgress: (ExportStage) -> Unit = {},
              progress: (Float) -> Unit): String {
    stageProgress(ExportStage.PREPARE)
    val songDuration = pcm?.duration ?: if (song.duration > 0) song.duration
        else (song.cues.lastOrNull()?.t ?: 60.0) + 4
    val introDur = introPrependSec(song, st) // 0 when 片头带音频
    val duration = songDuration + introDur
    // 母带响度档: one LUFS measurement of the kept range drives every
    // encode path (legacy / segmented re-encode) with the same gain.
    val loudnessGainDb = pcm?.loudnessGainDb(loudnessTier) ?: 0.0
    // 特征表只读渲染: real per-frame bands; buffer per draw thread
    // (segments draw in parallel now).
    val feat = features ?: pcm?.let { try { it.features() } catch (_: Exception) { null } }
    val specBufTl = ThreadLocal<FloatArray>()
    val effectiveSpectrumAt: (Double) -> FloatArray? =
        if (feat != null) { t ->
            var buf = specBufTl.get()
            if (buf == null || buf.size != feat.bandCount) {
                buf = FloatArray(feat.bandCount); specBufTl.set(buf)
            }
            feat.bandsAt(t, buf)
        } else spectrumAt
    // 方案3 直通: AAC source copied bit-exact; fade requires re-encode.
    // A loudness tier that actually moves the level (>0.5 dB) also
    // requires re-encode — passthrough would silently skip the gain.
    // On-target sources keep bit-exact passthrough. Re-encode stays on
    // the 320k/source-quality spec in both audio paths below.
    val passthrough = if (pcm != null && audioSource != null && fadeIn <= 0 && fadeOut <= 0 &&
            abs(loudnessGainDb) <= 0.5)
        probeAacPassthrough(audioSource, introDur) else null
    val segments = segmentCount(duration, width, height, fps, thermalStatus)
    if (segments < 2 && passthrough == null) {
        return exportMp4Legacy(out, song, st, pcm, width, height, fps, loudnessGainDb,
            videoBitrateTier, audioBitrateKbps, fadeIn, fadeOut, effectiveSpectrumAt, cancelled, stageProgress, progress)
    }
    val dir = out.parentFile ?: File(".")
    val segFiles = (0 until segments).map { File(dir, "handsdb-seg$it.mp4") }
    val audioTmp = File(dir, "handsdb-audio.mp4")
    try {
        val mainstreamBitrate = (width * height * fps * 0.12).toInt().coerceIn(2_800_000, 60_000_000)
        val videoBitrate = (mainstreamBitrate * listOf(0.6, 1.0, 1.6, 2.5)[videoBitrateTier.coerceIn(0, 3)])
            .toInt().coerceIn(1_500_000, 100_000_000)
        val effFps = probeEffFps(width, height, fps, videoBitrate)
        val totalFrames = (duration * effFps).toInt() + 1
        val framesDone = java.util.concurrent.atomic.AtomicInteger(0)
        val exportStartNs = System.nanoTime()
        val drawNsTotal = java.util.concurrent.atomic.AtomicLong(0)
        val coverJpeg = renderIntroCoverJpeg(song, st, width, height)
        // Render caches are thread-local; segment threads warm their own.

        // Audio re-encode runs parallel with video segments (passthrough: none)
        val audioErr = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        val audioThread = if (pcm != null && passthrough == null) thread(name = "handsdb-audioenc") {
            try {
                encodeAudioTemp(audioTmp, pcm, introDur, duration, loudnessGainDb,
                    audioBitrateKbps, fadeIn, fadeOut, cancelled)
            } catch (e: Exception) { audioErr.set(e) }
        } else null

        val segErr = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        val bounds = (0..segments).map { totalFrames * it / segments }
        val segThreads = (0 until segments).map { i ->
            thread(name = "handsdb-seg$i") {
                try {
                    encodeSegment(segFiles[i], song, st, width, height, effFps, videoBitrate,
                        bounds[i], bounds[i + 1], duration, introDur, fadeIn, fadeOut,
                        effectiveSpectrumAt, cancelled, framesDone, drawNsTotal)
                } catch (e: Exception) { segErr.compareAndSet(null, e) }
            }
        }
        stageProgress(ExportStage.RENDER)
        while (segThreads.any { it.isAlive }) {
            progress(0.92f * framesDone.get() / max(1, totalFrames))
            Thread.sleep(200)
            if (cancelled()) break
        }
        segThreads.forEach { it.join() }
        audioThread?.join()
        if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
        segErr.get()?.let { throw it }
        audioErr.get()?.let { throw it }

        stageProgress(ExportStage.MUX)
        // ---- Remux: interleave segment video + audio by PTS ----
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxStarted = false
        var segEx: List<MediaExtractor> = emptyList()
        var audioExRef: MediaExtractor? = null
        try {
            segEx = segFiles.map { f ->
                val ex = MediaExtractor(); ex.setDataSource(f.absolutePath)
                var tr = -1
                for (i in 0 until ex.trackCount)
                    if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) tr = i
                check(tr >= 0) { "segment has no video track" }
                ex.selectTrack(tr); ex
            }
            val vTrack = muxer.addTrack(segEx[0].getTrackFormat(
                (0 until segEx[0].trackCount).first {
                    segEx[0].getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }))

            var aTrack = -1
            var audioEx: MediaExtractor? = null
            // audioExRef mirrors audioEx for finally release on failure paths
            var silenceFrames: List<ByteArray> = emptyList()
            var silenceIdx = 0
            var srcStartUs = 0L; var srcEndUs = Long.MAX_VALUE
            if (passthrough != null && audioSource != null) {
                aTrack = muxer.addTrack(passthrough.first)
                silenceFrames = silenceAacFrames(passthrough.second, passthrough.third, introDur)
                audioEx = MediaExtractor(); audioExRef = audioEx
                if (audioSource.path != null) audioEx.setDataSource(audioSource.path)
                else audioEx.setDataSource(audioSource.fd!!.fileDescriptor)
                for (i in 0 until audioEx.trackCount)
                    if (audioEx.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ==
                        MediaFormat.MIMETYPE_AUDIO_AAC) audioEx.selectTrack(i)
                srcStartUs = (audioSource.startSec * 1e6).toLong()
                srcEndUs = (audioSource.endSec * 1e6).toLong()
                if (srcStartUs > 0) audioEx.seekTo(srcStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            } else if (pcm != null) {
                audioEx = MediaExtractor(); audioExRef = audioEx; audioEx.setDataSource(audioTmp.absolutePath)
                for (i in 0 until audioEx.trackCount)
                    if (audioEx.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                        audioEx.selectTrack(i); aTrack = muxer.addTrack(audioEx.getTrackFormat(i))
                    }
            }
            muxer.start(); muxStarted = true

            val frameDurUs = 1_000_000L / effFps
            var segIdx = 0
            var vCursor: SampleCursor? = null
            val vReader = CursorReader(1 shl 20)
            val aReader = CursorReader(1 shl 16)
            fun nextVideo(): SampleCursor? {
                while (segIdx < segEx.size) {
                    val c = vReader.next(segEx[segIdx])
                    if (c != null) return SampleCursor(
                        bounds[segIdx] * frameDurUs + c.ptsUs, c.buf, c.flags, c.size)
                    segIdx++
                }
                return null
            }
            vCursor = nextVideo()
            val silenceFrameDurUs = if (passthrough != null)
                1024L * 1_000_000L / passthrough.second else 0L
            var aCursor: SampleCursor? = null
            var firstSrcPts = -1L
            fun nextAudio(): SampleCursor? {
                if (silenceIdx < silenceFrames.size) {
                    val bytes = silenceFrames[silenceIdx]
                    val buf = ByteBuffer.allocateDirect(bytes.size); buf.put(bytes); buf.flip()
                    return SampleCursor(silenceIdx++ * silenceFrameDurUs, buf, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                }
                val ex = audioEx ?: return null
                while (true) {
                    val c = aReader.next(ex) ?: return null
                    if (passthrough != null) {
                        if (c.ptsUs < srcStartUs - silenceFrameDurUs) continue
                        if (c.ptsUs > srcEndUs) return null
                        if (firstSrcPts < 0) firstSrcPts = c.ptsUs
                        val pts = (introDur * 1e6).toLong() + (c.ptsUs - firstSrcPts)
                        return SampleCursor(pts, c.buf, MediaCodec.BUFFER_FLAG_KEY_FRAME, c.size)
                    }
                    return c
                }
            }
            aCursor = if (aTrack >= 0) nextAudio() else null
            var lastVPts = -1L; var lastAPts = -1L
            while (vCursor != null || aCursor != null) {
                if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
                val writeVideo = aCursor == null || (vCursor != null && vCursor.ptsUs <= aCursor.ptsUs)
                if (writeVideo) {
                    val c = vCursor!!
                    val pts = max(c.ptsUs, lastVPts + 1); lastVPts = pts
                    muxer.writeSampleData(vTrack, c.buf, MediaCodec.BufferInfo().apply {
                        set(0, c.size, pts, c.flags) })
                    vCursor = nextVideo()
                } else {
                    val c = aCursor!!
                    val pts = max(c.ptsUs, lastAPts + 1); lastAPts = pts
                    muxer.writeSampleData(aTrack, c.buf, MediaCodec.BufferInfo().apply {
                        set(0, c.size, pts, c.flags) })
                    aCursor = nextAudio()
                }
            }
        } finally {
            segEx.forEach { try { it.release() } catch (_: Exception) { } }
            try { audioExRef?.release() } catch (_: Exception) { }
            try { if (muxStarted) muxer.stop() } catch (_: Exception) { }
            try { muxer.release() } catch (_: Exception) { }
        }
        if (coverJpeg != null && !cancelled()) {
            try { injectMp4Cover(out, coverJpeg) } catch (_: Exception) { }
        }
        progress(1f)
        ExportTiming.record(if (passthrough != null) "分段+直通" else "分段",
            totalFrames, segments, exportStartNs, drawNsTotal.get())
        return out.absolutePath
    } catch (e: java.util.concurrent.CancellationException) {
        throw e
    } catch (e: Exception) {
        // Segmented/passthrough pipeline failed: single-segment fallback
        if (cancelled()) throw java.util.concurrent.CancellationException("cancelled")
        try { out.delete() } catch (_: Exception) { }
        progress(0f)
        return exportMp4Legacy(out, song, st, pcm, width, height, fps, loudnessGainDb,
            videoBitrateTier, audioBitrateKbps, fadeIn, fadeOut, effectiveSpectrumAt, cancelled, stageProgress, progress)
    } finally {
        segFiles.forEach { try { it.delete() } catch (_: Exception) { } }
        try { audioTmp.delete() } catch (_: Exception) { }
    }
}
