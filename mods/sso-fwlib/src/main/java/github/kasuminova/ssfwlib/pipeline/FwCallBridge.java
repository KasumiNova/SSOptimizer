package github.kasuminova.ssfwlib.pipeline;

import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import org.apache.log4j.Logger;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * 为 {@code fw.lib.calllib.CallUtils} 的 19 个原生方法提供纯 Java 实现与句柄缓存。
 * 该桥接类位于 {@code LaunchClassLoader} 中，供 {@code dev} 模式在符号重映射后执行动态调用。
 */
public final class FwCallBridge {

    private static final Logger   LOGGER     = Logger.getLogger(FwCallBridge.class);
    private static final Object[] EMPTY_ARGS = new Object[0];

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private record MemberKey(
            Class<?> owner,
            String rawName,
            String rawSignature,
            boolean isStatic
    ) {
    }

    private record CtorKey(
            Class<?> owner,
            String rawSignature
    ) {
    }

    private record FieldAccess(
            MethodHandle getter,
            MethodHandle setter,
            Field finalField,
            boolean staticFinal,
            Class<?> fieldType,
            String description
    ) {
    }

    private record MethodAccess(
            MethodHandle handle,
            Class<?>[] paramTypes,
            Class<?> returnType
    ) {
    }

    private static final ConcurrentHashMap<String, Class<?>>        CLASS_CACHE  = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<MemberKey, FieldAccess>  FIELD_CACHE  = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<MemberKey, MethodAccess> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<CtorKey, MethodAccess>   CTOR_CACHE   = new ConcurrentHashMap<>();

    private FwCallBridge() {
    }

    static void clearCaches() {
        CLASS_CACHE.clear();
        FIELD_CACHE.clear();
        METHOD_CACHE.clear();
        CTOR_CACHE.clear();
    }

    public static Object callMethod(final Object obj,
                                    final String methodName,
                                    final String methodSignature,
                                    final Object... args) {
        requireArgs(obj, methodName, methodSignature, "obj, methodName or methodSignature");
        return invokeMethod(resolveMethod(obj.getClass(), methodName, methodSignature, false), obj, args, false);
    }

    public static Object callStaticMethod(final String className,
                                          final String methodName,
                                          final String methodSignature,
                                          final Object... args) {
        requireArgs(className, methodName, methodSignature, "className, methodName or methodSignature");
        return callStaticMethod2(resolveClass(className), methodName, methodSignature, args);
    }

    public static Object callStaticMethod2(final Class<?> clazz,
                                           final String methodName,
                                           final String methodSignature,
                                           final Object... args) {
        requireArgs(clazz, methodName, methodSignature, "clazz, methodName or methodSignature");
        return invokeMethod(resolveMethod(clazz, methodName, methodSignature, true), null, args, false);
    }

    public static void setField(final Object obj,
                                final String fieldName,
                                final String fieldSignature,
                                final Object value) {
        requireArgs(obj, fieldName, fieldSignature, "obj, fieldName or fieldSignature");
        writeField(resolveField(obj.getClass(), fieldName, fieldSignature, false), obj, value);
    }

    public static Object getField(final Object obj,
                                  final String fieldName,
                                  final String fieldSignature) {
        requireArgs(obj, fieldName, fieldSignature, "obj, fieldName or fieldSignature");
        return readField(resolveField(obj.getClass(), fieldName, fieldSignature, false), obj);
    }

    public static void setStaticField(final String className,
                                      final String fieldName,
                                      final String fieldSignature,
                                      final Object value) {
        requireArgs(className, fieldName, fieldSignature, "className, fieldName or fieldSignature");
        setStaticField2(resolveClass(className), fieldName, fieldSignature, value);
    }

    public static Object getStaticField(final String className,
                                        final String fieldName,
                                        final String fieldSignature) {
        requireArgs(className, fieldName, fieldSignature, "className, fieldName or fieldSignature");
        return getStaticField2(resolveClass(className), fieldName, fieldSignature);
    }

