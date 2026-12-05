@file:Suppress("DEPRECATION") // Movie remains the API 26-compatible GIF renderer.

package com.bysqh.guru.feature.settings.presentation.component

import android.graphics.Movie
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.DoNotInline
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.IdentityHashMap

/** Binds the actual view/controller to RESUMED, including owners already resumed at binding time. */
@MainThread
internal class BackgroundLifecycleBinding(
    private val lifecycle: Lifecycle,
    private val onResumed: (Boolean) -> Unit,
    private val onDestroy: () -> Unit
) {
    private var closed = false
    private val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> if (!closed) onResumed(true)
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> onResumed(false)
            Lifecycle.Event.ON_DESTROY -> {
                close()
                onDestroy()
            }
            else -> Unit
        }
    }

    init {
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
            closed = true
            onResumed(false)
            onDestroy()
        } else {
            lifecycle.addObserver(observer)
            onResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
    }

    fun close() {
        if (closed) return
        closed = true
        lifecycle.removeObserver(observer)
        onResumed(false)
    }
}

/** Only accumulated foreground uptime contributes to GIF time; wall time and suspension do not. */
internal class BackgroundPlaybackClock(
    private val uptimeMillis: () -> Long = SystemClock::uptimeMillis
) {
    private var accumulated = 0L
    private var runningSince: Long? = null

    fun setRunning(running: Boolean) {
        if (running) {
            if (runningSince == null) runningSince = uptimeMillis()
        } else {
            val since = runningSince ?: return
            accumulated += (uptimeMillis() - since).coerceAtLeast(0L)
            runningSince = null
        }
    }

    fun reset() {
        accumulated = 0L
        runningSince = null
    }

    fun elapsedMillis(): Long = accumulated +
        (runningSince?.let { (uptimeMillis() - it).coerceAtLeast(0L) } ?: 0L)
}

internal interface BackgroundFrameScheduler {
    fun postAtTime(action: Runnable, uptimeMillis: Long)
    fun remove(action: Runnable)
    fun clear()
}

/** A private token prevents removal of unrelated UI callbacks from the main handler. */
internal class HandlerBackgroundFrameScheduler : BackgroundFrameScheduler {
    private val handler = Handler(Looper.getMainLooper())
    private val token = Any()

    override fun postAtTime(action: Runnable, uptimeMillis: Long) {
        handler.postAtTime(action, token, uptimeMillis)
    }

    override fun remove(action: Runnable) = handler.removeCallbacks(action)
    override fun clear() = handler.removeCallbacksAndMessages(token)
}

@MainThread
internal class GifBackgroundPlayback(
    private val scheduler: BackgroundFrameScheduler,
    private val invalidate: () -> Unit,
    private val uptimeMillis: () -> Long = SystemClock::uptimeMillis
) {
    private val clock = BackgroundPlaybackClock(uptimeMillis)
    private var movie: Movie? = null
    private var active = false
    private var closed = false
    private var pendingTick: Runnable? = null

    fun setMovie(value: Movie?) {
        if (closed) return
        cancelTick()
        movie = value
        clock.reset()
        clock.setRunning(active && movie != null)
        updateFrame()
        scheduleTick()
    }

    fun setActive(value: Boolean) {
        if (closed || active == value) return
        active = value
        clock.setRunning(active && movie != null)
        cancelTick()
        updateFrame()
        scheduleTick()
    }

    fun close() {
        if (closed) return
        closed = true
        active = false
        clock.setRunning(false)
        cancelTick()
        scheduler.clear()
        movie = null
    }

    private fun updateFrame() {
        val current = movie ?: return
        // Movie reports zero for GIFs without a usable duration; keep modulo well-defined.
        val duration = current.duration().takeIf { it > 0 } ?: 1_000
        current.setTime((clock.elapsedMillis() % duration).toInt())
        invalidate()
    }

    private fun scheduleTick() {
        if (closed || !active || movie == null || pendingTick != null) return
        val tick = object : Runnable {
            override fun run() {
                if (closed || !active || pendingTick !== this) return
                pendingTick = null
                updateFrame()
                scheduleTick()
            }
        }
        pendingTick = tick
        scheduler.postAtTime(tick, uptimeMillis() + FRAME_DELAY_MILLIS)
    }

    private fun cancelTick() {
        pendingTick?.let(scheduler::remove)
        pendingTick = null
    }

    private companion object {
        const val FRAME_DELAY_MILLIS = 33L
    }
}

/**
 * Forwards Drawable.Callback into an owned scheduler. No polling/animation-end frame surrogate.
 * Wrappers reject queued callbacks from a previous drawable or a previous foreground interval.
 */
@MainThread
internal class AnimatedBackgroundDrawablePlayback(
    private val scheduler: BackgroundFrameScheduler,
    private val invalidate: () -> Unit
) : Drawable.Callback {
    private var drawable: Drawable? = null
    private var active = false
    private var closed = false
    private var generation = 0L
    private val pending = IdentityHashMap<Runnable, Runnable>()

    fun setDrawable(value: Drawable?) {
        if (closed) {
            releaseBackgroundDrawable(value)
            return
        }
        if (drawable === value) return
        suspendDrawable()
        drawable = value
        if (active) startDrawable()
        invalidate()
    }

    fun setActive(value: Boolean) {
        if (closed || active == value) return
        active = value
        if (active) startDrawable() else suspendDrawable()
    }

    fun close() {
        if (closed) return
        closed = true
        active = false
        suspendDrawable()
        drawable = null
    }

    override fun invalidateDrawable(who: Drawable) {
        if (!closed && active && who === drawable) invalidate()
    }

    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
        if (closed || !active || who !== drawable) return
        pending.remove(what)?.let(scheduler::remove)
        val ticket = generation
        val wrapper = object : Runnable {
            override fun run() {
                if (pending[what] !== this) return
                pending.remove(what)
                if (!closed && active && generation == ticket && drawable === who) what.run()
            }
        }
        pending[what] = wrapper
        scheduler.postAtTime(wrapper, `when`)
    }

    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        if (who === drawable) pending.remove(what)?.let(scheduler::remove)
    }

    private fun startDrawable() {
        val current = drawable ?: return
        try {
            current.callback = this
            current.setVisible(true, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AnimatedWebpPlaybackApi28.start(current)
            invalidate()
        } catch (_: Exception) {
            suspendDrawable()
        }
    }

    private fun suspendDrawable() {
        generation++
        // Clear the callback before stop(), then clear scheduled work even if stop() throws.
        try {
            releaseBackgroundDrawable(drawable)
        } finally {
            pending.clear()
            scheduler.clear()
        }
    }
}

internal fun releaseBackgroundDrawable(drawable: Drawable?) {
    if (drawable == null) return
    try {
        drawable.callback = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AnimatedWebpPlaybackApi28.stop(drawable)
    } catch (_: Exception) {
        // Some platform decoders throw after an error; detachment still has to finish.
    } finally {
        runCatching { drawable.setVisible(false, false) }
    }
}

/** Keep API 28 class references out of code loaded for the API 26/27 static fallback. */
@RequiresApi(Build.VERSION_CODES.P)
private object AnimatedWebpPlaybackApi28 {
    @DoNotInline
    fun start(drawable: Drawable) {
        if (drawable is AnimatedImageDrawable) {
            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            drawable.start()
        }
    }

    @DoNotInline
    fun stop(drawable: Drawable) {
        if (drawable is AnimatedImageDrawable) {
            try {
                drawable.stop()
            } finally {
                drawable.clearAnimationCallbacks()
            }
        }
    }
}
