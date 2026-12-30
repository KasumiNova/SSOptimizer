# 战役星域与密集舰队性能优化

本文档记录 `sso-campaign` 模块全部 25 个 Mixin 的当前实现与设计边界，并交代早期密集舰队优化方案（B1 至 B5）的演进结果。战役大地图与超空间侧的渲染合批与尾迹 LOD 详情见[超空间与战役大地图渲染性能优化](hyperspace-map-optimization.md)。

## 背景与演进

在大规模星域与多模组生涯存档中，战役帧推进热点集中在四条链路：

1. **星系与全星域实体查询、交战配对**：`BaseLocation.advance` 的两两舰队交战检测呈 O(F²)，全星域按 ID 和按标签查找反复线性扫描。
2. **舰队状态同步与战术 AI 感知**：`CampaignFleet.advance`、`TacticalModule.advance`、`FactionManager.getRelation` 与 `TimeoutTrackerMap.advance` 在密集舰队星系下每帧被放大成千上万次。
3. **市场与经济循环**：`Economy.advance` 逐帧推进所有市场、`ReachEconomy` 反复标记位置缓存失效、每个 `CommodityOnMarket` 重复执行无变化的 `reapplyEventMod`，以及产业供需查询反复新建快照。
4. **战役舰队视图与尾迹渲染**：早期渲染路径依赖每帧全量编码与旧桥接快照拷贝，目前已全部迁移至 Flare2D `CommandSegment` 提交与视口 LOD 节流。

早期文档中曾计划「仅对玩家附近舰队两两配对、远处降频」（原 B4）及「`TimeoutTrackerMap.advance` 暂不动」，目前均已演进为语义更严格的实现：`BaseLocationCombatPairingMixin` 采用精确等价的空间格网剪枝，`TimeoutTrackerMapAdvanceMixin` 已通过虚拟时钟惰性刷写消除每帧全量遍历。

## 一、星域空间与实体索引（5 个 Mixin）

### 1.1 空间格网交战配对（`BaseLocationCombatPairingMixin`）

- **目标**：`BaseLocation.advance`。
- **核心类**：`CombatPairingGridHelper`，受配置项 `campaign.combatPairing`（默认 `true`，实时生效）控制。
- **机制**：
  - 将星系内可交战舰队按覆盖原版交战距离上限的 `cellSize` 投进二维哈希格网。
  - 为每支舰队收集同格与 3x3 邻格中下标更大的候选舰队，同时额外保留「实时战斗状态相异」的远距配对（因为战斗接力不受常规交战距离限制）。
  - 每次 `examine(i, j)` 返回后立即回查双方的实时 `isInBattle` 状态；若外层舰队中途加入战斗，则把剩余非战斗舰队补入候选列表并排序，确保严格按原版下标升序枚举，不遗漏也不改变交战触发时机。

### 1.2 实体 ID 冲突栈索引与同步（`BaseLocationOptMixin`、`BaseLocationTokenOptMixin`、`CampaignEngineOptMixin`）

- **核心类**：`EntityIdIndex`、`BaseLocationIndexBridge`、`CampaignEngineIndexBridge`、`CampaignFrameClock`。
- **机制**：
  - 原版按 ID 查找实体支持大小写不敏感，缓存失效时会回退全量遍历。`EntityIdIndex` 同时维护精确匹配 `exact` 与小写折叠 `lower` 两张 `BucketMap`，同 ID 出现多个实体时以冲突栈（`primary` + `overflow` 列表）保存历史记录，移除栈顶实体后自动恢复前一个有效实体；非受管类型保留在 `unmanaged` 集合中补扫。
  - 实体调用 `setId` 重命名时（由 `BaseCampaignEntityOptMixin` 与 `BaseLocationTokenOptMixin` 拦截），同步更新所属 `BaseLocation` 的 `EntityIdIndex`、原版 `idToEntity` 精确表以及 `CampaignEngine` 全局索引。
  - `CampaignEngineOptMixin` 在 `objectAdded`、`objectRemoved`、`removeStarSystem`、`rebuildIDToEntityMap` 与 `readdChangeListeners` 处维护全星域索引同步；同时在 `reportBattleOccurred` 前拷贝舰队事件监听器快照防止回调修改列表引发并发修改异常，并在 `advance` 与 `readResolve` 驱动 `CampaignFrameClock` 帧号（读档后推进 1024 帧使所有短帧缓存立即失效）。

