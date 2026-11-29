package com.kothakeys.keyboard

import java.text.Normalizer
import java.util.Locale
import kotlin.math.log2

internal data class PredictionContext(
    val previous: String? = null,
    val previousPrevious: String? = null,
    val sentenceStart: Boolean = false,
    val following: String? = null,
    val touchHints: Map<Int, Char> = emptyMap(),
    val allowSegmentation: Boolean = true,
    val learnedNext: Map<String, Int> = emptyMap(),
)

internal data class PredictionProfile(
    val dictionary: Set<String> = emptySet(),
    val learned: Map<String, Int> = emptyMap(),
    val rejected: Map<String, Set<String>> = emptyMap(),
    val accepted: Set<String> = emptySet(),
) {
    private val explicit = (dictionary + accepted).map(OfflinePrediction::wordKey).toSet()
    private val observed = learned.keys.map(OfflinePrediction::wordKey).toSet()
    fun explicitlyKeeps(word: String) = word in explicit
    fun keeps(word: String) = explicitlyKeeps(word) || word in observed
    fun rejects(original: String, candidate: String) = rejected[original]?.contains(candidate) == true
}

internal class OfflinePrediction(lines: Sequence<String>, frequencyLines: Sequence<String> = emptySequence()) {
    private class LanguageData {
        val words = mutableMapOf<String, Int>()
        val authored = mutableSetOf<String>()
        val following = mutableMapOf<String, MutableMap<String, Int>>()
        val afterPair = mutableMapOf<Pair<String, String>, MutableMap<String, Int>>()
        val starts = mutableMapOf<String, Int>()
        val preceding = mutableMapOf<String, MutableMap<String, Int>>()
        lateinit var glide: Map<String, Int>
        var suffixNext: Map<String, List<String>> = emptyMap()
        val apostrophes = mutableMapOf<String, MutableList<String>>()
        lateinit var alphabetical: List<String>
        lateinit var shortPrefixes: Map<String, List<String>>
        lateinit var lengths: Map<Int, List<String>>

        fun addWord(word: String, count: Int) {
            words[word] = ((words[word] ?: 0).toLong() + count).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        fun index() {
            alphabetical = words.keys.sorted()
            glide = words.filterKeys { it.length in 2..24 && it.all { c -> c in 'a'..'z' } }
            for ((left, successors) in following) for ((right, count) in successors) {
                preceding.getOrPut(right, ::mutableMapOf)[left] = count
            }
            val suffixes = mutableMapOf<String, MutableMap<String, Pair<Int, Int>>>()
            for ((left, successors) in following) for (length in 2..3) {
                if (left.length <= length) continue
                val group = suffixes.getOrPut(left.takeLast(length), ::mutableMapOf)
                for ((word, count) in successors) {
                    val (stems, uses) = group[word] ?: (0 to 0)
                    group[word] = (stems + 1) to (uses + count)
                }
            }
            suffixNext = suffixes.mapValues { (_, counts) -> counts.filterValues { it.first >= 2 }.keys
                .sortedWith(compareByDescending<String> { counts.getValue(it).first }
                    .thenByDescending { counts.getValue(it).second }.thenBy { it }).take(MAX_SUGGESTIONS) }
            lengths = alphabetical.groupBy(String::length)
            val prefixes = mutableMapOf<String, MutableList<String>>()
            words.keys.sortedWith(compareByDescending<String> { words[it] }.thenBy { it }).forEach { word ->
                for (length in 1..minOf(2, word.length)) {
                    val group = prefixes.getOrPut(word.substring(0, length)) { mutableListOf() }
                    if (group.size < 6) group.add(word)
                }
                if ('\'' in word) apostrophes.getOrPut(word.replace("'", "")) { mutableListOf() }.add(word)
            }
            shortPrefixes = prefixes
        }

        fun prefixWords(prefix: String): Sequence<String> {
            if (prefix.length <= 2) return shortPrefixes[prefix].orEmpty().asSequence()
            val position = alphabetical.binarySearch(prefix)
            val start = if (position >= 0) position else -position - 1
            return (start until alphabetical.size).asSequence().map(alphabetical::get).takeWhile { it.startsWith(prefix) }
        }

        fun weight(word: String) = log2((words[word] ?: 0) + 1.0)
    }

    private data class Related(
        val previous: Map<String, Int> = emptyMap(),
        val pair: Map<String, Int> = emptyMap(),
        val start: Map<String, Int> = emptyMap(),
        val following: Map<String, Int> = emptyMap(),
        val hints: Map<Int, Char> = emptyMap(),
        val allowSegmentation: Boolean = true,
    ) {
        fun weight(word: String) = log2((previous[word] ?: 0) + 1.0) * 3 +
            log2((pair[word] ?: 0) + 1.0) * 6 +
            log2((start[word] ?: 0) + 1.0) * 2 + log2((following[word] ?: 0) + 1.0) * 6
    }

