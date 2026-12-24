---
name: spec-ssomod-development
description: SSOptimizer 专属扩展模组（SSOMod）开发规范。编写、重构、打包或审查存放于 ssoptimizer/mods/ 的独立优化子模组，配置 sso-mod.json、SsoModInitializer、SsoModContext、mixins、modMixins、transformerExclusions、requiresGameMods，或处理 SandboxedScriptParent 与渲染线程分离兼容时加载。
---

# SSOMod 开发规范

用于开发和审查部署在 `ssoptimizer/mods/` 目录下的 SSOptimizer 专属扩展模组。通用 Java 编码规则遵循 `spec-jvm-conventions`，实机功能验收遵循 `spec-game-testing`。

## 模块边界与依赖约束

- 针对特定第三方游戏模组的专项优化必须作为独立 SSOMod（位于仓库 `mods/<mod-name>/` 或独立仓库）构建并部署到 `ssoptimizer/mods/`，禁止在 SSOptimizer 本体模块中按模组 ID、包名、类名、资源路径或字节码指纹做分支判断并编写特化逻辑；否则会违反 SSOptimizer 本体通用加载规则，导致无法通过 `disabled-sso-mods.json` 独立禁用或整包移除该扩展。
- SSOMod 编译期仅允许依赖 `:modules:api:sso-api`、Sponge Mixin / MixinExtras、游戏公开 API（`starfarer.api.jar` / `lwjgl.jar` 等）及目标模组 JAR，禁止依赖 `sso-core`、`sso-render`、`sso-loading` 等内部实现模块；否则内部类重构会直接导致运行期 `NoClassDefFoundError` 或 `NoSuchMethodError`。
- 本体已通过 `:modules:api:sso-api` 暴露的通用能力（如 `RenderThreadExecutor`、`PolygonTriangulator`、`RuntimeSymbolTranslator`）必须直接通过 `SsoModContext.findService(...)` 复用，禁止在 SSOMod 内重复实现同名算法或自行编写跨线程 GL 调度。
- 禁止在 SSOMod 中使用 `-javaagent:` 或运行期 `java.lang.instrument.Instrumentation` 改写类，所有类改写必须通过 `mixins`、`modMixins` 或 `SsoModContext.registerClassProcessor` 完成；否则会绕过 Standalone 变换链与沙盒定义域管理。
- SSOMod 运行期配置与缓存文件必须写入 `SsoModContext.configDir()`（`ssoptimizer/work/mods/<modId>/`），禁止直接写入游戏根目录或目标第三方模组的安装目录。

## 清单文件规范（`sso-mod.json`）

每个 SSOMod 归档根目录（或 `ssoptimizer/mods/<dir>/` 根目录）必须包含有效的 `sso-mod.json`，由 `SsoModManifest` 与 `SsoModResolver` 解析校验：

