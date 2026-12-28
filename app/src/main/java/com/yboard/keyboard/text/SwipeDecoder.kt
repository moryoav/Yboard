package com.yboard.keyboard.text

import kotlin.math.ceil
import kotlin.math.sqrt

/** A point in keyboard-view pixels. */
data class Pt(val x: Float, val y: Float)

/** A dictionary word with frequency 1..255 (higher = more common). */
data class WordFreq(val word: String, val freq: Int) {
    /** Like LCR or ADP, but not PC or UK. The English list is full of them, and to a swipe they look like ordinary words. */
    val isRareAbbreviation: Boolean get() = freq < 110 && word.length > 1 && word.all { it.isUpperCase() }
}

/**
 * Gesture ("swipe" / "glide") typing decoder, SHARK2-style.
 *
 * Pipeline for one gesture:
 *  1. Normalise the path to key-width units, resample it to [SAMPLES] equidistant points (for shape
 *     scoring) and to a dense filter path with ~[FILTER_STEP] key-width spacing (for pruning/location).
 *  2. Start / end keys = the few keys nearest to the first / last touch point.
 *  3. For every dictionary word that starts with a start key and ends with an end key, check that its
 *     letters (consecutive repeats collapsed; characters without a letter key, e.g. ' - ׳, skipped) are visited in
 *     order: each key must have a filter-path point within [PASS_RADIUS] key widths, at or after the
 *     previous letter's match. One interior key can use [CORNER_RADIUS] to allow rounded turns.
 *  4. Survivors are scored (lower is better), roughly a Gaussian negative log-likelihood:
 *        cost = weighted rigid/warped shape + ordered location + endpoint cost + frequency prior
 *     - shape: mean SQUARED distance between corresponding points of the user path and the word's
 *       ideal path (polyline through its key centres), both resampled to [SAMPLES] equidistant points.
 *     - location: SUM over the word's (collapsed) letters of the squared distance from each key centre
 *       to the path, using the best monotonic (in-order) alignment of letters to path points. Summing
 *       (not averaging) makes an extra letter that merely lies on the path nearly free but never a
 *       bonus, so "tie" beats "tire" and "for" beats "four" unless the longer word is more frequent.
 *     All distances are in key widths.
 *
 * Optional offsets (see [FingerMap]) move the point that every letter after the first is compared with, so a
 * finger that always stops short of a key still fits it.
 *
 * Pure Kotlin, no Android dependencies. An instance keeps scratch buffers, so calls are serialised
 * (it is safe to call from several threads, but calls run one at a time).
 */
