# 舰船与武器纹理图集及 Sprite 现代合批渲染架构

> 状态：**已实现**。本文替代早期 2026-08 的 `SpriteBatchImpl` 规划草案，反映当前基于 Flare2D、`flare2d-glbridge`（`ModernSpriteBackend`）与 `sso-render`（`ShipWeaponAtlas`、`SpriteMixin`、`SpriteAtlasMixin`）的正式实现与配置面。

## 1. 背景与架构演进

原版 Starsector 中 `Sprite.render` 每次绘制都需要执行一次无去重的 `texture.bind()`、两次矩阵栈操作以及一组立即模式 `glBegin(GL_QUADS)` / `glEnd()` 调用。在大规模战斗和复杂界面中，舰船、武器、弹道、辉光和图标每帧会触发数千次立即模式提交与数百次纹理切换。

早期规划曾设想在 `sso-render` 内手写一套独立于渲染线程的 `SpriteBatchImpl` 并通过多个边界 Mixin 手工插入 `flush`。随着渲染线程分离与 Flare2D 通用 2D 渲染底座完成，Sprite 合批不再作为孤立的兼容层补丁存在，而是演进为三层协同架构：

1. **资源合图（`sso-render` 的 `ShipWeaponAtlas` + `SpriteAtlasMixin`）**：加载期将舰船、武器、导弹和动画帧贴图重打包进大图集页，并在 `Sprite` 层透明完成 UV 重映射与纹理 ID 解析，从源头消除跨贴图批次打断；
2. **通用 Sprite 流式合批后端（`sso-render` 的 `SpriteMixin` + `flare2d-glbridge` 的 `ModernSpriteBackend`）**：所有经 `Sprite.render`、`renderNoBind`、`renderRegion` 以及批发射接口绘制的精灵统一写入渲染线程指令流，由渲染线程上的 `ModernSpriteBackend` 自动完成 2D 仿射矩阵折叠、多纹理槽位规划与 GPU 提交；
3. **战斗实体直写 Flare2D 并行编码（`ModernEntityRenderDispatcher`）**：战斗主路径上的舰船、武器、导弹、实弹、等离子弹、小行星与 EMP 电弧进一步绕开 `Sprite.render`，直接由工作线程编码为 Flare2D 世界空间 `CommandSegment`（详见 [modern-entity-parallel-rendering.md](modern-entity-parallel-rendering.md)），与 `ModernSpriteBackend` 互补覆盖游戏全部战斗、战役和 UI 精灵。

---

## 2. 舰船与武器纹理图集（`ShipWeaponAtlas`）

### 2.1 异步预构、增量补页与装箱策略

[ShipWeaponAtlas.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/atlas/ShipWeaponAtlas.java) 负责收集并构建图集页，由配置项 `render.weaponAtlas`（`SsoConfigSchema.RENDER_WEAPON_ATLAS`，默认 `true`，需重启生效）控制：

- **贴图收集范围**：遍历 `ShipHullSpecStore` 舰体贴图、`WeaponSpecStore` 全部武器（炮塔、挂点、底座、炮管、辉光及 `00.png` 开头的多帧动画）与 `MissileSpec` 导弹及辉光贴图，并按 `h/<hullId>`、`w/<weaponId>`、`m/<projectileId>` 维持亲和分组，提高同船同武器命中同一图集页的概率。
- **兼容性排除红线**：自动读取 `data/config/settings.json` 的 `graphics` 段全部贴图路径并排除，避免由 GraphicsLib 材质或自定义着色器按裸 UV 采样的贴图进入图集；若原版 `TextureManager.isLazyLoadingEnabled()` 启用则自动跳过图集构建。
- **异步流水线与增量页**：加载期先调用 `startAsyncPrepare(decoder)` 在主线程快照路径与最大纹理尺寸，随后交由 `AtlasPrepareSession` 利用 `StartupWorkers` 有界并发解码、执行 `AtlasPacker` shelf 装箱（`PADDING = 16` 防渗色、`CELL_ALIGNMENT = 4` 对齐 BC7 4×4 块）并按最多 2 页滑动窗口预合成像素；真正调用 `build(decoder)` 时，若期间有模组新增了贴图路径，则自动构建增量页 `deltaPrepared`。