    private enum class Edit(val prior: Double) {
        Apostrophe(32.0), Transposed(16.0), Repeated(15.0), InsertDelete(12.0),
        Neighbor(11.0), Substitute(7.0), DoubleEdit(4.0), Split(14.0),
    }

    private data class RankedEdit(val word: String, val edit: Edit, val score: Double, val frequency: Int)
    private data class RankedWord(val word: String, val score: Double)
    private data class RecoveryWord(val word: String, val bigrams: LongArray, val weight: Double)

    private val languages = mapOf("en" to LanguageData(), "banglish" to LanguageData(), "bn" to LanguageData())

    private val recoveryWords: Map<Int, List<RecoveryWord>>

    init {
        lines.forEach { line ->
            val tab = line.indexOf('\t')
            val data = languages[line.substringBefore('\t')]
            if (tab < 0 || data == null) return@forEach
            val sentence = wordKey(line.substring(tab + 1))
            var previous: MatchResult? = null
            var previousPrevious: MatchResult? = null
            for (match in wordPattern.findAll(sentence)) {
                val word = match.value
                data.addWord(word, 1)
                data.authored.add(word)
                val last = previous
                if (last != null && sentence.substring(last.range.last + 1, match.range.first).all(::inWordGap)) {
                    data.following.getOrPut(last.value, ::mutableMapOf).merge(word, 1, Int::plus)
                    previousPrevious?.let { prior ->
                        data.afterPair.getOrPut(prior.value to last.value, ::mutableMapOf).merge(word, 1, Int::plus)
                    }
                    previousPrevious = last
                } else {
                    data.starts.merge(word, 1, Int::plus)
                    previousPrevious = null
                }
                previous = match
            }
        }
        frequencyLines.forEach { line ->
            val fields = line.split('\t', limit = 3)
            if (fields.size != 3) return@forEach
            val word = dictionaryWord(fields[1]) ?: return@forEach
            val language = languages[fields[0]] ?: return@forEach
            val count = fields[2].toIntOrNull()?.takeIf { it > 0 } ?: return@forEach
            language.addWord(wordKey(word), count)
        }
        languages.values.forEach(LanguageData::index)
        recoveryWords = languages.getValue("en").glide.asSequence()
            .filter { (word, count) -> word.length in MIN_RECOVERY_LENGTH..MAX_EDIT_LENGTH && count >= 1_000 }
            .map { (word, count) -> RecoveryWord(word, bigramMask(word), log2(count + 1.0)) }
            .groupBy { it.word.length }
    }

    fun glideVocabulary(language: TypingLanguage): Map<String, Int> = languageData(language).glide

    fun complete(language: TypingLanguage, prefix: String, previous: String?, personal: Set<String>) =
        complete(language, prefix, PredictionContext(previous), PredictionProfile(personal))

    fun complete(language: TypingLanguage, prefix: String, context: PredictionContext, profile: PredictionProfile): List<String> {
        val data = languageData(language)
        return completions(language, wordKey(prefix), data, related(data, context), profile)
            .take(MAX_SUGGESTIONS).map { display(language, it.word, prefix) }
    }

    private fun completions(
        language: TypingLanguage, prefix: String, data: LanguageData, related: Related, profile: PredictionProfile,
    ): List<RankedWord> {
        if (prefix.isEmpty()) return emptyList()
        val ranked = linkedMapOf<String, RankedWord>()
        fun add(word: String, boost: Double, normalized: String = word) {
            if (normalized == prefix || !normalized.startsWith(prefix)) return
            val value = RankedWord(word, 11 + data.weight(normalized) + related.weight(normalized) + boost -
                0.6 * (normalized.length - prefix.length))
            if (value.score > (ranked[normalized]?.score ?: Double.NEGATIVE_INFINITY)) ranked[normalized] = value
        }
        for (word in data.prefixWords(prefix)) add(word, 0.0)
        for (word in related.previous.keys + related.pair.keys + related.start.keys) add(word, 0.0)
        for (word in profile.dictionary) if (isWordFor(language, word)) add(word, 24.0, wordKey(word))
        for ((word, count) in profile.learned) add(word, 15.0 + log2(count + 1.0), wordKey(word))
        return ranked.values.sortedWith(compareByDescending<RankedWord> { it.score }.thenBy { it.word })
    }

    fun next(language: TypingLanguage, previous: String): List<String> = next(language, PredictionContext(previous))

