# SSOptimizer 项目规范

## 模块地图（Gradle 多模块）

目录按四层职责组织：`modules/api/`、`modules/common/`、`modules/features/`、`modules/platform/`，另含自维护构建插件 `build-logic/` 与离线工具 `tools/`。

- `:modules:api:sso-api`：对外最小接口层，包含 `api.automation`（`FrameCaptureHook`、`SavePhaseTelemetry`）、`api.debug`（`DebugScript`、`DebugContext`）、`api.mod`（`SsoModInitializer`、`SsoModContext` 等）、`api.render`（`RenderThreadExecutor`）、`api.geometry`（`PolygonTriangulator`）与 `api.symbol`（`RuntimeSymbolTranslator`），零实现、零第三方依赖。
- `:modules:common:sso-util`：纯 Java 25 零游戏依赖工具库（SHA-256 摘要、原子写文件、位运算、快速数学、数据结构、耳切三角化、虚拟线程、缓冲池、JSON 预处理、`JvmMemberNames`、`ResourcePaths`、`GameVersionReader`），供功能模块与启动/重映射链共同复用。
- `:modules:common:stride`：纯 Java 25 零依赖高性能帧内调度库（`github.kasuminova.stride`，`JobScheduler` / `StrideSchedulerImpl`），基于 128 字节缓存行隔离、零分配环形槽位、批尾汇总扣减、引导区间切分、64 位休眠位图树状级联唤醒与自适应等待。
- `:modules:common:flare2d`：零游戏依赖的通用 2D OpenGL 渲染底座（`github.kasuminova.flare2d`，独立打包为 `ssoptimizer/lib/flare2d-<version>.jar`），提供双域状态跟踪器（含模板与颜色掩码追踪）、声明式管线、共享持久化环形流缓冲、共享静态 Quad EBO、托管 2D 纹理与离屏颜色附件、三级回放后端（Tier 1 现代 GL 3.3+、Tier 2A 标准 2D VBO+EBO 兼容加速、Tier 2B GL 2.1 无 VAO 自定义着色器）、命令编码器与跨 `CommandSegment` 顺序回放合批能力，以及 `OrderedSlotBatch` / `CommandEncoderPool` / `FrozenFramePlan` 并行编排原语。
- `:modules:common:flare2d-glbridge`：零游戏类与零 SSO 核心依赖的通用 LWJGL 渲染线程分离与兼容桥层（`github.kasuminova.flare2d.bridge.opengl`，独立打包为 `ssoptimizer/lib/flare2d-glbridge-<version>.jar`，含构建期生成 LWJGL 镜像 `mirror/`、渲染队列与复合命令段调度、`SimulatedGlState` 状态仿真、异步句柄预取池、`VertexStream` 兼容层、`SpriteBatchBridge`、`GlBridgeRuntime` 运行期钩子与原生同步库 `native-render`）。
- `:modules:common:sso-core`：共享运行时基础设施：ASM/Mixin 基座（`HybridWeaverTransformer`、`AsmCommonSuperClassResolver`、`AbstractSsoMixinConfigPlugin`）、`ServiceRegistry`、统一配置与日志降噪、`NativeRuntime` / `GameLoadingState`、`SharedFrameWorkers`。
- `:modules:features:*`（9 个功能优化模块，各自维护独立 `mixins.ssoptimizer.<module>.json`）：
  - `sso-render`（纯 Starsector 游戏渲染优化：图集、战役/战斗尾迹、引擎尾焰、粒子、条带、护盾、贴花、雷达与船体遮罩；全面通过 Flare2D 与 `BridgeSupport` 渲染，禁止直接引用 `org.lwjgl.opengl.*` 或调用 `flare2d.bridge.opengl.mirror.*`，由 `auditGlCalls` 硬门禁校验，禁止存放泛用型渲染框架）
  - `sso-campaign`（战役大地图、舰队缓存、经济与市场推进优化）
  - `sso-combat`（战斗并行 AI、自动开火、碰撞网格 BVH、NaN 防护、战斗容器）
  - `sso-loading`（纹理压缩与缓存、驻留与懒加载、解码与并行预加载、资源索引、Spec/脚本/音频并行加载）
  - `sso-font`（TTF 动态字形图集与文本排版）
  - `sso-ime`（Linux XIM / Windows IMM 输入法）
  - `sso-save`（XStream 存读档优化、XML 异步写、地形瓦片压缩）
  - `sso-automation`（自动化启动、存档循环、帧捕获、基准测试）
  - `sso-debug`（localhost HTTP RPC、动态脚本编译执行、L2 hotswap 与 dev 热重载类变换，默认关闭，`-Dssoptimizer.debug.enabled=true` 启用）