### 2.2 页尺寸上限与 Windows Intel 核显 4096² 保护

图集默认目标边长为 `DESIRED_ATLAS_SIZE = 8192`，构建前经 `RenderThreadExecutorImpl` 查询 Flare2D 设备的 `GlCapabilitiesProfile.maxTextureSize()` 与驱动档案 [GlDriverProfile.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/GlDriverProfile.java)：

- **Windows Intel 原生 OpenGL ICD 封顶 4096²**：`GlDriverProfile.WINDOWS_INTEL_MAX_ATLAS_SIZE = 4096`（仅匹配 Windows 原生 Intel ICD，不误伤 Linux Mesa 或 Zink）。在共享显存的 Intel 核显上，单张 8192² 含 mipmap 的 RGBA8 图集页占用约 341 MiB，容易触发分配失败、mipmap 不完整或驱动长时间停顿；封顶为 4096²（约 85 MiB）后稳定性显著提升。
- 实际页尺寸由 `Math.min(8192, Math.min(maxTextureSize, driverCap))` 决定；若任一页上传抛出 `WeaponAtlasUploadException`，立即删除已上传纹理并自动退回独立单图，记录错误日志。

### 2.3 图集 BC7 压缩与主循环原地升级

图集页通过 `sso-core` 的 `AtlasTextureCompressionService`（由 `sso-loading` 的 `AtlasTextureCompressionServiceImpl` 注册进 `ServiceRegistry`）无缝接入 BC7 显存压缩：

- 仅当开启 `loading.texCompress` 且 GPU 支持 `GL_ARB_texture_compression_bptc`（首选格式为 `BC7`）时启用，避免降级到 BC3 引入高频武器细节块噪点；
- 若页指纹（参与精灵源字节 SHA-256 与装箱布局决定）命中磁盘缓存，[WeaponAtlasTextureUpload.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/atlas/WeaponAtlasTextureUpload.java) 直接经 `FlareDevice.uploadCompressedTexture2D` 上传完整 BC7 mipmap 链（单张 8192² 页显存从 256 MiB 降至 64 MiB，4096² 页从 64 MiB 降至 16 MiB）；
- 若未命中缓存，启动期先以 RGBA8 上传保证零启动阻塞，并将压缩任务提交给 `TextureCompressionScheduler` 后台排队（延后到游戏进入主循环首帧后才开始烘焙）。后台压缩完成后写入 `PENDING_UPGRADES` 队列，由主循环每帧调用 `ShipWeaponAtlas.drainPendingUpgrades()`，经 `FlareDevice.replaceTexture2DCompressedInPlace` 在同一 `textureId` 上原地替换为 BC7 纹理。

### 2.4 透明 UV 重映射与安全边界（`SpriteAtlasMixin`）

[SpriteAtlasMixin.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/mixin/render/SpriteAtlasMixin.java) 注入 `Sprite`，对外保持 100% 原版 UV 语义：

- 在 `setTexture` 与 XStream 反序列化 `readResolve` 处检查 `ShipWeaponAtlas.lookup(path)`，命中则通过 `AtlasUvMapper` 将 `texX/texY/texWidth/texHeight` 映射到图集子区域，并记录原始 UV 与反算比例；所有 `transient` 派生状态不参与存档序列化；
- 覆写 `setTexX/Y/Width/Height` 与 `getTexX/Y/Width/Height`，确保模组和游戏逻辑读写的永远是原始单图 UV 空间；
- 拦截 `renderWithCorners`、`renderAtCenterWithCornerColors`、`renderNoBlendOrRotate`、`renderVerticesAndTexCoordsOnly` 等变体的纹理绑定与 `glTexCoord2f`：当检测到外部代码在 `renderNoBind` 或自定义路径上明确绑定了非图集纹理时，自动把 UV 还原回原始单图空间；
- `TextureObject.getTextureId()` 始终返回独立纹理句柄，对图集完全无感知，保证任何直接读取裸纹理句柄的第三方着色器或插件不受影响；
- 额外提供纯只读方法 `ssoptimizer$peekSpriteTextureId(long expectedContextGen)`，供战斗实体并行编码工作线程无锁读取图集或驻留纹理句柄。

