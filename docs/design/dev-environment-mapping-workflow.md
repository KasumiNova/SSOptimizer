# SSOptimizer Mapping 工作流

> 适用版本：`v0.9.3`（自维护 `build-logic/` 双版本 ABI 映射体系）

SSOptimizer 的源码全部面向 `named` 游戏命名空间编写。仓库内置的 `build-logic` 插件（`sso.mapping`、`sso.game-workspace`）配合 `:tools:mapping-subset` 与 `:tools:reobf`，完整负责原版核心 JAR 提取、映射解析、编译期 `named` 工作区生成、公开最小子集维护以及发布期 `obf` 重混淆，不再依赖任何外部 `SourceSector` 或 `NanoForge` 仓库。

## 1. 双游戏版本 ABI 支持

项目在 `build-logic/src/main/kotlin/sso/GameTarget.kt` 中内置两个目标版本，默认同时纳入独立版多目标打包：

| 目标 ABI（`abi`） | 游戏版本（`version`） | 短标识（`shortId`） | 公开最小子集路径 |
| --- | --- | --- | --- |
| `windows-0985-rc10`（默认主 ABI） | `0.98.5a-RC10` | `0985` | `mappings/windows-0985-rc10-subset.tiny.gz` |
| `windows-rc8` | `0.98a-RC8` | `098` | `mappings/windows-rc8-subset.tiny.gz` |

- 通过 `-Pssoptimizer.gameAbi=<abi>`（或 `-Pstandalone.gameAbi`、环境变量 `SSOPTIMIZER_GAME_ABI`、`local.properties`）可切换主编译 ABI，默认为 `windows-0985-rc10`。
- 通过 `-Pstandalone.targets=windows-0985-rc10`（支持 `abi`、`shortId` 或 `version` 逗号分隔）可限定打包目标集合。
- 若为原生 Linux 发行版等非内置 ABI 构建，需同时传入 `-Pstandalone.gameAbi=<自定义ABI>`，以及无法从 ABI 后缀推断版本时的 `-Pstandalone.gameVersion=<版本号>`。

## 2. 三级映射解析规则

`MappingPlugin.resolveMappingForTarget` 对每个目标 ABI 按以下优先级解析 Tiny v2 映射（要求 `obf -> named` 命名空间，同时支持 `.tiny` 与 `.tiny.gz`）：

1. **目标专属显式路径**：Gradle 属性 `ssoptimizer.mapping.<abi>`、`ssoptimizer.mapping.<shortId>`、`standalone.mapping.<abi>`、`standalone.mapping.<shortId>`，或环境变量 `SSOPTIMIZER_MAPPING_<ABI>`、`SSOPTIMIZER_MAPPING_<SHORTID>`，或 `local.properties` 同名键。
2. **主 ABI 显式路径**（仅针对当前主 ABI）：`ssoptimizer.mapping`、`standalone.mapping` 或环境变量 `SSOPTIMIZER_MAPPING`。
3. **显式配置的私有映射目录**：`ssoptimizer.privateMappingDir`（或环境变量 `SSOPTIMIZER_PRIVATE_MAPPING_DIR`、`local.properties`），在目录中依次查找 `mappings/<abi>.tiny.gz`、`mappings/<abi>.tiny`、`<abi>.tiny.gz`、`<abi>.tiny`（对 `windows-rc8` 还兼容 `mappings-named.tiny`）。配置了目录但未找到匹配文件时直接报错。
4. **自动探测同级私有映射仓库**：检查同级目录 `../SSOptimizer-Mappings` 中的上述候选路径。
5. **本地 `.dev/mappings/` 目录**：检查仓库根目录 `.dev/mappings/`（被 Git 忽略）中的候选路径。
6. **公开仓库内置最小子集**：使用仓库自带的 `mappings/<abi>-subset.tiny.gz`。

执行 `./gradlew doctor` 可以直接看到当前主 ABI 与所有选定目标实际命中的映射路径及 `subset=true|false` 状态。

## 3. 原版 JAR 获取与 `named` 编译工作区

1. **按需提取原版核心 JAR（`FetchVanillaGameJarsTask`）**：
   - 对内置目标，构建期默认从官方 Windows NSIS 安装包或 FOSSIC 镜像提取 `starfarer_obf.jar`、`starfarer.api.jar`、`fs.common_obf.jar`、`fs.sound_obf.jar` 及游戏依赖 JAR，缓存到 `~/.gradle/caches/ssoptimizer/game-jars/<abi>/`（可通过 `ssoptimizer.gameCacheDir` 覆写），并核验 4 个核心 JAR 的 SHA-256。
   - 镜像策略可通过 `ssoptimizer.downloadMirror`（`auto` 优先官方失败切 FOSSIC、`official` 仅官方、`fossic` 优先 FOSSIC）调整。
   - 若要改用本地已有的游戏核心目录（如离线构建或自定义 Linux ABI），可设置 `ssoptimizer.obfGameDir`（主目标）或 `ssoptimizer.obfGameDir.<shortId>`（次目标，如 `ssoptimizer.obfGameDir.098`）。
