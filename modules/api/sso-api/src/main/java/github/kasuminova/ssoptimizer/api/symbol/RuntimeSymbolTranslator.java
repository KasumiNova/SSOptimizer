package github.kasuminova.ssoptimizer.api.symbol;

import org.jspecify.annotations.Nullable;

/**
 * 为运行期动态类与成员查找提供游戏符号名称翻译服务。
 * <p>
 * 在 {@code obf} 命名空间下仅将不符合 JVM 规范的非法成员名映射为规范化名称；
 * 在 {@code named} 命名空间下将原始混淆内部类名、JVM 描述符及成员名翻译为当前运行期符号。
 * 所有方法均线程安全、只读且无副作用；无法匹配或无需翻译时原样返回输入字符串。
 */
public interface RuntimeSymbolTranslator {

    /**
     * 返回当前生效的宿主命名空间（{@code obf} 或 {@code named}）。
     */
    String namespace();

    /**
     * 将斜杠分隔的 JVM 内部类名（如 {@code com/fs/starfarer/loading/specs/g}）翻译为当前运行期内部类名。
     * 输入为 {@code null} 或空串时原样返回。
     */
    @Nullable
    String translateInternalClassName(@Nullable String internalName);

    /**
     * 将 JVM 字段类型描述符或方法描述符中的混淆类名翻译为当前运行期描述符。
     * 输入为 {@code null} 或空串时原样返回。
     */
    @Nullable
    String translateDescriptor(@Nullable String descriptor);

    /**
     * 结合宿主类与描述符将字段或方法名翻译为当前运行期成员名。
     * <p>
     * 当 {@code owner} 非空时，{@code descriptor} 可传入原始混淆或已翻译的标准 JVM 描述符（允许为 {@code null}）；
     * 对于非游戏类或未知成员会原样返回 {@code rawName}。
     * 当 {@code owner} 为 {@code null} 时，仅对包含 JVM 非法标识符字符的名称执行无上下文编码；
     * 输入名称为 {@code null} 时返回 {@code null}。
     *
     * @param  owner      成员所属运行时类，允许为 {@code null}
     * @param  rawName    原始混淆或未编码成员名
     * @param  descriptor 原始或已翻译的标准 JVM 成员描述符，允许为 {@code null}
     * @param  method     {@code true} 表示方法，{@code false} 表示字段
     * @return            当前运行期对应的成员名
     */
    @Nullable
    String translateMemberName(@Nullable Class<?> owner,
                               @Nullable String rawName,
                               @Nullable String descriptor,
                               boolean method);

    /**
     * 无上下文编码：仅当名称包含 JVM 非法标识符字符时返回规范化名称，否则原样返回。
     */
    default @Nullable String sanitizeMemberName(final @Nullable String rawName, final boolean method) {
        return translateMemberName(null, rawName, null, method);
    }

}
