# 字体渲染体系重写设计（Font Rendering Rewrite）

> 状态：**已完成并全面上线**。`sso-font` 已彻底移除旧位图覆盖、反射换字体与磁盘字形缓存，成为完全脱离 `sso-render` 依赖的独立字体模块，直接通过 `flare2d-glbridge` 与 Flare2D 声明式着色器管线渲染全部游戏文本，并配套游戏内字体选择器（`FontPickerDialog`）与 23 项字体及输入法配置。

## 1. 背景与重写目标

早期方案在不重写游戏文本渲染器的前提下，采用资源流拦截生成内存 BMFont、覆写 `drawGlyph` 和反射替换缩放字体实例的方式支持高分辨率与 CJK 字符。随着项目演进，该路线暴露出明显局限：针对原版混淆度量怪癖的补丁脆弱难维护、反射违背项目零反射规范、非 1.0 缩放仍停留在位图放大采样阶段，且缺少统一的描边合成与渲染线程着色器发射能力。

重写后的新体系达成以下目标：

1. **TTF 动态精确栅格化**：由 `native-font`（FreeType）按目标设备像素尺寸精确栅格化字形与轮廓描边，写入共享多页 `GL_ALPHA8` 动态图集，彻底摆脱位图放大模糊与离线磁盘字形缓存；
2. **自研纯计算排版引擎**：`TextLayoutEngine` 完整复刻原版 BMFont 文本语义（占位符、Victor 大写映射、逐字颜色与选区高亮、下划线、斜体剪切、CJK 断行禁则、紧凑字重），产出的紧凑布局 `CachedTextLayout` 可按渲染器实例跨帧缓存，并在静止文本二次命中时缓存 20 字节交错顶点快照；
3. **模块解耦与现代着色器发射**：`sso-font` 仅依赖 `sso-core` 与 `flare2d-glbridge`（不再依赖 `sso-render`），直接经 `FontDraw` / `FontTextDraw` 提交 Flare2D 声明式管线，无 `GLListManager` 显示列表录制，无立即模式开销；
4. **原生支持用户自定义字体与实时热更新**：内置游戏内 `FontPickerDialog` 字体选择弹窗，支持扫描 `ssoptimizer/fonts/`（由启动器经 `-Dssoptimizer.font.ttf.dir` 指定，未设置时代码层默认回退 `mods/ssoptimizer/fonts/`）与操作系统已安装字体，21 项字体配置中有 19 项支持保存后即时热生效。

---

## 2. 模块架构与分层

```
接入层（sso-font Mixin，6 个切入点）
├── BitmapFontRendererMixin     接管 render() / setFontSize() / setAlpha()，维护每实例 CachedTextLayout
├── BitmapFontMetricsMixin      接管 getGlyph / getKerning 等度量查询，与 TTF 排版保持严格一致
├── BitmapFontSourceCacheMixin  在 BitmapFont 上缓存 GlyphProvider 引用与修订号，并支持动态扩充 glyphs[]
├── BitmapFontManagerMixin      加载字体与资源路径追踪
├── FloatingTextFontMixin       标记战场飘字等动态缩放文本走独立 3 档分桶
└── TextFieldGlyphCoverageMixin 扩展文本输入框的字符覆盖判定，配合输入法直接输入中文

字形源与排版层（零 GL 依赖）
├── OriginalGameFontOverrides   27 个原版 .fnt 精准接管表与标准英文基准度量
├── FontGlyphSources            配置热监听、共享图集管理、TtfGlyphProvider / BitmapFontGlyphProvider 分派
├── TtfGlyphProvider            FreeType 多字体回退链、视觉高度校准、虚拟线程 256 字形分批预热
├── TextScaleBuckets            常规 10 档缩放分桶 + 飘字 3 档分桶 + 0.5px 描边量化
├── TextLayoutEngine            纯计算排版引擎，产出不可变 CachedTextLayout / PackedText
└── FontLibraryImpl             扫描 fonts 目录与操作系统字体，供设置界面与 FontPickerDialog 使用

动态图集与原生光栅化层
├── DynamicGlyphAtlas           多页共享 GL_ALPHA8 图集（默认 2048² × 最多 16 页）、组优先页与 LRU 整页淘汰
├── GlyphAtlasPage              单页 CPU staging 缓冲与脏矩形合并上传（FontAtlasGl）
└── native-font (FreeType)      轮廓描边合并、非对称微加粗、256 项 Gamma LUT、SFNT 族名与 CJK 探测

发射层（仅依赖 flare2d-glbridge / flare2d）
├── TextStreamEmitter           将 PackedText 路由至 FontDraw，异常或兼容态退回桥接流
├── FontDraw                    Flare2D GL 3.3 声明式管线（font_alpha_quad / font_rgba_quad）与固定管线回退
└── FontTextDraw                20B/顶点交错布局编码、静止文本二次命中顶点字节缓存（上限 512 quad）
```

