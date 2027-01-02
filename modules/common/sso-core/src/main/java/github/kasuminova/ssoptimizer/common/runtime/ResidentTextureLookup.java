package github.kasuminova.ssoptimizer.common.runtime;

/**
 * 由纹理驻留模块注册进 {@link ServiceRegistry}，供渲染调度器在主线程一次性捕获可安全只读的上下文世代。
 */
public interface ResidentTextureLookup {

    /**
     * 仅限主录制线程调用。当当前 GL 上下文稳定、无待升级压缩纹理且未处于严格追踪模式时，
     * 返回正整数上下文世代号；否则返回 0。
     */
    long captureParallelReadyGeneration();

}
