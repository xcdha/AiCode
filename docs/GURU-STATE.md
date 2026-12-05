# Guru 重建基座状态快照（改背景前必读）

> 记录时间：2026-12-05
> 分支：`base/upstream-5459`
> HEAD：`d1946f61`（用户认可的可用版本是 `334883cf`，`d1946f61` 只修了备份魔数）
> 基座：`upstream/main` = `5459a3a4`（jieapi/AiCode）

这份文档记录「侧栏 / 侧栏阴影遮罩 / 侧栏样式 / 背景渲染」四块的**现状代码**，
改背景动态（MP4 / GIF / 动态照片）之前先读它，避免又一次把侧栏改坏。

---

## 0. 基线事实

| 项 | 值 |
|---|---|
| 包名 | `com.bysqh.guru`（debug 后缀 `.debug`、beta 后缀 `.beta`） |
| 数据库 | `guru_agent_db`，`SCHEMA_VERSION = 71` |
| 迁移 | `70_add_session_context_start_at.sql`（已发布，不可改）+ `71_add_llm_call_tokens_estimated.sql` + 代码里的 `MIGRATION_70_71`（逐列判断，容错） |
| 数据根 | `filesDir/guru` ↔ 容器内 `/root/.guru` |
| versionCode | `git rev-list --count HEAD + 1000`（`VERSION_CODE_BASE`） |
| 签名 | `app/guru.jks`，证书 `eb3020fe…` |
| 设备 | Xiaomi 23078RKD5C / Android 17，已装 35 个插件 |

---

## 1. 侧栏（会话 / 文件）—— 纯上游，未改

### 1.1 窄屏：`ModalNavigationDrawer`

`app/src/main/java/com/bysqh/guru/MainActivity.kt` 第 1627 行起：

```kotlin
ModalNavigationDrawer(
    drawerState = drawerState,
    gesturesEnabled = currentRoute == "chat" || drawerState.isOpen,
    drawerContent = {
        ModalDrawerSheet(
            drawerShape = RectangleShape,
            drawerContainerColor = settingsPageBackground(),
            drawerTonalElevation = 0.dp,
            modifier = Modifier.width(drawerWidth())
        ) {
            drawerBody(drawerState.currentValue == DrawerValue.Open ||
                       drawerState.targetValue == DrawerValue.Open)
        }
    }
) {
    EndModalDrawer(...) { navBody() }
}
```

**注意**：这里**没有** `scrimColor` 参数，用的是 Material3 默认 `DrawerDefaults.scrimColor`。
**没有** 密度作用域包装，侧栏跟着界面缩放一起缩放，与上游一致。

### 1.2 大屏：Row + animateDpAsState

`MainActivity.kt` 第 1586 行起：

```kotlin
val sidebarWidth by animateDpAsState(
    targetValue = if (currentRoute == "chat") drawerWidth() else 0.dp,
    animationSpec = tween(durationMillis = PAGE_MOTION_MS),
    label = "sidebar-width"
)
Row(modifier = Modifier.fillMaxSize()) {
    if (sidebarWidth > 0.dp) {
        Box(Modifier.width(sidebarWidth).fillMaxHeight().clipToBounds()) {
            Box(Modifier.width(drawerWidth()).fillMaxHeight()) {
                sidebarStateHolder.SaveableStateProvider("chat-sidebar") {
                    drawerBody(currentRoute == "chat" && sidebarWidth > 0.dp)
                }
            }
        }
        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)   // 第 1324 行
    }
    Box(Modifier.weight(1f)) { EndModalDrawer(...) { navBody() } }
}
```

### 1.3 侧栏内容

`app/src/main/java/com/bysqh/guru/feature/agent/presentation/component/ChatDrawer.kt`（99361 字节，上游原版）

签名（第 208 行）：

```kotlin
fun ChatDrawerContent(
    workspaceGroups: List<WorkspaceSessionGroup>,
    sidebarPreferences: WorkspaceSidebarPreferences,
    currentWorkspaceRef: WorkspaceRef? = null,
    sessionsLoading: Boolean = false,
    externalSessionGroups: List<ExternalSessionGroup> = emptyList(),
    ...
    onNewSessionInWorkspace: (WorkspaceSessionGroup) -> Unit,
    onWorkspaceDialog: (WorkspaceSidebarDialog) -> Unit,
    onWorkspacesCollapsedChange: (List<WorkspaceRef>, Boolean) -> Unit,
    onWorkspaceOrderChange: (List<WorkspaceRef>) -> Unit,
    ...
)
```

结构：`SegmentedTabs(会话/文件)` → `ChatSearchField` → 工作区分组列表（每组 `+` / `⋯`）→ `插件` → `浏览器` / `设置`。

