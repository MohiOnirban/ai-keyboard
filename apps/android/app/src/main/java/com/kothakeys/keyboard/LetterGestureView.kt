package com.kothakeys.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import kotlin.math.abs
import kotlin.math.hypot

/** Orders physical key taps while retaining the standard view actions for accessibility. */
internal class LetterGestureView(
    context: Context, private val allowGlide: Boolean, private val trail: Boolean, private val colors: KeyboardColors,
    private val tapHint: ((Char?) -> Unit)?, private val commit: (List<GlidePoint>) -> Unit,
    private val touchPolicy: KeyboardTouchPolicy?,
) : LinearLayout(context) {
    private data class KeyHit(val view: View, val geometry: TouchKey) {
        fun contains(x: Float, y: Float, extraFraction: Float = 0f, slop: Int = 0): Boolean {
            val extraX = maxOf(geometry.width * extraFraction, slop.toFloat())
            val extraY = maxOf(geometry.height * extraFraction, slop.toFloat())
            val dx = x - geometry.x
            val dy = y - geometry.y
            return dx >= -geometry.width / 2 - extraX && dx < geometry.width / 2 + extraX &&
                dy >= -geometry.height / 2 - extraY && dy < geometry.height / 2 + extraY
        }
    }

    private class KeyLayout(val hits: List<KeyHit>) {
        val geometry = hits.map(KeyHit::geometry)

        fun touchesAdjacentLetter(origin: KeyHit, x: Float, y: Float): Boolean = hits.any { candidate ->
            val from = origin.geometry
            val to = candidate.geometry
            from.y == to.y &&
                abs(abs(from.x - to.x) - (from.width + to.width) / 2f) <= 1f &&
                candidate.contains(x, y)
        }
    }

    private enum class Result { Pending, Tap, LongPress, Punctuation, Discarded }

    private class Press(
        val contactKey: KeyHit, val native: KeyHit?, val x: Float, val y: Float, val layout: KeyLayout?,
        val downTime: Long,
    ) {
        var result = Result.Pending
        var timeout: Runnable? = null
        var punctuation: String? = null
        var overlappedLetter = false
        var rolledBeyondSlop = false
        var ended = false
        var cursorDrag: CursorDrag? = null
        val ready get() = result != Result.Pending
    }

    private class CursorDrag(private val step: Int, private val move: (Boolean) -> Unit) {
        private var origin = 0f
        var moved = false
            private set

        fun start(x: Float) {
            origin = x
            moved = false
        }

        fun update(x: Float, beforeMoving: () -> Unit): Boolean {
            val steps = ((x - origin) / step).toInt().coerceIn(-6, 6)
            if (steps != 0) {
                beforeMoving()
                repeat(abs(steps)) { move(steps > 0) }
                origin = x
                moved = true
            }
            return moved
        }
    }

    var uppercase = false
    var shiftKey: View? = null

    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val letterLabels = linkedMapOf<View, String>()
    private val literalKeys = mutableSetOf<View>()
    private val cursorDrags = mutableMapOf<View, () -> CursorDrag>()
    private val repeatStops = mutableMapOf<View, () -> Unit>()
    private var keyLayout = KeyLayout(emptyList())
    private var literalHits = emptyList<KeyHit>()
    private val active = mutableMapOf<Int, Press>()
    private var repeatOwner: Press? = null
    private var punctuationKey: View? = null
    private var punctuationMark = "."
    private var typePunctuation: ((String) -> Unit)? = null
    private var punctuationOwner: Press? = null
    var punctuationPalette: QuickPunctuationPalette? = null
        private set
    private val ordered = ArrayDeque<Press>()
    private var routeKeys = false

    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.accent; alpha = 90; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND; strokeWidth = 7 * resources.displayMetrics.density
    }
    private val points = ArrayList<GlidePoint>()
    private var glideOrigin: TouchKey? = null
    private var glidePointer: Int? = null
    private var swiping = false
    private var deferredAdjacentGlide = false
    private var pitch = 1f
    private var rowHeight = 1f

    init {
        orientation = VERTICAL
        isMotionEventSplittingEnabled = true
    }

    fun registerLetter(key: View, label: String) {
        letterLabels[key] = label
        keepTouchTarget(key)
    }

    fun registerLiteral(key: View) = registerLiteral(key, nativeTouch = null)

    fun registerPunctuation(key: View, mark: String, select: (String) -> Unit) {
        registerLiteral(key)
        punctuationKey = key
        punctuationMark = mark
        typePunctuation = select
        // TalkBack and Switch Access can choose marks without a sustained drag.
        QuickPunctuationPalette.SYMBOLS.forEachIndexed { index, symbol ->
            ViewCompat.addAccessibilityAction(key, QuickPunctuationPalette.names[index]) { _, _ ->
                select(symbol.toString())
                true
            }
        }
    }

    private fun registerLiteral(key: View, nativeTouch: View.OnTouchListener?) {
        literalKeys.add(key)
        keepTouchTarget(key, nativeTouch)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun keepTouchTarget(key: View, nativeTouch: View.OnTouchListener? = null) {
        // Retain the native touch target so another finger can still reach a control.
        key.setOnTouchListener { view, event -> routeKeys || nativeTouch?.onTouch(view, event) == true }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun registerLetterGap(spacer: View) {
        // Keep a child touch target for accepted edge taps so other pointers can reach native controls.
        spacer.setOnTouchListener { _, event ->
            routeKeys && (event.actionMasked != MotionEvent.ACTION_DOWN || event.getPointerId(0) in active)
        }
    }

    fun registerCursorControl(key: View, step: Int, move: (Boolean) -> Unit) {
        cursorDrags[key] = { CursorDrag(step, move) }
        val nativeDrag = CursorDrag(step, move)
        registerLiteral(key) { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { nativeDrag.start(event.x); false }
                MotionEvent.ACTION_MOVE -> nativeDrag.update(event.x, view::cancelLongPress)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (nativeDrag.moved) view.isPressed = false
                    nativeDrag.moved
                }
                else -> false
            }
        }
    }

    fun registerRepeatingControl(key: View, stop: () -> Unit) {
        repeatStops[key] = stop
        registerLiteral(key) { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) stop()
            false
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        keyLayout = KeyLayout(letterLabels.map { (key, label) -> keyHit(key, label) })
        literalHits = literalKeys.map { keyHit(it) }
        val geometry = keyLayout.geometry
        glideOrigin = geometry.firstOrNull { it.label == "q" }
        val q = glideOrigin ?: return
        pitch = ((geometry.firstOrNull { it.label == "w" }?.x ?: q.x) - q.x).coerceAtLeast(1f)
        rowHeight = ((geometry.firstOrNull { it.label == "a" }?.y ?: q.y) - q.y).coerceAtLeast(1f)
    }

    private fun keyHit(key: View, label: String = ""): KeyHit {
        val bounds = Rect(0, 0, key.width, key.height)
        offsetDescendantRectToMyCoords(key, bounds)
        return KeyHit(key, TouchKey(label, bounds.exactCenterX(), bounds.exactCenterY(),
            bounds.width().toFloat(), bounds.height().toFloat()))
    }

    private fun controlAt(x: Float, y: Float): View? {
        for (i in 0 until childCount) {
            val row = getChildAt(i) as LinearLayout
            if (y < row.top || y >= row.bottom) continue
            for (j in 0 until row.childCount) {
                val key = row.getChildAt(j)
                if ((key.isClickable || key.isLongClickable) && key !in letterLabels &&
                    x >= row.left + key.left && x < row.left + key.right &&
                    y >= row.top + key.top && y < row.top + key.bottom) return key
            }
        }
        return null
    }

    private fun hit(x: Float, y: Float, time: Long): Press? {
        literalHits.firstOrNull { it.contains(x, y) }?.let { return Press(it, it, x, y, layout = null, downTime = time) }
        val layout = keyLayout
        val keys = layout.hits
        val native = keys.firstOrNull { it.contains(x, y) }
        val baseline = native ?: run {
            if (touchPolicy == null || controlAt(x, y) != null) return null
            keys.filter { it.contains(x, y, extraFraction = .12f) }
                .minByOrNull { distance(it.geometry, x, y) } ?: return null
        }
        return Press(baseline, native, x, y, layout, time)
    }

    private fun startPress(event: MotionEvent, index: Int): Press? {
        val x = event.getX(index)
        val y = event.getY(index)
        val id = event.getPointerId(index)
        val press = hit(x, y, event.eventTime) ?: return null
        val key = press.contactKey
        if (press.layout != null) {
            for (previous in active.values) {
                if (previous.layout != null && previous.result == Result.Pending &&
                    press.downTime - previous.downTime in 0..SHORT_TOUCH_WINDOW_MS) {
                    previous.overlappedLetter = true
                    press.overlappedLetter = true
                }
            }
        }
        active[id] = press
        ordered.addLast(press)
        val view = key.view
        press.cursorDrag = cursorDrags[view]?.invoke()?.apply { start(x) }
        view.drawableHotspotChanged(x - key.geometry.x + key.geometry.width / 2f,
            y - key.geometry.y + key.geometry.height / 2f)
        view.isPressed = true
        if (view === punctuationKey && punctuationOwner == null) {
            punctuationOwner = press
            punctuationPalette = QuickPunctuationPalette(this, view, colors, punctuationMark)
            val timeout = Runnable { if (punctuationOwner === press) punctuationPalette?.open() }
            press.timeout = timeout
            handler.postDelayed(timeout, QuickPunctuationPalette.holdMillis())
        } else if (press.native?.view?.isLongClickable == true) {
            val timeout = Runnable {
                if (press.result == Result.Pending) {
                    resolve(press, Result.LongPress)
                    drain()
                }
            }
            press.timeout = timeout
            // A backlogged DOWN can arrive after its physical tap has already ended.
            // Allow the pending UP to reach the view before interpreting the contact as a hold.
            handler.postDelayed(timeout, ViewConfiguration.getLongPressTimeout().toLong())
        }
        return press
    }

    private fun closePunctuation(press: Press) {
        press.timeout?.let(handler::removeCallbacks)
        press.timeout = null
        punctuationPalette?.close()
        punctuationPalette = null
        punctuationOwner = null
    }

    private fun acceptsTapPosition(press: Press, x: Float, y: Float, time: Long): Boolean {
        val customControl = press.cursorDrag != null || press.contactKey.view in repeatStops
        val extra = if (customControl) 0f else .3f
        val inOrdinarySlop = press.contactKey.contains(x, y, extraFraction = extra, slop = touchSlop)
        if (inOrdinarySlop && !press.rolledBeyondSlop) return true
        val layout = press.layout ?: return false
        if (!withinRolloverTime(press, time)) return false
        if (inOrdinarySlop) return true
        val native = rolloverOrigin(press, x, y) ?: return false
        val key = native.geometry
        val interiorStart = abs(press.x - key.x) <= .45f * key.width && abs(press.y - key.y) <= .35f * key.height
        if (!(press.overlappedLetter && interiorStart) && !layout.touchesAdjacentLetter(native, x, y)) return false

        // The release can roll toward the next key even when the next finger has not landed yet.
        press.rolledBeyondSlop = true
        press.timeout?.let(handler::removeCallbacks)
        press.timeout = null
        return true
    }

    private fun withinRolloverTime(press: Press, time: Long) = time - press.downTime in 0..SHORT_TOUCH_WINDOW_MS

    private fun rolloverOrigin(press: Press, x: Float, y: Float): KeyHit? {
        val native = press.native ?: return null
        val key = native.geometry
        return native.takeIf { abs(x - press.x) <= MAX_ROLLOVER_TRAVEL * key.width && abs(y - key.y) <= .50f * key.height }
    }

    private fun acceptsTapMotion(press: Press, event: MotionEvent, index: Int): Boolean {
        if (press.layout != null) {
            for (history in 0 until event.historySize) {
                if (!acceptsTapPosition(press, event.getHistoricalX(index, history), event.getHistoricalY(index, history),
                        event.getHistoricalEventTime(history))) return false
            }
        }
        return acceptsTapPosition(press, event.getX(index), event.getY(index), event.eventTime)
    }

    private fun resolve(press: Press, result: Result) {
        if (press.result != Result.Pending) return
        if (punctuationOwner === press) closePunctuation(press)
        press.result = result
        press.timeout?.let(handler::removeCallbacks)
        press.contactKey.view.isPressed = active.values.any {
            it.contactKey.view === press.contactKey.view && it.result == Result.Pending
        }
    }

    private fun finishPress(press: Press) {
        press.ended = true
        if (repeatOwner !== press) return
        repeatOwner = null
        repeatStops[press.contactKey.view]?.invoke()
    }

    private fun drain() {
        while (ordered.firstOrNull()?.ready == true) dispatchPress(ordered.removeFirst())
    }

    private fun dispatchPress(press: Press) {
        when (press.result) {
            Result.Tap -> {
                val layout = press.layout
                if (layout == null) {
                    if (press.contactKey.view.isEnabled) press.contactKey.view.performClick()
                    return
                }
                // Earlier contacts may have changed the prefix, even if this thumb already lifted.
                val label = touchPolicy?.resolve(press.x, press.y, layout.geometry)
                val key = layout.hits.firstOrNull {
                    it.geometry.label == label && it.contains(press.x, press.y, extraFraction = .3f)
                } ?: press.contactKey
                if (!key.view.isEnabled) return
                tapHint?.invoke(if (press.native === key) nearbyLetter(press, key.geometry, layout.geometry) else null)
                if (key.view.performClick()) touchPolicy?.accepted(press.x, press.y, key.geometry)
            }
            Result.Punctuation -> press.punctuation?.let { typePunctuation?.invoke(it) }
            Result.LongPress -> dispatchLongPress(press)
            else -> Unit
        }
    }

    private fun dispatchLongPress(press: Press) {
        val key = press.native?.view?.takeIf { it.isEnabled } ?: return
        val stop = repeatStops[key]
        if (stop == null) {
            key.performLongClick()
            return
        }
        if (repeatOwner != null) return
        val ended = press.ended
        if (!ended) repeatOwner = press
        if (!key.performLongClick()) {
            if (repeatOwner === press) repeatOwner = null
        } else if (ended) {
            stop()
        }
    }

    private fun nearbyLetter(press: Press, origin: TouchKey, geometry: List<TouchKey>): Char? {
        if (distance(origin, press.x, press.y) <= .30) return null
        return geometry.asSequence().filter { it != origin }
            .minByOrNull { distance(it, press.x, press.y) }?.takeIf { distance(it, press.x, press.y) < .77 }
            ?.label?.singleOrNull()
    }

    private fun distance(key: TouchKey, x: Float, y: Float) =
        hypot(((x - key.x) / key.width).toDouble(), ((y - key.y) / key.height).toDouble())

    private fun point(x: Float, y: Float): GlidePoint {
        val q = checkNotNull(glideOrigin)
        return GlidePoint(((x - q.x) / pitch).toDouble(), ((y - q.y) / rowHeight).toDouble())
    }

    private fun append(x: Float, y: Float): GlidePoint {
        val next = point(x, y)
        val previous = points.lastOrNull()
        if (previous != null && hypot(previous.x - next.x, previous.y - next.y) < .09) return next
        if (points.size >= 192) {
            for (i in points.lastIndex - 1 downTo 1 step 2) points.removeAt(i)
            path.reset()
            val origin = checkNotNull(glideOrigin)
            points.forEachIndexed { i, p ->
                val px = origin.x + p.x.toFloat() * pitch
                val py = origin.y + p.y.toFloat() * rowHeight
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
        }
        points.add(next)
        if (previous == null) path.moveTo(x, y) else path.lineTo(x, y)
        return next
    }

    private fun updateGlide(event: MotionEvent, moving: Boolean) {
        val id = glidePointer ?: return
        val index = event.findPointerIndex(id)
        if (index < 0) return
        val press = active[id]
        val mayClassify = press?.result != Result.LongPress
        val timeout = ViewConfiguration.getLongPressTimeout()
        for (history in 0 until event.historySize) {
            val time = event.getHistoricalEventTime(history)
            addGlideSample(event.getHistoricalX(index, history), event.getHistoricalY(index, history), time,
                moving && mayClassify && time - event.downTime < timeout, press)
        }
        val time = event.eventTime
        val sustainedOnRelease = !moving && deferredAdjacentGlide && press != null && !withinRolloverTime(press, time)
        addGlideSample(event.getX(index), event.getY(index), time,
            mayClassify && (moving || sustainedOnRelease) && time - event.downTime < timeout, press)
        if (swiping && trail) invalidate()
    }

    private fun addGlideSample(x: Float, y: Float, time: Long, mayStart: Boolean, press: Press?) {
        val dest = append(x, y)
        if (swiping || !mayStart) return
        val origin = points.first()
        val travel = hypot(dest.x - origin.x, dest.y - origin.y)
        if (travel <= 1.05) return
        val native = press?.let { rolloverOrigin(it, x, y) }
        if (travel <= MAX_ROLLOVER_TRAVEL && press != null && native != null && withinRolloverTime(press, time) &&
            press.layout?.touchesAdjacentLetter(native, x, y) == true) {
            // Keep collecting the path until it leaves the short adjacent-key roll corridor.
            deferredAdjacentGlide = true
            return
        }
        swiping = true
        if (press != null) resolve(press, Result.Discarded)
    }

    private fun resetGlide() {
        glidePointer = null
        swiping = false
        deferredAdjacentGlide = false
        points.clear()
        path.reset()
        invalidate()
    }

    fun clearPresses() {
        active.values.forEach { press ->
            finishPress(press)
            resolve(press, Result.Discarded)
        }
        active.clear()
        ordered.clear()
        resetGlide()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!onFilterTouchEventForSecurity(event)) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (active.isNotEmpty()) clearPresses() else resetGlide()
            routeKeys = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
                accessibility?.isTouchExplorationEnabled != true
        }
        if (!routeKeys) return super.dispatchTouchEvent(event)

        val hadPress = active.isNotEmpty()
        val actionIndex = event.actionIndex
        var glideResult: List<GlidePoint>? = null
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (startPress(event, actionIndex)?.layout != null && allowGlide && glideOrigin != null) {
                    glidePointer = event.getPointerId(actionIndex)
                    append(event.x, event.y)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                resetGlide()
                startPress(event, actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                updateGlide(event, moving = true)
                active.forEach { (id, press) ->
                    val index = event.findPointerIndex(id)
                    if (index >= 0) {
                        val x = event.getX(index)
                        if (punctuationOwner === press) {
                            val y = event.getY(index)
                            if (punctuationPalette?.isOpen == true) {
                                punctuationPalette?.move(x, y)
                                return@forEach
                            }
                            if (abs(x - press.x) > touchSlop || abs(y - press.y) > touchSlop)
                                closePunctuation(press)
                        }
                        val drag = press.cursorDrag
                        if (drag != null && (press.result == Result.Pending || drag.moved)) {
                            drag.update(x) { resolve(press, Result.Discarded) }
                        }
                        if (press.result == Result.Pending && !acceptsTapMotion(press, event, index)) {
                            resolve(press, Result.Discarded)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    updateGlide(event, moving = false)
                    if (swiping) glideResult = points.toList()
                    resetGlide()
                }
                val id = event.getPointerId(actionIndex)
                active.remove(id)?.let { press ->
                    finishPress(press)
                    val palette = punctuationPalette
                    if (punctuationOwner === press && palette?.isOpen == true &&
                        event.eventTime - press.downTime >= QuickPunctuationPalette.holdMillis()) {
                        palette.move(event.getX(actionIndex), event.getY(actionIndex))
                        press.punctuation = palette.highlighted
                        resolve(press, if (press.punctuation == null) Result.Discarded else Result.Punctuation)
                    } else if (press.result == Result.Pending) {
                        val inside = acceptsTapPosition(press, event.getX(actionIndex), event.getY(actionIndex), event.eventTime)
                        resolve(press, if (inside) Result.Tap else Result.Discarded)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> clearPresses()
        }
        val handledByChildren = super.dispatchTouchEvent(event)
        drain()
        glideResult?.let(commit)
        return handledByChildren || hadPress || active.isNotEmpty()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean =
        (routeKeys && active.isNotEmpty()) || super.onTouchEvent(event)

    override fun onDetachedFromWindow() {
        clearPresses()
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (swiping && trail) canvas.drawPath(path, paint)
    }

    private companion object {
        const val SHORT_TOUCH_WINDOW_MS = 200L
        const val MAX_ROLLOVER_TRAVEL = 1.10f
    }
}
