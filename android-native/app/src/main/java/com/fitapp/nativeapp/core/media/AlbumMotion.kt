package com.fitapp.nativeapp

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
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
import java.io.*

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

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun AlbumPlayer(app: FitApp, epoch: Int, file: File, clip: Clip, muted: Boolean, stop: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    val finish by rememberUpdatedState(stop)
    DisposableEffect(file, clip, lifecycle, app.epoch) {
        var source: AlbumVideo? = null
        fun release() {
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
                release()
                finish()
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
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (player != p || app.epoch != epoch) return
                    app.toast("实况无法播放，已保留封面")
                    finish()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (player == p && playbackState == Player.STATE_ENDED) finish()
                }
            })
            p.setMediaSource(media)
            p.volume = if (muted) 0f else 1f
            p.prepare()
            p.playWhenReady = true
        } catch (_: Exception) {
            release()
            if (epoch == app.epoch) app.toast("实况无法播放，已保留封面")
            finish()
        }
        onDispose {
            lifecycle.removeObserver(observer)
            release()
        }
    }
    player?.let { active ->
        AndroidView(factory = { PlayerView(it).apply { useController = true } },
            modifier = Modifier.fillMaxSize(), update = {
                active.volume = if (muted) 0f else 1f
                if (it.player !== active) it.player = active
            },
            onRelease = { it.player = null })
    }
}
