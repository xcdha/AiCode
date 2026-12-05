@file:Suppress("DEPRECATION") // Movie is needed for animated GIF on minSdk 26.

package com.bysqh.guru.feature.settings.presentation.component

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Movie
import android.graphics.SurfaceTexture
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import androidx.annotation.DoNotInline
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GIF in the existing Compose background layer. Movie requires this View's SOFTWARE canvas.
 * Opacity and overlay holes belong exclusively to the caller's outer modifier.
 * Remove from composition when hidden; an alpha-only change never recreates the decoder/view.
 */
@MainThread
@Composable
internal fun GifBackgroundView(path: String, modifier: Modifier = Modifier) {
    BackgroundAndroidView(path, modifier) { GifMovieBackgroundAndroidView(it) }
}

/** Muted, looping, asynchronous MediaPlayer rendered by a TextureView inside AndroidView. */
@MainThread
@Composable
internal fun VideoBackgroundView(path: String, modifier: Modifier = Modifier) {
    BackgroundAndroidView(path, modifier) { VideoTextureBackgroundAndroidView(it) }
}

/**
 * API 28+: ImageDecoder + AnimatedImageDrawable with its real Drawable.Callback frame scheduling.
 * API 26/27: BitmapFactory's static frame, or an empty transparent view if decoding is unsupported.
 */
@MainThread
@Composable
internal fun AnimatedWebpBackgroundView(path: String, modifier: Modifier = Modifier) {
    BackgroundAndroidView(path, modifier) { AnimatedWebpBackgroundAndroidView(it) }
}

internal interface BackgroundViewTarget {
    fun setPath(path: String)
    fun setResumed(resumed: Boolean)
    fun dispose()
}

@Composable
private fun <T> BackgroundAndroidView(
    path: String,
    modifier: Modifier,
    createView: (Context) -> T
) where T : View, T : BackgroundViewTarget {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Only the source/owner/context define resource identity, never opacity or other modifiers.
    key(path, context, lifecycleOwner) {
        val view = remember { createView(context) }
        DisposableEffect(view, lifecycleOwner) {
            val binding = BackgroundLifecycleBinding(
                lifecycle = lifecycleOwner.lifecycle,
                onResumed = view::setResumed,
                onDestroy = view::dispose
            )
            onDispose {
                binding.close()
                view.dispose()
            }
        }
        AndroidView(
            factory = { view.also { it.setPath(path) } },
            modifier = modifier.fillMaxSize(),
            onReset = null,
            onRelease = { it.dispose() },
            update = { it.setPath(path) }
        )
    }
}

/**
 * 背景是否应当播放/解码。
 *
 * 抽成纯函数的原因：`isShown` 与 `windowVisibility` 只有在真正附加到窗口后才可靠，
 * Robolectric 中 view 附加后 `windowVisibility` 仍是 GONE(8)，用它们直接断言会把
 * 平台差异误报成实现缺陷。这里对状态做显式建模，真机由 View 回调驱动，单测可直接传值。
 */
internal fun isActiveState(
    disposed: Boolean,
    resumed: Boolean,
    attached: Boolean,
    shown: Boolean,
    windowVisible: Boolean,
    hasSize: Boolean
): Boolean = !disposed && resumed && attached && shown && windowVisible && hasSize

private fun View.configureAsPassiveBackground() {
    isFocusable = false
    isFocusableInTouchMode = false
    isClickable = false
    isLongClickable = false
    isContextClickable = false
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
    contentDescription = null
}

/** Shared attachment/visibility gating without adding a container or a second composition layer. */
@MainThread
internal abstract class BackgroundCanvasAndroidView(context: Context) : View(context), BackgroundViewTarget {
    private var path: String? = null
    private var resumed = false
    private var attached = false
    private var active = false
    protected var disposed = false
        private set

    init {
        configureAsPassiveBackground()
    }

    final override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    final override fun setPath(path: String) {
        if (disposed || this.path == path) return
        this.path = path
        onPathChanged(path)
    }

    final override fun setResumed(resumed: Boolean) {
        if (disposed) return
        this.resumed = resumed
        updateActive()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        updateActive()
    }

    override fun onDetachedFromWindow() {
        attached = false
        updateActive()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateActive()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateActive()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateActive()
    }

    final override fun dispose() {
        if (disposed) return
        disposed = true
        updateActive()
        onDisposeMedia()
    }

    private fun updateActive() {
        val next = shouldBeActive()
        if (active == next) return
        active = next
        onActiveChanged(next)
    }

    private fun shouldBeActive(): Boolean = isActiveState(
        disposed = disposed,
        resumed = resumed,
        attached = attached,
        shown = isShown,
        windowVisible = windowVisibility == VISIBLE,
        hasSize = width > 0 && height > 0
    )

