package com.kothakeys.keyboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

class KothaIme : InputMethodService() {
    private val settings by lazy { LocalSettings(this) }
    private val phonetics by lazy {
        val overrides = assets.open("phonetic.json").bufferedReader().use { JSONObject(it.readText()) }
        val grammar = assets.open("avro/grammar.json").bufferedReader().use { JSONObject(it.readText()) }
        Phonetics(overrides, Avro(grammar))
    }
    private val predictionWorker = Executors.newSingleThreadExecutor()
    @Volatile private var prediction: OfflinePrediction? = null
    @Volatile private var touchLanguage: TouchLanguage? = null
    private val geometricTouch = TouchCalibration()
    private val touchPolicy = object : KeyboardTouchPolicy {
        private fun bank(language: TypingLanguage): String {
            val layout = if (language == TypingLanguage.Bangla) "bn-" + state.shift else "latin"
            return "$layout/${resources.configuration.orientation}/${views.bodyHeight}"
        }

        override fun resolve(x: Float, y: Float, keys: List<TouchKey>): String? {
            if (!traits.wordAssistance || content != ContentMode.Typing || panel.editing) return null
            val language = state.language
            val tag = when (language) {
                TypingLanguage.English -> "en"
                TypingLanguage.Bangla -> "bn"
                TypingLanguage.Banglish, TypingLanguage.Phonetic -> "banglish"
            }
            val prefix = if (language == TypingLanguage.Bangla) directWord else word
            val startsWord = if (language == TypingLanguage.Bangla) directStartedWord else wordAssisted
            val prior = touchLanguage?.after(tag, prefix, startsWord).orEmpty()
            return if (settings.learning) settings.touchCalibration.choose(x, y, keys, prior, bank(language))
                else geometricTouch.choose(x, y, keys, prior)
        }

        override fun accepted(x: Float, y: Float, key: TouchKey) {
            if (!settings.learning || !traits.wordAssistance || content != ContentMode.Typing || panel.editing) return
            val calibration = settings.touchCalibration
            calibration.observe(bank(state.language), key, x, y)
            if (calibration.dirty >= 32) settings.flushTouchCalibration()
        }
    }

    private var predictionJob: Future<*>? = null
    private var predictionRequest: PredictionRequest? = null
    private var predictionGeneration = 0
    private var predictionResult = emptyList<Candidate>()
    private val editor = EditorAccess()
    private val handler = Handler(Looper.getMainLooper())
    private val clipboard get() = getSystemService(ClipboardManager::class.java)
    private val inputMethods get() = getSystemService(InputMethodManager::class.java)
    private val panel by lazy {
        AiPanel(AiClient.get(this), settings, ::refreshPanel, ::updatePanelEditor, ::returnToTyping,
            ::pastedInput, ::copySuggestion, ::replace, ::insert, ::isCurrentTarget)
    }
    private lateinit var views: KeyboardViews
    private lateinit var grid: KeyboardGrid
    private var layout: LinearLayout? = null
    private var headerHost: LinearLayout? = null
    private var suggestionHost: LinearLayout? = null
    private var body: LinearLayout? = null
    private var panelEditor: TextView? = null
    private var visibleHeader: Header? = null
    private var visibleSuggestions: List<Candidate>? = null
    private var traits = EditorTraits(sensitive = true)
    private var content = ContentMode.Typing
    private var state = TypingState(TypingLanguage.English)
    private var editingTypingState: TypingState? = null
    private var languageReturnMode = ContentMode.Typing
    private var dashboardChild = false
    private var voiceAvailable = false
    private var speechLanguage = DictationLanguage.English
    private val preferredSpeechLanguages = mutableMapOf<TypingLanguage, DictationLanguage>()
    private val preferredSpeechProviders = mutableMapOf<DictationLanguage, DictationProvider>()
    private var voiceTargetRange: EditorRange? = null
    private var voicePreview: TextView? = null
    private val dictation by lazy { AndroidDictation(this, ::refreshDictation, ::insertTranscript, ::refreshVoicePreview) }
    private var lastShift = 0L
    private var word = ""
    private var wordContext = PredictionContext()
    private var wordAssisted = false
    private var directWord = ""
    private var directStartedWord = false
    private var correctionUndo: TrackedEdit? = null
    private var coldBoundary: PendingBoundary? = null
    private var autoSpace: EditorRange? = null
    private var previousSpace: EditorRange? = null
    private var spaceTime = 0L
    private var typedOriginal = ""
    private var touchAlternative: Char? = null
    private val wordHints = mutableMapOf<Int, Char>()
    private val glideDecoders = mutableMapOf<TypingLanguage, GlideDecoder>()
    private var glideEpoch = 0L
    private var glideOptions: List<Candidate> = emptyList()
    private var panelWord = ""
    private var panelRenderedWord = ""
    private var repeating = false
    private val repeatDelete = object : Runnable {
        override fun run() {
            if (!repeating) return
            delete()
            handler.postDelayed(this, 65)
        }
    }

    override fun onCreate() {
        super.onCreate()
        predictionWorker.execute {
            try {
                assets.open("touch-language.tsv").bufferedReader().use { touchLanguage = TouchLanguage(it.lineSequence()) }
            } catch (_: IOException) {
                Log.w("KothaIme", "Touch language model unavailable")
            }
            val offline = try {
                assets.open("predict.tsv").bufferedReader().use { corpus ->
                    assets.open("wordfreq.tsv").bufferedReader().use { dictionary ->
                        OfflinePrediction(corpus.lineSequence(), dictionary.lineSequence())
                    }
                }
            } catch (error: IOException) {
                Log.w("KothaIme", "Bundled typing data is unavailable", error)
                return@execute
            }
            prediction = offline
            handler.post {
                if (!predictionWorker.isShutdown) {
                    completeColdBoundary(offline)
                    invalidatePrediction()
                    renderSuggestions()
                }
            }
        }
    }

