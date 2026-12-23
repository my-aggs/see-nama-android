package com.seenama.tv.player

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Fits a subtitle made for another release onto one known to be in sync. Lines start when
 * someone speaks, in any language, so with the right shift and speed most start times coincide.
 */
object SubtitleSync {
    /** [score] is the share of lines (0–1) that start together with a reference line. */
    class Match(val cues: List<Cue>, val score: Float, val offsetMs: Long, val speed: Double)

    /** Frame-rate conversions between film (23.976/24 fps) and PAL (25 fps) releases. */
    private val speeds = doubleArrayOf(1.0, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25.0 / 24, 24.0 / 25)
    private const val MAX_SHIFT_MS = 90_000L
    private const val BIN_MS = 200L
    private const val TOLERANCE_MS = 300L

    /** [cues] and [reference] must be sorted by start time and not empty. */
    fun match(cues: List<Cue>, reference: List<Cue>): Match {
        val ref = LongArray(reference.size) { reference[it].startMs }
        val starts = LongArray(cues.size) { cues[it].startMs }
        val asIs = score(starts, ref, 0)
        var best = Match(cues, asIs, 0, 1.0)
        for (speed in speeds) {
            val scaled = LongArray(starts.size) { (starts[it] * speed).roundToLong() }
            val offset = refine(scaled, ref, likelyOffset(scaled, ref))
            val s = score(scaled, ref, offset)
            // Only a clear improvement justifies touching the timing: small ones are chance hits.
            if (s > best.score + 0.03f) best = Match(cues, s, offset, speed)
        }
        if (best.score < 0.35f) return Match(cues, asIs, 0, 1.0)
        if (best.offsetMs == 0L && best.speed == 1.0) return best
        fun fix(ms: Long) = (ms * best.speed).roundToLong() + best.offsetMs
        return Match(
            cues.mapNotNull { c -> Cue(fix(c.startMs).coerceAtLeast(0), fix(c.endMs), c.text).takeIf { it.endMs > 0 } },
            best.score, best.offsetMs, best.speed,
        )
    }

    /** The most common distance between nearby lines of the two files. */
    private fun likelyOffset(starts: LongArray, ref: LongArray): Long {
        val bins = IntArray((2 * MAX_SHIFT_MS / BIN_MS).toInt() + 2)
        for (s in starts) {
            var i = lowerBound(ref, s - MAX_SHIFT_MS)
            while (i < ref.size && ref[i] <= s + MAX_SHIFT_MS) {
                bins[((ref[i] - s + MAX_SHIFT_MS) / BIN_MS).toInt()]++
                i++
            }
        }
        // Neighbouring bins are added so a peak on a boundary isn't split in two.
        val peak = (0 until bins.size - 1).maxByOrNull { bins[it] + bins[it + 1] } ?: return 0
        return (peak + 1) * BIN_MS - MAX_SHIFT_MS
    }

    /** Median remaining error of the lines that already match. */
    private fun refine(starts: LongArray, ref: LongArray, offset: Long): Long {
        val errors = starts.map { nearest(ref, it + offset) - (it + offset) }.filter { abs(it) <= TOLERANCE_MS }.sorted()
        return if (errors.isEmpty()) offset else offset + errors[errors.size / 2]
    }

    private fun score(starts: LongArray, ref: LongArray, offset: Long): Float {
        val hits = starts.count { abs(nearest(ref, it + offset) - (it + offset)) <= TOLERANCE_MS }
        return (hits.toFloat() / minOf(starts.size, ref.size)).coerceAtMost(1f)
    }

    private fun nearest(sorted: LongArray, value: Long): Long {
        val i = lowerBound(sorted, value)
        if (i == 0) return sorted[0]
        if (i == sorted.size) return sorted[i - 1]
        return if (sorted[i] - value < value - sorted[i - 1]) sorted[i] else sorted[i - 1]
    }

    private fun lowerBound(sorted: LongArray, value: Long): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < value) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
