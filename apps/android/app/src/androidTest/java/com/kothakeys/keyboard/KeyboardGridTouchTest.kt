package com.kothakeys.keyboard

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
        touchPolicy: KeyboardTouchPolicy? = null, glide: Boolean = false, shifted: () -> Unit = {},
        chooseLanguage: () -> Unit = {}, typed: (() -> Unit)? = null, moveCursor: (Boolean) -> Unit = {},
        repeatStarted: () -> Unit = {}, repeatStopped: () -> Unit = {},
    ) {
        instrumentation.runOnMainSync {
            val views = KeyboardViews(activity, KeyboardColors.from(dark = false), KeyboardHeight.Standard)
            keyboard = KeyboardGrid(views, { text ->
                output.append(text)
                hints.add(hint)
                hint = null
                typed?.invoke()
            }, shifted, {}, {}, chooseLanguage, { output.append('⌫') }, repeatStarted, repeatStopped,
                { output.append('\n') }, {}, { hint = it }, { glides.add(it) }, { glide }, { false }, moveCursor,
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

    @Test fun staleEventTimestampsDoNotTurnShortTapsIntoHolds() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), chooseLanguage = { output.append("[language picker]") })
        for (name in listOf("y", "Space")) {
            send {
                val touch = controlFinger(0, name)
                val stampedDown = SystemClock.uptimeMillis() - ViewConfiguration.getLongPressTimeout() - 250L
                event(MotionEvent.ACTION_DOWN, touch, stampedTime = stampedDown)
                // The short UP arrives on a later UI turn after the stale DOWN was dispatched.
                Handler(Looper.getMainLooper()).post {
                    event(MotionEvent.ACTION_UP, touch, stampedTime = stampedDown + 48L)
                }
            }
        }
        assertEquals("y ", output.toString())
        assertEquals(listOf("y"), accepted)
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

    @Test fun overlappingBorderTapUsesTheLetterCommittedAheadOfIt() {
        val accepted = mutableListOf<String>()
        val calibration = TouchCalibration()
        val language = activity.assets.open("touch-language.tsv").bufferedReader().use {
            TouchLanguage(it.lineSequence())
        }
        loadGrid(touchPolicy = object : KeyboardTouchPolicy {
            override fun resolve(x: Float, y: Float, keys: List<TouchKey>) =
                calibration.choose(x, y, keys, language.after("en", output.toString()))

            override fun accepted(x: Float, y: Float, key: TouchKey) {
                accepted.add(key.label)
            }
        })
        send {
            val edge = finger(1, 'g', columnFraction = .94f)
            event(MotionEvent.ACTION_DOWN, edge)
            event(MotionEvent.ACTION_UP, edge)
        }
        assertEquals("g", output.toString())
        send {
            output.clear()
            accepted.clear()
            val t = finger(0, 't')
            val edge = finger(1, 'g', columnFraction = .94f)
            event(MotionEvent.ACTION_DOWN, t)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), t, edge)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), t, edge)
        }
        assertEquals("", output.toString())
        send { event(MotionEvent.ACTION_UP, finger(0, 't')) }
        assertEquals("th", output.toString())
        assertEquals(listOf("t", "h"), accepted)
    }

    @Test fun rapidTwoThumbBurstKeepsRepeatedKeysAndReusedPointerIds() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted))
        send {
            listOf('l' to 'e', 't' to 't', 'e' to 'r', 'e' to 'd').forEach { (left, right) ->
                val first = finger(0, left, columnFraction = .34f)
                val second = finger(1, right, columnFraction = .66f)
                event(MotionEvent.ACTION_DOWN, first, elapsedMillis = 45L)
                event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), first, second, elapsedMillis = 55L)
                event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), first, second, elapsedMillis = 30L)
                event(MotionEvent.ACTION_UP, first, elapsedMillis = 15L)
            }
        }
        assertEquals("lettered", output.toString())
        assertEquals("lettered".map(Char::toString), accepted)
    }

    @Test fun overlappingYouPreservesTheOriginalOThroughNeighborRelease() {
        val trials = mutableListOf<Pair<String, List<String>>>()
        for ((oColumnFraction, moveOutsideOriginalSlop) in listOf(.50f to false, .15f to false, .15f to true)) {
            val trace = mutableListOf<String>()
            val calibration = TouchCalibration()
            loadGrid(glide = true, typed = { trace.add("type:$output") }, touchPolicy = object : KeyboardTouchPolicy {
                override fun resolve(x: Float, y: Float, keys: List<TouchKey>): String? =
                    calibration.choose(x, y, keys).also { trace.add("score:$it") }

                override fun accepted(x: Float, y: Float, key: TouchKey) {
                    trace.add("accepted:${key.label}")
                }
            })
            send {
                output.clear()
                val y = finger(0, 'y')
                val o = finger(1, 'o', columnFraction = oColumnFraction)
                val oNearI = finger(1, 'o', columnFraction = -.17f)
                val oAtI = finger(1, 'i')
                val u = finger(0, 'u')
                trace.add("Y down #0")
                event(MotionEvent.ACTION_DOWN, y)
                trace.add("O down #1 at slot fraction $oColumnFraction, +36ms")
                event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), y, o, elapsedMillis = 36L)
                trace.add("Y up #0, O age 25ms")
                event(pointerAction(MotionEvent.ACTION_POINTER_UP, 0), y, o, elapsedMillis = 25L)
                trace.add("O move toward I, O age 75ms")
                event(MotionEvent.ACTION_MOVE, oNearI, elapsedMillis = 50L)
                trace.add("U down #0, O age 115ms")
                event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), oNearI, u, elapsedMillis = 40L)
                if (moveOutsideOriginalSlop) {
                    trace.add("O move to I center, O age 150ms")
                    event(MotionEvent.ACTION_MOVE, oAtI, u, elapsedMillis = 35L)
                }
                trace.add("O up #1 over I, O age 160ms")
                event(pointerAction(MotionEvent.ACTION_POINTER_UP, 0), oAtI, u,
                    elapsedMillis = if (moveOutsideOriginalSlop) 10L else 45L)
                trace.add("U up #0")
                event(MotionEvent.ACTION_UP, u)
            }
            val sequence = trace.joinToString(" | ")
            Log.i("KothaSyntheticTouch", sequence)
            trials.add(output.toString() to trace)
            assertTrue(glides.isEmpty())
        }
        assertEquals(trials.joinToString("\n") { it.second.joinToString(" | ") },
            listOf("you", "you", "you"), trials.map { it.first })
        for ((_, trace) in trials) {
            assertEquals(listOf("accepted:y", "accepted:o", "accepted:u"), trace.filter { it.startsWith("accepted:") })
        }
    }

    @Test fun firstFingerCanRollAfterAnOverlappingSecondFingerLifts() = send {
        val o = finger(0, 'o', columnFraction = .15f)
        val oAtI = finger(0, 'i')
        val u = finger(1, 'u')
        event(MotionEvent.ACTION_DOWN, o)
        event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), o, u, elapsedMillis = 40L)
        event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), o, u, elapsedMillis = 55L)
        event(MotionEvent.ACTION_MOVE, oAtI, elapsedMillis = 35L)
        event(MotionEvent.ACTION_UP, oAtI, elapsedMillis = 25L)
    }.also { assertEquals("ou", output.toString()) }

    @Test fun sequentialNearEdgeTapSurvivesShortMotionIntoAnAdjacentKey() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            val y = finger(0, 'y')
            val oAtLeftEdge = finger(0, 'o', columnFraction = .15f)
            val i = finger(0, 'i')
            val u = finger(0, 'u')
            event(MotionEvent.ACTION_DOWN, y)
            event(MotionEvent.ACTION_UP, y, elapsedMillis = 44L)
            event(MotionEvent.ACTION_DOWN, oAtLeftEdge, elapsedMillis = 28L)
            event(MotionEvent.ACTION_MOVE, i, elapsedMillis = 85L)
            event(MotionEvent.ACTION_UP, i, elapsedMillis = 33L)
            event(MotionEvent.ACTION_DOWN, u, elapsedMillis = 24L)
            event(MotionEvent.ACTION_UP, u, elapsedMillis = 45L)
        }
        val trace = "Sequential contacts. O down −0.35 pitch, reaches I at 85 ms and lifts at 118 ms. " +
            "Accepted=$accepted. Text=$output. Glides=${glides.size}."
        Log.i("KothaSyntheticTouch", trace)
        assertEquals(trace, "you", output.toString())
        assertEquals(listOf("y", "o", "u"), accepted)
        assertTrue(glides.isEmpty())
    }

    @Test fun observedYouPathKeepsTheTapThatStartsOnO() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            val y = finger(0, 'y', rowFraction = .77f, columnFraction = .68f)
            val yRelease = finger(0, 'y', rowFraction = .74f, columnFraction = 1.15f)
            val o = finger(0, 'o', rowFraction = .38f, columnFraction = .25f)
            val oFirstMove = finger(0, 'o', rowFraction = .50f, columnFraction = -.27f)
            val oLastMove = finger(0, 'o', rowFraction = .56f, columnFraction = -.61f)
            val u = finger(0, 'u', rowFraction = .82f, columnFraction = .52f)
            event(MotionEvent.ACTION_DOWN, y)
            event(MotionEvent.ACTION_MOVE, yRelease, elapsedMillis = 100L)
            event(MotionEvent.ACTION_UP, yRelease, elapsedMillis = 22L)
            event(MotionEvent.ACTION_DOWN, o, elapsedMillis = 78L)
            event(MotionEvent.ACTION_MOVE, oFirstMove, elapsedMillis = 33L)
            event(MotionEvent.ACTION_MOVE, oLastMove, elapsedMillis = 34L)
            event(MotionEvent.ACTION_UP, oLastMove, elapsedMillis = 28L)
            event(MotionEvent.ACTION_DOWN, u, elapsedMillis = 38L)
            event(MotionEvent.ACTION_UP, u, elapsedMillis = 108L)
        }
        val trace = "Video-derived x/y MOVE samples, synthetic lifts between sequential contacts. " +
            "Accepted=$accepted. Text=$output. Glides=${glides.size}."
        Log.i("KothaSyntheticTouch", trace)
        assertEquals(trace, "you", output.toString())
        assertEquals(listOf("y", "o", "u"), accepted)
        assertTrue(glides.isEmpty())
    }

    @Test fun firstTapCanMoveBeforeTheSecondFingerArrivesAndStillKeepOrder() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            val aAtRightEdge = finger(0, 'a', columnFraction = .85f)
            val s = finger(0, 's')
            val t = finger(1, 't')
            event(MotionEvent.ACTION_DOWN, aAtRightEdge)
            event(MotionEvent.ACTION_MOVE, s, elapsedMillis = 80L)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), s, t, elapsedMillis = 28L)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), s, t, elapsedMillis = 32L)
            event(MotionEvent.ACTION_UP, s, elapsedMillis = 23L)
        }
        val trace = "A down +0.35 pitch, reaches S at 80 ms, T down at 108 ms, T lifts first. " +
            "Accepted=$accepted. Text=$output. Glides=${glides.size}."
        Log.i("KothaSyntheticTouch", trace)
        assertEquals(trace, "at", output.toString())
        assertEquals(listOf("a", "t"), accepted)
        assertTrue(glides.isEmpty())
    }

    @Test fun batchedMovementKeepsAGenuineGlideEvenWhenTheLastSampleReturnsToTheStart() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            val q = finger(0, 'q')
            val w = finger(0, 'w')
            val e = finger(0, 'e')
            event(MotionEvent.ACTION_DOWN, q)
            batchedMove(w, e, q)
            event(MotionEvent.ACTION_UP, q, elapsedMillis = 30L)
        }
        assertEquals("", output.toString())
        assertEquals(1, glides.size)
        assertTrue(glides.single().size >= 4)
        assertTrue(accepted.isEmpty())
    }

    @Test fun aHistoricalOvershootWithinTheAdjacentKeyDoesNotConvertARollIntoAGlide() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            event(MotionEvent.ACTION_DOWN, finger(0, 'y', rowFraction = .77f, columnFraction = .62f))
            val approach = finger(0, 'y', rowFraction = .75f, columnFraction = 1.05f)
            val overshoot = finger(0, 'y', rowFraction = .74f, columnFraction = 1.69f)
            val release = finger(0, 'y', rowFraction = .74f, columnFraction = 1.64f)
            batchedMove(approach, overshoot, release)
            event(MotionEvent.ACTION_UP, release, elapsedMillis = 25L)
        }
        val trace = "Synthetic MOVE history: Y +1.07-width sample, then +1.02-width release in U. " +
            "Accepted=$accepted. Text=$output. Glides=${glides.size}."
        Log.i("KothaSyntheticTouch", trace)
        assertEquals(trace, "y", output.toString())
        assertEquals(listOf("y"), accepted)
        assertTrue(glides.isEmpty())
    }

    @Test fun aMultiKeyGlideCanContinueThroughTheAdjacentOvershootPoint() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            event(MotionEvent.ACTION_DOWN, finger(0, 'y', rowFraction = .77f, columnFraction = .62f))
            batchedMove(
                finger(0, 'y', rowFraction = .75f, columnFraction = 1.05f),
                finger(0, 'y', rowFraction = .74f, columnFraction = 1.69f),
                finger(0, 'y', rowFraction = .74f, columnFraction = 1.64f),
            )
            event(MotionEvent.ACTION_MOVE, finger(0, 'i'), elapsedMillis = 24L)
            event(MotionEvent.ACTION_MOVE, finger(0, 'o'), elapsedMillis = 24L)
            event(MotionEvent.ACTION_UP, finger(0, 'o'), elapsedMillis = 22L)
        }
        assertEquals("", output.toString())
        assertEquals(1, glides.size)
        assertTrue(glides.single().size >= 5)
        assertTrue(accepted.isEmpty())
    }

    @Test fun aSustainedAdjacentSwipeCanStillBecomeAGlideAtRelease() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            val y = finger(0, 'y', rowFraction = .77f, columnFraction = .62f)
            val approach = finger(0, 'y', rowFraction = .75f, columnFraction = 1.05f)
            val adjacent = finger(0, 'y', rowFraction = .74f, columnFraction = 1.69f)
            event(MotionEvent.ACTION_DOWN, y)
            event(MotionEvent.ACTION_MOVE, approach, elapsedMillis = 30L)
            event(MotionEvent.ACTION_MOVE, adjacent, elapsedMillis = 60L)
            event(MotionEvent.ACTION_UP, adjacent, elapsedMillis = 150L)
        }
        assertEquals("", output.toString())
        assertEquals(1, glides.size)
        assertTrue(glides.single().size >= 3)
        assertTrue(accepted.isEmpty())
    }

    @Test fun aDiagonalSwipeCanBecomeAGlideBeforeLeavingTheNeighboringSlot() {
        loadGrid(glide = true)
        send {
            val y = finger(0, 'y', rowFraction = .80f, columnFraction = .62f)
            val approach = finger(0, 'y', rowFraction = .55f, columnFraction = 1.12f)
            val adjacent = finger(0, 'y', rowFraction = .24f, columnFraction = 1.69f)
            event(MotionEvent.ACTION_DOWN, y)
            event(MotionEvent.ACTION_MOVE, approach, elapsedMillis = 35L)
            event(MotionEvent.ACTION_MOVE, adjacent, elapsedMillis = 35L)
            event(MotionEvent.ACTION_UP, adjacent, elapsedMillis = 25L)
        }
        assertEquals("", output.toString())
        assertEquals(1, glides.size)
    }

    @Test fun aBatchedEscapeWithGlideOffStillCancelsAfterReturningToTheStartingKey() = send {
        val q = finger(0, 'q')
        event(MotionEvent.ACTION_DOWN, q)
        batchedMove(finger(0, 'w'), finger(0, 'e'), q)
        event(MotionEvent.ACTION_UP, q, elapsedMillis = 30L)
    }.also { assertEquals("", output.toString()) }

    @Test fun returningAfterTheRolloverWindowOrCancelingDoesNotType() = send {
        val o = finger(0, 'o', columnFraction = .15f)
        val i = finger(0, 'i')
        event(MotionEvent.ACTION_DOWN, o)
        event(MotionEvent.ACTION_MOVE, i, elapsedMillis = 65L)
        event(MotionEvent.ACTION_UP, o, elapsedMillis = 250L)
        event(MotionEvent.ACTION_DOWN, o)
        event(MotionEvent.ACTION_MOVE, i, elapsedMillis = 65L)
        event(MotionEvent.ACTION_CANCEL, i, elapsedMillis = 30L)
    }.also { assertEquals("", output.toString()) }

    @Test fun finalUCanRollToItsNeighborAndLiftBeforeO() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted), glide = true)
        send {
            val y = finger(0, 'y')
            val o = finger(0, 'o')
            val u = finger(1, 'u', columnFraction = .15f)
            val uAtY = finger(1, 'y')
            event(MotionEvent.ACTION_DOWN, y)
            event(MotionEvent.ACTION_UP, y, elapsedMillis = 45L)
            event(MotionEvent.ACTION_DOWN, o, elapsedMillis = 30L)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), o, u, elapsedMillis = 32L)
            event(MotionEvent.ACTION_MOVE, o, uAtY, elapsedMillis = 120L)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), o, uAtY, elapsedMillis = 25L)
        }
        assertEquals("y", output.toString())
        send { event(MotionEvent.ACTION_UP, finger(0, 'o')) }
        assertEquals("you", output.toString())
        assertEquals(listOf("y", "o", "u"), accepted)
        assertTrue(glides.isEmpty())
    }

    @Test fun prolongedOrLongDistanceOverlappingDragsStillCancel() = send {
        for ((destination, moveDelay) in listOf('u' to 80L, 'i' to 300L)) {
            val y = finger(0, 'y')
            val o = finger(1, 'o')
            val drag = finger(1, destination)
            event(MotionEvent.ACTION_DOWN, y)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), y, o, elapsedMillis = 36L)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 0), y, o, elapsedMillis = 25L)
            event(MotionEvent.ACTION_MOVE, drag, elapsedMillis = moveDelay)
            event(MotionEvent.ACTION_UP, drag, elapsedMillis = 35L)
        }
    }.also { assertEquals("yy", output.toString()) }

    @Test fun aGapContactKeepsSpaceAndBackspaceReachableToTheOtherThumb() {
        val accepted = mutableListOf<String>()
        loadGrid(touchPolicy = trackingPolicy(accepted))
        send {
            val gap = finger(0, 'a', columnFraction = -.06f)
            val space = controlFinger(1, "Space")
            val backspace = controlFinger(1, "Backspace")
            event(MotionEvent.ACTION_DOWN, gap)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), gap, space)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), gap, space)
            event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), gap, backspace)
            event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), gap, backspace)
        }
        assertEquals("", output.toString())
        send { event(MotionEvent.ACTION_UP, finger(0, 'a', columnFraction = -.06f)) }
        assertEquals("a ⌫", output.toString())
        assertEquals(listOf("a"), accepted)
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

    @Test fun aCompletedSpaceDoesNotDependOnTheNextGesturesCancel() = send {
        val space = controlFinger(0, "Space")
        val next = finger(0, 'y')
        event(MotionEvent.ACTION_DOWN, space)
        event(MotionEvent.ACTION_UP, space)
        event(MotionEvent.ACTION_DOWN, next, elapsedMillis = 0L)
        event(MotionEvent.ACTION_CANCEL, next)
    }.also { assertEquals(" ", output.toString()) }

    @Test fun overlappingSpaceContactsEachProduceOneTapAndAccessibilityStillClicks() = send {
        reverseLift(controlFinger(0, "Space", .34f), controlFinger(1, "Space", .66f))
        assertTrue(controlView("Space").performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
    }.also { assertEquals("   ", output.toString()) }

    @Test fun draggingSpaceMovesTheCursorWithoutAddingASpace() {
        val directions = mutableListOf<Boolean>()
        loadGrid(moveCursor = { directions.add(it) })
        send {
            val first = controlFinger(0, "Space", .2f)
            val last = controlFinger(0, "Space", .8f)
            event(MotionEvent.ACTION_DOWN, first)
            event(MotionEvent.ACTION_MOVE, last)
            event(MotionEvent.ACTION_UP, last)
        }
        assertEquals("", output.toString())
        assertTrue(directions.isNotEmpty() && directions.all { it })
    }

    @Test fun holdingSpaceOpensLanguageSelectionWithoutAddingASpace() {
        val held = CountDownLatch(1)
        loadGrid(chooseLanguage = { held.countDown() })
        send { event(MotionEvent.ACTION_DOWN, controlFinger(0, "Space")) }
        assertTrue(held.await(2, TimeUnit.SECONDS))
        send { event(MotionEvent.ACTION_UP, controlFinger(0, "Space")) }
        assertEquals("", output.toString())
    }

    @Test fun backspaceHoldStartsAndStopsRepeatWithoutAddingATap() {
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        loadGrid(repeatStarted = { started.countDown() }, repeatStopped = { stopped.countDown() })
        send { event(MotionEvent.ACTION_DOWN, controlFinger(0, "Backspace")) }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        send { event(MotionEvent.ACTION_UP, controlFinger(0, "Backspace")) }
        assertTrue(stopped.await(2, TimeUnit.SECONDS))
        assertEquals("", output.toString())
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

    @Test fun punctuationAndEnterStayAfterAnEarlierLetterWhenLiftedFirst() {
        for ((letter, key) in listOf('h' to "Comma", 'i' to "Period", 'j' to "Enter")) {
            val before = output.toString()
            send { liftSecondFirst(finger(0, letter), controlFinger(1, key)) }
            assertEquals(before, output.toString())
            send { event(MotionEvent.ACTION_UP, finger(0, letter)) }
        }
        assertEquals("h,i.j\n", output.toString())
    }

    @Test fun shortPeriodContactPreviewsAndCanAbortBeforeTheHoldOpens() {
        send {
            val period = controlFinger(0, "Period")
            val deck = grid as LetterGestureView
            event(MotionEvent.ACTION_DOWN, period)
            assertEquals(false, deck.punctuationPalette?.isOpen)
            assertEquals("", output.toString())
            event(MotionEvent.ACTION_UP, period, elapsedMillis = 25)
            assertEquals(".", output.toString())
            assertTrue(deck.punctuationPalette == null)

            event(MotionEvent.ACTION_DOWN, period)
            val escaped = finger(0, 't')
            event(MotionEvent.ACTION_MOVE, escaped, elapsedMillis = 15)
            event(MotionEvent.ACTION_UP, escaped, elapsedMillis = 15)
            assertTrue(deck.punctuationPalette == null)
            assertEquals(".", output.toString())
        }
    }

    @Test fun delayedDeliveryOfAShortPeriodReleaseStillTypesOneDot() {
        val timer = CountDownLatch(1)
        val start = SystemClock.uptimeMillis()
        send {
            event(MotionEvent.ACTION_DOWN, controlFinger(0, "Period"), stampedTime = start)
            Handler(Looper.getMainLooper()).postDelayed({ timer.countDown() },
                ViewConfiguration.getLongPressTimeout().toLong() + 40)
        }
        assertTrue(timer.await(3, TimeUnit.SECONDS))
        send {
            val deck = grid as LetterGestureView
            assertEquals(true, deck.punctuationPalette?.isOpen)
            // Android delivers this up late, but its physical event time is only 35 ms after down.
            event(MotionEvent.ACTION_UP, controlFinger(0, "Period"), stampedTime = start + 35)
            assertEquals(".", output.toString())
            assertTrue(deck.punctuationPalette == null)
        }
    }

    @Test fun bengaliFullStopRetainsItsTapAndOffersAccessiblePunctuation() {
        loadGrid(state = TypingState(TypingLanguage.Bangla))
        send {
            val name = "Bengali full stop"
            val finger = controlFinger(0, name)
            event(MotionEvent.ACTION_DOWN, finger)
            event(MotionEvent.ACTION_UP, finger)
            val key = controlView(name)
            val action = key.createAccessibilityNodeInfo().actionList.single { it.label == "Question mark" }
            assertTrue(key.performAccessibilityAction(action.id, null))
        }
        assertEquals("।?", output.toString())
    }

    @Test fun numericOnlyDecimalKeepsLiteralEntry() {
        loadGrid(traits = EditorTraits(numeric = true, decimal = true))
        send {
            val dot = controlFinger(0, "Decimal point")
            event(MotionEvent.ACTION_DOWN, dot)
            assertTrue((grid as LetterGestureView).punctuationPalette == null)
            event(MotionEvent.ACTION_UP, dot, elapsedMillis = 620)
            assertEquals(".", output.toString())
        }
    }

    @Test fun alphabetShiftAppliesBeforeAnOverlappingLetterLiftedFirst() {
        loadGrid(shifted = { assertTrue(keyboard.updateAlphabetCase(grid, uppercase = true)) }, typed = {
            if (output.length == 1) assertTrue(keyboard.updateAlphabetCase(grid, uppercase = false))
        })
        send {
            reverseLift(controlFinger(0, "Shift. Double tap for caps lock."), finger(1, 'h'))
            reverseLift(finger(0, 'e'), finger(1, 'y'))
        }
        assertEquals("Hey", output.toString())
    }

    @Test fun numericLayersPreserveOverlappingDigitsAndSameKeyRepeats() {
        for ((layer, restricted) in listOf(KeyLayer.Numbers to false, KeyLayer.Alphabet to true)) {
            val accepted = mutableListOf<String>()
            loadGrid(state = TypingState(TypingLanguage.English, layer), traits = EditorTraits(numeric = restricted),
                touchPolicy = trackingPolicy(accepted, mapOf("8" to 100)))
            send {
                output.clear()
                reverseLift(controlFinger(0, "7"), controlFinger(1, "8"))
                reverseLift(controlFinger(0, "7", .34f), controlFinger(1, "7", .66f))
            }
            assertEquals("7877", output.toString())
            assertTrue(accepted.isEmpty())
        }
    }

    @Test fun symbolLayerPreservesOverlappingSymbolsAndSameKeyRepeats() {
        val accepted = mutableListOf<String>()
        loadGrid(state = TypingState(TypingLanguage.English, KeyLayer.Symbols), touchPolicy = trackingPolicy(accepted))
        send {
            reverseLift(finger(0, '@'), finger(1, '#'))
            reverseLift(finger(0, '!', columnFraction = .34f), finger(1, '!', columnFraction = .66f))
        }
        assertEquals("@#!!", output.toString())
        assertTrue(accepted.isEmpty())
    }

    private fun reverseLift(first: Finger, second: Finger) {
        liftSecondFirst(first, second)
        event(MotionEvent.ACTION_UP, first)
    }

    private fun liftSecondFirst(first: Finger, second: Finger) {
        event(MotionEvent.ACTION_DOWN, first)
        event(pointerAction(MotionEvent.ACTION_POINTER_DOWN, 1), first, second)
        event(pointerAction(MotionEvent.ACTION_POINTER_UP, 1), first, second)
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

    private fun controlFinger(id: Int, name: String, columnFraction: Float = .5f): Finger {
        return finger(id, controlView(name), .5f, columnFraction)
    }

    private fun controlView(name: String): View {
        val matches = ArrayList<View>()
        grid.findViewsWithText(matches, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return matches.firstOrNull { it.contentDescription?.toString() == name } ?: error("Missing key $name")
    }

    private fun finger(id: Int, letter: Char, rowFraction: Float = .5f, columnFraction: Float = .5f): Finger {
        val key = grid.findViewWithTag<View>(letter)
        return finger(id, key, rowFraction, columnFraction)
    }

    private fun finger(id: Int, key: View, rowFraction: Float, columnFraction: Float): Finger {
        val origin = IntArray(2).also(grid::getLocationOnScreen)
        val keyOrigin = IntArray(2).also(key::getLocationOnScreen)
        return Finger(id, keyOrigin[0] - origin[0] + key.width * columnFraction,
            keyOrigin[1] - origin[1] + key.height * rowFraction)
    }

    private fun pointerAction(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    private fun batchedMove(first: Finger, vararg later: Finger) {
        eventTime += 25L
        val movement = MotionEvent.obtain(downTime, eventTime, MotionEvent.ACTION_MOVE, first.x, first.y, 0)
        try {
            movement.source = InputDevice.SOURCE_TOUCHSCREEN
            for (sample in later) {
                eventTime += 25L
                movement.addBatch(eventTime, sample.x, sample.y, 1f, 1f, 0)
            }
            grid.dispatchTouchEvent(movement)
        } finally {
            movement.recycle()
        }
    }

    private fun event(action: Int, vararg fingers: Finger, elapsedMillis: Long = 8L, stampedTime: Long? = null) {
        eventTime = stampedTime ?: maxOf(SystemClock.uptimeMillis(), eventTime + elapsedMillis)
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
