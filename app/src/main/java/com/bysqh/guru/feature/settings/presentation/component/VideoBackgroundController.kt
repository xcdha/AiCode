package com.bysqh.guru.feature.settings.presentation.component

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import androidx.annotation.MainThread

/** Owns exactly one Surface wrapper; TextureView retains ownership of its SurfaceTexture. */
internal interface BackgroundVideoSurface {
    fun release()
}

internal class TextureBackgroundVideoSurface(texture: SurfaceTexture) : BackgroundVideoSurface {
    val surface = Surface(texture)

    override fun release() = surface.release()
}

/** Injectable boundary used by the real controller, not a second model of its state machine. */
internal interface BackgroundVideoPlayer {
    fun setCallbacks(
        onPrepared: () -> Unit,
        onError: () -> Unit,
        onVideoSize: (Int, Int) -> Unit
    )
    fun clearCallbacks()
    fun configure(path: String, surface: BackgroundVideoSurface)
    fun prepareAsync()
    fun start()
    fun pause()
    fun release()
}

internal class AndroidBackgroundVideoPlayer(
    private val player: MediaPlayer = MediaPlayer()
) : BackgroundVideoPlayer {

    override fun setCallbacks(
        onPrepared: () -> Unit,
        onError: () -> Unit,
        onVideoSize: (Int, Int) -> Unit
    ) {
        player.setOnPreparedListener { onPrepared() }
        player.setOnErrorListener { _, _, _ ->
            onError()
            true
        }
        player.setOnVideoSizeChangedListener { _, width, height -> onVideoSize(width, height) }
    }

    override fun clearCallbacks() {
        // Each listener is independent: a failed native call must not retain the others.
        try {
            player.setOnPreparedListener(null)
        } finally {
            try {
                player.setOnErrorListener(null)
            } finally {
                player.setOnVideoSizeChangedListener(null)
            }
        }
    }

    override fun configure(path: String, surface: BackgroundVideoSurface) {
        player.setDataSource(path)
        player.setSurface((surface as TextureBackgroundVideoSurface).surface)
        player.isLooping = true
        player.setVolume(0f, 0f)
    }

    override fun prepareAsync() = player.prepareAsync()
    override fun start() = player.start()
    override fun pause() = player.pause()
    override fun release() = player.release()
}

/**
 * Main-thread-only owner of the asynchronous player and its Surface wrapper.
 * Prepared callbacks are gated by both session identity and current foreground visibility.
 * There is no stop(): release is valid while preparing, paused, playing, or in the error state.
 */
@MainThread
internal class VideoBackgroundController(
    private val playerFactory: () -> BackgroundVideoPlayer = { AndroidBackgroundVideoPlayer() },
    private val onVideoSize: (Int, Int) -> Unit = { _, _ -> }
) {
    private class Session(
        val player: BackgroundVideoPlayer,
        val surface: BackgroundVideoSurface,
        var prepared: Boolean = false,
        var playing: Boolean = false
    )

    private var path: String? = null
    private var resumed = false
    private var visible = false
    private var closed = false
    private var session: Session? = null

    fun setPath(value: String) {
        if (closed || path == value) return
        path = value
        releaseSession()
    }

    fun setResumed(value: Boolean) {
        if (closed || resumed == value) return
        resumed = value
        updatePlayback()
    }

    fun setVisible(value: Boolean) {
        if (closed || visible == value) return
        visible = value
        updatePlayback()
    }

    /** Ownership transfers even if construction, configuration, or prepareAsync fails. */
    fun attachSurface(surface: BackgroundVideoSurface) {
        if (closed) {
            runCatching { surface.release() }
            return
        }
        releaseSession()
        val source = path?.takeIf { it.isNotBlank() }
        if (source == null) {
            runCatching { surface.release() }
            return
        }
        val player = try {
            playerFactory()
        } catch (_: Exception) {
            runCatching { surface.release() }
            return
        }
        val current = Session(player, surface)
        session = current
        try {
            player.setCallbacks(
                onPrepared = {
                    if (session === current && !closed) {
                        current.prepared = true
                        updatePlayback()
                    }
                },
                onError = {
                    if (session === current) releaseSession()
                },
                onVideoSize = { width, height ->
                    if (session === current && !closed && width > 0 && height > 0) {
                        onVideoSize(width, height)
                    }
                }
            )
            player.configure(source, surface)
            player.prepareAsync()
        } catch (_: Exception) {
            if (session === current) releaseSession()
        }
    }

    fun detachSurface() = releaseSession()

    fun close() {
        if (closed) return
        closed = true
        resumed = false
        visible = false
        releaseSession()
    }

    private fun updatePlayback() {
        val current = session ?: return
        if (!current.prepared) return
        val shouldPlay = resumed && visible && !closed
        if (shouldPlay == current.playing) return
        try {
            if (shouldPlay) current.player.start() else current.player.pause()
            if (session === current) current.playing = shouldPlay
        } catch (_: Exception) {
            if (session === current) releaseSession()
        }
    }

    private fun releaseSession() {
        val current = session ?: return
        // Invalidate first; even reentrant or already-queued callbacks now become no-ops.
        session = null
        try {
            runCatching { current.player.clearCallbacks() }
        } finally {
            try {
                runCatching { current.player.release() }
            } finally {
                runCatching { current.surface.release() }
            }
        }
    }
}
