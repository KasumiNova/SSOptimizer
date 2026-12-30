# SSOptimizer 开发环境故障排查手册

> 适用版本：`v0.9.3`

## 1. 快速诊断与隔离流程

遇到构建失败、启动崩溃或游戏内表现异常时，建议按以下顺序排查：

1. **查看环境诊断**：运行 `./gradlew doctor` 确认 JDK 25、目标 ABI、映射文件、原版核心 JAR 来源与原生工具链是否就绪。
2. **用 `--no-sso` 隔离归因**：运行 `launch-ssoptimizer.sh --no-sso`（或 `./gradlew runClient -Pssoptimizer.runClient.noSso=true`）。
   - 如果问题消失，说明与 SSOptimizer 优化载荷或某个 `SSOMod` 相关，继续在 `ssoptimizer/work/ssoptimizer.json` 或 `-Dssoptimizer.*` 中逐项关闭可疑模块。
   - 如果问题仍然存在，说明与 Java 25 基础环境、游戏安装文件、第三方模组或独立宿主（RFB / LWJGL 3 / SDL3）相关。
3. **收集完整日志**：检查游戏根目录 `logs/starsector.log`、`logs/ssoptimizer-standalone.log`（或 `hs_err_pid*.log`）以及 `ssoptimizer/work/cache/launch.properties`。

## 2. 构建与工具链常见错误

### 2.1 JDK 版本不匹配或 Toolchain 解析失败

- **现象**：编译报错或 Gradle 提示找不到 Java 25 Toolchain。
- **处理**：安装 x64 JDK 25 并正确设置 `JAVA_HOME`，确保 `java -version` 输出 25.x；`gradle.properties` 已开启 `org.gradle.java.installations.auto-detect=true`。

### 2.2 原版游戏 JAR 提取失败或 `--offline` 报错

- **现象**：`fetchVanillaGameJars` 报下载超时、校验失败，或离线模式下提示缓存目录缺少完整的 4 个核心 JAR。
- **处理**：
  - 直连官方安装包较慢时，在命令行或 `local.properties` 中设置 `ssoptimizer.downloadMirror=fossic`（或默认的 `auto`）。
  - 无法联网且缓存为空时，使用 `-Pssoptimizer.obfGameDir=<主目标核心目录>` 与 `-Pssoptimizer.obfGameDir.098=<0.98a核心目录>` 指向本地已有游戏安装。
  - 若只需构建单个版本，通过 `-Pstandalone.targets=windows-0985-rc10` 或 `-Pstandalone.targets=windows-rc8` 缩小目标集合。

### 2.3 `dev` 暂存报“仅解析到公开最小子集”

- **现象**：执行 `stageStandalone*Dev` 或 `runClient` 时报错，提示需要目标版本的全量映射。
- **处理**：
  - 推荐做法：将全量映射放到 `.dev/mappings/<abi>.tiny.gz`，或通过 `ssoptimizer.privateMappingDir` / `ssoptimizer.mapping.<shortId>` 配置私有映射仓库。
  - 临时调试：若确需用公开最小子集试跑，显式传入 `-Pssoptimizer.allowSubsetDev=true`（注意未涵盖的第三方模组反射或类引用可能无法完整重映射）。

### 2.4 `reobf` 报核心 JAR 版本不匹配

- **现象**：`reobfPayload` 或 `reobfPayload_098` 提示期望版本与 `starfarer_obf.jar` 内 `Version.class` 检测到的版本不一致。
- **处理**：核对 `local.properties` 中 `starsector.gameDir` / `ssoptimizer.obfGameDir`（对应 `0.98.5a-RC10`）与 `starsector.gameDir.098` / `ssoptimizer.obfGameDir.098`（对应 `0.98a-RC8`）是否配反。

### 2.5 `auditGlCalls` 或 `auditDirectBuffers` 门禁失败

- **`auditGlCalls` 失败**：检查是否在 `sso-render` 或其他未进白名单的模块直接引用了 `org.lwjgl.opengl.*` 或 `flare2d.bridge.opengl.mirror.*`。游戏渲染必须通过 Flare2D 或 `BridgeSupport` 完成；确属底层桥接的新增条目才允许更新 `gradle/gl-call-audit-allowlist.json`。
- **`auditDirectBuffers` 失败**：生产代码禁止直接调用 `ByteBuffer.allocateDirect(...)`、`BufferUtils.create*Buffer(...)`、`MemoryUtil.memAlloc*` 或私自创建 `Arena`。CPU 暂存请改用堆内 `ByteBuffer.allocate(...)` 或 `byte[]`，OpenGL/JNI 边界请统一使用 `DirectBufferPool` 或 `ResizableDirectBuffer`。

### 2.6 原生库与 Linux 交叉编译 Windows 失败

- **Linux 本机失败**：确认已安装 `g++`、`pkg-config` 及 `libpng`、`freetype2` 开发头文件。
- **Linux 交叉编译 Windows 失败**：运行 `./gradlew doctor` 检查末尾三行 `Win Cross CXX`、`Win32 JNI Dir`、`Win vcpkg` 状态：
  - 找不到交叉编译器：在 `local.properties` 中设置 `ssoptimizer.native.windows.toolchainBinDir=<llvm-mingw/bin>`。
  - 缺少 `jni_md.h`：先运行 `./gradlew prepareStandaloneWindowsJdk`，或配置 `ssoptimizer.native.windows.jniPlatformIncludeDir`。
  - 缺少 `libpng` / `freetype` / `zlib` / `bzip2` / `brotli` 静态库：确认 `ssoptimizer.native.windows.vcpkgRoot` 与 `ssoptimizer.native.windows.triplet=x64-mingw-static`（Windows 本机为 `x64-windows-static`）下已安装对应包。

