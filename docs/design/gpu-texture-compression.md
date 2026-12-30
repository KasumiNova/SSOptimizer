# GPU 纹理压缩设计（BC 族压缩纹理接入）

> 状态：**核心全链路已实现**（GL 能力探测、多线程原生编码器、SSOBC v1 + Zstd 缓存与 `.ssobcidx` 索引、普通纹理上传分流与热升级、舰船/武器图集 BC7 压缩与原地升级、启动期延迟门闸与主循环顶部常驻进度条均已实现）。平台范围：Linux / Windows。配置默认关闭（`loading.texCompress = false`），由玩家按需启用。

## 1. 背景与收益

未压缩游戏贴图（舰船/武器图集、行星、战役图标与各类模组贴图）在显存中以 32bpp RGBA8 常驻，单张 8192² 图集页（不含 mipmap）即占用 256 MiB 显存。接入 BC 族硬件块压缩纹理后：

- **显存占用降至 1/4 ~ 1/8**：BC7 与 BC3 为 8bpp（8192² 单页降至 64 MiB，4096² 单页降至 16 MiB），BC1 为 4bpp；2026-08 离线实验室 269 张真实游戏与模组贴图实测显存估算由 137.1 MiB 降至 30.2 MiB（约 4.5 倍），磁盘形态经 Zstd 二次压缩后仅为原始 RGBA 的 10.9%（BC7）/ 7.7%（BC3）/ 5.7%（BC1）；
- **上传与采样效率提升**：渲染线程分离模式下压缩数据体积极小，且 GPU 纹理单元硬件按 4×4 块解压采样，显存带宽与纹理缓存局部性同步改善；
- **零启动期阻塞**：未命中缓存的普通贴图与图集页在启动阶段保持按未压缩路径上传并延迟到游戏进入主循环首帧后才开始后台烘焙，压缩完成后在会话内原地升级为压缩纹理并保存磁盘缓存供后续启动直接命中。

---

## 2. 压缩格式选择与排除规则

### 2.1 格式策略（`TextureCompressionEligibility`）

[TextureCompressionEligibility.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/compress/TextureCompressionEligibility.java) 结合 GL 扩展探测与像素实际透明通道内容（`AlphaKind`：`OPAQUE` 全 255、`BINARY` 仅含 0/255、`FULL` 含半透明中间值）决定目标格式：

| 格式 | bpp | 透明通道 | GL 扩展要求 | 选择规则 |
| --- | --- | --- | --- | --- |
| **BC7** (`0x8E8C`) | 8 | 完整高质量 | `GL_ARB_texture_compression_bptc` | **默认首选**：BPTC 可用且 `loading.texCompressFormat` 为 `auto` 或 `bc7` 时，所有合格普通纹理与舰船/武器图集页优先使用 BC7 |
| **BC3** (`0x83F3`) | 8 | 插值 Alpha | `GL_EXT_texture_compression_s3tc` | BPTC 不可用或显式指定 `format = bc3` 时的回退格式（仅用于普通纹理，不用于图集页） |
| **BC1** (`0x83F1`) | 4 | 无 / 1-bit punch-through | `GL_EXT_texture_compression_s3tc` | 仅对 `max(w, h) >= 256` 的大图启用两条路径：（1）首选为 `BC3` 时，`OPAQUE` 与 `BINARY` 自动选 BC1（`BINARY` 启用 1-bit punch-through）；（2）首选为 `BC7` 且开启 `loading.texCompressBc1Opaque = true` 时，仅 `OPAQUE` 大图选 BC1 |

`AlphaKind` 由 `TexturePixelConverter.convert` 在既有像素遍历中顺带统计，无需二次扫描。若设备既不支持 BPTC 也不支持 S3TC，自动停用压缩并保持未压缩 RGBA8 上传。

### 2.2 固定排除面

以下纹理跳过压缩，全程保持未压缩上传以保护视觉质量：