### 1.3 标签倒排索引（`BaseLocationOptMixin`、`BaseCampaignEntityOptMixin`）

- **核心类**：`LocationTagIndex`、`IndexedEntityTagBridge`。
- **机制**：
  - `BaseLocationOptMixin` 覆写 `getEntitiesWithTag`，懒初始化 `LocationTagIndex` 将星系实体按标签分桶为 `Map<String, LinkedHashSet<T>>`，查询直接返回桶内实体并补扫未实现桥接接口的少数非受管实体。
  - `BaseCampaignEntityOptMixin` 拦截 `addTag`、`removeTag`、`clearTags`、`setContainingLocation` 与 `getTags`：底层字段仍保持原版 `HashSet<String>` 供 XStream 原样存档，`getTags()` 返回瞬态包装视图 `LocationTagIndex.TagSetView`，外部直接操作集合增删标签时同步更新所属星系的倒排索引。
  - `BaseCampaignEntityOptMixin` 同时对无传感器特征、非舰队且无活跃指示器的静态实体跳过无意义的 `SensorContactIndicatorManager.advance`，并对行星条件市场的 `market.advance` 接入帧合并节流。

## 二、舰队缓存、同步保护与战术 AI（12 个 Mixin）

### 2.1 舰队强度/统计缓存与 `FleetDataSyncGuard`

- **`FleetDataOptMixin` + `FleetDataSyncGuard`**：
  - 在全部成员增删、排序、清空、`syncIfNeeded`、`readResolve` 与 `clone` 路径递增 `transient` 成员版本号 `membershipVersion`（`FleetMembershipVersionBridge`），供上游缓存 O(1) 判断舰队编制是否变化。
  - `FleetDataSyncGuard` 拦截 `syncIfNeeded()` 中对 `forceNoSync` 的写入，记录写入线程、时间戳与调用栈；当非嵌套调用在超过 2 秒宽限期后仍发现 `forceNoSync == true`（说明前一次同步被第三方异常打断导致同步永久卡死），自动重置 `forceNoSync = false` 并打印原始写入栈以恢复舰队同步。
- **`CampaignFleetOptMixin`**：
  - 缓存自身战力与低 CR 战力统计（12 帧窗口 + `membershipVersion` 校验）以及 `updateCounts` 的基础探测轮廓与实力计算，在编制、玩家归属与传感器签名未变时跳过重复扫描。
  - 在 `CampaignFleet.advance` 中将 `variant.getAllMods()` 重定向至 `HullVariantCampaignModsBridge.ssoptimizer$getCampaignAdvanceMods()`，只遍历实际覆写了战役推进钩子的 hullmod，跳过大量空实现。
- **`HullVariantSpecCacheMixin`、`DModManagerCacheMixin`、`CharacterStatsEffectsCacheMixin`**：
  - `HullVariantSpecCacheMixin` 缓存变体的有效战役推进 hullmod 列表、D-Mod 数量，以及供大地图渲染复用的武器槽位解析结果 `ResolvedCampaignWeaponSlot[]`。
  - `DModManagerCacheMixin` 复用 `HullVariantSpec` 上的 D-Mod 计数缓存，避免每次调用反复遍历全部船插规格。
  - `CharacterStatsEffectsCacheMixin` 缓存人物技能对舰队/战机/单舰的效果列表，在 `setSkillLevel`、`readResolve` 与 `clone` 时失效。
- **`CampaignFleetViewTravelSpeedMixin` & `CampaignFleetMemberViewTravelSpeedMixin`**：
  - 在 `CampaignFleetView.advance` 作用域内为本帧缓存一次 `fleet.getTravelSpeed()`，供舰队内所有成员视图（包括尾迹发射计算）共享，消除每船重复求速。

