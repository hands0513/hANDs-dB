package com.hands.db

import kotlin.concurrent.thread
import kotlin.math.*

// ---------------------------------------------------------------------------
// 借鉴点1: audio feature precompute cache.
//
// One offline pass over the decoded PCM builds a per-frame feature table
// (log-frequency bands / RMS / onset flux / beat pulse + global BPM).
// Rendering (preview AND export, same table => same picture) only reads
// the table: bandsAt()/beatAt()/onsetAt() are O(bands) lookups with
// linear interpolation between frames, no FFT and no allocation on the
// render path, and they never mutate the table, so segmented parallel
// export threads may read it concurrently (each caller passes its own
// output buffer). This replaces the fake spectrum (envelope window
// reshaped by sines, fixed 1.9 Hz "beat") with the song's real bands,
// real onsets and a measured BPM.
//
// 借鉴点7: mastering loudness tiers (integrated LUFS, BS.1770
// K-weighting + absolute/relative gating) live here too; see
// LoudnessTier and Pcm.integratedLufs()/loudnessGainDb(tier).
// ---------------------------------------------------------------------------

/** Selectable mastering loudness. [targetLufs] null = keep original level.
 *  STREAMING (-14) is the old "音量标准化" default, now measured as gated
 *  LUFS instead of plain RMS. */
enum class LoudnessTier(val targetLufs: Double?, val label: String) {
    OFF(null, "原音量"),
    BROADCAST(-23.0, "广播 -23 LUFS"),
    PODCAST(-16.0, "播客/Apple -16 LUFS"),
    STREAMING(-14.0, "流媒体 -14 LUFS"),
    LOUD(-11.0, "大声 -11 LUFS");

    companion object {
        /** Old boolean switch -> tier (normalize=true was RMS -14). */
        fun fromNormalize(normalize: Boolean): LoudnessTier =
            if (normalize) STREAMING else OFF
    }
}

/** Immutable per-frame feature table for one song. All arrays are
 *  read-only by contract: render code must not write into them.
 *  Frame i is centred at time i / [fps] seconds (song clock, intro
 *  excluded; use [slice] for a trimmed export range). */