| 字段 | 必填 | 类型与约束 | 说明 |
| --- | :---: | --- | --- |
| `schemaVersion` | 否 | 整数，固定 `1` | 清单格式版本 |
| `id` | 是 | 允许大小写字母、数字、`.`、`-`、`_`，长度 `1..96` | 模组唯一标识；同 ID 重复模组优先保留版本号更高者（同版本保留先发现项），其余标记为 `INACTIVE_CONFLICT` |
| `version` | 是 | 非空版本串（如 `0.1.0`） | 由 `ModVersion` 解析比较 |
| `name` | 否 | 字符串，缺省为 `id` | 展示名称（显示在游戏内设置面板） |
| `description` | 否 | 字符串 | 面向玩家的一句话简短说明（约束见下方规则） |
| `authors` | 否 | 字符串数组 | 作者列表 |
| `apiVersion` | 否 | 正整数，当前为 `1` | 所需 `sso-api` 版本 |
| `ssoVersion` | 否 | 版本范围表达式（如 `>=0.4.0`） | 所需 SSOptimizer 本体版本范围 |
| `gameVersions` | 否 | 字符串数组（如 `["0.98a", "0.98.5a"]`） | 支持精确匹配、连字符前缀匹配（如 `0.98a-RC8`、`0.98.5a-RC10`）及 `ModVersion` 范围表达式 |
| `targetNamespace` | 否 | `any` / `obf` / `named`，缺省 `any` | 宿主命名空间限制 |
| `requiresGameMods` | 否 | **数组**（字符串或 `{"id","version"}` 对象） | 目标普通游戏模组依赖与版本范围 |
| `requiresSsoMods` | 否 | **数组**（字符串或 `{"id","version"}` 对象） | 上游 SSOMod 依赖（触发拓扑排序） |
| `conflicts` | 否 | 字符串数组 | 互斥的游戏模组 ID 或 SSOMod ID（任一命中均标记 `INACTIVE_CONFLICT`） |
| `entrypoint` | 否 | 全限定类名 | 实现 `SsoModInitializer` 且带公开无参构造器的入口类 |
| `mixins` | 否 | 字符串数组 | 织入游戏本体类的 Mixin 配置文件路径 |
| `modMixins` | 否 | 字符串数组 | 织入第三方沙盒模组类的 Mixin 配置文件路径 |
| `transformerExclusions` | 否 | 字符串数组 | 加入 `LaunchClassLoader` 的变换排除前缀；规范约定以 `.` 结尾防止误排除同前缀兄弟包（清单解析不强制校验后缀） |
| `jars` | 否 | 字符串数组 | 目录形态模组内的相对 JAR 路径（禁止软链接逃逸）；目录形态缺省时自动扫描根目录 `*.jar`，单 JAR 形态忽略该字段并打印警告 |

- `description` 直接展示在游戏内设置界面，面向普通玩家，必须用一句简短直白的简体中文说明该模组解决什么问题或优化哪类体验（优先控制在 40 字以内），禁止罗列底层技术实现细节（如 MRT、FBO、UBO、Mixin、ASM、字节码、反射、obf/dev 模式、具体类名或方法名），禁止使用空泛营销修饰词（如「独立加速扩展」「全面提升」「极致性能」）。
- `requiresGameMods` 与 `requiresSsoMods` 必须写成 JSON 数组（例如 `[{"id": "shaderLib", "version": ">=1.11.0 <2.0.0"}]`），禁止写成键值对象；否则清单校验会以 `INVALID_MANIFEST` 拒绝激活模组。
- 版本范围表达式不得为纯逗号或纯空白（禁止 `,,,`），且 `>` / `>=` / `<` / `<=` 不得与 `.x` / `.*` 通配符混用（禁止 `>=1.12.x`）。
- 用户禁用状态由 `ssoptimizer/work/disabled-sso-mods.json` 管理，顶层 JSON 键名固定为 `disabledMods`（字符串数组），模组代码禁止自行读写该文件覆盖用户偏好。

```json
{
  "schemaVersion": 1,
  "id": "sso-example",
  "name": "SSOptimizer - Example Accelerator",
  "version": "0.1.0",
  "apiVersion": 1,
  "ssoVersion": ">=0.4.0",
  "gameVersions": ["0.98a", "0.98.5a"],
  "targetNamespace": "any",
  "requiresGameMods": [
    { "id": "shaderLib", "version": ">=1.11.0 <2.0.0" }
  ],
  "entrypoint": "github.kasuminova.ssoexample.init.ExampleModInitializer",
  "modMixins": ["mixins.sso-example.mod.json"],
  "transformerExclusions": ["github.kasuminova.ssoexample.init."]
}
```

## 类加载器隔离与分包铁律

Standalone 运行期存在两个关键类加载域：`LaunchClassLoader`（加载游戏本体与全部激活的 SSOMod JAR）与 `SandboxedScriptParent`（以 `ScriptClassLoader` 为父加载器先向上委托以执行沙盒类过滤，未命中时再加载第三方普通游戏模组 JAR）。

