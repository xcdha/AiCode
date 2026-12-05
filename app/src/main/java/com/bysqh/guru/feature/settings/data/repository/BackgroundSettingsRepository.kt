package com.bysqh.guru.feature.settings.data.repository

import android.content.Context
import android.net.Uri
import com.bysqh.guru.core.theme.ThemePackSlot
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 全局自定义背景媒体：按文件字节识别并拷贝到应用私有目录（不依赖 content URI 授权）。
 * 透明度与路径仍存原有 DataStore 字段；路径为 null 表示未设置背景。
 */
@Singleton
class BackgroundSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val themePacks: ThemePackRepository
) {
    companion object {
        const val DEFAULT_ALPHA = 0.15f
        /** 顶层水印模式下透明度上限：超过会盖住文字影响可读性。 */
        const val MAX_ALPHA = 0.2f
        /** 最小透明度：0 表示完全透明（背景不可见）。 */
        const val MIN_ALPHA = 0f

        /** 把 UI 百分比（0~100）线性映射为实际透明度（0~MAX_ALPHA）。 */
        fun sliderToAlpha(percent: Float): Float =
            MAX_ALPHA * (percent / 100f).coerceIn(0f, 1f)

        /** 把实际透明度反映射为 UI 百分比（0~100）。 */
        fun alphaToSlider(alpha: Float): Float =
            (alpha / MAX_ALPHA).coerceIn(0f, 1f) * 100f
    }

    private val mediaImporter = BackgroundMediaImporter(File(context.filesDir, "backgrounds"))

    /** 当前背景媒体文件绝对路径；null 表示未设置。 */
    val imagePathFlow: Flow<String?> = themePacks.appearanceFlow.map { it.backgroundPath }.distinctUntilChanged()

    val alphaFlow: Flow<Float> = themePacks.appearanceFlow.map { it.backgroundAlpha }.distinctUntilChanged()

    /**
     * 按实际字节导入 PNG/JPEG/GIF/WebP/MP4；JPEG Motion Photo 的完整尾部视频单独保存。
     * 最多 512 MiB；先完成复制/验证，再原子更新路径并清理旧文件。
     * @throws IOException 文件为空、超限、格式损坏、读取或持久化失败。取消继续向调用者传播。
     */
    @Throws(IOException::class)
    suspend fun setBackgroundImage(uri: Uri) {
        mediaImporter.importMedia(openSource = { context.contentResolver.openInputStream(uri) }) { path ->
            var oldPath: String? = null
            themePacks.editAppearance {
                oldPath = it[BACKGROUND_IMAGE_KEY]
                it[BACKGROUND_IMAGE_KEY] = path
                it.remove(PERSONAL_BACKGROUND_HIDDEN_KEY)
                themePacks.resetSelection(it, ThemePackSlot.BACKGROUND)
            }
            oldPath
        }
    }

    /** 移除背景：路径提交成功之后才删除旧文件，与导入共用互斥锁。 */
    suspend fun clearBackground() {
        mediaImporter.clear {
            var oldPath: String? = null
            themePacks.editAppearance {
                oldPath = it.remove(BACKGROUND_IMAGE_KEY)
                it.remove(PERSONAL_BACKGROUND_HIDDEN_KEY)
                themePacks.resetSelection(it, ThemePackSlot.BACKGROUND)
            }
            oldPath
        }
    }

    suspend fun setBackgroundAlpha(alpha: Float) {
        themePacks.editAppearance { themePacks.setBackgroundOpacity(it, alpha.coerceIn(MIN_ALPHA, MAX_ALPHA)) }
    }
}
