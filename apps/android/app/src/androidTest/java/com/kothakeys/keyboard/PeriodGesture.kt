package com.kothakeys.keyboard

import android.app.UiAutomation
import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertTrue

/** Sends the original and overlapping fingers through Android's real input dispatcher. */
internal class PeriodGesture(private val automation: UiAutomation) {
    private val contacts = linkedMapOf<Int, PointF>()
    private var downTime = 0L

    fun down(id: Int, point: PointF, sync: Boolean = true) {
        check(id !in contacts)
        if (contacts.isEmpty()) downTime = SystemClock.uptimeMillis()
        contacts[id] = point
        send(if (contacts.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, id, sync)
    }

    fun move(id: Int, point: PointF) {
        check(id in contacts)
        contacts[id] = point
        send(MotionEvent.ACTION_MOVE, id, true)
    }

    fun up(id: Int, sync: Boolean = true) {
        check(id in contacts)
        send(if (contacts.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, id, sync)
        contacts.remove(id)
    }

    fun cancel() {
        if (contacts.isEmpty()) return
        send(MotionEvent.ACTION_CANCEL, contacts.keys.first(), true)
        contacts.clear()
    }

    private fun send(action: Int, changedId: Int, sync: Boolean) {
        val props = contacts.keys.map {
            MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }.toTypedArray()
        val coords = contacts.values.map { point ->
            MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = 1f; size = .1f }
        }.toTypedArray()
        val indexed = action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP
        val index = if (indexed) contacts.keys.indexOf(changedId) else 0
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(),
            action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), contacts.size, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            assertTrue("Injected ${MotionEvent.actionToString(event.action)}", automation.injectInputEvent(event, sync))
        } finally { event.recycle() }
    }
}
