package com.fitapp.nativeapp

import android.content.Context
import android.graphics.Matrix
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import java.io.*
import kotlin.math.abs

/** Re-open only the logical cursor on seek. The descriptor stays pinned until player release. */
internal class AlbumVideo(file: File, private val clip: Clip) : Closeable {
    private val input = RandomAccessFile(file, "r").also {
        try {
            check(clip.start >= 0 && clip.length > 0 && clip.start <= it.length() - clip.length)
        } catch (e: Exception) {
            it.close()
            throw e
        }
    }

    fun remaining(position: Long, wanted: Long): Long {
        if (position !in 0..clip.length || wanted < -1) throw IOException("实况视频定位超出范围")
        val rest = clip.length - position
        return if (wanted == -1L) rest else minOf(rest, wanted)
    }

    @Synchronized
    fun read(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        val count = remaining(position, size.toLong()).toInt()
        if (count == 0) return -1
        input.seek(clip.start + position)
        return input.read(buffer, offset, count).also { if (it < 0) throw EOFException() }
    }

    @Synchronized override fun close() = input.close()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class ClipSource(private val video: AlbumVideo) : BaseDataSource(false) {
    private var request: DataSpec? = null
    private var position = 0L
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        position = dataSpec.position
        remaining = video.remaining(position, dataSpec.length)
        request = dataSpec
        transferStarted(dataSpec)
        return remaining
    }

    override fun getUri(): Uri? = request?.uri

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n = video.read(position, buffer, offset, minOf(remaining, length.toLong()).toInt())
        if (n > 0) {
            position += n
            remaining -= n
            bytesTransferred(n)
        }
        return n
    }

    override fun close() {
        if (request != null) {
            request = null
            remaining = 0
            transferEnded()
        }
    }
}

internal data class AlbumTracks(
    val clip: Clip, val codec: String, val width: Int, val height: Int, val durationUs: Long, val audio: Boolean
)

internal fun albumTracks(file: File, clip: Clip): AlbumTracks {
    val parser = MediaExtractor()
    try {
        FileInputStream(file).use { parser.setDataSource(it.fd, clip.start, clip.length) }
        val tracks = List(parser.trackCount) { parser.getTrackFormat(it) }
        fun MediaFormat.type() = getString(MediaFormat.KEY_MIME).orEmpty()
        val video = tracks.first { it.type().startsWith("video/") }
        return AlbumTracks(clip, video.type(), video.getInteger(MediaFormat.KEY_WIDTH),
            video.getInteger(MediaFormat.KEY_HEIGHT),
            if (video.containsKey(MediaFormat.KEY_DURATION)) video.getLong(MediaFormat.KEY_DURATION) else 0,
            tracks.any { it.type().startsWith("audio/") })
    } finally {
        parser.release()
    }
}

private const val SWIPE_DISTANCE_DP = 60f
private const val EDGE_GUARD_DP = 24f
private const val HORIZONTAL_RATIO = 1.25f

internal class AlbumSwipeGesture(
    private val touchSlop: Float,
    private val swipeThreshold: Float
) {
    enum class MoveResult { PASS, INTERCEPT, CONSUME }
    enum class UpResult { PASS, CONSUME, SWIPE_PREV, SWIPE_NEXT }

    private enum class Phase { PASS, TRACKING, DRAG, CANCELLED }

    private var phase = Phase.PASS
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    val consumed get() = phase == Phase.DRAG || phase == Phase.CANCELLED
    val canSwipe get() = phase == Phase.TRACKING || phase == Phase.DRAG

    fun down(pointerId: Int, x: Float, y: Float, blocked: Boolean) {
        phase = if (blocked) Phase.PASS else Phase.TRACKING
        pointer = pointerId
        downX = x
        downY = y
    }

    fun reject() {
        phase = if (consumed) Phase.CANCELLED else Phase.PASS
    }

    fun checkPointer(event: MotionEvent) {
        if (event.pointerCount != 1 || event.getPointerId(0) != pointer) reject()
    }

    fun move(x: Float, y: Float): MoveResult {
        if (consumed) return MoveResult.CONSUME
        if (phase != Phase.TRACKING) return MoveResult.PASS
        val dx = abs(x - downX)
        val dy = abs(y - downY)
        if (dy > touchSlop && dy >= dx) reject()
        if (dx <= touchSlop || dx <= dy * HORIZONTAL_RATIO) return MoveResult.PASS
        phase = Phase.DRAG
        return MoveResult.INTERCEPT
    }

    fun up(x: Float, y: Float): UpResult {
        val drag = phase == Phase.DRAG
        if (!cancel()) return UpResult.PASS
        val dx = x - downX
        if (!drag || abs(dx) < swipeThreshold || abs(dx) <= abs(y - downY) * HORIZONTAL_RATIO)
            return UpResult.CONSUME
        return if (dx > 0f) UpResult.SWIPE_PREV else UpResult.SWIPE_NEXT
    }

    fun cancel(): Boolean {
        val claimed = consumed
        phase = Phase.PASS
        return claimed
    }
}