class AudioFeatures internal constructor(
    val fps: Int,
    val bandCount: Int,
    /** frameCount * bandCount values in 0..1, row-major per frame.
     *  Log bands from [bandLowHz] to [bandHighHz], per-band p95
     *  normalised (quiet songs still fill the bars; -48 dB floor). */
    val bands: FloatArray,
    /** Per-frame mono RMS, 0..1 (absolute, not normalised). */
    val rms: FloatArray,
    /** Per-frame spectral-flux onset strength, 0..1 (p95 normalised). */
    val onset: FloatArray,
    /** Per-frame beat pulse 0..1: 1 on a beat, exponential decay after.
     *  All-zero when no reliable tempo was found ([bpm] == 0). */
    val beat: FloatArray,
    /** Per-frame mean of low / mid / high bands, 0..1. */
    val bass: FloatArray,
    val mid: FloatArray,
    val high: FloatArray,
    /** Measured tempo, 0.0 when undetected (silence / too short / ambient). */
    val bpm: Double,
    /** 0..1 confidence of the tempo estimate. */
    val bpmConfidence: Float,
    /** Time of the first beat on the fitted grid (seconds). */
    val firstBeatSec: Double,
    /** Peak-picked onset times (seconds), min gap 120 ms. */
    val onsetTimes: DoubleArray,
    val bandLowHz: Double,
    val bandHighHz: Double,
    val durationSec: Double,
    /** Offset added to lookup times (trim slice view); 0 for full song. */
    val timeOffsetSec: Double = 0.0,
) {
    val frameCount: Int get() = rms.size

    /** View of the same table starting at [fromSec] (trim range), so
     *  export can query with segment-local t. Shares the arrays. */
    fun slice(fromSec: Double): AudioFeatures =
        if (fromSec == 0.0) this else AudioFeatures(
            fps, bandCount, bands, rms, onset, beat, bass, mid, high,
            bpm, bpmConfidence, firstBeatSec, onsetTimes,
            bandLowHz, bandHighHz, durationSec, timeOffsetSec + fromSec)

    private fun framePos(t: Double): Double =
        ((t + timeOffsetSec) * fps).coerceIn(0.0, max(0, frameCount - 1).toDouble())

    /** Interpolated band row at song time [t] into [out] (size >=
     *  [bandCount]; extra slots untouched). Returns [out]. This is the
     *  drop-in replacement for the old spectrumAt(): same 64-wide
     *  FloatArray shape drawFrame already consumes, but real bands.
     *  Interpolation keeps motion continuous between table frames and
     *  across preview/export frame rates (no frozen steps). */
    fun bandsAt(t: Double, out: FloatArray): FloatArray {
        if (frameCount == 0) { out.fill(0f); return out }
        val pos = framePos(t)
        val i0 = pos.toInt().coerceAtMost(frameCount - 1)
        val i1 = min(i0 + 1, frameCount - 1)
        val frac = (pos - i0).toFloat()
        val base0 = i0 * bandCount; val base1 = i1 * bandCount
        val n = min(bandCount, out.size)
        if (frac <= 0f || i0 == i1) {
            bands.copyInto(out, 0, base0, base0 + n)
        } else {
            for (b in 0 until n) {
                val a = bands[base0 + b]
                out[b] = a + (bands[base1 + b] - a) * frac
            }
        }
        return out
    }

    private fun scalarAt(table: FloatArray, t: Double): Float {
        if (table.isEmpty()) return 0f
        val pos = framePos(t)
        val i0 = pos.toInt().coerceAtMost(table.size - 1)
        val i1 = min(i0 + 1, table.size - 1)
        val frac = (pos - i0).toFloat()
        return table[i0] + (table[i1] - table[i0]) * frac
    }

    fun beatAt(t: Double): Float = scalarAt(beat, t)
    fun onsetAt(t: Double): Float = scalarAt(onset, t)
    fun rmsAt(t: Double): Float = scalarAt(rms, t)
    fun bassAt(t: Double): Float = scalarAt(bass, t)
    fun midAt(t: Double): Float = scalarAt(mid, t)
    fun highAt(t: Double): Float = scalarAt(high, t)

    /** Position inside the current beat, 0..1 (0 = on the beat);
     *  -1 when no tempo. For beat-synced scale/pulse animation. */
    fun beatPhaseAt(t: Double): Double {
        if (bpm <= 0) return -1.0
        val period = 60.0 / bpm
        val ph = ((t + timeOffsetSec - firstBeatSec) % period + period) % period
        return ph / period
    }
}

/** Cached table for this PCM, computing it synchronously on first use.
 *  The pass is FFT-per-frame (a few seconds worst case on a long song):
 *  call from a background thread, never the UI/render thread. Prefer
 *  [featuresAsync] right after decode so preview swaps from the
 *  envelope fallback to real bands as soon as the table is ready. */
fun Pcm.features(): AudioFeatures {
    featuresCache?.let { return it }
    synchronized(this) {
        featuresCache?.let { return it }
        val f = computeAudioFeatures(this)
        featuresCache = f
        return f
    }
}

/** Compute (or fetch cached) features on a worker thread; [onReady]
 *  fires on that worker thread — post to UI yourself if needed. */
fun Pcm.featuresAsync(onReady: (AudioFeatures) -> Unit) {
    featuresCache?.let { onReady(it); return }
    thread(name = "handsdb-features", isDaemon = true) {
        try { onReady(features()) } catch (_: Exception) { }
    }
}

private const val FEATURE_BANDS = 64
private const val FEATURE_FPS = 50

