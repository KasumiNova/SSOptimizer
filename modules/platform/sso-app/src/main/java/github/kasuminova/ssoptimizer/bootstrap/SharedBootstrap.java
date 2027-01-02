package github.kasuminova.ssoptimizer.bootstrap;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.LwjglNativeBufferAllocator;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssoptimizer.api.automation.FrameCaptureHook;
import github.kasuminova.ssoptimizer.api.automation.SavePhaseTelemetry;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.concurrent.IntRangeConsumer;
import github.kasuminova.ssoptimizer.api.geometry.PolygonTriangulator;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import github.kasuminova.ssoptimizer.asm.combat.CollisionImpulseClampProcessor;
import github.kasuminova.ssoptimizer.asm.combat.CompactStatMapProcessor;
import github.kasuminova.ssoptimizer.asm.combat.ShipDamageStageTwoProcessor;
import github.kasuminova.ssoptimizer.asm.combat.ShipStatsLazyInitProcessor;
import github.kasuminova.ssoptimizer.asm.combat.VanillaAiPassThroughProcessor;
import github.kasuminova.ssoptimizer.asm.render.RenderThreadRedirectTransformer;
import github.kasuminova.ssoptimizer.asm.render.UrlClassDefinition;
import github.kasuminova.ssoptimizer.asm.launcher.LauncherDirectStartProcessor;
import github.kasuminova.ssoptimizer.asm.math.FastMathHypotProcessor;
import github.kasuminova.ssoptimizer.asm.util.ColorCtorSanitizeProcessor;
import github.kasuminova.ssoptimizer.asm.util.ExplicitGcSuppressProcessor;
import github.kasuminova.flare2d.bridge.opengl.mirror.Display;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueueHealthSnapshot;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueueImpl;
import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeRuntime;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.ssoptimizer.common.bench.DebugFrameCapture;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeWatchdog;
import github.kasuminova.ssoptimizer.common.diagnostics.RenderHealthSnapshot;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryCoordinator;
import github.kasuminova.ssoptimizer.common.frame.FrameIdleSampler;
import github.kasuminova.ssoptimizer.common.frame.FramePacer;
import github.kasuminova.ssoptimizer.common.debug.BytecodeTransformPipeline;
import github.kasuminova.ssoptimizer.common.debug.DebugServerBootstrap;
import github.kasuminova.ssoptimizer.common.render.RenderThreadExecutorImpl;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.AtlasTextureCompressionServiceImpl;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResidency;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService;
import github.kasuminova.ssoptimizer.common.runtime.FontLibrary;
import github.kasuminova.ssoptimizer.common.runtime.FontResourceOverride;
import github.kasuminova.ssoptimizer.common.runtime.ResidentTextureLookup;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureBinding;
import github.kasuminova.ssoptimizer.common.font.FontGlyphSources;
import github.kasuminova.ssoptimizer.common.font.FontLibraryImpl;
import github.kasuminova.ssoptimizer.common.font.OriginalGameFontOverrides;
import github.kasuminova.ssoptimizer.common.logging.VanillaLogNoiseConfigurator;
import github.kasuminova.ssoptimizer.common.mod.SsoModBootstrap;
import github.kasuminova.ssoptimizer.common.runtime.NativeLibraryResolver;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
import github.kasuminova.ssoptimizer.common.runtime.RuntimeSymbolTranslatorImpl;
import github.kasuminova.ssoptimizer.common.save.UnmarshalPhaseTimer;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.util.geometry.EarClippingTriangulator;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.apache.log4j.Logger;

import java.lang.invoke.MethodHandle;
import java.net.URL;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

public final class SharedBootstrap {
    private static final Logger LOGGER = Logger.getLogger(SharedBootstrap.class);
    private static boolean installed;

    private SharedBootstrap() { }

    public static void installClassNormalizer(final Predicate<URL> allowedSource,
                                              final BiFunction<String, byte[], byte[]> normalizer,
                                              final BiFunction<String, byte[], byte[]> signedNormalizer,
                                              final BiFunction<String, byte[], byte[]> dynamicReflection,
                                              final String reflectionBridgePrefix) {
        UrlClassDefinition.installClassNormalizer(allowedSource, normalizer, signedNormalizer,
                dynamicReflection, reflectionBridgePrefix);
    }

