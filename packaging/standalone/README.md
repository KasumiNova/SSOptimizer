# SSOptimizer 独立版安装与发布

独立版直接从已有的 Starsector `0.98.5a-RC10` 或 `0.98a-RC8` 安装读取核心 JAR、资源和平台辅助原生库（如 JInput），并随包内置 Java 25 运行依赖、`LWJGL 3.4.2 + LWJGLY 2.9.0 + SDL3`、`XStream 1.4.21` 与官方配套 `SSOMod`。单个发行包同时包含两个游戏版本的支持文件，启动器会在启动时读取 `Version.class` 自动识别游戏版本号并挂载对应目标。

游戏继续使用原安装目录中的模组、启用列表、设置、存档、日志和截图。独立启动器不向游戏 `mods/` 写入伪装模组目录或符号链接，所有启动器程序文件、扩展模组（`ssoptimizer/mods/`）、内置字体、参数和缓存均位于独立的 `ssoptimizer/` 目录中。架构与类加载规则见 [独立启动设计](../../docs/design/standalone-runtime.md)。

> **兼容性提示**：请务必安装在官方英文版或 FOSSIC **普通汉化版**（黑体版 / 宋体版 / 综艺体版）上。请勿安装在旧版中文汉化「优化测试版（startup-optimization）」上；启动器内置的 `GameBuildCheck` 检测到该版本时会主动拦截并提示更换本体（退出码 `3`），原有的 `saves/` 与 `mods/` 可直接复制到干净目录保留。

## Windows 安装与使用