internal fun computeAudioFeatures(pcm: Pcm): AudioFeatures {
    val sr = pcm.sampleRate.coerceAtLeast(1)
    val ch = pcm.channels.coerceAtLeast(1)
    val totalFrames = pcm.data.size / ch
    val duration = totalFrames.toDouble() / sr
    // Very long audio: halve the table rate instead of growing memory
    // (15 min at 50 fps x 64 bands = ~11 MB; cap frames at 45k).
    val fps = if (duration * FEATURE_FPS > 45_000) 25 else FEATURE_FPS
    val frameCount = max(1, (duration * fps).roundToInt() + 1)
    val fftSize = when { sr >= 44_100 -> 2048; sr >= 22_050 -> 1024; else -> 512 }
    val half = fftSize / 2

    // Log band edges 30 Hz .. min(16 kHz, 0.92 * Nyquist).
    val lowHz = 30.0
    val highHz = min(16_000.0, sr * 0.46).coerceAtLeast(lowHz * 4)
    val edges = DoubleArray(FEATURE_BANDS + 1) { i ->
        lowHz * (highHz / lowHz).pow(i.toDouble() / FEATURE_BANDS)
    }
    // Each FFT bin belongs to exactly one log band (single-pass band
    // accumulation); low bands narrower than one bin fall back to the
    // nearest bin's magnitude.
    val binBand = IntArray(half) { -1 }
    val binCount = IntArray(FEATURE_BANDS)
    val nearestBin = IntArray(FEATURE_BANDS)
    val logSpan = ln(highHz / lowHz)
    for (k in 1 until half) {
        val freq = k.toDouble() * sr / fftSize
        if (freq < lowHz || freq >= highHz) continue
        val b = (FEATURE_BANDS * ln(freq / lowHz) / logSpan).toInt()
            .coerceIn(0, FEATURE_BANDS - 1)
        binBand[k] = b; binCount[b]++
    }
    for (b in 0 until FEATURE_BANDS)
        nearestBin[b] = (sqrt(edges[b] * edges[b + 1]) * fftSize / sr)
            .roundToInt().coerceIn(1, half - 1)

    val hann = FloatArray(fftSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))).toFloat()
    }
    val fft = Fft(fftSize)
    val re = FloatArray(fftSize); val im = FloatArray(fftSize)
    val mag = FloatArray(half)

    val bandDb = FloatArray(frameCount * FEATURE_BANDS)
    val rms = FloatArray(frameCount)
    val flux = FloatArray(frameCount)
    var prevDb: FloatArray? = null
    val floatData = pcm.floatData

    val bandAcc = DoubleArray(FEATURE_BANDS)
    for (frame in 0 until frameCount) {
        val centre = (frame.toDouble() * sr / fps).roundToLong()
        val start = centre - fftSize / 2
        val iFrom = max(0L, -start).toInt()
        val iTo = min(fftSize.toLong(), totalFrames - start).toInt()
        re.fill(0f); im.fill(0f)
        var sumSq = 0.0
        // Mono mix, hoisted by source kind / channel count (hot loop).
        when {
            floatData != null && ch == 2 -> for (i in iFrom until iTo) {
                val base = ((start + i) * 2).toInt()
                val v = (floatData[base] + floatData[base + 1]) * 0.5f
                sumSq += v.toDouble() * v; re[i] = v * hann[i]
            }
            floatData != null -> for (i in iFrom until iTo) {
                val base = ((start + i) * ch).toInt()
                var sm = 0f; for (c in 0 until ch) sm += floatData[base + c]
                val v = sm / ch; sumSq += v.toDouble() * v; re[i] = v * hann[i]
            }
            ch == 2 -> for (i in iFrom until iTo) {
                val base = ((start + i) * 2).toInt()
                val v = (pcm.data[base] + pcm.data[base + 1]) / 65536f
                sumSq += v.toDouble() * v; re[i] = v * hann[i]
            }
            ch == 1 -> for (i in iFrom until iTo) {
                val v = pcm.data[(start + i).toInt()] / 32768f
                sumSq += v.toDouble() * v; re[i] = v * hann[i]
            }
            else -> for (i in iFrom until iTo) {
                val base = ((start + i) * ch).toInt()
                var sm = 0; for (c in 0 until ch) sm += pcm.data[base + c]
                val v = sm.toFloat() / ch / 32768f
                sumSq += v.toDouble() * v; re[i] = v * hann[i]
            }
        }
        val cnt = iTo - iFrom
        rms[frame] = if (cnt > 0) sqrt(sumSq / cnt).toFloat() else 0f
        fft.transform(re, im)
        // Hann + radix-2: a full-scale sine peaks at ~N/4.
        val scale = 4.0f / fftSize
        bandAcc.fill(0.0); mag.fill(0f)
        for (k in 1 until half) {
            val b = binBand[k]; if (b < 0) continue
            val m = sqrt(re[k] * re[k] + im[k] * im[k]) * scale
            mag[k] = m; bandAcc[b] += m.toDouble() * m
        }
        mag[0] = 0f

        val row = frame * FEATURE_BANDS
        var fluxSum = 0.0
        for (b in 0 until FEATURE_BANDS) {
            val amp = if (binCount[b] > 0) sqrt(bandAcc[b] / binCount[b])
                else mag[nearestBin[b]].toDouble()
            val db = (20.0 * log10(amp + 1e-9)).toFloat()
            bandDb[row + b] = db
            // Spectral flux on dB rise, bass-weighted (kick/snare onsets).
            val p = prevDb
            if (p != null) {
                val rise = db - p[b]
                if (rise > 0) fluxSum += rise * (1.6 - 0.9 * b / FEATURE_BANDS)
            }
        }
        flux[frame] = (fluxSum / FEATURE_BANDS).toFloat()
        if (prevDb == null) prevDb = FloatArray(FEATURE_BANDS)
        bandDb.copyInto(prevDb!!, 0, row, row + FEATURE_BANDS)
    }

    // Normalise bands per-band against their own p95 (treble is not
    // drowned by bass), -48 dB floor, mild gamma, then attack/release
    // smoothing baked in so preview and export move identically.
    val bands = FloatArray(bandDb.size)
    val col = FloatArray(frameCount)
    val bandRef = FloatArray(FEATURE_BANDS)
    for (b in 0 until FEATURE_BANDS) {
        for (f in 0 until frameCount) col[f] = bandDb[f * FEATURE_BANDS + b]
        bandRef[b] = percentile(col, 0.95f)
    }
    val globalRef = bandRef.max()
    for (b in 0 until FEATURE_BANDS) {
        // A band whose p95 sits far below the song's loudest band (or
        // below -75 dBFS: digital silence) must stay dark instead of
        // being normalised up to full scale.
        val ref = max(bandRef[b], max(globalRef - 42f, -75f))
        val floor = ref - 48f
        var smooth = 0f
        for (f in 0 until frameCount) {
            val v = ((bandDb[f * FEATURE_BANDS + b] - floor) / 48f)
                .coerceIn(0f, 1f).pow(0.8f)
            smooth += (v - smooth) * (if (v > smooth) 0.7f else 0.25f)
            bands[f * FEATURE_BANDS + b] = smooth
        }
    }

    // Onset strength normalised by p95 flux; peak-picked onset times.
    val onsetRef = max(percentile(flux, 0.95f), 1e-6f)
    val onset = FloatArray(frameCount) { (flux[it] / onsetRef).coerceIn(0f, 1f) }
    val onsetTimes = peakPickOnsets(flux, fps)

    // Tempo: beat-grid search over the flux envelope, 40..200 BPM.
    val (bpm, confidence, firstBeat) = estimateTempo(flux, fps, duration)
    val beat = FloatArray(frameCount)
    if (bpm > 0) {
        val period = 60.0 / bpm
        var nextBeat = firstBeat
        while (nextBeat < 0) nextBeat += period
        for (f in 0 until frameCount) {
            val t = f.toDouble() / fps
            while (nextBeat + period <= t) nextBeat += period
            var dt = t - nextBeat
            if (dt < 0) dt += period // grid extends before the first beat
            // Fast rise into the beat + slow decay after: a purely causal
            // decay sampled at 50 fps loses its peak to interpolation
            // when a beat falls between table frames.
            val pulse = max(exp(-dt / 0.12), exp(-(period - dt) / 0.04))
            beat[f] = pulse.toFloat() * (0.35f + 0.65f * confidence)
        }
    }

    // Bass/mid/high slices by band centre frequency.
    fun bandRange(loHz: Double, hiHz: Double): IntRange {
        var lo = FEATURE_BANDS - 1; var hi = 0
        for (b in 0 until FEATURE_BANDS) {
            val centreHz = sqrt(edges[b] * edges[b + 1])
            if (centreHz in loHz..hiHz) { lo = min(lo, b); hi = max(hi, b) }
        }
        return if (hi >= lo) lo..hi else 0..0
    }
    fun sliceMean(range: IntRange): FloatArray {
        val out = FloatArray(frameCount)
        val n = (range.last - range.first + 1).toFloat()
        for (f in 0 until frameCount) {
            var s = 0f; val base = f * FEATURE_BANDS
            for (b in range) s += bands[base + b]
            out[f] = s / n
        }
        return out
    }

    return AudioFeatures(
        fps = fps, bandCount = FEATURE_BANDS, bands = bands, rms = rms,
        onset = onset, beat = beat,
        bass = sliceMean(bandRange(0.0, 250.0)),
        mid = sliceMean(bandRange(250.0, 4_000.0)),
        high = sliceMean(bandRange(4_000.0, Double.MAX_VALUE)),
        bpm = bpm, bpmConfidence = confidence, firstBeatSec = firstBeat,
        onsetTimes = onsetTimes, bandLowHz = lowHz, bandHighHz = highHz,
        durationSec = duration)
}

