package github.kasuminova.ssoptimizer.api.mod;

/**
 * SSO 模组启动初始化入口。
 * 实现类必须提供公开无参构造器，并在 {@code sso-mod.json} 的 {@code entrypoint} 字段声明全限定类名。
 * 宿主会在核心服务安装完成之后、游戏主类加载之前，按依赖拓扑顺序在主线程依次调用 {@link #onBootstrap(SsoModContext)}。
 *
 * <p>生命周期与沙盒约束：
 * <ul>
 * <li>清单中声明的 {@code mixins} 与 {@code modMixins} 在启动初始化前由宿主统一注册；若本入口抛出异常，宿主会将其标记为失败并跳过依赖本模组的下游入口初始化。</li>
 * <li>在脚本沙盒开启时，{@code modMixins} 关联的 {@code IMixinConfigPlugin} 禁止直接对第三方模组类调用 {@code Class.forName}，应改由 {@code MixinService} 的字节码提供者只读检查目标类。</li>
 * </ul>
 */
public interface SsoModInitializer {

    /**
     * 当前构建支持的 SSO 模组 API 主版本号。
     */
    int CURRENT_API_VERSION = 1;

    /**
     * 执行模组启动期初始化，可注册 ASM 字节码变换器与共享服务。
     *
     * @param context 当前模组的只读环境与注册上下文
     */
    void onBootstrap(SsoModContext context);

}
