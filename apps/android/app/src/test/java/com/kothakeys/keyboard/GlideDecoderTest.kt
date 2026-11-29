package com.kothakeys.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideDecoderTest {
    @Test fun recognizesKeyboardWithRoundedTurnsAndOffsetTouches() {
        val rounded = listOf(
            GlidePoint(7.64, 1.23), GlidePoint(2.11, 0.35), GlidePoint(4.66, 0.29),
            GlidePoint(5.32, 1.91), GlidePoint(7.37, 0.22), GlidePoint(0.96, 1.10),
            GlidePoint(2.80, 0.36), GlidePoint(2.83, 0.74),
        )
        assertEquals("keyboard", decoder.candidates(rounded).firstOrNull())
    }

    @Test fun recognizesKeyboardOnKeyCenters() {
        val exact = listOf(
            GlidePoint(7.5, 1.0), GlidePoint(2.0, 0.0), GlidePoint(5.0, 0.0),
            GlidePoint(5.5, 2.0), GlidePoint(8.0, 0.0), GlidePoint(0.5, 1.0),
            GlidePoint(3.0, 0.0), GlidePoint(2.5, 1.0),
        )
        assertEquals("keyboard", decoder.candidates(exact).firstOrNull())
    }

    @Test fun rejectsLongDragOutsideLetterGrid() {
        val outside = listOf(GlidePoint(0.0, 0.0), GlidePoint(0.0, 15.0),
            GlidePoint(9.0, 15.0), GlidePoint(9.0, 0.0))
        assertTrue(decoder.candidates(outside).isEmpty())
    }

    private companion object {
        val decoder by lazy {
            val shared = generateSequence(File(".").canonicalFile) { it.parentFile }
                .map { File(it, "shared") }.first { File(it, "wordfreq.tsv").isFile }
            val model = File(shared, "predict.tsv").useLines { corpus ->
                File(shared, "wordfreq.tsv").useLines { frequency -> OfflinePrediction(corpus, frequency) }
            }
            GlideDecoder(model.glideVocabulary(TypingLanguage.English))
        }
    }
}
