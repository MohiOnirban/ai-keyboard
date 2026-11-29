package com.kothakeys.keyboard

internal enum class DictationPhase(val status: String, val timeoutMillis: Long) {
    Checking("Checking speech language…", 2_000),
    Starting("Starting microphone…", 7_000),
    Listening("Listening…", 45_000),
    Finishing("Finishing transcription…", 8_000),
}

internal class DictationProgress(initial: DictationPhase, uptimeMillis: Long) {
    class Deadline(val phase: DictationPhase, val uptimeMillis: Long)

    var deadline = Deadline(initial, uptimeMillis + initial.timeoutMillis)
        private set

    fun advance(next: DictationPhase, uptimeMillis: Long): Boolean {
        val allowed = when (deadline.phase) {
            DictationPhase.Checking -> next == DictationPhase.Starting
            DictationPhase.Starting -> next == DictationPhase.Listening || next == DictationPhase.Finishing
            DictationPhase.Listening -> next == DictationPhase.Finishing
            DictationPhase.Finishing -> false
        }
        if (allowed) deadline = Deadline(next, uptimeMillis + next.timeoutMillis)
        return allowed
    }
}

internal fun bestTranscript(hypotheses: List<String?>?): String? =
    hypotheses?.firstNotNullOfOrNull { it?.trim()?.takeIf { value -> value.length in 1..4_000 } }

internal fun transcriptAtCursor(text: String, left: String, right: String): String {
    val following = right.firstOrNull()
    val trimmed = text.trim()
    val last = trimmed.lastOrNull()
    val transcript = if (trimmed.length > 1 && last != null && last == following && last in ".,!?;:।॥…") {
        trimmed.dropLast(1).trimEnd().ifEmpty { trimmed }
    } else trimmed
    val prefix = if (joinsDictatedWords(left.lastOrNull(), transcript.firstOrNull())) " " else ""
    val suffix = if (joinsDictatedWords(transcript.lastOrNull(), following)) " " else ""
    return prefix + transcript + suffix
}

private fun joinsDictatedWords(left: Char?, right: Char?): Boolean {
    if (left == null || right == null || left.isWhitespace() || right.isWhitespace()) return false
    fun wordPart(char: Char): Boolean = char.isLetterOrDigit() || Character.getType(char) in 6..8
    return (wordPart(left) || left in ".,!?;:।॥…)]}»”") &&
        (wordPart(right) || right in "([{«“")
}
