# SSOptimizer 独立版安装与发布

独立版从已有的 Starsector `0.98a-RC8` 或 `0.98.5a-RC10` 安装读取核心 JAR、资源和平台原生库。单个发行包同时包含两个版本的支持文件，启动器会自动识别游戏目录版本号并挂载对应的目标。游戏继续使用安装目录中的模组、启用列表、设置、存档、日志和截图。独立启动器不向 `mods/` 写入伪装模组目录或符号链接，所有启动器程序文件、内置字体、参数和缓存均位于独立的 `ssoptimizer/` 目录中。类加载规则见[独立启动设计](../../docs/design/standalone-runtime.md)。

## Windows

1. **首次安装**：下载 `SSOptimizer-Standalone-<版本>-windows-x64-obf-with-jdk.zip`（内含 Zulu Java 25），直接解压到已有 Starsector（`0.98a-RC8` 或 `0.98.5a-RC10`）游戏根目录。解压后游戏根目录会出现快捷启动脚本 `launch-ssoptimizer.bat` 以及 `ssoptimizer/` 子目录。
2. **启动与配置**：直接双击游戏根目录的 `launch-ssoptimizer.bat` 启动游戏；需要编辑 JVM 或 SSOptimizer 参数时运行 `ssoptimizer\Config.cmd`（打开 `ssoptimizer\work\jvm.args`）。
3. **后续升级**：下载不含 JDK 的本体包 `SSOptimizer-Standalone-<版本>-windows-x64-obf.zip`，直接解压覆盖到游戏根目录即可。已有的 `ssoptimizer\runtime\`（Java 25）和 `ssoptimizer\work\`（配置与缓存）会自动保留。

> 如将发布包解压在游戏目录之外，首次运行 `launch-ssoptimizer.bat` 时会提示选择一次游戏根目录，路径保存在 `ssoptimizer\work\game-dir.txt`。

## Linux 本机

暂存产物位于 `build/standalone/linux/<obf|dev>/`，顶层提供快捷入口 `launch-ssoptimizer.sh`，本体位于 `ssoptimizer/`。使用 `JAVA_HOME` 指定本机 x64 JDK 25，未设置时使用 `PATH` 中的 `java`。

```bash
./gradlew stageStandaloneLinuxObf -Pssoptimizer.native.target=linux
build/standalone/linux/obf/launch-ssoptimizer.sh --game '/你的/Starsector目录'
```

默认同时打包 `0.98.5a-RC10` 与 `0.98a-RC8` 两个目标（在 `local.properties` 中通过 `starsector.gameDir` 与 `starsector.gameDir.098` 配置对应游戏目录，或通过 `-Pstandalone.targets=windows-0985-rc10` 仅打包单个目标）。`obf` 包的目标文件位于 `ssoptimizer/targets/<游戏版本>/`，`dev` 包的映射文件位于 `ssoptimizer/mappings/<游戏版本>.tiny.gz`。

开发者调试使用 `stageStandaloneLinuxDev`：

```bash
./gradlew stageStandaloneLinuxDev -Pssoptimizer.native.target=linux
build/standalone/linux/dev/launch-ssoptimizer.sh --game '/你的/Starsector目录'
```

- 启动器支持 `launch`（默认）、`prepare`、`config` 以及 `--no-sso`（跳过加载 SSOptimizer 负载，用于纯原版对照），`--` 后参数直接传给游戏。
- 再次运行暂存任务时，`ssoptimizer/work/`（含 `jvm.args` 与两层 dev 缓存）会自动保留。
- dev 缓存分为游戏核心层（`work/cache/dev/game/`）与单模组增量层（`work/cache/dev/mods/`）；修改 SSOptimizer 代码重新构建不会使 dev 缓存失效，更新单个模组只增量重映射该模组。

原生 Linux 发行版使用独立的混淆符号。为原生 Linux ABI 构建时，通过 `-Pssoptimizer.obfGameDir` 和 `-Pssoptimizer.mapping` 指定对应输入，并通过 `-Pstandalone.gameAbi`（以及非内置 ABI 时的 `-Pstandalone.gameVersion`）标记产物目标。[RC8 兼容记录](../../docs/design/standalone-rc8-java25.md)

## 构建发布包

在配置了 Windows x64 native 工具链的机器上运行：

```bash
# 本体包（不含 JDK，用于覆盖升级）
./gradlew packageStandaloneWindowsObf -Pssoptimizer.native.target=windows -Pstarsector.platform=windows
./gradlew packageStandaloneWindowsDev -Pssoptimizer.native.target=windows -Pstarsector.platform=windows

# 含 Zulu Java 25 完整包（用于首次安装）
./gradlew packageStandaloneWindowsObfWithJdk -Pssoptimizer.native.target=windows -Pstarsector.platform=windows
./gradlew packageStandaloneWindowsDevWithJdk -Pssoptimizer.native.target=windows -Pstarsector.platform=windows
```

ZIP 输出位于 `build/distributions/`，默认版本号取项目版本，也可通过 `-Pstandalone.version=<版本>` 指定。重新分发随包的 Zulu JDK 时须保留供应商许可证。参见 [obf 与 dev 构建说明](../../docs/design/obf-release-reobf.md)。