private fun percentile(values: FloatArray, q: Float): Float {
    if (values.isEmpty()) return 0f
    val sorted = values.copyOf().apply { sort() }
    val idx = (q * (sorted.size - 1)).roundToInt().coerceIn(0, sorted.size - 1)
    return sorted[idx]
}

private fun peakPickOnsets(flux: FloatArray, fps: Int): DoubleArray {
    if (flux.size < 3) return DoubleArray(0)
    val thresh = max(percentile(flux, 0.90f) * 0.55f, 1e-6f)
    val minGap = max(1, (0.12 * fps).roundToInt())
    val times = mutableListOf<Double>()
    var last = -minGap
    for (i in 1 until flux.size - 1) {
        if (flux[i] >= thresh && flux[i] >= flux[i - 1] && flux[i] > flux[i + 1] &&
            i - last >= minGap) {
            times.add(i.toDouble() / fps); last = i
        }
    }
    return times.toDoubleArray()
}

/** Beat-grid tempo estimate. For every candidate period (40..200 BPM)
 *  the best grid phase is scored by the onset flux landing on grid
 *  points minus a per-point baseline penalty: the true tempo beats
 *  its half (fewer points collect the same peaks), its double (extra
 *  points land on weak offbeats and pay the penalty) and long-lag
 *  grids that cherry-pick only downbeats, which plain autocorrelation
 *  gets wrong on kick/snare patterns. Returns (bpm, confidence, firstBeatSec);
 *  bpm 0 when no grid stands out (renderers then keep their simulated
 *  pulse instead of a wrong grid). */
