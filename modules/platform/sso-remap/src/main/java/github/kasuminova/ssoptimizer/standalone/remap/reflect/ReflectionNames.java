package github.kasuminova.ssoptimizer.standalone.remap.reflect;

import org.jspecify.annotations.Nullable;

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

    private static volatile @Nullable ReflectionIndex active;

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

    public static @Nullable String className(@Nullable String name) {
        var index = active;
        return index == null || name == null ? name : index.className(name);
    }

    public static @Nullable String internalClassName(@Nullable String internalName) {
        var index = active;
        if (index == null || internalName == null || internalName.isEmpty()) {
            return internalName;
        }
        String dotted = internalName.replace('/', '.');
        String mapped = index.className(dotted);
        return dotted.equals(mapped) ? internalName : mapped.replace('.', '/');
    }

    public static @Nullable String descriptor(@Nullable String rawDescriptor) {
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
            if (mapped != null && !internal.equals(mapped)) {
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

    public static @Nullable String memberName(@Nullable Class<?> owner, @Nullable String rawName, @Nullable String rawDescriptor, boolean method) {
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
        String translated = (rawDescriptor == null || rawDescriptor.isEmpty()) ? "" : descriptor(rawDescriptor);
        String namedDesc = translated == null ? "" : translated;
        return index.member(owner, rawName, method, namedDesc, namedDesc.isEmpty(), ReflectionIndex.Scope.LOOKUP);
    }

    public static boolean classNameMatches(boolean originalResult, @Nullable Class<?> type, @Nullable String expected) {
        if (originalResult) {
            return true;
        }
        var index = active;
        if (index == null || type == null || expected == null) {
            return false;
        }
        Class<?> element = type;
        while (element != null && element.isArray()) {
            element = element.getComponentType();
        }
        return index.owns(element) && type.getName().equals(index.className(expected));
    }

    public static boolean isGameClass(@Nullable Class<?> type) {
        var index = active;
        if (type == null || index == null) {
            return false;
        }
        Class<?> current = type;
        while (current != null && current.isArray()) {
            current = current.getComponentType();
        }
        return index.owns(current);
    }

    public static @Nullable String methodName(@Nullable Class<?> owner, @Nullable String name, @Nullable MethodType type) {
        var index = active;
        return index == null || type == null ? name : index.member(owner, name, true, type.descriptorString(), false);
    }

    public static @Nullable String methodName(@Nullable Class<?> owner, @Nullable String name, @Nullable Class<?> @Nullable [] parameters) {
        return methodName(owner, name, parameters, ReflectionIndex.Scope.PUBLIC);
    }

    public static @Nullable String declaredMethodName(@Nullable Class<?> owner, @Nullable String name, @Nullable Class<?> @Nullable [] parameters) {
        return methodName(owner, name, parameters, ReflectionIndex.Scope.DECLARED);
    }

    private static @Nullable String methodName(@Nullable Class<?> owner, @Nullable String name, @Nullable Class<?> @Nullable [] parameters,
                                               ReflectionIndex.Scope scope) {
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

    public static @Nullable String fieldName(@Nullable Class<?> owner, @Nullable String name, @Nullable Class<?> type) {
        var index = active;
        return index == null || type == null ? name : index.member(owner, name, false, type.descriptorString(), false);
    }

    public static @Nullable String fieldName(@Nullable Class<?> owner, @Nullable String name) {
        var index = active;
        return index == null ? name : index.member(owner, name, false, "", true, ReflectionIndex.Scope.PUBLIC);
    }

    public static @Nullable String declaredFieldName(@Nullable Class<?> owner, @Nullable String name) {
        var index = active;
        return index == null ? name : index.member(owner, name, false, "", true, ReflectionIndex.Scope.DECLARED);
    }

    public static boolean matches(@Nullable Member member, @Nullable String name) {
        if (member == null) {
            return false;
        }
        if (member.getName().equals(name)) {
            return true;
        }
        return aliasMatches(member, name);
    }

    public static boolean matches(@Nullable Object member, @Nullable String name) {
        return member instanceof Member actual && matches(actual, name);
    }

    /**
     * 原比较已在调用处执行。仅对实际反射成员的原始名称补充旧名匹配。
     */
    public static boolean comparison(@Nullable Object member, @Nullable Object expected, @Nullable Object observedName, boolean originalResult) {
        if (originalResult) {
            return true;
        }
        return expected instanceof String name && observedName instanceof String actual && (member instanceof Field || member instanceof Method)
                && actual.equals(((Member) member).getName()) && aliasMatches((Member) member, name);
    }

    private static boolean aliasMatches(Member member, @Nullable String oldName) {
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
