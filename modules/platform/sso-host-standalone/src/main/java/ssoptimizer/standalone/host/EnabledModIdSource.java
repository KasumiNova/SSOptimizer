package ssoptimizer.standalone.host;

/**
 * 供 {@code ModManager$ModSpec} Mixin 实现的最小接口，用于在不引入游戏 API 编译依赖的情况下读取模组 ID。
 */
public interface EnabledModIdSource {
    String ssoptimizer$getModId();
}