    public static void setStaticField2(final Class<?> clazz,
                                       final String fieldName,
                                       final String fieldSignature,
                                       final Object value) {
        requireArgs(clazz, fieldName, fieldSignature, "clazz, fieldName or fieldSignature");
        writeField(resolveField(clazz, fieldName, fieldSignature, true), null, value);
    }

    public static Object getStaticField2(final Class<?> clazz,
                                         final String fieldName,
                                         final String fieldSignature) {
        requireArgs(clazz, fieldName, fieldSignature, "clazz, fieldName or fieldSignature");
        return readField(resolveField(clazz, fieldName, fieldSignature, true), null);
    }

    public static boolean isInstanceOf(final Object obj, final String jniClassName) {
        requireArg(jniClassName, "jniClassName");
        return obj != null && resolveClass(jniClassName).isInstance(obj);
    }

    public static boolean isInstanceOfClass(final Class<?> clazz, final String jniClassName) {
        requireArg(jniClassName, "jniClassName");
        return clazz != null && resolveClass(jniClassName).isAssignableFrom(clazz);
    }

    public static Object newInstance(final String className,
                                     final String constructorSignature,
                                     final Object... args) {
        requireArgs(className, constructorSignature, "className or constructorSignature");
        return newInstance2(resolveClass(className), constructorSignature, args);
    }

    public static Object newInstance2(final Class<?> clazz,
                                      final String constructorSignature,
                                      final Object... args) {
        requireArgs(clazz, constructorSignature, "clazz or constructorSignature");
        return invokeMethod(resolveConstructor(clazz, constructorSignature), null, args, true);
    }

    public static boolean hasMethod(final Object obj,
                                    final String methodName,
                                    final String methodSignature) {
        return !anyNull(obj, methodName, methodSignature)
                && lookupMethodQuiet(obj.getClass(), methodName, methodSignature, false) != null;
    }

    public static boolean hasStaticMethod(final String className,
                                          final String methodName,
                                          final String methodSignature) {
        return !anyNull(className, methodName, methodSignature)
                && hasStaticMethod2(tryResolveClass(className), methodName, methodSignature);
    }

    public static boolean hasStaticMethod2(final Class<?> clazz,
                                           final String methodName,
                                           final String methodSignature) {
        return !anyNull(clazz, methodName, methodSignature)
                && lookupMethodQuiet(clazz, methodName, methodSignature, true) != null;
    }

    public static boolean hasField(final Object obj,
                                   final String fieldName,
                                   final String fieldSignature) {
        return !anyNull(obj, fieldName, fieldSignature)
                && lookupFieldQuiet(obj.getClass(), fieldName, fieldSignature, false) != null;
    }

    public static boolean hasStaticField(final String className,
                                         final String fieldName,
                                         final String fieldSignature) {
        return !anyNull(className, fieldName, fieldSignature)
                && hasStaticField2(tryResolveClass(className), fieldName, fieldSignature);
    }

    public static boolean hasStaticField2(final Class<?> clazz,
                                          final String fieldName,
                                          final String fieldSignature) {
        return !anyNull(clazz, fieldName, fieldSignature)
                && lookupFieldQuiet(clazz, fieldName, fieldSignature, true) != null;
    }

    private static void requireArg(final Object a, final String label) {
        if (a == null) {
            throw new IllegalArgumentException(label + " cannot be null");
        }
    }

    private static void requireArgs(final Object a, final Object b, final String label) {
        if (a == null || b == null) {
            throw new IllegalArgumentException(label + " cannot be null");
        }
    }

    private static void requireArgs(final Object a, final Object b, final Object c, final String label) {
        if (a == null || b == null || c == null) {
            throw new IllegalArgumentException(label + " cannot be null");
        }
    }

    private static boolean anyNull(final Object a, final Object b, final Object c) {
        return a == null || b == null || c == null;
    }

    private static Class<?> resolveClass(final String jniClassName) {
        try {
            return resolveClassCached(jniClassName);
        } catch (final ClassNotFoundException failure) {
            throw sneakyThrow(failure);
        }
    }

    private static Class<?> tryResolveClass(final String jniClassName) {
        try {
            return resolveClassCached(jniClassName);
        } catch (final ClassNotFoundException | IllegalArgumentException missing) {
            return null;
        }
    }