---

## 3. 原生 FreeType 光栅化与质量增强

原生库 `libssoptimizer_font`（源码位于 [ssoptimizer_font_rasterizer.cpp](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-font/native/src/main/cpp/ssoptimizer_font_rasterizer.cpp)）封装了完整的 FreeType 光栅化管线：

1. **轮廓描边合并（消除多遍位图毛边）**：
   - 原版通过 4 向 ±1px 偏移或缩放副本多遍叠加绘制描边，在非 1.0 缩放下必然产生错位采样的阶梯毛边。
   - `rasterizeGlyphStroked` 在渲染填充前复制独立矢量轮廓，使用 `FT_Stroker`（`FT_STROKER_LINECAP_ROUND` / `FT_STROKER_LINEJOIN_ROUND`）调用 `FT_Glyph_StrokeBorder` 扩张外轮廓，分别栅格化填充位图与描边位图后，在原生侧以两者的联合包围盒逐像素取 `max(fill, stroke)` 合并产出单张精确尺寸的描边剪影字形。
   - 绘制时按「先绘描边剪影、再绘填充字形」两遍精确发射，并按层数重聚合原版预分解的 alpha；第三方模组自带位图字体（无 TTF 源）则保留多遍位图路径，观感与原版一致。
2. **非对称微加粗（`font.weight`）**：
   - 在 `loadPreparedGlyph` 中，当 `emboldenPx > 0.001f` 时调用 `FT_Outline_EmboldenXY`：横向按 `100%` 目标增粗量扩张，纵向限制为 `60%`，防止小字号方块汉字的内部留白被水平笔画堵死，并同步向 `advance` 追加 `strengthX / 2`。
   - 粗体与大号展示字族同时结合角色内建轻微加粗（如 `ROLE_BOLD_EMBOLDEN_LOGICAL_PX = 0.28f`、`ROLE_DISPLAY_EMBOLDEN_LOGICAL_PX = 0.14f`），保持字重层级分明。
3. **256 项 Gamma LUT（`font.gamma`）**：
   - 创建字面句柄时预计算 256 项查找表 `gammaLut`，按 $v' = \text{round}((v / 255)^{1 / \gamma} \times 255)$ 校正非单色抗锯齿灰阶覆盖率（默认 $\gamma = 1.45$），有效缓解深色背景下浅色文字在 1x 缩放时偏细发虚的问题。
4. **跨平台文件访问与字体元数据扫描**：
   - Windows 平台支持超 `MAX_PATH` 长路径，采用 `CreateFileW` + `MapViewOfFile` + `FT_New_Memory_Face` 直接内存映射加载字体；Linux 使用 `FT_New_Face`。
   - 提供 `inspectFontFaces` 接口枚举 TTC/TTF 中的全部子字面（最多 64 个），读取 Microsoft Unicode SFNT 本地化族名（优先简体中文名称）并检测常用 CJK 码点覆盖，供 `FontLibraryImpl` 与 `FontPickerDialog` 展示与筛选。

---

## 4. 27 个原版字体接管、高 DPI 分桶与预热机制

### 4.1 27 个原版 `.fnt` 接管表

[OriginalGameFontOverrides.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-font/src/main/java/github/kasuminova/ssoptimizer/common/font/OriginalGameFontOverrides.java) 精确登记了游戏全部 **27 个原版 `.fnt` 文件**，并内建原版英文标准名义字号、行高、基线与目标大写字母高度，避免被不同汉化包改动过的 `.fnt` 头文件干扰排版：

