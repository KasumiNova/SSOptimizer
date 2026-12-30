# SSOptimizer 运行时文字链路与 Mixin 切入点

> 状态：**已随字体重写定型**。旧的 legacy `drawGlyph` 覆写路径、`BitmapFontRendererHelper` 与 `TextGlyphCacheKey` 原型均已彻底拆除。当前 `sso-font` 直接依赖 `sso-core` 与 `flare2d-glbridge`（不依赖 `sso-render`），通过 6 个 Mixin 在保留 codepoint、kerning 与字号信息的层级完整接管文本排版、度量查询与 Flare2D 绘制。

## 1. 文档目的

记录 Starsector 原版文字渲染类（`BitmapFontRenderer`、`BitmapFont`、`BitmapGlyph`）的已验证逆向映射与运行时语义，同时对照说明 `sso-font` 当前全部 Mixin 切入点、缓存键模型与提交链路，避免后续维护重复逆向。

---

## 2. 原版文字渲染链路事实基线（逆向映射参考）

括号内为当前重映射后的 named 类名与方法名，左侧混淆名仅作跨版本对照保留。

### 2.1 原版 `BitmapFontRenderer`（混淆名：`com.fs.graphics.super.Object`）

原版 `render()` 主循环执行流程：
1. 按字符索引从 `renderText` 取 `charAt(i)`；
2. 通过 `com.fs.graphics.super.return.oO0000(int)`（`BitmapFont.getGlyph(int)`）查找 `BitmapGlyph`；
3. 通过 `com.fs.graphics.super.return.o00000(int, int)`（`BitmapFont.getKerning(int, int)`）查找字距微调；
4. 计算运行时缩放比例与行高步进：

$$
\text{scale} = \frac{\text{requestedFontSize}}{\text{BitmapFont.getNominalFontSize()}}, \qquad \Delta y = -\text{scale} \times \text{BitmapFont.getLineHeight()}
$$

其中混淆字段 `Object.ø00000` 对应 `requestedFontSize`，`return.class()` 对应 `BitmapFont.getNominalFontSize()`，`return.float()` 对应 `BitmapFont.getLineHeight()`；
5. 调用 `private void o00000(float, float, BitmapGlyph, float, boolean)`（`drawGlyph(...)`）向立即模式 `glBegin(GL_QUADS)` 发射字形四边形，并累加 advance 更新光标。

由于到达 `drawGlyph` 时已经丢失了 codepoint 与字体身份，新架构选择在 `BitmapFontRenderer.render()` 入口整体接管，原版主循环、立即模式提交以及 `GLListManager` 显示列表录制均不再执行。

### 2.2 原版 `BitmapFont`（混淆名：`com.fs.graphics.super.return`）

- 持有字形数组 `BitmapGlyph[]`（混淆字段类型 `oOOO[]`），按码点直接下标索引；
- 持有 kerning 映射 `Map<Pair, FontGlyph>`（混淆名 `Map<Pair, E>`）；
- 提供 `getGlyph(int)` 与 `getKerning(int, int)` 供文本排版、宽度计算、换行断句和输入框光标定位调用。

### 2.3 原版 `BitmapGlyph`（混淆名：`com.fs.graphics.super.oOOO`）

基于 `javap` 与调用关系验证的方法映射：

| 类别 | 混淆方法名 | Named 方法与含义 |
| --- | --- | --- |
| 原始字形指标 | `Ö00000()` | `char id`（Unicode 码点） |
| 原始字形指标 | `if()` | `getXOffset()`（水平偏移） |
| 原始字形指标 | `void()` | `getXAdvance()`（光标前进量） |
| 原始字形指标 | `ø00000()` | `getWidth()`（字形像素宽） |
| 原始字形指标 | `ÒO0000()` | `getHeight()`（字形像素高） |
| 原始字形指标 | `Ò00000()` | `getBearingY()`（垂直偏移 / `yoffset`） |
| 原始图集坐标 | `OO0000()` / `super()` | 图集像素原点 `x` / `y` |
| 归一化 UV | `õ00000()` / `do()` | `getTexX()` / `getTexY()` |
| 归一化 UV | `String()` / `ô00000()` | `getTexWidth()` / `getTexHeight()` |

---

## 3. `sso-font` 当前 6 个 Mixin 切入点与运行时链路

全部切入点注册在 [mixins.ssoptimizer.font.json](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-font/src/main/resources/mixins.ssoptimizer.font.json)：

