package github.kasuminova.ssoptimizer.standalone.remap.reflect;

import java.io.IOException;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 为已挂载的游戏类型翻译反射名称；实际查找和权限检查保留在原调用方。
 */
public final class ReflectionNames {

    private static volatile ReflectionIndex active;

    private ReflectionNames() {
    }

    /**
     * 在模组启动前读取 Tiny 映射。游戏归档按传入的加载顺序查找类。
     */
    public static void initialize(Path tiny, List<Path> namedGameJars, ClassLoader gameLoader) throws IOException {
        initialize(tiny, namedGameJars, gameLoader, Map.of());
    }

    /**
     * 从 named 归档读取成员声明，按 origins 指定的原件识别游戏类的 CodeSource。
     */
    public static synchronized void initialize(Path tiny, List<Path> namedGameJars, ClassLoader gameLoader,
                                               Map<Path, Path> origins)
            throws IOException {
        if (active != null) {
            throw new IllegalStateException("游戏反射名称索引已初始化");
        }
        active = ReflectionIndex.read(tiny, namedGameJars, Objects.requireNonNull(gameLoader), origins);
    }

    public static String className(String name) {
        var index = active;
        return index == null || name == null ? name : index.className(name);
    }

    public static String internalClassName(String internalName) {
        var index = active;
        if (index == null || internalName == null || internalName.isEmpty()) {
            return internalName;
        }
        String dotted = internalName.replace('/', '.');
        String mapped = index.className(dotted);
        return dotted.equals(mapped) ? internalName : mapped.replace('.', '/');
    }

    public static String descriptor(String rawDescriptor) {
        var index = active;
        if (index == null || rawDescriptor == null || rawDescriptor.isEmpty() || rawDescriptor.indexOf('L') < 0) {
            return rawDescriptor;
        }
        StringBuilder out = null;
        int len = rawDescriptor.length();
        int cursor = 0;
        for (int i = 0; i < len; i++) {
            if (rawDescriptor.charAt(i) != 'L') {
                continue;
            }
            int semi = rawDescriptor.indexOf(';', i + 1);
            if (semi < 0) {
                break;
            }
            String internal = rawDescriptor.substring(i + 1, semi);
            String mapped = internalClassName(internal);
            if (!internal.equals(mapped)) {
                if (out == null) {
                    out = new StringBuilder(len + 32);
                }
                out.append(rawDescriptor, cursor, i + 1).append(mapped).append(';');
                cursor = semi + 1;
            }
            i = semi;
        }
        if (out == null) {
            return rawDescriptor;
        }
        out.append(rawDescriptor, cursor, len);
        return out.toString();
    }

    public static String memberName(Class<?> owner, String rawName, String rawDescriptor, boolean method) {
        if (rawName == null) {
            return null;
        }
        if (owner == null) {
            return ReflectionIndex.validName(rawName, method);
        }
        var index = active;
        if (index == null) {
            return ReflectionIndex.validName(rawName, method);
        }
        String namedDesc = (rawDescriptor == null || rawDescriptor.isEmpty()) ? "" : descriptor(rawDescriptor);
        return index.member(owner, rawName, method, namedDesc, namedDesc.isEmpty(), ReflectionIndex.Scope.LOOKUP);
    }

    public static boolean classNameMatches(boolean originalResult, Class<?> type, String expected) {
        if (originalResult) {
            return true;
        }
        var index = active;
        if (index == null || type == null) {
            return false;
        }
        Class<?> element = type;
        while (element.isArray()) {
            element = element.getComponentType();
        }
        return index.owns(element) && type.getName().equals(index.className(expected));
    }

    public static boolean isGameClass(Class<?> type) {
        var index = active;
        if (type == null || index == null) {
            return false;
        }
        while (type.isArray()) {
            type = type.getComponentType();
        }
        return index.owns(type);
    }

    public static String methodName(Class<?> owner, String name, MethodType type) {
        var index = active;
        return index == null || type == null ? name : index.member(owner, name, true, type.descriptorString(), false);
    }

    public static String methodName(Class<?> owner, String name, Class<?>[] parameters) {
        return methodName(owner, name, parameters, ReflectionIndex.Scope.PUBLIC);
    }

    public static String declaredMethodName(Class<?> owner, String name, Class<?>[] parameters) {
        return methodName(owner, name, parameters, ReflectionIndex.Scope.DECLARED);
    }

    private static String methodName(Class<?> owner, String name, Class<?>[] parameters, ReflectionIndex.Scope scope) {
        var index = active;
        if (index == null || owner == null) {
            return name;
        }
        var desc = new StringBuilder("(");
        if (parameters != null) {
            for (var parameter : parameters) {
                if (parameter == null) {
                    return name;
                }
                desc.append(parameter.descriptorString());
            }
        }
        return index.member(owner, name, true, desc.append(")").toString(), true, scope);
    }

    public static String fieldName(Class<?> owner, String name, Class<?> type) {
        var index = active;
        return index == null || type == null ? name : index.member(owner, name, false, type.descriptorString(), false);
    }

    public static String fieldName(Class<?> owner, String name) {
        var index = active;
        return index == null ? name : index.member(owner, name, false, "", true, ReflectionIndex.Scope.PUBLIC);
    }

    public static String declaredFieldName(Class<?> owner, String name) {
        var index = active;
        return index == null ? name : index.member(owner, name, false, "", true, ReflectionIndex.Scope.DECLARED);
    }

    public static boolean matches(Member member, String name) {
        if (member == null) {
            return false;
        }
        if (member.getName().equals(name)) {
            return true;
        }
        return aliasMatches(member, name);
    }

    public static boolean matches(Object member, String name) {
        return member instanceof Member actual && matches(actual, name);
    }

    /**
     * 原比较已在调用处执行。仅对实际反射成员的原始名称补充旧名匹配。
     */
    public static boolean comparison(Object member, Object expected, Object observedName, boolean originalResult) {
        if (originalResult) {
            return true;
        }
        return expected instanceof String name && observedName instanceof String actual && (member instanceof Field || member instanceof Method)
                && actual.equals(((Member) member).getName()) && aliasMatches((Member) member, name);
    }

    private static boolean aliasMatches(Member member, String oldName) {
        var index = active;
        if (index == null || oldName == null || !index.owns(member.getDeclaringClass())) {
            return false;
        }
        if (member instanceof Field field) {
            return field.getName().equals(index.member(field.getDeclaringClass(), oldName, false, field.getType().descriptorString(), false,
                    ReflectionIndex.Scope.DECLARED));
        }
        if (member instanceof Method method) {
            String desc = MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString();
            return method.getName().equals(index.member(method.getDeclaringClass(), oldName, true, desc, false, ReflectionIndex.Scope.DECLARED));
        }
        return false;
    }

}
