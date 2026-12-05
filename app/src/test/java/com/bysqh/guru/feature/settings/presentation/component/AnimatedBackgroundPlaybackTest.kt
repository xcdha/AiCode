@file:Suppress("DEPRECATION")

package com.bysqh.guru.feature.settings.presentation.component

import android.app.Application
import android.graphics.Color
import android.graphics.Movie
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class AnimatedBackgroundPlaybackTest {
    private class Scheduler : BackgroundFrameScheduler {
        data class Task(val action: Runnable, val at: Long)
        val pending = mutableListOf<Task>()
        var now = 0L

        override fun postAtTime(action: Runnable, uptimeMillis: Long) {
            pending += Task(action, uptimeMillis)
        }

        override fun remove(action: Runnable) {
            pending.removeAll { it.action === action }
        }

        override fun clear() = pending.clear()

        fun tick() {
            val next = pending.minBy { it.at }
            pending.remove(next)
            now = next.at
            next.action.run()
        }
    }

    private fun movie(durationMillis: Int): Movie = mockk<Movie> {
        every { duration() } returns durationMillis
        every { setTime(any()) } returns true
    }

    @Test
    fun gif_uses_33ms_ticks_and_modulo_then_freezes_its_uptime_during_pause() {
        val scheduler = Scheduler()
        val movie = movie(100)
        val times = mutableListOf<Int>()
        every { movie.setTime(any()) } answers { times += firstArg<Int>(); true }
        val playback = GifBackgroundPlayback(scheduler, {}, { scheduler.now })
        playback.setMovie(movie)
        assertEquals(listOf(0), times)
        assertEquals(0, scheduler.pending.size)
        playback.setActive(true)
        assertEquals(33L, scheduler.pending.single().at)
        scheduler.tick()
        scheduler.tick()
        assertEquals(66, times.last())
        scheduler.now = 70L
        playback.setActive(false)
        assertEquals(70, times.last())
        assertEquals(0, scheduler.pending.size)
        scheduler.now = 1_070L
        playback.setActive(true)
        assertEquals(70, times.last())
        scheduler.tick()
        assertEquals(3, times.last())
        assertEquals(1, scheduler.pending.size)
        playback.close()
        assertEquals(0, scheduler.pending.size)
    }

    @Test
    fun gif_zero_duration_has_a_defined_1000ms_cycle() {
        val scheduler = Scheduler()
        val movie = movie(0)
        val playback = GifBackgroundPlayback(scheduler, {}, { scheduler.now })
        playback.setMovie(movie)
        playback.setActive(true)
        val tick = scheduler.pending.single().action
        scheduler.pending.clear()
        scheduler.now = 1_010L
        tick.run()
        verify { movie.setTime(10) }
        playback.close()
    }

    @Test
    fun gif_rejects_already_queued_ticks_after_pause_resume_or_movie_replacement() {
        val scheduler = Scheduler()
        var invalidations = 0
        val playback = GifBackgroundPlayback(scheduler, { invalidations++ }, { scheduler.now })
        val first = movie(100)
        playback.setActive(true)
        playback.setMovie(first)
        val oldForegroundTick = scheduler.pending.single().action
        playback.setActive(false)
        scheduler.now = 500L
        playback.setActive(true)
        val currentTick = scheduler.pending.single().action
        val beforeStale = invalidations
        oldForegroundTick.run()
        assertEquals(beforeStale, invalidations)
        assertSame(currentTick, scheduler.pending.single().action)
        val second = movie(300)
        playback.setMovie(second)
        val afterReplacement = invalidations
        currentTick.run()
        assertEquals(afterReplacement, invalidations)
        verify { second.setTime(0) }
        assertEquals(1, scheduler.pending.size)
        playback.close()
        val afterClose = invalidations
        currentTick.run()
        playback.setActive(true)
        playback.setMovie(first)
        assertEquals(afterClose, invalidations)
        assertEquals(0, scheduler.pending.size)
    }

    @Test
    fun gif_decode_completion_while_paused_does_not_schedule_frames() {
        val scheduler = Scheduler()
        val playback = GifBackgroundPlayback(scheduler, {}, { scheduler.now })
        playback.setActive(true)
        playback.setActive(false)
        playback.setMovie(movie(200))
        assertEquals(0, scheduler.pending.size)
        playback.setActive(true)
        assertEquals(1, scheduler.pending.size)
        playback.close()
    }

    @Test
    fun drawable_callback_schedules_real_work_and_invalidation_only_for_active_drawable() {
        val scheduler = Scheduler()
        var invalidations = 0
        val playback = AnimatedBackgroundDrawablePlayback(scheduler) { invalidations++ }
        val drawable = ColorDrawable(Color.RED)
        playback.setDrawable(drawable)
        assertNull(drawable.callback)
        playback.setActive(true)
        assertSame(playback, drawable.callback)
        val before = invalidations
        drawable.invalidateSelf()
        assertEquals(before + 1, invalidations)
        var frames = 0
        val frame = Runnable { frames++ }
        drawable.scheduleSelf(frame, 42L)
        assertEquals(42L, scheduler.pending.single().at)
        scheduler.tick()
        assertEquals(1, frames)
        val unrelated = ColorDrawable(Color.BLUE)
        playback.invalidateDrawable(unrelated)
        playback.scheduleDrawable(unrelated, frame, 80L)
        assertEquals(0, scheduler.pending.size)
        playback.close()
        assertNull(drawable.callback)
    }

    @Test
    fun drawable_pause_clears_callback_and_rejects_queued_work_after_resume() {
        val scheduler = Scheduler()
        val playback = AnimatedBackgroundDrawablePlayback(scheduler) {}
        val drawable = ColorDrawable(Color.RED)
        playback.setDrawable(drawable)
        playback.setActive(true)
        var frames = 0
        val frame = Runnable { frames++ }
        drawable.scheduleSelf(frame, 100L)
        val stale = scheduler.pending.single().action
        playback.setActive(false)
        assertNull(drawable.callback)
        assertEquals(0, scheduler.pending.size)
        playback.setActive(true)
        drawable.scheduleSelf(frame, 200L)
        stale.run()
        assertEquals(0, frames)
        scheduler.tick()
        assertEquals(1, frames)
        playback.close()
    }

    @Test
    fun drawable_replacement_unschedule_and_close_remove_all_old_frame_work() {
        val scheduler = Scheduler()
        val playback = AnimatedBackgroundDrawablePlayback(scheduler) {}
        val first = ColorDrawable(Color.RED)
        val second = ColorDrawable(Color.BLUE)
        playback.setActive(true)
        playback.setDrawable(first)
        var frames = 0
        val frame = Runnable { frames++ }
        first.scheduleSelf(frame, 100L)
        val oldFrame = scheduler.pending.single().action
        playback.setDrawable(second)
        assertNull(first.callback)
        assertSame(playback, second.callback)
        oldFrame.run()
        assertEquals(0, frames)
        second.scheduleSelf(frame, 200L)
        second.unscheduleSelf(frame)
        assertEquals(0, scheduler.pending.size)
        second.scheduleSelf(frame, 300L)
        val closedFrame = scheduler.pending.single().action
        playback.close()
        playback.close()
        assertNull(second.callback)
        assertEquals(0, scheduler.pending.size)
        closedFrame.run()
        assertEquals(0, frames)
    }

    @Test
    fun animated_image_drawable_starts_loops_and_stops_with_the_controller() {
        val scheduler = Scheduler()
        val drawable = mockk<AnimatedImageDrawable>(relaxed = true)
        val playback = AnimatedBackgroundDrawablePlayback(scheduler) {}
        playback.setDrawable(drawable)
        verify(exactly = 0) { drawable.start() }
        playback.setActive(true)
        verify(exactly = 1) { drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE }
        verify(exactly = 1) { drawable.start() }
        playback.setActive(false)
        verify(exactly = 1) { drawable.stop() }
        verify(exactly = 1) { drawable.clearAnimationCallbacks() }
        verify { drawable.callback = null }
        playback.close()
    }

    @Test
    fun decoder_stop_failure_still_detaches_and_cancels_pending_frame_work() {
        val scheduler = Scheduler()
        val drawable = mockk<AnimatedImageDrawable>(relaxed = true)
        every { drawable.stop() } throws IllegalStateException("decoder stopped")
        val playback = AnimatedBackgroundDrawablePlayback(scheduler) {}
        playback.setDrawable(drawable)
        playback.setActive(true)
        playback.scheduleDrawable(drawable, Runnable {}, 33L)
        assertEquals(1, scheduler.pending.size)
        playback.setActive(false)
        verify { drawable.callback = null }
        verify(exactly = 1) { drawable.clearAnimationCallbacks() }
        verify { drawable.setVisible(false, false) }
        assertEquals(0, scheduler.pending.size)
        playback.close()
    }

    @Test
    fun handler_scheduler_clear_removes_its_token_without_cancelling_unrelated_ui_work() {
        val scheduler = HandlerBackgroundFrameScheduler()
        var backgroundFrames = 0
        var unrelatedWork = 0
        val now = SystemClock.uptimeMillis()
        scheduler.postAtTime(Runnable { backgroundFrames++ }, now + 33L)
        Handler(Looper.getMainLooper()).postAtTime({ unrelatedWork++ }, now + 33L)
        scheduler.clear()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(34))
        assertEquals(0, backgroundFrames)
        assertEquals(1, unrelatedWork)
    }
}
