package github.kasuminova.ssfwlib.pipeline;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public final class JniDescriptorParser {

    @FunctionalInterface
    public interface ClassResolver { Class<?> resolveInternalName(String internalName) throws ClassNotFoundException; }

    public record ParsedMethodDescriptor(List<String> parameterDescriptors, String returnDescriptor) {
    }

    private JniDescriptorParser() {
    }

    public static String parseFieldDescriptor(final @Nullable String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) {
            throw new IllegalArgumentException("Invalid field signature: " + descriptor);
        }
        final int next = consumeType(descriptor, 0, false);
        if (next != descriptor.length()) {
            throw new IllegalArgumentException("Invalid field signature: " + descriptor);
        }
        return descriptor;
    }

    public static ParsedMethodDescriptor parseMethodDescriptor(final @Nullable String descriptor) {
        if (descriptor == null || descriptor.length() < 3 || descriptor.charAt(0) != '(') {
            throw new IllegalArgumentException("Invalid method signature: " + descriptor);
        }
        final int closeParen = descriptor.indexOf(')');
        if (closeParen < 1 || closeParen + 1 >= descriptor.length()) {
            throw new IllegalArgumentException("Invalid method signature: " + descriptor);
        }
        final List<String> params = new ArrayList<>();
        int index = 1;
        while (index < closeParen) {
            final int next = consumeType(descriptor, index, false);
            if (next > closeParen) {
                throw new IllegalArgumentException("Invalid method signature: " + descriptor);
            }
            params.add(descriptor.substring(index, next));
            index = next;
        }
        final int returnStart = closeParen + 1;
        final int returnEnd = consumeType(descriptor, returnStart, true);
        if (returnEnd != descriptor.length()) {
            throw new IllegalArgumentException("Invalid method signature: " + descriptor);
        }
        return new ParsedMethodDescriptor(List.copyOf(params), descriptor.substring(returnStart, returnEnd));
    }

    public static Class<?> resolveType(final @Nullable String typeDescriptor, final ClassResolver resolver)
            throws ClassNotFoundException {
        if (typeDescriptor == null || typeDescriptor.isEmpty()) {
            throw new IllegalArgumentException("Invalid type descriptor: " + typeDescriptor);
        }
        int dims = 0;
        while (dims < typeDescriptor.length() && typeDescriptor.charAt(dims) == '[') {
            dims++;
        }
        if (dims >= typeDescriptor.length()) {
            throw new IllegalArgumentException("Invalid type descriptor: " + typeDescriptor);
        }
        final char tag = typeDescriptor.charAt(dims);
        Class<?> base;
        if (tag == 'L') {
            if (!typeDescriptor.endsWith(";") || typeDescriptor.length() - dims <= 2) {
                throw new IllegalArgumentException("Invalid type descriptor: " + typeDescriptor);
            }
            final String internalName = typeDescriptor.substring(dims + 1, typeDescriptor.length() - 1);
            base = resolver.resolveInternalName(internalName);
        } else {
            if (dims + 1 != typeDescriptor.length()) {
                throw new IllegalArgumentException("Invalid type descriptor: " + typeDescriptor);
            }
            base = switch (tag) {
                case 'Z' -> boolean.class;
                case 'B' -> byte.class;
                case 'C' -> char.class;
                case 'S' -> short.class;
                case 'I' -> int.class;
                case 'J' -> long.class;
                case 'F' -> float.class;
                case 'D' -> double.class;
                case 'V' -> {
                    if (dims > 0) {
                        throw new IllegalArgumentException("Void array is illegal: " + typeDescriptor);
                    }
                    yield void.class;
                }
                default -> throw new IllegalArgumentException("Invalid type descriptor: " + typeDescriptor);
            };
        }
        for (int i = 0; i < dims; i++) {
            base = base.arrayType();
        }
        return base;
    }

    private static int consumeType(final String descriptor, final int start, final boolean allowVoid) {
        final int len = descriptor.length();
        if (start >= len) {
            throw new IllegalArgumentException("Unexpected end of descriptor: " + descriptor);
        }
        int idx = start;
        int dims = 0;
        while (idx < len && descriptor.charAt(idx) == '[') {
            dims++;
            idx++;
        }
        if (idx >= len) {
            throw new IllegalArgumentException("Incomplete array descriptor: " + descriptor);
        }
        final char c = descriptor.charAt(idx);
        return switch (c) {
            case 'Z', 'B', 'C', 'S', 'I', 'J', 'F', 'D' -> idx + 1;
            case 'V' -> {
                if (!allowVoid || dims > 0) {
                    throw new IllegalArgumentException("Void type not allowed here: " + descriptor);
                }
                yield idx + 1;
            }
            case 'L' -> {
                final int semi = descriptor.indexOf(';', idx + 1);
                if (semi <= idx + 1) {
                    throw new IllegalArgumentException("Unterminated or empty object descriptor: " + descriptor);
                }
                for (int i = idx + 1; i < semi; i++) {
                    final char ch = descriptor.charAt(i);
                    if (ch == '.' || ch == '[' || Character.isWhitespace(ch)) {
                        throw new IllegalArgumentException("Invalid internal class name in descriptor: " + descriptor);
                    }
                }
                yield semi + 1;
            }
            default -> throw new IllegalArgumentException("Unknown descriptor tag '" + c + "' in " + descriptor);
        };
    }

}