class SwipeDecoder(
    /** All candidate words whose first letter (lowercased) is [c], sorted by freq descending. */
    private val wordsStartingWith: (Char) -> List<WordFreq>,
) {
    data class Candidate(val word: String, val cost: Float, val recovered: Boolean = false)
    private var frequencyPrior = true

    // ------------------------------------------------------------------------------------------
    // Layout cache (rebuilt only when the key map changes).
    // ------------------------------------------------------------------------------------------
    private var layoutSrc: Map<Char, Pt>? = null
    private var keyCount = 0
    private var keyChars = CharArray(0) // sorted ascending, for binary search
    private var keyPxX = FloatArray(0)
    private var keyPxY = FloatArray(0)
    private var keyX = FloatArray(0) // in key-width units for the current call
    private var keyY = FloatArray(0)
    private var aimX = FloatArray(0) // where the finger goes for a letter that is not the first
    private var aimY = FloatArray(0)

    // ------------------------------------------------------------------------------------------
    // Scratch buffers, reused across calls.
    // ------------------------------------------------------------------------------------------
    private var rawX = FloatArray(128)
    private var rawY = FloatArray(128)
    private val ux = FloatArray(SAMPLES)
    private val uy = FloatArray(SAMPLES)
    private val tx = FloatArray(SAMPLES)
    private val ty = FloatArray(SAMPLES)
    private val fx = FloatArray(MAX_FILTER_POINTS)
    private val fy = FloatArray(MAX_FILTER_POINTS)
    private val dpRow = FloatArray(MAX_FILTER_POINTS)
    private val warpA = FloatArray(SAMPLES + 1)
    private val warpB = FloatArray(SAMPLES + 1)
    private val starts = Reach() // from the middle of each key, for the first letter
    private val aims = Reach() // from where the finger goes for the letters after it
    private var isStartKey = BooleanArray(0)
    private var isEndKey = BooleanArray(0)
    private var recoveryStart = IntArray(0)
    private var recoveryEnd = IntArray(0)
    private val startKeys = IntArray(MAX_END_KEYS)
    private var seq = IntArray(32)
    private var polyX = FloatArray(32)
    private var polyY = FloatArray(32)
    private var filterCount = 0

    private val matches = Shortlist()
    private val recovery = Shortlist()

    /**
     * @param path finger samples in order (may be 10–400 points, unevenly spaced).
     * @param keyCenters lowercase letter -> center of that key, for the CURRENT layout.
     * @param keyWidth typical letter-key width in px (use for all distance thresholds/normalization).
     * @return up to [limit] words, best first, in their dictionary spelling. Empty if nothing fits.
     */
    @Synchronized
    fun decode(path: List<Pt>, keyCenters: Map<Char, Pt>, keyWidth: Float, limit: Int = 4): List<String> {
        return decodeScored(path, keyCenters, keyWidth, limit, includeFrequency = true).map { it.word }
    }

    /** Geometry candidates for the local model. Frequency is disabled in the production local-model path. */
    @Synchronized
    fun decodeScored(path: List<Pt>, keyCenters: Map<Char, Pt>, keyWidth: Float, limit: Int = 24, includeFrequency: Boolean = false): List<Candidate> =
        decodeCandidates(path, keyCenters, keyWidth, limit, includeFrequency, recover = false)

    /**
     * Preserve the regular shortlist and reserve a few slots for plausible near misses.
     * [offsets] is how far from the middle of each key the finger usually goes, in key widths.
     */
    @Synchronized
    internal fun decodeForGlide(
        path: List<Pt>, keyCenters: Map<Char, Pt>, keyWidth: Float, offsets: Map<Char, Pt> = emptyMap(),
    ): List<Candidate> =
        decodeCandidates(path, keyCenters, keyWidth, limit = 24, includeFrequency = false, recover = true, offsets)

    private fun decodeCandidates(
        path: List<Pt>, keyCenters: Map<Char, Pt>, keyWidth: Float,
        limit: Int, includeFrequency: Boolean, recover: Boolean, offsets: Map<Char, Pt> = emptyMap(),
    ): List<Candidate> {
        frequencyPrior = includeFrequency
        if (limit <= 0 || path.isEmpty() || keyCenters.isEmpty()) return emptyList()
        if (!(keyWidth > 0f) || keyWidth.isInfinite()) return emptyList()
        setLayout(keyCenters)
        val k = keyCount
        if (k == 0) return emptyList()
        val inv = 1f / keyWidth
        for (i in 0 until k) {
            keyX[i] = keyPxX[i] * inv
            keyY[i] = keyPxY[i] * inv
            val offset = offsets[keyChars[i]]
            aimX[i] = keyX[i] + (offset?.x ?: 0f)
            aimY[i] = keyY[i] + (offset?.y ?: 0f)
        }

        // 1. Copy the path in key-width units, dropping invalid and repeated samples.
        if (rawX.size < path.size) {
            rawX = FloatArray(path.size)
            rawY = FloatArray(path.size)
        }
        var n = 0
        for (p in path) {
            if (p.x.isNaN() || p.y.isNaN() || p.x.isInfinite() || p.y.isInfinite()) continue
            val x = p.x * inv
            val y = p.y * inv
            if (n > 0 && x == rawX[n - 1] && y == rawY[n - 1]) continue
            rawX[n] = x
            rawY[n] = y
            n++
        }
        if (n == 0) return emptyList()

        val length = polylineLength(rawX, rawY, n)
        resample(rawX, rawY, n, length, SAMPLES, ux, uy)
        val f = (ceil(length / FILTER_STEP).toInt() + 1).coerceIn(2, MAX_FILTER_POINTS)
        filterCount = f
        resample(rawX, rawY, n, length, f, fx, fy)

        // 2. Distances from every key to every filter point + "next near point" table.
        starts.fill(keyX, keyY)
        aims.fill(aimX, aimY)

        // 3. Start and end keys.
        isStartKey.fill(false)
        isEndKey.fill(false)
        val nStart = nearestKeys(rawX[0], rawY[0], keyX, keyY, startKeys)
        for (i in 0 until nStart) isStartKey[startKeys[i]] = true
        val endKeys = IntArray(MAX_END_KEYS)
        val nEnd = nearestKeys(rawX[n - 1], rawY[n - 1], aimX, aimY, endKeys)
        for (i in 0 until nEnd) isEndKey[endKeys[i]] = true

        // 4. Candidates.
        matches.reset(limit)
        val sources = if (recover) arrayOfNulls<List<WordFreq>>(k) else null
        for (s in 0 until nStart) {
            val key = startKeys[s]
            val words = wordsStartingWith(keyChars[key])
            sources?.set(key, words)
            for (wf in words) consider(wf, recover = false)
        }
        val recoverNeeded = recover && length > 0f && matches.bestCost > CLEAR_MATCH_COST
        val normal = matches.take()
        if (!recoverNeeded) return normal

        val edge = (EDGE_WINDOW * (f - 1) / length).toInt().coerceAtMost((f - 1) / 2)
        findRecoveryKeys(edge, n)
        recovery.reset(RECOVERY_LIMIT)
        for (key in 0 until k) {
            if (recoveryStart[key] == f) continue
            val words = sources?.get(key) ?: wordsStartingWith(keyChars[key])
            for (wf in words) consider(wf, recover = true, trustStart = normal.isEmpty())
        }
        return normal + recovery.take(recovered = true)
    }

    /** How close the filter path comes to each key. */
    private inner class Reach {
        var dist2 = FloatArray(0) // [key * filterCount + i] squared distance key -> filter point
        var next = IntArray(0) // [key * (filterCount + 1) + i] first j >= i with the key near point j
        var relaxedNext = IntArray(0)

        fun fill(xs: FloatArray, ys: FloatArray) {
            val k = keyCount
            val f = filterCount
            if (dist2.size < k * f) dist2 = FloatArray(k * f)
            if (next.size < k * (f + 1)) next = IntArray(k * (f + 1))
            if (relaxedNext.size < k * (f + 1)) relaxedNext = IntArray(k * (f + 1))
            val r2 = PASS_RADIUS * PASS_RADIUS
            val cornerRadius2 = CORNER_RADIUS * CORNER_RADIUS
            for (key in 0 until k) {
                val db = key * f
                val nb = key * (f + 1)
                var near = f
                next[nb + f] = f
                var relaxedNear = f
                relaxedNext[nb + f] = f
                for (i in f - 1 downTo 0) {
                    val dx = fx[i] - xs[key]
                    val dy = fy[i] - ys[key]
                    val d2 = dx * dx + dy * dy
                    dist2[db + i] = d2
                    if (d2 <= r2) near = i
                    next[nb + i] = near
                    if (d2 <= cornerRadius2) relaxedNear = i
                    relaxedNext[nb + i] = relaxedNear
                }
            }
        }
    }

    private fun findRecoveryKeys(edge: Int, pointCount: Int) {
        val end = filterCount
        val late = end - 1 - edge
        val radius2 = RECOVERY_END_RADIUS * RECOVERY_END_RADIUS
        val maxEdgeDist2 = MAX_EDGE_DISTANCE * MAX_EDGE_DISTANCE
        val last = pointCount - 1
        for (key in 0 until keyCount) {
            val base = key * end
            val sx = rawX[0] - keyX[key]
            val sy = rawY[0] - keyY[key]
            val ex = rawX[last] - aimX[key]
            val ey = rawY[last] - aimY[key]
            recoveryStart[key] = end
            recoveryEnd[key] = -1
            if (sx * sx + sy * sy <= maxEdgeDist2) {
                for (point in 0..edge) {
                    if (starts.dist2[base + point] <= radius2) {
                        recoveryStart[key] = point
                        break
                    }
                }
            }
            if (ex * ex + ey * ey <= maxEdgeDist2) {
                for (point in end - 1 downTo late) {
                    if (aims.dist2[base + point] <= radius2) {
                        recoveryEnd[key] = point
                        break
                    }
                }
            }
        }
    }

    private fun consider(wf: WordFreq, recover: Boolean, trustStart: Boolean = false) {
        val word = wf.word
        val len = word.length
        if (len < 2) return

        // Cheap end-key check first: last character that is on the keyboard.
        var lastKey = -1
        var i = len - 1
        while (i >= 0) {
            val kk = keyIndexOf(word[i].lowercaseChar())
            if (kk >= 0) {
                lastKey = kk
                break
            }
            i--
        }
        if (lastKey < 0 || (!isEndKey[lastKey] && !(recover && recoveryEnd[lastKey] >= 0))) return

        // Key sequence with consecutive repeats collapsed.
        if (seq.size < len) seq = IntArray(len)
        var m = 0
        var letters = 0
        var prev = -1
        for (c in word) {
            val kk = keyIndexOf(c.lowercaseChar())
            if (kk < 0) continue
            letters++
            if (kk != prev) {
                seq[m++] = kk
                prev = kk
            }
        }
        if (letters < 2) return
        val firstKey = seq[0]
        val strictEnds = isStartKey[firstKey] && isEndKey[lastKey]
        val normal = strictEnds && passesKeys(m)
        if (recover) {
            if (normal || !passesRecovery(m, firstKey, lastKey, strictEnds)) return
        } else if (!normal) return
        val shortlist = if (recover) recovery else matches
        // With only recovered matches, the deliberate initial contact is stronger evidence than lift.
        val startPenalty = if (trustStart && !isStartKey[firstKey]) RECOVERED_START_PENALTY else 0f
        val recoveryPenalty = if (recover) RECOVERY_PENALTY + startPenalty else 0f

        // Frequency prior, used to prune before the expensive channels.
        val freq = wf.freq.coerceIn(1, 255)
        // AOSP's byte is already a compressed frequency score. Taking its logarithm again
        // erased useful differences between common words and rare lookalikes.
        val frequencyCost = W_FREQ * (255f - freq) / 32f
        val prior = recoveryPenalty + if (frequencyPrior) frequencyCost else 0f
        // Give common words room in the small recovery list. The contextual rank still gets the shape cost.
        val selectionPenalty = if (recover) frequencyCost else 0f
        if (prior + selectionPenalty >= shortlist.cutoff) return

        // Shape channel.
        if (polyX.size < m) {
            polyX = FloatArray(m)
            polyY = FloatArray(m)
        }
        for (j in 0 until m) {
            polyX[j] = if (j == 0) keyX[seq[j]] else aimX[seq[j]]
            polyY[j] = if (j == 0) keyY[seq[j]] else aimY[seq[j]]
        }
        val idealLength = polylineLength(polyX, polyY, m)
        resample(polyX, polyY, m, idealLength, SAMPLES, tx, ty)
        var s = 0f
        for (p in 0 until SAMPLES) {
            val dx = ux[p] - tx[p]
            val dy = uy[p] - ty[p]
            s += dx * dx + dy * dy
        }
        val shape = s / SAMPLES
        if (shape > MAX_SHAPE) return
        // A narrow dynamic alignment tolerates rounded corners and unevenly shortened segments.
        // Keep the rigid channel too: a different detour must not collapse to the same word.
        var cost = prior + W_SHAPE * (0.35f * shape + 0.65f * warpedShape())
        val startDx = ux[0] - tx[0]
        val startDy = uy[0] - ty[0]
        val endDx = ux[SAMPLES - 1] - tx[SAMPLES - 1]
        val endDy = uy[SAMPLES - 1] - ty[SAMPLES - 1]
        cost += 0.35f * (startDx * startDx + startDy * startDy + endDx * endDx + endDy * endDy)
        if (cost + selectionPenalty >= shortlist.cutoff) return

        // Location channel.
        cost += W_LOC * orderedLocation(m, filterCount)
        shortlist.offer(word, cost, cost + selectionPenalty)
    }

    private fun passesKeys(length: Int): Boolean {
        val end = filterCount
        val stride = end + 1
        var strict = 0
        var withRoundedCorner = end
        for (i in 0 until length) {
            val offset = seq[i] * stride
            val reach = if (i == 0) starts else aims
            withRoundedCorner = reach.next[offset + withRoundedCorner]
            // Permit one clipped interior corner. Endpoints and other letters still use the normal radius.
            if (i > 0 && i < length - 1) {
                withRoundedCorner = minOf(withRoundedCorner, reach.relaxedNext[offset + strict])
            }
            strict = reach.next[offset + strict]
            if (strict == end && withRoundedCorner == end) return false
        }
        return true
    }

    private fun passesRecovery(length: Int, firstKey: Int, lastKey: Int, strictEnds: Boolean): Boolean {
        val end = filterCount
        val stride = end + 1
        val last = recoveryEnd[lastKey]
        var strict = recoveryStart[firstKey]
        if (strict > last) return false
        var oneCorner = end
        var twoCorners = end
        for (i in 1 until length - 1) {
            val offset = seq[i] * stride
            // With two good endpoints, a longer word can survive a second clipped interior turn.
            if (strictEnds) twoCorners = minOf(aims.next[offset + twoCorners], aims.relaxedNext[offset + oneCorner])
            oneCorner = minOf(aims.next[offset + oneCorner], aims.relaxedNext[offset + strict])
            strict = aims.next[offset + strict]
            if (minOf(strict, oneCorner, twoCorners) > last) return false
        }
        return minOf(strict, oneCorner, twoCorners) <= last
    }

    private fun warpedShape(): Float {
        var prev = warpA
        var row = warpB
        prev.fill(Float.POSITIVE_INFINITY)
        prev[0] = 0f
        for (i in 1..SAMPLES) {
            row.fill(Float.POSITIVE_INFINITY)
            for (j in maxOf(1, i - 12)..minOf(SAMPLES, i + 12)) {
                val dx = ux[i - 1] - tx[j - 1]
                val dy = uy[i - 1] - ty[j - 1]
                row[j] = dx * dx + dy * dy + minOf(prev[j - 1], prev[j], row[j - 1])
            }
            val swap = prev; prev = row; row = swap
        }
        return prev[SAMPLES] / SAMPLES
    }

    /**
     * Minimal sum of squared key-to-path distances over monotonic (in-order) alignments of the word's
     * keys to the filter path. O(m * f) dynamic programme with a running prefix minimum.
     */
    private fun orderedLocation(m: Int, f: Int): Float {
        val row = dpRow
        val b0 = seq[0] * f
        for (i in 0 until f) row[i] = maxOf(0f, starts.dist2[b0 + i] - 0.16f)
        for (j in 1 until m) {
            val b = seq[j] * f
            var run = Float.MAX_VALUE
            for (i in 0 until f) {
                val prev = row[i]
                if (prev < run) run = prev
                // Small touch noise is not evidence against an extra collinear letter.
                // E.g. automation and automaton share the same ideal path; use frequency.
                row[i] = maxOf(0f, aims.dist2[b + i] - 0.16f) + run
            }
        }
        var best = Float.MAX_VALUE
        for (i in 0 until f) if (row[i] < best) best = row[i]
        return best
    }

    // ------------------------------------------------------------------------------------------
    // Top-k bookkeeping.
    // ------------------------------------------------------------------------------------------

    private class Shortlist {
        private var costs = FloatArray(0)
        private var priorities = FloatArray(0)
        private var words = arrayOfNulls<String>(0)
        private var count = 0
        private var limit = 0
        val bestCost get() = if (count == 0) Float.POSITIVE_INFINITY else costs[0]
        val cutoff get() = if (count == limit) priorities[count - 1] else Float.POSITIVE_INFINITY

        fun reset(limit: Int) {
            if (costs.size < limit) {
                costs = FloatArray(limit)
                priorities = FloatArray(limit)
                words = arrayOfNulls(limit)
            }
            count = 0
            this.limit = limit
        }

        fun offer(word: String, cost: Float, priority: Float) {
            if (priority >= cutoff) return
            for (i in 0 until count) {
                if (words[i] == word) {
                    if (priority >= priorities[i]) return
                    // Remove the worse duplicate, then insert normally.
                    costs.copyInto(costs, i, i + 1, count)
                    priorities.copyInto(priorities, i, i + 1, count)
                    words.copyInto(words, i, i + 1, count)
                    count--
                    words[count] = null
                    break
                }
            }
            var pos = if (count < limit) count else count - 1
            while (pos > 0 && priorities[pos - 1] > priority) {
                costs[pos] = costs[pos - 1]
                priorities[pos] = priorities[pos - 1]
                words[pos] = words[pos - 1]
                pos--
            }
            costs[pos] = cost
            priorities[pos] = priority
            words[pos] = word
            if (count < limit) count++
        }

        fun take(recovered: Boolean = false): List<Candidate> {
            val result = List(count) { Candidate(checkNotNull(words[it]), costs[it], recovered) }
            words.fill(null, 0, count)
            return result
        }
    }

    // ------------------------------------------------------------------------------------------
    // Layout helpers.
    // ------------------------------------------------------------------------------------------

    private fun setLayout(centers: Map<Char, Pt>) {
        if (centers == layoutSrc) return
        // Only letter keys take part: punctuation keys (' , . -) that happen to be on the layout are
        // ignored, so they never become start/end keys and "don't" decodes from d-o-n-t.
        val entries = centers.entries
            .filter { it.key.isLetter() }
            .filter { !it.value.x.isNaN() && !it.value.y.isNaN() && !it.value.x.isInfinite() && !it.value.y.isInfinite() }
            .map { it.key.lowercaseChar() to it.value }
            .distinctBy { it.first }
            .sortedBy { it.first }
        keyCount = entries.size
        keyChars = CharArray(keyCount) { entries[it].first }
        keyPxX = FloatArray(keyCount) { entries[it].second.x }
        keyPxY = FloatArray(keyCount) { entries[it].second.y }
        keyX = FloatArray(keyCount)
        keyY = FloatArray(keyCount)
        aimX = FloatArray(keyCount)
        aimY = FloatArray(keyCount)
        isStartKey = BooleanArray(keyCount)
        isEndKey = BooleanArray(keyCount)
        recoveryStart = IntArray(keyCount)
        recoveryEnd = IntArray(keyCount)
        layoutSrc = HashMap(centers)
    }

    private fun keyIndexOf(c: Char): Int {
        var lo = 0
        var hi = keyCount - 1
        val chars = keyChars
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = chars[mid]
            when {
                v < c -> lo = mid + 1
                v > c -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    /**
     * Fills [out] with up to [MAX_END_KEYS] keys within [END_RADIUS] of (x, y), nearest first,
     * but always with the nearest [MIN_END_KEYS]. Returns the count.
     */
    private fun nearestKeys(x: Float, y: Float, xs: FloatArray, ys: FloatArray, out: IntArray): Int {
        val k = keyCount
        val d = FloatArray(k)
        for (i in 0 until k) {
            val dx = xs[i] - x
            val dy = ys[i] - y
            d[i] = sqrt(dx * dx + dy * dy)
        }
        var count = 0
        for (idx in (0 until k).sortedBy { d[it] }) {
            if (count == out.size || (count >= MIN_END_KEYS && d[idx] > END_RADIUS)) break
            out[count++] = idx
        }
        return count
    }

    companion object {
        /** Points per resampled path for the shape channel. */
        const val SAMPLES = 64

        /** Max distance (key widths) from the first/last touch to a start/end key. */
        const val END_RADIUS = 1.35f

        /** Max number of start (or end) keys considered. */
        const val MAX_END_KEYS = 6

        /** This many nearest keys are used even if they are not within [END_RADIUS]. */
        const val MIN_END_KEYS = 2

        /** A letter "was passed" if the path comes within this many key widths of its centre. */
        const val PASS_RADIUS = 1.2f
        private const val CORNER_RADIUS = 1.6f
        private const val EDGE_WINDOW = 1.8f
        private const val RECOVERY_END_RADIUS = 1.8f
        private const val MAX_EDGE_DISTANCE = 2.0f
        private const val CLEAR_MATCH_COST = 0.75f
        private const val RECOVERY_PENALTY = 0.55f
        private const val RECOVERED_START_PENALTY = 0.65f
        private const val RECOVERY_LIMIT = 4

        /** Spacing (key widths) of the dense filter path. */
        const val FILTER_STEP = 0.2f
        const val MAX_FILTER_POINTS = 512

        /** Candidates whose mean squared shape deviation exceeds this (key widths²) are rejected. */
        const val MAX_SHAPE = 9.0f

        /** Weight of the shape channel (mean squared deviation from the ideal path). */
        const val W_SHAPE = 2.0f

        /** Weight of the location channel (sum of squared key-to-path distances). */
        const val W_LOC = 0.5f

        /** Weight of the compressed dictionary frequency prior (255 - freq) / 32. */
        const val W_FREQ = 0.2f

        private fun polylineLength(xs: FloatArray, ys: FloatArray, n: Int): Float {
            var total = 0f
            for (i in 1 until n) {
                val dx = xs[i] - xs[i - 1]
                val dy = ys[i] - ys[i - 1]
                total += sqrt(dx * dx + dy * dy)
            }
            return total
        }

        /** Resamples the polyline (srcX, srcY, srcN) of length [total] to [n] equidistant points. */
        private fun resample(
            srcX: FloatArray, srcY: FloatArray, srcN: Int, total: Float,
            n: Int, outX: FloatArray, outY: FloatArray,
        ) {
            if (srcN == 1 || total <= 1e-6f) {
                outX.fill(srcX[0], 0, n)
                outY.fill(srcY[0], 0, n)
                return
            }
            val step = total / (n - 1)
            outX[0] = srcX[0]
            outY[0] = srcY[0]
            var seg = 1
            var acc = 0f // path length at srcN[seg - 1]
            var segLen = dist(srcX, srcY, 0, 1)
            for (k in 1 until n - 1) {
                val target = k * step
                while (seg < srcN - 1 && acc + segLen < target) {
                    acc += segLen
                    seg++
                    segLen = dist(srcX, srcY, seg - 1, seg)
                }
                val t = if (segLen > 0f) ((target - acc) / segLen).coerceIn(0f, 1f) else 0f
                outX[k] = srcX[seg - 1] + (srcX[seg] - srcX[seg - 1]) * t
                outY[k] = srcY[seg - 1] + (srcY[seg] - srcY[seg - 1]) * t
            }
            outX[n - 1] = srcX[srcN - 1]
            outY[n - 1] = srcY[srcN - 1]
        }

        private fun dist(xs: FloatArray, ys: FloatArray, a: Int, b: Int): Float {
            val dx = xs[b] - xs[a]
            val dy = ys[b] - ys[a]
            return sqrt(dx * dx + dy * dy)
        }
    }
}
