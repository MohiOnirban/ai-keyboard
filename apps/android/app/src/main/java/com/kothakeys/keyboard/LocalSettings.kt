package com.kothakeys.keyboard

import android.content.Context
import android.content.res.Configuration
import org.json.JSONObject

internal object Communication {
    val styles = listOf(
        "Flirty", "Romantic", "Funny", "Poetic", "Witty", "Sarcastic", "Confident", "Bold",
        "Subtle", "Mature", "Emotional", "Respectful", "Professional", "Savage", "Comforting",
        "Apologetic", "Culturally inspired", "Custom"
    )
    val defaultFavorites = listOf("Funny", "Romantic", "Witty", "Respectful")
    val modes = listOf("Rewrite", "Reply", "Express")
    val intensities = listOf("subtle", "balanced", "bold")
    val relationships = listOf("", "friend", "crush", "partner", "family", "teacher", "colleague", "stranger")
    val languages = linkedMapOf("auto" to "Automatic", "bn" to "Bangla", "banglish" to "Banglish", "en" to "English")
    val choices = linkedMapOf(
        "length" to LinkOption("Message length", listOf("Automatic", "Short", "Medium", "Detailed")),
        "humor" to LinkOption("Humor", listOf("Automatic", "Rare", "Sometimes", "Often")),
        "formality" to LinkOption("Formality", listOf("Automatic", "Casual", "Neutral", "Formal")),
        "emoji" to LinkOption("Emoji frequency", listOf("Automatic", "Never", "Occasional", "Often"))
    )

    data class LinkOption(val label: String, val choices: List<String>)
}