    public static void installSymbolTranslator(final String namespace,
                                               final UnaryOperator<String> internalClassNameTranslator,
                                               final UnaryOperator<String> descriptorTranslator,
                                               final MethodHandle memberNameTranslator) {
        ServiceRegistry.register(
                RuntimeSymbolTranslator.class,
                new RuntimeSymbolTranslatorImpl(
                        namespace,
                        internalClassNameTranslator,
                        descriptorTranslator,
                        memberNameTranslator
                )
        );
    }

    public static boolean isScriptSandboxEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOADING_SCRIPT_SANDBOX);
    }

    public static ClassLoader enterDefiningLoader(final ClassLoader loader) {
        return RenderThreadRedirectTransformer.enterDefiningLoader(loader);
    }

    public static void exitDefiningLoader(final ClassLoader previous) {
        RenderThreadRedirectTransformer.exitDefiningLoader(previous);
    }

    public static void initializeSsoMods(final Properties planProperties,
                                         final String ssoHomeDir,
                                         final String gameRootDir,
                                         final String targetNamespace,
                                         final boolean scriptSandboxEnabled) {
        SsoModBootstrap.initialize(planProperties, ssoHomeDir, gameRootDir, targetNamespace, scriptSandboxEnabled);
    }

    public static synchronized void install(final BiConsumer<String, UnaryOperator<byte[]>> systemTransforms) {
        if (installed) {
            throw new IllegalStateException("SSOptimizer 已由其他宿主安装");
        }
        installed = true;
        LwjglNativeBufferAllocator.install();
        VanillaLogNoiseConfigurator.configure();
        configureGlBridgeRuntime();
        installRenderThreadSeparation();
        registerModuleServices();
        registerEngineProcessors(HybridWeaverTransformer::registerProcessor, systemTransforms);
        registerGlobalProcessors();
        final ClassLoader loader = SharedBootstrap.class.getClassLoader();
        DebugServerBootstrap.registerHotswapTransformPipeline(loader, createHotswapTransformPipeline(loader));
        DebugServerBootstrap.startIfEnabled();
        LOGGER.debug("[SSOptimizer] 共享处理器注册完成: "
                + HybridWeaverTransformer.getProcessorCount() + " 个处理器");
        LOGGER.info("[SSOptimizer] Loaded (Java " + Runtime.version() + ")");
    }

    private static void registerModuleServices() {
        ServiceRegistry.register(SavePhaseTelemetry.class, UnmarshalPhaseTimer::lastUnmarshalMs);
        ServiceRegistry.register(FrameCaptureHook.class, DebugFrameCapture::onDisplayUpdate);
        RenderThreadExecutorImpl.registerPendingUpgradePredicate(ShipWeaponAtlas::isTexturePendingUpgrade);
        RenderThreadExecutorImpl.registerPendingUpgradePredicate(TextureResidency::isTexturePendingUpgrade);
        ServiceRegistry.register(RenderThreadExecutor.class, RenderThreadExecutorImpl.shared());
        ServiceRegistry.register(FlareDevice.class, BridgeSupport.flareDevice());
        ServiceRegistry.register(FlareGlHost.class, BridgeSupport.flareHost());
        github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry.setFrameIdListener(
                github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext::setCurrentFrameId);
        github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext.setWaitTotalSink(
                github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry::recordWaitTotal);
        github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext.setDriverInfoSink(
                github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry::updateDriverInfo);
        github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry.setSchedulingProbes(
                github.kasuminova.flare2d.bridge.opengl.state.NativeProcessScheduling::queryProcessScheduling,
                github.kasuminova.flare2d.bridge.opengl.state.NativeProcessScheduling::queryCurrentThreadPriority);
        github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry.setRingMemorySuppliers(
                () -> BridgeSupport.flareHost().streamingBuffer().capacityBytes(),
                () -> BridgeSupport.flareHost().streamingBuffer().peakAllocatedBytes());
        ServiceRegistry.register(FrameRangeScheduler.class, new FrameRangeScheduler() {
            @Override
            public int workerCount() {
                return SharedFrameWorkers.get().parallelism();
            }

            @Override
            public void executeRanges(final int count, final int minGrain, final IntRangeConsumer consumer) {
                if (count <= 0) {
                    return;
                }
                Objects.requireNonNull(consumer, "consumer");
                SharedFrameWorkers.get().executeRanges("mod.frame_range", count, minGrain, consumer::accept);
            }
        });
        ServiceRegistry.register(PolygonTriangulator.class, new EarClippingTriangulator()::triangulate);
        ServiceRegistry.register(AtlasTextureCompressionService.class, AtlasTextureCompressionServiceImpl.shared());
        ServiceRegistry.register(ResidentTextureLookup.class, TextureBinding::captureParallelReadyGeneration);
        ServiceRegistry.register(FontLibrary.class, FontLibraryImpl.shared());
        FontGlyphSources.registerConfigListener();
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
        });
    }

    private static void configureGlBridgeRuntime() {
        GlBridgeRuntime.configureLoadingFinished(GameLoadingState::isLoadingFinished);
        GlBridgeRuntime.configureForceModernPipelineOnIntel(
                SsoConfig.getBoolean(SsoConfigSchema.RENDER_FORCE_MODERN_ON_INTEL)
        );
        GlBridgeRuntime.configureSpriteOptions(
                SsoConfig.getBoolean(SsoConfigSchema.RENDER_SPRITE_INSTANCED),
                SsoConfig.getBoolean(SsoConfigSchema.LOG_SPRITE_STATS)
        );
        SsoConfig.addChangeListener(cfg -> GlBridgeRuntime.setSpriteStatsEnabled(
                cfg.getBoolean(SsoConfigSchema.LOG_SPRITE_STATS)));
        GlBridgeRuntime.configureFrameCaptureCallback(() -> {
            final FrameCaptureHook hook = ServiceRegistry.getOrNull(FrameCaptureHook.class);
            if (hook != null) {
                hook.onDisplayUpdate();
            }
        });
        GlBridgeRuntime.configureNativeLibraryResolver(NativeLibraryResolver::resolve);
    }

    private static void installRenderThreadSeparation() {
        RenderQueueImpl queue = new RenderQueueImpl();
        GL11.install(queue);
        FramePacer.configureHardwareVsyncActiveListener(GlBridgeRuntime::setHardwareVsyncActive);
        FrameIdleSampler.configureRenderQueueMetrics(
                queue::logicBackpressureWaitNanos,
                queue::sampleRenderIdleNanos
        );
        FreezeWatchdog.configureRenderHealthSupplier(() -> toRenderHealthSnapshot(queue.captureHealthSnapshot()));
        CrashRecoveryCoordinator.configureRenderActions(
                BridgeSupport::resetStateAfterCrash,
                () -> {
                    if (Display.isCreated() && Display.isFullscreen()) {
                        try {
                            Display.setFullscreen(false);
                        } catch (final org.lwjgl.LWJGLException e) {
                            LOGGER.warn("[SSOptimizer] 崩溃弹窗前退出全屏失败", e);
                        }
                    }
                }
        );
        LOGGER.debug("[SSOptimizer] 独立渲染线程已安装：GL 调用将经 ASM 重定向录制到 " + RenderQueueImpl.RENDER_THREAD_NAME);
    }

    private static RenderHealthSnapshot toRenderHealthSnapshot(final RenderQueueHealthSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        return new RenderHealthSnapshot(
                snapshot.renderThread(),
                snapshot.renderThreadAlive(),
                snapshot.running(),
                snapshot.shutdownRequested(),
                snapshot.taskActive(),
                snapshot.activeTaskKind(),
                snapshot.activeTaskStartedNanos(),
                snapshot.lastTaskFinishedNanos(),
                snapshot.queuedTasks(),
                snapshot.lastSubmittedSequence(),
                snapshot.recentWindowStalls(),
                snapshot.totalBlockingCalls(),
                snapshot.recentBlockingSite(),
                snapshot.recentBlockingPname()
        );
    }

    static void registerEngineProcessors(BiConsumer<String, AsmClassProcessor> registrator,
                                         BiConsumer<String, UnaryOperator<byte[]>> systemTransforms) {
        registrator.accept(GameClassNames.STARFARER_LAUNCHER, new LauncherDirectStartProcessor());
        registrator.accept(GameClassNames.SHIP, new ShipDamageStageTwoProcessor());
        registrator.accept(GameClassNames.COLLISION_HANDLER_IMPL, new CollisionImpulseClampProcessor());
        final CompactStatMapProcessor compactStatMapProcessor = new CompactStatMapProcessor();
        registrator.accept(GameClassNames.MUTABLE_STAT, compactStatMapProcessor);
        registrator.accept(GameClassNames.STAT_BONUS, compactStatMapProcessor);
        registrator.accept(GameClassNames.MUTABLE_STAT_WITH_TEMP_MODS, compactStatMapProcessor);
        registrator.accept(GameClassNames.SHIP_STATS, new ShipStatsLazyInitProcessor());
        if (SsoConfig.getBoolean(SsoConfigSchema.COMBAT_AI_PARALLEL)) {
            final VanillaAiPassThroughProcessor vanillaAiPassThroughProcessor = new VanillaAiPassThroughProcessor();
            registrator.accept(GameClassNames.BASIC_SHIP_AI, vanillaAiPassThroughProcessor);
            registrator.accept(GameClassNames.FIGHTER_AI, vanillaAiPassThroughProcessor);
            registrator.accept(GameClassNames.DRONE_AI, vanillaAiPassThroughProcessor);
        }
    }

    private static void registerGlobalProcessors() {
        HybridWeaverTransformer.registerGlobalProcessor(new ColorCtorSanitizeProcessor());
        HybridWeaverTransformer.registerGlobalProcessor(new FastMathHypotProcessor());
        HybridWeaverTransformer.registerGlobalProcessor(new ExplicitGcSuppressProcessor());
    }

    private static BytecodeTransformPipeline createHotswapTransformPipeline(final ClassLoader loader) {
        final HybridWeaverTransformer fallbackHybrid = new HybridWeaverTransformer();
        final RenderThreadRedirectTransformer fallbackRender = new RenderThreadRedirectTransformer();
        if (loader instanceof LaunchClassLoader launchLoader) {
            return (internalName, classBytes) -> transformViaLaunchChain(
                    launchLoader, fallbackHybrid, fallbackRender, internalName, classBytes);
        }
        return (internalName, classBytes) -> transformViaCoreChain(
                fallbackHybrid, fallbackRender, internalName.replace('/', '.'), classBytes);
    }

    private static byte[] transformViaLaunchChain(final LaunchClassLoader launchLoader,
                                                  final HybridWeaverTransformer fallbackHybrid,
                                                  final RenderThreadRedirectTransformer fallbackRender,
                                                  final String internalName,
                                                  final byte[] classBytes) {
        final String dotName = internalName.replace('/', '.');
        final List<IClassTransformer> transformers = launchLoader.getTransformers();
        if (transformers == null || transformers.isEmpty()) {
            return transformViaCoreChain(fallbackHybrid, fallbackRender, dotName, classBytes);
        }
        byte[] current = classBytes;
        for (IClassTransformer transformer : transformers) {
            try {
                final byte[] next = transformer.transform(dotName, dotName, current);
                if (next != null) {
                    current = next;
                }
            } catch (final Throwable t) {
                LOGGER.warn("[SSOptimizer] HotSwap 执行类变换器失败，回退至 ASM 与渲染重定向链: transformer="
                        + transformer.getClass().getName() + ", class=" + dotName, t);
                return transformViaCoreChain(fallbackHybrid, fallbackRender, dotName, classBytes);
            }
        }
        return current;
    }

    private static byte[] transformViaCoreChain(final HybridWeaverTransformer hybrid,
                                                final RenderThreadRedirectTransformer render,
                                                final String dotName,
                                                final byte[] classBytes) {
        byte[] current = hybrid.transform(dotName, dotName, classBytes);
        if (current == null) {
            current = classBytes;
        }
        final byte[] redirected = render.transform(dotName, dotName, current);
        return redirected != null ? redirected : current;
    }

}