- 必须按职责拆分子包，至少分离 `init`（启动入口）、`mixin`（Mixin 定义）、`pipeline`（纯算法与数据结构）与 `render`（GL 渲染辅助），禁止将入口类、Mixin 类与 GL 渲染类混放在同一个包内。
- 位于 `LaunchClassLoader` 的非 Mixin 类（`init`、`pipeline`、`render`）禁止直接 `import` 或在方法签名中引用第三方沙盒模组的类（如 `org.dark.shaders.*`）；否则 `LaunchClassLoader` 加载该类时会因无法看见子加载器中的模组类而抛出 `NoClassDefFoundError`。
- 位于 `modMixins` 的 Mixin 织入目标运行在 `SandboxedScriptParent` 沙盒中，必须同时遵守两条反方向约束：
  - 禁止在 `modMixins` 方法体内直接引用 `java.io.File`、`java.nio.file.*`、`java.lang.reflect.*` 等被 `ScriptClassLoader` 拦截的沙盒受限类；文件与路径操作必须封装到位于 `LaunchClassLoader` 的 `pipeline` / `render` 辅助类中，在边界处仅传递 `String` 等基础类型。
  - 禁止在 `modMixins` 中对第三方沙盒模组的枚举使用 `switch`；javac 会生成留在 `LaunchClassLoader` 的合成内部类（`XxxMixin$1`），其静态初始化引用子加载器枚举时会抛出 `NoClassDefFoundError`，必须改用 `if / else if` 判断。
- 跨 Mixin 共享目标模组私有静态状态时，必须在 `render` 或 `pipeline` 包定义无反射桥接类（仅使用 JDK 或公开 API 函数式接口，如 `BooleanSupplier`、`IntSupplier` 回调），由目标类的 Mixin 在初始化时注册 lambda，禁止使用反射读写目标类私有字段。
- 访问目标模组的包私有内部类（如 `LightShader$LocalData`）时，禁止使用反射或在扩展代码中声明与目标类相同的包名来直接访问包私有成员；必须通过 `@Redirect` / `@Inject` 在目标方法已取出公开类型（如 `List<LightAPI>`）的调用点捕获引用。
- `transformerExclusions` 仅允许排除不含 GL 调用的启动初始化包（如 `xxx.init.`），以及入口仅通过 `RenderThreadExecutor` 调度到渲染线程执行的原生 GL 子包（如 `xxx.render.direct.`），并遵守三条禁令：
  - 禁止将 `mixins` / `modMixins` 所在包加入 `transformerExclusions`；否则 Sponge Mixin 会抛出或记录 `PACKAGE_TRANSFORMER_EXCLUSION` 错误导致织入失效。
  - 对于由主线程或录制线程直接调用、且包含 `org.lwjgl.opengl.GL*` 调用的常规 `render` 包，禁止加入 `transformerExclusions`；否则 `RenderThreadRedirectTransformer` 不会重定向其中的 GL 调用，在开启渲染线程分离后会在无 GL 上下文的主线程上直接执行原生 GL 调用，导致崩溃或状态错乱。
  - 加入 `transformerExclusions` 的 `render.direct.` 子包禁止被游戏主线程直接调用，其全部入口方法必须仅通过 `RenderThreadExecutor.submit` / `invokeAndWait` / `runAndWait` 调度到渲染线程执行；否则会在无上下文线程触发原生 GL 崩溃。

## Mixin 织入与渲染线程透明兼容