- **小尺寸下限**：`max(width, height) < 64` 或原始 RGBA 字节数 `< 16 KiB`（规避小图标与小弹头在 4×4 块粒度下的 PSNR 洼地）；
- **法线与材质贴图**：文件名去扩展名后以 `_normal`、`_surface`、`_material` 结尾，或路径命中 `/normal/`、`/material/`、`/surface/`；
- **平滑渐变与特效路径**：内置默认排除模式 `background,starscape,nebula,illustration,/fx/,/normal/,/material/,/surface/`（大小写不敏感子串匹配），避免星云、背景与插画等大面积平滑渐变出现可见色带；
- **旁路纹理**：字体图集（`FontAtlasGl` 单通道 `GL_ALPHA8`）、程序化贴图与 `RadarCompositeCache` 等生成型纹理。

---

## 3. 原生编码器与 SSOBC v1 磁盘缓存

### 3.1 `native-texcompress` 模块

原生库 `libssoptimizer_texcompress` 位于 `modules/features/sso-loading/native-texcompress/`（核心实现 [texcompress_core.cpp](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/native-texcompress/src/main/cpp/texcompress_core.cpp)），由 `NativeRuntime.loadModule("texcompress")` 懒加载，Java 侧经 `NativeTextureCompressor` 调用：

- **内嵌开源编码器**：集成 `bc7enc`（Apache 2.0，提供 `QUALITY_FAST` / `QUALITY_NORMAL` / `QUALITY_HIGH` 三档参数）与 `rgbcx`（BC3 与四色不透明 BC1，质量级别对应 10 / 12 / 18）；
- **自研 1-bit punch-through BC1 编码**：针对 `BINARY` 透明贴图且块内含透明像素的情况，`encodeBc1PunchThroughBlock` 强制使用 `c0 <= c1` 三色透明色板编码，并在生成 mipmap 链的 `downsample2x` 中对二值 Alpha 采用 2×2 多数决（`transparent >= 2 ? 0 : 255`），防止算术平均制造出无法编码的半透明边缘；
- **4×4 边缘复制补齐与原生多线程**：NPOT 尺寸在编码器输入侧以边缘像素复制补齐到 4 的倍数，GL 上传仍传入原始宽高；对于需要 mipmap 的纹理在原生侧逐级 2× 下采样并编码整条 mip 链；支持传入线程数参数对单张大图（特别是 4096²/8192² 图集页）按块行并行编码。

### 3.2 SSOBC v1 容器与 Zstd 缓存（`SsobcContainer` + `CompressedTextureCache`）

旧版未压缩磁盘缓存 `TextureConversionCache`（`ssotex`）已完全移除，当前统一由 [SsobcContainer.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/compress/SsobcContainer.java) 与 [CompressedTextureCache.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/compress/CompressedTextureCache.java) 承担压缩纹理持久化：

- **SSOBC v1 小端二进制格式**：
  - 16 字节文件头：`MAGIC(0x424F5353)`、版本号 `VERSION = 1`、格式 ID、mip 级数（1..32）、基级宽高；
  - 级别表：每级 16 字节（`width, height, dataLength, reserved`），解析时严格校验各级块字节数和总长度，任何结构不符均判定损坏并删除重压；
  - 数据区：按 mip 级别连续存放 BC1（8B/块）或 BC3/BC7（16B/块）压缩块。