    fun next(language: TypingLanguage, context: PredictionContext, profile: PredictionProfile = PredictionProfile()): List<String> {
        if (context.previous == null) return emptyList()
        val data = languageData(language)
        val related = related(data, context)
        val personal = profile.learned.entries.associate { wordKey(it.key) to it.value }
        val exact = (context.learnedNext.keys + related.pair.keys + related.previous.keys)
            .sortedWith(compareByDescending<String> { (context.learnedNext[it] ?: 0) >= 2 }
                .thenByDescending { context.learnedNext[it] ?: 0 }.thenByDescending { related.pair[it] ?: 0 }
                .thenByDescending { related.previous[it] ?: 0 }.thenByDescending { personal[it] ?: 0 }
                .thenByDescending { data.words[it] ?: 0 }.thenBy { it })
        val previous = wordKey(context.previous)
        val backoff = listOf(3, 2).filter { previous.length > it }.flatMap { data.suffixNext[previous.takeLast(it)].orEmpty() }
        return (exact + backoff).distinct().take(MAX_SUGGESTIONS).map { display(language, it, "") }
    }

    fun suggestions(
        language: TypingLanguage,
        word: String,
        context: PredictionContext = PredictionContext(),
        profile: PredictionProfile = PredictionProfile(),
    ): List<String> {
        if (word.isEmpty()) return emptyList()
        val data = languageData(language)
        val key = wordKey(word)
        val contextWords = related(data, context)
        val edits = edits(language, key, data, contextWords, profile)
        val correction = if (language == TypingLanguage.English) chooseAutomatic(word, edits, data, contextWords, profile) else null
        val completions = completions(language, key, data, contextWords, profile)
        val preferredCompletion = completions.firstOrNull()?.takeIf {
            if (key.length < 2 || profile.keeps(key)) return@takeIf false
            val candidate = wordKey(it.word)
            profile.keeps(candidate) || key !in data.words && ((contextWords.pair[candidate] ?: 0) > 0 ||
                (contextWords.previous[candidate] ?: 0) >= 2)
        }
        val preferred = (correction?.word ?: preferredCompletion?.word)?.let { display(language, it, word) }
        val corrections = spellingChoices(language, key, data, contextWords, profile, edits, correction == null)
        val order = compareByDescending<RankedWord> { it.score }.thenBy { it.word }
        // Leave space for both an edit and a completion when the strip has no confident leading candidate.
        val alternatives = listOfNotNull(corrections.firstOrNull(), completions.firstOrNull()).sortedWith(order) +
            (corrections + completions).sortedWith(order)
        return (listOfNotNull(preferred, word) + alternatives.map { display(language, it.word, word) })
            .distinct().take(MAX_SUGGESTIONS)
    }

    fun spelling(language: TypingLanguage, word: String, personal: Set<String>): List<String> {
        val data = languageData(language)
        val key = wordKey(word)
        val context = Related()
        val profile = PredictionProfile(personal)
        val edits = edits(language, key, data, context, profile)
        return spellingChoices(language, key, data, context, profile, edits,
            language == TypingLanguage.English && chooseAutomatic(word, edits, data, context, profile) == null)
            .take(MAX_SUGGESTIONS).map { display(language, it.word, word) }
    }

    // Recovery candidates are offered for explicit selection. They never participate in autocorrect.
    private fun spellingChoices(
        language: TypingLanguage, key: String, data: LanguageData, related: Related,
        profile: PredictionProfile, edits: List<RankedEdit>, allowRecovery: Boolean,
    ): List<RankedWord> {
        val choices = edits.map { RankedWord(it.word, it.score) }
        if (!allowRecovery || language != TypingLanguage.English || key.length !in MIN_RECOVERY_LENGTH..MAX_EDIT_LENGTH ||
            key.any { it !in 'a'..'z' } || profile.keeps(key) || key in data.words ||
            key in languages.getValue("banglish").words) return choices

        val mask = bigramMask(key)
        val rows = Array(3) { IntArray(MAX_EDIT_LENGTH + 1) }
        val knownEdits = edits.mapTo(hashSetOf()) { it.word }
        val limit = if (key.length == MIN_RECOVERY_LENGTH) 8 else 9
        val positions = IntArray(26)
        for (i in key.indices) positions[key[i] - 'a'] = positions[key[i] - 'a'] or (1 shl i)
        val recovered = mutableListOf<RankedWord>()
        for (length in key.length - 3..key.length + 3) {
            for (candidate in recoveryWords[length].orEmpty()) {
                // Two unchanged adjacent letter pairs provide a cheap filter before scoring.
                if (!sharesTwoPairs(mask, candidate.bigrams) ||
                    2 * (maxOf(key.length, length) - sharedLettersInOrder(candidate.word, positions)) > limit ||
                    candidate.word in knownEdits || profile.rejects(key, candidate.word)) continue
                val cost = recoveryCost(key, candidate.word, rows, limit)
                if (cost <= limit) {
                    recovered.add(RankedWord(candidate.word, 17.0 - 2 * cost + candidate.weight +
                        related.weight(candidate.word)))
                }
            }
        }
        return (choices + recovered).sortedWith(compareByDescending<RankedWord> { it.score }.thenBy { it.word })
    }

