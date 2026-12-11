package github.kasuminova.ssoptimizer.bootstrap;

import github.kasuminova.ssoptimizer.api.AsmClassProcessor;
import github.kasuminova.ssoptimizer.api.automation.FrameCaptureHook;
import github.kasuminova.ssoptimizer.api.font.FontDraw;
import github.kasuminova.ssoptimizer.api.font.FontResourceOverride;
import github.kasuminova.ssoptimizer.api.loading.WeaponAtlasLookup;
import github.kasuminova.ssoptimizer.api.loading.WeaponAtlasTextureUpload;
import github.kasuminova.ssoptimizer.api.render.RenderFramePump;
import github.kasuminova.ssoptimizer.api.render.SaveOverlayFrames;
import github.kasuminova.ssoptimizer.api.save.SavePhaseTelemetry;
import github.kasuminova.ssoptimizer.asm.combat.CollisionImpulseClampProcessor;
import github.kasuminova.ssoptimizer.asm.combat.ShipDamageStageTwoProcessor;
import github.kasuminova.ssoptimizer.asm.ime.*;
import github.kasuminova.ssoptimizer.asm.render.UrlClassDefinition;
import github.kasuminova.ssoptimizer.asm.launcher.LauncherDirectStartProcessor;
import github.kasuminova.ssoptimizer.asm.math.FastMathHypotProcessor;
import github.kasuminova.ssoptimizer.asm.util.ColorCtorSanitizeProcessor;
import github.kasuminova.ssoptimizer.bridge.opengl.FontDrawImpl;
import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.bridge.opengl.RenderThreadDispatch;
import github.kasuminova.ssoptimizer.bridge.opengl.SaveOverlayFramesImpl;
import github.kasuminova.ssoptimizer.bridge.opengl.WeaponAtlasTextureUploadImpl;
import github.kasuminova.ssoptimizer.common.bench.DebugFrameCapture;
import github.kasuminova.ssoptimizer.common.debug.DebugServerBootstrap;
import github.kasuminova.ssoptimizer.common.font.OriginalGameFontOverrides;
import github.kasuminova.ssoptimizer.common.logging.VanillaLogNoiseConfigurator;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueueImpl;
import github.kasuminova.ssoptimizer.common.render.runtime.RenderThreadMode;
import github.kasuminova.ssoptimizer.common.save.UnmarshalPhaseTimer;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;

import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

public final class SharedBootstrap {
    private static final Logger LOGGER = Logger.getLogger(SharedBootstrap.class);
    private static boolean installed;
    private static List<String> activeDisabledProcessors;

    private SharedBootstrap() { }

    public static void installClassNormalizer(final BiFunction<URL, byte[], byte[]> normalizer) {
        UrlClassDefinition.installClassNormalizer(normalizer);
    }

    public static void installClassNormalizer(final Predicate<URL> allowedSource,
                                              final BiFunction<String, byte[], byte[]> normalizer) {
        UrlClassDefinition.installClassNormalizer(allowedSource, normalizer);
    }

    public static synchronized void install(final BiConsumer<String, UnaryOperator<byte[]>> systemTransforms) {
        if (installed) {
            throw new IllegalStateException("SSOptimizer 已由其他宿主安装");
        }
        installed = true;
        VanillaLogNoiseConfigurator.configure();
        installRenderThreadSeparation();
        registerModuleServices();
        final List<String> disabledProcessors = new ArrayList<>();
        activeDisabledProcessors = disabledProcessors;
        try {
            registerEngineProcessors(HybridWeaverTransformer::registerProcessor, systemTransforms);
            registerGlobalProcessors();
        } finally {
            activeDisabledProcessors = null;
        }
        DebugServerBootstrap.startIfEnabled();
        LOGGER.debug("[SSOptimizer] 共享处理器注册完成: "
                + HybridWeaverTransformer.getProcessorCount() + " 个处理器");
        LOGGER.info("[SSOptimizer] Loaded (Java " + Runtime.version()
                + ", renderThread=" + (RenderThreadMode.isEnabled() ? "on" : "off")
                + (disabledProcessors.isEmpty() ? "" : ", disabled=" + String.join(",", disabledProcessors))
                + ")");
    }