- **Zstd 压缩存储与路径索引（`.ssobcidx`）**：
  - Standalone 环境下缓存目录位于 `ssoptimizer/work/cache/textures-bc/<formatTag>/v1/`（由启动器通过 `-Dssoptimizer.bctexcache.dir` 注入，未显式传参时代码层默认回退 `mods/ssoptimizer/cache/textures-bc/<formatTag>/v1/`）；
  - 缓存键 `Key(sourceHash, width, height, mipmaps, format, quality)` 连同 `ENCODER_VERSION = 2` 计算 SHA-256 得到分桶文件名 `<prefix>/<keyId>.ssobc.zst`，以 Zstd level 1 压缩并经 `AtomicFileWriter` 原子写入；解压复用最多 8 个 `ZstdDecompressCtx` 对象池，并校验 `Zstd.getFrameContentSize` 防止异常大包分配；
  - 同步在 `index/<prefix>/<pathSha256>.ssobcidx` 写入二进制资源索引（`INDEX_MAGIC = "SSOBCIDX"`、`INDEX_VERSION = 1`，包含规范化路径、物理文件路径、修改时间、文件字节数、`sourceHash`、尺寸、mip 标志与格式）。后续启动或延迟预烘焙筛选时，只需比对文件元数据指纹即可免读全文件、免算 SHA-256 直接定位对应 `.ssobc.zst` 缓存；
  - 进程内维护 64 MiB 容量上限的 LRU 内存缓存（后台预加载经 `loadForPreload` 绕开 LRU 避免冲刷热条目）。

---

## 4. 调度机制、图集接入与顶部进度条

### 4.1 延迟到主循环首帧后烘焙（`TextureCompressionScheduler`）

[TextureCompressionScheduler.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/compress/TextureCompressionScheduler.java) 已升级为多线程低优先级后台调度器（移除了早期的 `eager` 同步阻塞模式，`TextureCompressionSupport.isEagerMode()` 恒为 `false`）：

- **多线程工作池**：后台启动 `SSOptimizer-TexCompress-<n>` 守护线程，线程数由 `loading.texCompressThreads` 控制（`0` 表示自动取逻辑核心数的一半，最低 1 线程）；
- **启动期延迟门闸**：启动加载阶段登记的普通延迟预烘焙任务（`DeferredPrepassTask`）与图集页任务（`AtlasPagePrepassTask`）先暂存在待处理队列中，不读取全文件也不计算 SHA-256；直到游戏进入主循环渲染首帧时，由 `TextureCompressionOverlayRenderer.renderOverlay()` 调用 `TextureCompressionScheduler.releaseDeferredPrepass()` 打开门闸，再由后台 `SSOptimizer-TexCompress-Prep` 线程先按 `.ssobcidx` 过滤掉已缓存条目，仅对未命中项投递编码任务，彻底避免启动加载期与资源解析、音频解码争抢 CPU 和磁盘 I/O；
- **普通纹理上传与会话内热升级**：
  - `TextureResidency.uploadConverted` 命中压缩缓存时直接调用 `glCompressedTexImage2D` 逐级上传（渲染线程分离下经桥层深拷贝快照入队）；未命中时先上传 RGBA8 并向调度器提交内存像素（`QUEUE.offerFirst` 优先处理已驻留的活跃贴图）；
  - 压缩完成后经 `CompletionListener` 通知 `TextureResidency.noteCompressedTextureAvailable` 进入待升级队列，在主循环绑定热路径按节流预算主动排空并在原 `textureId` 上无缝替换为压缩形态，并在升级后显式恢复调用方纹理绑定。

### 4.2 舰船与武器图集页 BC7 压缩

通过 `sso-core` 的 `AtlasTextureCompressionService` 接口与 `sso-loading` 的 [AtlasTextureCompressionServiceImpl.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/compress/AtlasTextureCompressionServiceImpl.java) 协作：

- 仅在 `loading.texCompress = true` 且 `TextureCompressionSupport.preferredFormat() == Format.BC7` 时启用；
- 启动期 `AtlasPrepareSession` 按参与精灵源字节哈希与装箱页生成确定性 `pageHash`；命中缓存直接由 `WeaponAtlasTextureUpload.uploadCompressed` 上传完整 BC7 mip 链；
- 未命中时先上传 RGBA8 并登记图集页压缩任务（附带 `PENDING_UPGRADE_TEXTURE_IDS` 跟踪）；后台通过 `ATLAS_PAGE_ENCODE_LOCK` 串行重解码并合成单页像素（将瞬时像素内存控制在单页以内），同时在 native 层开启多线程并行编码整页 BC7；编码完成后进入 `ShipWeaponAtlas.PENDING_UPGRADES`，由主循环每帧通过 `WeaponAtlasTextureUpload.upgradeToCompressedInPlace` 在同一 `textureId` 上原地替换为 BC7 纹理。