    fun autocorrect(language: TypingLanguage, word: String, personal: Set<String>): String? =
        autocorrect(language, wordKey(word), PredictionContext(), PredictionProfile(personal))?.let {
            matchWordCase(it, word)
        }

    fun autocorrect(
        language: TypingLanguage, word: String, context: PredictionContext, profile: PredictionProfile = PredictionProfile(),
    ): String? {
        if (language != TypingLanguage.English) return null
        if (word == "i" && !profile.keeps("i") && !profile.rejects("i", "i")) return "I"
        val data = languageData(language)
        val related = related(data, context)
        return chooseAutomatic(word, edits(language, wordKey(word), data, related, profile), data, related, profile)
            ?.let { display(language, it.word, word) }
    }

    private fun chooseAutomatic(
        word: String, options: List<RankedEdit>, data: LanguageData, related: Related, profile: PredictionProfile,
    ): RankedEdit? {
        val best = options.firstOrNull() ?: return null
        if (word.length > 1 && word == word.uppercase(Locale.ROOT) || word.drop(1).any(Char::isUpperCase)) return null
        val key = wordKey(word)
        if (profile.rejects(key, wordKey(best.word)) || key in languages.getValue("banglish").words) return null
        val literalFrequency = data.words[key] ?: 0
        val clearFirstPerson = best.edit == Edit.Apostrophe && isFirstPersonContraction(best.word) &&
            literalFrequency < 12_000 && key !in data.authored
        if (word.firstOrNull()?.isUpperCase() == true && related.start.isEmpty() && !clearFirstPerson) return null
        if (profile.keeps(key) && !clearFirstPerson) return null
        val margin = best.score - (options.getOrNull(1)?.score ?: 0.0)
        val pairUses = related.pair[best.word] ?: 0
        val previousUses = related.previous[best.word] ?: 0
        val strongContext = pairUses >= 1 || previousUses >= 2
        val grammatical = best.edit == Edit.Apostrophe && isRegularContraction(best.word)
        if (best.edit != Edit.Split && !grammatical && !strongContext && options.any { it.edit == Edit.Split }) return null
        if (literalFrequency > 0 && best.edit != Edit.Split) {
            if (best.edit != Edit.Apostrophe || literalFrequency >= 50_000 || key in data.authored ||
                word.none(Char::isLowerCase)) return null
            // Subtitle dialogue often drops apostrophes. Trust common authored contractions over rare bare forms.
            val authoredUses = (data.starts[best.word] ?: 0) + data.preceding[best.word].orEmpty().values.sum()
            val supportsContraction = strongContext || previousUses >= 1 ||
                literalFrequency < 12_000 && ((related.start[best.word] ?: 0) >= 2 || authoredUses >= 8 || grammatical && authoredUses > 0)
            if (!supportsContraction) return null
        }
        // One phrase example cannot settle two plausible repairs that add and remove different letters.
        if (best.edit == Edit.InsertDelete && best.word.length < key.length &&
            previousUses < 2 && pairUses < 2 && (related.following[best.word] ?: 0) == 0 &&
            options.any { it.edit == Edit.InsertDelete && it.word.length > key.length &&
                it.frequency >= 1_000 && it.frequency.toLong() * 8 >= best.frequency }) return null
        val confident = when (best.edit) {
            Edit.Apostrophe -> (best.frequency >= 2 || grammatical) && margin >= 3
            Edit.Transposed -> key.length >= 3 && best.frequency >= 2 && margin >= 2
            Edit.Repeated -> key.length >= 4 && best.frequency >= 5 && margin >= 2
            Edit.InsertDelete, Edit.Neighbor, Edit.Substitute -> {
                val commonNeighbor = best.edit == Edit.Neighbor && key.length >= 3 &&
                    best.frequency >= 100_000 && margin >= 6
                // For three letters even a common distant substitution needs a repeated preceding bigram.
                val contextualShortSubstitution = best.edit == Edit.Substitute && key.length == 3 &&
                    previousUses >= 2 && best.frequency >= 100_000 && margin >= 6
                val missingLetter = best.edit == Edit.InsertDelete && best.word.length == key.length + 1 &&
                    (best.frequency >= 10_000 && margin >= 8 ||
                        key.length >= 6 && best.frequency >= 50_000 && margin >= 4.5)
                commonNeighbor || contextualShortSubstitution || key.length >= 4 &&
                    ((strongContext || (related.following[best.word] ?: 0) > 0) && margin >= 3 ||
                        key.length >= 6 && best.frequency >= 1_000 && margin >= 6 || missingLetter)
            }
            Edit.DoubleEdit -> key.length >= 7 && best.frequency >= 5_000 && margin >= 3
            Edit.Split -> best.frequency >= 2 && margin >= 3 &&
                (options.none { it.edit != Edit.Split && it.frequency >= 2_000 } || best.word.count { it == ' ' } >= 2)
        }
        return best.takeIf { confident }
    }

