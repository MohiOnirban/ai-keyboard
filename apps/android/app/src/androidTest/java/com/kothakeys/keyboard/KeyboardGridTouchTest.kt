package com.kothakeys.keyboard

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class KeyboardGridTouchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: Activity
    private lateinit var keyboard: KeyboardGrid
    private lateinit var grid: View
    private val output = StringBuilder()
    private val hints = mutableListOf<Char?>()
    private val glides = mutableListOf<List<GlidePoint>>()
    private var hint: Char? = null
    private var downTime = 0L
    private var eventTime = 0L

    @Before fun attachGrid() {
        activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        loadGrid()
    }

    private fun loadGrid(
        state: TypingState = TypingState(TypingLanguage.English), traits: EditorTraits = EditorTraits(),
        touchPolicy: KeyboardTouchPolicy? = null, glide: Boolean = false, typed: (() -> Unit)? = null,
    ) {
        instrumentation.runOnMainSync {
            val views = KeyboardViews(activity, KeyboardColors.from(dark = false), KeyboardHeight.Standard)
            keyboard = KeyboardGrid(views, { text ->
                output.append(text)
                hints.add(hint)
                hint = null
                typed?.invoke()
            }, {}, {}, {}, {}, { output.append('⌫') }, {}, {}, {}, {}, { hint = it }, { glides.add(it) }, { glide }, { false }, {},
                touchPolicy)
            grid = keyboard.layout(state, traits, "↵", panelEditing = false)
            activity.setContentView(FrameLayout(activity).apply {
                addView(grid, FrameLayout.LayoutParams(-1, views.dp(226)))
            })
        }
        instrumentation.waitForIdleSync()
    }

    @After fun detachGrid() {
        if (::activity.isInitialized) instrumentation.runOnMainSync { activity.finish() }
        instrumentation.waitForIdleSync()
    }

    @Test fun fastGymKeepsTopRowContactWhenThumbDriftsDown() = send {
        val g = finger(7, 'g')
        val y = finger(23, 'y', rowFraction = .92f)
        val yRelease = finger(23, 'y', rowFraction = 1.24f)
        val m = finger(7, 'm')
        event(MotionEvent.ACTION_DOWN, g)
        event(MotionEvent.ACTION_UP, g)
        event(MotionEvent.ACTION_DOWN, y)
        event(MotionEvent.ACTION_MOVE, yRelease)
        event(MotionEvent.ACTION_UP, yRelease)
        event(MotionEvent.ACTION_DOWN, m)
        event(MotionEvent.ACTION_UP, m)
    }.also { assertEquals("gym", output.toString()) }

    @Test fun hTapUsesDownLocationForItsPredictionHint() = send {
        val h = finger(7, 'h')
        event(MotionEvent.ACTION_DOWN, h)
        event(MotionEvent.ACTION_UP, finger(7, 'h', rowFraction = 1.03f))
    }.also {
        assertEquals("h", output.toString())
        assertEquals(listOf<Char?>(null), hints)
    }

    @Test fun twoThumbsUseDownOrderWhenTheSecondThumbLiftsFirst() = send {
        val g = finger(13, 'g')
        val y = finger(21, 'y')
        val m = finger(21, 'm')
        event(MotionEvent.ACTION_DOWN, g)
        event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), g, y)
        event(pointerAction(MotionEvent.ACTION_POINTER_UP, 0), y, g)
        event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 0), m, g)
        event(pointerAction(MotionEvent.ACTION_POINTER_UP, 0), m, g)
        event(MotionEvent.ACTION_UP, g)
    }.also { assertEquals("gym", output.toString()) }

    @Test fun oneShotShiftChangesCaseDuringAnOverlappingTapSequence() {
        loadGrid(state = TypingState(TypingLanguage.English, shift = true), typed = {
            if (output.length == 1) assertTrue(keyboard.updateAlphabetCase(grid, uppercase = false))
        })
        send {
            val h = finger(7, 'h')
            val e = finger(23, 'e')
            event(MotionEvent.ACTION_DOWN, h)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), h, e)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), h, e)
            event(MotionEvent.ACTION_UP, h)
        }
        assertEquals("He", output.toString())
        assertEquals("e", grid.findViewWithTag<View>('e').contentDescription.toString())
    }

    @Test fun cancellationDiscardsBothHeldAndQueuedTaps() {
        send {
            val g = finger(7, 'g')
            val y = finger(23, 'y')
            event(MotionEvent.ACTION_DOWN, g)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), g, y)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), g, y)
            event(MotionEvent.ACTION_CANCEL, g)
            val h = finger(7, 'h')
            event(MotionEvent.ACTION_DOWN, h)
            event(MotionEvent.ACTION_UP, h)
        }
        assertEquals("h", output.toString())
    }

    @Test fun holdingTopRowKeepsItsNativeAlternateAtAnAdaptiveBorder() {
        val typed = CountDownLatch(1)
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted, mapOf("y" to 100)), typed = { typed.countDown() })
        send { event(MotionEvent.ACTION_DOWN, finger(7, 't', columnFraction = .98f)) }
        assertTrue(typed.await(2, TimeUnit.SECONDS))
        send { event(MotionEvent.ACTION_UP, finger(7, 't', columnFraction = .98f)) }
        assertEquals("5", output.toString())
        assertTrue(accepted.isEmpty())
    }

    @Test fun singlePointerGlideDoesNotEmitOrTrainALetter() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            event(MotionEvent.ACTION_DOWN, finger(7, 'q'))
            event(MotionEvent.ACTION_MOVE, finger(7, 'e'))
            event(MotionEvent.ACTION_MOVE, finger(7, 'h'))
            event(MotionEvent.ACTION_UP, finger(7, 'm'))
        }
        assertEquals("", output.toString())
        assertEquals(1, glides.size)
        assertTrue(glides.single().size >= 4)
        assertTrue(accepted.isEmpty())
    }

    @Test fun banglaUsesAdaptiveGeometryAndAccessibilityClicksBypassIt() {
        val accepted = mutableListOf<String>()
        loadGrid(state = TypingState(TypingLanguage.Bangla), touchPolicy = trackingPolicy(accepted, mapOf("আ" to 100)))
        send {
            val edge = finger(7, 'অ', columnFraction = .98f)
            event(MotionEvent.ACTION_DOWN, edge)
            event(MotionEvent.ACTION_UP, edge)
            assertTrue(grid.findViewWithTag<View>('অ').performAccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        assertEquals("আঅ", output.toString())
        assertEquals(listOf("আ"), accepted)
    }

    @Test fun sensitiveFieldsBypassAdaptiveGeometry() {
        val accepted = mutableListOf<String>()
        loadGrid(traits = EditorTraits(sensitive = true), touchPolicy = trackingPolicy(accepted, mapOf("y" to 100)))
        send {
            val edge = finger(7, 't', columnFraction = .98f)
            event(MotionEvent.ACTION_DOWN, edge)
            event(MotionEvent.ACTION_UP, edge)
        }
        assertEquals("t", output.toString())
        assertTrue(accepted.isEmpty())
    }

    @Test fun previousTCanResolveTheAdjacentGHBorderWithoutMovingConfidentTaps() {
        val accepted = mutableListOf<String>()
        val calibration = TouchCalibration()
        loadGrid(touchPolicy = object : KeyboardTouchPolicy {
            override fun resolve(x: Float, y: Float, keys: List<TouchKey>): String? {
                val prior = if (output.endsWith("t")) mapOf("h" to 100) else emptyMap()
                return calibration.choose(x, y, keys, prior)
            }

            override fun accepted(x: Float, y: Float, key: TouchKey) {
                accepted.add(key.label)
            }
        })
        send {
            val t = finger(7, 't')
            val edge = finger(7, 'g', columnFraction = .98f)
            event(MotionEvent.ACTION_DOWN, t)
            event(MotionEvent.ACTION_UP, t)
            event(MotionEvent.ACTION_DOWN, edge)
            event(MotionEvent.ACTION_UP, edge)
            val g = finger(7, 'g')
            event(MotionEvent.ACTION_DOWN, g)
            event(MotionEvent.ACTION_UP, g)
        }
        assertEquals("thg", output.toString())
        assertEquals(listOf("t", "h", "g"), accepted)
    }

    @Test fun spaceReleasedFirstStillFollowsAnEarlierLetter() {
        send {
            val h = finger(7, 'h')
            val space = controlFinger(23, "Space")
            event(MotionEvent.ACTION_DOWN, h)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), h, space)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), h, space)
        }
        assertEquals("", output.toString())
        send { event(MotionEvent.ACTION_UP, finger(7, 'h')) }
        assertEquals("h ", output.toString())
    }

    @Test fun backspaceHeldFirstRunsBeforeALetterReleasedFirst() {
        send {
            val delete = controlFinger(7, "Backspace")
            val h = finger(23, 'h')
            event(MotionEvent.ACTION_DOWN, delete)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), delete, h)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), delete, h)
        }
        assertEquals("", output.toString())
        send { event(MotionEvent.ACTION_UP, controlFinger(7, "Backspace")) }
        assertEquals("⌫h", output.toString())
    }

    private fun trackingPolicy(accepted: MutableList<String>, prior: Map<String, Int> = emptyMap()): KeyboardTouchPolicy {
        val calibration = TouchCalibration()
        return object : KeyboardTouchPolicy {
            override fun resolve(x: Float, y: Float, keys: List<TouchKey>) = calibration.choose(x, y, keys, prior)
            override fun accepted(x: Float, y: Float, key: TouchKey) {
                accepted.add(key.label)
            }
        }
    }

    private fun send(events: () -> Unit) {
        instrumentation.runOnMainSync(events)
        instrumentation.waitForIdleSync()
    }

    private data class Finger(val id: Int, val x: Float, val y: Float)

    private fun controlFinger(id: Int, name: String): Finger {
        val body = grid as ViewGroup
        for (i in 0 until body.childCount) {
            val row = body.getChildAt(i) as ViewGroup
            for (j in 0 until row.childCount) {
                val key = row.getChildAt(j)
                if (key.contentDescription?.toString() == name) return finger(id, key, .5f, .5f)
            }
        }
        error("Missing key $name")
    }

    private fun finger(id: Int, letter: Char, rowFraction: Float = .5f, columnFraction: Float = .5f): Finger {
        val key = grid.findViewWithTag<View>(letter)
        return finger(id, key, rowFraction, columnFraction)
    }

    private fun finger(id: Int, key: View, rowFraction: Float, columnFraction: Float): Finger {
        val row = key.parent as ViewGroup
        return Finger(id, row.left + key.left + key.width * columnFraction, row.top + key.top + key.height * rowFraction)
    }

    private fun pointerAction(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    private fun event(action: Int, vararg fingers: Finger) {
        eventTime = maxOf(SystemClock.uptimeMillis(), eventTime + 8L)
        if (action == MotionEvent.ACTION_DOWN) downTime = eventTime
        val properties = fingers.map { finger -> MotionEvent.PointerProperties().apply {
            id = finger.id
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }.toTypedArray()
        val coordinates = fingers.map { finger -> MotionEvent.PointerCoords().apply {
            x = finger.x
            y = finger.y
            pressure = 1f
            size = 1f
        } }.toTypedArray()
        val event = MotionEvent.obtain(downTime, eventTime, action, fingers.size, properties, coordinates,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            grid.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}
