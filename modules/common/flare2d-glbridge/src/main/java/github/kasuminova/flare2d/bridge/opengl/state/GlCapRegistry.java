package github.kasuminova.flare2d.bridge.opengl.state;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL43;

final class GlCapRegistry {

    static final class Entry {

        final int     bit;
        final int     glEnum;
        final boolean defaultEnabled;
        final int     pushAttribMask;
        final int     minGlVersion;

        Entry(final int bit, final int glEnum, final boolean defaultEnabled,
              final int pushAttribMask, final int minGlVersion) {
            this.bit = bit;
            this.glEnum = glEnum;
            this.defaultEnabled = defaultEnabled;
            this.pushAttribMask = pushAttribMask;
            this.minGlVersion = minGlVersion;
        }

    }

    static final Entry[] ENTRIES = buildEntries();
    static final int     COUNT   = ENTRIES.length;

    static final long ALL_VALID_MASK       = COUNT == 64 ? -1L : ((1L << COUNT) - 1L);
    static final long DEFAULT_ENABLED_MASK = computeDefaultEnabledMask();

    // sso-audit:ignore-field-alignment
    private static final long MASK_ENABLE_BIT         = computeMaskForAttribBit(GL11.GL_ENABLE_BIT);
    private static final long MASK_COLOR_BUFFER_BIT   = computeMaskForAttribBit(GL11.GL_COLOR_BUFFER_BIT);
    private static final long MASK_DEPTH_BUFFER_BIT   = computeMaskForAttribBit(GL11.GL_DEPTH_BUFFER_BIT);
    private static final long MASK_STENCIL_BUFFER_BIT = computeMaskForAttribBit(GL11.GL_STENCIL_BUFFER_BIT);
    private static final long MASK_SCISSOR_BIT        = computeMaskForAttribBit(GL11.GL_SCISSOR_BIT);
    private static final long MASK_POLYGON_BIT        = computeMaskForAttribBit(GL11.GL_POLYGON_BIT);
    private static final long MASK_LINE_BIT           = computeMaskForAttribBit(GL11.GL_LINE_BIT);
    private static final long MASK_POINT_BIT          = computeMaskForAttribBit(GL11.GL_POINT_BIT);
    private static final long MASK_LIGHTING_BIT       = computeMaskForAttribBit(GL11.GL_LIGHTING_BIT);
    private static final long MASK_FOG_BIT            = computeMaskForAttribBit(GL11.GL_FOG_BIT);
    private static final long MASK_TRANSFORM_BIT      = computeMaskForAttribBit(GL11.GL_TRANSFORM_BIT);
    private static final long MASK_MULTISAMPLE_BIT    = computeMaskForAttribBit(GL13.GL_MULTISAMPLE_BIT);

    static final long CAP_MASK_BLEND       = 1L << 0;
    static final long CAP_MASK_ALPHA_TEST  = 1L << 1;
    static final long CAP_MASK_FOG         = 1L << 6;
    static final long CAP_MASK_LIGHTING    = 1L << 7;
    static final long CAP_MASK_CLIP_PLANES = computeClipPlanesMask();

    static final int TEX_GEN_COUNT = 4;

    private static final Int2IntOpenHashMap ENUM_TO_BIT = buildLookupMap();

    private GlCapRegistry() {
    }

    /**
     * 返回 GL_TEXTURE_GEN_S/T/R/Q 的下标（0..3），其余枚举返回 -1。
     */
    static int texGenIndex(final int cap) {
        switch (cap) {
            case GL11.GL_TEXTURE_GEN_S :
                return 0;
            case GL11.GL_TEXTURE_GEN_T :
                return 1;
            case GL11.GL_TEXTURE_GEN_R :
                return 2;
            case GL11.GL_TEXTURE_GEN_Q :
                return 3;
            default :
                return -1;
        }
    }