依赖类型：`feature/workspace/domain/model/WorkspaceSidebarPreferences.kt`、`WorkspaceRef.kt`、`Workspace.kt`

**这份文件是上游 5459 的，不要拿旧分支（`base/upstream-clean`）的版本覆盖**，那版是单列表、没有工作区分组。

---

## 2. 侧栏阴影遮罩 —— 三件套，全部是默认值

### 2.1 抽屉右缘阴影

来源：`ModalDrawerSheet` 的 `shadowElevation` **默认值** `DrawerDefaults.ModalDrawerElevation = 1.dp`，代码里**没有**显式传。

- `drawerShape = RectangleShape` → 直角，阴影沿整条直线右缘发散
- `drawerTonalElevation = 0.dp` → 只关 tonal elevation（避免浅色主题叠一层 surfaceTint 发紫），**不影响 shadowElevation**

### 2.2 主界面遮罩

`ModalNavigationDrawer` 的 `scrimColor` **没传** → 用 `DrawerDefaults.scrimColor`（`Color.Black` alpha 0.32）。

### 2.3 右侧工具抽屉的遮罩

`app/src/main/java/com/bysqh/guru/core/ui/EndModalDrawer.kt` 第 127 / 242 行：

```kotlin
val scrimColor = DrawerDefaults.scrimColor
...
.drawBehind {
    val offset = state.anchored.offset
    val fraction = if (offset.isNaN() || widthPx <= 0f) 0f
        else (1f - offset / widthPx).coerceIn(0f, 1f)
    if (fraction > 0f) {
        drawRect(scrimColor.copy(alpha = scrimColor.alpha * fraction))
    }
}
```

遮罩浓度按拖动进度 `fraction` 线性缩放。

---

## 3. 背景渲染 —— 上游水印模式

### 3.1 绘制

`MainActivity.kt` 第 446 行（在 `AppNavigation` **之后**，即压在内容上层）：

```kotlin
BackgroundImageOverlay(
    path = bgPathSnapshot,
    imageAlpha = bgAlpha,
    startupBitmap = appearance.background,
    width = screenWidth,
    height = screenHeight
)
```

`BackgroundImageOverlay`（第 1924 行）：

```kotlin
@Composable
private fun BackgroundImageOverlay(path: String?, imageAlpha: Float, startupBitmap: ImageBitmap?, width: Int, height: Int) {
    val imagePath = path ?: return
    if (imageAlpha <= 0f) return
    val overlayState by PluginOverlayController.state.collectAsStateWithLifecycle()
    if (overlayState.suppressBackground) return
    val bitmap by key(imagePath) { produceState(startupBitmap, width, height) { ... decodeBackgroundBitmap ... } }
    bitmap?.let {
        Image(
            bitmap = it,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
                .backgroundWithOverlayHoles(overlayState.bounds, imageAlpha)   // graphicsLayer { alpha = imageAlpha }
        )
    }
}
```

### 3.2 可见度量程

`feature/settings/data/repository/BackgroundSettingsRepository.kt`：

```kotlin
const val DEFAULT_ALPHA = 0.15f
const val MAX_ALPHA = 0.2f      // 上游原值，VantaCode 5.9.24 反编译确认也是 0.2
const val MIN_ALPHA = 0f
fun sliderToAlpha(percent: Float): Float = MAX_ALPHA * (percent / 100f).coerceIn(0f, 1f)
```

### 3.3 配色层不动

`core/theme/AIEditorTheme.kt` **没有 `backgroundActive` 参数**（上游本来就没有）。
`pageBackground` / `cardSurface` / `capsuleSurface` 全部是不透明原始值。

**这就是为什么侧栏现在能挡住主界面文字**：页面底色不透明 → `drawerContainerColor = settingsPageBackground()` 也是不透明 →
抽屉天然挡住正文，背景图只是 0.2 的水印叠在最上层。

---

## 4. 禁改清单（之前踩过的坑，逐条对应现象）

| 改动 | 现象 |
|---|---|
| 给 `AIEditorTheme` 加 `backgroundActive`，把 `background.alpha` 设 0、`surface.alpha` 设 0.62 | 页面全透，卡片/顶栏/抽屉一起变磨砂，整个 UI 层次乱掉 |
| `drawerContainerColor` 改成 `Color.Transparent` 后靠「抽屉内重画背景图」 | 顶部 `SegmentedTabs` 轨道、搜索框落在死白上，糊成一块白块 |
| `drawerContainerColor` 用 `surface`（有背景时是 0.62 alpha） | 主界面「有什么可以帮你的？」、输入框、底部工具栏透出 38%，压在「浏览器」「设置」上 |
| `BackgroundImageOverlay` 挪到内容**之前**（铺底） | 图会盖住卡片对比度；且必须配合 `backgroundActive` 才能看见，一改就连环崩 |
| `MAX_ALPHA` 提到 1.0 | 图满不透明后压在内容上，正文直接糊掉（上游锁 0.2 就是为了这个） |
| 给抽屉补 `LocalSystemDensity` 作用域 | 上游没有这层，补了会让侧栏宽度/阴影与界面缩放脱钩，和上游观感不一致 |

