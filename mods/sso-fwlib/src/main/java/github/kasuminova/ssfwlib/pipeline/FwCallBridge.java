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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 为 {@code fw.lib.calllib.CallUtils} 的 19 个原生方法提供纯 Java 实现与句柄缓存。
 * 该桥接类位于 {@code LaunchClassLoader} 中，供 {@code dev} 模式在符号重映射后执行动态调用。
 */
public final class FwCallBridge {
    private static final Logger LOGGER = Logger.getLogger(FwCallBridge.class);
    private static final Object[] EMPTY_ARGS = new Object[0];
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private record MemberKey(Class<?> owner, String rawName, String rawSignature, boolean isStatic) {
    }

    private record CtorKey(Class<?> owner, String rawSignature) {
    }

    private record FieldAccess(MethodHandle getter,
                               MethodHandle setter,
                               Field finalField,
                               boolean staticFinal,
                               Class<?> fieldType,
                               String description) {
    }

    private record MethodAccess(MethodHandle handle, Class<?>[] paramTypes, Class<?> returnType) {
    }

    private static final ConcurrentHashMap<String, Class<?>> CLASS_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<MemberKey, FieldAccess> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<MemberKey, MethodAccess> METHOD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<CtorKey, MethodAccess> CTOR_CACHE = new ConcurrentHashMap<>();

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
        if (obj == null || methodName == null || methodSignature == null) {
            throw new IllegalArgumentException("obj, methodName or methodSignature cannot be null");
        }
        final MethodAccess access = resolveMethod(obj.getClass(), methodName, methodSignature, false);
        return invokeMethod(access, obj, args, false);
    }

    public static Object callStaticMethod(final String className,
                                          final String methodName,
                                          final String methodSignature,
                                          final Object... args) {
        if (className == null || methodName == null || methodSignature == null) {
            throw new IllegalArgumentException("className, methodName or methodSignature cannot be null");
        }
        return callStaticMethod2(resolveClass(className), methodName, methodSignature, args);
    }

    public static Object callStaticMethod2(final Class<?> clazz,
                                           final String methodName,
                                           final String methodSignature,
                                           final Object... args) {
        if (clazz == null || methodName == null || methodSignature == null) {
            throw new IllegalArgumentException("clazz, methodName or methodSignature cannot be null");
        }
        final MethodAccess access = resolveMethod(clazz, methodName, methodSignature, true);
        return invokeMethod(access, null, args, false);
    }

    public static void setField(final Object obj,
                                final String fieldName,
                                final String fieldSignature,
                                final Object value) {
        if (obj == null || fieldName == null || fieldSignature == null) {
            throw new IllegalArgumentException("obj, fieldName or fieldSignature cannot be null");
        }
        final FieldAccess access = resolveField(obj.getClass(), fieldName, fieldSignature, false);
        writeField(access, obj, value);
    }

    public static Object getField(final Object obj,
                                  final String fieldName,
                                  final String fieldSignature) {
        if (obj == null || fieldName == null || fieldSignature == null) {
            throw new IllegalArgumentException("obj, fieldName or fieldSignature cannot be null");
        }
        final FieldAccess access = resolveField(obj.getClass(), fieldName, fieldSignature, false);
        return readField(access, obj);
    }

    public static void setStaticField(final String className,
                                      final String fieldName,
                                      final String fieldSignature,
                                      final Object value) {
        if (className == null || fieldName == null || fieldSignature == null) {
            throw new IllegalArgumentException("className, fieldName or fieldSignature cannot be null");
        }
        setStaticField2(resolveClass(className), fieldName, fieldSignature, value);
    }

    public static Object getStaticField(final String className,
                                        final String fieldName,
                                        final String fieldSignature) {
        if (className == null || fieldName == null || fieldSignature == null) {
            throw new IllegalArgumentException("className, fieldName or fieldSignature cannot be null");
        }
        return getStaticField2(resolveClass(className), fieldName, fieldSignature);
    }

    public static void setStaticField2(final Class<?> clazz,
                                       final String fieldName,
                                       final String fieldSignature,
                                       final Object value) {
        if (clazz == null || fieldName == null || fieldSignature == null) {
            throw new IllegalArgumentException("clazz, fieldName or fieldSignature cannot be null");
        }
        final FieldAccess access = resolveField(clazz, fieldName, fieldSignature, true);
        writeField(access, null, value);
    }

    public static Object getStaticField2(final Class<?> clazz,
                                         final String fieldName,
                                         final String fieldSignature) {
        if (clazz == null || fieldName == null || fieldSignature == null) {
            throw new IllegalArgumentException("clazz, fieldName or fieldSignature cannot be null");
        }
        final FieldAccess access = resolveField(clazz, fieldName, fieldSignature, true);
        return readField(access, null);
    }

    public static boolean isInstanceOf(final Object obj, final String jniClassName) {
        if (jniClassName == null) {
            throw new IllegalArgumentException("jniClassName cannot be null");
        }
        if (obj == null) {
            return false;
        }
        return resolveClass(jniClassName).isInstance(obj);
    }

    public static boolean isInstanceOfClass(final Class<?> clazz, final String jniClassName) {
        if (jniClassName == null) {
            throw new IllegalArgumentException("jniClassName cannot be null");
        }
        if (clazz == null) {
            return false;
        }
        return resolveClass(jniClassName).isAssignableFrom(clazz);
    }

    public static Object newInstance(final String className,
                                     final String constructorSignature,
                                     final Object... args) {
        if (className == null || constructorSignature == null) {
            throw new IllegalArgumentException("className or constructorSignature cannot be null");
        }
        return newInstance2(resolveClass(className), constructorSignature, args);
    }

    public static Object newInstance2(final Class<?> clazz,
                                      final String constructorSignature,
                                      final Object... args) {
        if (clazz == null || constructorSignature == null) {
            throw new IllegalArgumentException("clazz or constructorSignature cannot be null");
        }
        final MethodAccess access = resolveConstructor(clazz, constructorSignature);
        return invokeMethod(access, null, args, true);
    }

    public static boolean hasMethod(final Object obj,
                                    final String methodName,
                                    final String methodSignature) {
        if (obj == null || methodName == null || methodSignature == null) {
            return false;
        }
        return lookupMethodQuiet(obj.getClass(), methodName, methodSignature, false) != null;
    }

    public static boolean hasStaticMethod(final String className,
                                          final String methodName,
                                          final String methodSignature) {
        if (className == null || methodName == null || methodSignature == null) {
            return false;
        }
        final Class<?> clazz = tryResolveClass(className);
        return clazz != null && lookupMethodQuiet(clazz, methodName, methodSignature, true) != null;
    }

    public static boolean hasStaticMethod2(final Class<?> clazz,
                                           final String methodName,
                                           final String methodSignature) {
        if (clazz == null || methodName == null || methodSignature == null) {
            return false;
        }
        return lookupMethodQuiet(clazz, methodName, methodSignature, true) != null;
    }

    public static boolean hasField(final Object obj,
                                   final String fieldName,
                                   final String fieldSignature) {
        if (obj == null || fieldName == null || fieldSignature == null) {
            return false;
        }
        return lookupFieldQuiet(obj.getClass(), fieldName, fieldSignature, false) != null;
    }

    public static boolean hasStaticField(final String className,
                                         final String fieldName,
                                         final String fieldSignature) {
        if (className == null || fieldName == null || fieldSignature == null) {
            return false;
        }
        final Class<?> clazz = tryResolveClass(className);
        return clazz != null && lookupFieldQuiet(clazz, fieldName, fieldSignature, true) != null;
    }

    public static boolean hasStaticField2(final Class<?> clazz,
                                          final String fieldName,
                                          final String fieldSignature) {
        if (clazz == null || fieldName == null || fieldSignature == null) {
            return false;
        }
        return lookupFieldQuiet(clazz, fieldName, fieldSignature, true) != null;
    }

    private static Class<?> resolveClass(final String jniClassName) {
        final Class<?> cached = CLASS_CACHE.get(jniClassName);
        if (cached != null) {
            return cached;
        }
        try {
            final Class<?> loaded = loadJniClass(jniClassName);
            CLASS_CACHE.putIfAbsent(jniClassName, loaded);
            return loaded;
        } catch (final ClassNotFoundException failure) {
            throw sneakyThrow(failure);
        }
    }

    private static Class<?> tryResolveClass(final String jniClassName) {
        final Class<?> cached = CLASS_CACHE.get(jniClassName);
        if (cached != null) {
            return cached;
        }
        try {
            final Class<?> loaded = loadJniClass(jniClassName);
            CLASS_CACHE.putIfAbsent(jniClassName, loaded);
            return loaded;
        } catch (final ClassNotFoundException | IllegalArgumentException missing) {
            return null;
        }
    }

    private static Class<?> loadJniClass(final String jniClassName) throws ClassNotFoundException {
        if (jniClassName.isEmpty()) {
            throw new ClassNotFoundException("Empty JNI class name");
        }
        final RuntimeSymbolTranslator translator = CallUtilsBridgeState.requireTranslator();
        if (jniClassName.charAt(0) == '[') {
            final String translated = translator.translateDescriptor(jniClassName);
            return JniDescriptorParser.resolveType(translated, FwCallBridge::loadInternalName);
        }
        final String translated = translator.translateInternalClassName(jniClassName);
        return loadInternalName(translated);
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
                                           final boolean isStatic) throws ClassNotFoundException {
        final MemberKey key = new MemberKey(owner, rawName, rawSignature, isStatic);
        final FieldAccess cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final RuntimeSymbolTranslator translator = CallUtilsBridgeState.requireTranslator();
        final String parsedSig = JniDescriptorParser.parseFieldDescriptor(rawSignature);
        final String namedSig = translator.translateDescriptor(parsedSig);
        final Class<?> expectedType = JniDescriptorParser.resolveType(namedSig, FwCallBridge::loadInternalName);
        final Field found = searchFieldInHierarchy(owner, rawName, namedSig, expectedType, isStatic, translator);
        if (found == null) {
            return null;
        }
        final FieldAccess created = buildFieldAccess(found);
        FIELD_CACHE.putIfAbsent(key, created);
        return created;
    }

    private static Field searchFieldInHierarchy(final Class<?> owner,
                                                final String rawName,
                                                final String namedSig,
                                                final Class<?> expectedType,
                                                final boolean isStatic,
                                                final RuntimeSymbolTranslator translator) {
        final Field translated = scanFieldHierarchy(owner, rawName, namedSig, expectedType, isStatic, translator, true);
        if (translated != null) {
            return translated;
        }
        return scanFieldHierarchy(owner, rawName, namedSig, expectedType, isStatic, translator, false);
    }

    private static Field scanFieldHierarchy(final Class<?> owner,
                                            final String rawName,
                                            final String namedSig,
                                            final Class<?> expectedType,
                                            final boolean isStatic,
                                            final RuntimeSymbolTranslator translator,
                                            final boolean useTranslatedName) {
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            final String candidateName = useTranslatedName
                    ? translator.translateMemberName(current, rawName, namedSig, false)
                    : rawName;
            final Field direct = declaredFieldOrNull(current, candidateName, expectedType, isStatic);
            if (direct != null) {
                return direct;
            }
        }
        if (isStatic) {
            final ArrayDeque<Class<?>> queue = new ArrayDeque<>();
            final Set<Class<?>> visited = new HashSet<>();
            for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
                for (final Class<?> iface : current.getInterfaces()) {
                    if (visited.add(iface)) {
                        queue.add(iface);
                    }
                }
            }
            while (!queue.isEmpty()) {
                final Class<?> iface = queue.remove();
                final String candidateName = useTranslatedName
                        ? translator.translateMemberName(iface, rawName, namedSig, false)
                        : rawName;
                final Field direct = declaredFieldOrNull(iface, candidateName, expectedType, true);
                if (direct != null) {
                    return direct;
                }
                for (final Class<?> superIface : iface.getInterfaces()) {
                    if (visited.add(superIface)) {
                        queue.add(superIface);
                    }
                }
            }
        }
        return null;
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
            if (Modifier.isStatic(field.getModifiers()) == isStatic && field.getType().equals(expectedType)) {
                return field;
            }
            return null;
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
            final MethodHandle setter = LOOKUP.unreflectSetter(field);
            return new FieldAccess(getter, setter, null, false, field.getType(), desc);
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
                                             final boolean isStatic) throws ClassNotFoundException {
        final MemberKey key = new MemberKey(owner, rawName, rawSignature, isStatic);
        final MethodAccess cached = METHOD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final RuntimeSymbolTranslator translator = CallUtilsBridgeState.requireTranslator();
        final String namedSig = translator.translateDescriptor(rawSignature);
        final JniDescriptorParser.ParsedMethodDescriptor parsed = JniDescriptorParser.parseMethodDescriptor(namedSig);
        final Class<?>[] paramTypes = new Class<?>[parsed.parameterDescriptors().size()];
        for (int i = 0; i < paramTypes.length; i++) {
            paramTypes[i] = JniDescriptorParser.resolveType(
                    parsed.parameterDescriptors().get(i), FwCallBridge::loadInternalName);
        }
        final Class<?> returnType = JniDescriptorParser.resolveType(
                parsed.returnDescriptor(), FwCallBridge::loadInternalName);
        final Method found = searchMethodInHierarchy(
                owner, rawName, namedSig, paramTypes, returnType, isStatic, translator);
        if (found == null) {
            return null;
        }
        found.setAccessible(true);
        try {
            final MethodHandle handle = LOOKUP.unreflect(found).asFixedArity();
            final MethodAccess created = new MethodAccess(handle, paramTypes, returnType);
            METHOD_CACHE.putIfAbsent(key, created);
            return created;
        } catch (final IllegalAccessException failure) {
            throw new IllegalStateException("无法绑定方法调用句柄: " + found, failure);
        }
    }

    private static Method searchMethodInHierarchy(final Class<?> owner,
                                                  final String rawName,
                                                  final String namedSig,
                                                  final Class<?>[] paramTypes,
                                                  final Class<?> returnType,
                                                  final boolean isStatic,
                                                  final RuntimeSymbolTranslator translator) {
        final Method translated = scanMethodHierarchy(
                owner, rawName, namedSig, paramTypes, returnType, isStatic, translator, true);
        if (translated != null) {
            return translated;
        }
        return scanMethodHierarchy(
                owner, rawName, namedSig, paramTypes, returnType, isStatic, translator, false);
    }

    private static Method scanMethodHierarchy(final Class<?> owner,
                                              final String rawName,
                                              final String namedSig,
                                              final Class<?>[] paramTypes,
                                              final Class<?> returnType,
                                              final boolean isStatic,
                                              final RuntimeSymbolTranslator translator,
                                              final boolean useTranslatedName) {
        final ArrayDeque<Class<?>> interfaces = new ArrayDeque<>();
        final Set<Class<?>> visitedInterfaces = new HashSet<>();
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            final String candidateName = useTranslatedName
                    ? translator.translateMemberName(current, rawName, namedSig, true)
                    : rawName;
            final Method direct = declaredMethodOrNull(current, candidateName, paramTypes, returnType, isStatic);
            if (direct != null) {
                return direct;
            }
            if (!isStatic) {
                for (final Class<?> iface : current.getInterfaces()) {
                    if (visitedInterfaces.add(iface)) {
                        interfaces.add(iface);
                    }
                }
            }
        }
        if (isStatic) {
            return null;
        }
        while (!interfaces.isEmpty()) {
            final Class<?> iface = interfaces.remove();
            final String candidateName = useTranslatedName
                    ? translator.translateMemberName(iface, rawName, namedSig, true)
                    : rawName;
            final Method direct = declaredMethodOrNull(iface, candidateName, paramTypes, returnType, false);
            if (direct != null) {
                return direct;
            }
            for (final Class<?> superIface : iface.getInterfaces()) {
                if (visitedInterfaces.add(superIface)) {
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
            if (Modifier.isStatic(method.getModifiers()) == isStatic && method.getReturnType().equals(returnType)) {
                return method;
            }
            return null;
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
        final Class<?>[] paramTypes = new Class<?>[parsed.parameterDescriptors().size()];
        try {
            for (int i = 0; i < paramTypes.length; i++) {
                paramTypes[i] = JniDescriptorParser.resolveType(
                        parsed.parameterDescriptors().get(i), FwCallBridge::loadInternalName);
            }
            final Constructor<?> ctor = owner.getDeclaredConstructor(paramTypes);
            ctor.setAccessible(true);
            final MethodHandle handle = LOOKUP.unreflectConstructor(ctor).asFixedArity();
            final MethodAccess created = new MethodAccess(handle, paramTypes, owner);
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
                throw new ClassCastException(
                        "Type mismatch in parameter conversion: expected " + targetType.getName()
                                + ", got " + value.getClass().getName());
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
        } else if (targetType == byte.class) {
            if (value instanceof Byte) {
                return value;
            }
        } else if (targetType == char.class) {
            if (value instanceof Character) {
                return value;
            }
        } else if (targetType == short.class) {
            if (value instanceof Short || value instanceof Byte) {
                return ((Number) value).shortValue();
            }
        } else if (targetType == int.class) {
            if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
                return ((Number) value).intValue();
            }
            if (value instanceof Character ch) {
                return (int) ch.charValue();
            }
        } else if (targetType == long.class) {
            if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
                return ((Number) value).longValue();
            }
            if (value instanceof Character ch) {
                return (long) ch.charValue();
            }
        } else if (targetType == float.class) {
            if (value instanceof Float || value instanceof Long || value instanceof Integer
                    || value instanceof Short || value instanceof Byte) {
                return ((Number) value).floatValue();
            }
            if (value instanceof Character ch) {
                return (float) ch.charValue();
            }
        } else if (targetType == double.class) {
            if (value instanceof Double || value instanceof Float || value instanceof Long
                    || value instanceof Integer || value instanceof Short || value instanceof Byte) {
                return ((Number) value).doubleValue();
            }
            if (value instanceof Character ch) {
                return (double) ch.charValue();
            }
        }
        throw new ClassCastException(
                "Type mismatch in parameter conversion: expected " + targetType.getName()
                        + ", got " + value.getClass().getName());
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(final Throwable failure) throws T {
        throw (T) failure;
    }
}
