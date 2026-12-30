# 超空间与战役大地图渲染性能优化

本文档记录 SSOptimizer 针对超空间与战役星系大地图的渲染优化现状，覆盖 `sso-render` 下全部 11 个战役大地图与通用弧/条带渲染 Mixin、对应辅助类以及底层桥接合批机制，并保留早期探索中已回退方案的审计记录。

## 背景与架构现状

生涯模式超空间与密集星系场景早期面临四类瓶颈：

1. **瓦片每帧重复构造随机数**：`BaseTiledTerrain.renderSubArea` 与 `HyperspaceTerrainPlugin.renderQuad` 对视口内数百个瓦片每帧执行 `new Random(seed)`，引发高频对象分配与伪随机计算。
2. **舰队尾迹与引擎光晕开销放大**：大地图远距或不可见舰队仍全频推进与发射尾迹，单条尾迹点列无上限，且每艘舰船的武器槽位查找与引擎光晕提交产生大量碎批次。
3. **圆弧、条带与大地图实体集合退化**：`EntityIndicator.renderRing` 逐实体调用 `TexturedStripRenderer.renderArc`/`renderLineArc` 实时算三角函数；`CampaignLocationMapCanvas` 对大地图实体集合直接执行 `Set.retainAll(List)` 造成 O(N * M) 线性退化。
4. **旧流式顶点提交碎批次**：早期 `GL11.glEnd` 每次立刻刷出顶点流，导致 `VertexStream` 高频切换缓冲与获取锁。

目前 `sso-render` 已全面迁移至 Flare2D 声明式管线，战役渲染不再直接调用 OpenGL 固定管线函数，而是通过 `CampaignArrayDraw`、`Standard2DPipelines` 与 `CommandEncoder` 编码为 `CommandSegment` 提交给 Flare2D 三级回放后端（由 `auditGlCalls` 硬门禁禁止直接引用 `org.lwjgl.opengl.*` 或 `flare2d.bridge.opengl.mirror.*`）。

## 一、`sso-render` 战役大地图与弧条带渲染优化（11 个核心 Mixin）

### 1.1 地形与超空间瓦片随机数复用

- **Mixin**：`BaseTiledTerrainRenderMixin`、`HyperspaceTerrainPluginMixin`。
- **核心类**：`common/render/campaign/TerrainTileRandomCache`。
- **机制**：
  - 分别重定向 `BaseTiledTerrain.renderSubArea` 与 `HyperspaceTerrainPlugin.renderQuad` 中的 `new Random(seed)`。
  - `TerrainTileRandomCache` 以 `Long2ObjectOpenHashMap<TileRandom>` 按瓦片种子缓存轻量 `Random` 子类，首次命中时预生成长度为 24 的 `float` 序列，每帧调用 `reset()` 从头重放，消除每瓦片每帧的 `Random` 对象构造与 LCG 递推。若外部调用 `setSeed` 则自动切换至标准 `Random` 保证语义一致。
  - 缓存字段声明为 `@Unique transient`，不进入 XStream 存档序列化。

### 1.2 舰队视图远距节流与尾迹 LOD / 点数上限

- **Mixin**：`CampaignFleetViewMixin`、`CampaignFleetMemberViewContrailLodMixin`、`ContrailEngineV2Mixin`。
- **核心类**：`CampaignContrailFrame`、`CampaignContrailPointCap`、`CampaignContrailAdvanceHelper`、`CampaignContrailBatchHelper`、`CampaignArrayDraw`、`ContrailEngineDirectBridge`、`FleetViewContrailStateBridge`。
- **机制**：
  - **视口外视图与尾迹节流（`CampaignFleetViewMixin` + `CampaignContrailFrame`）**：在 `render.contrailLod`（默认 `true`，实时生效）开启时，判断舰队是否位于视口外延 `CONTRAIL_LOD_MARGIN`（3000 单位）内以及对玩家是否可见。对视口外或不可见的非玩家舰队（且成员编制版本号未变化），整视图 `advance` 按步幅 `FLEET_VIEW_FAR_ADVANCE_STRIDE`（4 帧）合并累计 `dt` 后推进一次，避免二次叠加尾迹步幅；同时跳过视口外尾迹的渲染调用。
  - **尾迹发射热路径与缩放自适应（`CampaignFleetMemberViewContrailLodMixin`）**：在 `CampaignFleetMemberView.advance` 中用快速路径替代原版尾迹发射代码块：视口外或不可见舰队直接停发新尾迹点；按当前缩放系数 `viewMult * 2.5f` 动态抬高 `minSegLength`（不低于基础值 `5.0f`），在拉远视角下自然减少密集顶点；按成员 ID 与喷口簇缓存 `Contrail` 句柄、键字符串以及颜色/宽度/时长参数位快照，通过 `ContrailEngineDirectBridge` 绕过重复哈希查找；并在 `CampaignContrailPointCap` 处受 `render.contrailMaxPoints`（默认 `256`，范围 `64..1024`，实时生效）限制单条尾迹最大点数。
  - **尾迹推进与 Flare2D 合批（`ContrailEngineV2Mixin` + `CampaignContrailAdvanceHelper` + `CampaignContrailBatchHelper`）**：
    - `CampaignContrailAdvanceHelper` 在单遍遍历中内联全老化稳态点短路（跳过已达 `duration` 且亮度为 0 的重复计算），复用静态 `REMOVALS` 列表，移除尾迹时递增 `removalGeneration` 通知上游句柄缓存失效。
    - `CampaignContrailBatchHelper` 按混合模式分批预留顶点对缓冲，简化老化尾段的相交检测与计算，最后通过 `CampaignArrayDraw.submit` 将三角形条带展开并写入 Flare2D `CommandSegment` 提交。

