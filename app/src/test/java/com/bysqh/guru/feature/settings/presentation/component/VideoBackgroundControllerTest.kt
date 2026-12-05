package com.bysqh.guru.feature.settings.presentation.component

import android.app.Application
import android.media.MediaPlayer
import android.graphics.SurfaceTexture
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class VideoBackgroundControllerTest {
    private class PlayerProbe {
        val player = mockk<BackgroundVideoPlayer>(relaxed = true)
        lateinit var prepared: () -> Unit
        lateinit var error: () -> Unit
        lateinit var size: (Int, Int) -> Unit

        init {
            every { player.setCallbacks(any(), any(), any()) } answers {
                prepared = firstArg()
                error = secondArg()
                size = thirdArg()
            }
        }
    }

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle = registry
    }

    @Test
    fun native_adapter_mutes_loops_prepares_asynchronously_and_consumes_errors() {
        val native = mockk<MediaPlayer>(relaxed = true)
        val texture = SurfaceTexture(false)
        val surface = TextureBackgroundVideoSurface(texture)
        val nativeSurface = surface.surface
        val prepared = slot<MediaPlayer.OnPreparedListener>()
        val error = slot<MediaPlayer.OnErrorListener>()
        every { native.setOnPreparedListener(capture(prepared)) } returns Unit
        every { native.setOnErrorListener(capture(error)) } returns Unit
        val controller = VideoBackgroundController({ AndroidBackgroundVideoPlayer(native) })
        controller.setPath("/background/clip.mp4")
        controller.setResumed(true)
        controller.setVisible(true)
        controller.attachSurface(surface)
        verify { native.setDataSource("/background/clip.mp4") }
        verify { native.setSurface(nativeSurface) }
        verify { native.isLooping = true }
        verify { native.setVolume(0f, 0f) }
        verify(exactly = 1) { native.prepareAsync() }
        verify(exactly = 0) { native.prepare() }
        prepared.captured.onPrepared(native)
        verify(exactly = 1) { native.start() }
        assertTrue(error.captured.onError(native, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0))
        verify { native.setOnPreparedListener(null) }
        verify { native.setOnErrorListener(null) }
        verify { native.setOnVideoSizeChangedListener(null) }
        verify(exactly = 1) { native.release() }
        assertFalse(nativeSurface.isValid)
        verify(exactly = 0) { native.stop() }
        controller.close()
        texture.release()
    }

    @Test
    fun native_listener_detach_failure_still_detaches_other_listeners_and_releases() {
        val native = mockk<MediaPlayer>(relaxed = true)
        every { native.setOnPreparedListener(null) } throws IllegalStateException("listener failure")
        val texture = SurfaceTexture(false)
        val surface = TextureBackgroundVideoSurface(texture)
        val nativeSurface = surface.surface
        val controller = VideoBackgroundController({ AndroidBackgroundVideoPlayer(native) })
        controller.setPath("clip.mp4")
        controller.attachSurface(surface)
        controller.close()
        verify { native.setOnErrorListener(null) }
        verify { native.setOnVideoSizeChangedListener(null) }
        verify(exactly = 1) { native.release() }
        verify(exactly = 0) { native.stop() }
        texture.release()
    }

    @Test
    fun prepare_is_async_and_late_prepare_after_pause_does_not_start() {
        val probe = PlayerProbe()
        val surface = mockk<BackgroundVideoSurface>(relaxed = true)
        val controller = VideoBackgroundController({ probe.player })
        controller.setPath("/background/clip.mp4")
        controller.setVisible(true)
        controller.setResumed(true)
        controller.attachSurface(surface)

        verify(exactly = 1) { probe.player.configure("/background/clip.mp4", surface) }
        verify(exactly = 1) { probe.player.prepareAsync() }
        verify(exactly = 0) { probe.player.start() }
        controller.setResumed(false)
        probe.prepared()
        verify(exactly = 0) { probe.player.start() }
        verify(exactly = 0) { probe.player.pause() }

        controller.setResumed(true)
        verify(exactly = 1) { probe.player.start() }
        controller.close()
    }

    @Test
    fun real_lifecycle_binding_pauses_on_pause_and_stop_and_closes_on_destroy() {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.RESUMED
        val probe = PlayerProbe()
        val surface = mockk<BackgroundVideoSurface>(relaxed = true)
        val controller = VideoBackgroundController({ probe.player })
        controller.setPath("/background/clip.mp4")
        controller.setVisible(true)
        controller.attachSurface(surface)
        val binding = BackgroundLifecycleBinding(owner.lifecycle, controller::setResumed, controller::close)
        probe.prepared()
        verify(exactly = 1) { probe.player.start() }

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        verify(exactly = 1) { probe.player.pause() }
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        verify(exactly = 1) { probe.player.pause() }
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        verify(exactly = 1) { probe.player.start() }
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        verify(exactly = 2) { probe.player.start() }
        owner.registry.currentState = Lifecycle.State.DESTROYED
        verify(exactly = 1) { probe.player.release() }
        verify(exactly = 1) { surface.release() }
        assertEquals(0, owner.registry.observerCount)
        binding.close()
        controller.close()
        verify(exactly = 1) { probe.player.release() }
    }

    @Test
    fun started_but_not_resumed_owner_never_autoplays_on_prepare() {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.STARTED
        val probe = PlayerProbe()
        val controller = VideoBackgroundController({ probe.player })
        controller.setPath("clip.mp4")
        controller.setVisible(true)
        controller.attachSurface(mockk(relaxed = true))
        val binding = BackgroundLifecycleBinding(owner.lifecycle, controller::setResumed, controller::close)
        probe.prepared()
        verify(exactly = 0) { probe.player.start() }
        binding.close()
        assertEquals(0, owner.registry.observerCount)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        verify(exactly = 0) { probe.player.start() }
        controller.close()
    }

    @Test
    fun prepared_player_needs_both_resumed_and_visible() {
        val probe = PlayerProbe()
        val controller = VideoBackgroundController({ probe.player })
        controller.setPath("clip.mp4")
        controller.setResumed(true)
        controller.attachSurface(mockk(relaxed = true))
        probe.prepared()
        verify(exactly = 0) { probe.player.start() }
        controller.setVisible(true)
        controller.setVisible(true)
        controller.setResumed(true)
        verify(exactly = 1) { probe.player.start() }
        controller.setVisible(false)
        verify(exactly = 1) { probe.player.pause() }
        controller.setVisible(true)
        verify(exactly = 2) { probe.player.start() }
        controller.close()
    }

    @Test
    fun same_path_and_foreground_updates_do_not_recreate_or_reprepare_player() {
        val probe = PlayerProbe()
        var creations = 0
        val controller = VideoBackgroundController({ creations++; probe.player })
        controller.setPath("same.mp4")
        controller.setResumed(true)
        controller.setVisible(true)
        controller.attachSurface(mockk(relaxed = true))
        probe.prepared()
        repeat(5) {
            controller.setPath("same.mp4")
            controller.setResumed(true)
            controller.setVisible(true)
        }
        assertEquals(1, creations)
        verify(exactly = 1) { probe.player.prepareAsync() }
        verify(exactly = 1) { probe.player.start() }
        controller.close()
    }

    @Test
    fun rapid_path_switch_ignores_all_callbacks_from_released_session() {
        val first = PlayerProbe()
        val second = PlayerProbe()
        val surfaces = List(2) { mockk<BackgroundVideoSurface>(relaxed = true) }
        val sizes = mutableListOf<Pair<Int, Int>>()
        var creations = 0
        val controller = VideoBackgroundController(
            playerFactory = { if (creations++ == 0) first.player else second.player },
            onVideoSize = { width, height -> sizes += width to height }
        )
        controller.setResumed(true)
        controller.setVisible(true)
        controller.setPath("first.mp4")
        controller.attachSurface(surfaces[0])
        controller.setPath("second.mp4")
        controller.attachSurface(surfaces[1])
        first.prepared()
        first.error()
        first.size(1920, 1080)
        verify(exactly = 0) { first.player.start() }
        verify(exactly = 0) { second.player.release() }
        assertEquals(emptyList<Pair<Int, Int>>(), sizes)
        second.prepared()
        second.size(640, 480)
        assertEquals(listOf(640 to 480), sizes)
        verify(exactly = 1) { second.player.start() }
        verifyOrder {
            first.player.clearCallbacks()
            first.player.release()
            surfaces[0].release()
        }
        controller.close()
    }

    @Test
    fun surface_loss_while_preparing_releases_both_and_ignores_late_callbacks() {
        val probe = PlayerProbe()
        val surface = mockk<BackgroundVideoSurface>(relaxed = true)
        val controller = VideoBackgroundController({ probe.player })
        controller.setPath("clip.mp4")
        controller.setVisible(true)
        controller.setResumed(true)
        controller.attachSurface(surface)
        controller.detachSurface()
        probe.prepared()
        probe.error()
        controller.detachSurface()
        controller.close()
        verify(exactly = 0) { probe.player.start() }
        verify(exactly = 1) { probe.player.clearCallbacks() }
        verify(exactly = 1) { probe.player.release() }
        verify(exactly = 1) { surface.release() }
    }

    @Test
    fun replacement_surface_releases_previous_session_then_uses_fresh_player() {
        val first = PlayerProbe()
        val second = PlayerProbe()
        val surfaces = List(2) { mockk<BackgroundVideoSurface>(relaxed = true) }
        var creations = 0
        val controller = VideoBackgroundController({ if (creations++ == 0) first.player else second.player })
        controller.setPath("clip.mp4")
        controller.setVisible(true)
        controller.setResumed(true)
        controller.attachSurface(surfaces[0])
        first.prepared()
        controller.attachSurface(surfaces[1])
        first.prepared()
        verify(exactly = 1) { first.player.start() }
        verify(exactly = 1) { first.player.release() }
        verify(exactly = 1) { surfaces[0].release() }
        second.prepared()
        verify(exactly = 1) { second.player.start() }
        controller.close()
    }

    @Test
    fun configure_and_prepare_exceptions_release_without_a_stop_dependency() {
        for (failDuringConfigure in listOf(true, false)) {
            val probe = PlayerProbe()
            val surface = mockk<BackgroundVideoSurface>(relaxed = true)
            if (failDuringConfigure) {
                every { probe.player.configure(any(), any()) } throws IllegalArgumentException("bad source")
            } else {
                every { probe.player.prepareAsync() } throws IllegalStateException("prepare failed")
            }
            val controller = VideoBackgroundController({ probe.player })
            controller.setPath("broken.mp4")
            controller.attachSurface(surface)
            verify(exactly = 1) { probe.player.release() }
            verify(exactly = 1) { surface.release() }
            probe.prepared()
            verify(exactly = 0) { probe.player.start() }
            controller.close()
        }
    }

    @Test
    fun error_and_throwing_cleanup_still_release_surface_exactly_once() {
        val probe = PlayerProbe()
        val surface = mockk<BackgroundVideoSurface>(relaxed = true)
        every { probe.player.clearCallbacks() } throws IllegalStateException("listener detach failed")
        every { probe.player.release() } throws IllegalStateException("release failed")
        val controller = VideoBackgroundController({ probe.player })
        controller.setPath("clip.mp4")
        controller.attachSurface(surface)
        probe.error()
        probe.error()
        probe.prepared()
        controller.close()
        verify(exactly = 1) { probe.player.clearCallbacks() }
        verify(exactly = 1) { probe.player.release() }
        verify(exactly = 1) { surface.release() }
    }

    @Test
    fun start_and_pause_exceptions_release_instead_of_retaining_invalid_player() {
        for (failOnStart in listOf(true, false)) {
            val probe = PlayerProbe()
            val surface = mockk<BackgroundVideoSurface>(relaxed = true)
            if (failOnStart) {
                every { probe.player.start() } throws IllegalStateException("start failed")
            } else {
                every { probe.player.pause() } throws IllegalStateException("pause failed")
            }
            val controller = VideoBackgroundController({ probe.player })
            controller.setPath("clip.mp4")
            controller.setVisible(true)
            controller.setResumed(true)
            controller.attachSurface(surface)
            probe.prepared()
            controller.setResumed(false)
            verify(exactly = 1) { probe.player.release() }
            verify(exactly = 1) { surface.release() }
            controller.close()
        }
    }

    @Test
    fun factory_failure_and_closed_or_empty_sources_release_transferred_surface() {
        var creations = 0
        val controller = VideoBackgroundController({ creations++; error("factory failed") })
        val noPath = mockk<BackgroundVideoSurface>(relaxed = true)
        controller.attachSurface(noPath)
        assertEquals(0, creations)
        val brokenFactory = mockk<BackgroundVideoSurface>(relaxed = true)
        controller.setPath("clip.mp4")
        controller.attachSurface(brokenFactory)
        assertEquals(1, creations)
        controller.close()
        val afterClose = mockk<BackgroundVideoSurface>(relaxed = true)
        controller.attachSurface(afterClose)
        assertEquals(1, creations)
        verify(exactly = 1) { noPath.release() }
        verify(exactly = 1) { brokenFactory.release() }
        verify(exactly = 1) { afterClose.release() }
    }

    @Test
    fun destroyed_owner_closes_immediately_without_registering_observer() {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.CREATED
        owner.registry.currentState = Lifecycle.State.DESTROYED
        val resumed = mutableListOf<Boolean>()
        var destroys = 0
        val binding = BackgroundLifecycleBinding(owner.lifecycle, { resumed += it }, { destroys++ })
        assertEquals(listOf(false), resumed)
        assertEquals(1, destroys)
        assertEquals(0, owner.registry.observerCount)
        binding.close()
        assertEquals(1, destroys)
    }
}