    private static Class<?> resolveClassCached(final String jniClassName) throws ClassNotFoundException {
        final Class<?> cached = CLASS_CACHE.get(jniClassName);
        if (cached != null) {
            return cached;
        }
        final Class<?> loaded = loadJniClass(jniClassName);
        CLASS_CACHE.putIfAbsent(jniClassName, loaded);
        return loaded;
    }

    private static Class<?> loadJniClass(final String jniClassName) throws ClassNotFoundException {
        if (jniClassName.isEmpty()) {
            throw new ClassNotFoundException("Empty JNI class name");
        }
        final RuntimeSymbolTranslator translator = CallUtilsBridgeState.requireTranslator();
        if (jniClassName.charAt(0) == '[') {
            return JniDescriptorParser.resolveType(translator.translateDescriptor(jniClassName), FwCallBridge::loadInternalName);
        }
        return loadInternalName(translator.translateInternalClassName(jniClassName));
    }

    private static Class<?> loadInternalName(final String internalName) throws ClassNotFoundException {
        final String binaryName = internalName.replace('/', '.');
        try {
            return Class.forName(binaryName, false, FwCallBridge.class.getClassLoader());
        } catch (final ClassNotFoundException primaryMiss) {
            final ClassLoader modLoader = CallUtilsBridgeState.modClassLoader();
            if (modLoader != null && modLoader != FwCallBridge.class.getClassLoader()) {
                return Class.forName(binaryName, false, modLoader);
            }
            throw primaryMiss;
        }
    }

    private static Class<?>[] resolveParamTypes(final List<String> paramDescriptors) throws ClassNotFoundException {
        final Class<?>[] paramTypes = new Class<?>[paramDescriptors.size()];
        for (int i = 0; i < paramTypes.length; i++) {
            paramTypes[i] = JniDescriptorParser.resolveType(paramDescriptors.get(i), FwCallBridge::loadInternalName);
        }
        return paramTypes;
    }

    private static FieldAccess resolveField(final Class<?> owner,
                                            final String rawName,
                                            final String rawSignature,
                                            final boolean isStatic) {
        try {
            final FieldAccess access = lookupField(owner, rawName, rawSignature, isStatic);
            if (access == null) {
                throw sneakyThrow(new NoSuchFieldException(owner.getName() + "." + rawName + ":" + rawSignature));
            }
            return access;
        } catch (final ClassNotFoundException missingType) {
            throw sneakyThrow(missingType);
        }
    }

    private static FieldAccess lookupFieldQuiet(final Class<?> owner,
                                                final String rawName,
                                                final String rawSignature,
                                                final boolean isStatic) {
        try {
            return lookupField(owner, rawName, rawSignature, isStatic);
        } catch (final ClassNotFoundException | IllegalArgumentException absent) {
            return null;
        }
    }

    private static FieldAccess lookupField(final Class<?> owner,
                                           final String rawName,
                                           final String rawSignature,
                                           final boolean isStatic)
            throws ClassNotFoundException {
        final MemberKey key = new MemberKey(owner, rawName, rawSignature, isStatic);
        final FieldAccess cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final RuntimeSymbolTranslator translator = CallUtilsBridgeState.requireTranslator();
        final String namedSig = translator.translateDescriptor(JniDescriptorParser.parseFieldDescriptor(rawSignature));
        final Class<?> expectedType = JniDescriptorParser.resolveType(namedSig, FwCallBridge::loadInternalName);
        final Field found = searchInHierarchy(owner, rawName, namedSig, false, isStatic, translator,
                (candidate, name) -> declaredFieldOrNull(candidate, name, expectedType, isStatic));
        if (found == null) {
            return null;
        }
        final FieldAccess created = buildFieldAccess(found);
        FIELD_CACHE.putIfAbsent(key, created);
        return created;
    }

    private static Field declaredFieldOrNull(final Class<?> candidate,
                                             final String fieldName,
                                             final Class<?> expectedType,
                                             final boolean isStatic) {
        if (fieldName == null) {
            return null;
        }
        try {
            final Field field = candidate.getDeclaredField(fieldName);
            return Modifier.isStatic(field.getModifiers()) == isStatic && field.getType().equals(expectedType)
                    ? field
                    : null;
        } catch (final NoSuchFieldException absent) {
            return null;
        }
    }

