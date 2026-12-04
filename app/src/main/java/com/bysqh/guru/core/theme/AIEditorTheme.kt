package com.bysqh.guru.core.theme

import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object Radius {
    val xs = 4.dp
    val sm = 8.dp
    val md = 10.dp
    val mdLarge = 12.dp
    val lg = 14.dp
    val xl = 16.dp
    val pill = 999.dp
}

object Brand {
    val Blue = Color(0xFF2563EB)
    val Sky = Color(0xFF38BDF8)
    val IconGray = Color(0xFF64748B)
    val Orange = Color(0xFFF57C00)
}

/** 全局统一语义色彩，解决业务代码私自 hardcode 颜色问题。 */
data class AppSemanticColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val info: Color,
    val onInfo: Color,
    val infoContainer: Color,
    val onInfoContainer: Color,
    val diffAdd: Color,
    val diffAddBg: Color,
    val diffRemove: Color,
    val diffRemoveBg: Color,
    val subtleText: Color,
    val subtleBorder: Color,
    val cardSurface: Color,
    val pageBackground: Color,
    val mutedSurface: Color,
    val capsuleSurface: Color,
    val buttonMutedBg: Color
)

/**
 * [二开] Miuix 版式：标题更粗、正文更大、行高更松，配合大圆角形成与标准样式明显的观感差异。
 * 只调字重与字号，不换字体族，避免设备字体缺失导致回退不一致。
 */
private fun miuixTypography(base: Typography): Typography = base.run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 23.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontSize = 17.sp, lineHeight = 25.sp),
        bodyMedium = bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold)
    )
}

/**
 * [二开] Miuix 界面样式：更大的圆角，接近 Miui 的卡片观感。
 * 只改形状不改色板，避免与「配色方案 / 色彩风格」互相打架。
 */
private val MiuixShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    // 胶囊：Miuix 的按钮、输入框、标签都是两端全圆
    small = RoundedCornerShape(50),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

val LightSemanticColors = AppThemePreset.DEFAULT.light.semanticColors
val DarkSemanticColors = AppThemePreset.DEFAULT.dark.semanticColors
val LocalAppSemanticColors = staticCompositionLocalOf { LightSemanticColors }

/**
 * [二开] 背景遮罩色：始终是「不透明的页面底色」。
 * 有自定义背景时 colorScheme.background 会被让成透明，这里保留原始底色给遮罩用。
 */
val LocalBackgroundScrimColor = staticCompositionLocalOf { Color(0xFFF8F8F8) }

val MaterialTheme.semanticColors: AppSemanticColors
    @Composable
    @ReadOnlyComposable
    get() = LocalAppSemanticColors.current

/** Git 模块统一 8 色泳道调色板 */
object GitLanePalette {
    val colors = listOf(
        Color(0xFF2563EB), // 1. 经典蓝
        Color(0xFF16A34A), // 2. 翠绿
        Color(0xFFF59E0B), // 3. 琥珀
        Color(0xFF8B5CF6), // 4. 优雅紫
        Color(0xFF06B6D4), // 5. 青蓝
        Color(0xFFEF4444), // 6. 珊瑚红
        Color(0xFFEC4899), // 7. 亮粉
        Color(0xFFEAB308)  // 8. 柠檬金
    )
}

/** Git 状态徽章统一色彩映射 */
object GitStatusColors {
    val Added = Color(0xFF16A34A)
    val Modified = Color(0xFFD97706)
    val Deleted = Color(0xFFDC2626)
    val Renamed = Color(0xFF2563EB)
    val Untracked = Color(0xFF94A3B8)
    val Conflict = Color(0xFF9333EA)
    val TypeChanged = Color(0xFF0891B2)
    val Default = Color(0xFF64748B)
}

