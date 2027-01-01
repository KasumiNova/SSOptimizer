# SSOptimizer 开发环境基线实现文档

> 适用版本：`v0.9.3`（Java 25 + Gradle 9.4.1 + 双游戏版本 ABI 支持）

## 1. 目标与范围

本基线用于统一 SSOptimizer 的本地构建、调试、代码审计与多版本发布体验：

- 新成员可以在半天内完成从检出仓库、拉取原版依赖到通过本地质量门的全部流程。
- 编译期与运行期统一由自维护的 `build-logic/` 和 `gradle/libs.versions.toml` 驱动，不依赖外部快照仓或手工拼装参数。
- 映射解析、原版核心 JAR 获取、GL 调用审计、堆外直接内存审计与双版本重混淆均由 Gradle 任务自动完成。

## 2. 工具链与模块结构基线

### 2.1 基础工具链

- **JDK**：Java 25（所有 Java 模块通过 Gradle Java Toolchain 锁定为 JDK 25，编译选项 `options.release = 25`）。
- **Gradle Wrapper**：`9.4.1`（见 `gradle/wrapper/gradle-wrapper.properties`）。
- **测试框架**：JUnit 5（仅覆盖算法与结构解析逻辑，分布在所属子模块的 `src/test/` 下）。
- **构建插件**：根仓库自维护的 `build-logic/`，包含 `sso.mapping`、`sso.game-workspace`、`sso.devtools`、`sso.gl-audit`、`sso.java-module` 与 `sso.native-module`。
- **原生工具链**：
  - Linux 本机：`g++`（C++20）、`pkg-config`、`libpng`、`freetype2`。
  - Windows 本机：MSVC（C++20）与 `vcpkg`（默认静态 triplet `x64-windows-static`）。
  - Linux 交叉编译 Windows：由 `WindowsCrossToolchain` 解析 `llvm-mingw`（默认 `x86_64-w64-mingw32-g++`）、`vcpkg`（默认 `x64-mingw-static`）以及随包 Windows JDK 的 `include/win32/jni_md.h`。

### 2.2 Gradle 多模块布局

仓库按四层职责加扩展模组、原生库与离线工具组织（完整定义见 `settings.gradle.kts`）：

| 层级 | 模块路径 | 职责说明 |
| --- | --- | --- |
| API 层 | `:modules:api:sso-api` | 对外最小接口层（automation、debug、mod、render、geometry、symbol），零实现、零第三方依赖 |
| 通用基础层 | `:modules:common:sso-util`、`sso-json`、`stride`、`flare2d`、`flare2d-glbridge`、`sso-core` | 纯 Java 25 工具库、JSON 解析、帧内调度、通用 2D OpenGL 渲染底座、渲染线程分离桥接层与 ASM/Mixin 运行时基础设施 |
| 功能优化层 | `:modules:features:sso-render`、`sso-campaign`、`sso-combat`、`sso-loading`、`sso-font`、`sso-ime`、`sso-save`、`sso-automation`、`sso-debug` | 9 个业务功能模块，各自维护独立的 `mixins.ssoptimizer.<module>.json` |
| 独立启动平台层 | `:modules:platform:sso-app`、`sso-remap`、`sso-obf`、`sso-host-standalone`、`sso-standalone` | 载荷聚合与 `SharedBootstrap`、dev 增量重映射、obf 字节码规范化、RFB 宿主 Tweaker 与独立启动器进程 |
| 内置 SSOMod | `:mods:sso-graphicslib`、`:mods:sso-fwlib`、`:mods:sso-magiclib` | 基于 `sso-api` 编写的扩展优化子模组，打包至 `ssoptimizer/mods/` |
| 原生 C++/JNI 子模块 | `native-render`、`native-loading`、`native-texcompress`、`native-font`、`native-ime` | 5 个按模块拆分的动态库，JNI 头文件统一生成到 `native-headers/generated/` |
| 离线工具 | `:tools:reobf`、`:tools:mapping-subset`、`:tools:benchmark-mod`、`:tools:bench-job`、`:tools:flare2d-bench` | 重混淆器与编译器指令投影、最小映射子集投影与等价验证、各类基准测试工具 |

> 模块依赖保持严格单向分层，具体规则见根目录 `AGENTS.md`。

## 3. 核心 Gradle 任务与质量门

常用验证与工作流任务：

- `./gradlew doctor`：输出当前项目版本、主游戏 ABI、映射来源（含是否子集）、全部目标版本的核心 JAR 来源、Java 25 运行时与 Windows 交叉编译工具链诊断。
- `./gradlew bootstrapDev`：执行环境诊断并确认开发环境初始化完成。
- `./gradlew qualityGateLocal`：本地质量门，串行依赖 `build-logic:test`、`auditGlCalls`、`doctor` 以及全部 Java 子项目的 `test`。
- `./gradlew auditGlCalls` / `./gradlew reportGlCallAudit`：扫描 `:modules:*` 与 `:mods:*` 生产字节码中的直接 LWJGL OpenGL/GLU 调用，并对照 `gradle/gl-call-audit-allowlist.json` 校验白名单。
- `./gradlew auditDirectBuffers`：扫描生产字节码，禁止散落调用 `ByteBuffer.allocateDirect`、`BufferUtils.create*`、`MemoryUtil.memAlloc*` 与未受控的 `Arena` 创建，强制统一走 `DirectBufferPool` 或 `ResizableDirectBuffer`。
- `./gradlew check`：触发根级 `auditGlCalls` 与 `auditDirectBuffers` 检查及各子模块验证任务。
- `./gradlew devCycle`：日常开发循环，先跑 `qualityGateLocal`，再编译 `:modules:platform:sso-app:classes`。
- `./gradlew runClient`：基于 Standalone `dev` 暂存目录启动本地 Starsector，并默认开启 `sso-debug` 与热重载类变换。
- `./gradlew genIdeaRuns`：在 `.run/SSOptimizer RunClient.run.xml` 生成 IntelliJ IDEA 的 Gradle 运行配置。
- `./gradlew decompileDependencies`：复用共享 Vineflower 源码缓存，将 4 个 named 游戏核心 JAR 的 `-sources.jar` 导出到 `dev-resources/sources/`。