    protected abstract fun onPathChanged(path: String)
    protected abstract fun onActiveChanged(active: Boolean)
    protected abstract fun onDisposeMedia()
}

@MainThread
internal class GifMovieBackgroundAndroidView(
    context: Context,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val decode: (String) -> Movie? = ::decodeGifMovie
) : BackgroundCanvasAndroidView(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playback = GifBackgroundPlayback(HandlerBackgroundFrameScheduler(), ::invalidate)
    private var movie: Movie? = null
    private var generation = 0L

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onPathChanged(path: String) {
        val ticket = ++generation
        movie = null
        playback.setMovie(null)
        invalidate()
        if (path.isBlank()) return
        scope.launch {
            val decoded = withContext(decodeDispatcher) { runCatching { decode(path) }.getOrNull() }
            if (!disposed && generation == ticket) {
                movie = decoded
                playback.setMovie(decoded)
            }
        }
    }

    override fun onActiveChanged(active: Boolean) = playback.setActive(active)

    override fun onDisposeMedia() {
        generation++
        // Decoders finish naturally so late Drawable results can be explicitly released.
        playback.close()
        movie = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = movie ?: return
        canvas.drawBackgroundCenterCrop(width, height, current.width(), current.height()) {
            current.draw(canvas, 0f, 0f)
        }
    }
}

private fun decodeGifMovie(path: String): Movie? = File(path).inputStream().use { Movie.decodeStream(it) }

@MainThread
internal class AnimatedWebpBackgroundAndroidView(
    context: Context,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val decode: (String) -> Drawable? = { decodeWebpDrawable(context, it) }
) : BackgroundCanvasAndroidView(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playback = AnimatedBackgroundDrawablePlayback(HandlerBackgroundFrameScheduler(), ::invalidate)
    private var drawable: Drawable? = null
    private var generation = 0L

    override fun onPathChanged(path: String) {
        val ticket = ++generation
        // Do not cancel blocking platform decoders: a cancelled withContext can drop a successfully
        // decoded native drawable before the main thread gets its ownership. Stale generations finish
        // normally, then this main-thread continuation explicitly detaches their callbacks.
        playback.setDrawable(null)
        drawable = null
        invalidate()
        if (path.isBlank()) return
        scope.launch {
            val decoded = withContext(decodeDispatcher) { runCatching { decode(path) }.getOrNull() }
            if (!disposed && generation == ticket) {
                drawable = decoded
                playback.setDrawable(decoded)
            } else {
                releaseBackgroundDrawable(decoded)
            }
        }
    }

    override fun onActiveChanged(active: Boolean) = playback.setActive(active)

    override fun onDisposeMedia() {
        generation++
        // A blocking decoder may be mid-call; let it finish so its late Drawable can be released.
        playback.close()
        drawable = null
    }

    /**
     * 解码结果，供测试确认「动画图确实被解出来」。
     * Robolectric 的 Canvas 不完整光栅化 Drawable，像素断言在单测里没有意义。
     */
    internal val decodedForTest: Drawable? get() = drawable

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = drawable ?: return
        val sourceWidth = current.intrinsicWidth.takeIf { it > 0 } ?: width
        val sourceHeight = current.intrinsicHeight.takeIf { it > 0 } ?: height
        canvas.drawBackgroundCenterCrop(width, height, sourceWidth, sourceHeight) {
            current.setBounds(0, 0, sourceWidth, sourceHeight)
            current.draw(canvas)
        }
    }
}

private fun decodeWebpDrawable(context: Context, path: String): Drawable? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return WebpDecoderApi28.decode(path)
    return BitmapFactory.decodeFile(path)?.let { BitmapDrawable(context.resources, it) }
}

@RequiresApi(Build.VERSION_CODES.P)
private object WebpDecoderApi28 {
    @DoNotInline
    fun decode(path: String): Drawable =
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(File(path))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
}

/**
 * 居中裁切几何：把 [sourceWidth]×[sourceHeight] 的内容铺满 [viewportWidth]×[viewportHeight]，
 * 不改变长宽比、多余部分裁掉。返回缩放与平移，绘制与视频 Transform 共用同一套计算。
 *
 * 单独成函数是为了能在普通 JVM 单测里验证数学本身；Canvas/TextureView 的矩阵读写
 * 依赖平台实现，Robolectric 与真机行为不同，不适合作为几何正确性的唯一证据。
 */