    private static void registerModuleServices() {
        ServiceRegistry.register(RenderFramePump.class, RenderThreadDispatch::runBlocking);
        ServiceRegistry.register(WeaponAtlasTextureUpload.class, new WeaponAtlasTextureUploadImpl());
        ServiceRegistry.register(SaveOverlayFrames.class, new SaveOverlayFramesImpl());
        ServiceRegistry.register(SavePhaseTelemetry.class, UnmarshalPhaseTimer::lastUnmarshalMs);
        ServiceRegistry.register(WeaponAtlasLookup.class, path -> {
            final ShipWeaponAtlas.Region r = ShipWeaponAtlas.lookup(path);
            return r == null ? null : new WeaponAtlasLookup.Region(r.textureId(), r.atlasSize(), r.x(), r.y());
        });
        ServiceRegistry.register(FrameCaptureHook.class, DebugFrameCapture::onDisplayUpdate);
        ServiceRegistry.register(FontDraw.class, new FontDrawImpl());
        ServiceRegistry.register(FontResourceOverride.class, new FontResourceOverride() {
            @Override
            public String normalize(final String resourcePath) {
                return OriginalGameFontOverrides.normalize(resourcePath);
            }

            @Override
            public boolean isEnabled() {
                return OriginalGameFontOverrides.isEnabled();
            }

            @Override
            public boolean isOverriddenPath(final String normalizedPath) {
                return OriginalGameFontOverrides.isOverriddenPath(normalizedPath);
            }

            @Override
            public InputStream openStream(final String resourcePath) {
                return OriginalGameFontOverrides.openStream(resourcePath);
            }
        });
    }

    private static void installRenderThreadSeparation() {
        if (!RenderThreadMode.isEnabled()) {
            return;
        }
        RenderQueueImpl queue = new RenderQueueImpl();
        GL11.install(queue);
        ServiceRegistry.register(github.kasuminova.ssoptimizer.api.render.MappedWriteBridge.class,
                github.kasuminova.ssoptimizer.bridge.opengl.MappedWriteBridgeImpl.get());
        RenderQueueImpl.frameEndMarkerHook(
                github.kasuminova.ssoptimizer.bridge.opengl.MappedWriteBridgeImpl::frameEndMarker);
        LOGGER.debug("[SSOptimizer] 渲染线程分离模式已启用：RenderQueue 已安装，"
                + "GL 调用将经 ASM 重定向录制到 " + RenderQueueImpl.RENDER_THREAD_NAME);
    }

    static void registerEngineProcessors(BiConsumer<String, AsmClassProcessor> registrator,
                                         BiConsumer<String, UnaryOperator<byte[]>> systemTransforms) {
        registerIf(registrator, "launcherdirectstart", GameClassNames.STARFARER_LAUNCHER, new LauncherDirectStartProcessor());
        registerSystemIf(systemTransforms, "linuxdisplayime", GameClassNames.LINUX_DISPLAY, new LinuxDisplayImeProcessor());
        registerSystemIf(systemTransforms, "linuxkeyboardime", GameClassNames.LINUX_KEYBOARD, new LinuxKeyboardImeProcessor());
        registerSystemIf(systemTransforms, "linuxeventime", LinuxEventImeProcessor.TARGET_CLASS, new LinuxEventImeProcessor());
        registerSystemIf(systemTransforms, "windowsdisplayime", "org/lwjgl/opengl/WindowsDisplay", new WindowsDisplayImeProcessor());
        registerIf(registrator, "shipdamagestagetwo", GameClassNames.SHIP, new ShipDamageStageTwoProcessor());
        registerIf(registrator, "collisionimpulseclamp", GameClassNames.COLLISION_HANDLER_IMPL, new CollisionImpulseClampProcessor());
    }

    private static void registerGlobalProcessors() {
        registerGlobalIf("colorsanitize", new ColorCtorSanitizeProcessor());
        registerGlobalIf("fastmathhypot", new FastMathHypotProcessor());
    }

    private static void registerGlobalIf(final String key, final AsmClassProcessor processor) {
        if (Boolean.getBoolean("ssoptimizer.disable." + key)) {
            recordDisabled(key);
            LOGGER.debug("[SSOptimizer] Global processor DISABLED via system property: " + key);
            return;
        }
        HybridWeaverTransformer.registerGlobalProcessor(processor);
    }

    private static void registerIf(BiConsumer<String, AsmClassProcessor> registrator,
                                   String key, String className, AsmClassProcessor processor) {
        if (Boolean.getBoolean("ssoptimizer.disable." + key)) {
            recordDisabled(key);
            LOGGER.debug("[SSOptimizer] Processor DISABLED via system property: " + key);
            return;
        }
        registrator.accept(className, processor);
    }

    private static void registerSystemIf(BiConsumer<String, UnaryOperator<byte[]>> systemTransforms,
                                         String key, String className, AsmClassProcessor processor) {
        if (Boolean.getBoolean("ssoptimizer.disable." + key)) {
            recordDisabled(key);
            LOGGER.debug("[SSOptimizer] System ASM processor DISABLED via system property: " + key);
            return;
        }
        systemTransforms.accept(className, processor::process);
        LOGGER.debug("[SSOptimizer] Registered system-domain ASM processor '" + key + "' for " + className);
    }

    private static void recordDisabled(final String key) {
        final List<String> disabled = activeDisabledProcessors;
        if (disabled != null) {
            disabled.add(key);
        }
    }

}