- **Insignia 正文字族（11 个）**：`insignia12`、`insignia12a`、`insignia12bold`（`COMPACT`）；`insignia15LTaa`、`insignia16`、`insignia16a`、`insignia17LTaa`、`insignia17LTAaa`（`BODY`）；`insignia21LTaa`、`insignia25LTaa`、`insignia42LTaa`（`LARGE`）。
- **Orbitron 标题字族（11 个）**：`orbitron10`、`orbitron12condensed`、`orbitron12`、`orbitron12bold`、`orbitron16`（`COMPACT`）；`orbitron20`、`orbitron20aa`、`orbitron24aa`、`orbitron20bold`、`orbitron20aabold`、`orbitron24aabold`（`LARGE`）。
- **Victor 战术小字族（5 个）**：`victor10`、`victor12`、`victor14`、`victor16`、`victor21`（`SMALL`，默认主西文字体 `Oxanium-Medium.ttf`，保留原版小写转大写语义）。

未在接管表中的第三方模组自定义位图字体自动回退 `BitmapFontGlyphProvider`，直接复用其原版页面纹理并通过新发射管线绘制。

### 4.2 高 DPI 10 档分桶与飘字 3 档分桶

[TextScaleBuckets.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-font/src/main/java/github/kasuminova/ssoptimizer/common/font/layout/TextScaleBuckets.java) 放弃了早期 0.125 步进 28 档的过密设计，改用紧凑离散分桶：

- **常规 UI 与文本（10 档）**：`0.500`、`0.750`、`1.000`、`1.250`、`1.500`、`1.750`、`2.000`、`2.500`、`3.000`、`4.000`；按 `有效屏幕缩放 × 请求字号 / 名义字号` 吸附至最近分桶。
- **动态缩放与飘字文本（3 档）**：`1.000`、`1.500`、`2.000`；由 `FloatingTextFontMixin` 显式标记或由 `AnimatedFontSize` 运行期检测连续字号变化后自动切换，防止伤害飘字动画在多档间高频切换打爆图集。
- **描边宽度量化**：`quantizeStrokeDevicePx` 按 `0.5` 设备像素步进量化，确保缓存键、光栅化半径与绘制外扩完全一致。

### 4.3 无磁盘缓存、多页动态图集与虚拟线程 256 字形分批预热

当前版本**不存在任何磁盘字形缓存**（早期 `FontPackCache` 与 `game-fonts/fnt/` 覆盖文件机制已全部移除），冷启动与运行期依赖三层内存/显存加速：

1. **多页共享 `GL_ALPHA8` 动态图集（`DynamicGlyphAtlas`）**：
   - 单页默认 2048² 单通道 `GL_ALPHA8`（仅占 4 MiB 显存），上限 16 页；
   - 按 `(faceKey, sizeBucketMillis, strokeBucketMillis)` 维护组优先页，尽量让同一字体的填充与描边命中同一纹理页减少批次切换；
   - 满页时通过 `retainForDraw` 跳过正在绘制的页，按访问时间戳 LRU 淘汰整页并回收页对象，同时递增 `textureGeneration` 自动失效 `TtfGlyphProvider` 槽位缓存与渲染器布局缓存；
   - 脏区域在 `GlyphAtlasPage` 合并后经 `FontAtlasGl.uploadAlphaRects` 以 `glTexSubImage2D` 批量上传；当 OpenGL 上下文重建时，`GlDispatch` 回调触发 `DynamicGlyphAtlas.onContextRecreated()`，基于页内保留的 CPU staging 缓冲自动整页标脏重传。
2. **虚拟线程 256 字形分批预热（`TtfGlyphProvider.startWarmup`）**：
   - 首次解析某个 `TtfGlyphProvider` 时，启动一个命名虚拟线程 `SSOptimizer-FontWarmup-<font>`；
   - 收集全部可见 ASCII 字符（33~126）以及原版 `.fnt` 中已声明的 CJK 与全角字符，以 **`WARMUP_BATCH_SIZE = 256`** 为单位分批调用原生批量光栅化接口写入共享图集；若期间用户修改配置导致 `configRevision` 递增，预热循环立即安全中止。
