package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * 不可变的顶点属性槽位描述。
 *
 * <p>构造期校验属性槽位编号、分量数量、OpenGL 类型、字节偏移与实例化步进除数，防止非法布局进入渲染线程。
 * 当 {@code integerAttribute} 为 {@code true} 时经 {@code glVertexAttribIPointer} 按整数属性提交；
 * 否则经 {@code glVertexAttribPointer} 按浮点属性提交。
 */
@ExperimentalFlareApi
public record VertexAttribute(
        int location,
        int components,
        int glType,
        boolean normalized,
        int byteOffset,
        int divisor,
        boolean integerAttribute
) {

    public VertexAttribute(final int location,
                           final int components,
                           final int glType,
                           final boolean normalized,
                           final int byteOffset,
                           final int divisor) {
        this(location, components, glType, normalized, byteOffset, divisor, false);
    }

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
        if (integerAttribute) {
            if (!isIntegerGlType(glType)) {
                throw new IllegalArgumentException("整数顶点属性不支持非整数 OpenGL 类型: " + glType);
            }
            if (normalized) {
                throw new IllegalArgumentException("整数顶点属性不允许设置 normalized=true");
            }
        }
        if (byteOffset < 0) {
            throw new IllegalArgumentException("byteOffset 不能为负数: " + byteOffset);
        }
        if (divisor < 0) {
            throw new IllegalArgumentException("divisor 不能为负数: " + divisor);
        }
    }

    /**
     * 返回该属性在顶点或实例记录中占用的字节长度。
     */
    public int byteSize() {
        return components * byteSizeOfGlType(glType);
    }

    /**
     * 返回给定 OpenGL 类型是否属于可经 {@code glVertexAttribIPointer} 提交的整数标量类型。
     */
    public static boolean isIntegerGlType(final int glType) {
        return switch (glType) {
            case GL11.GL_BYTE, GL11.GL_UNSIGNED_BYTE,
                 GL11.GL_SHORT, GL11.GL_UNSIGNED_SHORT,
                 GL11.GL_INT, GL11.GL_UNSIGNED_INT ->
                true;
            default -> false;
        };
    }

    /**
     * 返回已知 OpenGL 顶点属性标量类型的单分量字节数，未知类型返回 {@code -1}。
     */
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