internal data class BackgroundCenterCrop(
    val scale: Float,
    val translateX: Float,
    val translateY: Float
) {
    companion object {
        fun of(viewportWidth: Int, viewportHeight: Int, sourceWidth: Int, sourceHeight: Int): BackgroundCenterCrop {
            if (viewportWidth <= 0 || viewportHeight <= 0 || sourceWidth <= 0 || sourceHeight <= 0) {
                return BackgroundCenterCrop(1f, 0f, 0f)
            }
            val scale = max(viewportWidth.toFloat() / sourceWidth, viewportHeight.toFloat() / sourceHeight)
            return BackgroundCenterCrop(
                scale = scale,
                translateX = (viewportWidth - sourceWidth * scale) / 2f,
                translateY = (viewportHeight - sourceHeight * scale) / 2f
            )
        }
    }
}

private fun Canvas.drawBackgroundCenterCrop(
    viewportWidth: Int,
    viewportHeight: Int,
    sourceWidth: Int,
    sourceHeight: Int,
    draw: () -> Unit
) {
    if (viewportWidth <= 0 || viewportHeight <= 0 || sourceWidth <= 0 || sourceHeight <= 0) return
    val crop = BackgroundCenterCrop.of(viewportWidth, viewportHeight, sourceWidth, sourceHeight)
    val checkpoint = save()
    try {
        clipRect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat())
        translate(crop.translateX, crop.translateY)
        scale(crop.scale, crop.scale)
        draw()
    } finally {
        restoreToCount(checkpoint)
    }
}

@MainThread
internal class VideoTextureBackgroundAndroidView(
    context: Context,
    playerFactory: () -> BackgroundVideoPlayer = { AndroidBackgroundVideoPlayer() },
    private val surfaceFactory: (SurfaceTexture) -> BackgroundVideoSurface = ::TextureBackgroundVideoSurface
) : TextureView(context), BackgroundViewTarget, TextureView.SurfaceTextureListener {
    private var disposed = false
    private var attached = false
    private var path: String? = null
    private var boundTexture: SurfaceTexture? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private val cropMatrix = Matrix()
    private val controller = VideoBackgroundController(playerFactory) { width, height ->
        videoWidth = width
        videoHeight = height
        updateCenterCrop()
    }

    init {
        configureAsPassiveBackground()
        isOpaque = false
        surfaceTextureListener = this
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    override fun setPath(path: String) {
        if (disposed || this.path == path) return
        this.path = path
        boundTexture = null
        videoWidth = 0
        videoHeight = 0
        controller.setPath(path)
        updateCenterCrop()
        if (attached && isAvailable) surfaceTexture?.let(::bindSurface)
    }

    override fun setResumed(resumed: Boolean) = controller.setResumed(resumed)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        updateVisible()
        if (isAvailable) surfaceTexture?.let(::bindSurface)
    }

    override fun onDetachedFromWindow() {
        attached = false
        controller.setVisible(false)
        boundTexture = null
        controller.detachSurface()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateVisible()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateVisible()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateVisible()
        updateCenterCrop()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (!disposed && attached) bindSurface(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (boundTexture === surface) updateCenterCrop()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (boundTexture === surface) {
            boundTexture = null
            controller.detachSurface()
        }
        // TextureView, not the player or this View, releases the SurfaceTexture.
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun dispose() {
        if (disposed) return
        disposed = true
        boundTexture = null
        surfaceTextureListener = null
        controller.close()
    }

    private fun bindSurface(texture: SurfaceTexture) {
        if (disposed || boundTexture === texture) return
        boundTexture = null
        controller.detachSurface()
        val surface = try {
            surfaceFactory(texture)
        } catch (_: Exception) {
            return
        }
        boundTexture = texture
        controller.attachSurface(surface)
        updateCenterCrop()
    }

    private fun updateVisible() {
        // Short-circuit attachment guards callbacks dispatched by the framework constructor.
        if (!attached) return
        controller.setVisible(
            isActiveState(
                disposed = disposed,
                resumed = true,
                attached = attached,
                shown = isShown,
                windowVisible = windowVisibility == VISIBLE,
                hasSize = width > 0 && height > 0
            )
        )
    }

    private fun updateCenterCrop() {
        if (!attached || width <= 0 || height <= 0) return
        cropMatrix.reset()
        if (videoWidth > 0 && videoHeight > 0) {
            val crop = BackgroundCenterCrop.of(width, height, videoWidth, videoHeight)
            // TextureView 的 Transform 以视图尺寸为归一化基准，等价于把内容按 crop 缩放后居中。
            cropMatrix.setScale(
                crop.scale * videoWidth / width,
                crop.scale * videoHeight / height,
                width / 2f,
                height / 2f
            )
        }
        setTransform(cropMatrix)
    }
}