### 4.3 顶部常驻进度指示器（`TextureCompressionOverlayRenderer`）

[TextureCompressionOverlayRenderer.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/compress/TextureCompressionOverlayRenderer.java) 由 `BaseGameStateTexCompressOverlayMixin` 与 `CombatStateTexCompressOverlayMixin` 挂载到主循环帧尾：

- 每帧首件事是触发 `TextureCompressionScheduler.releaseDeferredPrepass()` 放行烘焙队列，并调用 `ShipWeaponAtlas.drainPendingUpgrades()` 执行已完成的图集原地升级；
- 后台存在活跃压缩任务时，复用原版 `graphics/ui/loading_widget.png` 与 `graphics/ui/loading_widget_glow.png` 在窗口顶部居中绘制原版存档风格的平滑进度条，下方配合 `TextureCompressionProgressTracker` 显示已完成进度与预计剩余时间，全部完成后平滑淡出隐藏。

---

## 5. GL 能力探测、显存诊断与上下文重建边界

- **GL 能力探测（`TextureCompressionSupport`）**：经 `RenderThreadExecutorImpl.shared().invokeAndWait(() -> GlBackend.lwjgl3().probeCapabilities())` 统一探测 `textureCompressionBptc()` 与 `textureCompressionS3tc()`；探测成功即缓存结果并记录日志与 `VramProbe` 驱动显存基线（`GL_NVX_gpu_memory_info` / `GL_ATI_meminfo`）；无 GL 上下文时记一次警告且不缓存，留待持上下文线程重试。
- **显存估算与报表**：`TextureResidency.estimateTextureGpuBytes` 按纹理压缩形态精确换算显存占用（BC7/BC3 按 1 B/px、BC1 按 0.5 B/px 叠加 mip 链），纹理组成 TSV 报表包含 `compression` 列（`none`/`bc1`/`bc3`/`bc7`）。
- **OpenGL 上下文重建（`TextureContextTracker`）**：显示模式切换导致上下文重建时，`TextureContextTracker.reloadTextureInPlace` 通过 `TextureLoader.loadTextureData` 重新加载并走 `TextureResidency.uploadConverted`；若该纹理已命中 BC 缓存会自动恢复压缩形态上传，但当前未对图集页单独实现上下文重建后的压缩再上传，图集重建仍依赖整体上下文恢复流程。

---

## 6. 当前全部配置项

旧文档中的 `ssoptimizer.texcompress.*` 系列系统属性已统一整合为 `SsoConfigSchema` 中的 5 项标准配置（均需重启生效）与 1 项缓存目录覆盖属性：

| 配置项 | 默认值 | 可选值 / 范围 | 说明 |
| --- | --- | --- | --- |
| `loading.texCompress` | `false` | `true` / `false` | BC 纹理显存压缩总开关（默认关闭） |
| `loading.texCompressFormat` | `auto` | `auto` / `bc7` / `bc3` | 目标压缩格式；`auto` 优先 BC7，其次 BC3 |
| `loading.texCompressQuality` | `normal` | `fast` / `normal` / `high` | 编码质量与速度档位（已计入缓存键，切换档位自动重压） |
| `loading.texCompressBc1Opaque` | `false` | `true` / `false` | BPTC 可用时对 `max(w, h) >= 256` 的纯不透明大图优先用 BC1（显存再减半，渐变可能有轻度块效应） |
| `loading.texCompressThreads` | `0` | `0..32` | 后台纹理压缩工作线程数；`0` 表示自动使用逻辑核心数的一半 |
| `-Dssoptimizer.bctexcache.dir` | `<mods>/ssoptimizer/cache/textures-bc` | 文件系统路径 | JVM 系统属性，覆盖压缩纹理磁盘缓存目录（Standalone 启动器自动注入） |
