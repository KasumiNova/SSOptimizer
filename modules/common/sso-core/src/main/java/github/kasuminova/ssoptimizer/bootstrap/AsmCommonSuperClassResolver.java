package github.kasuminova.ssoptimizer.bootstrap;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 `.class` 资源流解析 ASM 帧的公共父类，全程不调用 {@link Class#forName} 或 {@link ClassLoader#loadClass}，
 * 避免在 Mixin prepare/transform 期间触发 {@code LaunchClassLoader} 重入。
 */
public final class AsmCommonSuperClassResolver {

    private static final Logger LOGGER = Logger.getLogger(AsmCommonSuperClassResolver.class);

    private static final String    OBJECT           = "java/lang/Object";
    private static final String[]  EMPTY_INTERFACES = new String[0];
    private static final ClassMeta OBJECT_META      = new ClassMeta(null, false, EMPTY_INTERFACES);

    private static final Map<String, ClassMeta> DEFAULT_CACHE = new ConcurrentHashMap<>();

    private record ClassMeta(@Nullable String superName, boolean isInterface, String[] interfaces) {
    }

    private AsmCommonSuperClassResolver() {
    }

    public static ClassWriter newClassWriter(final ClassReader reader, final int flags) {
        return new ClassWriter(reader, flags) {

            @Override
            protected String getCommonSuperClass(final String type1, final String type2) {
                return resolve(type1, type2);
            }

        };
    }

    public static ClassWriter newClassWriter(final int flags) {
        return new ClassWriter(flags) {

            @Override
            protected String getCommonSuperClass(final String type1, final String type2) {
                return resolve(type1, type2);
            }

        };
    }

    public static String resolve(final String type1, final String type2) {
        return resolveInternal(type1, type2, AsmCommonSuperClassResolver.class.getClassLoader(), DEFAULT_CACHE);
    }

    static String resolve(final String type1, final String type2, final @Nullable ClassLoader loader) {
        return resolveInternal(type1, type2, loader, new HashMap<>());
    }

    private static String resolveInternal(final String type1,
                                          final String type2,
                                          final @Nullable ClassLoader loader,
                                          final Map<String, ClassMeta> cache) {
        if (type1.equals(type2)) {
            return type1;
        }
        if (OBJECT.equals(type1) || OBJECT.equals(type2)) {
            return OBJECT;
        }

        final int dim1 = countArrayDimensions(type1);
        final int dim2 = countArrayDimensions(type2);
        if (dim1 > 0 || dim2 > 0) {
            if (dim1 == dim2 && isReferenceArray(type1, dim1) && isReferenceArray(type2, dim2)) {
                final String elem1 = type1.substring(dim1 + 1, type1.length() - 1);
                final String elem2 = type2.substring(dim2 + 1, type2.length() - 1);
                final String commonElem = resolveInternal(elem1, elem2, loader, cache);
                return "[".repeat(dim1) + 'L' + commonElem + ';';
            }
            return OBJECT;
        }

        final ClassMeta meta1 = getMeta(type1, loader, cache);
        final ClassMeta meta2 = getMeta(type2, loader, cache);
        if (meta1 == null || meta2 == null) {
            return OBJECT;
        }

        if (isAssignableFrom(type1, meta1, type2, meta2, loader, cache)) {
            return type1;
        }
        if (isAssignableFrom(type2, meta2, type1, meta1, loader, cache)) {
            return type2;
        }
        if (meta1.isInterface() || meta2.isInterface()) {
            return OBJECT;
        }

        final Set<String> type2Ancestors = collectClassAncestors(type2, meta2, loader, cache);
        final Set<String> visited = new HashSet<>();
        String candidate = meta1.superName();
        while (candidate != null && !OBJECT.equals(candidate) && visited.add(candidate)) {
            if (type2Ancestors.contains(candidate)) {
                return candidate;
            }
            final ClassMeta candidateMeta = getMeta(candidate, loader, cache);
            if (candidateMeta == null) {
                return OBJECT;
            }
            candidate = candidateMeta.superName();
        }
        return OBJECT;
    }

    private static Set<String> collectClassAncestors(final String startType,
                                                     final ClassMeta startMeta,
                                                     final @Nullable ClassLoader loader,
                                                     final Map<String, ClassMeta> cache) {
        final Set<String> ancestors = new HashSet<>();
        String current = startType;
        ClassMeta meta = startMeta;
        while (current != null && !OBJECT.equals(current) && ancestors.add(current)) {
            if (meta == null) {
                break;
            }
            current = meta.superName();
            meta = current == null ? null : getMeta(current, loader, cache);
        }
        return ancestors;
    }

    private static boolean isAssignableFrom(final String target,
                                            final ClassMeta targetMeta,
                                            final String source,
                                            final ClassMeta sourceMeta,
                                            final @Nullable ClassLoader loader,
                                            final Map<String, ClassMeta> cache) {
        if (target.equals(source) || OBJECT.equals(target)) {
            return true;
        }
        if (!targetMeta.isInterface()) {
            if (sourceMeta.isInterface()) {
                return false;
            }
            final Set<String> visited = new HashSet<>();
            String current = sourceMeta.superName();
            while (current != null && !OBJECT.equals(current) && visited.add(current)) {
                if (target.equals(current)) {
                    return true;
                }
                final ClassMeta meta = getMeta(current, loader, cache);
                if (meta == null) {
                    return false;
                }
                current = meta.superName();
            }
            return false;
        }

        final Deque<String> queue = new ArrayDeque<>();
        final Set<String> visited = new HashSet<>();
        queue.add(source);
        visited.add(source);
        while (!queue.isEmpty()) {
            final String current = queue.removeFirst();
            final ClassMeta meta = current.equals(source) ? sourceMeta : getMeta(current, loader, cache);
            if (meta == null) {
                continue;
            }
            for (final String iface : meta.interfaces()) {
                if (target.equals(iface)) {
                    return true;
                }
                if (visited.add(iface)) {
                    queue.add(iface);
                }
            }
            final String superName = meta.superName();
            if (superName != null && !OBJECT.equals(superName) && visited.add(superName)) {
                queue.add(superName);
            }
        }
        return false;
    }

    private static @Nullable ClassMeta getMeta(final String internalName,
                                               final @Nullable ClassLoader loader,
                                               final Map<String, ClassMeta> cache) {
        if (OBJECT.equals(internalName)) {
            return OBJECT_META;
        }
        final ClassMeta cached = cache.get(internalName);
        if (cached != null) {
            return cached;
        }
        final ClassMeta loaded = readMetaFromResource(internalName, loader);
        if (loaded != null) {
            cache.putIfAbsent(internalName, loaded);
        }
        return loaded;
    }

    private static @Nullable ClassMeta readMetaFromResource(final String internalName,
                                                            final @Nullable ClassLoader loader) {
        final String resourcePath = internalName + ".class";
        try (InputStream stream = openClassResource(resourcePath, loader)) {
            if (stream == null) {
                return null;
            }
            final ClassReader reader = new ClassReader(stream);
            final boolean isInterface = (reader.getAccess() & Opcodes.ACC_INTERFACE) != 0;
            final String superName = reader.getSuperName();
            final String[] interfaces = reader.getInterfaces();
            return new ClassMeta(superName, isInterface, interfaces != null ? interfaces : EMPTY_INTERFACES);
        } catch (final IOException | IllegalArgumentException e) {
            LOGGER.warn("[SSOptimizer] 读取类元数据失败，按 java/lang/Object 处理: " + internalName, e);
            return null;
        }
    }

    private static @Nullable InputStream openClassResource(final String resourcePath,
                                                           final @Nullable ClassLoader loader) {
        if (loader != null) {
            final InputStream stream = loader.getResourceAsStream(resourcePath);
            if (stream != null) {
                return stream;
            }
        }
        final ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
        if (systemLoader != null && systemLoader != loader) {
            final InputStream stream = systemLoader.getResourceAsStream(resourcePath);
            if (stream != null) {
                return stream;
            }
        }
        final ClassLoader platformLoader = ClassLoader.getPlatformClassLoader();
        if (platformLoader != null && platformLoader != loader && platformLoader != systemLoader) {
            return platformLoader.getResourceAsStream(resourcePath);
        }
        return null;
    }

    private static int countArrayDimensions(final String type) {
        int dims = 0;
        while (dims < type.length() && type.charAt(dims) == '[') {
            dims++;
        }
        return dims;
    }

    private static boolean isReferenceArray(final String type, final int dims) {
        return type.length() > dims + 2
                && type.charAt(dims) == 'L'
                && type.charAt(type.length() - 1) == ';';
    }

}
