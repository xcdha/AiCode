package com.bysqh.guru.feature.settings.presentation.component

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.bysqh.guru.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bysqh.guru.R
import com.bysqh.guru.core.theme.Spacing
import com.bysqh.guru.feature.settings.data.repository.BackgroundMediaKind
import com.bysqh.guru.feature.settings.data.repository.BackgroundSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按目标尺寸采样解码背景图（inSampleSize 2 的幂缩放，控制峰值内存），失败返回 null。
 * 全局背景层与设置弹窗缩略图共用。
 */
internal fun decodeBackgroundBitmap(path: String, maxWidth: Int, maxHeight: Int): ImageBitmap? =
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxWidth * 2 || bounds.outHeight / sample > maxHeight * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
    }.getOrNull()

/**
 * 取视频首帧做缩略图。只用于设置页预览，不影响全局背景的播放路径。
 *
 * MediaMetadataRetriever 在部分机型对转码/截断文件会抛异常，失败返回 null，
 * 由调用方显示占位而不是让整个弹窗崩掉。
 */
internal fun decodeVideoFirstFrame(path: String): ImageBitmap? = runCatching {
    val retriever = android.media.MediaMetadataRetriever()
    val bitmap: android.graphics.Bitmap? = try {
        retriever.setDataSource(path)
        retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } finally {
        runCatching { retriever.release() }
    }
    bitmap?.asImageBitmap()
}.getOrNull()

/**
 * 自定义背景图设置弹窗：缩略图预览 + 透明度滑块 + 选图/移除。
 *
 * @param imagePath 当前背景图路径，null 表示未设置。
 * @param alpha 当前透明度（0.05~1.0）。
 * @param onPickImage 用户选定图片后回调。
 * @param onAlphaChange 透明度变化回调（写 DataStore，全局背景随之变化；落盘节流在 ViewModel 侧）。
 * @param onRemove 移除背景回调。
 * @param onDismiss 关闭弹窗。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackgroundImageSheet(
    imagePath: String?,
    alpha: Float,
    onPickImage: (Uri) -> Unit,
    onAlphaChange: (Float) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    val context = LocalContext.current
    // 主入口保持相册体验：PickVisualMedia 走系统照片选择器，图片与视频可在同一界面浏览。
    // 部分 ROM 的照片选择器只列图片，视频/动态照片用下面的次入口从文件里挑。
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) onPickImage(uri) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onPickImage(uri) }

    val mediaKind = BackgroundMediaKind.fromPath(imagePath)
    // 预览统一走「第一帧」：静态图、GIF、动态 WebP 都是图片解码；MP4 与动态照片取视频首帧。
    val previewBitmap by produceState<ImageBitmap?>(initialValue = null, imagePath, mediaKind) {
        value = imagePath?.let { path ->
            withContext(Dispatchers.IO) {
                val decoded: ImageBitmap? = when (mediaKind) {
                    BackgroundMediaKind.IMAGE, BackgroundMediaKind.GIF,
                    BackgroundMediaKind.ANIMATED_WEBP -> decodeBackgroundBitmap(path, 1024, 1024)
                    BackgroundMediaKind.MP4, BackgroundMediaKind.MOTION_PHOTO ->
                        decodeVideoFirstFrame(path)
                }
                decoded
            }
        }
    }

    // 滑块位置由本地状态驱动：直接绑外部 alpha 会让每次拖动都走「写 DataStore → 回读 → 整个设置页重组」
    // 的往返，滑块因此跟不上手指。弹窗每次打开都重建，初值取当前设置即可。
    var sliderPercent by remember { mutableFloatStateOf(BackgroundSettingsRepository.alphaToSlider(alpha)) }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.settings_background_image),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Spacing.md)
            )

            if (imagePath != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) {
                    val frame = previewBitmap
                    if (frame != null) {
                        Image(
                            bitmap = frame,
                            contentDescription = stringResource(R.string.settings_background_image),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.settings_background_preview_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = when (mediaKind) {
                        BackgroundMediaKind.GIF -> stringResource(R.string.settings_background_kind_gif)
                        BackgroundMediaKind.MP4 -> stringResource(R.string.settings_background_kind_mp4)
                        BackgroundMediaKind.MOTION_PHOTO -> stringResource(R.string.settings_background_kind_motion_photo)
                        BackgroundMediaKind.ANIMATED_WEBP -> stringResource(R.string.settings_background_kind_animated_webp)
                        BackgroundMediaKind.IMAGE -> stringResource(R.string.settings_background_kind_image)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.sm)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.settings_background_image_alpha),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${sliderPercent.toInt()}%",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Slider(
                value = sliderPercent,
                onValueChange = { percent ->
                    sliderPercent = percent
                    onAlphaChange(BackgroundSettingsRepository.sliderToAlpha(percent))
                },
                valueRange = 0f..100f
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Button(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageAndVideo
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.settings_background_image_pick))
                }
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("image/*", "video/mp4")) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.settings_background_image_pick_file))
                }
            }
            // 移除背景单独一行：和两个选择入口挤在同一行时会被压缩到显示不全。
            OutlinedButton(
                onClick = {
                    onRemove()
                    onDismiss()
                },
                enabled = imagePath != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.sm)
            ) {
                Text(stringResource(R.string.settings_background_image_remove))
            }
        }
    }
}
