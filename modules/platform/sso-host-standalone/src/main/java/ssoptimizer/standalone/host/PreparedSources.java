package ssoptimizer.standalone.host;

import com.gtnewhorizons.retrofuturabootstrap.Main;
import com.gtnewhorizons.retrofuturabootstrap.api.RfbClassTransformer;
import com.gtnewhorizons.retrofuturabootstrap.api.RfbClassTransformerHandle;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.apache.logging.log4j.LogManager;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.Manifest;

public final class PreparedSources {

    private static final String MIXIN_PROXY_TRANSFORMER     = "org.spongepowered.asm.mixin.transformer.Proxy";
    private static final String RENDER_REDIRECT_TRANSFORMER = LaunchPlan.PAYLOAD_PACKAGE + "asm.render.RenderThreadRedirectTransformer";

    private static volatile @Nullable PreparedSources active;

    private final LaunchPlan        plan;
    private final LaunchClassLoader launch;

    private final ConcurrentHashMap<String, Boolean> launchManaged = new ConcurrentHashMap<>();

    private final AtomicInteger dynamicModGeneration = new AtomicInteger();

    private volatile boolean sandboxEnabled = true;

    private volatile @Nullable UnaryOperator<@Nullable ClassLoader> enterDefiningLoader;
    private volatile @Nullable Consumer<@Nullable ClassLoader>      exitDefiningLoader;

    private PreparedSources(LaunchPlan plan, LaunchClassLoader launch) {
        this.plan = plan;
        this.launch = launch;
    }

    static synchronized void install(LaunchPlan plan, LaunchClassLoader loader) {
        if (active != null) {
            throw new IllegalStateException("启动清单已安装");
        }
        active = new PreparedSources(plan, loader);
    }

    static void configureSandbox(boolean enabled,
                                 @Nullable UnaryOperator<@Nullable ClassLoader> enterDefiningLoader,
                                 @Nullable Consumer<@Nullable ClassLoader> exitDefiningLoader) {
        PreparedSources sources = active;
        if (sources == null) {
            throw new IllegalStateException("启动清单尚未安装");
        }
        sources.sandboxEnabled = enabled;
        sources.enterDefiningLoader = enterDefiningLoader;
        sources.exitDefiningLoader = exitDefiningLoader;
    }

    public static ClassLoader scriptParent(ClassLoader original, List<String> jarFiles) {
        PreparedSources sources = Objects.requireNonNull(active, "启动清单尚未安装");
        boolean sandbox = sources.sandboxEnabled;
        try {
            var resolved = new ArrayList<Path>();
            for (String jar : jarFiles) {
                Path source = Path.of(jar);
                Path mounted = sources.plan.namedSource(source);
                if (mounted == null) {
                    synchronized (sources) {
                        mounted = sources.plan.namedSource(source);
                        if (mounted == null) {
                            mounted = FlavorHost.prepareDynamicMod(sources.plan, source, sources.launch, !sandbox);
                            sources.dynamicModGeneration.incrementAndGet();
                            sources.launchManaged.values().removeIf(managed -> !managed);
                        }
                    }
                }
                resolved.add(mounted);
            }
            ClassLoader parent = original;
            if (original.getClass() == URLClassLoader.class) {
                parent = original.getParent();
                ((URLClassLoader) original).close();
            }
            if (sandbox) {
                return sources.createSandboxedScriptParent(resolved, parent);
            }
            URL[] urls = new URL[resolved.size()];
            for (int i = 0; i < urls.length; i++) {
                urls[i] = resolved.get(i).toUri().toURL();
            }
            return sources.new LegacyScriptParent(urls, parent);
        } catch (IOException e) {
            throw new IllegalStateException("无法建立模组脚本类路径: " + jarFiles, e);
        }
    }

    private SandboxedScriptParent createSandboxedScriptParent(List<Path> resolved, ClassLoader parent) throws IOException {
        SandboxedScriptParent loader = new SandboxedScriptParent(
                parent,
                (definingLoader, name, manifest, original) -> transformViaLaunch(
                        definingLoader,
                        launch,
                        enterDefiningLoader,
                        exitDefiningLoader,
                        name,
                        manifest,
                        original));
        FlavorHost.mountSandboxMods(plan, resolved, loader::recordPublicUrl, loader::addArchiveUrl);
        if (SandboxMixinSupport.hasModMixins()) {
            SandboxMixinSupport.attachSandboxLoader(loader);
        }
        return loader;
    }

    static SandboxedScriptParent createSandboxedForTests(ClassLoader parent,
                                                         List<Path> archives,
                                                         BiFunction<String, byte[], byte[]> normalizer,
                                                         @Nullable SandboxTransformer transformer)
            throws IOException {
        SandboxedScriptParent loader = new SandboxedScriptParent(parent, transformer);
        ArchiveClassPath.mount(
                loader::recordPublicUrl,
                loader::addArchiveUrl,
                archives,
                Set.of(),
                Map.of(),
                url -> true,
                normalizer);
        return loader;
    }