- `mixins` 与 `modMixins` 均在 `StandaloneTweaker` 启动期一次性注册（Sponge Mixin 要求在首个类被变换前完成配置选择）；面向第三方模组的 Mixin 必须声明在 `modMixins` 而非 `mixins`，以便宿主启用 `SsoMixinService` 与只读模组字节码视图 `SandboxMixinSupport`。
- 目标第三方模组类与公开游戏 API 类未经过混淆重映射，Mixin 注解必须显式声明 `remap = false`。
- `RenderThreadRedirectTransformer` 的执行早于 Mixin：开启渲染线程分离时，目标类字节码中原本的 `org.lwjgl.opengl.GL*` 调用已被改写为 `github/kasuminova/ssoptimizer/bridge/opengl/GL*`。因此禁止在 Mixin 中使用 `@Redirect` 匹配目标类原有的 `Lorg/lwjgl/opengl/GL*` 指令；必须改用 `@Inject(HEAD/RETURN)` 或匹配非 GL 方法调用（如 `Collections.sort`、模组自身方法）。
- 仅针对 `modMixins` 织入的第三方沙盒模组类（`SandboxedScriptParent` 路径），`PreparedSources` 会在 Mixin 织入修改字节码后再执行一次幂等 `RenderThreadRedirectTransformer`，因此 `modMixins` 方法体直接编写标准 `org.lwjgl.opengl.GL*` 调用即可自动兼容渲染线程开/关两种模式；针对 `mixins` 织入的游戏本体类（`LaunchClassLoader` 路径），变换链先执行 `RenderThreadRedirectTransformer` 后执行 Mixin，不会二次重定向 Mixin 织入体，因此必须把 GL 调用委托给未被排除的 `render` 包辅助类（由 `LaunchClassLoader` 加载时自动重定向）或按渲染线程模式分离变体。
- 编写自定义 OpenGL 渲染管线（FBO / MRT / VAO / VBO / UBO / 着色器）时必须遵守以下运行期约束：
  - 启用 OpenGL 3.0+ 特性前必须检查 `GLContext.getCapabilities()` 及对应硬件上限（例如 MRT 检查 `GL_MAX_DRAW_BUFFERS`、UBO 检查 `GL_MAX_UNIFORM_BLOCK_SIZE` 与 `GL_MAX_UNIFORM_BUFFER_BINDINGS`），不满足或 FBO 完整性校验失败时必须记录错误/警告日志并退回原版路径，禁止静默吞错或留空 `catch`。
  - 使用 UBO（`GL_UNIFORM_BUFFER`）或 SSBO（`GL_SHADER_STORAGE_BUFFER`）时必须查询对应最大绑定槽数量并选用最高可用槽位（`maxBindings - 1`），槽位不足 `2` 个时退回纹理路径，禁止硬编码 `0` 号等低编号槽位；否则会覆盖第三方渲染框架在初始化期永久绑定的全局缓冲，导致其画面渲染消失。
  - `glPushAttrib(GL_ALL_ATTRIB_BITS)` 不保存也不恢复 GLSL program、VAO、VBO、UBO、SSBO、FBO 绑定，所有正常出口与校验失败早退分支都必须显式恢复修改过的 GL 状态（如 `glUseProgram(0)`、`glBindVertexArray(0)`、`glBindBuffer(..., 0)`、`glBindFramebuffer(..., 0)`、颜色/模板写掩码与纹理单元绑定）；否则会污染游戏后续渲染管线。
  - 批处理渲染在渲染线程分离模式下禁止在单帧内高频调用偏移 `0` 的 `glBufferSubData`（每次调用都会触发直接内存快照拷贝与 GPU 缓冲写冲突）；优先合并多纹理批次（如多纹理槽位合批）并使用仅追加环形 VBO，满载时以 `glBufferData(target, bufferSize, usage)`（`long` 容量重载）重新分配后归零游标。
  - 凡创建离屏 FBO、纹理、Renderbuffer、VAO、VBO、UBO、SSBO 或着色器程序，必须在目标模组的销毁与重载生命周期点成对释放，禁止在配置热重载时泄漏显存资源。
  - 新渲染管线替代旧管线后必须在同一轮迭代彻底删除旧渲染类、旧着色器源码与平行旧分支，禁止在 SSOMod 内保留双套平行管线充当备用回退；硬件能力不满足要求时必须记录单次告警日志并直接放行目标模组原版渲染路径。

## 启动入口与上下文生命周期

- `SsoModInitializer` 实现类必须提供公开无参构造器；`onBootstrap(SsoModContext)` 在主线程同步执行，且上下文对象在回调返回后即关闭。
- `context.registerClassProcessor(...)` 与 `context.registerService(...)` 必须在 `onBootstrap` 调用栈内同步完成，禁止缓存 `SsoModContext` 在回调结束后延迟调用；否则会抛出 `IllegalStateException`。
- `onBootstrap` 必须仅执行轻量初始化与日志记录，禁止在启动期执行重型阻塞 I/O 或调用未初始化的 OpenGL 上下文。
- 上游依赖 SSOMod 若在 `onBootstrap` 中抛出异常，宿主会将上游标为 `FAILED_INIT` 并将所有依赖它的下游标为 `INACTIVE_MISSING_SSO_MOD` 并跳过下游 `onBootstrap`（不会撤销已在 `StandaloneTweaker` 注册的 Mixin 配置），因此下游 Mixin 不得强依赖入口必然已执行。

