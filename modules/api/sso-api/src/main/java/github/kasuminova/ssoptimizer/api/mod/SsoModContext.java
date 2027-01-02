package github.kasuminova.ssoptimizer.api.mod;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * 提供给 {@link SsoModInitializer#onBootstrap(SsoModContext)} 的运行期上下文。
 * 该接口由宿主在启动初始化阶段于主线程同步调用，调用方不应将注册类方法延迟到启动完成后执行。
 */
public interface SsoModContext {

    /**
     * 返回当前模组自身的元数据。
     */
    SsoModMetadata self();

    /**
     * 返回当前 SSOptimizer 本体版本号。
     */
    String ssoVersion();

    /**
     * 返回当前游戏版本标识（如 {@code 0.98a} 或 {@code 0.985a}）。
     */
    String gameProfile();

    /**
     * 返回当前宿主命名空间（{@code obf} 或 {@code named}）。
     */
    String targetNamespace();

    /**
     * 渲染线程分离已成为常驻能力，本方法恒返回 {@code true}。
     *
     * @deprecated 渲染线程分离已常驻启用，本方法计划在后续版本移除。
     */
    @Deprecated(forRemoval = true)
    boolean isRenderThreadEnabled();

    /**
     * 返回当前是否开启第三方模组脚本沙盒。
     */
    boolean isScriptSandboxEnabled();

    /**
     * 返回 SSOptimizer 独立安装根目录（即 {@code ssoptimizer/}）。
     */
    Path ssoHomeDir();

    /**
     * 返回游戏安装根目录。
     */
    Path gameRootDir();

    /**
     * 返回当前模组专属的持久化配置目录（位于 {@code ssoptimizer/work/mods/<modId>/}）。
     */
    Path configDir();

    /**
     * 返回当前模组来源文件或目录路径。
     */
    Path sourcePath();

    /**
     * 返回当前已启用的普通游戏模组 ID 与版本号的只读映射。
     */
    Map<String, String> enabledGameMods();

    /**
     * 返回本次启动扫描到的全部 SSO 模组记录的只读列表。
     */
    List<SsoModRecord> discoveredSsoMods();

    /**
     * 为指定全限定类名注册 ASM 字节码变换器。
     * 该变换器会在目标类首次加载时执行，既适用于游戏本体类，也适用于沙盒中的第三方模组类。
     *
     * @param targetClassName 点分或斜杠分隔的目标类名，不能为空
     * @param processor       接收输入字节码并返回变换后字节码的函数，返回 {@code null} 表示不修改
     */
    void registerClassProcessor(String targetClassName, UnaryOperator<byte @Nullable []> processor);

    /**
     * 按服务类型从共享注册表查询跨模块服务。
     */
    <T> Optional<T> findService(Class<T> serviceType);

    /**
     * 向共享注册表注册由本模组提供的服务实现。
     *
     * @throws IllegalStateException 若同一服务类型已存在其他注册项
     */
    <T> void registerService(Class<T> serviceType, T implementation);

}
