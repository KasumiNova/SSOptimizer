package github.kasuminova.ssoptimizer.common.loading.spec;

import org.apache.log4j.Logger;
import org.codehaus.commons.compiler.CompileException;
import org.codehaus.janino.Access;
import org.codehaus.janino.ClassFileIClass;
import org.codehaus.janino.Descriptor;
import org.codehaus.janino.IClass;
import org.codehaus.janino.IClassLoader;
import org.codehaus.janino.Java;
import org.codehaus.janino.util.ClassFile;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 为 Janino 编译期提供原版 LWJGL 2 归档中的类元数据，避免运行期 LWJGL 3 与 LWJGLY 差异引发脚本编译失败。
 * 仅解析 .class 字节码，不向 JVM 加载任何 LWJGL 2 类。
 */
public final class Lwjgl2ClassArchive {

    public static final String JARS_PROPERTY = "ssoptimizer.janino.lwjgl2.jars";

    private static final Logger LOGGER = Logger.getLogger(Lwjgl2ClassArchive.class);

    private static final String       GAME_ROOT_PROPERTY      = "ssoptimizer.standalone.game";
    private static final String       LWJGL_DESCRIPTOR_PREFIX = "Lorg/lwjgl/";
    private static final String       LWJGL_RESOURCE_PREFIX   = "org/lwjgl/";
    private static final List<String> DEFAULT_JAR_NAMES       = List.of("lwjgl.jar", "lwjgl_util.jar");

    private static final Lwjgl2ClassArchive DEFAULT_INSTANCE = new Lwjgl2ClassArchive(null);

    private final @Nullable List<Path> explicitJars;

    private final Object loadLock = new Object();

    private volatile @Nullable Map<String, byte[]> classBytes;

    Lwjgl2ClassArchive(final @Nullable List<Path> explicitJars) {
        this.explicitJars = explicitJars == null ? null : List.copyOf(explicitJars);
    }

    public static Lwjgl2ClassArchive defaultInstance() {
        return DEFAULT_INSTANCE;
    }

    /**
     * 当描述符属于 org.lwjgl.* 且原版 LWJGL 2 归档包含对应类时，返回绑定到同一 owner 的 ClassFileIClass；
     * 其他类或 LWJGL 2 中不存在的新增类返回 null，由调用方继续走常规反射加载。
     */
    public @Nullable IClass findIClass(final IClassLoader owner,
                                       final @Nullable String descriptor)
            throws ClassNotFoundException {
        if (descriptor == null
                || !descriptor.startsWith(LWJGL_DESCRIPTOR_PREFIX)
                || !descriptor.endsWith(";")) {
            return null;
        }

        final String className = Descriptor.toClassName(descriptor);
        final String resourceName = ClassFile.getClassFileResourceName(className);
        final byte[] bytes = loadEntries().get(resourceName);
        if (bytes == null) {
            return null;
        }

        final ClassFile classFile;
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            classFile = new ClassFile(in);
        } catch (final IOException e) {
            LOGGER.error("[SSOptimizer] 解析原版 LWJGL 2 类元数据失败: " + resourceName, e);
            throw new ClassNotFoundException("解析原版 LWJGL 2 类元数据失败: " + resourceName, e);
        }

