package com.kothakeys.keyboard

import kotlin.math.abs
import kotlin.math.min

/** Bounds of the entire physical input slot, in a common coordinate system. */
internal data class TouchKey(val label: String, val x: Float, val y: Float, val width: Float, val height: Float)

internal interface KeyboardTouchPolicy {
    fun resolve(x: Float, y: Float, keys: List<TouchKey>): String?
    fun accepted(x: Float, y: Float, key: TouchKey)
}

internal class TouchLanguage(lines: Sequence<String>) {
    private val tables = mutableMapOf<String, MutableMap<String, Map<String, Int>>>()

    init {
        for (line in lines) {
            val fields = line.split('\t')
            if (fields.size != 3) continue
            val weights = fields[2].split(',').mapNotNull {
                val value = it.substringAfter('=').toIntOrNull()
                if (value == null || value !in 1..100) null else it.substringBefore('=') to value
            }.toMap()
            tables.getOrPut(fields[0]) { mutableMapOf() }[fields[1]] = weights
        }
    }

    fun after(language: String, prefix: String, startsWord: Boolean = true): Map<String, Int> {
        if (prefix.isEmpty()) return emptyMap()
        // All physical alphabet keys supported here are in the BMP, including Bangla marks.
        val table = tables[language] ?: return emptyMap()
        if (startsWord && prefix.length <= 6) table["^" + prefix.lowercase()]?.let { return it }
        val suffix = prefix.takeLast(2).lowercase()
        return table[suffix] ?: table[suffix.takeLast(1)] ?: emptyMap()
    }
}

/** Stores only per-key normalized offsets and capped sample counts, never typed strings or coordinates. */
internal class TouchCalibration {
    private data class Mean(var n: Int, var dx: Float, var dy: Float)
    private val banks = mutableMapOf<String, MutableMap<String, Mean>>()
    var dirty = 0
        private set

    fun choose(x: Float, y: Float, keys: List<TouchKey>, prior: Map<String, Int> = emptyMap(),
               layout: String? = null): String? {
        val means = banks[layout]
        var closest: String? = null
        var best = Float.POSITIVE_INFINITY
        for (key in keys) {
            if (key.width <= 0 || key.height <= 0) continue
            var dx = (x - key.x) / key.width
            var dy = (y - key.y) / key.height
            if (abs(dx) <= .30f && abs(dy) <= .30f) return key.label
            if (abs(dx) > .78f || abs(dy) > .78f) continue
            val mean = means?.get(key.label)
            if (mean != null) {
                val confidence = mean.n / (mean.n + 8f)
                dx -= mean.dx.coerceIn(-.08f, .08f) * confidence
                dy -= mean.dy.coerceIn(-.08f, .08f) * confidence
            }
            val score = dx * dx + dy * dy - .003f * (prior[key.label] ?: 0)
            if (score < best) {
                best = score
                closest = key.label
            }
        }
        return closest
    }

    fun observe(layout: String, key: TouchKey, x: Float, y: Float) {
        if (key.width <= 0 || key.height <= 0) return
        val dx = (x - key.x) / key.width
        val dy = (y - key.y) / key.height
        if (!dx.isFinite() || !dy.isFinite() || abs(dx) > .42f || abs(dy) > .42f) return
        val bank = banks.getOrPut(layout) { mutableMapOf() }
        val mean = bank.getOrPut(key.label) { Mean(0, 0f, 0f) }
        mean.n = min(48, mean.n + 1)
        mean.dx += (dx - mean.dx) / mean.n
        mean.dy += (dy - mean.dy) / mean.n
        dirty++
    }

    fun encode(): String = buildString {
        for ((layout, bank) in banks) for ((key, mean) in bank) {
            appendLine(listOf(layout, key, mean.n, mean.dx, mean.dy).joinToString("\t"))
        }
    }

    fun saved() { dirty = 0 }

    fun restore(payload: String) {
        banks.clear()
        dirty = 0
        for (row in payload.lineSequence().take(4096)) {
            val f = row.split('\t')
            if (f.size != 5 || f[0].length !in 1..72 || f[1].length !in 1..4) continue
            val n = f[2].toIntOrNull() ?: continue
            val dx = f[3].toFloatOrNull() ?: continue
            val dy = f[4].toFloatOrNull() ?: continue
            if (n in 1..48 && dx in -.42f.. .42f && dy in -.42f.. .42f)
                banks.getOrPut(f[0]) { mutableMapOf() }[f[1]] = Mean(n, dx, dy)
        }
    }
}