    private fun isFirstPersonContraction(word: String) =
        word.startsWith("i'") && word.substring(2) in setOf("m", "d", "ll", "ve")

    // These grammatical forms are productive even when a particular sentence is absent from the corpus.
    private fun isRegularContraction(word: String): Boolean {
        val stem = word.substringBefore('\'')
        return when (word.substringAfter('\'', "")) {
            "s" -> stem in QUESTION_SUBJECTS
            "ve", "re" -> stem in PLURAL_SUBJECTS
            "t" -> word.endsWith("n't") && word.dropLast(3) in NEGATED_AUXILIARIES
            else -> false
        }
    }

    private fun edits(
        language: TypingLanguage, key: String, data: LanguageData, related: Related, profile: PredictionProfile,
    ): List<RankedEdit> {
        if (key.length !in 2..MAX_EDIT_LENGTH || profile.explicitlyKeeps(key)) {
            return emptyList()
        }
        if (language == TypingLanguage.English && key.any { it !in 'a'..'z' && it != '\'' }) return emptyList()
        val ranked = linkedMapOf<String, RankedEdit>()
        fun add(word: String, edit: Edit, count: Int = data.words[word] ?: 0, personalBoost: Double = 0.0) {
            if (count == 0) return
            val score = edit.prior + log2(count + 1.0) + related.weight(word) + personalBoost
            if (score > (ranked[word]?.score ?: Double.NEGATIVE_INFINITY)) ranked[word] = RankedEdit(word, edit, score, count)
        }
        if (language == TypingLanguage.English) {
            for (word in data.apostrophes[key].orEmpty()) add(word, Edit.Apostrophe)
        }
        if (profile.keeps(key)) return ranked.values.filter { isFirstPersonContraction(it.word) }
            .sortedByDescending(RankedEdit::score)
        // Two-letter forms are often abbreviations. Offer an internal omission as a choice only.
        if (language == TypingLanguage.English && key.length == 2 && (data.words[key] ?: 0) < 1_000 &&
            key.all { it in 'a'..'z' } && key !in languages.getValue("banglish").words &&
            (related.previous.isNotEmpty() || related.following.isNotEmpty())) {
            for (letter in 'a'..'z') {
                val word = "${key[0]}$letter${key[1]}"
                val count = data.words[word] ?: continue
                if (count >= 5_000 && !profile.rejects(key, word)) add(word, Edit.InsertDelete, count)
            }
        }
        if (language == TypingLanguage.English && related.allowSegmentation && key.length >= 5 &&
            (data.words[key] ?: 0) < 2_000 && key !in data.authored &&
            key !in languages.getValue("banglish").words) {
            segmentation(key, data, related)?.let { ranked[it.word] = it }
        }
        if (key in data.words) return ranked.values.sortedByDescending(RankedEdit::score)
        if (language == TypingLanguage.English) {
            if (key.length >= 3) {
                for (index in 0..key.length) {
                    val head = key.substring(0, index)
                    val tail = key.substring(index)
                    for (letter in 'a'..'z') {
                        val repeated = head.lastOrNull() == letter || tail.firstOrNull() == letter
                        val internalVowel = index in 1 until key.lastIndex && letter in "aeiou"
                        add(head + letter + tail, if (repeated) Edit.Repeated else Edit.InsertDelete,
                            personalBoost = if (internalVowel) 3.0 else 0.0)
                    }
                    if (tail.isEmpty()) continue
                    val after = tail.substring(1)
                    val original = tail[0]
                    val repeated = head.lastOrNull() == original || after.firstOrNull() == original
                    add(head + after, if (repeated) Edit.Repeated else Edit.InsertDelete)
                    if (tail.length >= 2 && original != tail[1]) {
                        add(head + tail[1] + original + tail.substring(2), Edit.Transposed)
                    }
                    for (letter in 'a'..'z') if (letter != original) {
                        val spatial = related.hints[index] == letter && nearby(original, letter)
                        add(head + letter + after, if (nearby(original, letter)) Edit.Neighbor else Edit.Substitute,
                            personalBoost = if (spatial) 9.0 else 0.0)
                    }
                }
            }
            // For a longer token a shared initial trigram bounds the two-edit search.
            if (key.length >= 7 && ranked.values.none { it.edit != Edit.Split }) {
                for (word in data.prefixWords(key.take(3))) {
                    if (withinTwoEdits(key, word)) add(word, Edit.DoubleEdit)
                }
            }
        } else if (key.length >= 3) {
            for (length in key.length - 1..key.length + 1) {
                for (word in data.lengths[length].orEmpty()) classify(key, word)?.let { add(word, it) }
            }
        }
        if (key.length >= 3) {
            for (word in profile.dictionary) if (isWordFor(language, word)) {
                classify(key, wordKey(word))?.let { add(word, it, maxOf(1, data.words[word] ?: 0), personalBoost = 12.0) }
            }
            for ((word, count) in profile.learned) classify(key, wordKey(word))?.let {
                add(word, it, maxOf(1, data.words[word] ?: 0), personalBoost = 8.0 + log2(count + 1.0))
            }
        }
        return ranked.values.sortedWith(compareByDescending<RankedEdit> { it.score }.thenBy { it.word })
    }

