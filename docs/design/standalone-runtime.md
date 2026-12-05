# SSOptimizer 独立启动设计

独立启动从已有 Starsector 0.98a-RC8 安装读取核心 JAR、资源和平台原生库。游戏继续使用安装目录中的模组、启用列表、设置、存档、日志和截图。独立启动器不向游戏 `mods/` 写入伪装模组目录或符号链接，自身程序文件、内置字体、参数和缓存全部位于 `ssoptimizer/` 目录下，并在游戏根目录提供 `launch-ssoptimizer.sh` / `launch-ssoptimizer.bat` 快捷入口。安装与打包命令见[安装与发布说明](../../packaging/standalone/README.md)。

## 命名空间与准备范围

| 入口 | 游戏类 | 用户模组 | 映射 |
| --- | --- | --- | --- |
| `obf` | 使用安装中的 obf 游戏。在 RFB 请求读取或定义类时，修复 Java 25 拒绝的 JVM 标识符。 | 使用启用模组的声明 JAR。合法 obf 字节按原加载规则使用；启动器窗口新勾选的模组按需直接挂载并规范化。 | 构建机将 SSOptimizer 的游戏引用和注入选择器写为目标 obf ABI。玩家包不含完整映射。 |
| `dev` | 游戏核心层将四个固定核心 JAR 转换为 named 并独立缓存，修改 SSOptimizer 或增删模组不触发重映射。 | 单模组增量层按模组 JAR 粒度独立缓存，仅重映射发生变更或新勾选的 obf JAR；已标记为 named 的归档直接挂载。 | 使用开发包中的 Tiny 映射，保留类名字面量、成员名比较与反射调用的泛用修复。 |

引导器读取 `mods` 一级子目录的 `mod_info.json`，用模组 ID 匹配 `enabled_mods.json`，并按游戏顺序处理其中声明的 JAR。SSOptimizer 本体（`payload.jar`）由独立宿主直接挂载，内置 TTF 字体与运行时缓存通过系统属性（`ssoptimizer.font.ttf.dir`、`ssoptimizer.fontcache.dir`、`ssoptimizer.texturecache.dir`、`ssoptimizer.bctexcache.dir`、`ssoptimizer.scriptcache.dir`）重定向至启动器自有目录。

## JVM 与类加载

1. 启动入口选用 Java 25（优先使用随包 `ssoptimizer/runtime/`），将 JVM 参数和引导类路径写入 `work/cache/launch.argfile`，通过 `@argfile` 启动 RFB Main。
2. 独立 tweaker 配置系统域与游戏域、直接挂载 `payload.jar`、游戏输入和启用模组，再完成 Mixin 初始化。类变换由 RFB、LaunchWrapper 和 Mixin 执行。
3. RFB 系统域负责其中定义的原生窗口与输入类。游戏域在目标首次定义前规范化或重映射所需字节，应用 HybridWeaver 与 GL 重定向，再应用 Mixin。
4. 游戏入口接收用户参数。Janino 在当前启动所使用的游戏命名空间中编译脚本；若用户在原版启动器窗口中临时勾选了未预准备的模组，`ScriptStoreMixin` 会按需增量挂载。

NanoForge 使用其自身的类加载与插件生命周期。独立运行保留 `ssoptimizer.disable.*`、渲染线程开关和 bridge/direct Mixin 选择，并支持 `--no-sso` 跳过 SSOptimizer 负载。XStream 优先使用 `SSO_XSTREAM`，否则自动选取游戏核心目录中唯一的 XStream JAR。参见 [RC8 与 Java 25 兼容记录](standalone-rc8-java25.md)。

## 玩家数据

安装、启动、覆盖升级均不复制、覆盖或迁移玩家存档、设置与模组勾选。Windows 提供不含 JDK 的本体包（用于覆盖升级）和 `with-jdk` 完整包（用于首次安装）。发布构件与 obf 兼容细节见 [RC8 的 obf 正式包与 dev 开发包](obf-release-reobf.md)。