    private static FieldAccess buildFieldAccess(final Field field) {
        field.setAccessible(true);
        final String desc = field.getDeclaringClass().getName() + "." + field.getName();
        try {
            final MethodHandle getter = LOOKUP.unreflectGetter(field);
            final int modifiers = field.getModifiers();
            if (Modifier.isFinal(modifiers)) {
                final boolean staticFinal = Modifier.isStatic(modifiers);
                return new FieldAccess(getter, null, staticFinal ? null : field, staticFinal, field.getType(), desc);
            }
            return new FieldAccess(getter, LOOKUP.unreflectSetter(field), null, false, field.getType(), desc);
        } catch (final IllegalAccessException failure) {
            throw new IllegalStateException("无法绑定字段访问句柄: " + desc, failure);
        }
    }

    private static MethodAccess resolveMethod(final Class<?> owner,
                                              final String rawName,
                                              final String rawSignature,
                                              final boolean isStatic) {
        try {
            final MethodAccess access = lookupMethod(owner, rawName, rawSignature, isStatic);
            if (access == null) {
                throw sneakyThrow(new NoSuchMethodException(owner.getName() + "." + rawName + rawSignature));
            }
            return access;
        } catch (final ClassNotFoundException missingType) {
            throw sneakyThrow(missingType);
        }
    }

    private static MethodAccess lookupMethodQuiet(final Class<?> owner,
                                                  final String rawName,
                                                  final String rawSignature,
                                                  final boolean isStatic) {
        try {
            return lookupMethod(owner, rawName, rawSignature, isStatic);
        } catch (final ClassNotFoundException | IllegalArgumentException absent) {
            return null;
        }
    }

    private static MethodAccess lookupMethod(final Class<?> owner,
                                             final String rawName,
                                             final String rawSignature,
                                             final boolean isStatic)
            throws ClassNotFoundException {
        final MemberKey key = new MemberKey(owner, rawName, rawSignature, isStatic);
        final MethodAccess cached = METHOD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final RuntimeSymbolTranslator translator = CallUtilsBridgeState.requireTranslator();
        final String namedSig = translator.translateDescriptor(rawSignature);
        final JniDescriptorParser.ParsedMethodDescriptor parsed = JniDescriptorParser.parseMethodDescriptor(namedSig);
        final Class<?>[] paramTypes = resolveParamTypes(parsed.parameterDescriptors());
        final Class<?> returnType = JniDescriptorParser.resolveType(
                parsed.returnDescriptor(), FwCallBridge::loadInternalName);
        final Method found = searchInHierarchy(owner, rawName, namedSig, true, !isStatic, translator,
                (candidate, name) -> declaredMethodOrNull(candidate, name, paramTypes, returnType, isStatic));
        if (found == null) {
            return null;
        }
        found.setAccessible(true);
        try {
            final MethodAccess created = new MethodAccess(LOOKUP.unreflect(found).asFixedArity(), paramTypes, returnType);
            METHOD_CACHE.putIfAbsent(key, created);
            return created;
        } catch (final IllegalAccessException failure) {
            throw new IllegalStateException("无法绑定方法调用句柄: " + found, failure);
        }
    }

    private static <T> T searchInHierarchy(final Class<?> owner,
                                           final String rawName,
                                           final String namedSig,
                                           final boolean isMethod,
                                           final boolean searchInterfaces,
                                           final RuntimeSymbolTranslator translator,
                                           final BiFunction<Class<?>, String, T> finder) {
        final T translated = scanHierarchy(owner, rawName, namedSig, isMethod, searchInterfaces, translator, true, finder);
        return translated != null
                ? translated
                : scanHierarchy(owner, rawName, namedSig, isMethod, searchInterfaces, translator, false, finder);
    }

