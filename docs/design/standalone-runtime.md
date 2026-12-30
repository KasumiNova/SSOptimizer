# SSOptimizer 独立启动设计

> 适用版本：`v0.9.3`（双游戏版本支持：`0.98.5a-RC10` 与 `0.98a-RC8`）

独立启动直接从已有的 Starsector `0.98.5a-RC10` 或 `0.98a-RC8` 安装读取核心 JAR、资源和部分平台原生库（如 JInput），继续使用游戏安装目录中的模组、启用列表、设置、存档、日志和截图。独立启动器不向游戏 `mods/` 写入伪装模组目录或符号链接，自身程序文件、运行依赖、内置 `SSOMod`、内置字体、参数和缓存全部位于 `ssoptimizer/` 目录下，并在游戏根目录提供 `launch-ssoptimizer.sh` / `launch-ssoptimizer.bat` 快捷入口。安装与打包命令见 [安装与发布说明](../../packaging/standalone/README.md)。

## 1. 双版本识别与目录布局

启动器在 `GameInstall.inspect` 阶段经 `GameVersionReader` 读取 `starfarer_obf.jar` 中的 `com/fs/starfarer/Version.class`，自动识别当前安装的游戏版本号（`0.98.5a-RC10` 或 `0.98a-RC8`），再由 `TargetResolver` 路由到对应版本的运行资产：

| 模式 | 版本分流路径 | 携带内容 |
| --- | --- | --- |
| `obf` 正式包 | `ssoptimizer/targets/<游戏版本>/` | 该版本对应的 `payload.jar`、`sso-host-standalone-obf.jar` 与 `compiler-directives.json` |
| `dev` 开发包 | `ssoptimizer/mappings/<游戏版本>.tiny.gz` + `ssoptimizer/payload.jar` | 共享 `named` 命名空间的 `payload.jar` 与 `lib/sso-host-standalone-*.jar`，按版本选用对应的 Tiny 映射 |

其他共用目录职责如下：

- `ssoptimizer/agent.jar`：独立启动器入口（`ssoptimizer.standalone.launch.Main`），内嵌 `META-INF/ssoptimizer-runtime-libs.list` 运行依赖白名单；每次启动都会清理 `lib/` 与 `game-lib/` 中不在白名单内的旧版残留 JAR，保证覆盖升级干净可靠。
- `ssoptimizer/lib/`：系统域依赖，包括经补丁修补的 `RetroFuturaBootstrap-1.0.12.jar`、`sso-util`、`stride`、`flare2d`、`flare2d-glbridge`、`sso-obf`（或 `sso-remap`）、`LWJGL 3.4.2`（core/opengl/openal/sdl 及其平台原生 JAR）、`LWJGLY 2.9.0`、ASM、Sponge Mixin、MixinExtras、Log4j 2、FastUtil、JCTools、Zstd-JNI 与 Async-Profiler。
- `ssoptimizer/game-lib/`：游戏域托管依赖，包括 `sso-json` 与内置的 `XStream 1.4.21` + `xmlpull 1.1.3.1` + `mxparser 1.2.2`。
- `ssoptimizer/mods/`：SSOptimizer 专属扩展模组（`SSOMod`）目录，随包附带 `SSOptimizer-GraphicsLib.jar`、`SSOptimizer-FWLib.jar` 与 `SSOptimizer-MagicLib.jar`。
- `ssoptimizer/native/<platform>/`：5 个按模块拆分的 C++/JNI 动态库（`render`、`loading`、`texcompress`、`font`、`ime`）。
- `ssoptimizer/fonts/`：内置 TTF 字体（MiSans 等），与工作目录配置共同通过系统属性传入游戏进程。
- `ssoptimizer/work/`：持久化用户配置与缓存，包括 `jvm.args`、`compiler-directives.json`、`ssoptimizer.json`、可选的 `game-dir.txt`、`sso-mods-disabled.json` 以及 `work/cache/`。

## 2. 命名空间与准备范围

