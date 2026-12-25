package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * 不可变的顶点属性槽位描述。
 *
 * <p>构造期校验属性槽位编号、分量数量、OpenGL 类型、字节偏移与实例化步进除数，防止非法布局进入渲染线程。
 * 当前所有属性均经 {@code glVertexAttribPointer} 按浮点属性提交，整数类型仅在需要隐式转换或归一化时使用。
 */
@ExperimentalFlareApi
public record VertexAttribute(
        int location,
        int components,
        int glType,
        boolean normalized,
        int byteOffset,
        int divisor
) {
    public VertexAttribute {
        if (location < 0) {
            throw new IllegalArgumentException("location 不能为负数: " + location);
        }
        if (components < 1 || components > 4) {
            throw new IllegalArgumentException("components 必须在 [1, 4] 范围内: " + components);
        }
        if (byteSizeOfGlType(glType) <= 0) {
            throw new IllegalArgumentException("不支持的 OpenGL 顶点属性类型: " + glType);
        }
        if (byteOffset < 0) {
            throw new IllegalArgumentException("byteOffset 不能为负数: " + byteOffset);
        }
        if (divisor < 0) {
            throw new IllegalArgumentException("divisor 不能为负数: " + divisor);
        }
    }

    /** 返回该属性在顶点或实例记录中占用的字节长度。 */
    public int byteSize() {
        return components * byteSizeOfGlType(glType);
    }

    /** 返回已知 OpenGL 顶点属性标量类型的单分量字节数，未知类型返回 {@code -1}。 */
    public static int byteSizeOfGlType(final int glType) {
        return switch (glType) {
            case GL11.GL_BYTE, GL11.GL_UNSIGNED_BYTE -> 1;
            case GL11.GL_SHORT, GL11.GL_UNSIGNED_SHORT, GL30.GL_HALF_FLOAT -> 2;
            case GL11.GL_INT, GL11.GL_UNSIGNED_INT, GL11.GL_FLOAT -> 4;
            case GL11.GL_DOUBLE -> 8;
            default -> -1;
        };
    }
}