internal class LocalSettings(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("kotha_preferences", Context.MODE_PRIVATE)

    // The app and its IME share a process. Clearing preferences also drops unflushed samples.
    private companion object {
        var calibration: TouchCalibration? = null
    }

    val touchCalibration: TouchCalibration
        get() = calibration ?: TouchCalibration().also {
            it.restore(get("touch_offsets"))
            calibration = it
        }

    fun flushTouchCalibration() {
        val model = calibration ?: return
        if (learning && model.dirty > 0) {
            put("touch_offsets", model.encode())
            model.saved()
        }
    }

    var typingLanguage: TypingLanguage
        get() = TypingLanguage.entries.firstOrNull { it.name == get("typing") } ?: TypingLanguage.English
        set(value) = put("typing", value.name)

    var theme: String
        get() = get("theme", "System")
        set(value) = put("theme", value)

    var keyboardHeight: KeyboardHeight
        get() = KeyboardHeight.entries.firstOrNull { it.name == get("keyboard_height") } ?: KeyboardHeight.Standard
        set(value) = put("keyboard_height", value.name)

    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(value) { prefs.edit().putBoolean("haptics", value).apply() }

    var suggestions: Boolean
        get() = prefs.getBoolean("predictive_suggestions", true)
        set(value) { prefs.edit().putBoolean("predictive_suggestions", value).apply() }

    var nextWord: Boolean
        get() = prefs.getBoolean("next_word_prediction", true)
        set(value) { prefs.edit().putBoolean("next_word_prediction", value).apply() }

    var automaticCapitalization: Boolean
        get() = prefs.getBoolean("automatic_capitalization", true)
        set(value) { prefs.edit().putBoolean("automatic_capitalization", value).apply() }

    var learning: Boolean
        get() = prefs.getBoolean("personalized_learning", false)
        set(value) {
            val edit = prefs.edit().putBoolean("personalized_learning", value)
            if (!value) {
                edit.remove("touch_offsets")
                calibration = null
            }
            edit.apply()
        }

    var automaticSpacing: Boolean
        get() = prefs.getBoolean("automatic_spacing", true)
        set(value) { prefs.edit().putBoolean("automatic_spacing", value).apply() }

    var spaceAfterSuggestion: Boolean
        get() = prefs.getBoolean("suggestion_space", true)
        set(value) { prefs.edit().putBoolean("suggestion_space", value).apply() }

    var cursorSuggestions: Boolean
        get() = prefs.getBoolean("cursor_suggestions", true)
        set(value) { prefs.edit().putBoolean("cursor_suggestions", value).apply() }

    var doubleSpacePeriod: Boolean
        get() = prefs.getBoolean("double_space_period", true)
        set(value) { prefs.edit().putBoolean("double_space_period", value).apply() }

    var glideTyping: Boolean
        get() = prefs.getBoolean("glide_typing", true)
        set(value) { prefs.edit().putBoolean("glide_typing", value).apply() }

    var gestureTrail: Boolean
        get() = prefs.getBoolean("gesture_trail", true)
        set(value) { prefs.edit().putBoolean("gesture_trail", value).apply() }

    var voiceTyping: Boolean
        get() = prefs.getBoolean("voice_typing", true)
        set(value) { prefs.edit().putBoolean("voice_typing", value).apply() }

    var clipboardHistory: Boolean
        get() = prefs.getBoolean("clipboard_history", false)
        set(value) {
            val edit = prefs.edit().putBoolean("clipboard_history", value)
            if (!value) edit.remove("saved_clips")
            edit.apply()
        }

    var retentionDays: Int
        get() = prefs.getInt("clip_days", 1)
        set(value) { prefs.edit().putInt("clip_days", value.coerceIn(1, 30)).apply() }

    fun clips(edit: (ClipboardShelf) -> Unit = {}): List<SavedClip> {
        if (!clipboardHistory) return emptyList()
        val old = get("saved_clips", "[]")
        val shelf = ClipboardShelf(old, System.currentTimeMillis(), retentionDays)
        edit(shelf)
        val updated = shelf.encode()
        if (old != updated) put("saved_clips", updated)
        return shelf.items
    }

    var correction: Boolean
        get() = prefs.getBoolean("correction", true)
        set(value) { prefs.edit().putBoolean("correction", value).apply() }

    val personalDictionary: Set<String>
        get() = prefs.getStringSet("personal_dictionary", emptySet()).orEmpty()

    private var historyPayload: String? = null
    private var history = TypingHistory()
    private var dictionaryOnly = PredictionProfile()
    private val profiles = mutableMapOf<TypingLanguage, PredictionProfile>()

    val hasLearnedTyping: Boolean
        get() = get("learned_typing").isNotEmpty() || get("touch_offsets").isNotEmpty() || (calibration?.dirty ?: 0) > 0

    fun predictionProfile(language: TypingLanguage): PredictionProfile {
        val dictionary = personalDictionary
        if (dictionary != dictionaryOnly.dictionary) {
            dictionaryOnly = PredictionProfile(dictionary)
            profiles.clear()
        }
        if (!learning) return dictionaryOnly
        loadLearning()
        return profiles.getOrPut(language) { history.profile(language, dictionary) }
    }

    fun learnWord(language: TypingLanguage, word: String, accepted: Boolean = false) {
        if (!learning) return
        loadLearning()
        if (history.record(language, word, accepted)) saveLearning()
    }

    fun learnedNext(language: TypingLanguage, previous: String?): Map<String, Int> {
        if (!learning || previous == null) return emptyMap()
        loadLearning()
        return history.next(language, previous)
    }

    fun learnPair(language: TypingLanguage, previous: String?, next: String) {
        if (!learning || previous == null) return
        loadLearning()
        if (history.recordPair(language, previous, next)) saveLearning()
    }

    fun rejectCorrection(language: TypingLanguage, word: String, correction: String) {
        if (!learning) return
        loadLearning()
        if (history.reject(language, word, correction)) saveLearning()
    }

    fun clearLearnedTyping() {
        calibration = null
        prefs.edit().remove("learned_typing").remove("touch_offsets").apply()
        loadLearning()
    }

    private fun loadLearning() {
        val saved = get("learned_typing")
        if (saved == historyPayload) return
        history = TypingHistory(saved)
        historyPayload = saved
        profiles.clear()
    }

    private fun saveLearning() {
        val saved = history.serialized()
        put("learned_typing", saved)
        historyPayload = saved
        profiles.clear()
    }

    fun saveDictionaryWord(raw: String, replacing: String? = null): Boolean {
        val word = OfflinePrediction.dictionaryWord(raw) ?: return false
        val current = personalDictionary
        val duplicate = current.firstOrNull { it.equals(word, ignoreCase = true) }
        if (duplicate != null && duplicate != replacing) return false
        if (replacing == null && current.size >= 250) return false
        prefs.edit().putStringSet("personal_dictionary", current - setOfNotNull(replacing) + word).apply()
        return true
    }

    fun removeDictionaryWord(word: String) {
        prefs.edit().putStringSet("personal_dictionary", personalDictionary - word).apply()
    }

    fun quickAiConsentFor(origin: String): Boolean =
        origin.isNotEmpty() && get("quick_ai_consent") == credentialPreferenceKey(origin)

    fun allowQuickAi(origin: String) {
        if (origin.isNotEmpty()) put("quick_ai_consent", credentialPreferenceKey(origin))
    }

    fun revokeQuickAi() {
        prefs.edit().remove("quick_ai_consent").apply()
    }

    var aiLanguage: String
        get() = get("ai_language", "auto")
        set(value) = put("ai_language", value)

    var favorites: List<String>
        get() = get("favorites", Communication.defaultFavorites.joinToString("|")).split('|')
            .filter { it in Communication.styles }
        set(value) = put("favorites", value.filter { it in Communication.styles }.distinct().joinToString("|"))

    var custom: String
        get() = get("custom")
        set(value) = put("custom", value.take(240))

    fun preference(key: String) = get(key, "Automatic")
    fun setPreference(key: String, value: String) = put(key, value)

    fun requestPreferences() = JSONObject().apply {
        Communication.choices.keys.forEach { key ->
            preference(key).takeUnless { it == "Automatic" }?.let { put(key, it.lowercase()) }
        }
        custom.trim().takeIf(String::isNotEmpty)?.let { put("custom", it) }
    }

    fun darkTheme() = theme == "Dark" || theme == "System" &&
        appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun clear() {
        calibration = null
        prefs.edit().clear().apply()
        loadLearning()
    }

    private fun get(key: String, fallback: String = "") = prefs.getString(key, fallback) ?: fallback
    private fun put(key: String, value: String) { prefs.edit().putString(key, value).apply() }
}
