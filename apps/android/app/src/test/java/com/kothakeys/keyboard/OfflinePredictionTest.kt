package com.kothakeys.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePredictionTest {
    private val english = TypingLanguage.English
    private val model = OfflinePrediction(sequenceOf(
        "en\tI don't know",
        "en\tI don't mind",
        "en\tI didn't leave",
        "en\tI'm feeling better",
        "en\tI'm on my way",
        "en\tsee you soon",
        "en\tsee you tomorrow",
        "en\tsee you soon",
        "en\tthank you very much",
        "en\tare you very sure",
        "en\tare you very tired",
        "en\tI am going home",
        "en\tI am going to work",
        "en\tI am going to school",
        "en\tI was going home",
        "en\twe are going home",
        "en\thello there",
        "en\thello again",
        "en\thello everyone",
        "en\tthe event begins",
        "en\tthe exam ends",
        "en\twe go together",
        "en\twe go together",
        "banglish\tami tomake bhalobashi",
        "banglish\ttumi kortesi",
        "bn\tআমি তোমাকে ভালোবাসি",
    ))

    @Test fun unattestedThreePartSplitsDoNotReplaceNames() {
        val ranker = OfflinePrediction(sequenceOf("en\thow are you"), sequenceOf(
            "en\ti\t27086011", "en\tmr\t156641", "en\tan\t1449181",
        ))
        val outsideSentenceStart = PredictionContext(previous = "please")
        for (name in listOf("Imran", "imran", "Nusrat", "Nayem")) {
            assertNull("Should preserve $name", ranker.autocorrect(english, name, outsideSentenceStart))
            assertEquals(name, ranker.suggestions(english, name, outsideSentenceStart).first())
        }
        assertNull(ranker.autocorrect(english, "Imran", PredictionContext(sentenceStart = true)))
        assertEquals("how are you", ranker.autocorrect(english, "howareyou", PredictionContext()))
    }

    @Test fun contextualCorrectionPrefersContractionOverUnrelatedCompletion() {
        val context = OfflinePrediction.contextBefore("hey how ya doing? ")
        assertEquals(listOf("I'm", "im"), model.suggestions(english, "im", context).take(2))
        assertEquals("I'm", model.autocorrect(english, "im", context))
        assertEquals("don't", model.autocorrect(english, "dont", emptySet()))
        assertEquals("didn't", model.spelling(english, "didnt", emptySet()).first())
    }

    @Test fun bundledCorrectionsLeadForClearMidSentenceMisspellings() {
        val shipped = shippedModel
        for ((before, raw, corrected) in listOf(
            Triple("hey ", "im", "I'm"),
            Triple("hey ", "Im", "I'm"),
            Triple("I was ", "tbere", "there"),
            Triple("at ", "tbe", "the"),
            Triple("by few ", "minues", "minutes"),
        )) {
            val context = OfflinePrediction.contextBefore(before)
            assertEquals(before + raw, corrected, shipped.autocorrect(english, raw, context))
            assertEquals(listOf(corrected, raw), shipped.suggestions(english, raw, context).take(2))
        }
    }

    @Test fun shortSubstitutionRequiresStrongContextAndPreservesIntentionalForms() {
        val strong = OfflinePrediction.contextBefore("are ")
        val weak = OfflinePrediction.contextBefore("quartz ")
        assertEquals("you", shippedModel.autocorrect(english, "yuu", strong))
        assertEquals(listOf("you", "yuu"), shippedModel.suggestions(english, "yuu", strong).take(2))
        assertNull(shippedModel.autocorrect(english, "yuu", weak))
        assertNull(shippedModel.autocorrect(english, "you", strong))
        assertNull(shippedModel.autocorrect(english, "yuu", strong, PredictionProfile(dictionary = setOf("Yuu"))))
        assertNull(shippedModel.autocorrect(english, "yuu", strong, PredictionProfile(accepted = setOf("yuu"))))
        assertNull(shippedModel.autocorrect(english, "yuu", strong, PredictionProfile(rejected = mapOf("yuu" to setOf("you")))))
        assertNull(shippedModel.autocorrect(TypingLanguage.Banglish, "yuu", strong))

        val ranker = OfflinePrediction(sequenceOf("en\tat sea today", "en\tat sea again", "en\ton sea ice"),
            sequenceOf("en\tsea\t200000"))
        assertEquals("sea", ranker.autocorrect(english, "saa", PredictionContext("at")))
        assertNull(ranker.autocorrect(english, "saa", PredictionContext("on")))
    }

    @Test fun offersShortOmissionWhilePreservingDeliberateForms() {
        val context = OfflinePrediction.contextBefore("in the ")
        assertTrue("gym" in shippedModel.suggestions(english, "gm", context))
        assertNull(shippedModel.autocorrect(english, "GM", context))
        assertNull(shippedModel.autocorrect(english, "bored", OfflinePrediction.contextBefore("I was ")))
        assertNull(shippedModel.autocorrect(english, "Imran", OfflinePrediction.contextBefore("hey ")))
        assertNull(shippedModel.autocorrect(english, "Tbere", OfflinePrediction.contextBefore("hey ")))
        assertNull(shippedModel.autocorrect(english, "kortesi", context))
    }

    @Test fun passiveContractionHistoryDoesNotOverrideExplicitChoicesAndUndo() {
        val context = OfflinePrediction.contextBefore("hey ")
        val legacy = TypingHistory("word\ten\tIm\t2\n")
        assertEquals("I'm", shippedModel.autocorrect(english, "Im", context, legacy.profile(english, emptySet())))
        val history = TypingHistory()
        repeat(3) { history.record(english, "Im", accepted = false) }
        assertEquals("I'm", shippedModel.autocorrect(english, "Im", context, history.profile(english, emptySet())))
        assertNull(shippedModel.autocorrect(english, "Im", context, history.profile(english, setOf("Im"))))
        val undone = TypingHistory(history.serialized())
        undone.reject(english, "Im", "I'm")
        assertNull(shippedModel.autocorrect(english, "Im", context, undone.profile(english, emptySet())))
        history.record(english, "Im", accepted = true)
        val restored = TypingHistory(history.serialized())
        assertNull(shippedModel.autocorrect(english, "Im", context, restored.profile(english, emptySet())))
    }

    @Test fun wholePhraseAndTwoEditCorrectionUseFrequencyAndContext() {
        val lexicon = OfflinePrediction(sequenceOf("en\twe will be there", "en\tthey will be late"),
            sequenceOf("en\tdefinitely\t20000", "en\tdefinite\t8000", "en\tback\t500000", "en\tend\t180000",
                "en\tbacked\t12000", "en\tgoodnight\t20000"))
        assertEquals("we will be there", lexicon.autocorrect(english, "wewillbethere", PredictionContext()))
        assertNull(lexicon.autocorrect(english, "wewillbethere", PredictionContext(allowSegmentation = false)))
        assertEquals("definitely", lexicon.autocorrect(english, "definatly", PredictionContext()))
        assertNull(lexicon.autocorrect(english, "backend", PredictionContext()))
        assertNull(lexicon.autocorrect(english, "goodnight", PredictionContext()))
    }

    @Test fun spellingRecoveryOffersDistantMatchesAsManualChoices() {
        val recovery = OfflinePrediction(sequenceOf("banglish\tami kortesi"), sequenceOf(
            "en\tboyfriend\t53124", "en\tgirlfriend\t56475", "en\tforbidden\t22000",
            "en\tfriendship\t19225", "en\tquestion\t140970", "en\tbirthday\t72140",
            "en\taccommodation\t1289", "en\ttomorrow\t248729", "en\tbecause\t880112",
        ))
        for ((typed, expected) in listOf(
            "boyfirn" to "boyfriend",
            "freindhsip" to "friendship",
            "qeuston" to "question",
            "bthday" to "birthday",
            "acomodaton" to "accommodation",
        )) {
            val suggestions = recovery.suggestions(english, typed)
            assertEquals(typed, suggestions.first())
            assertTrue("$typed should offer $expected, got $suggestions", expected in suggestions)
            assertTrue(expected in recovery.spelling(english, typed, emptySet()))
            assertNull(recovery.autocorrect(english, typed, PredictionContext()))
        }
        assertEquals("because", recovery.autocorrect(english, "becuase", PredictionContext()))
        assertEquals("kortesi", recovery.suggestions(english, "kortesi").first())
        assertEquals(listOf("boyfirn"), recovery.suggestions(english, "boyfirn",
            profile = PredictionProfile(dictionary = setOf("Boyfirn"))))
        assertEquals(listOf("boyfirn"), recovery.suggestions(english, "boyfirn",
            profile = PredictionProfile(learned = mapOf("boyfirn" to 2))))
        assertEquals(listOf("boyfirn"), recovery.suggestions(english, "boyfirn",
            profile = PredictionProfile(rejected = mapOf("boyfirn" to setOf("boyfriend")))))
        assertNull(recovery.autocorrect(english, "Boyfirn", PredictionContext()))
    }

    @Test fun followingWordAndTouchCanDisambiguateAnExistingWord() {
        val ranker = OfflinePrediction(sequenceOf("en\tgold medal", "en\tgood weather"),
            sequenceOf("en\tgood\t80000", "en\tgold\t12000"))
        fun choice(context: PredictionContext) = ranker.suggestions(english, "gopd", context).first { it != "gopd" }
        assertEquals("good", choice(PredictionContext()))
        assertEquals("gold", choice(PredictionContext(following = "medal")))
        assertEquals("gold", choice(PredictionContext(touchHints = mapOf(2 to 'l'))))
        assertEquals("today", ranker.next(english, PredictionContext("good", learnedNext = mapOf("today" to 3))).first())
        assertTrue(ranker.glideVocabulary(english).containsKey("weather"))
    }

    @Test fun attestedSubtitleFormsNeedContextBeforeAutomaticCorrection() {
        val withFrequency = OfflinePrediction(sequenceOf(
            "en\tI'm well", "en\tI'm leaving", "en\twe can't go", "en\twe can't stay",
        ), sequenceOf("en\tim\t6553", "en\tcant\t3936"))
        assertEquals("I'm", withFrequency.autocorrect(english, "im", PredictionContext(sentenceStart = true)))
        assertEquals("can't", withFrequency.autocorrect(english, "cant", PredictionContext("we")))
        assertNull(withFrequency.autocorrect(english, "cant", PredictionContext("ancient", "the")))
        assertTrue("can't" in withFrequency.suggestions(english, "cant"))
    }

    @Test fun stronglyAttestedContractionsCanReplaceSubtitleFormsWithoutFollowingContext() {
        val ranker = OfflinePrediction(sequence {
            repeat(8) { yield("en\tI'm here") }
            repeat(8) { yield("en\tyou're right") }
            repeat(6) { yield("en\tcan't go") }
            repeat(18) { yield("en\tI'd stay") }
            repeat(11) { yield("en\tI'll go") }
            yield("en\they are already gone")
        }, sequenceOf("en\tim\t6553", "en\tyoure\t1542", "en\tcant\t3936", "en\tid\t16835", "en\till\t24763"))
        val unrelated = PredictionContext(previous = "well")
        assertEquals("I'm", ranker.autocorrect(english, "im", unrelated))
        assertEquals("you're", ranker.autocorrect(english, "youre", unrelated))
        assertNull(ranker.autocorrect(english, "cant", unrelated))
        assertNull(ranker.autocorrect(english, "id", unrelated))
        assertNull(ranker.autocorrect(english, "Id", PredictionContext(sentenceStart = true)))
        assertNull(ranker.autocorrect(english, "Ill", PredictionContext(sentenceStart = true)))
        assertNull(ranker.autocorrect(english, "IM", unrelated))
        assertNull(ranker.autocorrect(english, "im", unrelated, PredictionProfile(dictionary = setOf("im"))))
        assertNull(ranker.autocorrect(english, "im", unrelated,
            PredictionProfile(rejected = mapOf("im" to setOf("i'm")))))
    }

    @Test fun oneObservedPhraseCannotSettleCompetingSpellingEdits() {
        val ranker = OfflinePrediction(sequenceOf("en\twe can improve the draft", "en\tthey improvise on Fridays"),
            sequenceOf("en\timprove\t7114", "en\timprovise\t1680"))
        val context = PredictionContext(previous = "can", previousPrevious = "we")
        assertNull(ranker.autocorrect(english, "improvse", context))
        assertTrue("improvise" in ranker.suggestions(english, "improvse", context))
        val repeatedContext = OfflinePrediction(
            sequenceOf("en\twe can improve the draft", "en\twe can improve this project"),
            sequenceOf("en\timprove\t7114", "en\timprovise\t1680"))
        assertEquals("improve", repeatedContext.autocorrect(english, "improvse", context))
    }

    @Test fun supportsEditKindsAndPreservesVocabulary() {
        val withFrequency = OfflinePrediction(sequenceOf("en\twe receive mail"), sequenceOf(
            "en\treceive\t15000",
            "en\tbecause\t25000",
            "en\thello\t9000",
            "en\thelp\t5500",
            "en\twere\t15000",
            "en\twe're\t4500",
            "en\tworld\t7000",
        ))
        assertEquals("receive", withFrequency.autocorrect(english, "recieve", emptySet()))
        assertEquals("hello", withFrequency.suggestions(english, "helo").first())
        assertTrue("world" in withFrequency.suggestions(english, "wirld"))
        assertTrue("because" in withFrequency.suggestions(english, "becau"))
        assertNull(withFrequency.autocorrect(english, "were", emptySet()))
        assertNull(withFrequency.autocorrect(english, "wrod", setOf("Wrod")))
        assertNull(withFrequency.autocorrect(english, "CustomerName", emptySet()))
    }

    @Test fun triesAContextualSplitAndTrigramBeforeBigram() {
        assertEquals("see you", model.spelling(english, "seeyou", emptySet()).first())
        assertEquals("to", model.next(english, PredictionContext("going", "am")).first())
        assertEquals("soon", model.next(english, PredictionContext("you", "see")).first())
        assertEquals("bhalobashi", model.next(TypingLanguage.Banglish, PredictionContext("tomake", "ami")).first())
        assertEquals("ভালোবাসি", model.next(TypingLanguage.Bangla, PredictionContext("তোমাকে", "আমি")).first())
        assertEquals("home", model.next(english, "going").first())
    }

    @Test fun strongCompletionsCanLeadWhileTheOriginalStaysAvailable() {
        assertEquals(listOf("going", "goi"), model.suggestions(english, "goi", PredictionContext("am", "I")).take(2))
        assertEquals("go", model.suggestions(english, "go", PredictionContext("am", "I")).first())
        val personal = PredictionProfile(dictionary = setOf("NovaName"))
        assertEquals(listOf("NovaName", "nov"), model.suggestions(english, "nov", profile = personal).take(2))
    }

    @Test fun noisyEditNeighborsLeaveRoomForApostrophesAndCompletions() {
        val withFrequency = OfflinePrediction(sequenceOf("en\tyou're right", "en\tyou're welcome"), sequenceOf(
            "en\tyour\t4610945",
            "en\tyours\t140553",
            "en\tum\t201000",
            "en\tbum\t50320",
            "en\tumbrella\t5570",
        ))
        assertTrue("you're" in withFrequency.suggestions(english, "youre"))
        assertTrue("umbrella" in withFrequency.suggestions(english, "umb"))
    }

    @Test fun contextHonorsSentenceBoundariesAndSuppressesAddresses() {
        assertEquals(PredictionContext("going", "am"), OfflinePrediction.contextBefore("I am going "))
        assertEquals(PredictionContext(sentenceStart = true), OfflinePrediction.contextBefore("Hello. “"))
        assertEquals(PredictionContext("tumi"), OfflinePrediction.contextBefore("Hello! tumi "))
        assertTrue(OfflinePrediction.protectedTokenPrefix("visit https://example."))
        assertTrue(OfflinePrediction.protectedTokenPrefix("mail me+test@"))
    }

    @Test fun personalAcceptanceAndRejectionRerankWithoutSwitchingLanguages() {
        val history = TypingHistory()
        history.record(TypingLanguage.English, "NovaName", accepted = true)
        history.reject(TypingLanguage.English, "teh", "the")
        val englishProfile = history.profile(english, emptySet())
        assertTrue("NovaName" in model.suggestions(english, "nov", profile = englishProfile))
        assertNull(model.autocorrect(english, "teh", PredictionContext(), englishProfile))
        assertEquals("the", model.autocorrect(english, "teh", emptySet()))
        val banglish = TypingLanguage.Banglish
        assertEquals(listOf("kortesi"), model.suggestions(banglish, "kortesi", profile = history.profile(banglish, emptySet())))
        assertTrue("NovaName" !in model.suggestions(banglish, "nov", profile = history.profile(banglish, emptySet())))
        assertEquals(englishProfile, TypingHistory(history.serialized()).profile(english, emptySet()))
    }

    private companion object {
        val shippedModel by lazy {
            val shared = generateSequence(File(".").canonicalFile) { it.parentFile }
                .map { File(it, "shared") }.first { File(it, "wordfreq.tsv").isFile }
            File(shared, "predict.tsv").useLines { corpus ->
                File(shared, "wordfreq.tsv").useLines { frequencies -> OfflinePrediction(corpus, frequencies) }
            }
        }
    }
}
