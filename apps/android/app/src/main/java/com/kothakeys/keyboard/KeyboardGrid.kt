package com.kothakeys.keyboard

import android.os.Build
import android.view.View
import android.widget.LinearLayout
import java.util.Locale

internal enum class ContentMode(val icon: ToolbarIcon? = null) {
    Typing, Grammar(ToolbarIcon.Grammar), Tone(ToolbarIcon.Tone), Ask(ToolbarIcon.Ask),
    Translation(ToolbarIcon.Translate), Emoji(ToolbarIcon.Emoji), Clipboard(ToolbarIcon.Clipboard),
    More(ToolbarIcon.More), Voice(ToolbarIcon.Voice),
    Language,
    Theme(ToolbarIcon.Theme), TextEditing(ToolbarIcon.Edit), Layout(ToolbarIcon.Layout),
}

internal enum class KeyLayer { Alphabet, Symbols, ExtraSymbols, Numbers }

internal data class TypingState(
    val language: TypingLanguage,
    val layer: KeyLayer = KeyLayer.Alphabet,
    val shift: Boolean = false,
    val caps: Boolean = false,
)

internal class KeyboardGrid(
    private val views: KeyboardViews,
    private val type: (String) -> Unit,
    private val shift: () -> Unit,
    private val layer: (KeyLayer) -> Unit,
    private val changeLanguage: () -> Unit,
    private val chooseLanguage: () -> Unit,
    private val delete: () -> Unit,
    private val startRepeat: () -> Unit,
    private val stopRepeat: () -> Unit,
    private val enter: () -> Unit,
    private val openEmoji: () -> Unit,
    private val touchHint: (Char?) -> Unit,
    private val glide: (List<GlidePoint>) -> Unit,
    private val glideEnabled: () -> Boolean,
    private val trailEnabled: () -> Boolean,
    private val moveCursor: (Boolean) -> Unit,
    private val touchPolicy: KeyboardTouchPolicy? = null,
) {
    fun layout(state: TypingState, traits: EditorTraits, enterLabel: String, panelEditing: Boolean): LinearLayout {
        val alphabet = !traits.numeric && state.layer == KeyLayer.Alphabet
        val assisted = alphabet && traits.wordAssistance && !panelEditing
        val latinAssistance = assisted && state.language != TypingLanguage.Bangla
        val grid = deck(assisted, latinAssistance).apply { uppercase = alphabet && (state.shift || state.caps) }
        when {
            traits.numeric -> restrictedNumbers(grid, traits, enterLabel)
            state.layer == KeyLayer.Numbers -> numbers(grid, enterLabel)
            state.layer == KeyLayer.Symbols || state.layer == KeyLayer.ExtraSymbols -> symbols(grid, state, enterLabel)
            state.language == TypingLanguage.Bangla -> bangla(grid, state, enterLabel)
            else -> alphabet(grid, state, traits, enterLabel, panelEditing)
        }
        return grid
    }

    private fun deck(assisted: Boolean = false, latinAssistance: Boolean = false) =
        LetterGestureView(views.context, latinAssistance && glideEnabled(), latinAssistance && trailEnabled(),
            views.colors, touchHint.takeIf { latinAssistance }, glide, touchPolicy.takeIf { assisted })

    fun updateAlphabetCase(layout: View, uppercase: Boolean, caps: Boolean = false): Boolean {
        val alphabet = layout as? LetterGestureView ?: return false
        val shiftKey = alphabet.shiftKey ?: return false
        alphabet.uppercase = uppercase
        for (spec in KeyboardLayouts.english.flatten()) {
            val key = alphabet.findViewWithTag<View>(spec.text.single()) ?: continue
            views.updateTypingKeyTitle(key, spec.text.applyCase(uppercase))
        }
        views.updateTypingIcon(shiftKey, if (caps) ToolbarIcon.CapsLock else ToolbarIcon.Shift, accented = uppercase)
        return true
    }

    fun emojis(enterLabel: String): LinearLayout = deck().apply {
        KeyboardLayouts.emoji.forEach { specs ->
            addRow(this) { specs.forEach { glyph(this, it, this@apply, fontSize = 20f) } }
        }
        addRow(this) {
            function(this, ",", "Comma", 1f, orderedIn = this@apply) { type(",") }
            function(this, "Space", "Space", 6f, orderedIn = this@apply) { type(" ") }
            period(this, this@apply, fontSize = 14f)
            backspace(this, 1f, orderedIn = this@apply)
            enter(this, enterLabel, 1f, this@apply)
        }
    }

    private fun alphabet(
        grid: LetterGestureView, state: TypingState, traits: EditorTraits, enterLabel: String, panelEditing: Boolean,
    ) {
        fun letters(index: Int, line: LinearLayout) {
            KeyboardLayouts.english[index].forEach { spec -> glyph(line, spec, grid, fontSize = 26f, alphabet = true) }
        }
        addRow(grid) { letters(0, this) }
        addRow(grid) {
            grid.registerLetterGap(views.gridSpacer(this, 0.5f))
            letters(1, this)
            grid.registerLetterGap(views.gridSpacer(this, 0.5f))
        }
        addRow(grid) {
            val shiftIcon = if (state.caps) ToolbarIcon.CapsLock else ToolbarIcon.Shift
            val shiftKey = views.typingIcon(shiftIcon, "Shift. Double tap for caps lock.",
                accented = state.shift || state.caps, action = shift)
            grid.shiftKey = shiftKey
            grid.registerLiteral(shiftKey)
            views.gridItem(this, shiftKey, 1.5f)
            letters(2, this)
            backspace(this, 1.5f, orderedIn = grid)
        }
        addRow(grid) {
            function(this, "?123", "Toggle numbers and symbols", 1.5f, fontSize = 16f, face = TypingKeyFace.Pill) {
                layer(KeyLayer.Symbols)
            }
            punctuation(this, traits, 1f, grid)
            if (!traits.sensitive) {
                if (panelEditing) language(this, 1f)
                else views.gridItem(this, views.typingIcon(ToolbarIcon.Emoji, "Emoji shortcut",
                    function = false, action = openEmoji))
            }
            space(this, state.language, if (traits.sensitive) 5f else 4f,
                chooseLanguage = !traits.sensitive && !traits.address && !panelEditing, orderedIn = grid)
            period(this, grid)
            enter(this, enterLabel, 1.5f, grid)
        }
    }

    private fun bangla(grid: LetterGestureView, state: TypingState, enterLabel: String) {
        val rows = if (state.shift) KeyboardLayouts.banglaExtra else KeyboardLayouts.bangla
        rows.forEach { specs ->
            addRow(grid) {
                specs.forEach { glyph(this, it, grid, fontSize = 18f, alphabet = it.text.none(Char::isDigit)) }
            }
        }
        addRow(grid) {
            function(this, "⇧", "More Bangla letters", 1.1f, accented = state.shift, fontSize = 20f, action = shift)
            function(this, "?123", "Toggle numbers and symbols", 1.35f, face = TypingKeyFace.Pill) { layer(KeyLayer.Symbols) }
            function(this, ",", "Comma", 0.75f, orderedIn = grid) { type(",") }
            language(this, 1f)
            space(this, state.language, 2.5f, orderedIn = grid)
            period(this, grid, value = "।", description = "Bengali full stop", weight = .75f, fontSize = 14f)
            backspace(this, 1.2f, orderedIn = grid)
            enter(this, enterLabel, 1.35f, grid)
        }
    }

    private fun symbols(grid: LetterGestureView, state: TypingState, enterLabel: String) {
        val extra = state.layer == KeyLayer.ExtraSymbols
        val rows = if (extra) KeyboardLayouts.symbolsExtra else KeyboardLayouts.symbols
        rows.take(2).forEach { specs -> addRow(grid) { specs.forEach { glyph(this, it, grid) } } }
        addRow(grid) {
            val marker = if (extra) "?123" else "=\\<"
            function(this, marker, if (extra) "Primary symbols" else "More symbols", 1.5f) {
                layer(if (extra) KeyLayer.Symbols else KeyLayer.ExtraSymbols)
            }
            rows[2].forEach { glyph(this, it, grid) }
            backspace(this, 1.5f, orderedIn = grid)
        }
        addRow(grid) {
            function(this, "ABC", "Alphabet layout", 1.5f, face = TypingKeyFace.Pill) { layer(KeyLayer.Alphabet) }
            function(this, ",", "Comma", 1f, orderedIn = grid) { type(",") }
            views.gridItem(this, views.typingIcon(ToolbarIcon.Numbers, function = false,
                action = { layer(KeyLayer.Numbers) }))
            space(this, state.language, 4f, orderedIn = grid)
            period(this, grid)
            enter(this, enterLabel, 1.5f, grid)
        }
    }

    private fun numbers(grid: LetterGestureView, enterLabel: String) {
        val top = views.horizontal()
        val operators = views.operatorStack().apply {
            listOf("+" to "Plus", "-" to "Minus", "*" to "Multiply", "/" to "Divide").forEach { (value, name) ->
                val key = views.stackedOperator(value, name) { type(value) }
                grid.registerLiteral(key)
                views.rowFill(this, key)
            }
        }
        val digits = views.vertical().apply {
            (1..9).chunked(3).forEach { values ->
                addRow(this) {
                    values.forEach {
                        digit(this, grid, it.toString(), weight = 1f, fontSize = 28f, face = TypingKeyFace.Numeric)
                    }
                }
            }
        }
        val right = views.vertical().apply {
            addRow(this) { numericOperator(this, grid, "%", 1f, face = TypingKeyFace.Numeric) }
            addRow(this) {
                function(this, "␣", "Space", 1f, fontSize = 20f, face = TypingKeyFace.Numeric, orderedIn = grid) { type(" ") }
            }
            addRow(this) { backspace(this, 1f, face = TypingKeyFace.Numeric, orderedIn = grid) }
        }
        views.gridItem(top, operators, 1.43f)
        views.gridItem(top, digits, 7.14f)
        views.gridItem(top, right, 1.43f)
        views.rowFill(grid, top, 3f)
        addRow(grid) {
            function(this, "ABC", "Alphabet layout", 1.5f, face = TypingKeyFace.Pill) { layer(KeyLayer.Alphabet) }
            function(this, ",", "Comma", 1.12f, fontSize = 18f, orderedIn = grid) { type(",") }
            function(this, "!?#", "Symbol layout", 1.19f) { layer(KeyLayer.Symbols) }
            digit(this, grid, "0", weight = 2.38f, fontSize = 28f)
            numericOperator(this, grid, "=", 1.2f)
            period(this, grid, description = "Decimal point", weight = 1.18f)
            enter(this, enterLabel, 1.43f, grid)
        }
    }

    private fun restrictedNumbers(grid: LetterGestureView, traits: EditorTraits, enterLabel: String) {
        val extras = when {
            traits.phone -> listOf("+", "(", ")", "*", "#", "-", ",")
            traits.dateTime -> listOf("/", null, null, ":", null, null, null)
            else -> listOf(null, null, null, null, null,
                "-".takeIf { traits.signed }, ".".takeIf { traits.decimal })
        }
        addRow(grid) {
            numericOperator(this, grid, extras[0])
            listOf("1", "2", "3").forEach { digit(this, grid, it) }
            backspace(this, 1.7f, orderedIn = grid)
        }
        addRow(grid) {
            numericOperator(this, grid, extras[1])
            listOf("4", "5", "6").forEach { digit(this, grid, it) }
            numericOperator(this, grid, extras[2])
        }
        addRow(grid) {
            numericOperator(this, grid, extras[3])
            listOf("7", "8", "9").forEach { digit(this, grid, it) }
            numericOperator(this, grid, extras[4])
        }
        addRow(grid) {
            numericOperator(this, grid, extras[5])
            views.gridSpacer(this, 2.2f)
            digit(this, grid, "0")
            numericOperator(this, grid, extras[6], 2.2f)
            enter(this, enterLabel, 1.7f, grid)
        }
    }

    private fun digit(
        row: LinearLayout, grid: LetterGestureView, value: String, weight: Float = 2.2f, fontSize: Float = 23f,
        face: TypingKeyFace = TypingKeyFace.Regular,
    ) = views.gridItem(row, views.key(value, fontSize = fontSize, face = face) { type(value) }
        .also(grid::registerLiteral), weight)

    private fun numericOperator(
        row: LinearLayout, grid: LetterGestureView, value: String?, weight: Float = 1.7f,
        face: TypingKeyFace = TypingKeyFace.Regular,
    ) {
        if (value == null) views.gridSpacer(row, weight)
        else function(row, value, when (value) {
            "÷" -> "Divide"; "×" -> "Multiply"; "+" -> "Plus"; "-" -> "Minus"
            "%" -> "Percent"; "=" -> "Equals"; "." -> "Decimal point"
            else -> value
        }, weight, fontSize = 18f, face = face, orderedIn = grid) { type(value) }
    }

    private fun String.applyCase(uppercase: Boolean) = if (uppercase) uppercase(Locale.ROOT) else this

    private fun glyph(
        row: LinearLayout, spec: KeySpec, grid: LetterGestureView, fontSize: Float = 23f, alphabet: Boolean = false,
    ) {
        val title = spec.label.applyCase(alphabet && grid.uppercase)
        views.gridItem(row, views.key(title, alternate = spec.alternate, fontSize = fontSize, face = TypingKeyFace.Regular) {
            type(spec.text.applyCase(alphabet && grid.uppercase))
        }.apply {
            spec.text.singleOrNull()?.let { tag = it }
            spec.alternate?.let { alternate -> setOnLongClickListener { type(alternate); true } }
            if (alphabet) grid.registerLetter(this, spec.text) else grid.registerLiteral(this)
        })
    }

    private fun period(
        row: LinearLayout, grid: LetterGestureView, value: String = ".", description: String = "Period",
        weight: Float = 1f, fontSize: Float = 18f,
    ) {
        val key = views.key(value, description, function = true, fontSize = fontSize, face = TypingKeyFace.Regular) { type(value) }
        grid.registerPunctuation(key, value, type)
        views.gridItem(row, key, weight)
    }

    private fun punctuation(row: LinearLayout, traits: EditorTraits, weight: Float, grid: LetterGestureView) {
        val mark = when { traits.url -> "/"; traits.address -> "@"; else -> "," }
        function(row, mark, if (mark == ",") "Comma" else mark, weight, fontSize = 16f, orderedIn = grid) { type(mark) }
    }

    private fun language(row: LinearLayout, weight: Float) {
        val key = views.typingIcon(ToolbarIcon.Language, action = changeLanguage)
        key.setOnLongClickListener { chooseLanguage(); true }
        views.gridItem(row, key, weight)
    }

    private fun space(
        row: LinearLayout, language: TypingLanguage, weight: Float, chooseLanguage: Boolean = false,
        orderedIn: LetterGestureView,
    ) {
        val click = { type(" ") }
        views.gridItem(row, views.key(language.label, "Space", fontSize = 13f, face = TypingKeyFace.Regular, action = click).apply {
            if (Build.VERSION.SDK_INT >= 30) stateDescription = language.label
            if (chooseLanguage) {
                setOnLongClickListener { this@KeyboardGrid.chooseLanguage(); true }
                orderedIn.registerCursorControl(this, views.dp(14), moveCursor)
            } else orderedIn.registerLiteral(this)
        }, weight)
    }

    private fun backspace(
        row: LinearLayout, weight: Float, face: TypingKeyFace = TypingKeyFace.Regular, orderedIn: LetterGestureView,
    ) {
        val key = views.typingIcon(ToolbarIcon.Delete, face = face, action = delete)
        key.setOnLongClickListener { startRepeat(); true }
        orderedIn.registerRepeatingControl(key, stopRepeat)
        views.gridItem(row, key, weight)
    }

    private fun enter(row: LinearLayout, label: String, weight: Float, grid: LetterGestureView) {
        val icon = when (label) {
            "Done" -> ToolbarIcon.Done
            "Next", "Go" -> ToolbarIcon.Forward
            "Search" -> ToolbarIcon.Search
            "Send" -> ToolbarIcon.Send
            else -> ToolbarIcon.Return
        }
        val description = if (label == "↵") "Enter" else "Enter: $label"
        views.gridItem(row, views.typingIcon(icon, description, accented = true, face = TypingKeyFace.Pill,
            action = enter).also(grid::registerLiteral), weight)
    }

    private fun function(
        row: LinearLayout, label: String, description: String, weight: Float,
        accented: Boolean = false, fontSize: Float = 14f, face: TypingKeyFace = TypingKeyFace.Regular,
        orderedIn: LetterGestureView? = null,
        action: () -> Unit,
    ) {
        val key = views.key(label, description, accented, function = true, fontSize = fontSize, face = face, action = action)
        orderedIn?.registerLiteral(key)
        views.gridItem(row, key, weight)
    }

    private fun addRow(grid: LinearLayout, populate: LinearLayout.() -> Unit) =
        views.rowFill(grid, views.horizontal().apply(populate))
}
