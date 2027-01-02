package github.kasuminova.ssoptimizer.common.debug;

import java.lang.instrument.Instrumentation;

/**
 * 独立打包至临时 agent JAR 并由系统类加载器加载的动态自 attach 入口。
 * 仅依赖 JDK 标准库以保持单类可独立加载。
 */
public final class HotswapAgent {

    public static volatile Instrumentation INST;

    private HotswapAgent() {
    }

    public static void agentmain(final String args, final Instrumentation inst) {
        INST = inst;
    }

}