- `:modules:platform:*`（Standalone 装配、宿主、启动器与重映射链）：
  - `sso-app`（聚合打包、启动装配 `SharedBootstrap`、生成 `META-INF/ssoptimizer-mixins.list`）
  - `sso-remap`（`dev` 模式分层缓存重映射与反射符号索引）
  - `sso-obf`（`obf` 模式非法 JVM 标识符规范化）
  - `sso-host-standalone`（Standalone 宿主 Tweaker）
  - `sso-standalone`（Standalone 独立启动器进程）
- 原生库子模块：各 C++ 支持模块下设 `native/`（或 `native-texcompress/`）子模块（`native-render`、`native-loading`、`native-texcompress`、`native-font`、`native-ime`），产物 `libssoptimizer_<module>.so` / `ssoptimizer_<module>.dll`，JNI 生成头统一输出到根级 `native-headers/generated/`。

## Profiler 性能分析

分析 Starsector 或 SSO 的 JFR、定位慢帧和线程等待、核对模组开销或比较性能回归时，先读 [workflow-ssoptimizer-profiler](.agent/skills/workflow-ssoptimizer-profiler/SKILL.md)。使用 `tools/profile` 的 CLI、`query` 或 MCP stdio 时按 [调用规范](.agent/skills/workflow-ssoptimizer-profiler/reference/invocation.md) 选择参数和验证结果。

## 模块依赖规则

1. 允许严格单向分层依赖（严禁环路）：
   - `sso-util` / `stride` / `sso-api` -> `sso-core` -> `sso-combat` -> `sso-campaign` -> `sso-render` -> `sso-loading` -> `sso-app`；
   - `flare2d` 依赖 `stride` 与 `sso-util`，`flare2d-glbridge` 经 `api` 引入 `flare2d` 并仅依赖 `sso-util`，向 `sso-render`、`sso-font`、`sso-save`、`sso-loading` 提供统一渲染线程分离与命令桥接能力（`sso-font` 与 `sso-save` 不再依赖 `sso-render`）；
   - `sso-ime`、`sso-automation`、`sso-debug` 仅依赖 `sso-core` / `sso-api`；
   - `sso-app` 作为装配模块依赖全部功能模块。
2. 确需反转依赖的边界（如 `sso-render` 回调 `sso-automation`）经 `:modules:api:sso-api` 定义接口，由 `SharedBootstrap.registerModuleServices()` 注册进 `ServiceRegistry`，调用方经 `ServiceRegistry.require/getOrNull` 解析并在 javadoc 写明缺省语义。
3. native 库按模块拆分加载：渲染同步库 `render` 由 `flare2d-glbridge` 内的 `GlBridgeNativeRuntime` 在系统类加载域加载，其余功能库经 `NativeRuntime.loadModule("<module>")` 懒加载。

## 字节码改写：Mixin 优先，ASM 辅助

1. 对游戏类的行为改写（方法调用重定向、字段访问重定向、方法头/尾注入、Accessor）**必须使用 Mixin**，注册进所属模块的 `src/main/resources/mixins.ssoptimizer.<module>.json`（由 `sso-app` 构建期自动汇总至 `META-INF/ssoptimizer-mixins.list` 供 `StandaloneTweaker` 加载）。
2. 仅当 Mixin 在技术上不可实现时才允许使用 ASM 处理器（`asm/` 包 + `HybridWeaverTransformer`），且须在处理器 javadoc 中写明原因（如跨指令上下文匹配或全局类改写）。
3. 禁止为同一目标同时注册 Mixin 与 ASM 处理器造成重复改写。
4. 执行顺序：ASM transformer（`HybridWeaverTransformer`、`RenderThreadRedirectTransformer`）先于 Mixin。渲染线程分离为项目常驻基础能力，Mixin 看到的游戏 GL 调用已被改写为 `github/kasuminova/flare2d/bridge/opengl/mirror/GL11` 等桥接调用；不再维护 Direct 双轨变体或平行固定管线回退，硬件能力与 Windows Intel 兼容保护由 Flare2D 三级回放后端统一处理。
5. 功能开关：ASM 处理器在 `SharedBootstrap` 注册时读取，Mixin 在各模块 `AbstractSsoMixinConfigPlugin` 子类织入期读取。
6. ASM 处理器严禁手写大段业务字节码：构造 `ClassWriter` 必须复用 `AsmCommonSuperClassResolver.newClassWriter(...)`；凡可表达为 Java 的业务逻辑应下沉至纯 Java 静态辅助类，ASM 仅保留最小必要的字段改写与静态委托桩。
7. 面向同一游戏目标类的多个小型 Mixin 与微型 Bridge 接口应按目标类合理归并，禁止为每个局部改动拆出 10~20 行的碎片文件或纯单行转发门面类。