1. **首次安装**：下载 `SSOptimizer-Standalone-<版本>-windows-x64-obf-with-jdk.zip`（内含 Zulu Java 25），直接解压到已有 Starsector（`0.98.5a-RC10` 或 `0.98a-RC8`）游戏根目录。解压后游戏根目录会出现快捷启动脚本 `launch-ssoptimizer.bat` 以及 `ssoptimizer/` 子目录。
2. **启动与配置**：直接双击游戏根目录的 `launch-ssoptimizer.bat` 启动游戏；需要编辑 JVM 或 SSOptimizer 启动参数时运行 `ssoptimizer\Config.cmd`（会先同步默认配置，再用记事本打开 `ssoptimizer\work\jvm.args`）。常规优化开关也可以在游戏内「设置 -> SSOptimizer」界面或 `ssoptimizer\work\ssoptimizer.json` 中调整。
3. **后续升级**：下载不含 JDK 的本体包 `SSOptimizer-Standalone-<版本>-windows-x64-obf.zip`，直接解压覆盖到游戏根目录即可。已有的 `ssoptimizer\runtime\`（Java 25）和 `ssoptimizer\work\`（配置与缓存）会自动保留，启动器首次运行时还会依据内置依赖白名单自动清理 `ssoptimizer\lib\` 与 `ssoptimizer\game-lib\` 中的旧版残留 JAR。

> 如将发布包解压在游戏目录之外，首次运行 `launch-ssoptimizer.bat` 时会弹出目录选择框让你选择一次游戏根目录，路径保存在 `ssoptimizer\work\game-dir.txt`。

## Linux 本机暂存与运行

暂存产物位于 `build/standalone/linux/<obf|dev>/`，顶层提供快捷入口 `launch-ssoptimizer.sh`，本体位于 `ssoptimizer/`。运行时优先使用 `ssoptimizer/runtime/bin/java`，其次使用 `JAVA_HOME` 指定的本机 x64 JDK 25，未设置时使用 `PATH` 中的 `java`。

```bash
./gradlew stageStandaloneLinuxObf
build/standalone/linux/obf/launch-ssoptimizer.sh --game '/你的/Starsector目录'
```

默认同时打包 `0.98.5a-RC10` 与 `0.98a-RC8` 两个目标。构建期会通过 `FetchVanillaGameJarsTask` 自动按需提取并缓存两套官方原版核心 JAR（如直连较慢可配置 `-Pssoptimizer.downloadMirror=fossic`），无需预先手工摆放原版安装；如需使用本地目录覆盖，可在 `local.properties` 中配置 `ssoptimizer.obfGameDir` 与 `ssoptimizer.obfGameDir.098`，或通过 `-Pstandalone.targets=windows-0985-rc10` 仅打包单个目标。`obf` 包的目标文件位于 `ssoptimizer/targets/<游戏版本>/`，`dev` 包的映射文件位于 `ssoptimizer/mappings/<游戏版本>.tiny.gz`。

开发者调试使用 `stageStandaloneLinuxDev`（需要对应目标的全量映射；如仅使用仓库内置子集临时试跑，可附加 `-Pssoptimizer.allowSubsetDev=true`）：

```bash
./gradlew stageStandaloneLinuxDev
build/standalone/linux/dev/launch-ssoptimizer.sh --game '/你的/Starsector目录'
```

常用启动器参数（Linux 与 Windows 脚本一致）：

- 子命令：`launch`（默认）、`prepare`（仅准备缓存与启动清单）、`config`（初始化或同步 `work/jvm.args` 与 `compiler-directives.json`）。
- `--no-sso`：跳过加载 SSOptimizer 优化载荷与 `SSOMod`，关闭渲染线程分离，用于纯原版对照排障。
- `--direct`：跳过统一进程中的启动器界面，直接进入游戏。
- `-- <游戏参数...>`：原样传递给游戏入口的额外参数。
- 再次运行暂存任务时，`ssoptimizer/work/`（含 `jvm.args`、`ssoptimizer.json` 与两层 `dev` 缓存）和 `ssoptimizer/runtime/` 会自动保留。
- `dev` 缓存分为游戏核心层（`work/cache/dev/game/`）与单模组增量层（`work/cache/dev/mods/`）；修改 SSOptimizer 代码重新构建不会使 `dev` 缓存失效，更新单个模组只增量重映射该模组。

原生 Linux 游戏发行版使用独立的混淆符号。为原生 Linux ABI 构建时，通过 `-Pssoptimizer.obfGameDir` 和 `-Pssoptimizer.mapping` 指定对应输入，并通过 `-Pstandalone.gameAbi`（以及无法从 ABI 后缀推断版本时的 `-Pstandalone.gameVersion`）标记产物目标。参见 [Starsector 与 Java 25 兼容记录](../../docs/design/standalone-rc8-java25.md)。

## 构建 Windows 发布包

支持在 **Windows x64 本机**（MSVC + `vcpkg` `x64-windows-static`）或 **Linux x64 主机交叉编译**（`llvm-mingw` + `vcpkg` `x64-mingw-static`，由 `WindowsCrossToolchain` 自动解析，首次会自动运行 `prepareStandaloneWindowsJdk` 获取 Windows `jni_md.h`）直接构建 Windows 发布包。构建前建议先运行 `./gradlew doctor` 核对工具链状态：

```bash
# 本体包（不含 JDK，用于覆盖升级；也可用快捷任务 ./gradlew packageReleaseZips 构建 obf 本体包）
./gradlew packageStandaloneWindowsObf
./gradlew packageStandaloneWindowsDev

# 含 Zulu Java 25 完整包（用于首次安装）
./gradlew packageStandaloneWindowsObfWithJdk
./gradlew packageStandaloneWindowsDevWithJdk
```

- ZIP 输出位于 `build/distributions/`，默认版本号取根项目版本（`v0.9.4`），也可通过 `-Pstandalone.version=<版本>` 覆盖。
- 随包 Windows JDK 默认自动下载缓存 Zulu JDK 25，也可通过 `-Pstandalone.windowsJdk=<本地JDK目录>` 或 `-Pstandalone.windowsJdkZip=<本地ZIP路径>` 指定本地来源；重新分发随包的 Zulu JDK 时须保留供应商许可证。
- 详细构件布局、重混淆机制与公开最小子集验证见 [obf 正式包与 dev 开发包](../../docs/design/obf-release-reobf.md)。