## 4. 双游戏版本 ABI 与 Mapping 工作流

本仓库内置支持两个 Starsector 游戏版本目标，并在构建期自动管理原版依赖与映射：

| 目标 ABI | 游戏版本 | 短标识（`shortId`） | 公开仓库子集映射 |
| --- | --- | --- | --- |
| `windows-0985-rc10`（默认主 ABI） | `0.98.5a-RC10` | `0985` | `mappings/windows-0985-rc10-subset.tiny.gz` |
| `windows-rc8` | `0.98a-RC8` | `098` | `mappings/windows-rc8-subset.tiny.gz` |

- **自动提取原版核心 JAR**：`FetchVanillaGameJarsTask` 默认按需从官方 NSIS 安装包（或 FOSSIC 镜像，经 `ssoptimizer.downloadMirror=auto|official|fossic` 控制）提取 `starfarer_obf.jar`、`starfarer.api.jar`、`fs.common_obf.jar`、`fs.sound_obf.jar` 及游戏自带依赖到本地共享缓存，并校验 SHA-256。如需使用本地目录覆盖，可配置 `ssoptimizer.obfGameDir`（或 `ssoptimizer.obfGameDir.098`）。
- **增量反混淆为 named 与自动源码包**：`PrepareNamedGameJarsTask` 与 `NamedGameMavenCache` 使用 TinyRemapper 0.14.0 将原版核心 JAR 转为 named 并经 `GameBytecodeSanitizer` 清洗，同时在本地开发环境默认通过 Vineflower 自动产出 4 个 `-sources.jar` 发布到本地共享 Maven 仓库（`~/.gradle/caches/ssoptimizer/named-maven`），使 IntelliJ IDEA 在 Gradle Sync 后自动关联并索引反编译源代码（CI 环境默认关闭，可用 `-Pssoptimizer.deobfSources=true|false` 控制）。执行 `:prepareNamedGameJars` 也会将产物同步到 `build/game-workspace/<abi>/named/`（与 `sources/`）。
- **三级映射解析**：按「显式路径 > 私有映射目录或同级 `../SSOptimizer-Mappings` / `.dev/mappings/` > 公开最小子集」顺序解析。完整流程与子集维护命令（`updateSubsetMapping`、`verifySubsetReobf`）见 [Mapping 工作流](dev-environment-mapping-workflow.md)。

## 5. 运行组合与调试体验基线

- **IntelliJ IDEA**：执行 `./gradlew genIdeaRuns` 后可直接使用 `SSOptimizer RunClient` 配置启动或附加调试器。
- **VS Code**：仓库自带 `.vscode/settings.json` 与 `.vscode/c_cpp_properties.json`（C++/JNI 头文件检索）。
- **调试与热重载**：`runClient` 默认附加 `-Dssoptimizer.debug.enabled=true`、`-Dssoptimizer.dev.hotswapTransform=true`、`-Djdk.attach.allowAttachSelf=true` 与 `-XX:+EnableDynamicAgentLoading`，支持通过 `sso-debug` 做 L1 脚本调试与 L2 方法体热替换（常规运行态完全关闭，禁止引入 `-javaagent:` 常规类加载通道）。
- **运行档位**：常用开发、正式等价验证、纯原版对照（`--no-sso`）、直启自动化（`--direct`）与深度诊断配置见 [开发运行档](dev-environment-run-profiles.md)。

## 6. 字节码改写与渲染开发规范

- **Mixin 优先，ASM 辅助**：游戏行为改写优先使用 Mixin 并注册到对应功能模块的 `src/main/resources/mixins.ssoptimizer.<module>.json`，由 `sso-app` 的 `generateMixinConfigList` 在构建期自动汇总到 `META-INF/ssoptimizer-mixins.list`。仅当 Mixin 无法表达时使用 ASM 处理器并注册到 `HybridWeaverTransformer`。
- **渲染线程分离常驻**：`RenderThreadRedirectTransformer` 位于 Mixin 之前运行，Mixin 看到的游戏 GL 调用已重定向到 `flare2d.bridge.opengl.mirror.*`。项目不再维护 direct 与 bridge 两套平行渲染变体，硬件能力差异由 Flare2D 三级回放后端统一处理。
- **硬门禁约束**：`sso-render` 禁止直接引用 `org.lwjgl.opengl.*` 或调用 `flare2d.bridge.opengl.mirror.*`，统一通过 Flare2D 与 `BridgeSupport` 渲染，由 `auditGlCalls` 检查；堆外缓冲由 `auditDirectBuffers` 检查。
- **错误处理原则**：不得编写静默吞掉异常或刻意迁就错误状态的回退逻辑；硬件能力不足时放行原版逻辑并记录单次告警日志。

## 7. 团队协作与排障入口

- 新成员按 [新成员上手清单](dev-environment-onboarding-checklist.md) 逐步完成本地环境搭建。
- 构建与运行期常见问题先对照 [开发环境故障排查手册](dev-environment-troubleshooting.md) 定位。
- 涉及独立启动架构与正式包重混淆细节时，参见 [独立启动设计](standalone-runtime.md) 与 [obf 正式包与 dev 开发包](obf-release-reobf.md)。
