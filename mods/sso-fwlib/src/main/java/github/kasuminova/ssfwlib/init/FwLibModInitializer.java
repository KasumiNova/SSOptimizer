package github.kasuminova.ssfwlib.init;

import github.kasuminova.ssfwlib.pipeline.CallUtilsBridgeState;
import github.kasuminova.ssfwlib.pipeline.CallUtilsClassProcessor;
import github.kasuminova.ssfwlib.pipeline.FwJsonNameSanitizer;
import github.kasuminova.ssoptimizer.api.mod.SsoModContext;
import github.kasuminova.ssoptimizer.api.mod.SsoModInitializer;
import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import org.apache.log4j.Logger;

public final class FwLibModInitializer implements SsoModInitializer {

    private static final Logger LOGGER           = Logger.getLogger(FwLibModInitializer.class);
    private static final String CALL_UTILS_CLASS = "fw.lib.calllib.CallUtils";

    public FwLibModInitializer() {
    }

    @Override
    public void onBootstrap(final SsoModContext context) {
        final RuntimeSymbolTranslator translator = context.findService(RuntimeSymbolTranslator.class)
                .orElseThrow(() -> new IllegalStateException("宿主未注册 RuntimeSymbolTranslator 服务，无法初始化 sso-fwlib"));
        final String namespace = context.targetNamespace();
        if ("named".equals(namespace)) {
            FwJsonNameSanitizer.disable();
            CallUtilsBridgeState.enable(translator);
            context.registerClassProcessor(CALL_UTILS_CLASS, new CallUtilsClassProcessor());
            LOGGER.info("[SSO-FWLib] 已启用 dev 模式兼容：注册 CallUtils 纯 Java 桥接与符号翻译（跳过原生 DLL 加载）");
        } else {
            CallUtilsBridgeState.disable();
            FwJsonNameSanitizer.enable(namespace, translator);
            LOGGER.info("[SSO-FWLib] 已启用 obf 模式兼容：将在 JSON 配置加载阶段净化非法 JVM 成员名");
        }
    }

}