3. **静止文本跨帧布局与 20B 顶点快照缓存（`BitmapFontRendererMixin` + `FontTextDraw`）**：
   - 无复杂选区与逐词变色的常规文本在 `BitmapFontRendererMixin` 中按渲染器实例缓存不可变的 `CachedTextLayout`（含紧凑 `PackedText`）；
   - [FontTextDraw.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-font/src/main/java/github/kasuminova/ssoptimizer/common/font/gl/FontTextDraw.java) 在每顶点 **20 字节**（`x, y, u, v, RGBA8`）编码路径上实现二次命中静态快照缓存：对于不超过 `512` 个 quad 的文本，当连续两次绘制的 `(offsetX, offsetY, shadowColor, strokeColor, fillColor)` 位模式完全一致时，将展开好的交错顶点字节直接缓存在 `PackedText.cachedVertexBytes` 中，后续每一帧直接整块拷贝进 `CommandEncoder`，跳过全部逐字展开计算。

---

## 5. Flare2D 着色器发射路径

[FontDraw.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-font/src/main/java/github/kasuminova/ssoptimizer/common/font/gl/FontDraw.java) 直接依托 `flare2d-glbridge` 与 Flare2D 底座提交绘制，不依赖 `sso-render`：

- **现代路径（GL 3.3+ 且非 Windows Intel 兼容保护）**：
  - 首次绘制触发异步探测，在渲染线程注册两条 Flare2D 声明式管线：`font_alpha_quad`（针对 `GL_ALPHA8` 图集纹理，片段着色器输出 `vec4(vColor.rgb, vColor.a * texture(uTex, vUv).a)`，精确复刻固定管线 `GL_MODULATE` 对单通道 Alpha 纹理的行为）和 `font_rgba_quad`（针对第三方模组 RGBA 位图字体）；
  - 通过独立 `CommandEncoderPool` 录制 `CommandSegment`，尾部调用 `recordLegacy` 还原兼容域纹理、混合与当前颜色，随后经 `BridgeSupport.submitCommandSegment` 汇入渲染帧。
- **兼容与回退路径**：
  - 在 Windows Intel 原生驱动、无 GL 3.3 环境、显示列表编译期或 `SimulatedGlState` 指示存在非标准固定管线状态时，自动通过 `GlDispatch.submit(VertexBatchCommand.owned(draw::replay))` 或 `TextStreamEmitter` 的桥接流提交，保证所有硬件与模组场景正常显示。

---

## 6. 用户自定义字体与 `SsoConfigSchema` 配置面

### 6.1 游戏内字体选择器（`FontPickerDialog`）

用户自定义字体功能已完整实现，不再依赖外部 JSON 文件：

- **字体发现（`FontLibraryImpl`）**：扫描 `ssoptimizer/fonts/`（Standalone 启动器通过 `-Dssoptimizer.font.ttf.dir` 指定，未显式传参时代码层默认回退 `mods/ssoptimizer/fonts/`）以及 Linux / Windows 操作系统字体目录，调用 `NativeFontRasterizer.inspectFontFaces` 解析本地化名称、样式与 CJK 支持状态；
- **图形选择弹窗（`FontPickerDialog`）**：位于 `sso-core` 的设置面板内，基于原版 `ButtonDialog` 与 `TitledPanel` 构建，提供关键字搜索、来源筛选（全部 / `fonts` 目录 / 系统字体）、仅看中文字体过滤、刷新扫描与恢复默认功能；
- **即时热生效**：在设置面板保存后，`FontGlyphSources` 监听 `SsoConfig` 变更，重建全部活跃 `TtfGlyphProvider` 的 FreeType 句柄、清空并重置 `DynamicGlyphAtlas` 滤波模式并递增 `sourceRevision`，所有界面文字下一帧即刻切换。

### 6.2 `SsoConfigSchema` 字体与输入法配置清单（共 23 项）

`SsoConfigSchema` 的 `FONT_IME` 分类当前包含 **21 项字体配置与 2 项输入法配置（合计 23 项）**：

