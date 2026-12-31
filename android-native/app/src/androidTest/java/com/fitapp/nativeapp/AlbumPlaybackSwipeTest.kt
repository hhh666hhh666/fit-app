package com.fitapp.nativeapp

import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.DefaultTimeBar
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AlbumPlaybackSwipeTest {
    private val fixtureWidth = 1080
    private val fixtureHeight = 1920

    private class RecordingView(context: Context) : View(context) {
        val actions = mutableListOf<Int>()
        override fun onTouchEvent(event: MotionEvent): Boolean {
            actions += event.actionMasked
            return true
        }
    }

    private class PlaybackRecording {
        var current = true
        var stops = 0
        var errors = 0
        val moves = mutableListOf<Int>()
        val listener = AlbumPlayback(
            isCurrent = { current },
            onStop = { stops++ },
            onMove = { moves += it },
            onError = { errors++ }
        )

        fun end() = listener.onPlaybackStateChanged(Player.STATE_ENDED)
    }

    private class Fixture(
        val view: AlbumSwipePlayerView,
        val surface: RecordingView,
        val slop: Float,
        val threshold: Float,
        val edge: Float,
        val recording: PlaybackRecording
    ) {
        val moves get() = recording.moves
    }

    private fun onMain(block: (Context) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync { block(inst.targetContext) }
    }

    private fun createFixture(
        context: Context,
        canPrev: Boolean = true,
        canNext: Boolean = true,
        configure: AlbumSwipePlayerView.(Context) -> Unit = {}
    ): Fixture {
        val recording = PlaybackRecording()
        val surface = RecordingView(context)
        val playerView = AlbumSwipePlayerView(context).apply {
            useController = false
            canMove = { delta -> if (delta < 0) canPrev else if (delta > 0) canNext else false }
            playback = recording.listener
            addView(surface, FrameLayout.LayoutParams(fixtureWidth, fixtureHeight))
            configure(context)
            measure(
                View.MeasureSpec.makeMeasureSpec(fixtureWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(fixtureHeight, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, fixtureWidth, fixtureHeight)
        }
        assertEquals(fixtureWidth, playerView.width)
        assertEquals(fixtureHeight, surface.height)
        val density = context.resources.displayMetrics.density
        return Fixture(
            view = playerView,
            surface = surface,
            slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
            threshold = 60f * density,
            edge = 24f * density,
            recording = recording
        )
    }

    private fun sendSingle(view: View, downTime: Long, offsetMs: Long, action: Int, x: Float, y: Float): Boolean {
        val event = MotionEvent.obtain(downTime, downTime + offsetMs, action, x, y, 0)
        try {
            return view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun sendMulti(
        view: View,
        downTime: Long,
        offsetMs: Long,
        action: Int,
        points: List<Triple<Int, Float, Float>>
    ): Boolean {
        val props = Array(points.size) { i ->
            MotionEvent.PointerProperties().apply {
                id = points[i].first
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(points.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = points[i].second
                y = points[i].third
                pressure = 1f
                size = 1f
            }
        }
        val event = MotionEvent.obtain(
            downTime, downTime + offsetMs, action, points.size, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            return view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Test
    fun endBeforeOrAfterInterceptionLetsTheSwipeFinishOnce() = onMain { context ->
        for (delta in listOf(1, -1)) {
            val f = createFixture(context)
            val t = SystemClock.uptimeMillis()
            val x = 540f - delta * f.distance(context)
            sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 540f, 900f)
            if (delta == 1) f.recording.end()
            sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, x, 900f)
            if (delta == -1) f.recording.end()
            assertEquals(0, f.recording.stops)
            sendSingle(f.view, t, 32, MotionEvent.ACTION_UP, x, 900f)
            assertEquals(listOf(delta), f.moves)
            assertEquals(1, f.recording.stops)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)

            f.recording.end()
            sendSingle(f.view, t, 48, MotionEvent.ACTION_UP, x, 900f)
            assertEquals(1, f.recording.stops)
            assertEquals(listOf(delta), f.moves)
        }
    }

    @Test
    fun endFallsBackToCoverOnBoundaryReversalOrCancel() = onMain { context ->
        fun checkSwipe(canNext: Boolean = true, reverse: Boolean = false, cancel: Boolean = false) {
            val f = createFixture(context, canNext = canNext)
            val t = SystemClock.uptimeMillis()
            val x = 600f - f.distance(context)
            sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 600f, 900f)
            sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, x, 900f)
            f.recording.end()
            assertEquals(0, f.recording.stops)
            sendSingle(f.view, t, 32, if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,
                if (reverse) 595f else x, 900f)
            assertTrue(f.moves.isEmpty())
            assertEquals(1, f.recording.stops)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)
        }
        checkSwipe(canNext = false)
        checkSwipe(reverse = true)
        checkSwipe(cancel = true)
    }

    @Test
    fun idleEndIsImmediateAndTimeBarDoesNotBecomeASwipe() = onMain { context ->
        val idle = createFixture(context)
        idle.recording.end()
        assertEquals(1, idle.recording.stops)

        val actions = mutableListOf<Int>()
        val bar = object : DefaultTimeBar(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                actions += event.actionMasked
                return true
            }
        }
        val f = createFixture(context) {
            addView(bar, FrameLayout.LayoutParams(880, 144).apply {
                leftMargin = 100
                topMargin = 1660
            })
        }
        val t = SystemClock.uptimeMillis()
        val x = 300f + f.distance(context)
        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 300f, 1730f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, x, 1730f)
        f.recording.end()
        assertEquals(1, f.recording.stops)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_UP, x, 1730f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), actions)
        assertTrue(f.moves.isEmpty())
    }

    @Test
    fun pendingEndSettlesAsSoonAsSwipeIsRejected() = onMain { context ->
        val t = SystemClock.uptimeMillis()
        val vertical = createFixture(context)
        sendSingle(vertical.view, t, 0, MotionEvent.ACTION_DOWN, 540f, 900f)
        vertical.recording.end()
        assertEquals(0, vertical.recording.stops)
        sendSingle(vertical.view, t, 16, MotionEvent.ACTION_MOVE, 540f, 900f - vertical.slop - 12f)
        assertEquals(1, vertical.recording.stops)
        assertTrue(vertical.moves.isEmpty())

        val multi = createFixture(context)
        val x = 600f - multi.distance(context)
        sendSingle(multi.view, t, 0, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(multi.view, t, 16, MotionEvent.ACTION_MOVE, x, 900f)
        multi.recording.end()
        val secondDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        sendMulti(multi.view, t, 32, secondDown, listOf(Triple(0, x, 900f), Triple(1, 350f, 700f)))
        assertEquals(1, multi.recording.stops)
        assertTrue(multi.moves.isEmpty())
    }

    @Test
    fun stopErrorAndReplacementInvalidatePendingSwipe() = onMain { context ->
        fun interrupted(stops: Int, errors: Int = 0, interrupt: (Fixture) -> Unit): Fixture {
            val f = createFixture(context)
            val t = SystemClock.uptimeMillis()
            val x = 600f - f.distance(context)
            sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 600f, 900f)
            sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, x, 900f)
            f.recording.end()
            assertEquals(0, f.recording.stops)
            interrupt(f)
            sendSingle(f.view, t, 32, MotionEvent.ACTION_UP, x, 900f)
            f.recording.end()
            assertTrue(f.moves.isEmpty())
            assertEquals(stops, f.recording.stops)
            assertEquals(errors, f.recording.errors)
            return f
        }
        interrupted(0) { it.recording.current = false }
        interrupted(1) { it.recording.listener.stop() }
        interrupted(1, errors = 1) {
            it.recording.listener.onPlayerError(PlaybackException("test", null, PlaybackException.ERROR_CODE_UNSPECIFIED))
        }
        val next = PlaybackRecording()
        val f = interrupted(0) {
            it.recording.listener.dispose()
            it.view.playback = next.listener
        }
        assertTrue(next.moves.isEmpty())
        assertEquals(0, next.stops)
        val t = SystemClock.uptimeMillis()
        val x = 400f + f.distance(context)
        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 400f, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, x, 900f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_UP, x, 900f)
        next.end()
        assertEquals(listOf(-1), next.moves)
        assertEquals(1, next.stops)
    }

    @Test
    fun leftSwipeMovesNextAndCancelsOriginalHandler() = onMain { context ->
        val f = createFixture(context)
        val t = SystemClock.uptimeMillis()
        val distance = f.threshold + f.slop + 20f
        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, 600f - f.slop - 10f, 900f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_MOVE, 600f - distance, 905f)
        sendSingle(f.view, t, 48, MotionEvent.ACTION_UP, 600f - distance, 905f)

        assertEquals(listOf(1), f.moves)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)
    }

    @Test
    fun rightSwipeMovesPreviousAndCancelsOriginalHandler() = onMain { context ->
        val f = createFixture(context)
        val t = SystemClock.uptimeMillis()
        val distance = f.threshold + f.slop + 20f
        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 400f, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, 400f + f.slop + 10f, 900f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_MOVE, 400f + distance, 904f)
        sendSingle(f.view, t, 48, MotionEvent.ACTION_UP, 400f + distance, 904f)

        assertEquals(listOf(-1), f.moves)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)
    }

    @Test
    fun systemCancelDoesNotNavigateOrDuplicateCancel() = onMain { context ->
        val f = createFixture(context)
        val t = SystemClock.uptimeMillis()
        val distance = f.threshold + f.slop + 30f
        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, 600f - distance, 900f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_CANCEL, 600f - distance, 900f)

        assertTrue(f.moves.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)
    }

    @Test
    fun boundariesDoNotNavigate() = onMain { context ->
        val first = createFixture(context, canPrev = false, canNext = true)
        val last = createFixture(context, canPrev = true, canNext = false)
        val t = SystemClock.uptimeMillis()
        val distance = first.distance(context)

        sendSingle(first.view, t, 0, MotionEvent.ACTION_DOWN, 400f, 900f)
        sendSingle(first.view, t, 16, MotionEvent.ACTION_MOVE, 400f + distance, 900f)
        sendSingle(first.view, t, 32, MotionEvent.ACTION_UP, 400f + distance, 900f)
        assertTrue(first.moves.isEmpty())

        sendSingle(first.view, t, 100, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(first.view, t, 116, MotionEvent.ACTION_MOVE, 600f - distance, 900f)
        sendSingle(first.view, t, 132, MotionEvent.ACTION_UP, 600f - distance, 900f)
        assertEquals(listOf(1), first.moves)

        sendSingle(last.view, t, 200, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(last.view, t, 216, MotionEvent.ACTION_MOVE, 600f - distance, 900f)
        sendSingle(last.view, t, 232, MotionEvent.ACTION_UP, 600f - distance, 900f)
        assertTrue(last.moves.isEmpty())

        sendSingle(last.view, t, 300, MotionEvent.ACTION_DOWN, 400f, 900f)
        sendSingle(last.view, t, 316, MotionEvent.ACTION_MOVE, 400f + distance, 900f)
        sendSingle(last.view, t, 332, MotionEvent.ACTION_UP, 400f + distance, 900f)
        assertEquals(listOf(-1), last.moves)
    }

    @Test
    fun controlsProtectButtonAndTimeBarWhileHiddenControlsAllowSwipe() = onMain { context ->
        val buttonEvents = mutableListOf<Int>()
        val button = object : ImageButton(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                buttonEvents += event.actionMasked
                return true
            }
        }
        val barEvents = mutableListOf<Int>()
        val timeBar = object : DefaultTimeBar(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                barEvents += event.actionMasked
                return true
            }
        }
        val centerContainer = FrameLayout(context)
        val hiddenButton = ImageButton(context).apply { visibility = View.GONE }
        val f = createFixture(context) {
            centerContainer.addView(button, FrameLayout.LayoutParams(160, 160).apply {
                leftMargin = 460
                topMargin = 880
            })
            addView(centerContainer, FrameLayout.LayoutParams(fixtureWidth, fixtureHeight))
            addView(timeBar, FrameLayout.LayoutParams(880, 144).apply {
                leftMargin = 100
                topMargin = 1660
            })
            addView(hiddenButton, FrameLayout.LayoutParams(200, 200).apply {
                leftMargin = 440
                topMargin = 300
            })
        }
        val t = SystemClock.uptimeMillis()
        val distance = f.threshold + f.slop + 20f

        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 540f, 960f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, 540f - distance, 960f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_UP, 540f - distance, 960f)
        assertTrue(f.moves.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), buttonEvents)

        sendSingle(f.view, t, 100, MotionEvent.ACTION_DOWN, 300f, 1730f)
        sendSingle(f.view, t, 116, MotionEvent.ACTION_MOVE, 300f + distance, 1730f)
        sendSingle(f.view, t, 132, MotionEvent.ACTION_UP, 300f + distance, 1730f)
        assertTrue(f.moves.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), barEvents)

        sendSingle(f.view, t, 200, MotionEvent.ACTION_DOWN, 540f, 400f)
        sendSingle(f.view, t, 216, MotionEvent.ACTION_MOVE, 540f - distance, 400f)
        sendSingle(f.view, t, 232, MotionEvent.ACTION_UP, 540f - distance, 400f)
        assertEquals(listOf(1), f.moves)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)
    }

    @Test
    fun tapPassesThroughWithoutCancelOrNavigation() = onMain { context ->
        val f = createFixture(context)
        val t = SystemClock.uptimeMillis()
        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 540f, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, 540f + f.slop * 0.4f, 900f)
        sendSingle(f.view, t, 40, MotionEvent.ACTION_UP, 540f + f.slop * 0.4f, 900f)

        assertTrue(f.moves.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), f.surface.actions)
    }

    @Test
    fun verticalSwipePassesThroughWithoutCancelOrNavigation() = onMain { context ->
        val f = createFixture(context)
        val t = SystemClock.uptimeMillis()
        val distance = f.threshold + f.slop + 40f
        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 540f, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, 540f, 900f - f.slop - 10f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_MOVE, 560f, 900f - distance)
        sendSingle(f.view, t, 48, MotionEvent.ACTION_UP, 560f, 900f - distance)

        assertTrue(f.moves.isEmpty())
        assertFalse(f.surface.actions.contains(MotionEvent.ACTION_CANCEL))
        assertEquals(
            listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP),
            f.surface.actions
        )
    }

    @Test
    fun multiTouchPreventsNavigationBeforeAndAfterIntercept() = onMain { context ->
        val before = createFixture(context)
        val t = SystemClock.uptimeMillis()
        val distance = before.threshold + before.slop + 20f
        val secondDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val secondUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

        sendSingle(before.view, t, 0, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendMulti(before.view, t, 10, secondDown, listOf(Triple(0, 600f, 900f), Triple(1, 300f, 900f)))
        sendMulti(before.view, t, 20, MotionEvent.ACTION_MOVE, listOf(Triple(0, 600f - distance, 900f), Triple(1, 300f, 900f)))
        sendMulti(before.view, t, 30, secondUp, listOf(Triple(0, 600f - distance, 900f), Triple(1, 300f, 900f)))
        sendSingle(before.view, t, 40, MotionEvent.ACTION_UP, 600f - distance, 900f)
        assertTrue(before.moves.isEmpty())
        assertFalse(before.surface.actions.contains(MotionEvent.ACTION_CANCEL))

        val after = createFixture(context)
        sendSingle(after.view, t, 100, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(after.view, t, 116, MotionEvent.ACTION_MOVE, 600f - after.slop - 15f, 900f)
        sendMulti(after.view, t, 124, secondDown, listOf(Triple(0, 600f - distance, 900f), Triple(1, 300f, 900f)))
        sendMulti(after.view, t, 132, secondUp, listOf(Triple(0, 600f - distance, 900f), Triple(1, 300f, 900f)))
        sendSingle(after.view, t, 148, MotionEvent.ACTION_UP, 600f - distance, 900f)
        assertTrue(after.moves.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), after.surface.actions)
    }

    @Test
    fun edgeRegionPassesThroughForSystemBack() = onMain { context ->
        val f = createFixture(context)
        val t = SystemClock.uptimeMillis()
        val distance = f.threshold + f.slop + 20f
        val leftStart = maxOf(4f, f.edge - 8f)
        val rightStart = minOf(fixtureWidth - 4f, fixtureWidth - f.edge + 8f)

        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, leftStart, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, leftStart + distance, 900f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_UP, leftStart + distance, 900f)

        sendSingle(f.view, t, 100, MotionEvent.ACTION_DOWN, rightStart, 900f)
        sendSingle(f.view, t, 116, MotionEvent.ACTION_MOVE, rightStart - distance, 900f)
        sendSingle(f.view, t, 132, MotionEvent.ACTION_UP, rightStart - distance, 900f)

        assertTrue(f.moves.isEmpty())
        assertFalse(f.surface.actions.contains(MotionEvent.ACTION_CANCEL))
    }

    @Test
    fun shortHorizontalDragAndReversalDoNotNavigate() = onMain { context ->
        val f = createFixture(context)
        val t = SystemClock.uptimeMillis()
        val overSlop = f.slop + 12f
        val threshold = f.threshold + f.slop + 20f

        sendSingle(f.view, t, 0, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(f.view, t, 16, MotionEvent.ACTION_MOVE, 600f - overSlop, 900f)
        sendSingle(f.view, t, 32, MotionEvent.ACTION_UP, 600f - overSlop, 900f)
        assertTrue(f.moves.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)

        f.surface.actions.clear()
        sendSingle(f.view, t, 100, MotionEvent.ACTION_DOWN, 600f, 900f)
        sendSingle(f.view, t, 116, MotionEvent.ACTION_MOVE, 600f - threshold, 900f)
        sendSingle(f.view, t, 132, MotionEvent.ACTION_UP, 595f, 900f)
        assertTrue(f.moves.isEmpty())
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), f.surface.actions)
    }

    @Test
    fun gestureStateMachineTriggersAtMostOnce() {
        val gesture = AlbumSwipeGesture(touchSlop = 10f, swipeThreshold = 100f)
        gesture.down(0, 500f, 500f, blocked = false)
        assertEquals(AlbumSwipeGesture.MoveResult.PASS, gesture.move(495f, 500f))
        assertEquals(AlbumSwipeGesture.MoveResult.INTERCEPT, gesture.move(470f, 500f))
        assertEquals(AlbumSwipeGesture.MoveResult.CONSUME, gesture.move(350f, 500f))
        assertEquals(AlbumSwipeGesture.UpResult.SWIPE_NEXT, gesture.up(350f, 500f))
        assertEquals(AlbumSwipeGesture.UpResult.PASS, gesture.up(350f, 500f))
    }

    private fun Fixture.distance(context: Context): Float =
        threshold + slop + 20f * context.resources.displayMetrics.density
}
