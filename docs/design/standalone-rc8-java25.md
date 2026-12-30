# Starsector（0.98a-RC8 / 0.98.5a-RC10）与 Java 25 兼容记录

> 适用版本：`v0.9.3`

Starsector `0.98a-RC8` 官方发行版内置 Java 17，`0.98.5a-RC10` 同样面向原版捆绑运行时分发；SSOptimizer 独立启动统一运行在 **Java 25（x64）** 之上，并通过同一发行包同时支持 `0.98.5a-RC10` 与 `0.98a-RC8`。Windows 英文版、Windows 普通汉化版与原生 Linux 版的游戏核心类存在混淆符号差异，Linux 上运行 Windows 来源游戏 JAR 时仍使用 Windows 游戏符号，而平台原生库始终由宿主操作系统决定。[0.98a 官方发行说明](https://fractalsoftworks.com/2025/03/27/starsector-0-98a-release/)

## 1. Java 25 入口实测与非法 JVM 标识符修复

早期使用 OpenJDK 25.0.5 以 `--dry-run -Xverify:all` 仅解析 `com.fs.starfarer.StarfarerLauncher` 的实测结果表明，原版混淆归档中的非法成员标识符会在类格式解析阶段直接触发错误：

| 游戏字节码 | `--dry-run -Xverify:all` 结果 |
| --- | --- |
| Windows 英文 `0.98a-RC8` obf | `ClassFormatError`，入口含非法方法名 `new.super`。 |
| 原生 Linux 英文 `0.98a-RC8` obf | `ClassFormatError`，入口含非法方法名 `do.new`。默认 JVM 校验也会拒绝。 |
| Windows 来源 `named` 游戏 | 入口通过解析。 |

此外，部分普通汉化样本还包含空的 `LocalVariableTable` 调试名。无论在 `0.98a-RC8` 还是 `0.98.5a-RC10` 上，只替换 XStream 或 Janino 都无法解决类格式错误，必须在类定义进入 JVM 之前完成字节码规范化：

- **统一清洗算法**：`sso-util` 的 `JvmMemberNames`、`sso-obf` 的 `ObfClasses`、`sso-remap` 的 `BytecodeRepair` 与构建期 `GameBytecodeSanitizer` 共用同一判定与编码规则。包含 `.`、`;`、`[`、`/`（以及方法名中的 `<`、`>`，`<init>` 与 `<clinit>` 除外）或空字符串的成员名会被一致地重写为 `$sso$<sha256>`，同时修复空局部变量名与旧版 JSR 指令，保留所有合法标识符与 Java 关键字成员名。
- **字节码校验默认值**：与原版 Starsector `0.98.5` 保持一致，`GameProcess` 与 `JvmSettings` 默认传入 `-XX:-BytecodeVerificationLocal` 与 `-XX:-BytecodeVerificationRemote`（避免校验器提前解析未执行分支导致脚本沙盒误报），但它们位于用户参数之前，开发或验证时可在 `jvm.args` 中添加 `-Xverify:all` 强制开启全部字节码校验。

## 2. Java 25 模块开放与运行时参数

为满足游戏、XStream 反射序列化、Janino 脚本、LWJGL 3 原生访问与 JDK Attach API 的需要，独立启动默认注入以下 Java 25 参数：

- `--enable-native-access=ALL-UNNAMED`（消除 Java 25 对 JNI / FFM 原生访问的受限告警）
- `--add-opens`：`java.base/java.lang`、`java.lang.invoke`、`java.lang.reflect`、`java.lang.ref`、`java.io`、`java.nio`、`java.text`、`java.util`、`java.util.concurrent`、`java.util.concurrent.atomic`、`java.util.concurrent.locks`、`sun.nio.ch`、`jdk.internal.ref`、`java.desktop/java.awt`、`java.desktop/java.awt.font`
- `--add-exports`：`java.base/jdk.internal.misc`、`java.base/jdk.internal.ref`、`java.base/sun.nio.ch`
- `-Djdk.attach.allowAttachSelf=true` 与 `-XX:+EnableDynamicAgentLoading`（与原版 0.98.5 一致，避免使用 Attach API 的模组与 `sso-debug` 报错）
- `-Djdk.xml.maxElementDepth=10000`（支持深层战役存档 XML）与 `-Djava.util.Arrays.useLegacyMergeSort=true`（兼容旧版不满足严格弱序的比较器）
- `--enable-preview`、`-XX:+UseZGC` 与 `-XX:+UseCompactObjectHeaders`

## 3. 核心依赖与运行期兼容机制

| 部件 | 当前基线与兼容处理 |
| --- | --- |
| **XStream 序列化** | 启动器在 `ssoptimizer/game-lib/` 内置 `XStream 1.4.21`、`xmlpull 1.1.3.1` 与 `mxparser 1.2.2` 作为默认基线，也支持通过环境变量 `SSO_XSTREAM` 覆写路径。 |
| **Java 25 Hidden Class Lambda** | Java 25 的 Lambda 为 Hidden Class，原版 XStream 1.4.21 无法识别；`XStreamLambdaMixin` 拦截 `Types.isLambdaType(Class)`，对 `isSynthetic() && isHidden()` 且类名匹配 `$$Lambda` 的类型直接返回 `true`。 |
| **XStream 安全与集合限制** | `XStreamCompatMixin` 在构造末尾将 `collectionUpdateLimit` 置为 `0`，并覆写 `setupSecurity()` 添加 `AnyTypePermission.ANY`，解决深层集合与模组自定义类型序列化被拦截的问题。 |
| **`obf` 存档字段名还原** | `obf` 模式下加载 `mixins.ssoptimizer.obf-save.json`（`CampaignSaveNamesMixin` + `SaveMemberMapperMixin`），在读写战役存档 XML 时把清洗后的 `$sso$` 字段名与原版混淆字段名双向映射，保持与原版存档格式一致。 |
| **LWJGL 3.4.2 + LWJGLY + SDL3** | 不再依赖游戏自带的 LWJGL 2 原生库；启动器在 `ssoptimizer/lib/` 随包分发 `LWJGL 3.4.2`（`lwjgl`、`lwjgl-opengl`、`lwjgl-openal`、`lwjgl-sdl` 及平台 natives）与 `LWJGLY 2.9.0`。RFB 系统域通过 `LwjglyMergeTransformer` 合并 LWJGL 2 兼容接口，并通过 `SdlWindowBridge` 接管 SDL3 窗口与输入状态。 |
| **OpenCL 降级兼容** | LWJGL 3 不再提供旧版 `org.lwjgl.opencl.CL` 绑定；RFB 系统域的 `OpenClFallbackTransformer`（`OpenClFallbackPatcher`）将 `CL.isCreated()` 改写为返回 `false`、`CL.create()` 改写为抛出 `LWJGLException("OpenCL is not supported under LWJGL 3")`，使探测 OpenCL 的第三方模组优雅回退到 CPU 或 OpenGL 路径。 |
| **RFB 1.0.12 委派补丁** | 构建期由 `packaging/standalone/PatchRfbDelegation.java` 修补 `RetroFuturaBootstrap-1.0.12.jar` 中的 `RfbSystemClassLoader` 与 `LaunchClassLoader`：补充 `findLoadedClass` 查询以识别绕过 RFB 缓存定义的动态内存类、覆写 `getURLs()` 隐藏静默挂载源、打通系统域与游戏域的资源回退和类查找回退，并在 `appendToClassPathForInstrumentation` 时清空负缓存（`rfb$clearNegativeCaches()`）。 |
| **Janino / JInput / 音频 / XML / 日志** | 继续读取游戏核心目录中的 `janino.jar`、`commons-compiler*.jar`、`jinput.jar`（配合 `-Dnet.java.games.input.librarypath`）、`jogg`、`jorbis`、`txw2`、`jaxb-api` 与 `webp-imageio`；系统域使用 Log4j `2.25.2` 及其 `log4j-1.2-api` / `log4j-slf4j2-impl` 桥接，保留原版日志位置与配置。 |

## 4. 旧版汉化“优化测试版”不兼容拦截

早期社区流出的中文汉化“优化测试版”（startup-optimization）在 `starfarer_obf.jar` 内静态植入了旧版启动优化、动态字体和输入法类（如 `META-INF/starsector-optimization/`、`org/fossic/starsector/...`），与 SSOptimizer 存在底层重复改写。独立启动器在启动前通过 `GameBuildCheck` 主动识别并阻止在此本体上加载 SSOptimizer（退出码 `3`，除非显式传入 `--no-sso`），引导玩家改用普通汉化版或官方英文版。

## 5. 回归验证范围

版本与 Java 25 兼容性验证覆盖：双版本（`0.98.5a-RC10` 与 `0.98a-RC8`）入口解析、重混淆子集等价校验（`verifySubsetReobf`）、实际战役存档读档与写档往返（`save_load_cycle` 自动化场景）、Janino 脚本编译、SDL3 窗口与 Fcitx5 D-Bus / SDL3 输入法、OpenGL 渲染线程分离回放与音频播放。独立启动器始终直接读写原安装的存档目录，不主动迁移或转换玩家现有存档。参见 [独立启动设计](standalone-runtime.md) 与 [obf 正式包与 dev 开发包](obf-release-reobf.md)。
