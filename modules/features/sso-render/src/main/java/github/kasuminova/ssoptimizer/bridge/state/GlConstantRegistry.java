package github.kasuminova.ssoptimizer.bridge.state;

import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL41;
import org.lwjgl.opengl.GL43;

import java.util.HashMap;
import java.util.Map;

final class GlConstantRegistry {
    enum Kind {
        CONTEXT_INT_1,
        CONTEXT_INT_2,
        CONTEXT_FLOAT_1,
        CONTEXT_FLOAT_2,
        FRAMEBUFFER_INT_1
    }

    private static final Map<Integer, Kind> CONSTANTS = buildRegistry();

    private GlConstantRegistry() {
    }

    static Kind kindOf(final int pname) {
        return CONSTANTS.get(pname);
    }

    static boolean isContextConstant(final int pname) {
        final Kind kind = CONSTANTS.get(pname);
        return kind != null && kind != Kind.FRAMEBUFFER_INT_1;
    }

    static boolean isFramebufferConstant(final int pname) {
        return CONSTANTS.get(pname) == Kind.FRAMEBUFFER_INT_1;
    }

    private static Map<Integer, Kind> buildRegistry() {
        final Map<Integer, Kind> map = new HashMap<>(128);

        // OpenGL 1.1 栈深度、上限与基础实现常量
        register(map, Kind.CONTEXT_INT_1,
                GL11.GL_MAX_TEXTURE_SIZE,
                GL11.GL_MAX_LIGHTS,
                GL11.GL_MAX_CLIP_PLANES,
                GL11.GL_MAX_MODELVIEW_STACK_DEPTH,
                GL11.GL_MAX_PROJECTION_STACK_DEPTH,
                GL11.GL_MAX_TEXTURE_STACK_DEPTH,
                GL11.GL_MAX_ATTRIB_STACK_DEPTH,
                GL11.GL_MAX_CLIENT_ATTRIB_STACK_DEPTH,
                GL11.GL_MAX_NAME_STACK_DEPTH,
                GL11.GL_MAX_LIST_NESTING,
                GL11.GL_MAX_PIXEL_MAP_TABLE,
                GL11.GL_MAX_EVAL_ORDER,
                GL11.GL_SUBPIXEL_BITS,
                GL11.GL_AUX_BUFFERS,
                GL11.GL_DOUBLEBUFFER,
                GL11.GL_STEREO,
                GL11.GL_RGBA_MODE,
                GL11.GL_INDEX_MODE
        );

        // OpenGL 1.2～1.4
        register(map, Kind.CONTEXT_INT_1,
                GL12.GL_MAX_3D_TEXTURE_SIZE,
                GL12.GL_MAX_ELEMENTS_VERTICES,
                GL12.GL_MAX_ELEMENTS_INDICES,
                GL13.GL_MAX_TEXTURE_UNITS,
                GL13.GL_MAX_CUBE_MAP_TEXTURE_SIZE
        );

        // OpenGL 2.0
        register(map, Kind.CONTEXT_INT_1,
                GL20.GL_MAX_DRAW_BUFFERS,
                GL20.GL_MAX_VERTEX_ATTRIBS,
                GL20.GL_MAX_VERTEX_UNIFORM_COMPONENTS,
                GL20.GL_MAX_VARYING_FLOATS,
                GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS,
                GL20.GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS,
                GL20.GL_MAX_TEXTURE_IMAGE_UNITS,
                GL20.GL_MAX_TEXTURE_COORDS,
                GL20.GL_MAX_FRAGMENT_UNIFORM_COMPONENTS
        );

        // OpenGL 3.0～3.3
        register(map, Kind.CONTEXT_INT_1,
                GL30.GL_MAJOR_VERSION,
                GL30.GL_MINOR_VERSION,
                GL30.GL_NUM_EXTENSIONS,
                GL30.GL_CONTEXT_FLAGS,
                GL30.GL_MAX_ARRAY_TEXTURE_LAYERS,
                GL30.GL_MAX_COLOR_ATTACHMENTS,
                GL30.GL_MAX_RENDERBUFFER_SIZE,
                GL30.GL_MAX_SAMPLES,
                GL30.GL_MAX_TRANSFORM_FEEDBACK_SEPARATE_COMPONENTS,
                GL30.GL_MAX_TRANSFORM_FEEDBACK_INTERLEAVED_COMPONENTS,
                GL30.GL_MAX_TRANSFORM_FEEDBACK_SEPARATE_ATTRIBS,
                GL31.GL_MAX_TEXTURE_BUFFER_SIZE,
                GL31.GL_MAX_RECTANGLE_TEXTURE_SIZE,
                GL31.GL_MAX_UNIFORM_BUFFER_BINDINGS,
                GL31.GL_MAX_UNIFORM_BLOCK_SIZE,
                GL31.GL_MAX_COMBINED_UNIFORM_BLOCKS,
                GL31.GL_MAX_VERTEX_UNIFORM_BLOCKS,
                GL31.GL_MAX_FRAGMENT_UNIFORM_BLOCKS,
                GL31.GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT,
                GL32.GL_MAX_GEOMETRY_TEXTURE_IMAGE_UNITS,
                GL32.GL_MAX_GEOMETRY_UNIFORM_COMPONENTS,
                GL32.GL_MAX_GEOMETRY_OUTPUT_VERTICES,
                GL32.GL_MAX_GEOMETRY_TOTAL_OUTPUT_COMPONENTS,
                GL32.GL_MAX_COLOR_TEXTURE_SAMPLES,
                GL32.GL_MAX_DEPTH_TEXTURE_SAMPLES,
                GL32.GL_MAX_INTEGER_SAMPLES,
                GL33.GL_MAX_DUAL_SOURCE_DRAW_BUFFERS
        );

        // OpenGL 4.1～4.3
        register(map, Kind.CONTEXT_INT_1,
                GL41.GL_MAX_VIEWPORTS,
                GL43.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS,
                GL43.GL_MAX_SHADER_STORAGE_BLOCK_SIZE,
                GL43.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT,
                GL43.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS,
                GL43.GL_MAX_COMPUTE_SHARED_MEMORY_SIZE,
                GL43.GL_MAX_VERTEX_ATTRIB_BINDINGS,
                GL43.GL_MAX_LABEL_LENGTH
        );

        // 双值整型只读常量
        register(map, Kind.CONTEXT_INT_2,
                GL11.GL_MAX_VIEWPORT_DIMS
        );

        // 单值浮点只读常量
        register(map, Kind.CONTEXT_FLOAT_1,
                GL11.GL_POINT_SIZE_GRANULARITY,
                GL11.GL_LINE_WIDTH_GRANULARITY,
                GL14.GL_MAX_TEXTURE_LOD_BIAS,
                EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT
        );

        // 双值浮点只读范围常量
        register(map, Kind.CONTEXT_FLOAT_2,
                GL12.GL_ALIASED_POINT_SIZE_RANGE,
                GL12.GL_SMOOTH_POINT_SIZE_RANGE,
                GL12.GL_ALIASED_LINE_WIDTH_RANGE,
                GL12.GL_SMOOTH_LINE_WIDTH_RANGE
        );

        // 依赖当前 Draw FBO 附件格式的位深与采样数常量（按 drawFramebufferBinding 缓存，删 FBO 时清理）
        register(map, Kind.FRAMEBUFFER_INT_1,
                GL11.GL_RED_BITS,
                GL11.GL_GREEN_BITS,
                GL11.GL_BLUE_BITS,
                GL11.GL_ALPHA_BITS,
                GL11.GL_DEPTH_BITS,
                GL11.GL_STENCIL_BITS,
                GL11.GL_ACCUM_RED_BITS,
                GL11.GL_ACCUM_GREEN_BITS,
                GL11.GL_ACCUM_BLUE_BITS,
                GL11.GL_ACCUM_ALPHA_BITS,
                GL13.GL_SAMPLE_BUFFERS,
                GL13.GL_SAMPLES
        );

        return map;
    }

    private static void register(final Map<Integer, Kind> map, final Kind kind, final int... enums) {
        for (final int glEnum : enums) {
            map.put(glEnum, kind);
        }
    }
}