    @FunctionalInterface
    interface SandboxTransformer {

        byte @Nullable [] transform(ClassLoader definingLoader, String name, @Nullable Manifest manifest, byte[] original)
                throws ClassNotFoundException;

    }

    private static byte[] transformViaLaunch(ClassLoader definingLoader,
                                             @Nullable LaunchClassLoader launch,
                                             @Nullable UnaryOperator<@Nullable ClassLoader> enterDefiningLoader,
                                             @Nullable Consumer<@Nullable ClassLoader> exitDefiningLoader,
                                             String name,
                                             @Nullable Manifest manifest,
                                             byte[] original)
            throws ClassNotFoundException {
        if (launch == null) {
            return original;
        }
        byte[] current = original;
        ClassLoader previous = enterDefiningLoader != null ? enterDefiningLoader.apply(definingLoader) : null;
        try {
            List<IClassTransformer> transformers = launch.getTransformers();
            if (transformers != null) {
                IClassTransformer mixinProxy = null;
                IClassTransformer renderRedirect = null;
                for (IClassTransformer transformer : transformers) {
                    if (transformer == null) {
                        continue;
                    }
                    String transformerClass = transformer.getClass().getName();
                    if (MIXIN_PROXY_TRANSFORMER.equals(transformerClass)) {
                        mixinProxy = transformer;
                        continue;
                    }
                    if (RENDER_REDIRECT_TRANSFORMER.equals(transformerClass)) {
                        renderRedirect = transformer;
                    }
                    byte[] next = transformer.transform(name, name, current);
                    if (next != null) {
                        current = next;
                    }
                }
                if (mixinProxy != null && SandboxMixinSupport.hasModMixins()) {
                    byte[] beforeMixin = current;
                    byte[] afterMixin = mixinProxy.transform(name, name, beforeMixin);
                    if (afterMixin != null) {
                        current = afterMixin;
                    }
                    // Mixin 织入体中可能新增原始 LWJGL 调用，此处对织入结果再执行一次幂等渲染线程重定向。
                    if (current != beforeMixin && renderRedirect != null) {
                        byte[] redirected = renderRedirect.transform(name, name, current);
                        if (redirected != null) {
                            current = redirected;
                        }
                    }
                }
            }
            List<RfbClassTransformerHandle> rfbTransformers = Main.getRfbTransformers();
            if (rfbTransformers != null && !rfbTransformers.isEmpty()) {
                current = launch.runRfbTransformers(
                        rfbTransformers,
                        RfbClassTransformer.Context.LCL_WITH_TRANSFORMS,
                        manifest,
                        name,
                        current);
            }
            return current;
        } catch (SecurityException | LinkageError failure) {
            throw failure;
        } catch (Throwable failure) {
            LogManager.getLogger(PreparedSources.class).warn("模组类字节码变换失败: {}", name, failure);
            throw new ClassNotFoundException("模组类字节码变换失败: " + name, failure);
        } finally {
            if (exitDefiningLoader != null) {
                exitDefiningLoader.accept(previous);
            }
        }
    }

    private final class LegacyScriptParent extends URLClassLoader {

        LegacyScriptParent(URL[] urls, ClassLoader parent) {
            super("SSOptimizer-ScriptParent", urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
            if (LaunchPlan.isSystem(name)) {
                return super.loadClass(name, resolve);
            }
            Boolean managed = launchManaged.get(name);
            URL resource = null;
            if (managed == null) {
                int genBefore = dynamicModGeneration.get();
                resource = launch.findResource(name.replace('.', '/') + ".class");
                managed = resource != null;
                // 仅在负查找期间未挂载新动态模组时写入负缓存，避免并发挂载残留过期 false。
                if (managed || dynamicModGeneration.get() == genBefore) {
                    launchManaged.put(name, managed);
                }
            }
            if (!managed) {
                return super.loadClass(name, resolve);
            }
            try {
                // 必须经过游戏的脚本访问检查，受管理的类由其父级 Launch 定义。
                return getParent().loadClass(name);
            } catch (ClassNotFoundException failure) {
                URL actualResource = resource != null ? resource : launch.findResource(name.replace('.', '/') + ".class");
                String message = "Launch 定义失败，已阻止脚本加载器重新定义: " + name + "，资源=" + actualResource + "，加载器=" + launch;
                LogManager.getLogger(PreparedSources.class).error(message, failure);
                throw new LinkageError(message, failure);
            }
        }

    }

    static final class SandboxedScriptParent extends URLClassLoader {

        static {
            registerAsParallelCapable();
        }

        private final @Nullable SandboxTransformer transformer;

        private final CopyOnWriteArrayList<URL> publicUrls = new CopyOnWriteArrayList<>();