### 2.2 战术模块邻近快照、可见性预筛选与敌对记忆位掩码

- **`TacticalModuleOptMixin` + `TacticalNearbySnapshot` + `TacticalRangeCull` + `TacticalVisibilityPrefilter`**：
  - 每次 `TacticalModule.advance` 在 `ThreadLocal<TacticalNearbySnapshot>` 中建立当前星系的邻近舰队扁平数组快照（坐标、半径、FP、是否玩家阵营与惰性解析的阵营关系），供 `hasEnoughStuffAround` 等高频查询复用，避免反复扫描与重复计算距离平方。
  - 在读取他舰 `getFleetPoints()` 前由 `TacticalRangeCull` 按星系最大传感器距离与目标额外探测距离先做无语义偏差的超距剔除。
  - 当开启实验性开关 `campaign.tacticalPrefilter`（默认 `false`，实时生效）时，`TacticalVisibilityPrefilter` 在 `getList(CampaignFleet.class)` 阶段提前过滤确定不可见的远距目标（玩家舰队在全局传感器关闭时自动放行）。
  - 复用 `CampaignFleetCacheBridge` 战力缓存与 `TimeoutTrackerMap` 遭遇选项缓存，加速 `pickEncounterOption` 与 `isHostileTo`。
- **`MemoryHostilityFlagsMixin` + `MemoryHostilityFlags`**：
  - 在 `Memory` 的 `set`、`clear` 与 `readResolve` 处维护整型位掩码，追踪 `$cfai_makeNonHostile_*`、`$cfai_makeHostile_*` 与 `$cfai_makeHostileToAllTradeFleets` 三类敌对覆盖键是否存在，并缓存按阵营 ID 拼接的键名。当对应位为 0 时，`isHostileTo` 无需拼接字符串和查询哈希表即可直接短路。

### 2.3 无锁阵营关系矩阵、虚拟时钟与监听器同步

- **`FactionManagerOptMixin` + `FactionRelationIndex`**：
  - 缓存玩家阵营引用、`getFaction` 与 `getAllFactions` 结果，并用 `FactionRelationIndex` 维护无锁读、加锁写的二维阵营关系矩阵。读路径通过 `volatile IdTable` 开放定址表把阵营 ID 映射到整型下标，再以 `VarHandle.getAcquire` 读取二维数组槽位；写路径先 `setRelease` 写入矩阵单元（对称关系同时写双向），再 `volatile` 发布新 `IdTable`，在战役与战斗并行读取时无锁且无字符串拼接分配。
- **`TimeoutTrackerMapAdvanceMixin` + `TimeoutTrackerClockOps`**：
  - 为 `TimeoutTrackerMap` 增加 `transient double ssoptimizer$clock` 虚拟时钟。常规正向 `advance(amount)` 只递增时钟，累计达到 `SWEEP_INTERVAL`（`0.5` 秒）时才批量扣减并清理过期项；`contains`、`getItem`、`getRemaining`、`set`、`add` 均相对虚拟时钟实时换算剩余时间并按需移除过期条目。
  - 收到负向 `amount` 时立即刷写并禁止已过期条目复活；`writeReplace()` 在序列化前将未刷写的时钟差额写回全部条目的 `remaining` 字段，保持存档格式完全兼容原版。
- **`ListenerManagerSyncMixin`**：
  - 为 `ListenerManager` 的读写与监听器快照拷贝统一加上实例监视器锁，消除多路径遍历与增删监听器时的竞态。

## 三、经济与市场推进（6 个 Mixin）