---

## 3. `SpriteMixin` 与 `ModernSpriteBackend` 三级合批后端

### 3.1 统一流式发射（`SpriteMixin`）

[SpriteMixin.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/mixin/render/SpriteMixin.java) 覆写 `Sprite.render(x, y)`、`renderNoBind(x, y)` 与 `renderRegion(...)`，同时实现 `SpriteStreamEmitter` 供贴花等高频调用方批量追加：

- 普通 `TextureObject` 经 `AtlasUvState.ssoptimizer$resolveSpriteTextureId()` 解析最终纹理句柄（图集优先），再经 `SpriteBatchBridge.streamSprite(...)` 编码为紧凑 `OP_SPRITE` 流命令进入渲染队列，全程零 `glBegin/glEnd`、零矩阵栈压弹与零即时 JNI 开销；
- 自定义 `TextureObject` 子类保持调用其自身 `texture.bind()`，不强行劫持其绑定逻辑；
- 取消了旧规划中按战斗作用域或手工边界 Mixin 触发 flush 的脆弱设计，转由渲染线程状态跟踪器自动在状态切换、非精灵命令或着色器/矩阵不兼容边界上精确 flush，因此战斗、战役大地图、标题界面与改装界面均可安全受益。

### 3.2 `ModernSpriteBackend` 三级执行模式

[ModernSpriteBackend.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/sprite/ModernSpriteBackend.java) 运行在渲染线程上，依托 Flare2D 的 `FlareGlHost`、`GlStateTracker`、`RenderPipeline` 和共享环形流缓冲 `StreamingRingBuffer`，统一按 48 字节紧凑实例结构暂存待绘精灵，并在 flush 时由 `SpriteBatchPlanner` 按硬件能力、当前 GL 状态和批次规模自动选择三种执行模式：

| 模式（`SessionMode`） | 顶点/实例布局 | 纹理槽位与合批能力 | 适用条件与典型优化 |
| --- | --- | --- | --- |
| **`INSTANCED`** | 48B/精灵实例（`aOrigin`、`aAxisU`、`aAxisV`、`aUvRect`、RGBA8、`aTexSlot`），由 `gl_VertexID` 在着色器内生成 4 顶点 | 最多 **16 个纹理槽位**，支持单次 `glDrawArraysInstanced`（或 `BaseInstance`）跨多张纹理合批，兼容 Alpha Test 独立管线 | 需要 GL 3.3+、开启 `render.spriteInstanced` 且当前 GL 状态允许现代着色器；若未处于实例会话中且单纹理批次规模 `< 3`（`INSTANCED_MIN_BATCH`），自动降级为小批次 VBO 避免切程序开销 |
| **`QUAD_MULTI`** | 24B/顶点（位置、UV、RGBA8、编码后的 `slot \| (blendMode << 4)`），CPU 展开 4 顶点配合静态 Quad EBO | **4 个纹理槽位**，并在片段着色器内以统一预乘输出同时合批标准 Alpha、Additive 与其他混合模式 | 当 Instanced 不可用但四槽着色器可用时启用；在非持久流缓冲下支持堆内暂存多个子批次后单次 `glMapBufferRange` 上传 |
| **`VBO`** | 20B/顶点（位置、UV、RGBA8）+ 静态 Quad EBO（单批最多 16383 个 Quad） | 同纹理同混合连续合批（严格保序），通用固定管线兼容回退 | Windows Intel 原生驱动、无 GL 3.3 环境、开启特殊固定管线状态（自定义着色器/纹理矩阵/雾效/非标准 TexEnv）或关闭 `render.spriteInstanced` 时使用；在非持久 VBO-only 模式下支持堆内延迟子批次合并与批级预展开预上传（`beginPreUploadStaging` / `commitPreUploadToGpu`，单批上限 1 MiB）以将整批合并为单次映射上传 |