    override fun onDestroy() {
        invalidatePrediction()
        stopVoice()
        settings.flushTouchCalibration()
        predictionWorker.shutdownNow()
        stopRepeat()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        updateDesign(KeyboardViews(this, KeyboardColors.from(settings.darkTheme()), settings.keyboardHeight))
        headerHost = views.vertical()
        suggestionHost = views.vertical()
        body = views.vertical()
        visibleHeader = null
        visibleSuggestions = null
        return views.vertical().apply {
            layout = this
            id = R.id.keyboard_surface
            val side = views.dp(2)
            val top = views.dp(2)
            val bottom = views.dp(4)
            setPadding(side, top, side, bottom)
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val safe = insets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.mandatorySystemGestures() or
                        WindowInsetsCompat.Type.displayCutout()
                )
                view.setPadding(side + safe.left, top, side + safe.right, bottom + safe.bottom)
                renderHeader()
                insets
            }
            addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) renderHeader()
            }
            doOnAttach { ViewCompat.requestApplyInsets(it) }
            setBackgroundColor(views.colors.background)
            addView(headerHost, LinearLayout.LayoutParams(-1, views.dp(views.headerHeight)))
            addView(suggestionHost, LinearLayout.LayoutParams(-1, views.dp(views.suggestionHeight)))
            addView(body, LinearLayout.LayoutParams(-1, views.dp(views.bodyHeight)))
            render()
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        resetUi()
        traits = EditorTraits.from(attribute)
        editor.update(attribute?.initialSelStart ?: -1, attribute?.initialSelEnd ?: -1)
        render()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        voiceAvailable = traits.aiAllowed && settings.voiceTyping
        val design = KeyboardViews(this, KeyboardColors.from(settings.darkTheme()), settings.keyboardHeight)
        if (layout != null && (views.colors != design.colors || views.bodyHeight != design.bodyHeight)) {
            updateDesign(design)
            layout?.setBackgroundColor(views.colors.background)
            visibleHeader = null
            visibleSuggestions = null
        }
        render()
    }

    private fun updateDesign(design: KeyboardViews) {
        views = design
        grid = KeyboardGrid(views, ::type, ::toggleShift, ::changeLayer, ::cycleLanguage, ::showLanguages,
            ::delete, ::startRepeat, ::stopRepeat, ::enter, { open(ContentMode.Emoji) }, { touchAlternative = it },
            ::acceptGlide, { settings.glideTyping }, { settings.gestureTrail }, ::move, touchPolicy)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        (body?.getChildAt(0) as? LetterGestureView)?.clearPresses()
        stopRepeat()
        settings.flushTouchCalibration()
        coldBoundary = null
        finishWord()
        returnToTyping()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        resetUi()
        traits = EditorTraits(sensitive = true)
        editor.update(-1, -1)
        render()
        super.onFinishInput()
    }

    override fun onWindowHidden() {
        (body?.getChildAt(0) as? LetterGestureView)?.clearPresses()
        if (content == ContentMode.Voice) returnToTyping()
        super.onWindowHidden()
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        editor.update(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val connection = currentInputConnection
        if (content == ContentMode.Voice && dictation.active &&
            voiceTargetRange?.matches(connection?.let { editor.editSnapshot(it) }) != true
        ) {
            dictation.interrupt("The editor or cursor changed. Dictate again at the new cursor.")
        }
        connection ?: return
        val cursorLeftComposition = word.isNotEmpty() && candidatesEnd < 0 &&
            (newSelStart != oldSelStart || newSelEnd != oldSelEnd) && beforeCursor(connection)?.endsWith(displayedWord()) != true
        if (word.isNotEmpty() && (newSelStart != newSelEnd || candidatesEnd >= 0 && newSelStart != candidatesEnd || cursorLeftComposition)) {
            forgetWord()
            connection.finishComposingText()
        }
        if (directWord.isNotEmpty() && (newSelStart != newSelEnd || newSelStart < oldSelStart ||
            newSelStart != oldSelStart && beforeCursor(connection)?.endsWith(directWord) != true)) directWord = ""
        if (content.isAi) panel.hostChanged()
        if (correctionUndo != null || autoSpace != null || previousSpace != null) {
            val snapshot = if (traits.wordAssistance) editor.editSnapshot(connection, proveWordEnd =
                correctionUndo?.after?.needsEndProof == true || autoSpace?.needsEndProof == true) else null
            if (correctionUndo?.after?.matches(snapshot) != true) correctionUndo = null
            if (autoSpace?.matches(snapshot) != true) autoSpace = null
            if (previousSpace?.matches(snapshot) != true) previousSpace = null
        }
        renderSuggestions()
    }

    private fun resetUi() {
        stopVoice()
        invalidateGlide()
        stopRepeat()
        autoSpace = null
        previousSpace = null
        touchAlternative = null
        panel.reset()
        invalidatePrediction()
        directWord = ""
        clearPanelWord()
        forgetWord()
        content = ContentMode.Typing
        state = TypingState(settings.typingLanguage)
        editingTypingState = null
        languageReturnMode = ContentMode.Typing
        dashboardChild = false
        lastShift = 0L
        correctionUndo = null
    }

    private fun render() {
        renderHeader()
        renderSuggestions()
        renderBody()
    }

    private fun renderHeader() {
        val host = headerHost ?: return
        val root = layout ?: return
        val width = if (root.width > 0) root.width - root.paddingLeft - root.paddingRight
            else resources.displayMetrics.widthPixels - root.paddingLeft - root.paddingRight
        val slots = (width / views.dp(44)).coerceAtLeast(1)
        val header = Header(content, panel.editing, traits, slots, voiceAvailable, dashboardChild, languageReturnMode)
        if (header == visibleHeader) return
        visibleHeader = header
        panelEditor = null
        host.removeAllViews()
        val row = views.horizontal()
        when {
            panel.editing && content.isAi -> {
                panelEditor = views.label(panel.editorLabel, 15f).apply {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.START
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(views.dp(7), 0, views.dp(5), 0)
                }
                views.gridItem(row, checkNotNull(panelEditor), 3.6f)
                views.gridItem(row, views.key("Done", "Done editing", accented = true, fontSize = 13f) { panel.finishEditing() }, 1f)
            }
            content != ContentMode.Typing -> {
                val tools = content == ContentMode.More
                val nested = dashboardChild || content == ContentMode.Language && languageReturnMode == ContentMode.More
                val title = when (content) {
                    ContentMode.More -> "Tools"
                    ContentMode.Language -> "Typing language"
                    else -> checkNotNull(content.icon).description
                }
                val icon = if (tools) ToolbarIcon.Close else ToolbarIcon.Back
                val description = if (nested && !tools) "Back to tools" else icon.description
                val close = views.toolIcon(icon, description, tools, ::returnFromPanel)
                if (tools) row.addView(views.label(title, 17f, strong = true).apply {
                    setPaddingRelative(views.dp(12), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(close, LinearLayout.LayoutParams(views.dp(48), -1))
                if (!tools) row.addView(views.label(title, 17f, strong = true))
            }
            else -> renderActions(row, slots)
        }
        host.addView(row, LinearLayout.LayoutParams(-1, -1))
    }

    private fun renderActions(row: LinearLayout, slots: Int) {
        if (!traits.aiAllowed) {
            row.addView(views.toolIcon(ToolbarIcon.More, ToolbarIcon.More.description, true) { open(ContentMode.More) },
                LinearLayout.LayoutParams(views.dp(48), -1))
            val label = if (traits.sensitive) "Private field" else if (traits.numeric) "Numbers" else "Email / URL"
            row.addView(views.label(label, 13f), LinearLayout.LayoutParams(0, -2, 1f))
            return
        }
        val shown = toolbarModes(slots)
        shown.forEach { target ->
            val icon = checkNotNull(target.icon)
            views.gridItem(row, views.toolIcon(icon, icon.description, target.isAi || target == ContentMode.More) {
                open(target)
            })
        }
    }

    private fun toolbarModes(slots: Int): List<ContentMode> {
        val end = if (voiceAvailable && settings.voiceTyping && slots > 1) listOf(ContentMode.Voice) else emptyList()
        val main = (PRIMARY + UTILITIES).take((slots - 1 - end.size).coerceAtLeast(0))
        return listOf(ContentMode.More) + main + end
    }

    private fun renderSuggestions() {
        val host = suggestionHost ?: return
        val reserveStrip = content == ContentMode.Typing && traits.wordAssistance
        val show = reserveStrip && state.layer == KeyLayer.Alphabet && (settings.suggestions || correctionUndo != null)
        host.visibility = if (reserveStrip) View.VISIBLE else View.GONE
        val stripPixels = if (!reserveStrip && traits.wordAssistance) host.layoutParams.height else 0
        val bodyHeight = views.dp(views.bodyHeight) + stripPixels
        body?.let { if (it.layoutParams.height != bodyHeight) it.layoutParams = LinearLayout.LayoutParams(-1, bodyHeight) }
        val suggestions = if (show) candidates() else emptyList()
        if (visibleSuggestions == suggestions) return
        visibleSuggestions = suggestions
        host.removeAllViews()
        if (suggestions.isEmpty()) return
        val row = views.horizontal()
        val slots = if (suggestions.first().undo)
            listOf(suggestions.getOrNull(1), suggestions.first(), suggestions.getOrNull(2))
            else suggestions
        for (index in 0..2) {
            if (index != 0) {
                row.addView(View(this).apply {
                    setBackgroundColor(views.colors.secondary)
                    alpha = 0.3f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(views.dp(1), views.dp(16)))
            }
            val candidate = slots.getOrNull(index)
            if (candidate == null) views.gridSpacer(row, 1f)
            else {
                val name = if (candidate.undo) "Undo" else "Suggestion ${candidate.label}"
                views.gridItem(row, views.suggestion(candidate.label, name, undo = candidate.undo) {
                    acceptCandidate(candidate)
                })
            }
        }
        host.addView(row, fill())
    }

    private fun renderBody() {
        val host = body ?: return
        host.removeAllViews()
        when {
            content.isAi && !panel.editing && traits.aiAllowed -> panel.render(host, views)
            content == ContentMode.Emoji && !traits.sensitive && !traits.numeric -> host.addView(grid.emojis(enterLabel()), fill())
            content == ContentMode.Clipboard -> renderClipboard(host)
            content == ContentMode.More -> renderMore(host)
            content == ContentMode.Language -> renderLanguages(host)
            content == ContentMode.Theme -> renderTheme(host)
            content == ContentMode.TextEditing -> renderTextEditing(host)
            content == ContentMode.Layout -> renderLayouts(host)
            content == ContentMode.Voice -> renderVoice(host)
            else -> host.addView(grid.layout(activeState(), traits, enterLabel(), panel.editing), fill())
        }
    }

    private fun activeState() = if (traits.address || traits.sensitive) state.copy(language = TypingLanguage.English) else state

    private fun fill() = LinearLayout.LayoutParams(-1, -1)

    private fun open(target: ContentMode) {
        invalidateGlide()
        if ((target.isAi || target == ContentMode.Clipboard || target == ContentMode.Voice) && !traits.aiAllowed) return
        if (target == ContentMode.Voice && !settings.voiceTyping) return
        if (target == ContentMode.Emoji && (traits.sensitive || traits.numeric)) return
        feedback()
        stopRepeat()
        if (target.isAi) {
            correctionUndo = null
            finishWord()
        }
        if (content == ContentMode.Voice && target != ContentMode.Voice) stopVoice()
        if (target == ContentMode.Voice) {
            speechLanguage = preferredSpeechLanguages[state.language]
                ?: if (state.language == TypingLanguage.English) DictationLanguage.English else DictationLanguage.Bangla
        }
        val fromTools = content == ContentMode.More
        if (content.isAi && !target.isAi) panel.reset()
        content = target
        dashboardChild = fromTools && target != ContentMode.More
        if (target.isAi) {
            val draft = currentInputConnection?.let { editor.snapshot(it) }
                ?.target(draftAllowed = Build.VERSION.SDK_INT >= 34)
            panel.show(target, draft)
        }
        render()
        if (target == ContentMode.Voice && traits.wordAssistance && dictation.permitted) {
            preferredSpeechProvider()?.let(::startVoice)
        }
    }

    private fun returnFromPanel() {
        if (content == ContentMode.Voice) stopVoice()
        when {
            content == ContentMode.Language && languageReturnMode != ContentMode.Typing -> content = languageReturnMode
            dashboardChild -> {
                if (content.isAi) resetPanel()
                content = ContentMode.More
            }
            else -> {
                returnToTyping()
                return
            }
        }
        dashboardChild = false
        render()
    }

    private fun returnToTyping() {
        if (content == ContentMode.Voice) stopVoice()
        stopRepeat()
        resetPanel()
        content = ContentMode.Typing
        dashboardChild = false
        render()
    }

    private fun resetPanel() {
        editingTypingState?.let { state = it }
        editingTypingState = null
        clearPanelWord()
        panel.reset()
    }

    private fun refreshPanel() {
        if (!content.isAi) return
        if (panel.editing && editingTypingState == null) {
            editingTypingState = state
            state = TypingState(state.language)
            clearPanelWord()
        } else if (!panel.editing && editingTypingState != null) {
            state = checkNotNull(editingTypingState)
            editingTypingState = null
            clearPanelWord()
        }
        render()
    }

    private fun updatePanelEditor() {
        panelEditor?.text = panel.editorLabel
    }

    private fun renderMore(host: LinearLayout) {
        val tools = buildList<Triple<String, ToolbarIcon, () -> Unit>> {
            add(Triple("Theme", ToolbarIcon.Theme) { open(ContentMode.Theme) })
            if (traits.aiAllowed) add(Triple("Clipboard", ToolbarIcon.Clipboard) { open(ContentMode.Clipboard) })
            if (!traits.sensitive && !traits.numeric) add(Triple("Emoji", ToolbarIcon.Emoji) { open(ContentMode.Emoji) })
            if (!traits.sensitive && !traits.numeric && !traits.address) {
                add(Triple("Typing language", ToolbarIcon.Language, ::showLanguages))
            }
            add(Triple("Text editing", ToolbarIcon.Edit) { open(ContentMode.TextEditing) })
            add(Triple("Keyboard layout", ToolbarIcon.Layout) { open(ContentMode.Layout) })
            if (traits.aiAllowed && settings.voiceTyping) add(Triple("Voice input", ToolbarIcon.Voice) { open(ContentMode.Voice) })
            add(Triple("Settings", ToolbarIcon.Settings, ::openSettings))
            if (traits.aiAllowed) {
                val visible = toolbarModes(visibleHeader?.slots ?: 8)
                PRIMARY.filterNot { it in visible }.forEach { choice ->
                    val icon = checkNotNull(choice.icon)
                    add(Triple(icon.description, icon) { open(choice) })
                }
            }
        }
        val rows = tools.chunked(2)
        val box = views.vertical().apply { setPadding(views.dp(5), 0, views.dp(5), views.dp(4)) }
        rows.forEach { pair ->
            views.rowFill(box, views.horizontal().apply {
                pair.forEach { (title, icon, action) -> views.gridItem(this, views.dashboardTool(title, icon, action)) }
                if (pair.size == 1) views.gridSpacer(this, 1f)
            })
        }
        repeat((4 - rows.size).coerceAtLeast(0)) { views.rowFill(box, View(this)) }
        host.addView(box, fill())
    }

    private fun renderTextEditing(host: LinearLayout) = utility(host) { box ->
        undoInPanel(box)
        if (traits.wordAssistance) box.addView(views.action("Clear draft") {
            val connection = currentInputConnection ?: return@action
            finishWord()
            val sample = editor.editSnapshot(connection, proveWordEnd = true) ?: return@action
            val full = connection.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return@action
            if (full.startOffset != 0 || full.partialStartOffset >= 0 || full.partialEndOffset >= 0 ||
                sample.offset != 0 || sample.text.length !in 1..1600 || full.text?.toString() != sample.text) return@action
            val target = sample.range(0, sample.text.length) ?: return@action
            if (applyEdit(connection, target, "")) renderBody()
        })
        box.addView(views.horizontal().apply {
            views.equal(this, views.action("←", "Move cursor left") { feedback(); move(false) })
            views.equal(this, views.action("→", "Move cursor right") { feedback(); move(true) })
        })
        if (!traits.sensitive) box.addView(views.action("Select all") { contextAction(android.R.id.selectAll) })
    }

    private fun renderTheme(host: LinearLayout) = utility(host) { box ->
        box.addView(views.horizontal().apply {
            listOf("System", "Light", "Dark").forEach { theme ->
                views.equal(this, views.action(theme, accent = settings.theme == theme) {
                    settings.theme = theme
                    updateDesign(KeyboardViews(this@KothaIme, KeyboardColors.from(settings.darkTheme()), settings.keyboardHeight))
                    layout?.setBackgroundColor(views.colors.background)
                    visibleHeader = null
                    visibleSuggestions = null
                    render()
                })
            }
        })
    }

    private fun renderLayouts(host: LinearLayout) = utility(host) { box ->
        if (!traits.numeric) {
            listOf("Alphabet", "Symbols", "Secondary symbols", "Numeric keypad").chunked(2).forEachIndexed { row, titles ->
                box.addView(views.horizontal().apply {
                    titles.forEachIndexed { column, title ->
                        val layer = KeyLayer.entries[row * 2 + column]
                        views.equal(this, views.action(title, accent = state.layer == layer) {
                            content = ContentMode.Typing
                            dashboardChild = false
                            changeLayer(layer)
                        })
                    }
                })
            }
        }
        box.addView(views.action("Switch system keyboard") { inputMethods.showInputMethodPicker() })
    }

    private fun openSettings() {
        requestHideSelf(0)
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.OPEN_SETTINGS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun renderClipboard(host: LinearLayout) = utility(host) { box ->
        box.addView(views.label("Use Android’s clipboard in this field."))
        undoInPanel(box)
        box.addView(views.action("Paste clipboard", accent = true) { contextAction(android.R.id.paste) })
        box.addView(views.horizontal().apply {
            views.equal(this, views.action("Copy selection") { contextAction(android.R.id.copy) })
            views.equal(this, views.action("Cut selection") { contextAction(android.R.id.cut) })
            views.equal(this, views.action("Select all") { contextAction(android.R.id.selectAll) })
        })
        if (settings.clipboardHistory && traits.wordAssistance) {
            box.addView(views.action("Save clipboard item") {
                val clip = clipboard.primaryClip
                if (clip != null && clip.itemCount > 0 &&
                    clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") != true) {
                    clip.getItemAt(0).text?.let { text -> settings.clips { it.save(text.toString()) } }
                }
                renderBody()
            })
            val saved = settings.clips()
            saved.forEach { clip ->
                box.addView(views.action(clip.text.take(60), "Insert saved clip ${clip.text.take(40)}") {
                    val connection = currentInputConnection ?: return@action
                    val snapshot = editor.editSnapshot(connection) ?: return@action
                    val target = snapshot.range(snapshot.start, snapshot.end) ?: return@action
                    if (applyEdit(connection, target, clip.text)) returnToTyping()
                })
                box.addView(views.horizontal().apply {
                    views.equal(this, views.action(if (clip.pinned) "Unpin" else "Pin") {
                        settings.clips { it.pin(clip.text) }; renderBody()
                    })
                    views.equal(this, views.action("Delete clip") {
                        settings.clips { it.remove(clip.text) }; renderBody()
                    })
                })
            }
            if (saved.isNotEmpty()) box.addView(views.action("Clear saved clips") {
                settings.clips { it.clear() }; renderBody()
            })
        }
    }

    private fun editSelected(connection: InputConnection): EditorRange? {
        if (!traits.wordAssistance) return null
        val sample = editor.editSnapshot(connection) ?: return null
        return sample.range(sample.start, sample.end)?.takeIf { it.value.length in 1..1600 }
    }

    private fun undoInPanel(box: LinearLayout) {
        if (correctionUndo != null) box.addView(views.action("Undo") {
            currentInputConnection?.let { undoCorrection(it, keepDelimiter = true) }
            render()
        })
    }

    private fun showLanguages() {
        correctionUndo = null
        finishWord()
        languageReturnMode = content
        content = ContentMode.Language
        render()
    }

    private fun renderLanguages(host: LinearLayout) = utility(host) { box ->
        val choices = listOf("English", "Direct Bangla", "Bangla phonetic", "Raw Banglish")
        TypingLanguage.entries.forEachIndexed { index, language ->
            box.addView(views.action(choices[index], accent = language == state.language) { selectLanguage(language) })
        }
    }

    @Suppress("DEPRECATION") // Some Android voice providers publish only the legacy locale field.
    private fun voiceTarget(): Pair<String, InputMethodSubtype>? {
        if (Build.VERSION.SDK_INT < 28) return null
        val preferred = when (speechLanguage) {
            DictationLanguage.English -> "en"
            DictationLanguage.Bangla -> "bn"
            DictationLanguage.Mixed -> if (state.language == TypingLanguage.English) "en" else "bn"
        }
        val voices = inputMethods.enabledInputMethodList.flatMap { method ->
            inputMethods.getEnabledInputMethodSubtypeList(method, true)
                .filter { it.mode.equals("voice", ignoreCase = true) }
                .map { method.id to it }
        }
        return voices.firstOrNull { (_, subtype) ->
            val locale = subtype.languageTag.ifBlank { subtype.locale.replace('_', '-') }
            Locale.forLanguageTag(locale).language == preferred
        } ?: voices.firstOrNull()
    }

    private fun preferredSpeechProvider(): DictationProvider? = when (preferredSpeechProviders[speechLanguage]) {
        DictationProvider.AndroidService -> DictationProvider.AndroidService.takeIf { dictation.androidServiceAvailable }
        DictationProvider.OnDevice, null -> DictationProvider.OnDevice.takeIf { dictation.onDeviceAvailable }
    }

    private fun renderVoice(host: LinearLayout) = utility(host) { box ->
        voicePreview = null
        if (dictation.active) {
            box.addView(views.label(dictation.status, 16f, strong = true))
            val preview = views.label("").apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            }
            voicePreview = preview
            refreshVoicePreview(dictation.partial)
            box.addView(preview)
            if (dictation.mayStop) box.addView(views.action("Stop listening", accent = true) { dictation.stop() })
            box.addView(views.action("Cancel dictation", run = ::returnToTyping))
            box.addView(views.action("Voice options") { stopVoice(); renderBody() })
            return@utility
        }
        if (dictation.status.isNotEmpty()) box.addView(views.label(dictation.status))
        val onDevice = traits.wordAssistance && dictation.onDeviceAvailable
        val systemService = traits.wordAssistance && dictation.androidServiceAvailable
        if (onDevice || systemService) {
            val languages = DictationLanguage.entries.filter { it != DictationLanguage.Mixed || Build.VERSION.SDK_INT >= 34 }
            box.addView(views.chips(languages.map { it.label }, speechLanguage.label) { label ->
                speechLanguage = languages.first { it.label == label }
                preferredSpeechLanguages[state.language] = speechLanguage
                stopVoice()
                renderBody()
            })
            if (!dictation.permitted) {
                box.addView(views.action("Allow microphone", accent = true) {
                    startActivity(Intent(this, VoicePermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
                box.addView(views.action("KothaKey app permissions") {
                    val app = Uri.fromParts("package", packageName, null)
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
            } else {
                if (onDevice) box.addView(views.action("Dictate on device", accent = true) {
                    startVoice(DictationProvider.OnDevice)
                })
                if (systemService) {
                    box.addView(views.label("The Android speech service may process audio online."))
                    box.addView(views.action("Dictate with Android speech", accent = !onDevice) {
                        startVoice(DictationProvider.AndroidService)
                    })
                }
            }
        }
        val voice = voiceTarget()
        if (voice != null && Build.VERSION.SDK_INT >= 28) {
            box.addView(views.action("Start voice input") {
                val started = runCatching { switchInputMethod(voice.first, voice.second) }.isSuccess
                if (!started) inputMethods.showInputMethodPicker()
            })
        } else {
            if (!onDevice && !systemService) box.addView(views.label("Enable a voice keyboard in Android settings to dictate."))
            box.addView(views.action("Open Android keyboard settings") {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }
    }

    private fun startVoice(provider: DictationProvider) {
        if (content != ContentMode.Voice || !traits.wordAssistance || !settings.voiceTyping) return
        finishWord()
        val sample = currentInputConnection?.let { editor.editSnapshot(it) }
        val range = sample?.range(sample.start, sample.end)
            ?: return dictation.interrupt("This editor could not confirm the current cursor or selection.")
        voiceTargetRange = range
        preferredSpeechProviders[speechLanguage] = provider
        dictation.start(speechLanguage, provider)
    }

    private fun refreshDictation() {
        if (!dictation.active) voiceTargetRange = null
        if (content == ContentMode.Voice) renderBody()
    }

    private fun refreshVoicePreview(text: String) {
        voicePreview?.apply {
            this.text = text
            visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun stopVoice() {
        dictation.cancel()
        voiceTargetRange = null
        voicePreview = null
    }

    private fun insertTranscript(text: String): Boolean {
        val range = voiceTargetRange ?: return false
        voiceTargetRange = null
        if (!traits.wordAssistance || content != ContentMode.Voice) return false
        val connection = currentInputConnection ?: return false
        if (!applyEdit(connection, range, transcriptAtCursor(text, range.left, range.right))) return false
        returnToTyping()
        return true
    }

    private fun utility(host: LinearLayout, populate: (LinearLayout) -> Unit) {
        val box = views.vertical().apply { setPadding(views.dp(6), 0, views.dp(6), views.dp(4)) }
        populate(box)
        host.addView(views.scrollPanel(box))
    }

    private fun cycleLanguage() {
        val next = TypingLanguage.entries[(state.language.ordinal + 1) % TypingLanguage.entries.size]
        selectLanguage(next)
    }

    private fun selectLanguage(language: TypingLanguage) {
        invalidateGlide()
        correctionUndo = null
        finishWord()
        clearPanelWord()
        feedback()
        state = TypingState(language)
        if (editingTypingState == null) settings.typingLanguage = language
        if (content == ContentMode.Language) {
            content = if (languageReturnMode == ContentMode.More) ContentMode.Typing else languageReturnMode
        }
        render()
    }

    private fun changeLayer(layer: KeyLayer) {
        invalidateGlide()
        stopRepeat()
        // Keep the active word when opening punctuation, so its final symbol can commit a correction.
        if (layer == KeyLayer.Numbers) finishWord()
        clearPanelWord()
        state = state.copy(layer = layer, shift = state.language == TypingLanguage.Bangla && state.shift)
        render()
    }

    private fun toggleShift() {
        feedback()
        if (activeState().language == TypingLanguage.Bangla) {
            state = state.copy(shift = !state.shift)
        } else {
            val now = SystemClock.uptimeMillis()
            state = when {
                state.caps -> state.copy(caps = false, shift = false)
                state.shift && now - lastShift < 450 -> state.copy(caps = true, shift = false)
                else -> state.copy(shift = !state.shift)
            }
            lastShift = now
            val deck = body?.getChildAt(0)
            if (deck != null && grid.updateAlphabetCase(deck, state.shift || state.caps, caps = state.caps)) return
        }
        renderBody()
    }

    private fun startRepeat() {
        repeating = true
        repeatDelete.run()
    }

    private fun type(value: String) {
        invalidateGlide()
        val hint = touchAlternative
        touchAlternative = null
        feedback()
        if (panel.editing) {
            typeInPanel(value)
            releaseShift()
            return
        }
        val connection = currentInputConnection ?: return
        correctionUndo = null
        if (handleSpacing(connection, value)) {
            renderSuggestions()
            return
        }
        val language = state.language
        val composingLetter = value.length == 1 && value[0].lowercaseChar() in 'a'..'z'
        val composingApostrophe = language == TypingLanguage.English && word.lastOrNull()?.isLetter() == true &&
            (value == "'" || value == "’")
        val useComposition = (composingLetter || composingApostrophe) && state.layer == KeyLayer.Alphabet &&
            content == ContentMode.Typing && when (language) {
                TypingLanguage.Phonetic -> traits.aiAllowed
                TypingLanguage.English, TypingLanguage.Banglish -> traits.wordAssistance
                TypingLanguage.Bangla -> false
            }
        if (useComposition) {
            if (word.length >= 64) finishWord()
            val first = word.isEmpty()
            if (first && traits.wordAssistance) {
                val before = beforeCursor(connection)
                wordAssisted = before != null && startsIndependentWord(before)
                wordContext = if (wordAssisted && before != null) OfflinePrediction.contextBefore(before) else PredictionContext()
            }
            val input = if (first && language == TypingLanguage.English && wordContext.sentenceStart &&
                settings.automaticCapitalization) value.uppercase(Locale.ROOT) else value
            if (hint != null && composingLetter) wordHints[word.length] = hint
            typedOriginal += value
            word += input
            if (!connection.setComposingText(displayedWord(), 1)) {
                connection.finishComposingText()
                connection.commitText(input, 1)
                forgetWord()
            }
        } else if (traits.wordAssistance && content == ContentMode.Typing && (value == " " || value == "\n" || value in punctuation)) {
            commitBoundary(connection, value)
        } else if (language == TypingLanguage.Bangla && content == ContentMode.Typing && state.layer == KeyLayer.Alphabet &&
            traits.wordAssistance && value.all { it in '\u0980'..'\u09ff' && !it.isDigit() || it in "\u200c\u200d" }) {
            if (directWord.isEmpty()) directStartedWord = beforeCursor(connection)?.let(::startsIndependentWord) == true
            if (connection.commitText(value, 1)) directWord = (directWord + value).takeLast(48)
        } else {
            finishWord()
            connection.commitText(value, 1)
        }
        if (value == " " && settings.doubleSpacePeriod && traits.wordAssistance) {
            val sample = editor.editSnapshot(connection)
            previousSpace = sample?.takeIf { it.start == it.end && it.start >= 2 && it.text[it.start - 1] == ' ' &&
                (it.text[it.start - 2].isLetterOrDigit() || it.text[it.start - 2] in '\u0980'..'\u09ff') }
                ?.let { it.range(it.start - 1, it.start) }
            spaceTime = SystemClock.uptimeMillis()
        }
        releaseShift()
        renderSuggestions()
    }

    private fun handleSpacing(connection: InputConnection, value: String): Boolean {
        val inserted = autoSpace
        autoSpace = null
        val prior = previousSpace
        previousSpace = null
        if (!traits.wordAssistance) return false
        if (inserted != null && (value == " " || value in punctuation) && inserted.matches(editor.editSnapshot(connection, proveWordEnd = inserted.needsEndProof))) {
            return value == " " || editor.replaceRange(connection, inserted, value)
        }
        if (value == " " && prior != null && settings.doubleSpacePeriod &&
            SystemClock.uptimeMillis() - spaceTime in 0..700) {
            val mark = if (state.language == TypingLanguage.Bangla || state.language == TypingLanguage.Phonetic) "। " else ". "
            return applyEdit(connection, prior, mark)
        }
        return false
    }

    private fun startsIndependentWord(before: String): Boolean {
        if (OfflinePrediction.protectedTokenPrefix(before)) return false
        return before.lastOrNull()?.let { !it.isLetterOrDigit() && it !in ".-'’" } ?: true
    }

    private fun commitBoundary(connection: InputConnection, delimiter: String) {
        val language = state.language
        // Some editors finish composition between keystrokes. The strip then tracks a word by range.
        // Space must use the same word, only while the caret is still at its witnessed end.
        val tracked = predictionRequest?.direct?.takeIf {
            word.isEmpty() && language == TypingLanguage.English && settings.correction &&
                it.selectionStart == it.selectionEnd && it.selectionEnd == it.start + it.value.length
        }
        val visible = displayedWord()
        val composing = if (wordAssisted) editor.composingWord(connection, visible) else null
        val snapshot = if (composing == null && (wordAssisted || directWord.isNotEmpty() || tracked != null))
            editor.editSnapshot(connection, proveWordEnd = tracked?.needsEndProof == true) else null
        val completed = tracked?.takeIf { it.matches(snapshot) }
        val raw = completed?.value ?: word
        val range = composing ?: completed ?: if (visible.isNotEmpty() && snapshot != null && snapshot.start == snapshot.end &&
            snapshot.start >= visible.length && snapshot.text.substring(0, snapshot.start).endsWith(visible)) {
            snapshot.range(snapshot.start - visible.length, snapshot.start)
        } else null
        val safeBoundary = range != null && range.right.firstOrNull()?.let { !it.isLetterOrDigit() && it !in "@._/" } != false
        val context = if (completed != null) predictionRequest?.context ?: PredictionContext()
            else wordContext.copy(allowSegmentation = settings.automaticSpacing, touchHints = wordHints.toMap())
        val model = prediction
        val corrected = if (safeBoundary && settings.correction && language == TypingLanguage.English) {
            model?.autocorrect(language, raw, context, settings.predictionProfile(language))
        } else null
        val learn = raw.takeIf { wordAssisted && safeBoundary }?.let { corrected ?: visible }
            ?: directWord.takeIf { it.isNotEmpty() && snapshot?.wordAtCursor()?.range?.value == it }
        val preceding = if (raw.isNotEmpty()) context.previous else snapshot?.wordAtCursor()?.before?.let(OfflinePrediction::contextBefore)?.previous
        val literal = completed?.value ?: typedOriginal
        if (range != null && safeBoundary && (corrected != null || language == TypingLanguage.English && literal != raw)) {
            val replacement = (corrected ?: visible) + delimiter
            // Commit the correction and delimiter together, as a normal final IME composition.
            val committed = if (composing != null) connection.commitText(replacement, 1)
                else editor.replaceRange(connection, range, replacement)
            if (committed) {
                correctionUndo = TrackedEdit(range.after(replacement), literal + delimiter, literal,
                    rejection = corrected?.let { raw to it })
                forgetWord()
                return
            }
        }
        finishWord()
        if (!connection.commitText(delimiter, 1)) return
        if (model == null && language == TypingLanguage.English && settings.correction &&
            range != null && safeBoundary && raw.isNotEmpty()) {
            coldBoundary = PendingBoundary(range.after(visible.ifEmpty { raw } + delimiter), raw, literal, delimiter, context)
        } else if (learn != null) {
            settings.learnWord(language, learn)
            settings.learnPair(language, preceding, learn)
        }
    }

    // Predictions load off the input thread. A cold start may finish after Space has already
    // committed a literal word. Only the most recent untouched editor range may be revisited.
    private fun completeColdBoundary(model: OfflinePrediction) {
        val boundary = coldBoundary ?: return
        coldBoundary = null
        if (!isInputViewShown || !traits.wordAssistance || !settings.correction ||
            state.language != TypingLanguage.English || content != ContentMode.Typing) return
        val connection = currentInputConnection ?: return
        val range = boundary.range
        if (!range.matches(editor.editSnapshot(connection, range.needsEndProof))) return
        val language = TypingLanguage.English
        val corrected = model.autocorrect(language, boundary.raw, boundary.context, settings.predictionProfile(language))
        if (corrected == null) {
            settings.learnWord(language, boundary.raw)
            settings.learnPair(language, boundary.context.previous, boundary.raw)
            return
        }
        val replacement = corrected + boundary.delimiter
        if (editor.replaceRange(connection, range, replacement)) {
            correctionUndo = TrackedEdit(range.after(replacement), boundary.literal + boundary.delimiter,
                boundary.literal, rejection = boundary.raw to corrected)
        }
    }

    private fun displayedWord() = if (state.language == TypingLanguage.Phonetic) phonetics.candidates(word).firstOrNull().orEmpty() else word

    private fun typeInPanel(value: String) {
        if (state.language == TypingLanguage.Phonetic && value.length == 1 && value[0].lowercaseChar() in 'a'..'z') {
            if (panelWord.length >= 64) clearPanelWord()
            updatePanelWord(panelWord + value)
        } else {
            clearPanelWord()
            panel.type(value)
        }
    }

    private fun updatePanelWord(raw: String) {
        val next = phonetics.candidates(raw).firstOrNull().orEmpty()
        if (panel.replaceTail(panelRenderedWord, next)) {
            panelWord = raw
            panelRenderedWord = next
        }
    }

    private fun clearPanelWord() {
        panelWord = ""
        panelRenderedWord = ""
    }

    private fun releaseShift() {
        if (state.shift && state.layer == KeyLayer.Alphabet && content != ContentMode.Emoji && state.language != TypingLanguage.Bangla) {
            state = state.copy(shift = false)
            val deck = body?.getChildAt(0)
            if (deck == null || !grid.updateAlphabetCase(deck, activeState().caps)) renderBody()
        }
    }

    private fun delete() {
        invalidateGlide()
        feedback()
        if (panel.editing) {
            if (panelWord.isEmpty()) panel.delete(editor::lastGraphemeLength)
            else updatePanelWord(panelWord.dropLast(1))
            return
        }
        val connection = currentInputConnection ?: return
        if (undoCorrection(connection, keepDelimiter = false)) {
            renderSuggestions()
            return
        }
        if (word.isNotEmpty()) {
            wordHints.remove(word.lastIndex)
            typedOriginal = typedOriginal.dropLast(1)
            word = word.dropLast(1)
            connection.setComposingText(displayedWord(), 1)
            if (word.isEmpty()) {
                connection.finishComposingText()
                forgetWord()
            }
        } else {
            directWord = ""
            val selection = editSelected(connection)
            if (selection == null || !applyEdit(connection, selection, "")) editor.delete(connection, traits.sensitive)
        }
        renderSuggestions()
    }

    private fun enter() {
        invalidateGlide()
        feedback()
        if (panel.editing) {
            typeInPanel("\n")
            return
        }
        correctionUndo = null
        val connection = currentInputConnection ?: return
        val action = traits.enterAction
        if (action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED) {
            if (traits.wordAssistance && content == ContentMode.Typing) commitBoundary(connection, "\n")
            else {
                finishWord()
                connection.commitText("\n", 1)
            }
        } else {
            finishWord()
            if (!connection.performEditorAction(action)) connection.commitText("\n", 1)
        }
        renderSuggestions()
    }

    private fun enterLabel(): String = if (panel.editing) "↵" else when (traits.enterAction) {
        EditorInfo.IME_ACTION_DONE -> "Done"
        EditorInfo.IME_ACTION_GO -> "Go"
        EditorInfo.IME_ACTION_NEXT -> "Next"
        EditorInfo.IME_ACTION_SEARCH -> "Search"
        EditorInfo.IME_ACTION_SEND -> "Send"
        else -> "↵"
    }

    private fun candidates(): List<Candidate> {
        val undo = correctionUndo?.let { listOf(Candidate("Undo", undo = true)) }.orEmpty()
        val connection = currentInputConnection ?: return undo
        if (!settings.suggestions) return undo
        val language = state.language
        if (glideOptions.isNotEmpty()) {
            if (glideOptions.first().replacing?.matches(editor.editSnapshot(connection)) == true)
                return undo + glideOptions.take(3 - undo.size)
            invalidateGlide()
        }
        val snapshot = if (word.isEmpty()) editor.editSnapshot(connection, proveWordEnd = settings.cursorSuggestions) else null
        val target = snapshot?.takeIf { settings.cursorSuggestions || directWord.isNotEmpty() }?.wordAtCursor()
            ?.takeIf { OfflinePrediction.isWordFor(language, it.range.value) }
        val before = snapshot?.takeIf { it.start in 0..it.text.length && it.start == it.end }?.let { it.text.take(it.start) }.orEmpty()
        val baseContext = if (word.isNotEmpty()) wordContext else OfflinePrediction.contextBefore(target?.before ?: before)
        val context = baseContext.copy(following = target?.following, allowSegmentation = settings.automaticSpacing,
            learnedNext = settings.learnedNext(language, baseContext.previous), touchHints = wordHints.toMap())
        val phonetic = if (word.isNotEmpty() && language == TypingLanguage.Phonetic) phonetics.candidates(word) else emptyList()
        val request = PredictionRequest(language, word, target?.range, context, phonetic, settings.predictionProfile(language),
            settings.nextWord, wordAssisted)
        val model = prediction
        if (request != predictionRequest) {
            invalidatePrediction()
            predictionRequest = request
            predictionResult = if (word.isEmpty() || !wordAssisted) emptyList()
                else listOf(Candidate(phonetic.firstOrNull() ?: word, composing = word))
            if (model != null && (word.isNotEmpty() && wordAssisted || target != null ||
                    request.nextEnabled && context.previous != null)) startPrediction(model, request)
        }
        return undo + predictionResult.take(3 - undo.size)
    }

    private fun invalidatePrediction() {
        predictionJob?.cancel(false)
        predictionJob = null
        predictionRequest = null
        predictionResult = emptyList()
        predictionGeneration++
    }

    private fun startPrediction(model: OfflinePrediction, request: PredictionRequest) {
        val generation = predictionGeneration
        predictionJob = predictionWorker.submit {
            val (language, raw, direct, context, phonetic, profile) = request
            val matches = when {
                phonetic.isNotEmpty() -> {
                    val primary = phonetic.first()
                    val completion = model.complete(language, primary, context, profile)
                    val alternative = (phonetic.drop(1).filter { it != raw } + completion).firstOrNull { it != primary }
                    listOfNotNull(primary, alternative, raw).distinct().map { Candidate(it, composing = raw) }
                }
                raw.isNotEmpty() -> {
                    val results = model.suggestions(language, raw, context, profile)
                    val legacy = if (language == TypingLanguage.Banglish) phonetics.banglishCandidates(raw) else emptyList()
                    (results + legacy).distinct().take(3).map { Candidate(it, composing = raw) }
                }
                direct != null -> model.suggestions(language, direct.value, context, profile).map { Candidate(it, replacing = direct) }
                request.nextEnabled -> model.next(language, context, profile).map { Candidate(it, nextAfter = context) }
                else -> emptyList()
            }
            handler.post {
                if (generation == predictionGeneration && !predictionWorker.isShutdown) {
                    predictionResult = matches
                    renderSuggestions()
                }
            }
        }
    }

    private fun acceptCandidate(candidate: Candidate) {
        if (!traits.wordAssistance || content != ContentMode.Typing || candidate !in visibleSuggestions.orEmpty()) return
        val connection = currentInputConnection ?: return
        val language = state.language
        feedback()
        if (candidate.glideReplacement != null && candidate.replacing != null) {
            val oldUndo = correctionUndo
            if (applyEdit(connection, candidate.replacing, candidate.glideReplacement)) {
                val changed = candidate.replacing.after(candidate.glideReplacement)
                correctionUndo = oldUndo?.copy(after = changed) ?: correctionUndo
                if (candidate.glideReplacement.endsWith(' ')) autoSpace = trailingSpace(changed)
                invalidateGlide()
                renderSuggestions()
            }
            return
        }
        if (candidate.undo) {
            invalidateGlide()
            undoCorrection(connection, keepDelimiter = true)
            renderSuggestions()
            return
        }
        val snapshot = editor.editSnapshot(connection, proveWordEnd = candidate.replacing?.needsEndProof == true) ?: return
        val composing = candidate.composing != null && word == candidate.composing && wordAssisted
        val target = when {
            composing && snapshot.start == snapshot.end -> {
                val literal = displayedWord()
                snapshot.range(snapshot.start - literal.length, snapshot.start)?.takeIf { it.value == literal }
            }
            candidate.replacing?.matches(snapshot) == true -> candidate.replacing
            candidate.nextAfter != null && snapshot.start == snapshot.end && snapshot.start in 0..snapshot.text.length &&
                OfflinePrediction.contextBefore(snapshot.text.take(snapshot.start)).previous == candidate.nextAfter.previous &&
                predictionRequest?.context == candidate.nextAfter -> snapshot.range(snapshot.start, snapshot.start)
            else -> null
        } ?: return
        val completing = composing || candidate.nextAfter != null || directWord.isNotEmpty() && directWord == target.value
        val addSpace = completing && settings.spaceAfterSuggestion && target.right.isEmpty()
        val replacement = candidate.label + if (addSpace) " " else ""
        if (!completing && replacement == target.value) return
        if (!applyEdit(connection, target, replacement)) return
        if (composing && settings.learning && candidate.label == word) {
            prediction?.autocorrect(language, word, wordContext, settings.predictionProfile(language))?.let {
                settings.rejectCorrection(language, word, it)
            }
        }
        val previous = predictionRequest?.context?.previous
        forgetWord()
        directWord = ""
        if (addSpace) autoSpace = trailingSpace(target.after(replacement))
        if (settings.learning) {
            candidate.label.split(' ').forEach { settings.learnWord(language, it, accepted = true) }
            settings.learnPair(language, previous, candidate.label)
        }
        renderSuggestions()
    }

    private fun trailingSpace(range: EditorRange): EditorRange = range.copy(start = range.start + range.value.length - 1,
        left = (range.left + range.value.dropLast(1)).takeLast(16), value = " ")

    private fun applyEdit(connection: InputConnection, target: EditorRange, replacement: String): Boolean {
        val success = editor.replaceRange(connection, target, replacement)
        if (success) correctionUndo = TrackedEdit(target.after(replacement), target.value, restoreSelection = target)
        return success
    }

    private fun beforeCursor(connection: InputConnection): String? {
        if (!traits.wordAssistance) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val around = connection.getSurroundingText(96, 0, 0)
            if (around != null) {
                if (around.selectionStart != around.selectionEnd || around.selectionStart !in 0..around.text.length) return null
                return around.text.substring(0, around.selectionStart)
            }
        }
        if (editor.start < 0 || editor.start != editor.end || !connection.getSelectedText(0).isNullOrEmpty()) return null
        return connection.getTextBeforeCursor(96, 0)?.toString()
    }

    private fun undoCorrection(connection: InputConnection, keepDelimiter: Boolean): Boolean {
        val undo = correctionUndo ?: return false
        if (!keepDelimiter && undo.backspace == null) return false
        correctionUndo = null
        val replacement = if (keepDelimiter) undo.original else undo.backspace ?: return false
        if (!traits.wordAssistance || !editor.replaceRange(connection, undo.after, replacement)) return false
        autoSpace = null
        previousSpace = null
        undo.restoreSelection?.let { connection.setSelection(it.selectionStart, it.selectionEnd) }
        undo.rejection?.let { (raw, correction) -> settings.rejectCorrection(state.language, raw, correction) }
        return true
    }

    private fun finishWord() {
        directWord = ""
        if (word.isEmpty()) return
        currentInputConnection?.finishComposingText()
        forgetWord()
    }

    private fun forgetWord() {
        word = ""
        typedOriginal = ""
        wordContext = PredictionContext()
        wordHints.clear()
        wordAssisted = false
    }

    private fun move(right: Boolean) {
        invalidateGlide()
        if (panel.editing) return
        correctionUndo = null
        finishWord()
        currentInputConnection?.let { editor.move(it, right) }
        renderSuggestions()
    }

    private fun contextAction(id: Int) {
        if (traits.sensitive || panel.editing) return
        correctionUndo = null
        finishWord()
        currentInputConnection?.let { connection ->
            if (id == android.R.id.selectAll) editor.selectAll(connection)
            else {
                val cut = if (id == android.R.id.cut) editSelected(connection) else null
                if (connection.performContextMenuAction(id) && cut != null) {
                    correctionUndo = TrackedEdit(cut.after(""), cut.value, restoreSelection = cut)
                    renderBody()
                }
            }
        }
        renderSuggestions()
    }

    private fun pastedInput(): String? {
        if (!traits.aiAllowed) return null
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val text = clip.getItemAt(0).text ?: return null
        return text.toString().takeIf { it.isNotBlank() && it.length <= 1600 }
    }

    private fun copySuggestion(text: String) {
        if (!traits.aiAllowed) return
        val clip = ClipData.newPlainText("AI suggestion", text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        clipboard.setPrimaryClip(clip)
    }

    private fun isCurrentTarget(target: RewriteTarget): Boolean =
        traits.aiAllowed && currentInputConnection?.let { target.stillMatches(editor.snapshot(it)) } == true

    private fun replace(target: RewriteTarget, suggestion: String): Boolean {
        if (!traits.aiAllowed) return false
        finishWord()
        val connection = currentInputConnection ?: return false
        if (!isCurrentTarget(target)) return false
        val sample = editor.editSnapshot(connection) ?: return false
        val range = sample.range(target.start - sample.offset, target.end - sample.offset) ?: return false
        return range.value == target.text && applyEdit(connection, range, suggestion)
    }

    private fun insert(suggestion: String): Boolean {
        if (!traits.aiAllowed) return false
        finishWord()
        return currentInputConnection?.let { editor.insertWithoutReplacing(it, suggestion) } ?: false
    }

    private fun invalidateGlide() {
        coldBoundary = null
        glideEpoch++
        glideOptions = emptyList()
    }

    private fun acceptGlide(points: List<GlidePoint>) {
        if (!traits.wordAssistance || panel.editing || content != ContentMode.Typing || !settings.glideTyping) return
        val connection = currentInputConnection ?: return
        finishWord()
        val snapshot = editor.editSnapshot(connection) ?: return
        if (snapshot.start != snapshot.end) return
        val insert = snapshot.range(snapshot.start, snapshot.end) ?: return
        if (insert.left.lastOrNull()?.isLetterOrDigit() == true && insert.right.firstOrNull()?.isLetterOrDigit() == true) return
        val language = state.language
        val dictionary = if (language == TypingLanguage.Phonetic) TypingLanguage.Banglish else language
        if (dictionary !in listOf(TypingLanguage.Banglish, TypingLanguage.English)) return
        val before = snapshot.text.take(snapshot.start)
        if (OfflinePrediction.protectedTokenPrefix(before)) return
        val prefix = if (insert.left.lastOrNull()?.isLetterOrDigit() == true) " " else ""
        val suffix = if (settings.spaceAfterSuggestion && insert.right.firstOrNull()?.let { it.isLetterOrDigit() } != false) " " else ""
        val context = OfflinePrediction.contextBefore(before + prefix)
        val capital = language == TypingLanguage.English && (state.shift || state.caps || settings.automaticCapitalization && context.sentenceStart)
        invalidateGlide()
        val revision = glideEpoch
        // Dictionary loading is queued first on this worker, even for a swipe made at startup.
        predictionWorker.execute {
            val model = prediction ?: return@execute
            val decoder = glideDecoders.getOrPut(dictionary) { GlideDecoder(model.glideVocabulary(dictionary)) }
            val words = decoder.candidates(points, model.next(dictionary, context))
            handler.post {
                if (revision != glideEpoch || content != ContentMode.Typing || currentInputConnection !== connection ||
                    !traits.wordAssistance || words.isEmpty()) return@post
                val choices = words.map { raw ->
                    when {
                        language == TypingLanguage.Phonetic -> phonetics.candidates(raw).firstOrNull() ?: raw
                        capital -> matchWordCase(raw, if (state.caps) "ALL" else "First")
                        else -> raw
                    }
                }.distinct()
                val value = prefix + choices.first() + suffix
                if (!applyEdit(connection, insert, value)) return@post
                val changed = insert.after(value)
                if (suffix.isNotEmpty()) autoSpace = trailingSpace(changed)
                glideOptions = choices.drop(1).map { Candidate(it, replacing = changed, glideReplacement = prefix + it + suffix) }
                releaseShift()
                renderSuggestions()
            }
        }
    }

    private fun feedback() {
        if (settings.haptics) layout?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private data class Header(
        val content: ContentMode,
        val editingAssistant: Boolean,
        val traits: EditorTraits,
        val slots: Int,
        val voiceAvailable: Boolean,
        val dashboardChild: Boolean,
        val languageReturnMode: ContentMode,
    )

    private data class Candidate(
        val label: String,
        val composing: String? = null,
        val replacing: EditorRange? = null,
        val nextAfter: PredictionContext? = null,
        val undo: Boolean = false,
        val glideReplacement: String? = null,
    )

    private data class PredictionRequest(
        val language: TypingLanguage,
        val word: String,
        val direct: EditorRange?,
        val context: PredictionContext,
        val phonetic: List<String>,
        val profile: PredictionProfile,
        val nextEnabled: Boolean,
        val wordAssisted: Boolean,
    )

    private data class PendingBoundary(
        val range: EditorRange, val raw: String, val literal: String, val delimiter: String, val context: PredictionContext,
    )

    private data class TrackedEdit(
        val after: EditorRange, val original: String, val backspace: String? = null,
        val restoreSelection: EditorRange? = null, val rejection: Pair<String, String>? = null,
    )

    private companion object {
        val punctuation = setOf(",", ".", "?", "!", ";", ":", "।", "…")
        val PRIMARY = listOf(ContentMode.Grammar, ContentMode.Tone, ContentMode.Ask, ContentMode.Translation)
        val UTILITIES = listOf(ContentMode.Emoji, ContentMode.Clipboard)
    }

    private fun stopRepeat() {
        repeating = false
        handler.removeCallbacks(repeatDelete)
    }
}

private val ContentMode.isAi: Boolean
    get() = this == ContentMode.Grammar || this == ContentMode.Tone || this == ContentMode.Ask || this == ContentMode.Translation
