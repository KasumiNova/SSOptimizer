package ssoptimizer.standalone.host;

import com.cleanroommc.lwjgly.LWJGLY;
import com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader;
import com.llamalad7.mixinextras.MixinExtrasBootstrap;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.apache.logging.log4j.LogManager;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.Mixins;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public final class StandaloneTweaker implements ITweaker {
    private static final String SHARED = LaunchPlan.PAYLOAD_PACKAGE + "bootstrap.SharedBootstrap";
    private static final String HYBRID = LaunchPlan.PAYLOAD_PACKAGE + "bootstrap.HybridWeaverTransformer";
    private static final String GL = LaunchPlan.FLARE2D_GLBRIDGE_PACKAGE + "asm.RenderThreadRedirectTransformer";
    private static final String MIXIN_CONFIG_LIST = "META-INF/ssoptimizer-mixins.list";
    private boolean optimizerEnabled;
    private List<String> arguments = List.of();

    @Override public void acceptOptions(List<String> args, File gameDir, File assetsDir, String profile) {
        arguments = List.copyOf(args);
    }

    @Override public void injectIntoClassLoader(LaunchClassLoader loader) {
        var system = (RfbSystemClassLoader) ClassLoader.getSystemClassLoader();
        try {
            LaunchPlan plan = LaunchPlan.read();
            StandaloneStage.recordInitialEnabledMods(plan.enabledModIds);
            System.setProperty("ssoptimizer.standalone.profile", plan.profile);
            optimizerEnabled = plan.payload != null;
            loader.addClassLoaderExclusion("ssoptimizer.standalone.host.");
            loader.addClassLoaderExclusion(LaunchPlan.UTIL_PACKAGE);
            loader.addClassLoaderExclusion(LaunchPlan.STRIDE_PACKAGE);
            for (String prefix : LaunchPlan.FLARE2D_SYSTEM_PREFIXES) {
                loader.addClassLoaderExclusion(prefix);
            }
            loader.addClassLoaderExclusion("com.cleanroommc.lwjgly.");
            loader.addClassLoaderExclusion("org.apache.log4j.");
            loader.addClassLoaderExclusion("com.google.gson.");
            loader.addClassLoaderExclusion("it.unimi.dsi.fastutil.");
            loader.addClassLoaderExclusion("org.jctools.");
            loader.addClassLoaderExclusion("com.github.luben.zstd.");
            loader.addClassLoaderExclusion("one.profiler.");
            loader.addTransformerExclusion("org.spongepowered.");
            loader.addTransformerExclusion("com.llamalad7.mixinextras.");
            loader.addTransformerExclusion(LaunchPlan.PAYLOAD_PACKAGE + "bootstrap.");
            loader.addTransformerExclusion(LaunchPlan.PAYLOAD_PACKAGE + "asm.");
            loader.addTransformerExclusion(LaunchPlan.PAYLOAD_PACKAGE + "common.config.");
            loader.addTransformerExclusion(LaunchPlan.PAYLOAD_PACKAGE + "common.runtime.");
            loader.addTransformerExclusion(LaunchPlan.FLARE2D_GLBRIDGE_PACKAGE + "asm.");
            loader.addTransformerExclusion(LaunchPlan.PAYLOAD_PACKAGE + "mapping.");
            system.childDelegations.add("com.fs.");
            if (optimizerEnabled) {
                system.childDelegations.add(LaunchPlan.FLARE2D_GLBRIDGE_PACKAGE);
                system.childDelegations.add(LaunchPlan.PAYLOAD_PACKAGE + "asm.render.");
            }
            SdlWindowBridge windowBridge = new SdlWindowBridge();
            LWJGLY.setWindowBridge(windowBridge);
            WindowPlatformBridges.register(windowBridge);
            StandaloneStage.bindDesktopAspectSource(windowBridge::desktopAspectRatio);
            PreparedSources.install(plan, loader);
            FlavorHost.initialize(plan, loader, false);
            if (optimizerEnabled) {
                for (LaunchPlan.SsoModEntry ssoMod : plan.ssoMods) {
                    if (!ssoMod.isActive()) {
                        continue;
                    }
                    for (String exclusion : ssoMod.transformerExclusions()) {
                        if (!exclusion.isBlank()) {
                            loader.addTransformerExclusion(exclusion);
                        }
                    }
                    if (!ssoMod.modMixins().isEmpty()) {
                        SandboxMixinSupport.markModMixinsRegistered();
                    }
                }
                if (SandboxMixinSupport.hasModMixins()) {
                    SandboxMixinSupport.installBootstrapModSources(plan);
                }
                loader.registerTransformer(HYBRID);
                loader.registerTransformer(GL);
            }
            if (optimizerEnabled && SandboxMixinSupport.hasModMixins() && System.getProperty("mixin.service") == null) {
                System.setProperty("mixin.service", SsoMixinService.class.getName());
            }
            MixinBootstrap.init();
            MixinExtrasBootstrap.init();
            Mixins.addConfiguration("mixins.ssoptimizer.standalone.json");
            if (FlavorHost.NAMESPACE.equals("obf")) Mixins.addConfiguration("mixins.ssoptimizer.obf-save.json");
            boolean scriptSandbox = true;
            UnaryOperator<ClassLoader> enterDefiningLoader = null;
            Consumer<ClassLoader> exitDefiningLoader = null;
            if (optimizerEnabled) {
                for (String config : readMixinConfigs(loader)) {
                    Mixins.addConfiguration(config);
                }
                for (LaunchPlan.SsoModEntry ssoMod : plan.ssoMods) {
                    if (!ssoMod.isActive()) {
                        continue;
                    }
                    for (String mixinConfig : ssoMod.mixins()) {
                        if (!mixinConfig.isBlank()) {
                            Mixins.addConfiguration(mixinConfig);
                        }
                    }
                    for (String modMixinConfig : ssoMod.modMixins()) {
                        if (!modMixinConfig.isBlank()) {
                            Mixins.addConfiguration(modMixinConfig);
                        }
                    }
                }
                Class<?> sharedBootstrap = startPayload(loader);
                StandaloneStage.setRenderThreadEnabled(queryRenderThreadEnabled(sharedBootstrap));
                scriptSandbox = queryScriptSandbox(sharedBootstrap);
                enterDefiningLoader = bindEnterDefiningLoader(sharedBootstrap);
                exitDefiningLoader = bindExitDefiningLoader(sharedBootstrap);
                initializeSsoMods(sharedBootstrap, plan, scriptSandbox);
            } else {
                StandaloneStage.setRenderThreadEnabled(false);
            }
            if (!scriptSandbox) {
                for (String plugin : plan.plugins) {
                    if (!LaunchPlan.isSystem(plugin)) system.childDelegations.add(plugin);
                }
                FlavorHost.mountModsOnLaunch(plan, loader);
                SandboxMixinSupport.releaseBootstrapModSources();
            }
            PreparedSources.configureSandbox(scriptSandbox, enterDefiningLoader, exitDefiningLoader);
            long activeSsoMods = plan.ssoMods.stream().filter(LaunchPlan.SsoModEntry::isActive).count();
            LogManager.getLogger(StandaloneTweaker.class).info(
                    "Standalone mounted {} archives, {} mod jars, {} active SSO mods (total {}), payload={}, scriptSandbox={}, stage={}",
                    plan.archives.size(), plan.mods.size(), activeSsoMods, plan.ssoMods.size(),
                    plan.payload, scriptSandbox, StandaloneStage.currentStage());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot mount prepared Standalone archives", e);
        }
    }

    private static List<String> readMixinConfigs(LaunchClassLoader loader) throws IOException {
        try (InputStream stream = loader.getResourceAsStream(MIXIN_CONFIG_LIST)) {
            if (stream == null) {
                throw new IllegalStateException("缺少 Mixin 配置清单: " + MIXIN_CONFIG_LIST);
            }
            var configs = new ArrayList<String>();
            try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty()) {
                        configs.add(trimmed);
                    }
                }
            }
            if (configs.isEmpty()) {
                throw new IllegalStateException("Mixin 配置清单为空: " + MIXIN_CONFIG_LIST);
            }
            return List.copyOf(configs);
        }
    }

    private static Class<?> startPayload(LaunchClassLoader loader) {
        try {
            Class<?> entry = Class.forName(SHARED, false, loader);
            MethodHandles.publicLookup().findStatic(entry, "install", MethodType.methodType(void.class, BiConsumer.class))
                    .invokeExact((BiConsumer<String, UnaryOperator<byte[]>>) SystemTransforms::register);
            return entry;
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Cannot invoke shared Standalone bootstrap: " + SHARED, e);
        }
    }

    private static void initializeSsoMods(Class<?> sharedBootstrap, LaunchPlan plan, boolean scriptSandbox) {
        try {
            String homeDir = System.getProperty("ssoptimizer.standalone.home", "");
            String gameDir = System.getProperty("ssoptimizer.standalone.game", "");
            MethodHandles.publicLookup()
                    .findStatic(sharedBootstrap, "initializeSsoMods",
                            MethodType.methodType(void.class, Properties.class, String.class, String.class, String.class, boolean.class))
                    .invokeExact(plan.rawProperties, homeDir, gameDir, FlavorHost.NAMESPACE, scriptSandbox);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Cannot initialize SSO mods on " + SHARED, e);
        }
    }

    private static boolean queryScriptSandbox(Class<?> sharedBootstrap) {
        try {
            return (boolean) MethodHandles.publicLookup()
                    .findStatic(sharedBootstrap, "isScriptSandboxEnabled", MethodType.methodType(boolean.class))
                    .invokeExact();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Cannot read loading.scriptSandbox from " + SHARED, e);
        }
    }

    private static boolean queryRenderThreadEnabled(Class<?> sharedBootstrap) {
        try {
            return (boolean) MethodHandles.publicLookup()
                    .findStatic(sharedBootstrap, "isRenderThreadEnabled", MethodType.methodType(boolean.class))
                    .invokeExact();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Cannot read render thread mode from " + SHARED, e);
        }
    }

    private static UnaryOperator<ClassLoader> bindEnterDefiningLoader(Class<?> sharedBootstrap) {
        try {
            MethodHandle handle = MethodHandles.publicLookup().findStatic(
                    sharedBootstrap,
                    "enterDefiningLoader",
                    MethodType.methodType(ClassLoader.class, ClassLoader.class)
            );
            return loader -> {
                try {
                    return (ClassLoader) handle.invokeExact(loader);
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable e) {
                    throw new IllegalStateException("Failed to enter defining class loader context", e);
                }
            };
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot bind enterDefiningLoader on " + SHARED, e);
        }
    }

    private static Consumer<ClassLoader> bindExitDefiningLoader(Class<?> sharedBootstrap) {
        try {
            MethodHandle handle = MethodHandles.publicLookup().findStatic(
                    sharedBootstrap,
                    "exitDefiningLoader",
                    MethodType.methodType(void.class, ClassLoader.class)
            );
            return previous -> {
                try {
                    handle.invokeExact(previous);
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable e) {
                    throw new IllegalStateException("Failed to exit defining class loader context", e);
                }
            };
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot bind exitDefiningLoader on " + SHARED, e);
        }
    }

    @Override public String getLaunchTarget() {
        return "com.fs.starfarer.StarfarerLauncher";
    }

    @Override public String[] getLaunchArguments() { return arguments.toArray(String[]::new); }
}