    private static <T> T scanHierarchy(final Class<?> owner,
                                       final String rawName,
                                       final String namedSig,
                                       final boolean isMethod,
                                       final boolean searchInterfaces,
                                       final RuntimeSymbolTranslator translator,
                                       final boolean useTranslatedName,
                                       final BiFunction<Class<?>, String, T> finder) {
        final ArrayDeque<Class<?>> interfaces = searchInterfaces ? new ArrayDeque<>() : null;
        final Set<Class<?>> visited = searchInterfaces ? new HashSet<>() : null;
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            final String name = useTranslatedName
                    ? translator.translateMemberName(current, rawName, namedSig, isMethod)
                    : rawName;
            final T direct = finder.apply(current, name);
            if (direct != null) {
                return direct;
            }
            if (searchInterfaces) {
                for (final Class<?> iface : current.getInterfaces()) {
                    if (visited.add(iface)) {
                        interfaces.add(iface);
                    }
                }
            }
        }
        if (!searchInterfaces) {
            return null;
        }
        while (!interfaces.isEmpty()) {
            final Class<?> iface = interfaces.remove();
            final String name = useTranslatedName
                    ? translator.translateMemberName(iface, rawName, namedSig, isMethod)
                    : rawName;
            final T direct = finder.apply(iface, name);
            if (direct != null) {
                return direct;
            }
            for (final Class<?> superIface : iface.getInterfaces()) {
                if (visited.add(superIface)) {
                    interfaces.add(superIface);
                }
            }
        }
        return null;
    }

    private static Method declaredMethodOrNull(final Class<?> candidate,
                                               final String methodName,
                                               final Class<?>[] paramTypes,
                                               final Class<?> returnType,
                                               final boolean isStatic) {
        if (methodName == null) {
            return null;
        }
        try {
            final Method method = candidate.getDeclaredMethod(methodName, paramTypes);
            return Modifier.isStatic(method.getModifiers()) == isStatic && method.getReturnType().equals(returnType)
                    ? method
                    : null;
        } catch (final NoSuchMethodException absent) {
            return null;
        }
    }

    private static MethodAccess resolveConstructor(final Class<?> owner, final String rawSignature) {
        final CtorKey key = new CtorKey(owner, rawSignature);
        final MethodAccess cached = CTOR_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final RuntimeSymbolTranslator translator = CallUtilsBridgeState.requireTranslator();
        final String namedSig = translator.translateDescriptor(rawSignature);
        final JniDescriptorParser.ParsedMethodDescriptor parsed = JniDescriptorParser.parseMethodDescriptor(namedSig);
        if (!"V".equals(parsed.returnDescriptor())) {
            throw new IllegalArgumentException("Constructor signature must return void (V): " + rawSignature);
        }
        try {
            final Class<?>[] paramTypes = resolveParamTypes(parsed.parameterDescriptors());
            final Constructor<?> ctor = owner.getDeclaredConstructor(paramTypes);
            ctor.setAccessible(true);
            final MethodAccess created = new MethodAccess(
                    LOOKUP.unreflectConstructor(ctor).asFixedArity(), paramTypes, owner);
            CTOR_CACHE.putIfAbsent(key, created);
            return created;
        } catch (final ClassNotFoundException | NoSuchMethodException failure) {
            throw sneakyThrow(failure);
        } catch (final IllegalAccessException failure) {
            throw new IllegalStateException("无法绑定构造器调用句柄: " + owner.getName() + rawSignature, failure);
        }
    }

    private static Object invokeMethod(final MethodAccess access,
                                       final Object target,
                                       final Object[] args,
                                       final boolean isConstructor) {
        final Object[] actualArgs = args == null ? EMPTY_ARGS : args;
        final Class<?>[] paramTypes = access.paramTypes();
        if (actualArgs.length != paramTypes.length) {
            final String prefix = isConstructor
                    ? "Wrong number of arguments for constructor; expected "
                    : "Wrong number of arguments; expected ";
            throw new IllegalArgumentException(prefix + paramTypes.length + ", got " + actualArgs.length);
        }
        final int offset = target != null ? 1 : 0;
        final Object[] converted = new Object[offset + paramTypes.length];
        if (target != null) {
            converted[0] = target;
        }
        for (int i = 0; i < paramTypes.length; i++) {
            converted[offset + i] = convertValue(actualArgs[i], paramTypes[i]);
        }
        try {
            final Object result = access.handle().invokeWithArguments(converted);
            return access.returnType() == void.class ? null : result;
        } catch (final Throwable failure) {
            throw sneakyThrow(failure);
        }
    }

    private static Object readField(final FieldAccess access, final Object target) {
        try {
            return target != null
                    ? access.getter().invokeWithArguments(target)
                    : access.getter().invokeWithArguments();
        } catch (final Throwable failure) {
            throw sneakyThrow(failure);
        }
    }

    private static void writeField(final FieldAccess access, final Object target, final Object rawValue) {
        if (access.staticFinal()) {
            final String message = "[SSO-FWLib] dev 模式纯 Java 桥接不支持在 JDK 25 中修改 static final 字段: "
                    + access.description();
            LOGGER.error(message);
            throw new UnsupportedOperationException(message);
        }
        final Object converted = convertValue(rawValue, access.fieldType());
        try {
            if (access.setter() != null) {
                if (target != null) {
                    access.setter().invokeWithArguments(target, converted);
                } else {
                    access.setter().invokeWithArguments(converted);
                }
            } else {
                access.finalField().set(target, converted);
            }
        } catch (final Throwable failure) {
            throw sneakyThrow(failure);
        }
    }

    static Object convertValue(final Object value, final Class<?> targetType) {
        if (!targetType.isPrimitive()) {
            if (value != null && !targetType.isInstance(value)) {
                throw typeMismatch(targetType, value);
            }
            return value;
        }
        if (value == null) {
            throw new NullPointerException("Cannot pass null for primitive parameter");
        }
        if (targetType == boolean.class) {
            if (value instanceof Boolean) {
                return value;
            }
            throw typeMismatch(targetType, value);
        }
        if (targetType == char.class) {
            if (value instanceof Character) {
                return value;
            }
            throw typeMismatch(targetType, value);
        }
        final int targetRank = numericTargetRank(targetType);
        final int sourceRank = numericSourceRank(value);
        if (sourceRank < 0 || sourceRank > targetRank || (value instanceof Character && targetRank < 2)) {
            throw typeMismatch(targetType, value);
        }
        if (value instanceof Character ch) {
            return widenInt(ch.charValue(), targetType);
        }
        final Number n = (Number) value;
        if (targetType == byte.class) {
            return n.byteValue();
        }
        if (targetType == short.class) {
            return n.shortValue();
        }
        if (targetType == int.class) {
            return n.intValue();
        }
        if (targetType == long.class) {
            return n.longValue();
        }
        if (targetType == float.class) {
            return n.floatValue();
        }
        return n.doubleValue();
    }

    private static int numericTargetRank(final Class<?> targetType) {
        if (targetType == byte.class) {
            return 0;
        }
        if (targetType == short.class) {
            return 1;
        }
        if (targetType == int.class) {
            return 2;
        }
        if (targetType == long.class) {
            return 3;
        }
        if (targetType == float.class) {
            return 4;
        }
        if (targetType == double.class) {
            return 5;
        }
        return -1;
    }

    private static int numericSourceRank(final Object value) {
        if (value instanceof Byte) {
            return 0;
        }
        if (value instanceof Short) {
            return 1;
        }
        if (value instanceof Character || value instanceof Integer) {
            return 2;
        }
        if (value instanceof Long) {
            return 3;
        }
        if (value instanceof Float) {
            return 4;
        }
        if (value instanceof Double) {
            return 5;
        }
        return -1;
    }

    private static Object widenInt(final int v, final Class<?> targetType) {
        if (targetType == int.class) {
            return v;
        }
        if (targetType == long.class) {
            return (long) v;
        }
        if (targetType == float.class) {
            return (float) v;
        }
        return (double) v;
    }

    private static ClassCastException typeMismatch(final Class<?> targetType, final Object value) {
        return new ClassCastException(
                "Type mismatch in parameter conversion: expected " + targetType.getName()
                        + ", got " + value.getClass().getName());
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(final Throwable failure) throws T {
        throw (T) failure;
    }

}