## 类变换通道：禁止常规 javaagent 模式

1. **禁止以 javaagent（`java.lang.instrument` / `-javaagent:`）作为常规类加载的变换通道**。一切常规类加载变换必须走 Standalone 宿主的 RFB/LaunchWrapper transformer 链 + Mixin。
2. 所有模组必须遵循同一套加载、重映射、渲染与部署规则。禁止按第三方模组的 ID、版本、包名、私有类或方法、文件名、目录布局或字节码指纹选择行为。禁止修改第三方模组的配置、日志阈值或存储格式。允许使用真实第三方模组作为外部回归样本验证兼容与性能，但禁止据此编写特化分支。
3. 自建加载器的处理必须依据 JDK 类加载接口和定义域。保留原加载器、保护域与资源路径；只有定义域可访问所需依赖时才可改写。`Class.getName()` 及其方法引用必须保留 JVM 语义。兼容旧游戏符号时必须依据映射表和调用语义，禁止全局伪造类名。
4. **调试会话例外**：`sso-debug` 的 L2 hotswap（`HotswapSupport`）与 dev 调试热重载变换（`HotswapClassTransformer`）允许在调试会话中使用 `Instrumentation`，严格边界如下：
   - 仅限 `sso-debug` 模块，仅在显式开启 `-Dssoptimizer.debug.enabled=true` 或 `-Dssoptimizer.dev.hotswapTransform=true` 的调试会话中启用，正式发行包与默认运行态完全关闭；
   - `HotswapClassTransformer` 对常规类加载（`classBeingRedefined == null`）必须直接返回 `null`，严禁介入常规类加载，仅在 IDEA JDWP HotSwap 或 `redefineClasses` 传入已加载类的新字节码时重跑 `LaunchClassLoader` 的既有变换链，防止热重载绕过渲染线程分离或 ASM/Mixin；
   - 仅支持 HotSpot 方法体级重定义语义（不增删成员、不改签名），自 attach 经 `jdk.attach` 运行期完成，禁止要求用户添加 `-javaagent:` 启动参数。

## Mapping 与构建工具链

1. 公开 Git 仓库仅保留经 `:tools:mapping-subset` 自动投影生成的最小必要子集映射（`mappings/*-subset.tiny.gz`，如 `windows-rc8-subset.tiny.gz`、`windows-0985-rc10-subset.tiny.gz`），严禁将全量游戏映射提交进公开仓库；全量映射经私有 Git 仓库或 `-Pssoptimizer.mapping` / `-Pssoptimizer.privateMappingDir` 接入。
2. 全仓构建由自维护 `build-logic/` 与 `gradle/libs.versions.toml` 管理，禁止重新引入 `mavenLocal()` 快照或 `SectorDevGradle` / `Paragon` / `SourceSector` / `NanoForge` 硬编码依赖。

## 反熵增与单一事实源约束

1. **禁止提交构建期生成代码与全量扩展加载器**：
   - `flare2d-glbridge` 的 LWJGL Bridge 镜像类及 `META-INF/ssoptimizer-gl-mirrors.list` 统一由 `build-logic` 的 `GenerateGlBridgeTask` 在构建期生成到 `build/generated/`，禁止向 Git 提交 `src/generated/java` 或手改生成文件；需补充状态钩子时必须直接修改 `GenerateGlBridgeTask`。
   - `bridge/opengl/mirror/` 下的手写子类仅允许保留与生成父类 `*Gen` 存在行为差异的方法（状态簿记、流编码、特殊指针/缓冲映射），禁止保留与父类等价的单行转发覆写或空壳子类。
   - 原生 `glad.h` / `glad.cpp` 仅声明并加载 C++ 源码实际调用的 OpenGL 符号，禁止提交包含数百个无关扩展的全量生成物。
