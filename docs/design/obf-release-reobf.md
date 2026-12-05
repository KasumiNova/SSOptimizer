# RC8 的 obf 正式包与 dev 开发包

SSOptimizer 以 named 游戏符号开发。玩家使用 obf 正式包，开发者使用 dev 包。两种包都读取已有游戏安装中的核心 JAR、资源、模组和玩家数据。发布命令见[安装与发布说明](../../packaging/standalone/README.md)。

| 构件 | 发行范围 | 游戏符号 |
| --- | --- | --- |
| `SSOptimizer-Standalone-<版本>-windows-x64-obf-with-jdk.zip` | Windows x64 首次安装（含 Zulu Java 25） | SSOptimizer 构件使用目标 obf ABI。玩家端不携带 Tiny 映射、refmap、游戏 JAR 或转换后的游戏 JAR。 |
| `SSOptimizer-Standalone-<版本>-windows-x64-obf.zip` | Windows x64 本体更新（不含 JDK，直接覆盖解压） | 同上，保留已有 `ssoptimizer/runtime/` 与 `ssoptimizer/work/`。 |
| `SSOptimizer-Standalone-<版本>-windows-x64-dev[-with-jdk].zip` | 本地开发与调试 | SSOptimizer 构件使用 named ABI，开发包附带匹配的 Tiny 映射。 |

## 构建期转换

构建机读取私有映射，把 SSOptimizer 对游戏类、方法、字段的引用写成目标 obf 符号。覆盖 JVM 描述符、调用和句柄、Mixin 注解选择器及 ASM 指令中直接使用的游戏符号。Mixin 选择器按目标 owner、成员和描述符解析。构建失败时保留具体归档和符号诊断。SSOptimizer 自身的 API 和普通第三方库符号沿用原名。

Windows 和 Linux 原生发行的混淆符号存在差异。目标 ABI 由构建输入决定。宿主平台决定运行时和 native，不能用于推断游戏符号。开发构件使用 named ABI，相关映射不随 obf 构件分发。

## 按需加载与名称修复

Java 25 实测拒绝 Windows 英文 RC8 启动类中的 `new.super`，也拒绝原生 Linux 英文 RC8 的 `do.new`。普通 Java 关键字作为 class 文件成员名可以链接，无需重命名。常规汉化样本还出现了空的 `LocalVariableTable` 名称。修复规则须保留合法符号，并对同一非法符号的声明和引用使用同一转换，同时保留有效调试条目的类型、作用域和槽位。参见 [JVMS 名称规则](https://docs.oracle.com/javase/specs/jvms/se25/html/jvms-4.html#jvms-4.2)和 [RC8 实测记录](standalone-rc8-java25.md)。

obf 引导通过 RFB 获取游戏类，在 Mixin 读取目标和 JVM 定义前规范化所请求的字节。dev 采用两层独立缓存（游戏核心层 + 单模组增量层）转换四个固定游戏核心 JAR 和启用模组显式声明的 obf JAR，输出零压缩本地缓存以加快冷启动与类加载，并保留类名字面量与反射调用的泛用修复；已标记 named 的输入直接挂载。游戏资源由原安装提供，SSOptimizer 字体与运行时缓存定向至启动器自有目录。见[独立启动设计](standalone-runtime.md)。

## 存档与兼容

读取和保存都使用现有游戏安装的数据路径。切换入口或覆盖升级不执行存档迁移。存档兼容以具体游戏发行、写档时的命名空间与实际启用的模组为准。
