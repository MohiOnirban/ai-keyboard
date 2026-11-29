package com.kothakeys.keyboard

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/** Coordinates in letter-key pitches. Q is (0,0), A is (0.5,1), Z is (1.5,2). */
internal data class GlidePoint(val x: Double, val y: Double)

internal class GlideDecoder(vocabulary: Map<String, Int>) {
    private data class Template(val word: String, val length: Double, val shape: ByteArray, val prior: Double)
    private data class Match(val word: String, val cost: Double, val error: Double)
    private val groups = HashMap<Pair<Char, Char>, MutableList<Template>>()

    init {
        for ((word, frequency) in vocabulary) {
            if (word.length !in 2..24 || frequency <= 0 || word.any { it !in centers }) continue
            val path = word.map { centers.getValue(it) }
            val length = length(path)
            if (length < 0.75) continue
            val coords = resample(path, length)
            val template = Template(word, length, ByteArray(coords.size) { (coords[it] * 20).roundToInt().toByte() },
                ln(frequency + 1.0).coerceAtMost(16.0))
            groups.getOrPut(word.first() to word.last()) { mutableListOf() }.add(template)
        }
    }

    fun candidates(points: List<GlidePoint>, contextual: List<String> = emptyList()): List<String> {
        if (points.size !in 3..512 || points.any { !it.x.isFinite() || !it.y.isFinite() }) return emptyList()
        val length = length(points)
        if (length !in 0.85..120.0) return emptyList()
        val observed = resample(points, length)
        val alignedCosts = if (length >= MIN_ALIGNMENT_LENGTH) DoubleArray(SAMPLES * SAMPLES) else null
        fun endpoints(p: GlidePoint) = centers.filterValues { distance(it, p) <= 0.98 }.keys
        val preferred = contextual.map(String::lowercase)
        val best = mutableListOf<Match>()
        for (start in endpoints(points.first())) for (end in endpoints(points.last())) {
            for (template in groups[start to end].orEmpty()) {
                val ratio = length / template.length
                if (ratio !in 0.48..2.05) continue
                var squared = 0.0
                for (i in observed.indices) {
                    val delta = observed[i] - (template.shape[i].toInt() and 255) / 20.0
                    squared += delta * delta
                }
                val pointError = squared / SAMPLES
                if (pointError > 0.92) continue
                // Rounding turns changes where equal-distance samples fall on the rest of a long path.
                val error = if (alignedCosts != null && template.length >= MIN_ALIGNMENT_LENGTH && pointError > 0.10) {
                    minOf(pointError, alignedError(observed, template.shape, alignedCosts) + 0.025)
                } else pointError
                val index = preferred.indexOf(template.word)
                val context = if (index in 0..2) 0.08 - index * 0.02 else 0.0
                val cost = error + 0.24 * abs(ln(ratio)) - 0.012 * template.prior - context
                val insertion = best.indexOfFirst { cost < it.cost || cost == it.cost && template.word < it.word }
                if (insertion >= 0) best.add(insertion, Match(template.word, cost, error))
                else if (best.size < 3) best.add(Match(template.word, cost, error))
                if (best.size > 3) best.removeAt(3)
            }
        }
        val first = best.firstOrNull() ?: return emptyList()
        if (first.error > 0.55 || first.error > 0.32 && best.size > 1 && best[1].cost - first.cost < 0.07) return emptyList()
        return best.map(Match::word)
    }

    private companion object {
        const val SAMPLES = 24
        const val MIN_ALIGNMENT_LENGTH = 10.0
        const val ALIGNMENT_RADIUS = 3
        const val ALIGNMENT_GAP_COST = 0.24
        val centers = buildMap {
            for ((y, row) in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").withIndex()) {
                val inset = (10 - row.length) / 2.0
                for ((x, letter) in row.withIndex()) put(letter, GlidePoint(x + inset, y.toDouble()))
            }
        }
        fun distance(a: GlidePoint, b: GlidePoint) = hypot(a.x - b.x, a.y - b.y)
        fun length(points: List<GlidePoint>): Double {
            var length = 0.0
            for (i in 1 until points.size) length += distance(points[i - 1], points[i])
            return length
        }
        fun alignedError(observed: DoubleArray, shape: ByteArray, costs: DoubleArray): Double {
            for (i in 0 until SAMPLES) {
                val x = observed[2 * i]
                val y = observed[2 * i + 1]
                for (j in maxOf(0, i - ALIGNMENT_RADIUS)..minOf(SAMPLES - 1, i + ALIGNMENT_RADIUS)) {
                    val dx = x - (shape[2 * j].toInt() and 255) / 20.0
                    val dy = y - (shape[2 * j + 1].toInt() and 255) / 20.0
                    val offset = i * SAMPLES + j
                    val squared = dx * dx + dy * dy
                    if (i == 0 && j == 0) {
                        costs[offset] = squared
                        continue
                    }
                    // Keep the alignment in order and charge for matching either sample twice.
                    val diagonal = if (i > 0 && j > 0) costs[offset - SAMPLES - 1] else Double.POSITIVE_INFINITY
                    val previousObserved = if (i > 0 && j < i + ALIGNMENT_RADIUS) {
                        costs[offset - SAMPLES] + ALIGNMENT_GAP_COST
                    } else Double.POSITIVE_INFINITY
                    val previousTemplate = if (j > 0 && i < j + ALIGNMENT_RADIUS) {
                        costs[offset - 1] + ALIGNMENT_GAP_COST
                    } else Double.POSITIVE_INFINITY
                    costs[offset] = squared + minOf(diagonal, previousObserved, previousTemplate)
                }
            }
            return costs.last() / SAMPLES
        }
        fun resample(points: List<GlidePoint>, total: Double): DoubleArray {
            val result = DoubleArray(SAMPLES * 2)
            var i = 1
            var start = 0.0
            var span = distance(points[0], points[1])
            for (sample in 0 until SAMPLES) {
                val at = sample * total / (SAMPLES - 1)
                while (i < points.lastIndex && start + span < at) {
                    start += span
                    i++
                    span = distance(points[i - 1], points[i])
                }
                val t = if (span == 0.0) 0.0 else ((at - start) / span).coerceIn(0.0, 1.0)
                val a = points[i - 1]
                val b = points[i]
                result[2 * sample] = a.x + t * (b.x - a.x)
                result[2 * sample + 1] = a.y + t * (b.y - a.y)
            }
            return result
        }
    }
}