    // Each boundary keeps the two strongest paths with distinct previous words. This lets
    // observed transitions disambiguate splits without exploring exponentially many phrases.
    private data class SegmentPath(val phrase: String, val last: String, val score: Double,
        val parts: Int, val observed: Int, val minimum: Int)

    private fun segmentation(key: String, data: LanguageData, context: Related): RankedEdit? {
        val paths = List(key.length + 1) { mutableListOf<SegmentPath>() }
        paths[0].add(SegmentPath("", "", 0.0, 0, 0, Int.MAX_VALUE))
        for (end in 1..key.length) {
            for (start in maxOf(0, end - 13) until end) {
                if ((start == 0 && end == key.length) || paths[start].isEmpty()) continue
                val token = key.substring(start, end)
                if (token.length == 1 && token != "i" && token != "a") continue
                val count = data.words[token] ?: continue
                if (count < 500 && token !in data.authored) continue
                for (prior in paths[start]) {
                    if (prior.parts >= 7) continue
                    val attested = prior.parts > 0 && data.following[prior.last]?.containsKey(token) == true
                    val edge = if (attested) 3.5 else 0.0
                    val value = prior.score + log2(count + 1.0) - 27.0 + edge +
                        (if (prior.parts == 0) minOf(3.0, context.weight(token)) else 0.0)
                    val candidate = SegmentPath(if (start == 0) token else prior.phrase + " " + token,
                        token, value, prior.parts + 1, prior.observed + (if (attested) 1 else 0), minOf(count, prior.minimum))
                    val best = paths[end]
                    if (best.any { it.last == token && it.score >= value }) continue
                    best.removeAll { it.last == token }
                    best.add(candidate)
                    best.sortByDescending { it.score }
                    if (best.size > 2) best.removeAt(2)
                }
            }
        }
        val best = paths.last().firstOrNull() ?: return null
        val literal = data.words[key] ?: 0
        if (literal > 0 && (best.observed != best.parts - 1 || best.minimum < literal * 150L)) return null
        // A single word can resemble several short common words. Require an attested pair for longer splits.
        val credible = best.observed == best.parts - 1 ||
            best.minimum >= (if (best.observed > 0) 100_000 else 250_000) &&
                (best.observed > 0 || best.parts == 2)
        if (!credible && (best.minimum < 1_500 || best.observed == 0 && best.parts != 2)) return null
        val ambiguous = paths.last().getOrNull(1)?.let { best.score - it.score < 1.5 } == true
        val confident = credible && !ambiguous
        return RankedEdit(best.phrase, Edit.Split,
            (if (confident) 31.0 else 18.0) + best.score / (best.parts * 5), if (confident) 2 else 1)
    }

    private fun related(data: LanguageData, context: PredictionContext): Related {
        val previous = context.previous?.let(::wordKey)
        val prior = context.previousPrevious?.let(::wordKey)
        return Related(
            data.following[previous].orEmpty(),
            if (prior != null && previous != null) data.afterPair[prior to previous].orEmpty() else emptyMap(),
            if (context.sentenceStart) data.starts else emptyMap(),
            data.preceding[context.following?.let(::wordKey)].orEmpty(), context.touchHints, context.allowSegmentation,
        )
    }