## 测试、实机验收与审查流程

- 单元测试仅允许覆盖 `pipeline` 包中的纯算法、几何数学、内存打包布局与状态机逻辑，禁止编写业务编排、GL 包装调用、配置映射或源码 `contain` 测试。
- 实机功能验收必须走项目内建通道（`tools/smoke_test_game_launch.sh` 的 `automation` 模式或 `tools/bench/run_benchmark.py` / `tools/bench/build/bench-agent.jar`），禁止使用系统级窗口或键鼠驱动工具；验收时必须核对启动日志中的模组激活摘要、加速通道初始化日志、零 Mixin 警告/异常以及零 `RenderQueueImpl` 阻塞式 GL 回读警告。
- 性能类 SSOMod 必须在同一游戏目录、同一模组列表与同一分辨率下，通过 `disabled-sso-mods.json` 开关对比启用前后的帧率、P95/P99 帧时间与 VRAM 占用，验证优化真实有效。
- 完成中大型 SSOMod 编写或重构后，必须派发审查子代理核查编码规范、类加载边界与目标模组语义一致性，修复必改项后复用同一子代理复审通过。

## Checklist

- [ ] 专项优化是否独立于 SSOptimizer 本体打包到 `ssoptimizer/mods/`，编译期仅依赖 `:modules:api:sso-api`、Sponge Mixin / MixinExtras 与游戏/目标模组 JAR，并直接复用了 `sso-api` 已暴露的公共服务而非重复造轮子？
- [ ] 是否杜绝 `-javaagent:`、运行期 `Instrumentation`，运行期配置与缓存文件均写入 `SsoModContext.configDir()`？
- [ ] `sso-mod.json` 的 `requiresGameMods` / `requiresSsoMods` 是否使用数组格式，版本范围与 `id` 均合法，`description` 是否为面向玩家的一句简短直白简体中文说明（优先控制在 40 字以内，无技术细节堆砌与营销词），且未自行读写 `disabled-sso-mods.json`？
- [ ] 是否已按职责拆分子包（`init` / `mixin` / `pipeline` / `render`），`LaunchClassLoader` 中的非 Mixin 类零引用第三方沙盒模组类，`modMixins` 方法体未直接引用沙盒受限类且未对第三方模组枚举使用 `switch`，跨加载器状态共享走无反射函数式桥接类且未使用反射或同包声明访问目标包私有内部类？
- [ ] `transformerExclusions` 是否仅包含无 GL 调用的初始化包或入口仅通过 `RenderThreadExecutor` 调度到渲染线程执行的 `render.direct.` 子包，且未将 `mixin` 包与主线程直调的 `render` 包加入其中？
- [ ] 面向第三方模组的 Mixin 是否注册在 `modMixins`、第三方与公开 API 目标均声明 `remap = false`、未使用 `@Redirect` 匹配目标类既有 GL 指令，且 `mixins` 路径已通过 `render` 辅助类或按渲染线程模式分离变体妥善处理渲染线程重定向？
- [ ] 自定义 GL 管线是否做了能力/上限检查及失败日志回退（无空 `catch`），UBO/SSBO 选用最高可用绑定槽（不硬编码低编号槽位），在全部出口显式恢复修改过的 GL 状态，在销毁与重载生命周期成对释放全部显存资源，避免高频偏移 `0` 的 `glBufferSubData`，且已清除被新管线替代的旧管线代码？
- [ ] `SsoModInitializer` 是否具备公开无参构造器，仅在 `onBootstrap` 内做轻量初始化且同步完成 `SsoModContext` 注册（无缓存逃逸、无重型 I/O 或未初始化 GL 调用）？
- [ ] 单元测试是否仅覆盖 `pipeline` 纯算法与状态机，已通过内建自动化通道完成实机稳定性验证（性能类 SSOMod 已完成开关前后性能对照），并经审查子代理复审通过？
