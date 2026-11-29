package com.kothakeys.keyboard

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inspector.WindowInspector

/** Main-thread test observer on the live IME window. Sessions contain only one synthetic trial. */
internal class RapidInputWindowTrace private constructor(private val window: Window) {
    private val previous = checkNotNull(window.callback)
    private val samples = mutableListOf<String>()
    private var recording = false
    private val observer = object : Window.Callback by previous {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (recording && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) record(event)
            return previous.dispatchTouchEvent(event)
        }
    }

    init { window.callback = observer }

    fun begin() {
        samples.clear()
        recording = true
    }

    fun end(): List<String> {
        recording = false
        return samples.toList()
    }

    fun close() {
        recording = false
        if (window.callback === observer) window.callback = previous
        samples.clear()
    }

    private fun record(event: MotionEvent) {
        val received = SystemClock.uptimeMillis()
        val action = MotionEvent.actionToString(event.action)
        val changedId = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                event.getPointerId(event.actionIndex)
            else -> -1
        }
        // Native coordinates are window-local; the injected coordinates use the screen origin.
        val offsetX = event.rawX - event.x
        val offsetY = event.rawY - event.y
        val coords = MotionEvent.PointerCoords()
        for (position in 0..event.historySize) {
            val current = position == event.historySize
            val time = if (current) event.eventTime else event.getHistoricalEventTime(position)
            val kind = if (current) "current" else "history"
            for (pointer in 0 until event.pointerCount) {
                if (current) event.getPointerCoords(pointer, coords)
                else event.getHistoricalPointerCoords(pointer, position, coords)
                samples += "$time\t$received\t$action\t$changedId\t$kind\t${event.getPointerId(pointer)}\t" +
                    "${coords.x + offsetX}\t${coords.y + offsetY}\t${coords.isResampled}"
            }
        }
    }

    companion object {
        fun attach(): RapidInputWindowTrace {
            val grid = WindowInspector.getGlobalWindowViews().asSequence()
                .filter { (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_INPUT_METHOD }
                .firstNotNullOfOrNull { it.findGrid() } ?: error("No live test IME window")
            val ime = grid.context as KothaIme
            return RapidInputWindowTrace(checkNotNull(ime.window.window))
        }

        private fun View.findGrid(): LetterGestureView? {
            if (this is LetterGestureView) return this
            if (this is ViewGroup) for (index in 0 until childCount) {
                getChildAt(index).findGrid()?.let { return it }
            }
            return null
        }
    }
}
