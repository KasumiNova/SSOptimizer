package github.kasuminova.ssoptimizer.util.jvm;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 基于 `.class` 原始字节头解析类继承关系与公共超类，全程不触发 {@link ClassLoader#loadClass} 或 {@link Class#forName}。
 */
public final class ClassHierarchyResolver {

    private static final int    ACC_INTERFACE = 0x0200;
    private static final String OBJECT        = "java/lang/Object";
    private static final String CLONEABLE     = "java/lang/Cloneable";
    private static final String SERIALIZABLE  = "java/io/Serializable";

    private static final String[]    EMPTY_INTERFACES = new String[0];
    private static final ClassHeader OBJECT_HEADER    = new ClassHeader(null, false, EMPTY_INTERFACES);

    private static final System.Logger LOG = System.getLogger(ClassHierarchyResolver.class.getName());

    /**
     * 单个类的最小继承头信息。
     *
     * @param superName   直接父类内部名（仅 {@code java/lang/Object} 或特殊类头为 {@code null}）
     * @param isInterface 是否为接口
     * @param interfaces  直接实现的接口内部名数组（不为 {@code null}）
     */
    public record ClassHeader(@Nullable String superName, boolean isInterface, String[] interfaces) {
    }

    private ClassHierarchyResolver() {
    }

    /**
     * 解析原始 `.class` 字节数组的类头信息（直接父类、接口标志与直接接口列表）。
     *
     * @param  bytes 原始 `.class` 字节数组，允许为 {@code null}
     * @return       解析成功返回 {@link ClassHeader}；若输入为空、魔数非法或常量池/类头截断，返回 {@code null}。
     */
    public static @Nullable ClassHeader parseHeader(final byte @Nullable [] bytes) {
        if (bytes == null) {
            return null;
        }
        final ClassConstantPool cp = ClassConstantPool.parse(bytes, null);
        if (cp == null) {
            return null;
        }
        int pos = cp.afterConstantPoolOffset;
        if (pos + 8L > bytes.length) {
            return null;
        }
        final int accessFlags = ClassConstantPool.readUnsignedShort(bytes, pos);
        final int superClassIndex = ClassConstantPool.readUnsignedShort(bytes, pos + 4);
        final int interfacesCount = ClassConstantPool.readUnsignedShort(bytes, pos + 6);
        pos += 8;
        if (pos + (long) interfacesCount * 2L > bytes.length) {
            return null;
        }

        final String superName = superClassIndex == 0 ? null : cp.resolveClassName(bytes, superClassIndex);
        if (superClassIndex != 0 && superName == null) {
            return null;
        }
        final String[] interfaces;
        if (interfacesCount == 0) {
            interfaces = EMPTY_INTERFACES;
        } else {
            interfaces = new String[interfacesCount];
            for (int i = 0; i < interfacesCount; i++) {
                final int ifaceIndex = ClassConstantPool.readUnsignedShort(bytes, pos);
                pos += 2;
                final String ifaceName = cp.resolveClassName(bytes, ifaceIndex);
                if (ifaceName == null) {
                    return null;
                }
                interfaces[i] = ifaceName;
            }
        }
        return new ClassHeader(superName, (accessFlags & ACC_INTERFACE) != 0, interfaces);
    }

    /**
     * 计算两个 JVM 内部类型名（含多维数组描述符）的公共超类，兼容 ASM {@code ClassWriter.getCommonSuperClass} 语义。
     * <p>
     * 线程要求：{@code cache} 须由单次重建调用独占（非线程安全），且允许存放 {@code null} 值以负缓存查不到的外部类。
     * 若任一非数组依赖类在 {@code classBytesLookup} 与系统/平台类加载器中均找不到，则退回 {@code java/lang/Object}。
     *
     * @param  type1            第一个 JVM 内部名或数组描述符
     * @param  type2            第二个 JVM 内部名或数组描述符
     * @param  classBytesLookup 按内部名查询原始 `.class` 字节的回调，允许为 {@code null}
     * @param  cache            本次调用复用的类头缓存（支持 {@code null} 值，禁止传入 {@code ConcurrentHashMap}）
     * @return                  公共超类的 JVM 内部名或数组描述符
     */
    public static String resolveCommonSuperClass(final String type1,
                                                 final String type2,
                                                 final @Nullable Function<String, byte @Nullable []> classBytesLookup,
                                                 final Map<String, @Nullable ClassHeader> cache) {
        if (type1.equals(type2)) {
            return type1;
        }
        if (OBJECT.equals(type1) || OBJECT.equals(type2)) {
            return OBJECT;
        }
        if (isAssignable(type1, type2, classBytesLookup, cache)) {
            return type1;
        }
        if (isAssignable(type2, type1, classBytesLookup, cache)) {
            return type2;
        }
        if (type1.startsWith("[") && type2.startsWith("[")) {
            final String comp1 = arrayComponent(type1);
            final String comp2 = arrayComponent(type2);
            if (!isPrimitiveDescriptor(comp1) && !isPrimitiveDescriptor(comp2)) {
                final String common = resolveCommonSuperClass(comp1, comp2, classBytesLookup, cache);
                return "[" + (common.startsWith("[") ? common : "L" + common + ';');
            }
            return OBJECT;
        }
        if (type1.startsWith("[") || type2.startsWith("[")) {
            return OBJECT;
        }

        final ClassHeader meta1 = getHeader(type1, classBytesLookup, cache);
        final ClassHeader meta2 = getHeader(type2, classBytesLookup, cache);
        if (meta1 == null || meta2 == null || meta1.isInterface() || meta2.isInterface()) {
            return OBJECT;
        }

        final Set<String> type2Ancestors = collectClassAncestors(type2, meta2, classBytesLookup, cache);
        final Set<String> visited = new HashSet<>();
        String candidate = meta1.superName();
        while (candidate != null && !OBJECT.equals(candidate) && visited.add(candidate)) {
            if (type2Ancestors.contains(candidate)) {
                return candidate;
            }
            final ClassHeader candidateMeta = getHeader(candidate, classBytesLookup, cache);
            if (candidateMeta == null) {
                return OBJECT;
            }
            candidate = candidateMeta.superName();
        }
        return OBJECT;
    }

    /**
     * 通过指定 {@link ClassLoader#getResourceAsStream} 读取 `.class` 资源字节，不触发类加载与链接。
     *
     * @param  loader       目标类加载器，允许为 {@code null}
     * @param  resourcePath 资源路径（例如 {@code java/lang/String.class}）
     * @return              资源字节数组；未找到或读取失败时返回 {@code null}
     */
    public static byte @Nullable [] readClassBytesFromLoader(final @Nullable ClassLoader loader, final String resourcePath) {
        if (loader == null) {
            return null;
        }
        try (InputStream stream = loader.getResourceAsStream(resourcePath)) {
            return stream != null ? stream.readAllBytes() : null;
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.DEBUG, "读取类资源流失败: " + resourcePath, failure);
            return null;
        }
    }

    private static boolean isAssignable(final String target,
                                        final String actual,
                                        final @Nullable Function<String, byte @Nullable []> lookup,
                                        final Map<String, @Nullable ClassHeader> cache) {
        if (target.equals(actual) || OBJECT.equals(target)) {
            return true;
        }
        if (actual.startsWith("[")) {
            if (CLONEABLE.equals(target) || SERIALIZABLE.equals(target)) {
                return true;
            }
            if (!target.startsWith("[")) {
                return false;
            }
            final String targetComp = arrayComponent(target);
            final String actualComp = arrayComponent(actual);
            if (isPrimitiveDescriptor(targetComp) || isPrimitiveDescriptor(actualComp)) {
                return targetComp.equals(actualComp);
            }
            return isAssignable(targetComp, actualComp, lookup, cache);
        }
        if (target.startsWith("[")) {
            return false;
        }
        final ClassHeader targetMeta = getHeader(target, lookup, cache);
        final ClassHeader actualMeta = getHeader(actual, lookup, cache);
        if (targetMeta == null || actualMeta == null) {
            return false;
        }
        if (!targetMeta.isInterface()) {
            if (actualMeta.isInterface()) {
                return false;
            }
            final Set<String> visited = new HashSet<>();
            String current = actualMeta.superName();
            while (current != null && !OBJECT.equals(current) && visited.add(current)) {
                if (target.equals(current)) {
                    return true;
                }
                final ClassHeader meta = getHeader(current, lookup, cache);
                if (meta == null) {
                    return false;
                }
                current = meta.superName();
            }
            return false;
        }

        final Deque<String> queue = new ArrayDeque<>();
        final Set<String> visited = new HashSet<>();
        queue.add(actual);
        visited.add(actual);
        while (!queue.isEmpty()) {
            final String current = queue.poll();
            final ClassHeader meta = current.equals(actual) ? actualMeta : getHeader(current, lookup, cache);
            if (meta == null) {
                continue;
            }
            for (String iface : meta.interfaces()) {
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

    private static Set<String> collectClassAncestors(final String startType,
                                                     final ClassHeader startMeta,
                                                     final @Nullable Function<String, byte @Nullable []> lookup,
                                                     final Map<String, @Nullable ClassHeader> cache) {
        final Set<String> ancestors = new HashSet<>();
        String current = startType;
        ClassHeader meta = startMeta;
        while (current != null && !OBJECT.equals(current) && ancestors.add(current)) {
            if (meta == null) {
                break;
            }
            current = meta.superName();
            meta = current == null ? null : getHeader(current, lookup, cache);
        }
        return ancestors;
    }

    private static @Nullable ClassHeader getHeader(final String internalName,
                                                   final @Nullable Function<String, byte @Nullable []> lookup,
                                                   final Map<String, @Nullable ClassHeader> cache) {
        if (OBJECT.equals(internalName)) {
            return OBJECT_HEADER;
        }
        if (cache.containsKey(internalName)) {
            return cache.get(internalName);
        }
        byte[] bytes = lookup != null ? lookup.apply(internalName) : null;
        if (bytes == null) {
            bytes = readFromStandardLoaders(internalName + ".class");
        }
        final ClassHeader loaded = bytes != null ? parseHeader(bytes) : null;
        cache.put(internalName, loaded);
        return loaded;
    }

    private static byte @Nullable [] readFromStandardLoaders(final String resourcePath) {
        final ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
        final byte[] fromSystem = readClassBytesFromLoader(systemLoader, resourcePath);
        if (fromSystem != null) {
            return fromSystem;
        }
        final ClassLoader platformLoader = ClassLoader.getPlatformClassLoader();
        if (platformLoader != systemLoader) {
            return readClassBytesFromLoader(platformLoader, resourcePath);
        }
        return null;
    }

    private static String arrayComponent(final String arrayDescriptor) {
        final String comp = arrayDescriptor.substring(1);
        if (comp.startsWith("L") && comp.endsWith(";") && comp.length() > 2) {
            return comp.substring(1, comp.length() - 1);
        }
        return comp;
    }

    private static boolean isPrimitiveDescriptor(final String descriptor) {
        return descriptor.length() == 1 && "ZCBSIFJD".indexOf(descriptor.charAt(0)) >= 0;
    }

}