private fun estimateTempo(flux: FloatArray, fps: Int, duration: Double):
        Triple<Double, Float, Double> {
    if (duration < 4.0 || flux.size < fps * 4) return Triple(0.0, 0f, 0.0)
    // Clip + sqrt-compress: a kick+snare peak must not dwarf a
    // kick-only beat, or the half-tempo grid (downbeats only) wins.
    val cap = max(percentile(flux, 0.995f), 1e-6f)
    val env = FloatArray(flux.size) { sqrt(min(flux[it], cap) / cap) }
    if (env.max() <= 1e-6f) return Triple(0.0, 0f, 0.0)
    // Max of the two nearest frames: a beat falling between table
    // frames must not lose its peak to sampling phase.
    fun envAt(pos: Double): Double {
        val i = pos.toInt().coerceIn(0, env.size - 1)
        val j = min(i + 1, env.size - 1)
        return max(env[i], env[j]).toDouble()
    }
    val baseline = 0.45
    val minLag = max(2.0, fps * 60.0 / 200.0) // 200 BPM, in frames
    val maxLag = min(flux.size / 4.0, fps * 60.0 / 40.0) // 40 BPM
    if (maxLag <= minLag) return Triple(0.0, 0f, 0.0)
    // Fractional period steps: an integer-frame period drifts off the
    // beat grid within seconds (90 BPM = 33.33 frames at 50 fps) and
    // loses to an exact-integer subharmonic.
    val step = 0.25
    val lags = mutableListOf<Double>()
    val scores = mutableListOf<Double>()
    val phases = mutableListOf<Int>()
    val counts = mutableListOf<Int>()
    var lag = minLag
    while (lag <= maxLag) {
        var lagBest = Double.NEGATIVE_INFINITY; var lagPhase = 0; var lagCount = 0
        for (phase in 0 until max(1, lag.toInt())) {
            var acc = 0.0; var count = 0; var pos = phase.toDouble()
            while (pos < env.size) { acc += envAt(pos) - baseline; count++; pos += lag }
            if (acc > lagBest) { lagBest = acc; lagPhase = phase; lagCount = count }
        }
        // Mild log-tempo prior centred on 120 BPM breaks octave ties
        // toward the musically common reading without forcing it.
        val bpmHere = fps * 60.0 / lag
        val prior = exp(-0.5 * (ln(bpmHere / 120.0) / 0.9).pow(2))
        lags.add(lag); scores.add(lagBest * (0.9 + 0.1 * prior))
        phases.add(lagPhase); counts.add(lagCount)
        lag += step
    }
    var bestIdx = -1; var bestScore = Double.NEGATIVE_INFINITY
    for (i in scores.indices) if (scores[i] > bestScore) { bestScore = scores[i]; bestIdx = i }
    if (bestIdx < 0 || bestScore <= 0) return Triple(0.0, 0f, 0.0)
    // Confidence: mean per-beat flux excess over baseline, relative to
    // the clipped peak. A real grid lands near peaks (~0.65); ambient
    // audio with no grid stays near zero.
    val perBeat = bestScore / max(1, counts[bestIdx])
    val confidence = (perBeat / 0.55).coerceIn(0.0, 1.0)
    if (confidence < 0.08) return Triple(0.0, confidence.toFloat(), 0.0)
    // Parabolic interpolation of the peak for sub-step period.
    var lagRefined = lags[bestIdx]
    if (bestIdx in 1 until scores.size - 1) {
        val a = scores[bestIdx - 1]; val b = scores[bestIdx]; val c = scores[bestIdx + 1]
        val denom = a - 2 * b + c
        if (abs(denom) > 1e-12)
            lagRefined += step * (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5)
    }
    val bpm = fps * 60.0 / lagRefined
    return Triple(bpm, confidence.toFloat(), phases[bestIdx].toDouble() / fps)
}