| 入口 | 游戏类 | 用户模组 | 映射 |
| --- | --- | --- | --- |
| `obf` | 使用原安装中的 `obf` 游戏 JAR。在 RFB 请求读取或定义类时，经 `sso-obf`（`ObfClasses`）规范化 Java 25 拒绝的非法 JVM 标识符并改写运行期反射查找。 | 使用启用模组声明的 JAR；合法 `obf` 字节按原加载规则使用，已签名条目只做合规检查，必要时按需规范化。 | 构建期将 SSOptimizer 的游戏引用、Mixin 选择器、ASM 符号与编译器指令重写为目标版本 `obf` ABI；玩家包不含任何映射文件。 |
| `dev` | 游戏核心层将四个固定核心 JAR 转换为 `named` 并缓存在 `work/cache/dev/game/`；修改 SSOptimizer 或增删模组不会令核心层缓存失效。 | 单模组增量层按模组 JAR 粒度缓存在 `work/cache/dev/mods/`，只重映射发生变更或新勾选的 `obf` JAR；已标记为 `named` 的归档直接挂载。 | 使用 `ssoptimizer/mappings/<游戏版本>.tiny.gz`，同时保留类名字面量、成员名比较与反射调用（`ReflectionNames`）的泛用修复。 |

引导阶段读取游戏 `mods/` 一级子目录的 `mod_info.json`，用模组 ID 匹配 `enabled_mods.json`，并将结果写入 `work/cache/launch.properties`。同时扫描 `ssoptimizer/mods/` 中的 `sso-mod.json`，由 `SsoModCatalog` 与 `SsoModResolver` 按 API 版本、游戏版本、命名空间、前置游戏模组（`requiresGameMods`）与禁用清单解析激活的 `SSOMod`。

## 3. CLI 子命令、兼容性校验与统一进程交接

### 3.1 启动入口与参数

`launch-ssoptimizer.sh`（Linux）与 `launch-ssoptimizer.bat` / `ssoptimizer\Launch.cmd`（Windows）将参数传给 `ssoptimizer.standalone.launch.Main`：

- `launch`（默认）：检查游戏本体兼容性、准备启动清单并启动游戏。
- `prepare`：仅准备缓存归档与 `work/cache/launch.properties`，不启动游戏。
- `config`：初始化或同步 `work/jvm.args` 与 `work/compiler-directives.json`（Windows 下提供 `ssoptimizer\Config.cmd` 一键用记事本打开 `work\jvm.args`）。
- `--game <目录>`：显式指定游戏根目录；未指定时自动检测上级目录或读取 `work/game-dir.txt`（Windows 首次脱离游戏目录运行时弹出目录选择框）。
- `--no-sso`：跳过加载 `payload.jar` 与全部 `SSOMod`，关闭渲染线程分离，仅使用独立宿主基线运行原版游戏用于对照排障。
- `--direct`（或 `-Dssoptimizer.launcher.autostart=true` / `-DlaunchDirect=true`）：跳过统一进程中的启动器界面，直接以 `stage=game` 进入游戏。
- `-- <游戏参数...>`：原样传递给游戏入口的额外参数（追加在 `jvm.args` 中 `--` 分隔线之后的参数后面）。

### 3.2 游戏本体兼容性检查（`GameBuildCheck`）

在执行 `launch` 或 `prepare`（且未指定 `--no-sso`）之前，`GameBuildCheck` 会扫描 `starfarer_obf.jar`，拦截在核心 JAR 中静态写入早期启动优化、动态字体或输入法补丁的旧版中文汉化“优化测试版”（特征前缀 `META-INF/starsector-optimization/`、`org/fossic/starsector/...`），输出诊断报告、在桌面环境下弹出提示框并以退出码 `3` 中止启动，避免叠加改写引发 Mixin 崩溃。

### 3.3 统一进程与 `launch-handoff.properties` 交接机制

常规启动（未指定 `--direct`）采用统一进程模型（`ssoptimizer.standalone.stage=unified`），由 `StandaloneStage` 与 `LaunchHandoff` 协作处理启动器界面到游戏的切换：

1. 启动器在启动子进程前清除 `work/cache/launch-handoff.properties`，并启动统一进程展示原版启动器界面。
2. 当玩家点击「开始游戏」时，`StandaloneStage.shouldRestartForModChange()` 对比当前勾选的模组集合与初始挂载集合：
   - **模组列表未变化**：直接在当前同一进程内切换到游戏本体（`enterInProcessGame()`），无需二次启动 JVM。
   - **模组列表发生变化**：将分辨率、全屏、声音、抗锯齿采样数与屏幕缩放写入 `launch-handoff.properties`（`action=launch`）并退出当前进程；外层 `Main` 读取交接文件后重新执行 `LaunchFiles.prepare` 挂载新模组归档，再以 `stage=game` 直接启动干净的游戏进程。
3. 交接协议同时支持 `action=restart`（启动器请求重启，连续上限 16 次）、`action=unactivated`（游戏未激活时返回启动器激活界面，上限 8 次）与 `action=exit`（正常退出）。

## 4. JVM 参数、RFB 类加载与运行期变换

