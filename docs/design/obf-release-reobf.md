# 双版本 obf 正式包与 dev 开发包

> 适用版本：`v0.9.3`（单包同时支持 Starsector `0.98.5a-RC10` 与 `0.98a-RC8`）

SSOptimizer 的源码面向 `named` 游戏命名空间编写。玩家使用多版本 `obf` 正式包，开发者使用 `dev` 开发包。两种包都直接读取已有游戏安装中的核心 JAR、资源、模组与玩家数据，并在启动时根据 `Version.class` 自动匹配目标版本。安装与打包命令见 [安装与发布说明](../../packaging/standalone/README.md)。

## 1. 发行构件矩阵

| 构件 | 发行范围 | 游戏符号与内部布局 |
| --- | --- | --- |
| `SSOptimizer-Standalone-<版本>-windows-x64-obf-with-jdk.zip` | Windows x64 首次安装（含 Zulu Java 25） | 内置 `ssoptimizer/targets/0.98.5a-RC10/` 与 `ssoptimizer/targets/0.98a-RC8/`，每个目录含重混淆后的 `payload.jar`、`sso-host-standalone-obf.jar` 与 `compiler-directives.json`。玩家端不含任何 Tiny 映射、游戏 JAR 或转换后的游戏 JAR。 |
| `SSOptimizer-Standalone-<版本>-windows-x64-obf.zip` | Windows x64 本体更新（不含 JDK，直接覆盖解压） | 同上；解压覆盖时保留已有 `ssoptimizer/runtime/` 与 `ssoptimizer/work/`，下次启动由 `RuntimeLibraryManifest` 自动清理旧版残留 JAR。 |
| `SSOptimizer-Standalone-<版本>-windows-x64-dev[-with-jdk].zip` | 本地开发与调试 | `ssoptimizer/payload.jar` 与 `ssoptimizer/lib/sso-host-standalone-*.jar` 保持 `named` ABI，附带 `ssoptimizer/mappings/<游戏版本>.tiny.gz` 全量映射。 |

除目标版本目录差异外，两种发行包均包含统一的公共层：

- `ssoptimizer/agent.jar`（含 `META-INF/ssoptimizer-runtime-libs.list` 运行依赖白名单与 `Class-Path`）
- `ssoptimizer/lib/`（补丁版 `RetroFuturaBootstrap-1.0.12.jar`、`sso-util`、`stride`、`flare2d`、`flare2d-glbridge`、`sso-obf` 或 `sso-remap`、`LWJGL 3.4.2` + `LWJGLY 2.9.0` 及其他锁定依赖）
- `ssoptimizer/game-lib/`（`sso-json`、`XStream 1.4.21`、`xmlpull 1.1.3.1`、`mxparser 1.2.2`）
- `ssoptimizer/mods/`（内置 `SSOptimizer-GraphicsLib.jar`、`SSOptimizer-FWLib.jar`、`SSOptimizer-MagicLib.jar`）
- `ssoptimizer/fonts/`（内置 TTF 字体及许可证）
- `ssoptimizer/native/<platform>/`（5 个模块原生库：`render`、`loading`、`texcompress`、`font`、`ime`）

## 2. 构建期重混淆（`gradle/reobf.gradle.kts` 与 `:tools:reobf`）

执行 `./gradlew reobfRelease` 会为选定的全部目标（默认 `windows-0985-rc10` 与 `windows-rc8`，可通过 `-Pstandalone.targets=...` 收窄）分别运行三类任务：

1. **`reobfPayload` / `reobfPayload_<shortId>`**：将 `:modules:platform:sso-app:standalonePayload` 重混淆到 `build/reobf/<abi>/payload.jar`。
2. **`reobfHost` / `reobfHost_<shortId>`**：将 `:modules:platform:sso-host-standalone:obfJar` 重混淆到 `build/reobf/<abi>/host.jar`（暂存阶段重命名为 `sso-host-standalone-obf.jar`）。
3. **`reobfCompilerDirectives` / `reobfCompilerDirectives_<shortId>`**：使用 `CompilerDirectivesReobf` 将 `compiler-directives-named.json` 中的 `named` 方法签名投影为目标 `obf` 签名，输出 `build/reobf/<abi>/compiler-directives.json`。针对 Windows 版 HotSpot `MethodMatcher::parse_method_pattern` 限制（单段上限 255 UTF-8 字节且拒绝非 ASCII 字节），工具会自动执行长度截断与纯 ASCII 通配符转换，确保整份指令文件可正常加载。