    private fun languageData(language: TypingLanguage) = languages.getValue(language.predictionTag)

    private fun display(language: TypingLanguage, value: String, source: String): String {
        val cased = if (language == TypingLanguage.English) englishPronoun.replace(value) { "I" } else value
        return matchWordCase(cased, source)
    }

    companion object {
        private val QUESTION_SUBJECTS = setOf("what", "who", "where", "when", "why", "how", "that", "there", "here")
        private val PLURAL_SUBJECTS = setOf("i", "you", "we", "they")
        private val NEGATED_AUXILIARIES = setOf("is", "are", "was", "were", "do", "does", "did",
            "have", "has", "had", "could", "should", "would", "must", "need", "might")

        private const val MAX_SUGGESTIONS = 3
        private const val MAX_EDIT_LENGTH = 24
        private const val MIN_RECOVERY_LENGTH = 6
        private const val VOWELS = "aeiou"
        private val wordPattern = Regex("[\\p{L}][\\p{L}\\p{M}\\u200c\\u200d]*(?:['’][\\p{L}][\\p{L}\\p{M}\\u200c\\u200d]*)*")
        private val englishPronoun = Regex("(?<![a-z])i(?=[' ]|$)")
        private val openingQuotes = "\"'“‘([{"
        private val closingQuotes = "\"'”’)]}"
        private val terminators = ".!?।…"
        private val networkTokenMarks = "@/\\:_#=+%"
        private val keyPositions = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").flatMapIndexed { y, row ->
            row.mapIndexed { x, key -> key to (y to (x * 4 + y)) }
        }.toMap()

        fun dictionaryWord(raw: String): String? {
            val trimmed = Normalizer.normalize(raw.trim().replace('’', '\''), Normalizer.Form.NFC)
            val normalized = wordKey(trimmed)
            return trimmed.takeIf {
                normalized.length in 1..48 && wordPattern.matches(normalized) &&
                    normalized.all { it in 'a'..'z' || it in '\u0980'..'\u09ff' || it in "'\u200c\u200d" } &&
                    (normalized.none { it in 'a'..'z' } || normalized.none { it in '\u0980'..'\u09ff' })
            }
        }

        fun tailWord(text: String): String? =
            wordPattern.findAll(text).lastOrNull()?.takeIf { it.range.last == text.lastIndex }?.value

        fun previousWord(text: String) = contextBefore(text).previous

        fun contextBefore(before: String): PredictionContext {
            val end = before.indexOfLast { !inWordGap(it) && it !in openingQuotes }
            val gap = before.substring(end + 1)
            val phrase = before.substring(0, end + 1)
            val lastPunctuation = phrase.trimEnd { it in closingQuotes }.lastOrNull()
            if (end < 0 || '\n' in gap || '\r' in gap || lastPunctuation?.let { it in terminators } == true) {
                return PredictionContext(sentenceStart = true)
            }
            if (gap.isEmpty() || protectedTokenPrefix(phrase)) return PredictionContext()
            val words = wordPattern.findAll(phrase).toList()
            val last = words.lastOrNull()?.takeIf { it.range.last == end } ?: return PredictionContext()
            val prior = words.getOrNull(words.lastIndex - 1)?.takeIf {
                before.substring(it.range.last + 1, last.range.first).all(::inWordGap)
            }
            return PredictionContext(last.value, prior?.value)
        }

        fun protectedTokenPrefix(before: String): Boolean {
            val fragment = before.takeLastWhile { !it.isWhitespace() }.trimStart { it in openingQuotes }
            // A trailing period may begin a new sentence. A period inside a token may identify a host.
            return fragment.any { it in networkTokenMarks || it.isDigit() } ||
                fragment.trimEnd('.').contains('.') || fragment.startsWith("www.", ignoreCase = true)
        }

        fun wordKey(word: String): String =
            Normalizer.normalize(word.replace('’', '\''), Normalizer.Form.NFC).lowercase(Locale.ROOT)

        fun isWordFor(language: TypingLanguage, word: String): Boolean {
            val hasBangla = word.any { it in '\u0980'..'\u09ff' }
            return hasBangla == (language.predictionTag == "bn")
        }

        private fun inWordGap(char: Char) = char.isWhitespace() && char != '\n' && char != '\r'

        private fun nearby(a: Char, b: Char): Boolean {
            val (rowA, xA) = keyPositions[a] ?: return false
            val (rowB, xB) = keyPositions[b] ?: return false
            return kotlin.math.abs(rowA - rowB) <= 1 && kotlin.math.abs(xA - xB) <= 4
        }

