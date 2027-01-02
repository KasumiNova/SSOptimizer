package ssoptimizer.standalone.host;

import com.gtnewhorizons.retrofuturabootstrap.api.ClassNodeHandle;
import com.gtnewhorizons.retrofuturabootstrap.api.ExtensibleClassLoader;
import com.gtnewhorizons.retrofuturabootstrap.api.RfbClassTransformer;
import org.apache.logging.log4j.LogManager;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.util.jar.Manifest;

final class MixinMemberInfoCaseTransformer implements RfbClassTransformer {

    @Override
    public String id() {
        return "mixin-case-sensitive";
    }

    @Override
    public boolean shouldTransformClass(ExtensibleClassLoader loader, Context context,
                                        @Nullable Manifest manifest, String name, ClassNodeHandle node) {
        return context == Context.SYSTEM
                && node.isPresent()
                && MixinMemberInfoCasePatcher.TARGET_INTERNAL_NAME.equals(name.replace('.', '/'));
    }

    @Override
    public void transformClass(ExtensibleClassLoader loader, Context context, @Nullable Manifest manifest,
                               String name, ClassNodeHandle node) {
        byte[] original = node.computeBytes();
        if (original == null) {
            return;
        }
        byte[] patched = MixinMemberInfoCasePatcher.patch(original);
        ClassNode replacement = new ClassNode();
        new ClassReader(patched).accept(replacement, 0);
        node.setNode(replacement);
        LogManager.getLogger(MixinMemberInfoCaseTransformer.class)
                .info("已对 {} 应用大小写敏感匹配补丁 (SYSTEM)", name);
    }

}
