package ssoptimizer.standalone.host;

import com.cleanroommc.lwjgly.LWJGLYTransformer;
import com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader;
import com.gtnewhorizons.retrofuturabootstrap.api.ClassNodeHandle;
import com.gtnewhorizons.retrofuturabootstrap.api.ExtensibleClassLoader;
import com.gtnewhorizons.retrofuturabootstrap.api.RfbClassTransformer;
import com.gtnewhorizons.retrofuturabootstrap.api.RfbPlugin;
import org.apache.logging.log4j.LogManager;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.jar.Manifest;

public final class SystemTransforms implements RfbPlugin {

    private static final String LWJGL_PREFIX = "org/lwjgl/";

    private static final Map<String, UnaryOperator<byte[]>> targets = new ConcurrentHashMap<>();

    @Override
    public RfbClassTransformer[] makeTransformers() {
        return new RfbClassTransformer[] {
                new LwjglyMergeTransformer(),
                new OpenClFallbackTransformer(),
                new MixinMemberInfoCaseTransformer(),
                new SystemTransformer()
        };
    }

    static void register(String binaryName, UnaryOperator<byte[]> transform) {
        String name = binaryName.replace('/', '.');
        RfbSystemClassLoader system = (RfbSystemClassLoader) ClassLoader.getSystemClassLoader();
        if (system.findCachedClass(name) != null) {
            throw new IllegalStateException("IME 目标已定义: " + name);
        }
        if (targets.putIfAbsent(name, transform) != null) {
            throw new IllegalStateException("重复的系统处理器: " + name);
        }
    }

    private static final class LwjglyMergeTransformer implements RfbClassTransformer {

        @Override
        public String id() {
            return "lwjgly";
        }

        @Override
        public boolean shouldTransformClass(ExtensibleClassLoader loader, Context context,
                                            @Nullable Manifest manifest, String name, ClassNodeHandle node) {
            if (context != Context.SYSTEM || !node.isPresent()) {
                return false;
            }
            String internalName = name.replace('.', '/');
            return internalName.startsWith(LWJGL_PREFIX) && LWJGLYTransformer.handles(internalName);
        }

        @Override
        public void transformClass(ExtensibleClassLoader loader, Context context, @Nullable Manifest manifest,
                                   String name, ClassNodeHandle node) {
            String internalName = name.replace('.', '/');
            byte[] original = node.computeBytes();
            if (original == null) {
                return;
            }
            byte[] merged = LWJGLYTransformer.transform(internalName, original);
            if (merged != null && merged != original) {
                ClassNode replacement = new ClassNode();
                new ClassReader(merged).accept(replacement, 0);
                node.setNode(replacement);
                LogManager.getLogger(SystemTransforms.class).debug("已合并 LWJGLY 适配层 {} (SYSTEM)", internalName);
            }
        }

    }

    private static final class SystemTransformer implements RfbClassTransformer {

        @Override
        public String id() {
            return "ime";
        }

        @Override
        public boolean shouldTransformClass(ExtensibleClassLoader loader, Context context,
                                            @Nullable Manifest manifest, String name, ClassNodeHandle node) {
            return context == Context.SYSTEM && node.isPresent() && targets.containsKey(name.replace('/', '.'));
        }

        @Override
        public void transformClass(ExtensibleClassLoader loader, Context context, @Nullable Manifest manifest,
                                   String name, ClassNodeHandle node) {
            UnaryOperator<byte[]> transform = targets.get(name.replace('/', '.'));
            byte[] original = node.computeBytes();
            if (transform == null || original == null) {
                return;
            }
            byte[] result = transform.apply(original);
            if (result == null) {
                throw new IllegalStateException("IME 字节码与目标不匹配: " + name);
            }
            ClassNode replacement = new ClassNode();
            new ClassReader(result).accept(replacement, 0);
            node.setNode(replacement);
            LogManager.getLogger(SystemTransforms.class).debug("已变换 {} (SYSTEM)", name);
        }

    }

}
