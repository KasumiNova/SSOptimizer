# SSOptimizer 新成员上手清单

> 适用版本：`v0.9.3`

按以下步骤可以在一台新机器上完成从工具链检查、源码编译、单测审计到本地启动游戏联调的全流程。

## Day 0：环境准备

1. **安装 JDK 25**
   - 确认 `java -version` 输出 Java 25（x64 架构），并配置 `JAVA_HOME`。
   - 验证 Gradle Wrapper 可用：
     - Linux：`./gradlew -v`（应为 Gradle `9.4.1`）
     - Windows：`gradlew.bat -v`
2. **准备 C++/JNI 原生构建工具链（构建 Standalone 运行目录时需要）**
   - **Linux 本机**：安装 `g++`（支持 C++20）、`pkg-config`、`libpng` 开发包与 `freetype2` 开发包。
   - **Windows 本机**：安装 Visual Studio C++ 构建工具（MSVC）与 `vcpkg`，通过 `x64-windows-static` triplet 安装 `libpng` 与 `freetype`。
   - **Linux 交叉编译 Windows 发布包（可选）**：安装 `llvm-mingw`（提供 `x86_64-w64-mingw32-g++`）以及 `vcpkg` 的 `x64-mingw-static` 依赖；Windows 版 `jni_md.h` 可在后续执行 `:prepareStandaloneWindowsJdk` 自动拉取。
3. **配置根目录 `local.properties`（可选，该文件不被 Git 跟踪）**
   - 仅运行编译与单测时**无需**本地 Starsector 安装：`FetchVanillaGameJarsTask` 会按需自动提取官方原版核心 JAR 并缓存到 `~/.gradle/caches/ssoptimizer/`。如果直连官方源较慢，可配置 `ssoptimizer.downloadMirror=fossic`（或 `auto`）。
   - 需要执行 `runClient` 启动游戏或进行多版本本地联调时，在 `local.properties` 中配置本地游戏目录与私有映射路径：
     ```properties
     # 主目标 0.98.5a-RC10 游戏目录（runClient 需要）
     starsector.gameDir=/path/to/starsector-0.98.5a-RC10
     # 可选：0.98a-RC8 游戏目录（本地覆盖或测试 0.98a 时使用）
     starsector.gameDir.098=/path/to/starsector-0.98a-RC8
     # 可选：私有全量映射仓库目录（如未放在同级 ../SSOptimizer-Mappings 或 .dev/mappings/）
     ssoptimizer.privateMappingDir=/path/to/SSOptimizer-Mappings
     # 可选：国内加速镜像
     ssoptimizer.downloadMirror=auto
     ```
   - 私有开发参考文件或临时映射也可放入 `.dev/` 目录（例如 `.dev/mappings/windows-0985-rc10.tiny.gz`），该目录不会被 Git 跟踪。

## Day 1：环境诊断与质量门验证

依次执行以下命令并确认全部通过（Windows 将 `./gradlew` 替换为 `gradlew.bat`）：

1. **检查环境诊断**：
   ```bash
   ./gradlew doctor
   ```
   核对输出中的 `Game ABI`（默认 `windows-0985-rc10`）、`Mapping` 来源、两个目标（`0.98.5a-RC10` 与 `0.98a-RC8`）的 `core` 和 `mapping` 状态、Java 25 路径以及 Windows 交叉工具链状态。
2. **初始化开发环境**：
   ```bash
   ./gradlew bootstrapDev
   ```
3. **运行本地质量门与字节码审计**：
   ```bash
   ./gradlew qualityGateLocal auditDirectBuffers
   ```
   该步骤会自动触发原版核心 JAR 提取、LWJGL 3 + LWJGLY 编译 JAR 合并、`prepareNamedGameJars`、`build-logic:test`、全部 Java 子模块单测、`auditGlCalls` 与 `auditDirectBuffers`。
4. **运行日常构建循环**：
   ```bash
   ./gradlew devCycle
   ```

## Day 2：IDE 配置与 `runClient` 实机启动

1. **生成 IntelliJ IDEA 运行配置**：
   ```bash
   ./gradlew genIdeaRuns
   ```
   生成的 `.run/SSOptimizer RunClient.run.xml` 可直接在 IDEA 中以 Run 或 Debug 模式启动游戏。
2. **在 IntelliJ IDEA 中索引 `named` 游戏源码**：
   - 本地开发环境默认开启 `ssoptimizer.deobfSources=true`：在 IDEA 中执行 Gradle Sync（Reload All Gradle Projects）时，工具链会自动完成反混淆并经 Vineflower 产出 4 个 `-sources.jar` 发布到本地 Maven 仓库，IDEA 会自动关联并索引全部反编译源代码，无需手工配置源码附件。
   - 如需额外导出到 `dev-resources/sources/` 供命令行工具检索，可执行 `./gradlew decompileDependencies`（直接复用共享反编译缓存）。
3. **以 Standalone `dev` 模式启动游戏**：
   ```bash
   ./gradlew runClient
   ```
   - 需要本地已配置 `starsector.gameDir` 以及对应游戏版本的全量映射；如果仅想在公开最小子集下临时测试，可额外附加 `-Pssoptimizer.allowSubsetDev=true`。
   - `runClient` 会自动开启 `sso-debug` HTTP RPC 与热重载类变换（`-Dssoptimizer.debug.enabled=true`、`-Dssoptimizer.dev.hotswapTransform=true`）。
4. **验证纯原版基线对照**：
   ```bash
   ./gradlew runClient -Pssoptimizer.runClient.noSso=true
   ```
   确认在不加载 SSOptimizer 优化载荷的情况下游戏能正常进入主界面。更多启动档位见 [开发运行档](dev-environment-run-profiles.md)。

## Day 3：Mixin 开发、映射子集与独立暂存演练

1. **阅读规范文档**：
   - 核对根目录 `AGENTS.md` 中的模块依赖边界、Mixin 优先原则、GL 调用限制与直接内存池规范。
   - 了解 [Mapping 工作流](dev-environment-mapping-workflow.md) 与 [独立启动设计](standalone-runtime.md)。
2. **最小改写与注册路径**：
   - 在 `dev-resources/sources/` 中确认目标类与完整方法签名，并按需登记到 `sso-core` 的 `GameClassNames`、`GameMemberNames`、`GameMixinSignatures`。
   - 将新增 Mixin 注册到所属功能模块的 `src/main/resources/mixins.ssoptimizer.<module>.json`（构建 `sso-app` 时会自动汇总进 `META-INF/ssoptimizer-mixins.list`）。
   - 如果改动涉及算法或结构解析逻辑，在所属子模块的 `src/test/` 下补充对应 JUnit 5 单测。
3. **维护子集与验证重混淆（具备全量映射时）**：
   ```bash
   ./gradlew updateSubsetMapping verifySubsetReobf
   ./gradlew updateSubsetMapping verifySubsetReobf -Pssoptimizer.gameAbi=windows-rc8
   ```
4. **构建本地独立运行目录并做 `obf` 实测**：
   ```bash
   ./gradlew stageStandaloneLinuxObf
   build/standalone/linux/obf/launch-ssoptimizer.sh --game '/你的/Starsector目录'
   ```
   Windows 主机对应执行 `gradlew.bat stageStandaloneWindowsObf`，再用 `build\standalone\windows\obf\launch-ssoptimizer.bat` 启动验证。遇到异常时查阅 [开发环境故障排查手册](dev-environment-troubleshooting.md)。