### 1.3 战役引擎光晕 Flare2D 合批与 3000 单位外喷口裁剪

- **Mixin**：`CampaignShipEngineGlowMixin`。
- **核心类**：`CampaignEngineGlowRenderHelper`、`CampaignArrayDraw`、`CampaignArrayMesh`。
- **机制**：
  - 使用每船 `transient GlowGeometryCache` 缓存引擎喷口几何布局，几何尺寸未变时只更新颜色字节。
  - 经 `CampaignArrayDraw.submit` 将整船引擎尾焰与喷口光晕以 Flare2D `CommandSegment` 提交（支持带舰船朝向旋转的 `RotatedMesh` 变换）。
  - 对所在星系内距离视口超过 `HIT_GLOW_LOD_MARGIN`（3000 单位）的舰队，跳过细小且在远距不可辨识的 `hitGlow` 喷口光斑绘制，降低远距舰群的绘制量。

### 1.4 舰队武器渲染缓存与 `WeaponSlotIndex`

- **Mixin**：`CampaignFleetMemberViewRenderOptMixin`、`ShipHullSpecWeaponSlotMixin`。
- **核心类**：`CampaignWeaponRenderHelper`、`WeaponSlotIndex`（联动 `sso-campaign` 的 `HullVariantSpecCacheMixin`）。
- **机制**：
  - `ShipHullSpecWeaponSlotMixin` 在 `ShipHullSpec.getWeaponSlot(String)` 中使用 `WeaponSlotIndex` 建立懒加载 `HashMap<String, WeaponSlot>` 索引（先发布列表引用与长度守卫，再 `volatile` 发布索引表），将 O(N) 槽位线性扫描降至 O(1)。
  - `CampaignFleetMemberViewRenderOptMixin` 拦截大地图武器绘制 `renderWeapons`，由 `CampaignWeaponRenderHelper` 读取 `HullVariantWeaponRenderBridge` 预解析的 `ResolvedCampaignWeaponSlot[]` 并复用 `ThreadLocal<Sprite>` 渲染炮塔、底盘与挂载导弹，消除每帧重复查询规格与临时对象分配。

### 1.5 静止 Shifter 剪枝

- **Mixin**：`CampaignFleetMemberViewMixin`。
- **核心类**：`CampaignFleetMemberViewShifters`。
- **机制**：重定向 `CampaignFleetMemberView.advance` 中的 `ColorShifter.advance` 与 `ValueShifter.advance`。当 Shifter 未处于过渡态（`!isShifted()`）且当前值已与基础值相等时直接跳过推进，减少大地图数百艘静止或稳态舰船的无意义属性更新。

### 1.6 大地图实体 `retainAll` 优化

- **Mixin**：`CampaignLocationMapCanvasMixin`。
- **核心类**：`CampaignMapEntityRetention`。
- **机制**：重定向 `CampaignLocationMapCanvas.renderStuff` 中对实体集合执行的 `Set.retainAll(Collection)`。原版传入的存活实体为 `List`，`AbstractCollection.retainAll` 逐个元素调用 `List.contains` 造成 O(N * M) 退化。`CampaignMapEntityRetention` 使用 `ThreadLocal<HashSet<Object>>` 将非 `Set` 的存活实体集合先转入哈希表再执行 `retainAll`，并在 `finally` 中清空复用缓冲，将复杂度降至 O(N + M)。

### 1.7 圆弧与条带渲染（`TexturedStripRendererMixin`）