        private fun bigramMask(word: String): LongArray {
            val bits = LongArray(4)
            for (i in 1 until word.length) {
                val pair = (word[i - 1] - 'a') * 26 + (word[i] - 'a')
                val group = (pair / Long.SIZE_BITS) % bits.size
                bits[group] = bits[group] or (1L shl (pair % Long.SIZE_BITS))
            }
            return bits
        }

        private fun sharesTwoPairs(left: LongArray, right: LongArray): Boolean {
            var matches = 0
            for (i in left.indices) {
                matches += (left[i] and right[i]).countOneBits()
                if (matches >= 2) return true
            }
            return false
        }

        // A bit-parallel longest common subsequence gives a lower bound of two points per edit.
        private fun sharedLettersInOrder(word: String, positions: IntArray): Int {
            var row = 0
            for (letter in word) {
                val match = row or positions[letter - 'a']
                row = match and (match - ((row shl 1) or 1)).inv()
            }
            return row.countOneBits()
        }

        private fun omissionCost(word: String, index: Int): Int = when {
            word[index] in VOWELS || word[index] == word.getOrNull(index - 1) ||
                word[index] == word.getOrNull(index + 1) -> 2
            else -> 4
        }

        // Weighted optimal string alignment favors transpositions and omitted vowels or repeated letters.
        private fun recoveryCost(a: String, b: String, rows: Array<IntArray>, limit: Int): Int {
            var older = rows[0]
            var previous = rows[1]
            var row = rows[2]
            previous[0] = 0
            for (j in b.indices) previous[j + 1] = previous[j] + omissionCost(b, j)
            var previousMinimum = 0
            for (i in a.indices) {
                val deletion = omissionCost(a, i)
                row[0] = previous[0] + deletion
                var minimum = row[0]
                for (j in b.indices) {
                    val substitution = when {
                        a[i] == b[j] -> 0
                        a[i] in VOWELS && b[j] in VOWELS -> 3
                        else -> 4
                    }
                    var cost = minOf(previous[j + 1] + deletion, row[j] + omissionCost(b, j),
                        previous[j] + substitution)
                    if (i > 0 && j > 0 && a[i] == b[j - 1] && a[i - 1] == b[j]) {
                        cost = minOf(cost, older[j - 1] + 2)
                    }
                    row[j + 1] = cost
                    minimum = minOf(minimum, cost)
                }
                if (minimum > limit && previousMinimum > limit) return limit + 1
                previousMinimum = minimum
                val next = older
                older = previous
                previous = row
                row = next
            }
            return previous[b.length]
        }

        private fun withinTwoEdits(a: String, b: String): Boolean {
            if (kotlin.math.abs(a.length - b.length) > 2) return false
            var previous = IntArray(b.length + 1) { it }
            var row = IntArray(b.length + 1)
            for (i in a.indices) {
                row[0] = i + 1
                var minimum = row[0]
                for (j in b.indices) {
                    row[j + 1] = minOf(previous[j + 1] + 1, row[j] + 1,
                        previous[j] + (if (a[i] == b[j]) 0 else 1))
                    minimum = minOf(minimum, row[j + 1])
                }
                if (minimum > 2) return false
                val swap = previous
                previous = row
                row = swap
            }
            return previous.last() <= 2
        }

        private fun classify(a: String, b: String): Edit? {
            if (a == b) return null
            if (a.length == b.length) {
                val first = a.indices.firstOrNull { a[it] != b[it] } ?: return null
                if (a.regionMatches(first + 1, b, first + 1, a.length - first - 1)) {
                    return if (nearby(a[first], b[first])) Edit.Neighbor else Edit.Substitute
                }
                if (first + 1 < a.length && a[first] == b[first + 1] && a[first + 1] == b[first] &&
                    a.regionMatches(first + 2, b, first + 2, a.length - first - 2)) return Edit.Transposed
                return null
            }
            val (short, long) = if (a.length < b.length) a to b else b to a
            if (long.length - short.length != 1) return null
            val first = short.indices.firstOrNull { short[it] != long[it] } ?: short.length
            if (!short.regionMatches(first, long, first + 1, short.length - first)) return null
            if (long[first] == '\'') return Edit.Apostrophe
            return if (short.getOrNull(first - 1) == long[first] || short.getOrNull(first) == long[first]) {
                Edit.Repeated
            } else Edit.InsertDelete
        }
    }
}

internal val TypingLanguage.predictionTag: String
    get() = when (this) {
        TypingLanguage.English -> "en"
        TypingLanguage.Banglish -> "banglish"
        TypingLanguage.Bangla, TypingLanguage.Phonetic -> "bn"
    }