| 分类 | 配置键 | 默认值 | 生效方式 | 说明 |
| --- | --- | --- | --- | --- |
| 字体开关与后端 | `font.ttfEnable` | `true` | 重启生效 | 启用 TTF 动态字形图集替代原版位图字体 |
| 字体开关与后端 | `font.rasterizer` | `auto` | 重启生效 | 光栅化后端（`auto` / `native`） |
| 中文字体选择 | `font.cjkFont` | `default` | 即时生效 | 正文（Insignia）及全局默认中文字体 |
| 中文字体选择 | `font.titleCjkFont` | `default` | 即时生效 | Orbitron 标题与按钮中文字体覆盖 |
| 中文字体选择 | `font.monoCjkFont` | `default` | 即时生效 | Victor 战术小字与 HUD 中文字体覆盖 |
| 西文字体选择 | `font.uiFont` | `default` | 即时生效 | 界面与正文西文字体 |
| 西文字体选择 | `font.titleFont` | `default` | 即时生效 | Orbitron 标题西文字体覆盖 |
| 西文字体选择 | `font.monoFont` | `default` | 即时生效 | Victor 战术等宽西文字体覆盖（默认 Oxanium） |
| 轮廓与抗锯齿 | `font.outlineWidth` | `100` | 即时生效 | 轮廓描边逻辑宽度（`0..200`，对应 `0.00..2.00 px`） |
| 轮廓与抗锯齿 | `font.outlineAlpha` | `65` | 即时生效 | 轮廓描边不透明度（`0..100%`） |
| 轮廓与抗锯齿 | `font.gamma` | `145` | 即时生效 | 抗锯齿覆盖率 Gamma 补偿（`100..240`，对应 `1.00..2.40`） |
| 轮廓与抗锯齿 | `font.weight` | `0` | 即时生效 | FreeType 非对称轮廓微加粗（`0..100`，对应 `0.00..1.00 px`） |
| 分档字号缩放 | `font.largeSizeScale` | `95` | 即时生效 | 大字与标题缩放（`75..135%`） |
| 分档字号缩放 | `font.bodySizeScale` | `100` | 即时生效 | 界面正文缩放（`75..135%`） |
| 分档字号缩放 | `font.compactSizeScale` | `100` | 即时生效 | 标签与按钮小字缩放（`75..135%`） |
| 分档字号缩放 | `font.smallSizeScale` | `95` | 即时生效 | Victor 战术像素小字独立缩放（`75..135%`） |
| 分档字号缩放 | `font.cjkSizeScale` | `100` | 即时生效 | 中文字体相对西文的视觉比例微调（`75..135%`） |
| 排版与采样微调 | `font.letterSpacing` | `0` | 即时生效 | 水平字距整数像素增量（`-2..+6 px`） |
| 排版与采样微调 | `font.verticalOffset` | `-3` | 即时生效 | 垂直基线偏移（`-20..+20`，每档 `0.2 px`，即 `-4.0..+4.0 px`） |
| 排版与采样微调 | `font.hinting` | `auto` | 即时生效 | FreeType 微调模式（`auto` / `light` / `normal` / `mono` / `none`） |
| 排版与采样微调 | `font.filterMode` | `auto` | 即时生效 | 图集纹理采样滤波（`auto` / `linear` / `nearest`） |
| 输入法集成 | `ime.enable` | `true` | 重启生效 | 启用系统输入法文本输入与游戏内候选框 |
| 输入法集成 | `ime.backend` | `auto` | 重启生效 | 输入法后端（`auto` / `fcitx5` / `sdl` / `none`） |

### 6.3 与 `sso-ime` 输入法链路协同

与字体渲染配套的输入法模块 `sso-ime` 已统一采用 **Fcitx5 D-Bus + SDL3** 双后端架构（取代早期 XIM / IMM 设想）：

- **Linux 优先 Fcitx5 D-Bus（`Fcitx5DbusImeBackend` + `ssoptimizer_fcitx5_dbus.cpp`）**：经 D-Bus 获取预编辑串与候选词列表，直接通过 `ImeCandidatePanelRenderer` 和 `ImePreeditOverlayRenderer` 在游戏窗口内自绘候选框与光标预编辑叠层，避免全屏/无边框窗口下原生候选框遮挡或错位；
- **跨平台 SDL3 后端（`SdlImeBackend`）**：Windows 及非 Fcitx5 环境下自动使用 SDL3 原生文本输入接口；
- `sso-font` 侧的 `TextFieldGlyphCoverageMixin` 确保输入框接受 TTF 字形源所覆盖的全部 Unicode 字符，用户可直接在游戏内任意输入框流畅输入中文。
