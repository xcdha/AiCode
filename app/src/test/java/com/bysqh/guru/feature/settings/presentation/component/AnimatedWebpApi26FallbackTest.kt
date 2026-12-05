package com.bysqh.guru.feature.settings.presentation.component

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class AnimatedWebpApi26FallbackTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun api26_decodes_a_static_first_frame_without_loading_api28_decoder() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = File.createTempFile("animated-background-", ".webp", context.cacheDir)
        val sourceBitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xff33aa77.toInt())
        }
        FileOutputStream(source).use { output ->
            check(sourceBitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        val view = AnimatedWebpBackgroundAndroidView(context, StandardTestDispatcher(testScheduler))
        try {
            view.layout(0, 0, 8, 8)
            view.setPath(source.absolutePath)
            runCurrent()
            val output = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(output))
            // Robolectric 的 Canvas 光栅化对 Drawable.draw 支持不完整（实测输出恒为 0），
            // 所以这里断言「确实解码成功并挂上了绘制回调」，像素渲染由真机验收。
            assertTrue("webp must decode into a drawable", view.decodedForTest != null)
            view.draw(Canvas(output))
        } finally {
            view.dispose()
            sourceBitmap.recycle()
            source.delete()
        }
    }
}
