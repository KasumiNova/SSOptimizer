# 存读档优化现状与 DetailedCombatResults 历史记录

> **升级或卸载前，请备份含战报的完整存档槽。** 早期 SSOptimizer 曾以 Zstandard 写入 DetailedCombatResults（DCR）战报。当前版本已彻底移除所有针对 DCR 的特化补丁，不再替换 DCR 的压缩实现，也不会自动转换已有战报。未使用旧补丁的 DCR 无法读取早期 Zstd 战报数据，可能在读档时判为损坏并清空战报历史。需要保留战报时，请先在仍能读取这些数据的旧环境中核验备份，再用另一份副本尝试升级。离线恢复工具只转换手动提取的单个字段，输出保存到新文件。操作步骤见[旧版压缩字段恢复指南](../history/compressed-field-recovery.md)。

## 一、当前 `sso-save` 通用存读档架构

根据 SSOptimizer 的统一模组原则，所有模组（包括 DCR）共用同一套通用的 XStream 与 XML 存读档优化链，仓库中不再存在任何按第三方模组包名或类名触发的特化分支。当前 `modules/features/sso-save` 模块包含以下核心能力：

### 1.1 轻量 UTF-8 XML 读写器与异步写入

- **Mixin**：`SaveXmlDriverMixin`（由 `save.queuedXmlWriter` 控制，默认 `true`，实时生效）。
- **`FastUtf8XmlWriter`**：直接把 XML 标签、属性与文本编码进 64 KiB UTF-8 字节块（配合 `XmlUtf8NameCache` 缓存编码后的标签与属性前缀），通过 JCTools `SpscArrayQueue` 交给后台守护线程 `ssoptimizer-xml-writer` 异步写入底层 `OutputStream`，同时按操作计数周期提示主线程刷新存档进度弹窗。遵循 StAX 语义，`close()` 只刷写并停止后台线程，不关闭底层流。
- **`FastUtf8XmlReader`**：直接解析 UTF-8 字节流的轻量 XML `Pull Reader`，跳过 Xerces StAX、命名空间栈与 `InputStreamReader`，内置 `XmlNameInterner` 复用常见标签名并支持内联数值解析。

### 1.2 XStream 读写计划缓存与 `VarHandle` / `MethodHandle` 访问

- **计划缓存**：`XStreamReflectionConverterMixin` 结合 `XStreamMarshalPlan`、`XStreamUnmarshalPlan` 与 `XStreamClassUnmarshalPlan`，按类预计算待序列化的属性项（`AttrEntry`）、子元素项（`ElemEntry`）、隐式集合映射、默认转换器与叶子快速通道状态（`PrimitiveFieldCodec`），缓存随 XStream `flushCache` 整体失效。
- **字段与回调句柄**：
  - `XStreamFieldAccessHelper` 借助 `MethodHandles.privateLookupIn` 为未命名模块字段解析并缓存 `VarHandle`（`XStreamFieldsMixin`），避免热点字段反复走反射 `Field.get/set`。
  - `XStreamSerializationMembersMixin` 使用 `MethodHandle`（`invokeExact`）缓存并调用各类上的 `readResolve()` 与 `writeReplace()`，大幅降低反序列化回调反射开销。
- **XStream 基础设施加速**：配套 `XStreamCachingMapperMixin`、`XStreamDefaultConverterLookupMixin`（带版本号 `ConverterLookupVersioned`）、`XStreamFieldAliasingMapperMixin`、`XStreamFieldDictionaryMixin`、`XStreamMemberStoreMixin`、`XStreamObjectIdDictionaryMixin`、`XStreamPathTrackerMixin` 与 `XStreamStringConverterMixin`，消除大量重复字符串查找、字典构造与路径拼接。

### 1.3 36 进制引用 ID 与 `FastIdLookupTable`

- **Mixin**：`XStreamReferenceByIdMarshallerMixin`、`XStreamReferenceByIdUnmarshallerMixin`、`XStreamSequenceGeneratorAccessor`。
- **核心类**：`XStreamReferenceIdHelper`、`FastIdLookupTable`、`FastReferenceByIdState`。
- **机制**：
  - 写入侧将标准 `SequenceGenerator` 生成的非负整型引用序号直接编码为 36 进制小写 ASCII（支持直接写字节数组与后台按 65536 块大小自适应预热缓存），缩短 XML `id`/`reference` 属性文本并减少字符串分配。
  - 读取侧通过 `FastIdLookupTable` 将 1 到 6 位无前导零的小写 36 进制串（同时覆盖全部原版十进制与 SSO 36 进制序号）无碰撞双射为非负整型：连续密集序号直接存进扁平 `Object[]` 数组 O(1) 存取（上限 2,097,152），稀疏整型存进 `Int2ObjectOpenHashMap`，非标准字符串才使用 `HashMap`。

### 1.4 读档期业务协同与安全守卫

- **`CharacterStats.readResolve()` 合并刷新（`CharacterStatsReadResolveBatchMixin`）**：在 `CharacterStats.readResolve()` 入口将 `skipRefresh` 置为 `true`，屏蔽恢复技能等级与属性过程中的逐项重复刷新，在方法返回前重置标志并一次性调用 `refreshCharacterStatsEffects()`。
- **读档窗口引用解析守卫（`MemoryRefResolveGuard` + `MemoryRefResolveGuardMixin` + `CampaignGameManagerMixin`）**：读档反序列化期间，新的 `CampaignEngine` 尚未安装，`Memory` 内部引用解析若在旧引擎上查不到实体会误删键。守卫在读档开始时开启保护窗口，拦截并暂存受影响的 `Memory`，待新引擎安装完成（`onEngineInstalled`）后统一重放引用解析。
- **存档进度弹窗与流控**：`CampaignSaveProgressDialogMixin`、`CampaignSaveProgressInputStreamMixin`、`CampaignSaveProgressOutputStreamMixin` 配合 `SaveProgressOverlayCoordinator`，受 `save.progressFps`（默认 `0` 跟随游戏帧率，范围 `0..240`）控制重绘频率，并记录 `UnmarshalPhaseTimer` 与 `ModPluginLoadTimer` 阶段耗时。