1. **`BitmapFontRendererMixin`（主渲染与属性快路径）**：
   - **`render()` HEAD 接管**：在保留全部状态（`renderText`、`requestedFontSize`、颜色、阴影/描边、选区、逐词变色、斜体 `shearMatrix`、`blendSrc/Dst`）的入口取消原版执行，解析 `GlyphProvider` 后由 `TextLayoutEngine` 排版并交给 `TextStreamEmitter` 提交。
   - **跨帧布局缓存（`CachedTextLayout`）**：对无选区与逐词变色的常规文本按渲染器实例缓存相对坐标布局，校验 `(provider, layoutEpoch, renderText, fontSizeBits, flags, shadow*, shearBits)` 命中即跳过排版。
   - **`setFontSize(F)` 与 `setAlpha(FZ)` 快路径**：在字号或透明度输入未变化时提前返回；非换行文本缩放字号时按基准宽度线性换算 `textWidth`，避免重复遍历字符串测宽。
   - **动态缩放识别**：通过 `AnimatedFontSize` 检测连续字号变化，自动把动画文本切到 `TtfGlyphProvider.floatingTextGlyphs()` 的 3 档飘字分桶。
2. **`BitmapFontMetricsMixin`（度量一致性）**：
   - 接管 `BitmapFont` 的字形与字距度量查询，使游戏原版换行、控件宽度估算、按钮居中与输入框光标定位直接采用 `TtfGlyphProvider.layoutGlyph` / `layoutKerning` 提供的真实 TTF 度量。
3. **`BitmapFontSourceCacheMixin`（字体源缓存与码点扩容）**：
   - 实现 `CachedBitmapFontSource`，把已解析的 `GlyphProvider` 和 `FontGlyphSources.sourceRevision()` 直接挂在 `BitmapFont` 实例上，消除每帧字符串路径查表；同时支持在请求高位 Unicode 码点时自动扩容原版 `glyphs[]` 数组。
4. **`BitmapFontManagerMixin`（字体加载管理）**：
   - 挂接字体加载流程，维护原版字体路径归一化与字体加载协作。
5. **`FloatingTextFontMixin`（战场飘字标记）**：
   - 为伤害飘字等高频缩放渲染器打上 `FloatingTextFont.ssoptimizer$useFloatingGlyphs()` 标记，跳过动画侦测延迟直接走 3 档分桶。
6. **`TextFieldGlyphCoverageMixin`（输入框中文覆盖）**：
   - 配合 `sso-ime`（Linux Fcitx5 D-Bus 自绘候选框 / 跨平台 SDL3 后端），向游戏 `TextField` 暴露 TTF 字形源覆盖的全部 Unicode 字符，确保中文及其他 CJK 字符可直接输入并通过校验。

---

## 4. 动态图集缓存模型与 Flare2D 提交链路

从字符到 GPU 绘制的完整运行时链路如下（全程**无磁盘字形缓存**）：

1. **字形源分派（`FontGlyphSources`）**：
   - 命中 `OriginalGameFontOverrides` 27 个原版 `.fnt` 路径且 `font.ttfEnable = true` 且原生 FreeType 可用时，返回 `TtfGlyphProvider`；首次解析启动命名虚拟线程按 `256` 字形分批预热 ASCII 与原版 `.fnt` CJK 字形。
   - 第三方模组自带 `.fnt` 位图字体返回 `BitmapFontGlyphProvider`，复用原版单页纹理走同一发射链路。
2. **离散缩放分桶与图集索引（`TextScaleBuckets` + `DynamicGlyphAtlas`）**：
   - 常规文本量化到 10 档分桶（`0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 4.0`），飘字量化到 3 档（`1.0, 1.5, 2.0`），描边按 `0.5` 设备像素量化；
   - `DynamicGlyphAtlas` 以 `GroupKey(faceKey, sizeBucketMillis, strokeBucketMillis)` 加 `Int2ObjectOpenHashMap<GlyphSlot>` 管理多页 2048² `GL_ALPHA8` 图集（最多 16 页，LRU 整页淘汰，`textureGeneration` 驱动上层缓存失效），通过 `FontAtlasGl` 脏矩形上传。
3. **静止文本 20B 顶点缓存与 Flare2D 提交（`TextStreamEmitter` + `FontDraw` + `FontTextDraw`）**：
   - `FontTextDraw` 对每顶点 20 字节的 `PackedText`（不超过 512 quad）在连续两次参数完全相同时缓存交错顶点字节数组 `cachedVertexBytes`，后续帧直接整块写入 `CommandEncoder`；
   - `FontDraw` 在 GL 3.3+（且非 Windows Intel 保护态）经 Flare2D 的 `font_alpha_quad` / `font_rgba_quad` 着色器管线提交 `CommandSegment`，否则自动退回 `VertexBatchCommand` / 桥接流回放。
4. **运行期诊断**：
   - `TextLayoutDiagnostics.recordV2Render(passCount, quadCount, requestedFontSize)` 与 `FontAtlasDiagnostics` 提供排版遍数、四边形数量、图集命中率、建页与淘汰次数统计。
