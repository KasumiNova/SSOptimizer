# GL Bridge 全量镜像（构建期代码生成）

> **当前状态（v0.9.3）：已实装并迁入 `:modules:common:flare2d-glbridge` 与 `build-logic`** · 2026-12-30
>
> 早期原型曾使用 `tools/gen_gl_bridge.py` 离线脚本生成代码并提交进仓库。现行架构已完全废除离线脚本和提交生成代码的做法，改为由 Gradle 构建任务 [GenerateGlBridgeTask.kt](../../build-logic/src/main/kotlin/sso/GenerateGlBridgeTask.kt) 在编译期从游戏原版 `lwjgl.jar` 自动生成镜像类与类名索引，配合字节码审计门禁 `auditGlCalls` 保障全量覆盖。

## 1. 背景与动机

在常驻开启的渲染线程分离模式下，位于 `:modules:common:sso-core` 的 [RenderThreadRedirector](../../modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/asm/render/RenderThreadRedirector.java) 会将 Launch 域内游戏、模组与动态脚本字节码里的 `INVOKESTATIC org/lwjgl/opengl/X.m` 改写为 `github/kasuminova/flare2d/bridge/opengl/mirror/X.m`（前提是该方法存在于运行期加载的镜像表中），同时同步替换 `GLSync`、`Drawable`、`SharedDrawable` 的类型声明、描述符、栈帧类型与 `invokedynamic` 站点。

如果某个 LWJGL 方法未被镜像，调用点将保留原始 `org/lwjgl/opengl/*` 目标并在没有 OpenGL 上下文的调用线程直接执行真实 GL，轻则打印告警日志，重则触发 `No OpenGL context found in the current thread` 崩溃。游戏自带 `lwjgl.jar` 的 `org/lwjgl/opengl` 包包含 220 余个类与 3700 余个 `public static` 方法，早期按需手写镜像的做法在接入复杂渲染模组时会出现上百条未镜像告警。因此项目采用**构建期全量镜像生成 + 手写子类覆写热点语义**的组合架构。

## 2. 现行架构总览

1. **构建期 ASM 生成器**：
   - 实现位于 [GenerateGlBridgeTask.kt](../../build-logic/src/main/kotlin/sso/GenerateGlBridgeTask.kt)，由 [flare2d-glbridge/build.gradle.kts](../../modules/common/flare2d-glbridge/build.gradle.kts) 注册为 `:modules:common:flare2d-glbridge:generateGlBridge` 任务。
   - 任务使用 ASM `ClassReader` 直接解析原版 `lwjgl.jar` 的 `org/lwjgl/opengl/*.class` 字节码，沿 `org/lwjgl/opengl/` 包内的继承链合并父类静态方法（例如 `ARBVertexBufferObject` 继承 `ARBBufferObject`、`NVVertexProgram` 继承 `ARBVertexProgram`），确保编译器记录在子类上的继承方法同样被覆盖。
   - 严禁向 Git 提交生成源码。生成物直接输出到构建目录：
     - Java 源码：`modules/common/flare2d-glbridge/build/generated/sources/glBridge/java/main/github/kasuminova/flare2d/bridge/opengl/mirror/`
     - 类名索引：`modules/common/flare2d-glbridge/build/generated/resources/glBridge/META-INF/ssoptimizer-gl-mirrors.list`
2. **手写子类与生成基类分工**：
   - 有手写镜像实现的 **18 个 GL 调用类**（`GL11`、`GL12`、`GL13`、`GL14`、`GL15`、`GL20`、`GL30`、`GL31`、`GL32`、`GL33`、`GL40`、`ARBVertexBufferObject`、`EXTFramebufferObject`、`ARBFramebufferObject`、`ARBBindlessTexture`、`NVBindlessTexture`、`ARBSync`、`ARBCLEvent`）：生成器产出基类 `<Name>Gen.java`，手写类放在 `modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/mirror/` 并 `extends <Name>Gen`。
   - 规范约束：手写子类只允许保留与生成父类 `*Gen` 存在行为差异的方法（顶点流录制、状态去重与模拟查询、缓冲映射仿真、ID 预分配池与资源生命周期追踪），禁止保留与父类等价的单行转发覆写或空壳子类。
   - 其余 **190 个 GL 调用类**：直接生成 `public final class <Name>`，合计 **208 个生成源码类**。
   - 另加 **6 个基础设施手写类**（`Display`、`GLContext`、`Drawable`、`SharedDrawable`、`GLSync`、`Util`），最终写入 `META-INF/ssoptimizer-gl-mirrors.list` 的镜像类总数共计 **214 个**。