2. **生成 `named` 核心 JAR 与自动反编译 `sources.jar`（`PrepareNamedGameJarsTask` / `NamedGameMavenCache`）**：
   - 任务名为主目标 `:prepareNamedGameJars` 与次目标 `:prepareNamedGameJars_<shortId>`。
   - 使用 TinyRemapper `0.14.0` 执行 `obf -> named` 重映射，再通过 `GameBytecodeSanitizer` 将非法 JVM 成员名清洗为 `$sso$<sha256>`、修复空局部变量调试名与内部类属性、内联 Java 5 之前的 JSR 指令。
   - 主目标在本地开发环境默认开启自动反编译（`ssoptimizer.deobfSources=true`，CI 环境 `CI=true` 时默认关闭，支持 `-Pssoptimizer.deobfSources=true|false` 或环境变量 `SSOPTIMIZER_DEOBF_SOURCES` 覆盖）：通过 Vineflower 自动为 4 个 `named` 核心 JAR 产出 `-sources.jar`，并按内容寻址版本号发布到本地共享 Maven 仓库 `~/.gradle/caches/ssoptimizer/named-maven`（同时保留单 JAR 级源码缓存 `~/.gradle/caches/ssoptimizer/sources-cache`，并在运行 `:prepareNamedGameJars` 时同步至 `build/game-workspace/<abi>/named/` 与 `build/game-workspace/<abi>/sources/`）。
   - 所有业务模块经 `sso.java-module` 自动消费本地 Maven 仓库中的 `starsector.named:*` 坐标并开启 `idea.module.isDownloadSources = true`；在 Gradle Sync 或编译解析依赖前自动按需物化，IDE 同步即可直接绑定 `-sources.jar` 并全量索引反编译源码（映射更新时版本号自动变化，无需清理缓存）。
3. **导出 `dev-resources/sources/` 参考源码**：
   - 如需将 4 个 `-sources.jar` 同步到工作区 `dev-resources/sources/` 便于外部工具翻阅，可执行 `./gradlew decompileDependencies`；该任务直接复用共享单 JAR 反编译缓存，不重复反编译。

## 4. 公开最小子集维护与等价验证

公开 Git 仓库严禁提交全量游戏映射，仅保留由 `:tools:mapping-subset` 自动投影生成的最小子集文件（`mappings/windows-0985-rc10-subset.tiny.gz` 与 `mappings/windows-rc8-subset.tiny.gz`）。

### 4.1 投影更新子集

在已配置全量映射的机器上，每当新增对游戏类或成员的引用、修改 Mixin/ASM 目标或更新 `compiler-directives-named.json` 后，按目标 ABI 分别执行：

```bash
# 更新主目标 windows-0985-rc10 的公开最小子集
./gradlew updateSubsetMapping

# 切换到 windows-rc8 更新 0.98a-RC8 的公开最小子集
./gradlew updateSubsetMapping -Pssoptimizer.gameAbi=windows-rc8
```

`updateSubsetMapping` 会扫描以下全部字节码与配置输入，并沿游戏类继承图补全重写链，确保所有引用都具备完整映射：

- `:modules:platform:sso-app:standalonePayload`
- `:modules:platform:sso-host-standalone:obfJar`
- 主要功能与平台模块的 `testClasses` 以及 `:modules:features:sso-save:saveBenchClasses`
- `modules/platform/sso-standalone/src/main/resources/ssoptimizer/compiler-directives-named.json`

### 4.2 逐字节等价性验证

子集更新后，必须执行 `verifySubsetReobf` 校验公开子集与全量映射的重混淆产物完全等价：

```bash
./gradlew verifySubsetReobf
./gradlew verifySubsetReobf -Pssoptimizer.gameAbi=windows-rc8
```

该任务会分别使用全量映射与公开最小子集，对 `payload.jar`、`host.jar` 运行 `ReobfMain`，对 `compiler-directives-named.json` 运行 `CompilerDirectivesReobf`，随后使用 `MappingSubsetMain verify-reobf` 逐类、逐字节核对两份产物零差异。

## 5. Standalone `dev` 与 `obf` 对映射的不同要求

- **`obf` 正式包构建**：在构建机执行 `reobfRelease`，使用解析到的映射（全量映射或已通过 `verifySubsetReobf` 的公开子集均可）将 SSOptimizer 重混淆为目标版本 ABI。生成的玩家包不携带任何 `.tiny.gz` 文件。
- **`dev` 开发包暂存与 `runClient`**：运行期需要将整个游戏核心 JAR 和启用模组重映射为 `named`，因此 `prepareStandaloneMapping` 默认要求**全量映射**。若当前仅解析到公开最小子集，任务会中止并提示配置全量映射路径；仅在本地临时调试确需使用子集时，才可显式传入 `-Pssoptimizer.allowSubsetDev=true`。

## 6. 符号常量与命名维护规范

- 游戏类名、成员名与 Mixin 签名统一登记在 `sso-core` 的 `GameClassNames`、`GameMemberNames`、`GameMixinSignatures` 中；这些编译期常量类在 `ReobfMain` 生成 `obf` 产物时会被剔除，避免将未混淆符号带入发行包。
- 删除功能或调整注入点后，需同步清理上述常量表中的零引用条目。
- 在私有全量映射仓中新增人工命名时，保持类名语义清晰、方法名以动词开头、字段名表达状态，不要占用自动生成的占位前缀，并附带反编译签名证据与版本对照记录。