/** 日志级别统一色彩映射 */
object LogLevelColors {
    val Verbose = Color(0xFF94A3B8)
    val Debug = Color(0xFF3B82F6)
    val Info = Color(0xFF22C55E)
    val Warn = Color(0xFFF59E0B)
    val Error = Color(0xFFEF4444)
    val None = Color(0xFF64748B)
}

/** Token / 统计图表统一调色板 */
object TokenStatsPalette {
    val Input = Color(0xFF3B82F6)
    val Output = Color(0xFFF59E0B)
    val Cache = Color(0xFF8B5CF6)
    val Error = Color(0xFFEF4444)
    val Cancelled = Color(0xFF94A3B8)
    val Progress = Color(0xFF22C55E)
}

/** 存储空间页各占用分类的色标（堆叠条与行前色点共用）。 */
object StorageUsagePalette {
    val Chat = Color(0xFF3B82F6)
    val Container = Color(0xFF8B5CF6)
    val ContainerImages = Color(0xFFA78BFA)
    val Workspaces = Color(0xFF22C55E)
    val AiConfig = Color(0xFF14B8A6)
    val Checkpoints = Color(0xFFF59E0B)
    val Logs = Color(0xFFF97316)
    val Caches = Color(0xFF94A3B8)
    val OtherData = Color(0xFFCBD5E1)
    val Apk = Color(0xFF64748B)
}

private val AppTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(lineHeight = 24.sp),
        bodyMedium = bodyMedium.copy(lineHeight = 21.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
    )
}

/**
 * @param preset 用户选定的配色主题。
 * @param dynamicColor 是否启用系统莫奈取色；低于 Android 12 时自动回退到 [preset]。
 */