3. **运行期镜像表加载与缓存指纹**：
   - `RenderThreadRedirector` 不再维护硬编码的类名常量表，而是在首次重定向时读取类路径中的 `META-INF/ssoptimizer-gl-mirrors.list`，并沿 `github/kasuminova/flare2d/bridge/opengl/mirror/` 继承链递归扫描手写类与其 `*Gen` 基类上的全部方法签名；若继承链中任何 `.class` 资源缺失则立即抛出 `IllegalStateException`。
   - `RenderThreadRedirector.redirectFingerprint()` 将目标包前缀、类型替换表、`GluSupport` 入口以及 `META-INF/ssoptimizer-gl-mirrors.list` 的完整字节计算为 SHA-256 指纹，供脚本磁盘缓存校验使用，避免包名或镜像清单升级后误复用旧版字节码。

## 3. 生成分类规则与状态钩子

生成器按「特化语义钩子 -> 返回类型 × 参数形态 × 方法名」决定每个方法的生成体，所有通用通道均委托给 `github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport`：

| 类别 | 判定条件 | 生成行为 |
| --- | --- | --- |
| 通用命令型 | `void` 且无 buffer 参数 | `BridgeSupport.enqueue(() -> real.glX(...))`；含 `CharSequence[]` 参数时先执行 `clone()` 防止调用方复用数组 |
| 快照命令型 | `void` 且恰好 1 个非 `LongBuffer` 缓冲参数（非 `glGet*` / `glGen*` / `glCreate*` / `glRead*`） | `BridgeSupport.enqueueSnapshot(buf, snapshot -> real.glX(..., view))`，底层复用基于 `DirectBufferPool` 的 `BufferSnapshotPool` |
| 固定下限 16 的 `glGet*` | `void`、以 `glGet` 开头且单 buffer 为 `IntBuffer` / `FloatBuffer` / `ByteBuffer` / `DoubleBuffer` / `LongBuffer` | `BridgeSupport.blockingWait(() -> GetBufferFill.fillXxx(buf, 16, tmp -> real.glX(...)))`，避免小 buffer 在 LWJGL 2 兼容性检查中越界 |
| 阻塞资源分配型 | `void` 且以 `glGen` / `glCreate` 开头，或非 `void` 返回且匹配 `^gl(Gen\|Create\|New)` | `BridgeSupport.blockingWaitResource(...)` / `blockingGetResource(...)`（不计入 `StallDetector` 阻塞告警） |
| 阻塞直通与取值型 | 多 buffer、含 `PointerBuffer` / `LongBuffer`、`glRead*` 或其余非 `void` 返回方法 | `BridgeSupport.blockingWait(...)` / `BridgeSupport.blockingGet(...)`，调用方阻塞期间直接传递原始 buffer |
| `GLSync` 签名 | 参数或返回值包含 `org.lwjgl.opengl.GLSync` | 不自动生成，全部由手写 `GL32`、`ARBSync`、`ARBCLEvent` 统一包装为桥接 `mirror.GLSync` |

除通用分类外，`GenerateGlBridgeTask` 还在生成阶段直接注入多类关键状态簿记与性能优化钩子，避免在手写子类中散落重复代码：

