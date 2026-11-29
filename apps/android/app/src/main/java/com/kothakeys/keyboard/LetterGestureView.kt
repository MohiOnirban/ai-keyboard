package com.kothakeys.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import kotlin.math.hypot

/** Tracks physical letter taps by pointer while standard views handle controls and accessibility. */
internal class LetterGestureView(
    context: Context, private val allowGlide: Boolean, private val trail: Boolean, accent: Int,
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

    private enum class Result { Pending, Tap, LongPress, Discarded }

    private sealed interface Contact {
        val ready: Boolean
    }

    private class Press(val key: KeyHit, val native: KeyHit?, val x: Float, val y: Float) : Contact {
        var result = Result.Pending
        var timeout: Runnable? = null
        val contactKey get() = native ?: key
        override val ready get() = result != Result.Pending
    }

    private class NativeTap(val key: View) : Contact {
        override var ready = false
        var canceled = false
        var action: (() -> Unit)? = null
    }

    var uppercase = false
    var shiftKey: View? = null

    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val letterLabels = linkedMapOf<View, String>()
    private val orderedControls = mutableSetOf<View>()
    private var keys = emptyList<KeyHit>()
    private var geometry = emptyList<TouchKey>()
    private val active = mutableMapOf<Int, Press>()
    private val activeControls = mutableMapOf<Int, NativeTap>()
    private val releasedControls = ArrayDeque<NativeTap>()
    private val ordered = ArrayDeque<Contact>()
    private var routeLetters = false

    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent; alpha = 90; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND; strokeWidth = 7 * resources.displayMetrics.density
    }
    private val points = ArrayList<GlidePoint>()
    private var glideOrigin: TouchKey? = null
    private var glidePointer: Int? = null
    private var swiping = false
    private var pitch = 1f
    private var rowHeight = 1f

    init {
        orientation = VERTICAL
        isMotionEventSplittingEnabled = true
    }

    @SuppressLint("ClickableViewAccessibility")
    fun registerLetter(key: View, label: String) {
        letterLabels[key] = label
        // Retain the native touch target so another finger can still reach a control.
        key.setOnTouchListener { _, _ -> routeLetters }
    }

    fun registerControl(key: View, click: () -> Unit) {
        orderedControls.add(key)
        key.setOnClickListener {
            val released = releasedControls.firstOrNull { it.key === key }
            if (released == null) {
                click()
            } else {
                releasedControls.remove(released)
                if (!released.canceled) released.action = click
                released.ready = true
                drain()
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        keys = letterLabels.map { (key, label) ->
            val row = key.parent as LinearLayout
            KeyHit(key, TouchKey(label, row.left + key.left + key.width / 2f,
                row.top + key.top + key.height / 2f, key.width.toFloat(), key.height.toFloat()))
        }
        geometry = keys.map(KeyHit::geometry)
        glideOrigin = geometry.firstOrNull { it.label == "q" }
        val q = glideOrigin ?: return
        pitch = ((geometry.firstOrNull { it.label == "w" }?.x ?: q.x) - q.x).coerceAtLeast(1f)
        rowHeight = ((geometry.firstOrNull { it.label == "a" }?.y ?: q.y) - q.y).coerceAtLeast(1f)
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

    private fun hit(x: Float, y: Float): Press? {
        val native = keys.firstOrNull { it.contains(x, y) }
        val policy = touchPolicy ?: return native?.let { Press(it, it, x, y) }
        val baseline = native ?: run {
            if (controlAt(x, y) != null) return null
            keys.filter { it.contains(x, y, extraFraction = .12f) }
                .minByOrNull { distance(it.geometry, x, y) } ?: return null
        }
        val label = policy.resolve(x, y, geometry)
        val selected = keys.firstOrNull { it.geometry.label == label && it.contains(x, y, extraFraction = .3f) }
            ?: baseline
        return Press(selected, native, x, y)
    }

    private fun startPress(event: MotionEvent, index: Int): Press? {
        val x = event.getX(index)
        val y = event.getY(index)
        val id = event.getPointerId(index)
        val press = hit(x, y) ?: run {
            val key = controlAt(x, y)
            if (key != null && key in orderedControls) {
                val contact = NativeTap(key)
                activeControls[id] = contact
                ordered.addLast(contact)
            }
            return null
        }
        val key = press.key
        active[id] = press
        ordered.addLast(press)
        val view = key.view
        view.drawableHotspotChanged(x - key.geometry.x + key.geometry.width / 2f,
            y - key.geometry.y + key.geometry.height / 2f)
        view.isPressed = true
        if (press.native?.view?.isLongClickable == true) {
            val timeout = Runnable {
                if (press.result == Result.Pending) {
                    resolve(press, Result.LongPress)
                    drain()
                }
            }
            press.timeout = timeout
            handler.postAtTime(timeout, event.eventTime + ViewConfiguration.getLongPressTimeout())
        }
        return press
    }

    private fun resolve(press: Press, result: Result) {
        if (press.result != Result.Pending) return
        press.result = result
        press.timeout?.let(handler::removeCallbacks)
        press.key.view.isPressed = active.values.any { it.key.view === press.key.view && it.result == Result.Pending }
    }

    private fun drain() {
        while (ordered.isNotEmpty() && ordered.first().ready) {
            when (val contact = ordered.removeFirst()) {
                is NativeTap -> contact.action?.invoke()
                is Press -> dispatchPress(contact)
            }
        }
    }

    private fun dispatchPress(press: Press) {
        val view = press.key.view
        if (!view.isEnabled) return
        when (press.result) {
            Result.Tap -> {
                tapHint?.invoke(if (press.native === press.key) nearbyLetter(press) else null)
                if (view.performClick()) touchPolicy?.accepted(press.x, press.y, press.key.geometry)
            }
            Result.LongPress -> press.native?.view?.performLongClick()
            else -> Unit
        }
    }

    private fun nearbyLetter(press: Press): Char? {
        val origin = press.key.geometry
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

    private fun append(x: Float, y: Float) {
        val next = point(x, y)
        val previous = points.lastOrNull()
        if (previous != null && hypot(previous.x - next.x, previous.y - next.y) < .09) return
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
    }

    private fun updateGlide(event: MotionEvent, moving: Boolean) {
        val id = glidePointer ?: return
        val index = event.findPointerIndex(id)
        if (index < 0) return
        for (history in 0 until event.historySize) {
            append(event.getHistoricalX(index, history), event.getHistoricalY(index, history))
        }
        append(event.getX(index), event.getY(index))
        val origin = points.first()
        val dest = points.last()
        val press = active[id]
        if (!swiping && moving && press?.result != Result.LongPress &&
            event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout() &&
            hypot(dest.x - origin.x, dest.y - origin.y) > 1.05) {
            swiping = true
            if (press != null) resolve(press, Result.Discarded)
        }
        if (swiping && trail) invalidate()
    }

    private fun resetGlide() {
        glidePointer = null
        swiping = false
        points.clear()
        path.reset()
        invalidate()
    }

    private fun clearPresses() {
        active.values.forEach { resolve(it, Result.Discarded) }
        active.clear()
        activeControls.clear()
        releasedControls.forEach { it.canceled = true }
        ordered.clear()
        resetGlide()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!onFilterTouchEventForSecurity(event)) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (active.isNotEmpty() || activeControls.isNotEmpty()) clearPresses() else resetGlide()
            routeLetters = event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
                accessibility?.isTouchExplorationEnabled != true
        }
        if (!routeLetters) return super.dispatchTouchEvent(event)

        val hadPress = active.isNotEmpty()
        val actionIndex = event.actionIndex
        var glideResult: List<GlidePoint>? = null
        var releasedControl: NativeTap? = null
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (startPress(event, actionIndex) != null && allowGlide && glideOrigin != null) {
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
                    if (index >= 0 && !press.contactKey.contains(event.getX(index), event.getY(index), .3f, touchSlop)) {
                        resolve(press, Result.Discarded)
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
                    val inside = press.contactKey.contains(event.getX(actionIndex), event.getY(actionIndex), .3f, touchSlop)
                    resolve(press, if (inside) Result.Tap else Result.Discarded)
                }
                releasedControl = activeControls.remove(id)
                releasedControl?.let(releasedControls::addLast)
            }
            MotionEvent.ACTION_CANCEL -> clearPresses()
        }
        val handledByChildren = super.dispatchTouchEvent(event)
        releasedControl?.let { released ->
            // View posts its click from UP. A drag or long press posts no tap.
            handler.post {
                if (releasedControls.remove(released)) {
                    released.ready = true
                    drain()
                }
            }
        }
        drain()
        glideResult?.let(commit)
        return handledByChildren || hadPress || active.isNotEmpty()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean =
        (routeLetters && active.isNotEmpty()) || super.onTouchEvent(event)

    override fun onDetachedFromWindow() {
        clearPresses()
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (swiping && trail) canvas.drawPath(path, paint)
    }
}