### 3.3 2D 仿射矩阵折叠与特殊状态隔离

- **2D 矩阵栈折叠**：`ModernSpriteBackend` 维护纯 Java 的 `SpriteMatrixStack`。当回放流中出现 `glPushMatrix`/`glPopMatrix`/`glTranslatef`/`glRotatef(Z)`/`glScalef` 且当前处于 2D 可折叠状态时，直接折叠进 CPU 侧仿射基向量（`origin, axisU, axisV`），彻底省去 GL 矩阵上传和批次打断；遇到非 2D 变换或非精灵绘制时自动刷出。
- **Clamp 隔离绘制**：带 `texClamp == true` 的精灵会通过 `drawClampedSingle` 临时切换 `GL_CLAMP_TO_EDGE` 单独绘制并立即恢复 `GL_REPEAT`，不影响前后正常精灵合批。
- **Windows Intel 驱动保护**：`GlDriverProfile.avoidInstancedSpriteShader()` 与 `avoidPersistentBufferMapping()` 在 Windows Intel 原生 ICD 上自动跳过纯实例 VAO（避免 `ig9icd64.dll` 对 `gl_VertexID` 实例着色器与多采样器 `switch` 的渲染异常）并关闭持久映射缓冲，统一走非持久 `VBO` 预展开合并上传路径。开发者可通过 `render.forceModernPipelineOnIntel` 显式覆盖该保护以进行实机验证。

---

## 4. 配置项与诊断

所有相关开关统一由 `SsoConfigSchema` 管理，早期规划中的 `ssoptimizer.render.spritebatch.*` 系统属性均已移除：

| 配置键（`SsoConfigSchema`） | 默认值 | 生效方式 | 说明 |
| --- | --- | --- | --- |
| `render.weaponAtlas` | `true` | 重启生效 | 启用舰船与武器纹理图集重打包（含异步预构与增量补页） |
| `render.spriteInstanced` | `true` | 重启生效 | 启用 `ModernSpriteBackend` 的 Instanced Shader 多纹理合批 |
| `render.forceModernPipelineOnIntel` | `false` | 重启生效 | 高级项：在 Windows Intel 驱动上强制启用 GL 3.3 现代着色器管线用于实机验证 |
| `loading.texCompress` | `false` | 重启生效 | 开启后且 GPU 支持 BC7 时，图集页自动接入 BC7 缓存加载与后台原地压缩升级 |
| `log.spriteStats` | `false` | 即时生效 | 每 10 秒输出 `ModernSpriteBackend` 的精灵数、绘制调用、Instanced/VBO 占比、矩阵折叠数与 VBO 回退原因统计 |
| `log.bindStats` | `false` | 即时生效 | 每 10 秒输出纹理绑定次数、去重命中率与图集命中统计 |

---

## 5. 兼容性保证

- **严格保序**：无论是 `INSTANCED`、`QUAD_MULTI` 还是 `VBO` 模式，批内均严格保持游戏提交顺序，不重排不同透明图元的绘制次序，与原版 painter's algorithm 视觉完全一致；
- **图层与模组钩点安全**：渲染线程在任何非精灵 GL 状态变更、自定义着色器绑定、FBO 切换或模板测试变化前自动 flush 并通过 `GlStateTracker.ensureLegacy()` 还原兼容域状态，GraphicsLib 全屏着色器、回读像素插件与第三方自定义渲染器无需任何适配；
- **残影与 Display List**：`GLListManager` 录制显示列表或 `RetainedListManager` 捕获期间由桥层自动隔离处理，不影响原有显示列表语义。