### 1.5 地形瓦片压缩与 `obf` 原版兼容边界

- **Mixin**：`BaseTiledTerrainMixin`、`HyperspaceAutomatonMixin`。
- **核心类**：`TerrainTileCompressionHelper`（受 `save.terrainZstd` 控制，默认 `true`，实时生效）。
- **兼容策略**：
  - 读路径同时识别带 `SSOZ1:` 前缀的 Zstd 数据与原版 Deflate 分块 Base64 数据。
  - 写路径在 `obf` 发行命名空间（`-Dssoptimizer.standalone.namespace=obf`）或关闭 `save.terrainZstd` 时，**强制写出原版 Deflate 分块格式**，确保正式环境生成的存档无需 SSOptimizer 也能被原版游戏正常加载；仅在 `dev` 开发环境下启用 `SSOZ1:` Zstd 编码加速存读档。同时提供 `toLegacyDeflateFormat` 供 `saveBench` 离线回译。

### 当前配置项（`SsoConfigSchema`）

| 配置键 | 默认值 | 生效方式 | 作用 |
|---|---|---|---|
| `save.queuedXmlWriter` | `true` | 实时生效 | 启用 `FastUtf8XmlWriter` 异步 XML 写出与 `FastUtf8XmlReader` 快速解析 |
| `save.terrainZstd` | `true` | 实时生效 | 在 `dev` 模式下使用 Zstd 压缩地形瓦片（`obf` 模式自动强制原版 Deflate） |
| `save.progressFps` | `0` | 实时生效 | 限制存读档进度界面最高重绘帧率；0 表示跟随游戏设置 |

---

## 二、历史脉络：早期 DetailedCombatResults 5.4.2 读档优化（已移除）

以下内容作为历史技术档案保留，记录早期版本曾对 DetailedCombatResults 5.4.2 的 `onGameLoad` 做过的专项分析与实现。**下列 `modopt.dcr.*`、`mixin.modopt.dcr.*`、`Dcr*Test` 以及系统属性 `-Dssoptimizer.disable.dcr` 均已从当前仓库彻底移除**（主游戏后续版本 DCR 5.4.5 自身也已改为整批保存 `saveCombatResults(List)`）。

### 历史性能根因

早期 JProfiler 调用树采样（`.references/热点_加载.xml`）显示：

| 节点 | 占比 / 耗时 |
|---|---|
| `DetailedCombatResultsModPlugin.onGameLoad(Z)V` | 48.8% / 16,992 ms |
| 聚合循环内 N 次 `SerializationManager.saveCombatResult` | 46.8% / 16,295 ms |
| 其中 `compress` 的 `Deflater.deflate`（级别 9） | 25.8% / 8,973 ms |
| 其中 `XStream.toXML` | 19.6% / 6,820 ms |

旧版 DCR 5.4.2 的 `onGameLoad(Z)V` 在 `clearSavedData()` 后遍历裁剪列表，逐条调用 `saveCombatResult`。该方法每次都会把整份战报列表重新排序、执行 `XStream.toXML` 并以 9 级 `Deflater` 压缩写回，导致第 k 次循环处理 k 条记录，总工作量为 N(N+1)/2，即 O(N²)。

### 已移除的旧版组件

- `modopt.dcr.DcrBatchCompatibility`：织入前通过 Mixin 字节码接口识别 `onGameLoad(Z)V` 调用的是旧版逐条保存 `saveCombatResult(CombatResult)` 还是新版整批保存 `saveCombatResults(List)`，避免对 5.4.5+ 误织入。
- `modopt.dcr.DcrBatchSaveWindow` 与 `mixin.modopt.dcr.DcrOnGameLoadBatchMixin`、`DcrSerializationManagerBatchMixin`（历史 L1）：重定向 `List.iterator()` 开启批量保存窗口，在窗口内除最后一次外仅追加并排序缓存列表、跳过中间的 `toXML` 与写入，最后一次沿用原方法完整序列化与异常处理路径，消除 O(N²) 重复写入且不改变磁盘格式。
- `modopt.dcr.DcrCompressionHelper` 与 `mixin.modopt.dcr.DcrCompressionUtilMixin`（历史 L2）：以 `@Overwrite` 替换 `CompressionUtil.compress/decompress`，写入标准 Zstandard 帧（魔数 `28 B5 2F FD`），读取时按前 4 字节兼容旧 Deflate 流。因改动第三方模组持久化格式会带来卸载兼容风险，该方案已废弃移除，历史受影响存档请参照[旧版压缩字段恢复指南](../history/compressed-field-recovery.md)处理。
- 历史 L3（改为追加式或分片战报存储）：涉及 DCR 数据模型改造，从未实施。
- 已移除的历史测试：`DcrBatchCompatibilityTest`、`DcrBatchSaveWindowTest`、`DcrCompressionHelperTest`。旧系统属性 `-Dssoptimizer.disable.dcr` 当前版本不再读取。
