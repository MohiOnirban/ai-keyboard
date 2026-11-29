package com.kothakeys.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdaptiveTouchTest {
    private val g = TouchKey("g", 0f, 0f, 100f, 100f)
    private val h = g.copy(label = "h", x = 100f)
    private val latin = listOf(g, h)
    private val layout = "latin/1/200"

    @Test fun languagePriorCanBreakAnAmbiguousBoundaryButCannotReachBeyondNeighborKeys() {
        val model = TouchCalibration()
        val prior = mapOf("h" to 100)

        assertEquals("g", model.choose(48f, 0f, latin))
        assertEquals("h", model.choose(48f, 0f, latin, prior))
        assertEquals("g", model.choose(20f, 40f, latin, prior))
        assertNull(model.choose(-80f, 0f, latin, mapOf("g" to 100)))
        assertNull(model.choose(50f, 80f, latin, prior))
    }

    @Test fun shippedEnglishPriorAfterInitialTResolvesBoundaryToHAndKeepsGCenter() {
        val resource = generateSequence(File(".").canonicalFile) { it.parentFile }
            .map { File(it, "shared/touch-language.tsv") }.first(File::isFile)
        val language = resource.useLines { TouchLanguage(it) }
        val model = TouchCalibration()
        val afterT = language.after("en", "T")

        assertEquals("g", model.choose(45f, 0f, latin))
        assertEquals("h", model.choose(45f, 0f, latin, afterT))
        assertEquals("g", model.choose(0f, 0f, latin, afterT))
        assertEquals("g", model.choose(45f, 0f, latin, language.after("en", "QXT")))
    }

    @Test fun longPriorsRequireAnExactWordStartAndAtMostSixScalars() {
        val model = TouchLanguage(sequenceOf(
            "banglish\t^bhalob\ta=62",
            "banglish\t^xbhalob\tz=99",
            "banglish\tob\te=35",
            "bn\t^অপেক্ষ\tা=94",
            "bn\t্ষ\tর=12",
        ))
        assertEquals(mapOf("a" to 62), model.after("banglish", "BHALOB"))
        for (prefix in listOf("xbhalob", "alob")) {
            assertEquals(mapOf("e" to 35), model.after("banglish", prefix))
        }
        assertEquals(mapOf("e" to 35), model.after("banglish", "bhalob", startsWord = false))
        assertEquals(mapOf("া" to 94), model.after("bn", "অপেক্ষ"))
        assertEquals(mapOf("র" to 12), model.after("bn", "অপেক্ষ", startsWord = false))
    }

    @Test fun centeredCombiningKeysRetainTheirPhysicalTargetsWithStrongPriorsAndCalibration() {
        val mark = g.copy(label = "\u09bf")
        val consonant = h.copy(label = "\u09a1\u09bc")
        val keys = listOf(consonant, mark)
        val banglaLayout = "bn-false/1/200"
        val shiftedLayout = "bn-true/1/200"
        val model = TouchCalibration()
        repeat(48) {
            model.observe(banglaLayout, consonant, 60f, 0f)
            model.observe(shiftedLayout, mark, 40f, 0f)
        }

        assertEquals(mark.label, model.choose(30f, 0f, keys, mapOf(consonant.label to 100), banglaLayout))
        assertEquals(consonant.label, model.choose(70f, 0f, keys, mapOf(mark.label to 100), shiftedLayout))
    }

    @Test fun learnedBiasRoundTripsWithinOneLayoutAndClearsOnReset() {
        val model = TouchCalibration()
        repeat(60) { model.observe(layout, g, 40f, 0f) }
        assertEquals(60, model.dirty)

        val saved = model.encode()
        val fields = saved.trimEnd().split('\t')
        assertEquals(listOf(layout, "g", "48"), fields.take(3))
        assertEquals(5, fields.size)
        assertEquals(.4f, fields[3].toFloat(), .001f)
        assertEquals(0f, fields[4].toFloat(), .001f)

        model.saved()
        assertEquals(0, model.dirty)
        val restored = TouchCalibration()
        restored.restore(saved)
        assertEquals(0, restored.dirty)
        assertEquals("g", restored.choose(52f, 0f, latin, layout = layout))
        assertEquals("h", restored.choose(55f, 0f, latin, layout = layout))
        assertEquals("h", restored.choose(52f, 0f, latin, layout = "latin/2/200"))
        assertEquals("h", restored.choose(52f, 0f, latin))

        restored.restore("")
        assertEquals("", restored.encode())
        assertEquals("h", restored.choose(52f, 0f, latin, layout = layout))
    }

    @Test fun invalidSamplesAndPersistedRowsCannotShiftAKey() {
        val model = TouchCalibration()
        model.observe(layout, g, 43f, 0f)
        model.observe(layout, g, Float.NaN, 0f)
        model.observe(layout, g, 0f, Float.POSITIVE_INFINITY)
        model.observe(layout, g.copy(width = 0f), 0f, 0f)
        assertEquals(0, model.dirty)
        assertEquals("", model.encode())
        assertNull(model.choose(0f, 0f, listOf(g.copy(height = 0f))))
        assertNull(model.choose(Float.NaN, 0f, latin))

        model.restore(listOf(
            "$layout\tg\t49\t0.40\t0",
            "$layout\tg\t32\t0.43\t0",
            "$layout\tg\t48\tNaN\t0",
            "$layout\tg\t48\t0.40\tInfinity",
            "$layout\tg\tbad\t0.40\t0",
            "$layout\tg\t48\t0.40",
        ).joinToString("\n"))
        assertEquals("", model.encode())
        assertEquals("h", model.choose(52f, 0f, latin, layout = layout))
    }

    @Test fun languageSuffixesAreBoundedAndKeepBanglaMarksIntact() {
        val language = TouchLanguage(sequenceOf(
            "en\ty\to=65,a=18,b=101,c=0,d=bad",
            "en\tgy\tm=89",
            "banglish\tgy\te=71",
            "bn\t\u0995\u09bf\t\u09cd=49,\u0982=17",
            "bn\t\u09bf\t\u0995=32",
            "malformed",
        ))
        assertEquals(mapOf("m" to 89), language.after("en", "AGY"))
        assertEquals(mapOf("o" to 65, "a" to 18), language.after("en", "BY"))
        assertEquals(mapOf("e" to 71), language.after("banglish", "gy"))
        assertEquals(mapOf("\u09cd" to 49, "\u0982" to 17), language.after("bn", "\u0985\u0995\u09bf"))
        assertEquals(mapOf("\u0995" to 32), language.after("bn", "\u0997\u09bf"))
        assertEquals(emptyMap<String, Int>(), language.after("bn", ""))
        assertEquals(emptyMap<String, Int>(), language.after("unsupported", "gy"))
    }
}