- **`EconomyOptMixin` + `MarketOptMixin` + `MarketAdvanceThrottleHelper`**：
  - 市场推进受 `campaign.marketAdvanceInterval`（默认 `2`，范围 `1..8`，实时生效）控制。新市场首次调用立即推进，其后累计间隔帧的 `amount` 并在第 `interval` 帧以合并后的总秒数执行真实推进；设为 `1` 时恢复原版逐帧推进。
  - `MarketOptMixin` 在 `Market.advance` 中用脏标记维护活跃市场条件数组快照（仅保留实际覆写了 `advance` 的条件插件）与产业数组快照，在 `addCondition`、`addIndustry`、`readResolve`、`clone` 时刷新，同时结合 `TempModsProbeBridge`（`MutableStatWithTempModsProbeMixin`）跳过不含临时修正的 `power` 推进。
- **`MarketActiveCommodityTracker` + `CommodityOnMarketMixin`**：
  - `MarketOptMixin` 通过 `MarketActiveCommodityTracker` 仅推进当前存在活跃临时修正或脏状态的商品，避免每帧扫描市场全部商品。
  - `CommodityOnMarketMixin` 与 `CommodityEventModRefreshHelper` 将 `addTradeMod*` 触发的立即 `reapplyEventMod` 改为置脏，在 `getAvailable` / `getAvailableStat` 读取前按需刷新；当组合贸易修正与现有 `eMod` 均为空时直接跳过无效果刷新，并对比 4 个版本戳避免重复重算。
- **`BaseIndustryOptMixin` + `IndustryCommoditySnapshotCache`**：
  - 市场 `memory` 为空时短路 `isDisrupted()`；对 `getAllDemand()` 与 `getAllSupply()` 缓存正值商品列表快照，在 `demand`/`supply` 变更或插入新键时置脏。
- **`ReachEconomyLocationCacheMixin`**：
  - 原版 `Economy.advance` 每帧无条件将 `ReachEconomy.locationCacheNeedsUpdate` 置为 `true`。现在 `EconomyOptMixin` 将其重定向至 `ssoptimizer$markLocationDirtyIfDynamicMoved()`：`ReachEconomyLocationCacheMixin` 在每次重建位置映射表后记录所有非行星主实体（可能动态移动）的市场及其所在星系快照，后续仅当动态市场真正更换星系，或 `Market.setPrimaryEntity` 变更时才置脏重建。

## 四、战役界面辅助（2 个 Mixin）

- **`PositionImplMixin` + `PositionSortHelper`**：追踪 UI 节点父子增删与基准变更，通过脏标记跳过未发生层级变化时的重复子节点排序。
- **`LogisticsResourceRowAlignmentMixin`**：修正舰队后勤资源行在 TTF 动态字体下 4 位与 5 位数字宽度的右对齐锚点。

## 五、战役渲染联动与历史审计存证

- **引擎光晕与尾迹渲染（原 B1/B2）**：
  - `CampaignContrailBatchHelper` 已通过 `CampaignArrayDraw` 直接编码为 Flare2D `CommandSegment` 提交，不再存在旧 RT 桥接的 `BufferSnapshotPoolImpl` 深拷贝税；同时实现了热路径批量直写与老化段简化。
  - `CampaignContrailAdvanceHelper` 已在单遍遍历中内联全老化稳态点短路，并复用静态 `REMOVALS` 列表；视口外 3000 单位的尾迹发射停发、4 帧步幅推进节流与跳过渲染由 `CampaignFleetViewMixin` 与 `CampaignContrailFrame` 协同完成（配置项 `render.contrailLod` 与 `render.contrailMaxPoints`）。
- **全局战役 hullmod 列表缓存（原 B3，审计存证）**：
  - `SpecStore.getCampaignHullMods()` 在原版已是懒初始化静态缓存，且原版 `PhaseField.advanceInCampaign` 依赖每帧检查 `$justToggledTransponder` 记忆标记，不可跳过；因此未修改 `SpecStore` 自身，改为在 `CampaignFleetOptMixin` + `HullVariantSpecCacheMixin` 按船体变体缓存实际具有战役推进实现的 hullmod 子集。

## 六、25 个 Mixin 全量索引

