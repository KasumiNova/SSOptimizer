package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.loading.scripts.ScriptClassLoader;
import com.fs.starfarer.loading.scripts.ScriptStore;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.loading.spec.DeferredScriptLoadCoordinator;
import org.apache.log4j.Logger;
import org.codehaus.janino.JavaSourceClassLoader;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(ScriptStore.class)
public abstract class ScriptStoreDeferredLoadingMixin {

    @Shadow(remap = false)
    private static Logger logger;

    @Shadow(remap = false)
    private static volatile JavaSourceClassLoader sourceClassLoader;

    @Shadow(remap = false)
    private static volatile ScriptClassLoader scriptClassLoader;

    @Shadow(remap = false)
    private static volatile ObjectRepository objectRepository;

    @Shadow(remap = false)
    private static List<String> scriptNames;

    @Shadow(remap = false)
    private static volatile @Nullable List<String> jarFiles;

    @Shadow(remap = false)
    public static Map<String, Class> classCache;

    @Shadow(remap = false)
    private static @Nullable Exception loadException;

    @Shadow(remap = false)
    private static @Nullable Thread scriptLoadThread;

    @Shadow(remap = false)
    @Final
    private static @Nullable Set<String> scriptClassNames;

    @Shadow(remap = false)
    private static volatile boolean scriptsLoaded;

    @Shadow(remap = false)
    private static volatile boolean waitingForScripts;

    @Invoker(value = "createSourceClassLoader", remap = false)
    private static void ssoptimizer$createSourceClassLoader(ClassLoader parent) {
        throw new UnsupportedOperationException("invoker");
    }

    @Inject(method = "<clinit>", at = @At("TAIL"), remap = false)
    private static void ssoptimizer$useConcurrentClassCache(final CallbackInfo ci) {
        classCache = new ConcurrentHashMap<>();
    }

    @Inject(method = "startLoadingThread()V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$startDeferredLoadingThread(final CallbackInfo ci) {
        loadException = null;
        scriptsLoaded = false;
        waitingForScripts = false;
        final long generation = DeferredScriptLoadCoordinator.beginLoadingSession();
        final DeferredScriptLoadCoordinator.ScriptStoreBridge bridge = DeferredScriptLoadCoordinator.ScriptStoreBridge.of(
                ScriptStoreDeferredLoadingMixin::ssoptimizer$initializeSourceClassLoader,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$drainScriptNames,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$snapshotPluginClassNames,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$snapshotEnabledModPluginClassNames,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$loadAndRegisterPriorityScript,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$registerInObjectRepository,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$markScriptsLoaded,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$isWaitingForScripts,
                ScriptStoreDeferredLoadingMixin::ssoptimizer$recordLoadException);
        final Thread thread = new Thread(
                () -> DeferredScriptLoadCoordinator.runPriorityLoading(
                        generation,
                        bridge,
                        DeferredScriptLoadCoordinator::dispatchBackgroundWarmup),
                "SSOptimizer-ScriptLoad");
        scriptLoadThread = thread;
        thread.start();
        ci.cancel();
    }

    @Inject(method = "waitForLoading()V", at = @At("HEAD"), remap = false)
    private static void ssoptimizer$wakeScriptLoaderOnWait(final CallbackInfo ci) {
        waitingForScripts = true;
        DeferredScriptLoadCoordinator.notifyWaitingForScripts();
    }

    @Unique
    private static JavaSourceClassLoader ssoptimizer$initializeSourceClassLoader() {
        ClassLoader parent = scriptClassLoader;
        final List<String> jars = jarFiles;
        if (jars != null && !jars.isEmpty()) {
            final URL[] urls = new URL[jars.size()];
            int index = 0;
            for (final String jarPath : jars) {
                final File file = new File(jarPath);
                try {
                    urls[index] = file.toURI().toURL();
                    logger.info("Getting ready to load jar file [" + jarPath + "]");
                } catch (final MalformedURLException e) {
                    logger.error(e.getMessage(), e);
                }
                index++;
            }
            logger.info("Loading jar files");
            parent = new URLClassLoader(urls, scriptClassLoader);
        }
        ssoptimizer$createSourceClassLoader(parent);
        return sourceClassLoader;
    }

    @Unique
    private static List<String> ssoptimizer$drainScriptNames() {
        synchronized (scriptNames) {
            if (scriptNames.isEmpty()) {
                return List.of();
            }
            final List<String> drained = new ArrayList<>(scriptNames);
            scriptNames.clear();
            return drained;
        }
    }

    @Unique
    private static Set<String> ssoptimizer$snapshotPluginClassNames() {
        if (scriptClassNames == null || scriptClassNames.isEmpty()) {
            return Set.of();
        }
        return new LinkedHashSet<>(scriptClassNames);
    }

    @Unique
    private static Set<String> ssoptimizer$snapshotEnabledModPluginClassNames() {
        final ModManager modManager = ModManager.getInstance();
        if (modManager == null) {
            return Set.of();
        }
        final List<ModManager.ModSpec> enabledMods = modManager.getEnabledMods();
        if (enabledMods == null || enabledMods.isEmpty()) {
            return Set.of();
        }
        final Set<String> modPlugins = new LinkedHashSet<>(enabledMods.size());
        for (final ModManager.ModSpec spec : enabledMods) {
            if (spec == null) {
                continue;
            }
            final String pluginClass = spec.getModPluginClassName();
            if (pluginClass != null && !pluginClass.isBlank()) {
                modPlugins.add(pluginClass);
            }
        }
        return modPlugins;
    }

    @Unique
    private static void ssoptimizer$loadAndRegisterPriorityScript(final String className,
                                                                  final boolean addToRepository)
            throws Throwable {
        boolean loadedFromParent = false;
        try {
            final Object probe = Class.forName(className, true, sourceClassLoader).newInstance();
            if (probe != null) {
                if (addToRepository) {
                    final Object instance = ScriptStore.loadScriptInstance(className);
                    objectRepository.add(instance);
                }
                loadedFromParent = true;
            }
        } catch (final Throwable t) {
            if (logger.isDebugEnabled()) {
                logger.debug("[SSOptimizer] 脚本未能直接通过无参构造实例化，将走编译加载路径: " + className, t);
            }
        }
        if (loadedFromParent) {
            logger.info("Class [" + className
                    + "] already loaded (perhaps from jar file, or due to a reference from another class), skipping compilation.");
        } else {
            logger.info("Compiling script [" + className + "]");
            sourceClassLoader.loadClass(className);
            if (addToRepository) {
                final Object instance = ScriptStore.loadScriptInstance(className);
                objectRepository.add(instance);
            }
        }
    }

    @Unique
    private static void ssoptimizer$registerInObjectRepository(final String className) {
        final Object instance = ScriptStore.loadScriptInstance(className);
        objectRepository.add(instance);
    }

    @Unique
    private static void ssoptimizer$markScriptsLoaded(final boolean loaded) {
        scriptsLoaded = loaded;
    }

    @Unique
    private static boolean ssoptimizer$isWaitingForScripts() {
        return waitingForScripts;
    }

    @Unique
    private static void ssoptimizer$recordLoadException(final Exception exception) {
        loadException = exception;
    }

}