### 2.1 `ReobfMain` 转换细节

- 使用 TinyRemapper `0.14.0` 加 `MixinExtension` 对项目类（`github/kasuminova/ssoptimizer/**` 与 `ssoptimizer/standalone/**`）执行 `named -> obf` 重混淆，同时经 `MixinSymbols` 改写 Mixin 别名并编码结构化选择器，经 `RuntimeStrings` 改写 ASM 中直接使用的游戏符号字符串。
- 在执行前核对 `starfarer_obf.jar` 的 `Version.class`，防止把错误版本的原版游戏 JAR 混入目标 ABI 构建。
- 写出归档时自动剔除编译期常量类 `GameClassNames`、`GameMemberNames`、`GameMixinSignatures`，并在 `MANIFEST.MF` 中标记 `SSOptimizer-Namespace: obf`。

### 2.2 公开最小子集与全量映射的关系

- 公开 Git 仓库自带 `mappings/windows-0985-rc10-subset.tiny.gz` 与 `mappings/windows-rc8-subset.tiny.gz` 两份由 `:tools:mapping-subset` 投影生成的最小子集映射，经 `./gradlew verifySubsetReobf` 验证与私有全量映射产出的 `payload.jar`、`host.jar`、`compiler-directives.json` 逐字节完全等价。因此 `obf` 正式包在公开仓库环境下也可完整重现构建。
- `dev` 开发包由于需要在运行期重映射整个游戏本体和任意第三方模组，`prepareStandaloneMapping` 默认要求目标版本的**全量映射**；未提供全量映射时构建会直接报错（仅在明确传入 `-Pssoptimizer.allowSubsetDev=true` 时允许用公开子集做临时本地调试）。详见 [Mapping 工作流](dev-environment-mapping-workflow.md)。

Windows 与原生 Linux 游戏发行版的混淆符号并不相同。目标 ABI 由构建输入（`-Pstandalone.gameAbi`、`-Pssoptimizer.obfGameDir`、`-Pssoptimizer.mapping`）决定，宿主操作系统只决定原生库与 JDK 目标平台，不用于推断游戏符号。

## 3. 运行期名称规范化与两层 `dev` 缓存

- **`obf` 模式按需规范化**：通过 RFB 获取原版游戏类，在 Mixin 读取目标与 JVM 定义前经 `sso-obf`（`ObfClasses`）对非法 JVM 成员名（如 `new.super`、`do.new`）做统一 `$sso$<sha256>` 编码，修复空局部变量调试名，并保留合法符号与 Java 关键字成员名。运行期反射访问经 `ObfReflectionNames` 翻译，战役存档 XML 经 `mixins.ssoptimizer.obf-save.json`（`CampaignSaveNamesMixin` + `SaveMemberMapperMixin`）将 `$sso$` 字段名还原为原版名称。
- **`dev` 模式两层增量缓存**：`sso-remap`（`ArchivePreparation`）维护游戏核心层（`work/cache/dev/game/`）与单模组增量层（`work/cache/dev/mods/`）两层独立缓存，以零压缩 JAR 形式保存在本地以加快冷启动与类加载，并对类名字面量、成员名比较与反射调用做泛用修复；已标记 `named` 的归档直接挂载。修改 SSOptimizer 代码重新构建不会令这两层缓存失效。

更多关于 Java 25 类格式实测与兼容处理的记录，见 [JVMS 名称规则](https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-4.html#jvms-4.2)、[Starsector 与 Java 25 兼容记录](standalone-rc8-java25.md) 与 [独立启动设计](standalone-runtime.md)。

## 4. 存档与跨版本升级兼容

读取和保存均直接使用现有游戏安装的 `saves/` 目录，切换入口或覆盖升级不执行任何存档迁移。`obf` 正式包在游戏原始混淆命名空间读写存档、透明还原原版字段名，并始终强制以原版 Deflate 格式写入地形瓦片，生成的存档可直接交回原版 Starsector 读取；仅 `dev` 开发包默认开启 `save.terrainZstd`（`SSOZ1:` 前缀），若需在 `dev` 下输出原版可读存档，可在游戏设置或 `ssoptimizer/work/ssoptimizer.json` 中关闭 `save.terrainZstd`（见 [开发环境故障排查手册](dev-environment-troubleshooting.md)）。