- **Mixin**：`TexturedStripRendererMixin`。
- **核心类**：`common/render/strip/ArcStripRenderHelper`、`common/render/strip/TexturedStripRenderHelper`（原规划文档中的 `common/render/engine/ArcStripRenderHelper.java` 路径已迁至 `common/render/strip/`）。
- **机制**：
  - 早期源码核查确认 `UIIndicator` 原版已有 display list 缓存，真正的大地图热点在于 `EntityIndicator.renderRing` 逐实体调用 `TexturedStripRenderer.renderArc` 与 `renderLineArc`。
  - `ArcStripRenderHelper` 按 `(step, count)` 键在 `ThreadLocal<Long2ObjectOpenHashMap<float[]>>` 中预计算并缓存 `[cos, sin]` 方向表（上限 1024 键、单表上限 4096 段，超大弧长启用自适应弦高误差分段控制，上限 32768 段），直接将带纹理圆弧、实心圆弧与虚线圆弧通过 Flare2D `CommandEncoder` 提交，避免每顶点三角函数计算与立即模式提交。

## 二、底层桥接与文本流合批现状（原 A4 / A5）

- **延迟 `glEnd` 刷出（原 A4，已实现）**：在 `flare2d-glbridge` 的 `GL11.glEnd` 中，改为调用 `BridgeSupport.flushVertexStreamOnGlEnd(context)`。当延迟刷出开启、非 `auxNative` 线程且顶点流未达阈值字节数时，仅记录结束标记，推迟到非流式命令入队、帧尾交换或达到容量阈值时统一刷出，大幅减少遗留立即模式调用的缓冲切换次数。
- **文本绘制通道（原 A5，已升级）**：`sso-font` 的 `TextStreamEmitter.emit` 已优先走 `FontDraw.trySubmit` 将预打包字形几何直接提交给 Flare2D，不再依赖逐 pass 的立即模式 `glEnd`；仅在需要回退录制路径时按纹理页有序写入流式命令。

## 三、已回退方案审计记录（原 A1）

- **`HyperspaceTerrainPlugin.advance` 双循环降频（已回退）**：早期曾尝试对 `HyperspaceTerrainPlugin.advance` 加入时间间隔门控（系统属性 `ssoptimizer.hyperspace.advance.interval`）。实测发现该门控同时降低了 `CellStateTracker.advance` 的更新频率，导致超空间风暴闪烁动画出现可见跳变；进一步核对源码后确认两段循环实际只遍历玩家周围的 subgrid（每段约 1.2 万次轻量迭代），收窄门控后的收益处于噪声级。因此该方案、辅助类、测试与系统属性已整体移除，`HyperspaceTerrainPlugin.advance` 保持原版行为。

## 四、战役大地图渲染 Mixin 清单与配置项

### Mixin 索引（`modules/features/sso-render`）

| Mixin 类名 | 目标类 | 职责 |
|---|---|---|
| `BaseTiledTerrainRenderMixin` | `BaseTiledTerrain` | `renderSubArea` 瓦片随机数缓存复用 |
| `HyperspaceTerrainPluginMixin` | `HyperspaceTerrainPlugin` | `renderQuad` 超空间瓦片随机数缓存复用 |
| `CampaignLocationMapCanvasMixin` | `CampaignLocationMapCanvas` | 大地图存活实体 `retainAll` 哈希查找优化 |
| `CampaignFleetViewMixin` | `CampaignFleetView` | 远距非玩家舰队 4 帧合并推进、尾迹推进与视口外跳过渲染 |
| `CampaignFleetMemberViewContrailLodMixin` | `CampaignFleetMemberView` | 尾迹发射视口裁剪、缩放自适应 `minSegLength`、点数上限与句柄缓存 |
| `ContrailEngineV2Mixin` | `ContrailEngineV2` | 尾迹单遍老化短路推进、点数上限守卫、直写桥接与 Flare2D 合批渲染 |
| `CampaignFleetMemberViewMixin` | `CampaignFleetMemberView` | 静止 `ColorShifter` / `ValueShifter` 推进剪枝 |
| `CampaignFleetMemberViewRenderOptMixin` | `CampaignFleetMemberView` | 大地图舰船武器槽位缓存渲染 |
| `CampaignShipEngineGlowMixin` | `CampaignShipEngineGlow` | 引擎光晕几何缓存、Flare2D 合批与 3000 单位外 `hitGlow` 裁剪 |
| `ShipHullSpecWeaponSlotMixin` | `ShipHullSpec` | `getWeaponSlot` O(1) 哈希索引缓存 |
| `TexturedStripRendererMixin` | `TexturedStripRenderer` | 通用条带与圆弧方向表缓存、Flare2D 提交 |

### 配置项（`SsoConfigSchema`）

| 配置键 | 默认值 | 生效方式 | 作用 |
|---|---|---|---|
| `render.contrailLod` | `true` | 实时生效 | 启用星系尾迹视距分级与远距舰队视图 4 帧节流 |
| `render.contrailMaxPoints` | `256` | 实时生效 | 单条星系舰队尾迹保留的最大点数（范围 64..1024） |