2. **核心基础能力单一事实源（禁止重复造轮子）**：
   - 非法 JVM 成员名判定与规范化统一调用 `sso-util` 的 `JvmMemberNames`；资源路径标准化统一调用 `ResourcePaths`；`Version.class` 读取统一调用 `GameVersionReader`；SHA-256、原子写、JSON 注释清理与耳切三角化分别复用 `Digests`、`AtomicFileWriter`、`JsonCommentStripper`、`EarClippingTriangulator`（SSOMod 通过 `sso-api` 的 `PolygonTriangulator` 获取）。
   - Tiny v2 映射读取、Display List 副作用追踪（`DisplayListEffectTracker`）、2D 客户端顶点数组提交（`ClientArrayScratch`）、GLSL 着色器编译链接与基本类型编解码（`PrimitiveFieldCodec`）等基础设施出现第二处复用需求时，必须复用或抽取共享类，禁止复制粘贴。
3. **旧管线与废弃代码必须当轮清除**：
   - 新实现替代旧管线后，必须在同一迭代内彻底删除旧类、旧 Mixin、旧着色器、旧配置项与死分支，禁止以「备用回退」名义保留整套平行旧管线；硬件能力不满足时直接放行游戏原版逻辑并记录单次告警日志。
   - 删除功能或修改切入点后，须同步清理 `GameClassNames`、`GameMemberNames`、`GameMixinSignatures` 中的零引用常量。
4. **测试归属与准入边界**：
   - 单元测试仅允许覆盖算法与结构解析逻辑，且必须放在所属子模块的 `src/test/` 下；禁止向 `sso-app/src/test/` 堆积跨模块测试，禁止编写 Mixin/ASM 织入锚点测试、GL 包装转发测试、业务编排或生命周期测试、配置魔法值测试、纯文档 `contains` 测试以及一次性 `jmh` 微基准。
5. **直接内存与堆外缓冲规范（由 `auditDirectBuffers` 硬门禁强制校验）**：
   - **纯 CPU 暂存与跨线程命令录制禁止使用堆外直接内存**：凡仅在 Java 侧拼装顶点、索引或命令字节并最终拷贝进 `StreamingRingBuffer`（或仅用于算法/测试）的缓冲区，一律使用堆内 `ByteBuffer.allocate(...)` 或复用 `byte[]`，禁止使用直接内存。
   - **禁止散落申请裸直接内存**：全仓生产代码禁止直接调用 `ByteBuffer.allocateDirect(...)`、`org.lwjgl.BufferUtils.create*Buffer(...)` 与 `org.lwjgl.system.MemoryUtil.memAlloc*/memAlignedAlloc*/memCalloc*/memRealloc*`，亦禁止绕过统一内存池私自创建 `java.lang.foreign.Arena`（仅 `DirectBufferPool` 与运行期原生分配桥接 `LwjglNativeBufferAllocator` 在白名单内；独立 SSOMod 通过 `flare2d` 的 `NativeDirectBuffers` 门面复用全局池）。
   - **OpenGL / JNI 边界统一经 `sso-util` 的 `DirectBufferPool` 申请并确定性释放**：
     - 短生命周期临时上传、截图、ID 查询等必须使用 `try (DirectBufferLease lease = DirectBufferPool.global().borrow(bytes))`，运行期经 `LwjglNativeBufferAllocator` 无会话原生分配与释放（避免 `Arena` 多态退化），超出池上限或可池化容量时在 `close()` 中立即归还原生内存给操作系统，禁止依赖 GC Cleaner；
     - 长生命周期且支持动态扩容的组件（如渲染线程暂存缓冲、顶点批缓冲）必须使用 `ResizableDirectBuffer`，扩容与销毁时自动释放旧原生块；
     - 进程级静态单例极小缓冲使用 `DirectBufferPool.allocatePermanent(bytes)`；
     - 仅在必须把裸 `ByteBuffer` 交出给无法执行 `close()` 的原版游戏 API 或跨模块只读冷路径回调时，允许使用 `DirectBufferPool.allocateGcManaged(bytes)`，严禁在每帧热路径调用。

## 代码风格与静态审查规范

1. **统一格式化（Spotless + `.editorconfig`）**：
   - 全仓 Java、Kotlin 与 `.gradle.kts` 统一由根插件 `sso.code-style`（Spotless `8.12.0`）校验，Java 使用 `config/codestyle/eclipse-java-formatter.xml`（Eclipse JDT 4.38、4 空格缩进、150 列行宽、非空类体起始与尾部各保留一个空行、连续字段按列对齐并在空行处断开、单行 Javadoc 自动展开与 `@param` 描述分组对齐、多行注解与 `record` 闭合括号独立成行、枚举常量每项一行、多行方法/构造器参数首参同行并与首参列对齐、`try-with-resources` 资源列表列对齐、保留多行调用括号位置），Kotlin 与 Gradle 脚本使用 `ktlint` 并遵循根目录 `.editorconfig`（`intellij_idea` 风格、非空类/接口/object 体起始与尾部各保留一个空行、`data class` 多属性每行一项、禁用函数按参数个数强制换行与多余末尾逗号）。
   - 对于刻意按矩阵或分组手工排版的多行 `record` 或参数表（如顶点 `(x, y, u, v)` 分组），可保持多行分组排版或在需要完全跳过自动重排的片段外包裹 `// @formatter:off` 与 `// @formatter:on`（Spotless、Eclipse JDT 与 IntelliJ IDEA 统一识别）。
   - 修改源码后必须执行 `./gradlew spotlessApply spotlessCheck` 确保排版一致，并已接入 `qualityGateLocal` 与 CI。