1. **Java 25 与参数生成**：优先使用随包 `ssoptimizer/runtime/`，其次 `JAVA_HOME` 或 `PATH` 中的 Java 25。`JvmSettings` 默认生成 `work/jvm.args`（ZGC、`-XX:+UseCompactObjectHeaders`、`-XX:CompilerDirectivesFile=${compilerDirectives}`、`-Djdk.xml.maxElementDepth=10000`、`-Djava.util.Arrays.useLegacyMergeSort=true`、`--enable-preview` 等），并基于 `work/cache/compiler-directives.sha256` 自动升级未被用户修改过的编译器指令模板。`GameProcess` 按命令行长度和编码限制自适应生成 `@argfile`（`LaunchPathArgs`），并传递与原版 0.98.5 一致的 `--add-opens`、`--add-exports`、`--enable-native-access=ALL-UNNAMED`、`-Djdk.attach.allowAttachSelf=true`、`-XX:+EnableDynamicAgentLoading` 以及默认关闭的字节码校验参数（用户可在 `jvm.args` 追加 `-Xverify:all` 覆盖）。
2. **目录重定向**：启动器通过系统属性把字体源与缓存重定向到启动器目录：`ssoptimizer.font.ttf.dir`、`ssoptimizer.fontcache.dir`、`ssoptimizer.bctexcache.dir`、`ssoptimizer.scriptcache.dir` 与 `ssoptimizer.config.file`（默认 `work/ssoptimizer.json`）。
3. **RFB 补丁与系统域变换**：打包阶段由 `PatchRfbDelegation.java` 对 `RetroFuturaBootstrap-1.0.12.jar` 打补丁，修复系统加载器与 `LaunchClassLoader` 之间的类/资源回退、`findLoadedClass` 识别动态内存类、`getURLs()` 隐藏静默 URL 与负缓存清理。系统域中注册了 `SystemTransforms`（RFB 插件），按序执行：
   - `LwjglyMergeTransformer`：将 LWJGLY 2.9.0 兼容层动态合并到 `org/lwjgl/*` 类中，提供 LWJGL 3.4.2 + SDL3 窗口与输入能力（经 `SdlWindowBridge` 挂接）。
   - `OpenClFallbackTransformer`：改写 `org/lwjgl/opencl/CL` 的 `isCreated()` / `create()`，使探测 OpenCL 的模组在 LWJGL 3 环境下安全降级而非崩溃。
   - `SystemTransformer`：承载系统域 IME 钩子等注册变换。
4. **游戏域加载与 Mixin 织入**：`StandaloneTweaker` 配置系统域排除与 `childDelegations`、挂载核心与模组归档、安装 `FlavorHost`（`obf` 规范化或 `dev` 反射翻译）。启用优化时，按序注册 `HybridWeaverTransformer` 与 `RenderThreadRedirectTransformer`（位于 Mixin 之前），然后初始化 Sponge Mixin 与 MixinExtras，加载 `mixins.ssoptimizer.standalone.json`、`mixins.ssoptimizer.obf-save.json`（仅 `obf`）、`META-INF/ssoptimizer-mixins.list` 以及各激活 `SSOMod` 声明的 `mixins` 与 `modMixins`（存在 `modMixins` 时启用 `SsoMixinService` 与 `SandboxMixinSupport`）。最后调用 `SharedBootstrap.install` 与 `initializeSsoMods`。
5. **无常规 `-javaagent:` 通道**：所有常规类加载变换均通过 RFB、LaunchWrapper 与 Mixin 执行，渲染线程分离在启用优化载荷时常驻开启（仅启动器界面 Mixin 在 `--no-sso` 时切回原版直连显示路径）。脚本沙盒模式下模组在独立定义域中加载；`XStream` 默认使用 `ssoptimizer/game-lib/` 内置的 `1.4.21` 基线（也可通过环境变量 `SSO_XSTREAM` 显式覆盖）。具体兼容细节见 [Starsector 与 Java 25 兼容记录](standalone-rc8-java25.md)。

## 5. 玩家数据与升级策略

安装、启动、版本分流与覆盖升级均不复制、覆盖或迁移玩家存档、设置与模组勾选。Windows 提供不含 JDK 的本体包（覆盖解压升级时保留 `ssoptimizer/runtime/` 与 `ssoptimizer/work/`，并由白名单自动清理旧 JAR）和内含 Zulu Java 25 的 `with-jdk` 完整包（用于首次安装）。发布构件与重混淆流程见 [obf 正式包与 dev 开发包](obf-release-reobf.md)。