/** Iterative radix-2 FFT with precomputed bit-reversal and twiddles. */
private class Fft(private val n: Int) {
    private val rev = IntArray(n)
    private val cosT = FloatArray(n / 2)
    private val sinT = FloatArray(n / 2)
    init {
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits)
        for (i in 0 until n / 2) {
            val a = -2.0 * PI * i / n
            cosT[i] = cos(a).toFloat(); sinT[i] = sin(a).toFloat()
        }
    }
    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }
        var len = 2
        while (len <= n) {
            val halfLen = len / 2
            val step = n / len
            var base = 0
            while (base < n) {
                var tw = 0
                for (k in 0 until halfLen) {
                    val wr = cosT[tw]; val wi = sinT[tw]; tw += step
                    val a = base + k; val b = a + halfLen
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                base += len
            }
            len = len shl 1
        }
    }
}

// ---------------------------------------------------------------------------
// BS.1770 integrated loudness (LUFS): K-weighting (shelf + high-pass
// biquads, coefficients derived per sample rate), 400 ms blocks at 75%
// overlap, absolute gate -70 LUFS then relative gate -10 LU.
// ---------------------------------------------------------------------------

private class KWeightBiquad(
    private val b0: Double, private val b1: Double, private val b2: Double,
    private val a1: Double, private val a2: Double,
) {
    private var x1 = 0.0; private var x2 = 0.0
    private var y1 = 0.0; private var y2 = 0.0
    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }
}

private fun kWeightingFilters(sampleRate: Int): Pair<KWeightBiquad, KWeightBiquad> {
    val fs = sampleRate.toDouble()
    // Stage 1: high shelf (pre-filter).
    val f1 = 1681.974450955533; val g1 = 3.999843853973347; val q1 = 0.7071752369554196
    val k1 = tan(PI * f1 / fs)
    val vh = 10.0.pow(g1 / 20.0)
    val vb = vh.pow(0.4996667741545416)
    val a01 = 1.0 + k1 / q1 + k1 * k1
    val shelf = KWeightBiquad(
        (vh + vb * k1 / q1 + k1 * k1) / a01,
        2.0 * (k1 * k1 - vh) / a01,
        (vh - vb * k1 / q1 + k1 * k1) / a01,
        2.0 * (k1 * k1 - 1.0) / a01,
        (1.0 - k1 / q1 + k1 * k1) / a01)
    // Stage 2: high-pass (RLB weighting).
    val f2 = 38.13547087602444; val q2 = 0.5003270373238773
    val k2 = tan(PI * f2 / fs)
    val a02 = 1.0 + k2 / q2 + k2 * k2
    val hp = KWeightBiquad(1.0, -2.0, 1.0,
        2.0 * (k2 * k2 - 1.0) / a02,
        (1.0 - k2 / q2 + k2 * k2) / a02)
    return shelf to hp
}

