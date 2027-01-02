package ssoptimizer.standalone.host;

import com.gtnewhorizons.retrofuturabootstrap.api.ClassNodeHandle;
import com.gtnewhorizons.retrofuturabootstrap.api.ExtensibleClassLoader;
import com.gtnewhorizons.retrofuturabootstrap.api.RfbClassTransformer;
import org.apache.logging.log4j.LogManager;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.util.jar.Manifest;

final class OpenClFallbackTransformer implements RfbClassTransformer {

    @Override
    public String id() {
        return "opencl-fallback";
    }

    @Override
    public boolean shouldTransformClass(ExtensibleClassLoader loader, Context context,
                                        @Nullable Manifest manifest, String name, ClassNodeHandle node) {
        return context == Context.SYSTEM
                && node.isPresent()
                && OpenClFallbackPatcher.TARGET_INTERNAL_NAME.equals(name.replace('.', '/'));
    }

    @Override
    public void transformClass(ExtensibleClassLoader loader, Context context, @Nullable Manifest manifest,
                               String name, ClassNodeHandle node) {
        byte[] original = node.computeBytes();
        if (original == null) {
            return;
        }
        byte[] patched = OpenClFallbackPatcher.patch(original);
        if (patched != original) {
            ClassNode replacement = new ClassNode();
            new ClassReader(patched).accept(replacement, 0);
            node.setNode(replacement);
            LogManager.getLogger(OpenClFallbackTransformer.class).info("已对 {} 应用 OpenCL 降级补丁 (SYSTEM)", name);
        }
    }

}