| 分类 | Mixin 类名 | 主要职责 |
|---|---|---|
| 空间与索引 | `BaseLocationCombatPairingMixin` | 空间格网交战配对剪枝（保留战斗接力） |
| 空间与索引 | `BaseLocationOptMixin` | 星系实体 ID 冲突栈索引、标签倒排索引 |
| 空间与索引 | `BaseLocationTokenOptMixin` | `LocationToken.setId` 重命名索引同步 |
| 空间与索引 | `CampaignEngineOptMixin` | 全星域实体 ID 索引、帧时钟、战斗事件监听器快照 |
| 空间与索引 | `BaseCampaignEntityOptMixin` | 实体标签视图与重命名同步、静态接触指示器剪枝、行星市场节流 |
| 舰队与战术 | `CampaignFleetOptMixin` | 战力/轮廓缓存、按变体筛选有效战役 hullmod |
| 舰队与战术 | `FleetDataOptMixin` | 成员版本号维护与 `FleetDataSyncGuard` 卡死自愈 |
| 舰队与战术 | `HullVariantSpecCacheMixin` | 变体战役 hullmod、D-Mod 计数与大地图武器槽位缓存 |
| 舰队与战术 | `DModManagerCacheMixin` | 复用变体 D-Mod 计数缓存 |
| 舰队与战术 | `CharacterStatsEffectsCacheMixin` | 人物技能效果列表缓存 |
| 舰队与战术 | `CampaignFleetViewTravelSpeedMixin` | 单帧舰队行进速度缓存作用域 |
| 舰队与战术 | `CampaignFleetMemberViewTravelSpeedMixin` | 成员视图复用舰队单帧行进速度 |
| 舰队与战术 | `TacticalModuleOptMixin` | 邻近舰队快照、超距剔除、可选可见性预筛选与遭遇缓存 |
| 舰队与战术 | `MemoryHostilityFlagsMixin` | 敌对覆写记忆键位掩码快速短路 |
| 舰队与战术 | `FactionManagerOptMixin` | 阵营查询缓存与 `FactionRelationIndex` 无锁关系矩阵 |
| 舰队与战术 | `TimeoutTrackerMapAdvanceMixin` | 虚拟时钟惰性刷写与序列化兼容 |
| 舰队与战术 | `ListenerManagerSyncMixin` | 监听器列表读写与快照拷贝加锁 |
| 经济与市场 | `EconomyOptMixin` | 市场帧合并推进入口与 `ReachEconomy` 按需置脏 |
| 经济与市场 | `MarketOptMixin` | 市场推进优化、条件/产业快照、活跃商品追踪 |
| 经济与市场 | `CommodityOnMarketMixin` | 贸易事件修正延迟刷新与无变化短路 |
| 经济与市场 | `BaseIndustryOptMixin` | 空记忆中断短路与供需正值列表缓存 |
| 经济与市场 | `MutableStatWithTempModsProbeMixin` | 探测临时修正表是否非空供市场跳过空推进 |
| 经济与市场 | `ReachEconomyLocationCacheMixin` | 动态非行星市场星系快照与按需置脏 |
| 战役界面 | `PositionImplMixin` | UI 子节点排序脏标记剪枝 |
| 战役界面 | `LogisticsResourceRowAlignmentMixin` | 舰队后勤资源行 TTF 数值右对齐修正 |

## 七、相关配置项（`SsoConfigSchema`）

| 配置键 | 默认值 | 生效方式 | 作用 |
|---|---|---|---|
| `campaign.combatPairing` | `true` | 实时生效 | 启用星系舰队两两交战检测的空间格网剪枝 |
| `campaign.tacticalPrefilter` | `false` | 实时生效 | 启用 `TacticalModule` 扫描前的传感器距离粗筛（实验性） |
| `campaign.marketAdvanceInterval` | `2` | 实时生效 | 市场经济推进的合并帧间隔（1 为原版每帧推进，范围 1..8） |
| `render.contrailLod` | `true` | 实时生效 | 启用星系尾迹与远距舰队视图的视距分级节流 |
| `render.contrailMaxPoints` | `256` | 实时生效 | 限制单条星系舰队尾迹保留的最大点数（范围 64..1024） |