- **着色器程序与 Uniform 缓存**（`PROGRAM_OPERATIONS`）：`glCreateProgram*` / `glCreateShaderProgram*` / `glGetUniformLocation*` / `glLinkProgram*` / `glDeleteProgram` / `glDeleteObjectARB` / `glProgramBinary` 接入 `UniformLookup` 与共享程序注册表。
- **对象 ID 预分配池**（`GlIdStash`）：`glGenVertexArrays`、`glGenFramebuffers*`、`glGenRenderbuffers*`、`glGenSamplers` 直接走 `BridgeSupport.acquire*Id(s)` 从主线程本地预取池无阻塞分配。
- **缓冲、VAO、FBO、RBO、Sampler 与多纹理绑定追踪**：`glBindBuffer*`、`glDeleteBuffers*`、`glBindBufferBase*` / `Range*`、`glBindVertexArray*` / `glDeleteVertexArrays*`、`glDeleteFramebuffers*`、`glFramebufferTexture*` / `Renderbuffer*`、`glBindTextureUnit` / `glCreateTextures` / `glBindTextures`、`glActiveTextureARB` / `glClientActiveTextureARB`、`glBindProgramPipeline` / `glDeleteProgramPipelines`、`glBindRenderbuffer*`、`glBindSampler*` 等方法均同步更新 `SimulatedGlState`、回放端 `GlStateTracker`（通过 `BridgeSupport.onExecuted*`）以及 `StateDedup` 失效标志。
- **混合、双面模板与颜色掩码同步**：`glBlendEquation*`、`glBlendFuncSeparateEXT`、`glBlendFunc*i*`、`glColorMaskIndexedEXT`、`glEnableIndexedEXT` / `glDisableIndexedEXT`、`glStencilFuncSeparate*`、`glStencilOpSeparate*`、`glStencilMaskSeparate`、`glBlendColor*`、`glLogicOp`、`glPolygonOffset` 均自动同步录制端模拟状态、回放端状态跟踪与去重失效。
- **LWJGL 3 缓冲指针适配**：`GL15.glGetBufferPointer`、`GL45.glGetNamedBufferPointer` 与 `ARBDirectStateAccess.glGetNamedBufferPointer` 通过 LWJGL 3 `GL15C` / `GL45C` / `MemoryStack` 读取地址与缓冲长度后返回 `ByteBuffer` 视图。

## 4. 排除列表与边界约束

从原版 `lwjgl.jar` 的 `org/lwjgl/opengl/` 中排除 **16 个**窗口、平台与上下文基建类，不自动生成：

`Display`、`GLContext`、`Util`、`AWTUtil`、`ContextGL`、`ContextGLES`、`LinuxEvent`、`LinuxKeycodes`、`MacOSXNativeMouse`、`NVPresentVideoUtil`、`NVVideoCaptureUtil`、`Pbuffer`、`Sync`、`WindowsDisplay`、`WindowsKeycodes`、`XRandR`。

其中 `Display`、`GLContext`、`Util` 与 `Drawable`、`SharedDrawable`、`GLSync` 由手写桥接类提供完整渲染线程分离语义；其余平台窗口类仅属于底层窗口创建细节，不在模组渲染调用面内。

## 5. 一致性保证与验证方式

1. **模拟状态与回放状态一致性**：
   - 凡同名同描述符方法在手写子类中覆写时，JVM 静态方法解析恒先命中手写子类；未覆写方法执行 `*Gen` 父类逻辑，且关键状态变更类方法已在 `GenerateGlBridgeTask` 中直接生成状态同步与失效钩子。
   - 对带有共享上下文的 aux 原生线程，`BridgeSupport` 各通道均自动走原生内联直执分支，无需在生成类中做任何特判。
   - `visitFieldInsn` 仅针对未被编译器常量内联的极少数静态字段访问记录告警，不改写 owner。
2. **构建期验证与审计门禁**：
   - 生成过程完全幂等并绑定在 Gradle 构建图中，执行 `./gradlew :modules:common:flare2d-glbridge:generateGlBridge` 或全量构建时自动按原版 `lwjgl.jar` 重算并清理多余旧文件。
   - `./gradlew auditGlCalls` 会精确扫描生成目录并核对全部 208 个生成类与白名单中 45 个手写/宿主类，同时硬禁止 `:modules:features:sso-render` 直接引用 `org/lwjgl/opengl/` 或 `mirror/`。
   - `./gradlew :modules:common:flare2d-glbridge:test` 验证 `SimulatedGlState`、`StateDedup`、`GetBufferFill`、`UniformLookup`、`BufferMapEmulator` 与 `RenderExecutionState` 等核心逻辑。
   - 冒烟运行 `./tools/smoke_test_game_launch.sh` 检查启动与游戏运行日志中无未镜像 GL 方法告警。