    /**
     * 返回能力对应的位下标（0..COUNT-1）；未收录或按纹理单元独立的能力返回 -1。
     */
    static int bitIndexOf(final int cap) {
        // 战斗渲染与前置状态检查最高频的 8 个能力直接走 switch，避免热路径装箱查表。
        switch (cap) {
            case GL11.GL_BLEND :
                return 0;
            case GL11.GL_ALPHA_TEST :
                return 1;
            case GL11.GL_STENCIL_TEST :
                return 2;
            case GL11.GL_SCISSOR_TEST :
                return 3;
            case GL11.GL_DEPTH_TEST :
                return 4;
            case GL11.GL_CULL_FACE :
                return 5;
            case GL11.GL_FOG :
                return 6;
            case GL11.GL_LIGHTING :
                return 7;
            default :
                return ENUM_TO_BIT.get(cap);
        }
    }

    static int pushAttribMaskOfBit(final int bit) {
        return ENTRIES[bit].pushAttribMask;
    }

    /**
     * 计算 glPushAttrib(mask) 覆盖到的全部全局能力位掩码。
     */
    static long capMaskForPushAttrib(final int mask) {
        if ((mask & GL11.GL_ENABLE_BIT) != 0) {
            return MASK_ENABLE_BIT;
        }
        long bits = 0L;
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            bits |= MASK_COLOR_BUFFER_BIT;
        }
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0) {
            bits |= MASK_DEPTH_BUFFER_BIT;
        }
        if ((mask & GL11.GL_STENCIL_BUFFER_BIT) != 0) {
            bits |= MASK_STENCIL_BUFFER_BIT;
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0) {
            bits |= MASK_SCISSOR_BIT;
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            bits |= MASK_POLYGON_BIT;
        }
        if ((mask & GL11.GL_LINE_BIT) != 0) {
            bits |= MASK_LINE_BIT;
        }
        if ((mask & GL11.GL_POINT_BIT) != 0) {
            bits |= MASK_POINT_BIT;
        }
        if ((mask & GL11.GL_LIGHTING_BIT) != 0) {
            bits |= MASK_LIGHTING_BIT;
        }
        if ((mask & GL11.GL_FOG_BIT) != 0) {
            bits |= MASK_FOG_BIT;
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0) {
            bits |= MASK_TRANSFORM_BIT;
        }
        if ((mask & GL13.GL_MULTISAMPLE_BIT) != 0) {
            bits |= MASK_MULTISAMPLE_BIT;
        }
        return bits;
    }

    private static Entry[] buildEntries() {
        int b = 0;
        final Entry[] entries = {
                // 高频核心能力（下标 0..7 与 bitIndexOf 快速分支严格对齐）
                new Entry(b++, GL11.GL_BLEND, false, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_ALPHA_TEST, false, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_STENCIL_TEST, false, GL11.GL_STENCIL_BUFFER_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_SCISSOR_TEST, false, GL11.GL_SCISSOR_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_DEPTH_TEST, false, GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_CULL_FACE, false, GL11.GL_POLYGON_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_FOG, false, GL11.GL_FOG_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHTING, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),

                // OpenGL 1.1 颜色、光栅化与材质
                new Entry(b++, GL11.GL_DITHER, true, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_COLOR_LOGIC_OP, false, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_INDEX_LOGIC_OP, false, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_COLOR_MATERIAL, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LINE_SMOOTH, false, GL11.GL_LINE_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LINE_STIPPLE, false, GL11.GL_LINE_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_POINT_SMOOTH, false, GL11.GL_POINT_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_POLYGON_SMOOTH, false, GL11.GL_POLYGON_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_POLYGON_STIPPLE, false, GL11.GL_POLYGON_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_POLYGON_OFFSET_FILL, false, GL11.GL_POLYGON_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_POLYGON_OFFSET_LINE, false, GL11.GL_POLYGON_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_POLYGON_OFFSET_POINT, false, GL11.GL_POLYGON_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_NORMALIZE, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL12.GL_RESCALE_NORMAL, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 12),

                // OpenGL 1.1 光源 0..7 与裁剪面 0..5
                new Entry(b++, GL11.GL_LIGHT0, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHT1, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHT2, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHT3, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHT4, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHT5, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHT6, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_LIGHT7, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_CLIP_PLANE0, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_CLIP_PLANE1, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_CLIP_PLANE2, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_CLIP_PLANE3, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_CLIP_PLANE4, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 11),
                new Entry(b++, GL11.GL_CLIP_PLANE5, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 11),

                // OpenGL 1.3～2.0 多重采样与着色器管线能力
                new Entry(b++, GL13.GL_MULTISAMPLE, true, GL13.GL_MULTISAMPLE_BIT | GL11.GL_ENABLE_BIT, 13),
                new Entry(b++, GL13.GL_SAMPLE_ALPHA_TO_COVERAGE, false, GL13.GL_MULTISAMPLE_BIT | GL11.GL_ENABLE_BIT, 13),
                new Entry(b++, GL13.GL_SAMPLE_ALPHA_TO_ONE, false, GL13.GL_MULTISAMPLE_BIT | GL11.GL_ENABLE_BIT, 13),
                new Entry(b++, GL13.GL_SAMPLE_COVERAGE, false, GL13.GL_MULTISAMPLE_BIT | GL11.GL_ENABLE_BIT, 13),
                new Entry(b++, GL20.GL_POINT_SPRITE, false, GL11.GL_POINT_BIT | GL11.GL_ENABLE_BIT, 20),
                new Entry(b++, GL20.GL_VERTEX_PROGRAM_POINT_SIZE, false, GL11.GL_ENABLE_BIT, 20),
                new Entry(b++, GL20.GL_VERTEX_PROGRAM_TWO_SIDE, false, GL11.GL_LIGHTING_BIT | GL11.GL_ENABLE_BIT, 20),

                // OpenGL 3.0～4.3 现代核心能力（GL 3.0+ 新增且不归属兼容属性组的能力 pushAttribMask 为 0）
                new Entry(b++, GL30.GL_RASTERIZER_DISCARD, false, 0, 30),
                new Entry(b++, GL30.GL_FRAMEBUFFER_SRGB, false, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT, 30),
                new Entry(b++, GL31.GL_PRIMITIVE_RESTART, false, 0, 31),
                new Entry(b++, GL32.GL_DEPTH_CLAMP, false, GL11.GL_TRANSFORM_BIT | GL11.GL_ENABLE_BIT, 32),
                new Entry(b++, GL32.GL_TEXTURE_CUBE_MAP_SEAMLESS, false, 0, 32),
                new Entry(b++, GL32.GL_SAMPLE_MASK, false, GL13.GL_MULTISAMPLE_BIT | GL11.GL_ENABLE_BIT, 32),
                new Entry(b++, GL40.GL_SAMPLE_SHADING, false, GL13.GL_MULTISAMPLE_BIT | GL11.GL_ENABLE_BIT, 40),
                new Entry(b++, GL43.GL_PRIMITIVE_RESTART_FIXED_INDEX, false, 0, 43),
                new Entry(b++, GL43.GL_DEBUG_OUTPUT, false, 0, 43),
                new Entry(b++, GL43.GL_DEBUG_OUTPUT_SYNCHRONOUS, false, 0, 43),
        };
        if (entries.length > Long.SIZE) {
            throw new IllegalStateException("GlCapRegistry 容量超出 64 位上限: " + entries.length);
        }
        return entries;
    }

    private static long computeDefaultEnabledMask() {
        long mask = 0L;
        for (final Entry entry : ENTRIES) {
            if (entry.defaultEnabled) {
                mask |= (1L << entry.bit);
            }
        }
        return mask;
    }

    private static long computeMaskForAttribBit(final int attribBit) {
        long mask = 0L;
        for (final Entry entry : ENTRIES) {
            if ((entry.pushAttribMask & attribBit) != 0) {
                mask |= (1L << entry.bit);
            }
        }
        return mask;
    }

    private static long computeClipPlanesMask() {
        long mask = 0L;
        for (final Entry entry : ENTRIES) {
            if (entry.glEnum >= GL11.GL_CLIP_PLANE0 && entry.glEnum <= GL11.GL_CLIP_PLANE5) {
                mask |= (1L << entry.bit);
            }
        }
        return mask;
    }

    private static Int2IntOpenHashMap buildLookupMap() {
        final Int2IntOpenHashMap map = new Int2IntOpenHashMap(ENTRIES.length * 2);
        map.defaultReturnValue(-1);
        for (final Entry entry : ENTRIES) {
            final int prev = map.put(entry.glEnum, entry.bit);
            if (prev != -1) {
                throw new IllegalStateException("GlCapRegistry 存在重复 GL 枚举: 0x" + Integer.toHexString(entry.glEnum));
            }
        }
        return map;
    }

}
