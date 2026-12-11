package github.kasuminova.ssoptimizer.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.util.function.Predicate;

public final class SaveMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    public SaveMixinConfigPlugin() {
        super();
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.endsWith(".save.XStreamFieldAliasingMapperMixin")) {
            return hasXStreamMembers(mixinClassName, targetClassName, node -> {
                final String store = "Lcom/thoughtworks/xstream/core/util/MemberStore;";
                return node.fields.stream().anyMatch(f -> f.name.equals("fieldToAliasMap") && f.desc.equals(store))
                        && node.fields.stream().anyMatch(f -> f.name.equals("aliasToFieldMap") && f.desc.equals(store))
                        && hasMethod(node, "getMember", "(Ljava/lang/Class;Ljava/lang/String;" + store + ")Ljava/lang/String;");
            });
        }
        if (mixinClassName.endsWith(".save.XStreamMemberStoreMixin")) {
            return hasXStreamMembers(mixinClassName, targetClassName, node -> node.fields.stream()
                    .anyMatch(f -> f.name.equals("types") && f.desc.equals("Ljava/util/Map;"))
                    && hasMethod(node, "get", "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;")
                    && hasMethod(node, "put", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;"));
        }
        if (mixinClassName.endsWith(".save.XStreamReflectionConverterMixin")) {
            return hasXStreamMembers(mixinClassName, "com.thoughtworks.xstream.core.util.MemberDictionary",
                    node -> hasMethod(node, "<init>", "()V")
                            && hasMethod(node, "add", "(Ljava/lang/Class;Ljava/lang/String;)Z"));
        }
        return true;
    }

    private static boolean hasMethod(final ClassNode node, final String name, final String descriptor) {
        return node.methods.stream().anyMatch(m -> m.name.equals(name) && m.desc.equals(descriptor));
    }

    private boolean hasXStreamMembers(final String mixin, final String type, final Predicate<ClassNode> test) {
        try {
            if (test.test(MixinService.getService().getBytecodeProvider().getClassNode(type, false))) {
                return true;
            }
            logger.debug("[SSOptimizer] 当前 XStream 的成员签名与 " + mixin + " 不匹配，使用原库实现：" + type);
            return false;
        } catch (ClassNotFoundException ex) {
            logger.debug("[SSOptimizer] 当前 XStream 缺少 " + type + "，跳过 " + mixin);
            return false;
        } catch (IOException ex) {
            throw new IllegalStateException("读取 XStream 类结构失败：" + type, ex);
        }
    }
}