@Composable
fun AIEditorTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    preset: AppThemePreset = AppThemePreset.DEFAULT,
    dynamicColor: Boolean = false,
    packedColors: ThemePackApp? = null,
    icons: ThemeIconSet = ThemeIconSet(),
    // Guru appearance controls layer on top of the selected or packed palette.
    appearance: AppearanceOptions = AppearanceOptions(),
    /** A personal or theme-pack background rendered below the current content. */
    backgroundActive: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val themeColors = remember(darkTheme, preset, dynamicColor, packedColors, context) {
        if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val dynamicScheme =
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            deriveDynamicThemeColors(dynamicScheme, darkTheme)
        } else if (packedColors != null) {
            deriveThemeColors((if (darkTheme) packedColors.dark else packedColors.light).toSeed(), darkTheme)
        } else if (darkTheme) {
            preset.dark
        } else {
            preset.light
        }
    }

    // Guru appearance controls are applied after selecting the built-in, dynamic, or packed palette.
    val scheme = remember(themeColors, darkTheme, appearance) {
        buildAppearanceColorScheme(themeColors.colorScheme, darkTheme, appearance)
    }
    // [二开] 有背景时把「页面底色」让成透明、「卡片面」改成半透明，
    // 这样所有用 colorScheme / 语义色的组件都会一起透出背景，而不是只透聊天页。
    val layeredScheme = remember(scheme, backgroundActive) {
        if (!backgroundActive) {
            scheme
        } else {
            scheme.copy(
                // 页面底色让给背景（alpha=0 但保留 RGB，避免下游 copy(alpha=…) 变成纯黑）
                background = scheme.background.copy(alpha = 0f),
                // 卡片/顶栏/输入区做成磨砂面：边界清晰，同时还能看见背景
                surface = scheme.surface.copy(alpha = 0.62f),
                surfaceVariant = scheme.surfaceVariant.copy(alpha = 0.52f),
                surfaceContainer = scheme.surfaceContainer.copy(alpha = 0.62f),
                surfaceContainerLow = scheme.surfaceContainerLow.copy(alpha = 0.56f),
                surfaceContainerLowest = scheme.surfaceContainerLowest.copy(alpha = 0.50f),
                // 弹窗 / 底部面板 / 菜单保留较高不透明度，否则弹窗文字压在视频上不可读
                surfaceContainerHigh = scheme.surfaceContainerHigh.copy(alpha = 0.92f),
                surfaceContainerHighest = scheme.surfaceContainerHighest.copy(alpha = 0.94f)
            )
        }
    }

    // Miuix 风格：更大的圆角，层级更「卡片化」；标准模式沿用 Material3 默认形状。
    val shapes = remember(appearance.uiStyle) {
        if (appearance.uiStyle == UiStyle.MIUIX) MiuixShapes else Shapes()
    }
    val density = LocalDensity.current
    // 用显式相等的包装值作为 remember 键：interfaceScale 是 Float，
    // 1f 与 1.0000001f 这类浮点抖动会重建 Density，进而整棵子树重组，
    // 抽屉阴影、过渡动画会因此闪断。这里先量化到 0.01 再比较。
    val scaleKey = remember(appearance.interfaceScale) {
        (appearance.interfaceScale * 100f).roundToInt()
    }
    val scaledDensity = remember(density, scaleKey) {
        Density(density.density, density.fontScale * (scaleKey / 100f))
    }

    // [二开] 纯黑：页面底色与卡片面用的是语义色（不是 colorScheme.background），
    // 所以这里要同步压黑，否则「纯黑」只生效一半。
    val semanticColors = remember(themeColors, darkTheme, appearance, layeredScheme) {
        // 始终从最终配色派生：配色方案、强调色、色彩风格、Miuix 任一变化都要能带动整屏，
        // 而不是只有用 colorScheme 的组件变、用语义色的组件不变。
        val derived = run {
            themeColors.semanticColors.copy(
                // 没有自定义背景时保留预设的「页面灰底 + 白色卡片」。
                // 默认浅色的 scheme.background 和 scheme.surface 都是纯白，直接覆盖会让分组卡片融进页面，
                // 边界只有设了背景、页面变透明之后才看得见。
                pageBackground = if (backgroundActive) {
                    layeredScheme.background
                } else {
                    themeColors.semanticColors.pageBackground
                },
                cardSurface = if (backgroundActive) {
                    layeredScheme.surface
                } else {
                    themeColors.semanticColors.cardSurface
                },
                mutedSurface = layeredScheme.surfaceVariant,
                // 胶囊标签/次级按钮给一点底，否则整块变透明看不出可点区域
                capsuleSurface = scheme.surfaceVariant.copy(alpha = if (backgroundActive) 0.42f else 1f),
                buttonMutedBg = scheme.surfaceVariant.copy(alpha = if (backgroundActive) 0.42f else 1f),
                subtleBorder = layeredScheme.outlineVariant,
                subtleText = layeredScheme.onSurfaceVariant,
                info = layeredScheme.primary,
                infoContainer = layeredScheme.primaryContainer,
                onInfo = layeredScheme.onPrimary,
                onInfoContainer = layeredScheme.onPrimaryContainer
            )
        }
        if (appearance.pureBlack && darkTheme && !backgroundActive) {
            derived.copy(
                pageBackground = Color.Black,
                cardSurface = Color(0xFF141414),
                mutedSurface = Color(0xFF0A0A0A),
                subtleBorder = Color(0xFF242424)
            )
        } else {
            derived
        }
    }
    CompositionLocalProvider(
        LocalAppSemanticColors provides semanticColors,
        LocalUiStyle provides appearance.uiStyle,
        LocalBackgroundScrimColor provides themeColors.colorScheme.background,
        LocalThemeIcons provides icons
    ) {
        CompositionLocalProvider(
            LocalSystemDensity provides density,
            LocalDensity provides scaledDensity
        ) {
            MaterialTheme(
                colorScheme = layeredScheme,
                typography = if (appearance.uiStyle == UiStyle.MIUIX) {
                    miuixTypography(AppTypography)
                } else {
                    AppTypography
                },
                shapes = shapes,
                content = content
            )
        }
    }
}