2. **超宽字段对齐拆分规范（`auditFieldAlignment`）**：
   - 连续字段声明启用列对齐并在空行处断开分组。`./gradlew auditFieldAlignment` 默认以失败模式运行（硬门禁，阈值 `>= 12` 空格；如需临时降级为仅告警可传入 `-Pssoptimizer.fieldAlignmentFail=false`）。触发失败时，开发者与 Agent 必须按字段职责或类型长度插入空行拆分对齐组，禁止关闭列对齐或靠手工删空格绕过。
   - 对于语义上确实属于同一组的连续同类型常量表，可在该字段组上方添加 `// sso-audit:ignore-field-alignment` 注释，或在类/字段组首个字段上标注 `@SuppressWarnings("sso:FieldAlignment")` 精确忽略。
3. **精简 Checkstyle 与编译期 Error Prone**：
   - 所有 Java 子模块自动启用 Checkstyle（`config/checkstyle/checkstyle.xml`，校验强制控制流花括号 `NeedBraces`、禁通配符 import、修饰符顺序、禁空 `catch` 块、`EqualsHashCode` 以及禁止引入非 JSpecify 空安全注解）与 Error Prone 编译期检查。
4. **空安全检查规范（JSpecify + NullAway）**：
   - **单一注解源**：全仓仅允许使用 `org.jspecify.annotations`（`@NullMarked`、`@Nullable`、`@NullUnmarked`），禁止混用 `javax.annotation`、`org.jetbrains.annotations`、SpotBugs 或 Checker Framework 的空安全注解（由 Checkstyle `IllegalImport` 硬拦截）。
   - **包级默认非空**：通过包内 `package-info.java` 标注 `@NullMarked` 声明包内所有引用类型（参数、返回值、字段与泛型实参）默认非空；仅在语义允许为 `null` 的类型位置标注 `@Nullable`。
   - **JSpecify `TYPE_USE` 语法位置**：泛型实参写为 `List<@Nullable String>`；数组按语义区分元素可空（`@Nullable String[]`）、数组引用可空（`String @Nullable []`）与两者均可空（`@Nullable String @Nullable []`）；嵌套类型写为 `Outer.@Nullable Inner`。
   - **全仓强制范围**：
     - 全仓全部 30 个 Java 模块（`modules/*`、`mods/*`、`tools/*`）的所有 `src/main/java` 包均已通过 `package-info.java` 启用 `@NullMarked`，并经 `NullAway`（`JSpecifyMode=true`、`OnlyNullMarked=true`、`CheckOptionalEmptiness=true`、`HandleTestAssertionLibraries=true`）在编译期直接报错；
     - 新增任何 Java 源码包时，必须同步创建标注 `@NullMarked` 的 `package-info.java`；
     - `@Shadow` 字段已通过 `NullAway:ExcludedFieldAnnotations` 排除构造期初始化检查，运行期可空的 `@Shadow` 字段直接标注 `@Nullable`；跨过游戏或第三方模组边界向非空接口传参前必须完成显式空值校验，禁止对上游允许传入 `null` 的外部兼容入口擅自加 `Objects.requireNonNull` 破坏既有行为；
     - 若带 `@Nullable` 元素类型的数组实例字段初始化触发 JDK 25 `javac` 的 `Gen.getAndRemoveNonFieldTAs` 内部断言异常，将数组初始化移至构造器或静态代码块即可规避。
   - **抑制边界**：禁止通过给类或方法随意加 `@NullUnmarked` 或 `@SuppressWarnings("NullAway")` 逃避检查；仅当存在 NullAway 静态流分析无法证明的不变量（如外部状态机、并发可见性约束、反射/JNI 填充或延迟初始化数组）时，允许在最小作用域标注 `@SuppressWarnings("NullAway")` 并附简短单句原因说明。