/** Integrated loudness in LUFS, or [Double.NEGATIVE_INFINITY] for
 *  silence/empty. Channel weights: L/R/C 1.0, surrounds 1.41 (BS.1770);
 *  mono/stereo (the normal case here) are exact. */
internal fun measureIntegratedLufs(pcm: Pcm): Double {
    val sr = pcm.sampleRate.coerceAtLeast(1)
    val ch = pcm.channels.coerceAtLeast(1)
    val totalFrames = pcm.data.size / ch
    if (totalFrames == 0) return Double.NEGATIVE_INFINITY
    val weights = DoubleArray(ch) { c -> if (ch >= 5 && c >= 3) 1.41 else 1.0 }
    val filters = Array(ch) { kWeightingFilters(sr) }
    // 100 ms hop energies; a 400 ms block is 4 consecutive hops.
    val hop = max(1, sr / 10)
    val hopCount = (totalFrames + hop - 1) / hop
    val hopEnergy = DoubleArray(hopCount) // weighted mean-square sum per hop
    val floatData = pcm.floatData
    // Hot loop specialised for the normal mono/stereo cases.
    if (ch == 2) {
        val (shelfL, hpL) = filters[0]; val (shelfR, hpR) = filters[1]
        for (frame in 0 until totalFrames) {
            val base = frame * 2
            val xl = if (floatData != null) floatData[base].toDouble()
                else pcm.data[base] / 32768.0
            val xr = if (floatData != null) floatData[base + 1].toDouble()
                else pcm.data[base + 1] / 32768.0
            val yl = hpL.process(shelfL.process(xl))
            val yr = hpR.process(shelfR.process(xr))
            hopEnergy[frame / hop] += (yl * yl + yr * yr) / hop
        }
    } else if (ch == 1) {
        val (shelf, hp) = filters[0]
        for (frame in 0 until totalFrames) {
            val x = if (floatData != null) floatData[frame].toDouble()
                else pcm.data[frame] / 32768.0
            val y = hp.process(shelf.process(x))
            hopEnergy[frame / hop] += y * y / hop
        }
    } else {
        for (frame in 0 until totalFrames) {
            val base = frame * ch
            var acc = 0.0
            for (c in 0 until ch) {
                val x = if (floatData != null) floatData[base + c].toDouble()
                    else pcm.data[base + c] / 32768.0
                val (shelf, hp) = filters[c]
                val y = hp.process(shelf.process(x))
                acc += weights[c] * y * y
            }
            hopEnergy[frame / hop] += acc / hop
        }
    }
    // Block energies (mean square over 400 ms). Short clips (<400 ms)
    // fall back to one whole-clip block.
    val blocks: DoubleArray = if (hopCount >= 4) {
        DoubleArray(hopCount - 3) { i ->
            (hopEnergy[i] + hopEnergy[i + 1] + hopEnergy[i + 2] + hopEnergy[i + 3]) / 4.0
        }
    } else {
        doubleArrayOf(hopEnergy.sum() * hop / totalFrames)
    }
    fun loudnessOf(meanSquare: Double) = -0.691 + 10.0 * log10(meanSquare + 1e-12)
    val absGated = blocks.filter { loudnessOf(it) > -70.0 }
    if (absGated.isEmpty()) return Double.NEGATIVE_INFINITY
    val ungated = loudnessOf(absGated.average())
    val relGated = absGated.filter { loudnessOf(it) > ungated - 10.0 }
    if (relGated.isEmpty()) return ungated
    return loudnessOf(relGated.average())
}