## 3. 独立启动与运行期常见问题

### 3.1 `INCOMPATIBLE_GAME_BUILD: startup-optimization`（退出码 3）

- **现象**：启动器弹窗或控制台提示检测到“远行星号中文汉化版（优化测试版）”，拒绝启动。
- **原因**：`GameBuildCheck` 扫描到 `starfarer_obf.jar` 中静态写入了早期启动优化与动态字体/输入法补丁（如 `META-INF/starsector-optimization/`、`org/fossic/starsector/...`），与 SSOptimizer 存在底层重复改写，继续启动会触发 Mixin 崩溃。
- **处理**：更换为 FOSSIC 普通汉化版（黑体/宋体/综艺体）或官方英文版并解压到干净目录，重新解压 SSOptimizer，原有的 `saves/` 与 `mods/` 可直接复制保留。

### 3.2 不支持的游戏版本或缺少目标文件

- **现象**：提示“当前 SSOptimizer 不支持游戏版本 xxx”或缺少 `compiler-directives.json`。
- **处理**：确认游戏版本为 `0.98a-RC8` 或 `0.98.5a-RC10`，并确认 `ssoptimizer/targets/<游戏版本>/`（`obf` 包）或 `ssoptimizer/mappings/<游戏版本>.tiny.gz`（`dev` 包）完整存在；若为覆盖升级损坏，重新解压最新完整本体包。

### 3.3 覆盖升级后缺少白名单依赖

- **现象**：启动器报错“缺少运行依赖（请重新解压覆盖 SSOptimizer 安装包）”。
- **原因**：`agent.jar` 内置的 `META-INF/ssoptimizer-runtime-libs.list` 会核对 `ssoptimizer/lib/` 与 `ssoptimizer/game-lib/` 白名单，并自动清理旧版本残留 JAR；如果只替换了部分文件会导致清单校验失败。
- **处理**：将同一版本的 `SSOptimizer-Standalone-<版本>-windows-x64-obf.zip` 完整覆盖解压到游戏根目录（不会影响 `ssoptimizer/runtime/` 与 `ssoptimizer/work/`）。

### 3.4 配置文件编码或非 ASCII 路径问题

- **现象**：提示“无法按 UTF-8 读取 JVM 参数文件”或“无法按 UTF-8 读取游戏目录记录文件”。
- **处理**：将 `ssoptimizer/work/jvm.args`、`ssoptimizer/work/compiler-directives.json` 或 `ssoptimizer/work/game-dir.txt` 重新保存为 UTF-8（Windows 记事本带 BOM 也可识别），或直接删除损坏文件让启动器重新生成。
- 游戏安装在中文路径下时，`LaunchPathArgs` 会自动改用相对路径或在必要时将 `@argfile` 与编译器指令文件镜像到纯 ASCII 临时目录，一般无需手工干预。

### 3.5 字节码校验与 Mixin 签名不匹配

- **现象**：新增或修改 Mixin 后启动报 `InvalidInjectionException`，或在运行期出现类验证异常。
- **处理**：
  - Standalone 默认与原版 0.98.5 一致关闭字节码校验；开发期排查字节码生成或帧栈问题时，在 `jvm.args` 或 `-Pssoptimizer.runClient.jvmArgs` 中加入 `-Xverify:all`。
  - 核对目标签名在 `0.98.5a-RC10` 与 `0.98a-RC8` 两个版本中是否一致；如有差异需分别确认 `dev-resources/sources/` 与两个版本的 `verifySubsetReobf` 结果。

### 3.6 OpenGL 渲染诊断、阻塞与驱动排查

- 排查合批中断、上传开销或 GPU 耗时异常时，开启 `-Dssoptimizer.render.diagnosticsLog=true` 与 `-Dssoptimizer.render.gpuTimingLog=true`，或通过 SSO Profiler 选择 `detailed` 档位录制分析 `flare2d.*` / `sso.WaitTotal` 事件。
- 怀疑驱动对持久映射缓冲存在兼容缺陷时，临时添加 `-Dssoptimizer.render.disablePersistentBuffer=true` 验证非持久动态 VBO 路径；需核对指定帧前后缓冲画面与矩阵状态时，配置 `-Dssoptimizer.debug.framecapture.dir=<目录>`。
- Linux 下启动器默认设置 `mesa_glthread=false` 与 `__GL_THREADED_OPTIMIZATIONS=0`，避免驱动层多线程与分离渲染线程冲突。

## 4. 存档兼容性提示

- **地形 tile 压缩与原版互通**：`obf` 正式包会强制将 `BaseTiledTerrain` 与 `HyperspaceAutomaton` 写回原版 Deflate 格式，生成的存档可直接交回原版 Starsector 读取。仅在 `dev` 开发环境（`named` 命名空间）默认开启 `save.terrainZstd` 时会写出带 `SSOZ1:` 前缀的 Zstd 格式（原版无法直接读取，但 SSOptimizer 可无损读取新旧两种格式）。
- 如果需要在 `dev` 环境下写出原版可读的地形格式，请在游戏内「设置 -> SSOptimizer」或 `ssoptimizer/work/ssoptimizer.json` 中关闭 `save.terrainZstd` 后重新保存。
- **命名空间边界**：`obf` 正式包在游戏原始混淆命名空间中读写存档，并通过 `mixins.ssoptimizer.obf-save.json` 将清洗后的 `$sso$` 字段名还原为原版 XML 字段名；`dev` 开发包运行在 `named` 命名空间，切勿将 `dev` 写出的测试存档混入正式玩家存档。