/** Keep the player mounted until the current swipe can be accepted or rejected. */
internal class AlbumPlayback(
    private val isCurrent: () -> Boolean,
    private val onStop: () -> Unit,
    private val onMove: (Int) -> Unit,
    private val onError: () -> Unit
) : Player.Listener {
    private enum class State { PLAYING, END_PENDING, FINISHED }
    private var state = State.PLAYING
    private var tracking = false

    fun trackSwipe(active: Boolean) {
        tracking = active
        if (!active && state == State.END_PENDING) stop()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (state == State.FINISHED || !isCurrent()) return
        if (playbackState != Player.STATE_ENDED) state = State.PLAYING
        else if (tracking) state = State.END_PENDING
        else stop()
    }

    override fun onPlayerError(error: PlaybackException) = fail()

    fun fail() {
        if (state == State.FINISHED || !isCurrent()) return
        onError()
        stop()
    }

    fun stop(delta: Int? = null) {
        if (state == State.FINISHED || !isCurrent()) return
        state = State.FINISHED
        onStop()
        if (delta != null) onMove(delta)
    }

    fun dispose() { state = State.FINISHED }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AlbumSwipePlayerView(context: Context) : PlayerView(context) {
    var canMove: ((Int) -> Boolean)? = null
    var playback: AlbumPlayback? = null
        set(value) {
            if (field !== value) gesture.cancel()
            field = value
        }
    private val gesture = AlbumSwipeGesture(
        touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        swipeThreshold = SWIPE_DISTANCE_DP * resources.displayMetrics.density
    )

    override fun onDetachedFromWindow() {
        gesture.cancel()
        playback?.trackSwipe(false)
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val down = ev.actionMasked == MotionEvent.ACTION_DOWN
        if (down) playback?.trackSwipe(false)
        val handled = dispatchGesture(ev)
        if (down && !handled) gesture.cancel()
        // Resolve a successful swipe before falling back to the pending natural end.
        playback?.trackSwipe(gesture.canSwipe)
        return handled
    }

    // Let Media3 own taps and seeking. Send one cancel when a horizontal drag takes over.
    private fun dispatchGesture(ev: MotionEvent): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN) gesture.checkPointer(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> gesture.down(ev.getPointerId(0), ev.x, ev.y,
                isEdgeTouch(ev.x) || isTouchOnControl(ev.x, ev.y))
            MotionEvent.ACTION_MOVE -> when (gesture.move(ev.x, ev.y)) {
                AlbumSwipeGesture.MoveResult.INTERCEPT -> {
                    val cancel = MotionEvent.obtain(ev)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                    } finally {
                        cancel.recycle()
                    }
                    return true
                }
                AlbumSwipeGesture.MoveResult.CONSUME -> return true
                AlbumSwipeGesture.MoveResult.PASS -> Unit
            }
            MotionEvent.ACTION_UP -> {
                val delta = when (gesture.up(ev.x, ev.y)) {
                    AlbumSwipeGesture.UpResult.PASS -> return super.dispatchTouchEvent(ev)
                    AlbumSwipeGesture.UpResult.CONSUME -> return true
                    AlbumSwipeGesture.UpResult.SWIPE_PREV -> -1
                    AlbumSwipeGesture.UpResult.SWIPE_NEXT -> 1
                }
                if (canMove?.invoke(delta) == true) playback?.stop(delta)
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (gesture.cancel()) return true
            else -> if (gesture.consumed) return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isEdgeTouch(x: Float): Boolean {
        val guard = EDGE_GUARD_DP * resources.displayMetrics.density
        val insets = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.systemGestures())
        return x < maxOf(guard, insets?.left?.toFloat() ?: 0f) ||
            x > width - maxOf(guard, insets?.right?.toFloat() ?: 0f)
    }

    private fun isTouchOnControl(x: Float, y: Float): Boolean =
        hasControlAt(this, x, y, width, height)

    private fun hasControlAt(parent: ViewGroup, x: Float, y: Float, rootW: Int, rootH: Int): Boolean {
        for (i in parent.childCount - 1 downTo 0) {
            val child = parent.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.alpha <= 0f || child.width <= 0 || child.height <= 0) {
                continue
            }
            // Media3 also installs a click listener on the video surface to toggle the controller.
            if (child === videoSurfaceView) continue
            val point = mapToChild(parent, child, x, y) ?: continue
            if (child is ViewGroup) {
                if (hasControlAt(child, point[0], point[1], rootW, rootH)) return true
                val fullScreen = rootW > 0 && rootH > 0 && child.width >= rootW && child.height >= rootH
                if (!fullScreen && isInteractiveControl(child)) return true
            } else if ((child.width < rootW || child.height < rootH) && isInteractiveControl(child)) {
                return true
            }
        }
        return false
    }

    private fun mapToChild(parent: ViewGroup, child: View, x: Float, y: Float): FloatArray? {
        val point = floatArrayOf(x + parent.scrollX - child.left, y + parent.scrollY - child.top)
        if (!child.matrix.isIdentity) {
            val inverse = Matrix()
            if (!child.matrix.invert(inverse)) return null
            inverse.mapPoints(point)
        }
        val cx = point[0]
        val cy = point[1]
        return if (cx >= 0f && cx < child.width && cy >= 0f && cy < child.height) point else null
    }

    private fun isInteractiveControl(view: View): Boolean {
        if (!view.isEnabled) return false
        return view is TimeBar ||
            view.isClickable ||
            view.isLongClickable ||
            view.hasOnClickListeners()
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun AlbumPlayer(
    app: FitApp,
    epoch: Int,
    file: File,
    clip: Clip,
    muted: Boolean,
    stop: () -> Unit,
    isPlaying: () -> Boolean,
    canPrevious: Boolean = false,
    canNext: Boolean = false,
    move: (Int) -> Unit = {}
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val finish by rememberUpdatedState(stop)
    val canPrev by rememberUpdatedState(canPrevious)
    val canFwd by rememberUpdatedState(canNext)
    val moveAction by rememberUpdatedState(move)
    val playing by rememberUpdatedState(isPlaying)
    val session = remember(file, clip, lifecycle, app.epoch) {
        AlbumPlayback(
            isCurrent = { app.epoch == epoch && playing() },
            onStop = { finish() },
            onMove = { moveAction(it) },
            onError = { app.toast("实况无法播放，已保留封面") }
        )
    }
    var player by remember(session) { mutableStateOf<ExoPlayer?>(null) }
    fun canMove(delta: Int): Boolean = when {
        delta < 0 -> canPrev
        delta > 0 -> canFwd
        else -> false
    }
    DisposableEffect(session) {
        var source: AlbumVideo? = null
        fun release() {
            session.dispose()
            val p = player
            player = null
            try {
                p?.release()
            } finally {
                source?.close()
                source = null
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                session.stop()
                release()
            }
        }
        lifecycle.addObserver(observer)
        try {
            check(app.epoch == epoch && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            val video = AlbumVideo(file, clip)
            source = video
            val media = ProgressiveMediaSource.Factory(DataSource.Factory { ClipSource(video) })
                .createMediaSource(MediaItem.Builder().setUri("asset:///local.mp4")
                    .setMimeType(MimeTypes.VIDEO_MP4).build())
            val p = ExoPlayer.Builder(app.context).build()
            player = p
            p.addListener(session)
            p.setMediaSource(media)
            p.volume = if (muted) 0f else 1f
            p.prepare()
            p.playWhenReady = true
        } catch (_: Exception) {
            session.fail()
            release()
        }
        onDispose {
            lifecycle.removeObserver(observer)
            release()
        }
    }
    player?.let { active ->
        AndroidView(
            factory = { AlbumSwipePlayerView(it).apply { useController = true } },
            modifier = Modifier.fillMaxSize(),
            update = {
                active.volume = if (muted) 0f else 1f
                if (it.player !== active) it.player = active
                it.canMove = ::canMove
                it.playback = session
            },
            onRelease = {
                it.playback = null
                it.canMove = null
                it.player = null
            }
        )
    }
}