        return new Lwjgl2ClassFileIClass(classFile, owner);
    }

    public void releaseCache() {
        synchronized (loadLock) {
            classBytes = null;
        }
    }

    private Map<String, byte[]> loadEntries() {
        final Map<String, byte[]> cached = classBytes;
        if (cached != null) {
            return cached;
        }

        synchronized (loadLock) {
            final Map<String, byte[]> locked = classBytes;
            if (locked != null) {
                return locked;
            }
            final List<Path> jars = explicitJars != null ? explicitJars : resolveDefaultJars();
            final Map<String, byte[]> loaded = readClassEntries(jars);
            classBytes = loaded;
            return loaded;
        }
    }

    private static List<Path> resolveDefaultJars() {
        final String configured = System.getProperty(JARS_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            final List<Path> result = new ArrayList<>();
            for (final String raw : configured.split(Pattern.quote(File.pathSeparator))) {
                final String trimmed = raw.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                final Path path = Path.of(trimmed).toAbsolutePath().normalize();
                if (Files.isRegularFile(path)) {
                    result.add(path);
                } else {
                    LOGGER.warn("[SSOptimizer] 指定的 LWJGL 2 编译归档不存在: " + path);
                }
            }
            return List.copyOf(result);
        }

        final Path coreDir = resolveCoreDirectory();
        final List<Path> result = new ArrayList<>(DEFAULT_JAR_NAMES.size());
        for (final String name : DEFAULT_JAR_NAMES) {
            final Path candidate = coreDir.resolve(name);
            if (Files.isRegularFile(candidate)) {
                result.add(candidate);
            }
        }
        if (result.isEmpty()) {
            LOGGER.warn("[SSOptimizer] 未找到原版 LWJGL 2 归档 (lwjgl.jar / lwjgl_util.jar)，"
                    + "Janino 脚本将使用运行期类路径编译，目录=" + coreDir);
        }
        return List.copyOf(result);
    }

    private static Path resolveCoreDirectory() {
        final String gameRootProp = System.getProperty(GAME_ROOT_PROPERTY);
        if (gameRootProp != null && !gameRootProp.isBlank()) {
            final Path gameRoot = Path.of(gameRootProp.trim()).toAbsolutePath().normalize();
            final Path nestedCore = gameRoot.resolve("starsector-core");
            if (Files.isDirectory(nestedCore)) {
                return nestedCore;
            }
            return gameRoot;
        }
        return Path.of("").toAbsolutePath().normalize();
    }

    private static Map<String, byte[]> readClassEntries(final List<Path> jars) {
        if (jars.isEmpty()) {
            return Map.of();
        }

        final Map<String, byte[]> entries = new HashMap<>(1024);
        for (final Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                final Enumeration<? extends ZipEntry> enumeration = zip.entries();
                while (enumeration.hasMoreElements()) {
                    final ZipEntry entry = enumeration.nextElement();
                    if (entry.isDirectory()) {
                        continue;
                    }
                    final String name = entry.getName();
                    if (!name.startsWith(LWJGL_RESOURCE_PREFIX) || !name.endsWith(".class")) {
                        continue;
                    }
                    if (entries.containsKey(name)) {
                        continue;
                    }
                    try (InputStream in = zip.getInputStream(entry)) {
                        entries.put(name, in.readAllBytes());
                    }
                }
            } catch (final IOException e) {
                LOGGER.warn("[SSOptimizer] 读取原版 LWJGL 2 归档失败: " + jar, e);
            }
        }

        if (!entries.isEmpty()) {
            LOGGER.info("[SSOptimizer] 已索引原版 LWJGL 2 类元数据供 Janino 编译使用: classes="
                    + entries.size() + ", jars=" + jars);
        }
        return Collections.unmodifiableMap(entries);
    }

    /**
     * Starsector 附带的旧版 Janino 在 ClassFileIClass.resolveField 中直接返回 ConstantValuePoolInfo，
     * 未调用 getValue(classFile) 也未按字段类型将整型常量转换为 boolean/byte/short/char。
     */
    private static final class Lwjgl2ClassFileIClass extends ClassFileIClass {

        private final ClassFile classFile;

        private Lwjgl2ClassFileIClass(final ClassFile classFile, final IClassLoader owner) {
            super(classFile, owner);
            this.classFile = classFile;
        }

        @Override
        protected IField[] getDeclaredIFields2() {
            final IField[] original = super.getDeclaredIFields2();
            final IField[] unwrapped = new IField[original.length];
            for (int i = 0; i < original.length; i++) {
                unwrapped[i] = unwrapConstantField(original[i]);
            }
            return unwrapped;
        }

        private IField unwrapConstantField(final IField delegate) {
            final Object raw;
            try {
                raw = delegate.getConstantValue();
            } catch (final CompileException e) {
                LOGGER.warn("[SSOptimizer] 读取 LWJGL 2 常量字段失败: " + delegate.getName(), e);
                return delegate;
            }
            if (!(raw instanceof ClassFile.ConstantValuePoolInfo poolInfo)) {
                return delegate;
            }
            final Object value = coerceConstantValue(poolInfo.getValue(classFile), delegate);
            return new IField() {

                @Override
                public Access getAccess() {
                    return delegate.getAccess();
                }

                @Override
                public boolean isStatic() {
                    return delegate.isStatic();
                }

                @Override
                public IClass getType() throws CompileException {
                    return delegate.getType();
                }

                @Override
                public String getName() {
                    return delegate.getName();
                }

                @Override
                public Java.Annotation[] getAnnotations() {
                    return delegate.getAnnotations();
                }

                @Override
                public Object getConstantValue() {
                    return value;
                }

            };
        }

        private static Object coerceConstantValue(final Object rawValue, final IField field) {
            if (!(rawValue instanceof Integer intValue)) {
                return rawValue;
            }
            final IClass type;
            try {
                type = field.getType();
            } catch (final CompileException e) {
                LOGGER.warn("[SSOptimizer] 解析 LWJGL 2 常量字段类型失败: " + field.getName(), e);
                return rawValue;
            }
            if (type == IClass.BOOLEAN) {
                return intValue != 0;
            }
            if (type == IClass.BYTE) {
                return intValue.byteValue();
            }
            if (type == IClass.SHORT) {
                return intValue.shortValue();
            }
            if (type == IClass.CHAR) {
                return (char) intValue.intValue();
            }
            return rawValue;
        }

    }

}