**结论**：侧栏、配色层、抽屉这三块**一律按上游**。背景动态只能加在「水印层」内部，不碰布局与配色。

---

## 5. 动态背景接入点（下一步要动的）

现在是静态图单路径，要做 MP4 / GIF / 动态照片需要加回四样东西，全部**限制在水印层内**：

### 5.1 `BackgroundSettingsRepository` 加 Kind

```kotlin
enum class Kind { IMAGE, GIF, MP4, MOTION_PHOTO }
val kindFlow: Flow<Kind>
fun setBackgroundImage(uri: Uri, mime: String?)    // 按 MIME 决定 kind 与扩展名
fun extractMotionPhotoVideo(file: File, cacheDir: File): File?   // 动态照片抽视频轨
```

### 5.2 `AnimatedBackground.kt`（上游没有，要新建）

- `GifBackgroundView(path, alpha)`：`ImageDecoder` 解 GIF，`Canvas` 逐帧绘制，`TextureView` 不参与
- `VideoBackgroundView`：`TextureView` + `MediaPlayer`，`isOpaque = false`

### 5.3 `MainActivity` 窗口层播放器

窄屏 / 大屏都要，`android.R.id.content` 的**末尾**（最上层，与静态水印同层）：

```kotlin
private class WallpaperTextureView(context: Context) : TextureView(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false   // 触摸穿透到下层 ComposeView
}
private fun setWallpaperVideo(path: String?, alpha: Float)
private fun startWallpaperPlayer()
private fun releaseWallpaper()      // onDestroy 调用
```

`onSurfaceTextureDestroyed` 返回 `false` 并自己持有 `SurfaceTexture`，抽屉开关不会拆掉画面。

### 5.4 `BackgroundImageOverlay` 按 kind 分流

```kotlin
when (bgKind) {
    Kind.GIF -> GifBackgroundView(bgPathSnapshot, bgAlpha)
    Kind.MP4 -> setWallpaperVideo(bgPathSnapshot, bgAlpha)        // 静态路径跳过
    Kind.MOTION_PHOTO -> setWallpaperVideo(extractMotionPhotoVideo(...), bgAlpha)
    else -> BackgroundImageOverlay(...)                            // 静态图仍走水印
}
```

### 5.5 量程

GIF / MP4 需要能看到动态，0.2 太淡。做法：**给动态背景单独一套量程**（`MAX_ALPHA_DYNAMIC`），
或者让滑块对动态类型放开到 1.0，但**静态图保持 0.2**，避免又踩第 4 节的坑。

---

## 6. 参考：旧实现存档

完整可用的动态背景实现（含 TextureView 播放器、GIF 解码、动态照片抽帧）在旧全量版：

- tag：`archive/guru-full-2check-20261204` → `82f64bc6`
- 关键文件：`app/src/main/java/com/bysqh/guru/feature/settings/presentation/component/AnimatedBackground.kt`
- `MainActivity.kt` 的 `setWallpaperVideo` / `startWallpaperPlayer` / `releaseWallpaper` / `WallpaperTextureView`

取用方式：

```bash
git show archive/guru-full-2check-20261204:app/src/main/java/com/bysqh/guru/feature/settings/presentation/component/AnimatedBackground.kt
```

---

## 7. 验证清单（改完必跑）

```bash
node scripts/check-page-bridge.mjs      # 期望：宿主 101 分支 / SDK 84 调用点
node scripts/check-host-methods.mjs     # 期望：88 / 88
node scripts/check-plugin-manifests.mjs # 期望：17 份合法
python3 scripts/check_migrations.py     # 期望：版本 8..71，共 64 个
node scripts/test-plugin-sdk.cjs        # 期望：# pass 26 / # fail 0
```

装机后按顺序看：

1. 主界面：背景可见、正文可读、无白块
2. 侧栏展开：**不能**看到主界面任何文字透上来
3. 侧栏右缘：有 1dp 阴影 + 主界面 32% 压暗
4. 设置 → 外观：五个分组（主题模式 / 主题包 / Monet / 配色与样式 / 效果）都在
5. 设置 → 记忆：全局 + 项目两层列表
6. 侧栏 → 浏览器 / 设置：正常跳转
7. 数据库：`dd if=.../guru_agent_db bs=1 skip=60 count=4 | od -An -tx1` 期望 `00 00 00 47`（71）