        private final Set<String> loggedBlockedClasses = ConcurrentHashMap.newKeySet();

        SandboxedScriptParent(ClassLoader parent, @Nullable SandboxTransformer transformer) {
            super("SSOptimizer-ScriptParent", new URL[0], Objects.requireNonNull(parent, "parent"));
            this.transformer = transformer;
        }

        void recordPublicUrl(@Nullable URL url) {
            if (url != null) {
                publicUrls.add(url);
            }
        }

        void addArchiveUrl(URL url) {
            super.addURL(url);
        }

        @Override
        public URL[] getURLs() {
            return publicUrls.toArray(URL[]::new);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
                try {
                    // 始终优先委托父加载器（ScriptClassLoader），使受限系统类按原版沙盒规则抛出 SecurityException。
                    Class<?> parentLoaded = getParent().loadClass(name);
                    if (resolve) {
                        resolveClass(parentLoaded);
                    }
                    return parentLoaded;
                } catch (SecurityException blocked) {
                    if (loggedBlockedClasses.size() < 256 && loggedBlockedClasses.add(name)) {
                        LogManager.getLogger(PreparedSources.class).warn(
                                "脚本沙盒拦截类加载（后续同类拦截不再重复记录）: {} ({})",
                                name,
                                blocked.getMessage());
                    }
                    throw blocked;
                } catch (ClassNotFoundException notInParent) {
                    if (LaunchPlan.isSystem(name)) {
                        throw notInParent;
                    }
                    Class<?> defined = findClass(name);
                    if (resolve) {
                        resolveClass(defined);
                    }
                    return defined;
                }
            }
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            String entryName = name.replace('.', '/') + ".class";
            URL resource = findResource(entryName);
            if (resource == null) {
                throw new ClassNotFoundException(name);
            }
            Manifest manifest = null;
            URL codeSourceUrl = resource;
            CodeSigner[] signers = null;
            byte[] raw;
            try {
                URLConnection connection = resource.openConnection();
                if (connection instanceof JarURLConnection jarConn) {
                    manifest = jarConn.getManifest();
                    codeSourceUrl = jarConn.getURL();
                    JarEntry entry = jarConn.getJarEntry();
                    if (entry != null) {
                        signers = entry.getCodeSigners();
                    }
                }
                try (InputStream in = connection.getInputStream()) {
                    raw = in.readAllBytes();
                }
            } catch (IOException failure) {
                throw new ClassNotFoundException("无法读取沙盒模组类 " + name + " @ " + resource, failure);
            }

            byte[] bytes = transformer != null ? transformer.transform(this, name, manifest, raw) : raw;
            if (bytes == null) {
                throw new ClassNotFoundException("模组类变换后字节为空: " + name);
            }
            if (signers != null && bytes != raw) {
                throw new SecurityException("已签名模组类需要改写: " + name);
            }

            ensurePackage(name, manifest, codeSourceUrl);
            return defineClass(name, bytes, 0, bytes.length, new CodeSource(codeSourceUrl, signers));
        }

        private void ensurePackage(String className, @Nullable Manifest manifest, URL codeSourceUrl) {
            int lastDot = className.lastIndexOf('.');
            if (lastDot < 0) {
                return;
            }
            String packageName = className.substring(0, lastDot);
            if (verifyPackage(packageName, manifest, codeSourceUrl)) {
                return;
            }
            try {
                if (manifest != null) {
                    definePackage(packageName, manifest, codeSourceUrl);
                } else {
                    definePackage(packageName, null, null, null, null, null, null, null);
                }
            } catch (IllegalArgumentException alreadyDefined) {
                if (!verifyPackage(packageName, manifest, codeSourceUrl)) {
                    throw alreadyDefined;
                }
            }
        }

        private boolean verifyPackage(String packageName, @Nullable Manifest manifest, URL codeSourceUrl) {
            Package pkg = getDefinedPackage(packageName);
            if (pkg == null) {
                return false;
            }
            if (pkg.isSealed()) {
                if (!pkg.isSealed(codeSourceUrl)) {
                    throw new SecurityException("sealing violation: package " + packageName + " is sealed");
                }
            } else if (isSealed(packageName, manifest)) {
                throw new SecurityException("sealing violation: can't seal package " + packageName + ": already loaded");
            }
            return true;
        }

        private static boolean isSealed(String packageName, @Nullable Manifest manifest) {
            if (manifest == null) {
                return false;
            }
            Attributes attributes = manifest.getAttributes(packageName.replace('.', '/') + "/");
            String perPackage = attributes == null ? null : attributes.getValue(Attributes.Name.SEALED);
            String sealed = perPackage == null ? manifest.getMainAttributes().getValue(Attributes.Name.SEALED) : perPackage;
            return "true".equalsIgnoreCase(sealed);
        }

    }

}
