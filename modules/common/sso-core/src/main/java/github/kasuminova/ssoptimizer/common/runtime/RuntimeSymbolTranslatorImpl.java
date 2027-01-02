package github.kasuminova.ssoptimizer.common.runtime;

import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.function.UnaryOperator;

public final class RuntimeSymbolTranslatorImpl implements RuntimeSymbolTranslator {

    private static final MethodType MEMBER_TRANSLATOR_TYPE = MethodType.methodType(
            String.class, Class.class, String.class, String.class, boolean.class);

    private final String namespace;

    private final UnaryOperator<String> classNameTranslator;
    private final UnaryOperator<String> descriptorTranslator;
    private final MethodHandle          memberNameTranslator;

    public RuntimeSymbolTranslatorImpl(final String namespace,
                                       final UnaryOperator<String> classNameTranslator,
                                       final UnaryOperator<String> descriptorTranslator,
                                       final MethodHandle memberNameTranslator) {
        this.namespace = Objects.requireNonNull(namespace, "namespace");
        this.classNameTranslator = Objects.requireNonNull(classNameTranslator, "classNameTranslator");
        this.descriptorTranslator = Objects.requireNonNull(descriptorTranslator, "descriptorTranslator");
        this.memberNameTranslator = Objects.requireNonNull(memberNameTranslator, "memberNameTranslator");
        if (!MEMBER_TRANSLATOR_TYPE.equals(this.memberNameTranslator.type())) {
            throw new IllegalArgumentException(
                    "memberNameTranslator 签名不匹配: expected=" + MEMBER_TRANSLATOR_TYPE
                            + ", actual=" + this.memberNameTranslator.type());
        }
    }

    @Override
    public String namespace() {
        return namespace;
    }

    @Override
    public @Nullable String translateInternalClassName(final @Nullable String internalName) {
        if (internalName == null || internalName.isEmpty()) {
            return internalName;
        }
        return classNameTranslator.apply(internalName);
    }

    @Override
    public @Nullable String translateDescriptor(final @Nullable String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) {
            return descriptor;
        }
        return descriptorTranslator.apply(descriptor);
    }

    @Override
    public @Nullable String translateMemberName(final @Nullable Class<?> owner,
                                                final @Nullable String rawName,
                                                final @Nullable String descriptor,
                                                final boolean method) {
        if (rawName == null) {
            return null;
        }
        try {
            return (String) memberNameTranslator.invokeExact(owner, rawName, descriptor, method);
        } catch (final RuntimeException | Error failure) {
            throw failure;
        } catch (final Throwable failure) {
            throw new IllegalStateException("翻译运行期成员名失败: " + rawName, failure);
        }
    }

}
