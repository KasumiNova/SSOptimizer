package github.kasuminova.ssoptimizer.common.runtime;

import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;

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
    public String translateInternalClassName(final String internalName) {
        if (internalName == null || internalName.isEmpty()) {
            return internalName;
        }
        return classNameTranslator.apply(internalName);
    }

    @Override
    public String translateDescriptor(final String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) {
            return descriptor;
        }
        return descriptorTranslator.apply(descriptor);
    }

    @Override
    public String translateMemberName(final Class<?> owner,
                                      final String rawName,
                                      final String descriptor,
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
