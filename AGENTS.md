# SSOptimizer 项目规范

## 模块地图（Gradle 多模块）

目录按四层职责组织：`modules/api/`、`modules/common/`、`modules/features/`、`modules/platform/`，另含自维护构建插件 `build-logic/` 与离线工具 `tools/`。

- `:modules:api:sso-api`：对外最小接口层，仅保留 `api.automation`（`FrameCaptureHook`、`SavePhaseTelemetry`）与 `api.debug`（`DebugScript`、`DebugContext`），零实现、零第三方依赖。
- `:modules:common:sso-util`：纯 Java 25 零游戏依赖工具库（SHA-256 摘要、原子写文件、位运算、快速数学、数据结构、耳切三角化、虚拟线程、缓冲池、JSON 预处理），供功能模块与启动/重映射链共同复用。
- `:modules:common:sso-core`：共享运行时基础设施：ASM/Mixin 基座（`HybridWeaverTransformer`、`AbstractSsoMixinConfigPlugin`）、`ServiceRegistry`、统一配置与日志降噪、`NativeRuntime` / `RenderThreadMode`、`FrameParallelExecutor` / `SharedFrameWorkers`。
- `:modules:features:*`（9 个功能优化模块，各自维护独立 `mixins.ssoptimizer.<module>.json`）：
  - `sso-render`（渲染线程分离、LWJGL Bridge、`src/generated/java` 生成代码隔离、Sprite/引擎/尾迹/粒子/条带/图集/护盾/雷达）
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
- 原生库子模块：各 C++ 支持模块下设 `native/`（`native-render`、`native-loading`、`native-texcompress`、`native-font`、`native-ime`），产物 `libssoptimizer_<module>.so` / `ssoptimizer_<module>.dll`，JNI 生成头统一落在根级 `native-headers/generated/`。

## 模块依赖规则

1. 允许严格单向分层依赖（严禁环路）：
   - `sso-util` / `sso-api` -> `sso-core` -> `sso-combat` -> `sso-campaign` -> `sso-render` -> `sso-loading` / `sso-font` / `sso-save` -> `sso-app`；
   - `sso-ime`、`sso-automation`、`sso-debug` 仅依赖 `sso-core` / `sso-api`；
   - `sso-app` 作为装配模块依赖全部功能模块。
2. 确需反转依赖的边界（如 `sso-render` 回调 `sso-automation`）经 `:modules:api:sso-api` 定义接口，由 `SharedBootstrap.registerModuleServices()` 注册进 `ServiceRegistry`，调用方经 `ServiceRegistry.require/getOrNull` 解析并在 javadoc 写明缺省语义。
3. native 库按模块拆分加载：主库 `render` 由 `NativeRuntime.ensureLoaded()` 加载，其余经 `NativeRuntime.loadModule("<module>")` 懒加载。

## 字节码改写：Mixin 优先，ASM 辅助

1. 对游戏类的行为改写（方法调用重定向、字段访问重定向、方法头/尾注入、Accessor）**必须使用 Mixin**，注册进所属模块的 `src/main/resources/mixins.ssoptimizer.<module>.json`（由 `sso-app` 构建期自动汇总至 `META-INF/ssoptimizer-mixins.list` 供 `StandaloneTweaker` 加载）。
2. 仅当 Mixin 在技术上不可实现时才允许使用 ASM 处理器（`asm/` 包 + `HybridWeaverTransformer`），且须在处理器 javadoc 中写明原因（如跨指令上下文匹配或全局类改写）。
3. 禁止为同一目标同时注册 Mixin 与 ASM 处理器造成重复改写。
4. 执行顺序：ASM transformer（`HybridWeaverTransformer`、`RenderThreadRedirectTransformer`）先于 Mixin。渲染线程分离开启时，Mixin 看到的 GL 调用已被改写为 `bridge/opengl/GL11` 等调用，关闭时仍是原始 LWJGL 调用；因此涉及 GL 调用的 Mixin 必须拆成 bridge 与 direct 两个变体，由模块插件（继承 `AbstractSsoMixinConfigPlugin`）按 `RenderThreadMode.isEnabled()` 择一织入。
5. 功能开关：ASM 处理器在 `SharedBootstrap` 注册时读取，Mixin 在各模块 `AbstractSsoMixinConfigPlugin` 子类织入期读取。

## 类变换通道：禁止常规 javaagent 模式

1. **禁止以 javaagent（`java.lang.instrument` / `-javaagent:`）作为常规类加载的变换通道**。一切常规类加载变换必须走 Standalone 宿主的 RFB/LaunchWrapper transformer 链 + Mixin。
2. 所有模组必须遵循同一套加载、重映射、渲染与部署规则。禁止按第三方模组的 ID、版本、包名、私有类或方法、文件名、目录布局或字节码指纹选择行为。禁止修改第三方模组的配置、日志阈值或存储格式。实际模组可用作外部回归样本。
3. 自建加载器的处理必须依据 JDK 类加载接口和定义域。保留原加载器、保护域与资源路径；只有定义域可访问所需依赖时才可改写。`Class.getName()` 及其方法引用必须保留 JVM 语义。兼容旧游戏符号时必须依据映射表和调用语义，禁止全局伪造类名。
4. **调试会话例外**：`sso-debug` 的 L2 hotswap（`HotswapSupport`）与 dev 调试热重载变换（`HotswapClassTransformer`）允许在调试会话中使用 `Instrumentation`，严格边界如下：
   - 仅限 `sso-debug` 模块，仅在显式开启 `-Dssoptimizer.debug.enabled=true` 或 `-Dssoptimizer.dev.hotswapTransform=true` 的调试会话中触达，正式发行包与默认运行态完全关闭；
   - `HotswapClassTransformer` 对常规类加载（`classBeingRedefined == null`）必须直接返回 `null`，严禁介入常规类加载，仅在 IDEA JDWP HotSwap 或 `redefineClasses` 传入已加载类的新字节码时重跑 `LaunchClassLoader` 的既有变换链，防止热重载绕过渲染线程分离或 ASM/Mixin；
   - 仅支持 HotSpot 方法体级重定义语义（不增删成员、不改签名），自 attach 经 `jdk.attach` 运行期完成，禁止要求用户添加 `-javaagent:` 启动参数。

## Mapping 与构建工具链

1. 公开 Git 仓库仅保留经 `:tools:mapping-subset` 自动投影生成的最小必要子集映射（`mappings/windows-rc8-subset.tiny.gz`），严禁将全量游戏映射提交进公开仓库；全量映射经私有 Git 仓库或 `-Pssoptimizer.mapping` / `-Pssoptimizer.privateMappingDir` 接入。
2. 全仓构建由自维护 `build-logic/` 与 `gradle/libs.versions.toml` 管理，禁止重新引入 `mavenLocal()` 快照或 `SectorDevGradle` / `Paragon` / `SourceSector` / `NanoForge` 硬编码依赖。
