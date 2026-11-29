package com.kothakeys.keyboard

import android.app.Instrumentation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import java.io.BufferedWriter
import java.io.File
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Synthetic touches injected through Android's dispatcher into KothaKey's normal practice editor. */
internal class RapidInputReplay(
    private val instrumentation: Instrumentation,
    private val field: EditText,
    private val frames: Map<Char, Rect>,
) {
    companion object {
        val words = listOf("gym", "there", "book", "letter", "minutes", "keyboard", "hello", "yuu",
            "jazz", "coffee", "queue", "hmm", "type", "noon", "abba", "rhythm")
    }

    private enum class Pattern(val recorded: Boolean = false) {
        Center, Overlap, SoloRoll, RollBeforeOverlap, RollAfterOverlap,
        RecordedYu(true), RecordedU(true), RecordedYou(true), RecordedYuOverlap(true),
    }
    private enum class Phase { Down, Move, Up }
    private data class Sample(val time: Int, val phase: Phase, val contact: Int, val x: Float, val y: Float)
    private data class Edit(val time: Long, val text: String)
    private data class Score(var words: Int = 0, var edits: Int = 0, var trials: Int = 0)

    private val pitch = abs(frames.getValue('o').exactCenterX() - frames.getValue('i').exactCenterX())

    fun run(trialsPerCell: Int, patternName: String?, captureNative: Boolean, clear: () -> Unit) {
        require(trialsPerCell in 1..64)
        val selected = patternName?.let { Pattern.valueOf(it) }
        val context = instrumentation.targetContext
        val build = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        val suffix = selected?.let { "-${it.name}" }.orEmpty()
        val file = File(context.filesDir, "rapid-input-build${build}${suffix}.tsv")
        val changes = mutableListOf<Edit>()
        val monitor = instrumentation.run {
            lateinit var watcher: android.text.TextWatcher
            runOnMainSync {
                check(field.text.isEmpty()) { "The rapid replay requires an empty synthetic field" }
                watcher = field.doAfterTextChanged { changes.add(Edit(SystemClock.uptimeMillis(), it.toString())) }
            }
            watcher
        }
        var failures = 0
        var firstFailure: String? = null
        var receiver: RapidInputWindowTrace? = null
        try {
            if (captureNative) instrumentation.runOnMainSync { receiver = RapidInputWindowTrace.attach() }
            file.bufferedWriter().use { trace ->
                trace.appendLine("build\t$build\tseed\t42719\tunits\tscreen-px,uptime-ms")
                if (captureNative) trace.appendLine(
                    "native-columns\ttrial\teventMs\treceivedMs\taction\tchangedId\tsample\tpointerId\tscreenX\tscreenY\tresampled",
                )
                frames.forEach { (key, rect) -> trace.appendLine("key\t$key\t${rect.flattenToString()}") }
                for (pattern in selected?.let { listOf(it) } ?: Pattern.entries) for (step in listOf(16, 38, 74)) {
                    val families = if (pattern.recorded) listOf("you") else listOf("you", "mixed")
                    for ((familyIndex, family) in families.withIndex()) {
                        clear()
                        val score = Score()
                        var prior = ""
                        val random = Random(42719 + pattern.ordinal * 1000 + step * 10 + familyIndex)
                        for (index in 0 until trialsPerCell) {
                            val word = if (family == "you") "you" else words[index % words.size]
                            val id = "${pattern.name}/$step/$family/$index"
                            instrumentation.runOnMainSync {
                                changes.clear()
                                receiver?.begin()
                            }
                            inject(plan(word, pattern, step, random), id, trace)
                            instrumentation.waitForIdleSync()
                            var finalText = ""
                            var samples = emptyList<Edit>()
                            var received = emptyList<String>()
                            instrumentation.runOnMainSync {
                                finalText = field.text.toString()
                                samples = changes.toList()
                                received = receiver?.end().orEmpty()
                            }
                            received.forEach { trace.appendLine("native\t$id\t$it") }
                            check(!captureNative || received.isNotEmpty()) { "No native IME-window events for $id" }
                            val expected = word + " "
                            val actual = finalText.removePrefix(prior)
                            val ordered = samples.map { it.text }.filterIndexed { i, value ->
                                value != if (i == 0) prior else samples[i - 1].text
                            }
                            val exactWord = finalText == prior + expected
                            val exactEdits = ordered == expected.indices.map { prior + expected.take(it + 1) }
                            samples.forEach { edit ->
                                trace.appendLine("editor\t$id\t${edit.time}\t${edit.text.removePrefix(prior)}")
                            }
                            trace.appendLine("trial\t$id\t$expected\t$actual\t$exactWord\t$exactEdits")
                            if (exactWord) score.words++
                            if (exactEdits) score.edits++
                            if (!exactWord || !exactEdits) {
                                failures++
                                if (firstFailure == null) firstFailure = "$id expected '$expected', observed '$actual'"
                            }
                            score.trials++
                            prior = finalText
                        }
                        val timing = if (pattern.recorded) "timeScale=$step/74" else "step=${step}ms"
                        val summary = "rapid-matrix ${pattern.name} $timing $family " +
                            "exactWords=${score.words}/${score.trials} exactEditSequences=${score.edits}/${score.trials}"
                        trace.appendLine(summary)
                        trace.flush()
                        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$summary\n") })
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                receiver?.close()
                field.removeTextChangedListener(monitor)
            }
        }
        assertEquals("First discrepancy: $firstFailure. Synthetic trace: ${file.name}", 0, failures)
    }

    private fun plan(word: String, pattern: Pattern, step: Int, random: Random): List<Sample> {
        if (pattern.recorded) return recorded(pattern, step)
        val samples = mutableListOf<Sample>()
        var lastRelease = 0
        word.forEachIndexed { index, c ->
            val rect = frames.getValue(c)
            val down = index * step
            val overlap = when (pattern) {
                Pattern.Overlap -> index % 2 == 0 && index < word.lastIndex
                Pattern.RollAfterOverlap -> index == 0
                Pattern.RollBeforeOverlap -> index == 1
                else -> false
            }
            val release = down + if (overlap) step * 19 / 10 else step * 6 / 10
            val rolling = index == 1 && pattern in listOf(Pattern.SoloRoll, Pattern.RollBeforeOverlap, Pattern.RollAfterOverlap)
            val direction = if (c in "qwaszx") 1 else -1
            val normalOffset = random.nextDouble(-0.11, 0.11).toFloat()
            val x = rect.exactCenterX() + pitch * if (rolling) direction * 0.27f else normalOffset
            val y = rect.exactCenterY() + rect.height() * random.nextDouble(-0.14, 0.14).toFloat()
            val endX = if (rolling) rect.exactCenterX() + direction * pitch * 0.94f else x
            samples += Sample(down, Phase.Down, index, x, y)
            if (rolling) samples += Sample(down + step / 3, Phase.Move, index, endX, y)
            samples += Sample(release, Phase.Up, index, endX, y)
            lastRelease = maxOf(lastRelease, release)
        }
        val space = frames.getValue(' ')
        samples += Sample(lastRelease + 5, Phase.Down, word.length, space.exactCenterX(), space.exactCenterY())
        samples += Sample(lastRelease + 18, Phase.Up, word.length, space.exactCenterX(), space.exactCenterY())
        return samples.sortedBy(Sample::time)
    }

    // Display-space observations from the supplied 576 x 1280 recording. Frame indicators
    // reveal their positions, but the OS UP timestamps and native pointer IDs are unavailable.
    // The paired Yu schedules bracket separated and overlapping contacts at the same positions.
    private fun recorded(pattern: Pattern, step: Int): List<Sample> {
        val samples = mutableListOf<Sample>()
        val rowPitch = abs(frames.getValue('a').exactCenterY() - frames.getValue('y').exactCenterY())
        fun add(key: Char, observedCenter: Int, contact: Int, up: Int, vararg coordinates: Triple<Int, Int, Int>) {
            val rect = frames.getValue(key)
            coordinates.forEachIndexed { index, (t, x, y) ->
                samples += Sample(t * step / 74, if (index == 0) Phase.Down else Phase.Move, contact,
                    rect.exactCenterX() + (x - observedCenter) * pitch / 57f,
                    rect.exactCenterY() + (y - 920.5f) * rowPitch / 81f)
            }
            samples += samples.last().copy(time = up * step / 74, phase = Phase.Up)
        }
        when (pattern) {
            Pattern.RecordedYu, Pattern.RecordedYuOverlap -> {
                val overlap = pattern == Pattern.RecordedYuOverlap
                add('y', 316, 0, if (overlap) 215 else 118,
                    Triple(0, 326, 942), Triple(67, 331, 942), Triple(100, 353, 940))
                add('o', 487, 1, if (overlap) 349 else 284,
                    Triple(200, 473, 911), Triple(233, 443, 921), Triple(267, 424, 925))
                add('u', 373, 2, 449, Triple(333, 374, 947))
            }
            Pattern.RecordedU -> {
                add('y', 316, 0, 117, Triple(0, 323, 947), Triple(33, 326, 946),
                    Triple(67, 364, 941), Triple(100, 381, 939))
                add('o', 487, 1, 284, Triple(167, 466, 926), Triple(200, 449, 929),
                    Triple(234, 422, 936), Triple(267, 417, 937))
                add('u', 373, 2, 417, Triple(300, 389, 934))
            }
            Pattern.RecordedYou -> {
                add('y', 316, 0, 67, Triple(0, 295, 940))
                add('o', 487, 1, 183, Triple(100, 503, 946), Triple(133, 494, 946), Triple(166, 465, 944))
                add('u', 373, 2, 366, Triple(266, 378, 945))
            }
            else -> error("No recorded trajectory for $pattern")
        }
        val end = samples.maxOf(Sample::time)
        val space = frames.getValue(' ')
        samples += Sample(end + 5, Phase.Down, 3, space.exactCenterX(), space.exactCenterY())
        samples += Sample(end + 18, Phase.Up, 3, space.exactCenterX(), space.exactCenterY())
        return samples.sortedBy(Sample::time)
    }

    private fun inject(samples: List<Sample>, trial: String, trace: BufferedWriter) {
        val start = SystemClock.uptimeMillis()
        val contacts = linkedMapOf<Int, Sample>()
        val ids = mutableMapOf<Int, Int>()
        var gestureStart = start
        samples.forEachIndexed { index, sample ->
            val time = start + sample.time
            SystemClock.sleep((time - SystemClock.uptimeMillis()).coerceAtLeast(0))
            if (sample.phase == Phase.Down) {
                ids[sample.contact] = (0..9).first { it !in ids.values }
                if (contacts.isEmpty()) gestureStart = time
            }
            contacts[sample.contact] = sample
            val position = contacts.keys.indexOf(sample.contact)
            val action = when (sample.phase) {
                Phase.Down -> if (contacts.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN
                Phase.Move -> MotionEvent.ACTION_MOVE
                Phase.Up -> if (contacts.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP
            }
            val actionIndex = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
                position shl MotionEvent.ACTION_POINTER_INDEX_SHIFT else 0
            val props = contacts.keys.map { key ->
                MotionEvent.PointerProperties().apply { id = ids.getValue(key); toolType = MotionEvent.TOOL_TYPE_FINGER }
            }.toTypedArray()
            val coords = contacts.values.map { point ->
                MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = 1f; size = 0.13f }
            }.toTypedArray()
            val event = MotionEvent.obtain(gestureStart, time, action or actionIndex, contacts.size, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, index == samples.lastIndex))
                trace.appendLine("inject\t$trial\t$time\t${sample.phase}\t${ids.getValue(sample.contact)}\t${sample.x}\t${sample.y}")
            } finally { event.recycle() }
            if (sample.phase == Phase.Up) {
                contacts.remove(sample.contact)
                ids.remove(sample.contact)
            }
        }
    }
}
