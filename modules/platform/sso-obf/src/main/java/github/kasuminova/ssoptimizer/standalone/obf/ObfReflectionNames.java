package github.kasuminova.ssoptimizer.standalone.obf;

import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;

/**
 * 在 obf 模式下为运行期反射查找与成员名比对翻译非法混淆成员名。
 * 所有方法线程安全，实际成员查找和访问权限检查仍保留在原调用方。
 */
public final class ObfReflectionNames {

    static final String         INTERNAL_NAME = "github/kasuminova/ssoptimizer/standalone/obf/ObfReflectionNames";
    private static final String PREFIX        = "$sso$";

    private static final MethodType CLASS_FIELD_LOOKUP  = MethodType.methodType(Field.class, String.class);
    private static final MethodType CLASS_METHOD_LOOKUP = MethodType.methodType(Method.class, String.class, Class[].class);

    private static final MethodHandle PUBLIC_FIELD_TRANSLATOR;
    private static final MethodHandle DECLARED_FIELD_TRANSLATOR;
    private static final MethodHandle PUBLIC_METHOD_TRANSLATOR;
    private static final MethodHandle DECLARED_METHOD_TRANSLATOR;

    private static volatile @Nullable GameMembers activeMembers;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            MethodType translatorType = MethodType.methodType(String.class, Class.class, String.class);
            PUBLIC_FIELD_TRANSLATOR = lookup.findStatic(ObfReflectionNames.class, "publicFieldName", translatorType);
            DECLARED_FIELD_TRANSLATOR = lookup.findStatic(ObfReflectionNames.class, "declaredFieldName", translatorType);
            PUBLIC_METHOD_TRANSLATOR = lookup.findStatic(ObfReflectionNames.class, "publicMethodName", translatorType);
            DECLARED_METHOD_TRANSLATOR = lookup.findStatic(ObfReflectionNames.class, "declaredMethodName", translatorType);
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private ObfReflectionNames() {
    }

    static void bind(@Nullable GameMembers members) {
        activeMembers = members;
    }

    /**
     * 翻译任意可见性字段名（用于 MethodHandles.Lookup 与 XStream 字段配置）。
     */
    public static @Nullable String fieldName(@Nullable Class<?> owner, @Nullable String name) {
        return resolve(owner, name, false, false, false);
    }

    /**
     * 翻译 public 字段名（用于 Class.getField）。
     */
    public static @Nullable String publicFieldName(@Nullable Class<?> owner, @Nullable String name) {
        return resolve(owner, name, false, false, true);
    }

    /**
     * 翻译当前类声明的字段名（用于 Class.getDeclaredField）。
     */
    public static @Nullable String declaredFieldName(@Nullable Class<?> owner, @Nullable String name) {
        return resolve(owner, name, false, true, false);
    }

    /**
     * 翻译任意可见性方法名（用于 MethodHandles.Lookup.findVirtual/findStatic/findSpecial）。
     */
    public static @Nullable String methodName(@Nullable Class<?> owner, @Nullable String name) {
        return resolve(owner, name, true, false, false);
    }

    /**
     * 翻译 public 方法名（用于 Class.getMethod）。
     */
    public static @Nullable String publicMethodName(@Nullable Class<?> owner, @Nullable String name) {
        return resolve(owner, name, true, false, true);
    }

    /**
     * 翻译当前类声明的方法名（用于 Class.getDeclaredMethod）。
     */
    public static @Nullable String declaredMethodName(@Nullable Class<?> owner, @Nullable String name) {
        return resolve(owner, name, true, true, false);
    }

    /**
     * 结合宿主类翻译成员名；owner 为空时仅按 JVM 规范编码非法名称。
     */
    public static @Nullable String memberName(@Nullable Class<?> owner, @Nullable String name, @Nullable String descriptor, boolean method) {
        if (name == null) {
            return null;
        }
        if (owner == null) {
            return ObfClasses.memberName(name, method);
        }
        return method ? methodName(owner, name) : fieldName(owner, name);
    }

    /**
     * 为经 MethodHandles.Lookup.findVirtual 获取的 Class 反射查找句柄附加运行期名称翻译。
     */
    public static @Nullable MethodHandle wrapLookupHandle(@Nullable MethodHandle handle, @Nullable Class<?> owner, @Nullable String name,
                                                          @Nullable MethodType type) {
        if (handle == null || owner != Class.class || name == null || type == null) {
            return handle;
        }
        return switch (name) {
            case "getField" -> CLASS_FIELD_LOOKUP.equals(type) ? wrapFieldLookup(handle, PUBLIC_FIELD_TRANSLATOR) : handle;
            case "getDeclaredField" -> CLASS_FIELD_LOOKUP.equals(type) ? wrapFieldLookup(handle, DECLARED_FIELD_TRANSLATOR) : handle;
            case "getMethod" -> CLASS_METHOD_LOOKUP.equals(type) ? wrapMethodLookup(handle, PUBLIC_METHOD_TRANSLATOR) : handle;
            case "getDeclaredMethod" -> CLASS_METHOD_LOOKUP.equals(type) ? wrapMethodLookup(handle, DECLARED_METHOD_TRANSLATOR) : handle;
            default -> handle;
        };
    }

    /**
     * 原相等比较已在调用处执行；仅当成员实际名经过编码时补充原始非法名匹配。
     */
    public static boolean comparison(@Nullable Object member, @Nullable Object expected, @Nullable Object observedName, boolean originalResult) {
        if (originalResult) {
            return true;
        }
        if (!(expected instanceof String raw) || !(observedName instanceof String actual)) {
            return false;
        }
        if (!actual.startsWith(PREFIX)) {
            return false;
        }
        boolean method;
        if (member instanceof Method) {
            method = true;
        } else if (member instanceof Field) {
            method = false;
        } else {
            return false;
        }
        return ObfClasses.invalid(raw, method)
                && actual.equals(((Member) member).getName())
                && actual.equals(ObfClasses.memberName(raw, method));
    }

    private static @Nullable String resolve(@Nullable Class<?> owner, @Nullable String name, boolean method, boolean declared, boolean publicOnly) {
        if (owner == null || name == null || !ObfClasses.invalid(name, method)) {
            return name;
        }
        if (owner.isPrimitive() || owner.isArray() || owner.getClassLoader() == null) {
            return name;
        }
        GameMembers members = activeMembers;
        if (members != null) {
            GameMembers.Match match = members.match(owner.getName().replace('.', '/'), name, method, declared, publicOnly);
            if (match == GameMembers.Match.PRESENT) {
                return ObfClasses.memberName(name, method);
            }
            if (match == GameMembers.Match.ABSENT_IN_KNOWN_OWNER) {
                return name;
            }
        }
        return ObfClasses.memberName(name, method);
    }

    private static MethodHandle wrapFieldLookup(MethodHandle handle, MethodHandle translator) {
        MethodHandle reordered = MethodHandles.permuteArguments(
                handle,
                MethodType.methodType(Field.class, String.class, Class.class),
                1, 0);
        MethodHandle dropped = MethodHandles.dropArguments(reordered, 2, String.class);
        return MethodHandles.foldArguments(dropped, translator);
    }

    private static MethodHandle wrapMethodLookup(MethodHandle handle, MethodHandle translator) {
        MethodHandle reordered = MethodHandles.permuteArguments(
                handle,
                MethodType.methodType(Method.class, String.class, Class.class, Class[].class),
                1, 0, 2);
        MethodHandle dropped = MethodHandles.dropArguments(reordered, 2, String.class);
        return MethodHandles.foldArguments(dropped, translator);
    }

}
