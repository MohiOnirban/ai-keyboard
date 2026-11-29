package com.kothakeys.keyboard

import org.junit.Assert.*
import org.junit.Test

class DictationProgressTest {
    @Test fun finishingHasItsOwnDeadlineAndIgnoresRepeatedAndLateCallbacks() {
        val progress = DictationProgress(DictationPhase.Starting, 100)
        assertTrue(progress.advance(DictationPhase.Listening, 400))
        val listening = progress.deadline
        assertTrue(progress.advance(DictationPhase.Finishing, 1_000))
        val finishing = progress.deadline

        assertTrue(finishing.uptimeMillis in 1_001L..11_000L)
        assertTrue(finishing.uptimeMillis < listening.uptimeMillis)
        assertFalse(progress.advance(DictationPhase.Listening, 1_050))
        assertFalse(progress.advance(DictationPhase.Finishing, 1_100))
        assertSame(finishing, progress.deadline)
    }

    @Test fun readinessAndListeningHaveBoundedWindows() {
        val progress = DictationProgress(DictationPhase.Checking, 100)
        assertTrue(progress.deadline.uptimeMillis in 101L..3_100L)
        assertFalse(progress.advance(DictationPhase.Listening, 200))

        assertTrue(progress.advance(DictationPhase.Starting, 200))
        assertTrue(progress.deadline.uptimeMillis in 201L..10_200L)
        assertTrue(progress.advance(DictationPhase.Listening, 250))
        assertTrue(progress.deadline.uptimeMillis in 251L..60_250L)
    }

    @Test fun finishingCanFollowStartWithoutReadiness() {
        val progress = DictationProgress(DictationPhase.Starting, 100)
        assertTrue(progress.advance(DictationPhase.Finishing, 500))
        assertEquals(DictationPhase.Finishing, progress.deadline.phase)
        assertFalse(progress.advance(DictationPhase.Listening, 550))
    }

    @Test fun recognizerHypothesesPreferFormattedTextAndUseNonemptyAlternatives() {
        assertEquals("Is the parcel coming?", bestTranscript(listOf(" Is the parcel coming? ", "is the parcel coming")))
        assertEquals("কাল আসব।", bestTranscript(listOf("  ", "কাল আসব।")))
        assertNull(bestTranscript(listOf(" ", "a".repeat(4_001))))
    }

    @Test fun insertionKeepsEditorBoundariesAndBanglaPunctuation() {
        assertEquals(" a new time ", transcriptAtCursor("a new time", "pick", "please"))
        assertEquals("কাল আসব।", transcriptAtCursor("কাল আসব।", "", ""))
        assertEquals(" কাল আসব।", transcriptAtCursor("কাল আসব।", "বলেন", ""))
        assertEquals("কাল আসব", transcriptAtCursor("কাল আসব।", "(", "।)"))
        assertEquals("the parcel", transcriptAtCursor("the parcel", "( ", ")"))
        assertEquals("Hello", transcriptAtCursor("Hello,", "", ", everyone"))
        assertEquals("hello", transcriptAtCursor("hello", "before\n", "\nafter"))
    }
}
