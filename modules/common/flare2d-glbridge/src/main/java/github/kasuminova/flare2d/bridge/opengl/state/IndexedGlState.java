package github.kasuminova.flare2d.bridge.opengl.state;

import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;

/**
 * 索引化 OpenGL 状态子表，由 {@link SimulatedGlState} 持有并在主录制线程独占访问。
 */
final class IndexedGlState {

    static final int MAX_INDEXED_BUFFER_BINDINGS = 128;

    static final int MAX_IMAGE_UNITS  = 16;
    static final int MAX_DRAW_BUFFERS = 16;
    static final int MAX_VIEWPORTS    = 16;

    private static final int ALL_IMAGE_UNITS_MASK  = (1 << MAX_IMAGE_UNITS) - 1;
    private static final int ALL_DRAW_BUFFERS_MASK = (1 << MAX_DRAW_BUFFERS) - 1;
    private static final int ALL_VIEWPORTS_MASK    = (1 << MAX_VIEWPORTS) - 1;

    // sso-audit:ignore-field-alignment
    private static final int BUF_UNIFORM            = 0;
    private static final int BUF_SHADER_STORAGE     = 1;
    private static final int BUF_TRANSFORM_FEEDBACK = 2;
    private static final int BUF_ATOMIC_COUNTER     = 3;
    private static final int BUF_TARGET_COUNT       = 4;

    private static final int BLEND_SRC_RGB_VALID   = 1 << 0;
    private static final int BLEND_DST_RGB_VALID   = 1 << 1;
    private static final int BLEND_SRC_ALPHA_VALID = 1 << 2;
    private static final int BLEND_DST_ALPHA_VALID = 1 << 3;
    private static final int BLEND_FUNC_ALL_VALID  = 0xF;

    private static final int BLEND_EQ_RGB_VALID   = 1 << 0;
    private static final int BLEND_EQ_ALPHA_VALID = 1 << 1;
    private static final int BLEND_EQ_ALL_VALID   = 0x3;

    private static final class BufferBindingTable {

        final int[]  buffers        = new int[MAX_INDEXED_BUFFER_BINDINGS];
        final long[] starts         = new long[MAX_INDEXED_BUFFER_BINDINGS];
        final long[] sizes          = new long[MAX_INDEXED_BUFFER_BINDINGS];
        long         bindingValidLo = -1L;
        long         bindingValidHi = -1L;
        long         startValidLo   = -1L;
        long         startValidHi   = -1L;
        long         sizeValidLo    = -1L;
        long         sizeValidHi    = -1L;

        void reset() {
            Arrays.fill(buffers, 0);
            Arrays.fill(starts, 0L);
            Arrays.fill(sizes, 0L);
            bindingValidLo = -1L;
            bindingValidHi = -1L;
            startValidLo = -1L;
            startValidHi = -1L;
            sizeValidLo = -1L;
            sizeValidHi = -1L;
        }

        void invalidateAll() {
            bindingValidLo = 0L;
            bindingValidHi = 0L;
            startValidLo = 0L;
            startValidHi = 0L;
            sizeValidLo = 0L;
            sizeValidHi = 0L;
        }

        void setBase(final int index, final int buffer) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS) {
                return;
            }
            buffers[index] = buffer;
            starts[index] = 0L;
            sizes[index] = 0L;
            setBindingValid(index, true);
            setStartValid(index, true);
            setSizeValid(index, true);
        }

        void setRange(final int index, final int buffer, final long offset, final long size) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS) {
                return;
            }
            if (buffer == 0) {
                setBase(index, 0);
                return;
            }
            if (offset < 0L || size <= 0L) {
                invalidateSlot(index);
                return;
            }
            buffers[index] = buffer;
            starts[index] = offset;
            sizes[index] = size;
            setBindingValid(index, true);
            setStartValid(index, true);
            setSizeValid(index, true);
        }

        void setOffset(final int index, final int buffer, final long offset) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS) {
                return;
            }
            if (buffer == 0) {
                setBase(index, 0);
                return;
            }
            if (offset < 0L) {
                invalidateSlot(index);
                return;
            }
            buffers[index] = buffer;
            starts[index] = offset;
            setBindingValid(index, true);
            setStartValid(index, true);
            setSizeValid(index, false);
        }

        void invalidateSlot(final int index) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS) {
                return;
            }
            setBindingValid(index, false);
            setStartValid(index, false);
            setSizeValid(index, false);
        }

        void onDeleteBuffer(final int buffer) {
            for (int i = 0; i < MAX_INDEXED_BUFFER_BINDINGS; i++) {
                if (isBindingValid(i) && buffers[i] == buffer) {
                    buffers[i] = 0;
                    starts[i] = 0L;
                    sizes[i] = 0L;
                    setStartValid(i, true);
                    setSizeValid(i, true);
                }
            }
        }

        @Nullable
        Integer getBinding(final int index) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS || !isBindingValid(index)) {
                return null;
            }
            return buffers[index];
        }

        @Nullable
        Long getStart(final int index) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS || !isStartValid(index)) {
                return null;
            }
            return starts[index];
        }

        @Nullable
        Long getSize(final int index) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS || !isSizeValid(index)) {
                return null;
            }
            return sizes[index];
        }

        void adoptBinding(final int index, final int value) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS) {
                return;
            }
            buffers[index] = value;
            setBindingValid(index, true);
        }

        void adoptStart(final int index, final long value) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS) {
                return;
            }
            starts[index] = value;
            setStartValid(index, true);
        }

        void adoptSize(final int index, final long value) {
            if (index < 0 || index >= MAX_INDEXED_BUFFER_BINDINGS) {
                return;
            }
            sizes[index] = value;
            setSizeValid(index, true);
        }

        private boolean isBindingValid(final int index) {
            return index < 64 ? (bindingValidLo & (1L << index)) != 0L : (bindingValidHi & (1L << (index - 64))) != 0L;
        }

        private boolean isStartValid(final int index) {
            return index < 64 ? (startValidLo & (1L << index)) != 0L : (startValidHi & (1L << (index - 64))) != 0L;
        }

        private boolean isSizeValid(final int index) {
            return index < 64 ? (sizeValidLo & (1L << index)) != 0L : (sizeValidHi & (1L << (index - 64))) != 0L;
        }

        private void setBindingValid(final int index, final boolean valid) {
            if (index < 64) {
                final long bit = 1L << index;
                bindingValidLo = valid ? (bindingValidLo | bit) : (bindingValidLo & ~bit);
            } else {
                final long bit = 1L << (index - 64);
                bindingValidHi = valid ? (bindingValidHi | bit) : (bindingValidHi & ~bit);
            }
        }

        private void setStartValid(final int index, final boolean valid) {
            if (index < 64) {
                final long bit = 1L << index;
                startValidLo = valid ? (startValidLo | bit) : (startValidLo & ~bit);
            } else {
                final long bit = 1L << (index - 64);
                startValidHi = valid ? (startValidHi | bit) : (startValidHi & ~bit);
            }
        }

        private void setSizeValid(final int index, final boolean valid) {
            if (index < 64) {
                final long bit = 1L << index;
                sizeValidLo = valid ? (sizeValidLo | bit) : (sizeValidLo & ~bit);
            } else {
                final long bit = 1L << (index - 64);
                sizeValidHi = valid ? (sizeValidHi | bit) : (sizeValidHi & ~bit);
            }
        }

    }

    static final class AttribSnap {

        int         blendEnabledMask;
        int         blendValidMask;
        final int[] colorMaskBits      = new int[MAX_DRAW_BUFFERS];
        int         colorMaskValidMask;
        final int[] blendSrcRgb        = new int[MAX_DRAW_BUFFERS];
        final int[] blendDstRgb        = new int[MAX_DRAW_BUFFERS];
        final int[] blendSrcAlpha      = new int[MAX_DRAW_BUFFERS];
        final int[] blendDstAlpha      = new int[MAX_DRAW_BUFFERS];
        final int[] blendFuncValidMask = new int[MAX_DRAW_BUFFERS];
        final int[] blendEqRgb         = new int[MAX_DRAW_BUFFERS];
        final int[] blendEqAlpha       = new int[MAX_DRAW_BUFFERS];
        final int[] blendEqValidMask   = new int[MAX_DRAW_BUFFERS];

        int         scissorEnabledMask;
        int         scissorValidMask;
        final int[] scissorBoxes = new int[MAX_VIEWPORTS * 4];
        int         scissorBoxValidMask;

        final float[] viewports = new float[MAX_VIEWPORTS * 4];
        int           viewportValidMask;

        final double[] depthRangeNear = new double[MAX_VIEWPORTS];
        final double[] depthRangeFar  = new double[MAX_VIEWPORTS];

        int depthRangeValidMask;

    }

    private final BufferBindingTable[] bufferTables = createBufferTables();

    private final int[] imageNames   = new int[MAX_IMAGE_UNITS];
    private final int[] imageLevels  = new int[MAX_IMAGE_UNITS];
    private int         imageLayeredMask;
    private final int[] imageLayers  = new int[MAX_IMAGE_UNITS];
    private final int[] imageAccess  = new int[MAX_IMAGE_UNITS];
    private final int[] imageFormats = new int[MAX_IMAGE_UNITS];

    private int imageValidMask        = ALL_IMAGE_UNITS_MASK;
    private int imageLayeredValidMask = ALL_IMAGE_UNITS_MASK;
    private int imageFormatValidMask  = ALL_IMAGE_UNITS_MASK;

    private int         blendEnabledMask;
    private int         blendValidMask     = ALL_DRAW_BUFFERS_MASK;
    private final int[] colorMaskBits      = new int[MAX_DRAW_BUFFERS];
    private int         colorMaskValidMask = ALL_DRAW_BUFFERS_MASK;
    private final int[] blendSrcRgb        = new int[MAX_DRAW_BUFFERS];
    private final int[] blendDstRgb        = new int[MAX_DRAW_BUFFERS];
    private final int[] blendSrcAlpha      = new int[MAX_DRAW_BUFFERS];
    private final int[] blendDstAlpha      = new int[MAX_DRAW_BUFFERS];
    private final int[] blendFuncValidMask = new int[MAX_DRAW_BUFFERS];
    /**
     * 所有 draw buffer 的 blend 因子均等于同一组值且与缓存值一致时为 true，避免频繁广播整表填充。
     */
    private boolean     blendFuncUniform;
    private int         uniformBlendSrcRgb;
    private int         uniformBlendDstRgb;
    private int         uniformBlendSrcAlpha;
    private int         uniformBlendDstAlpha;

    private final int[] blendEqRgb       = new int[MAX_DRAW_BUFFERS];
    private final int[] blendEqAlpha     = new int[MAX_DRAW_BUFFERS];
    private final int[] blendEqValidMask = new int[MAX_DRAW_BUFFERS];

    private int         scissorEnabledMask;
    private int         scissorValidMask = ALL_VIEWPORTS_MASK;
    private final int[] scissorBoxes     = new int[MAX_VIEWPORTS * 4];
    private int         scissorBoxValidMask;

    private final float[] viewports = new float[MAX_VIEWPORTS * 4];
    private int           viewportValidMask;

    private final double[] depthRangeNear = new double[MAX_VIEWPORTS];
    private final double[] depthRangeFar  = new double[MAX_VIEWPORTS];

    private int depthRangeValidMask = ALL_VIEWPORTS_MASK;

    IndexedGlState() {
        reset();
    }

    private static BufferBindingTable[] createBufferTables() {
        final BufferBindingTable[] tables = new BufferBindingTable[BUF_TARGET_COUNT];
        for (int i = 0; i < tables.length; i++) {
            tables[i] = new BufferBindingTable();
        }
        return tables;
    }

    void reset() {
        for (final BufferBindingTable table : bufferTables) {
            table.reset();
        }
        Arrays.fill(imageNames, 0);
        Arrays.fill(imageLevels, 0);
        imageLayeredMask = 0;
        Arrays.fill(imageLayers, 0);
        Arrays.fill(imageAccess, GL15.GL_READ_ONLY);
        Arrays.fill(imageFormats, GL30.GL_R8);
        imageValidMask = ALL_IMAGE_UNITS_MASK;
        imageLayeredValidMask = ALL_IMAGE_UNITS_MASK;
        imageFormatValidMask = ALL_IMAGE_UNITS_MASK;

        blendEnabledMask = 0;
        blendValidMask = ALL_DRAW_BUFFERS_MASK;
        Arrays.fill(colorMaskBits, 0xF);
        colorMaskValidMask = ALL_DRAW_BUFFERS_MASK;
        Arrays.fill(blendSrcRgb, GL11.GL_ONE);
        Arrays.fill(blendDstRgb, GL11.GL_ZERO);
        Arrays.fill(blendSrcAlpha, GL11.GL_ONE);
        Arrays.fill(blendDstAlpha, GL11.GL_ZERO);
        Arrays.fill(blendFuncValidMask, BLEND_FUNC_ALL_VALID);
        blendFuncUniform = true;
        uniformBlendSrcRgb = GL11.GL_ONE;
        uniformBlendDstRgb = GL11.GL_ZERO;
        uniformBlendSrcAlpha = GL11.GL_ONE;
        uniformBlendDstAlpha = GL11.GL_ZERO;
        Arrays.fill(blendEqRgb, GL14.GL_FUNC_ADD);
        Arrays.fill(blendEqAlpha, GL14.GL_FUNC_ADD);
        Arrays.fill(blendEqValidMask, BLEND_EQ_ALL_VALID);

        scissorEnabledMask = 0;
        scissorValidMask = ALL_VIEWPORTS_MASK;
        Arrays.fill(viewports, 0.0f);
        viewportValidMask = 0;
        Arrays.fill(scissorBoxes, 0);
        scissorBoxValidMask = 0;
        Arrays.fill(depthRangeNear, 0.0);
        Arrays.fill(depthRangeFar, 1.0);
        depthRangeValidMask = ALL_VIEWPORTS_MASK;
    }

    void invalidateAfterSnapshot(final GlStateSnapshot snapshot) {
        for (final BufferBindingTable table : bufferTables) {
            table.invalidateAll();
        }
        imageValidMask = 0;
        imageLayeredValidMask = 0;
        imageFormatValidMask = 0;

        // 快照采集了槽位 0 的状态，其余索引槽置为无效等待按需回填。
        final boolean blend0Valid = (snapshot.capValidBits & GlCapRegistry.CAP_MASK_BLEND) != 0L;
        blendEnabledMask = (blend0Valid && (snapshot.capEnabledBits & GlCapRegistry.CAP_MASK_BLEND) != 0L) ? 1 : 0;
        blendValidMask = blend0Valid ? 1 : 0;

        colorMaskBits[0] = snapshot.colorMaskBits;
        colorMaskValidMask = 1;

        Arrays.fill(blendFuncValidMask, 0);
        blendSrcRgb[0] = snapshot.blendSrcRgb;
        blendDstRgb[0] = snapshot.blendDstRgb;
        blendSrcAlpha[0] = snapshot.blendSrcAlpha;
        blendDstAlpha[0] = snapshot.blendDstAlpha;
        blendFuncValidMask[0] = BLEND_FUNC_ALL_VALID;
        blendFuncUniform = false;

        Arrays.fill(blendEqValidMask, 0);
        blendEqRgb[0] = snapshot.blendEquationRgb;
        blendEqAlpha[0] = snapshot.blendEquationAlpha;
        blendEqValidMask[0] = BLEND_EQ_ALL_VALID;

        final int scissorBitIdx = GlCapRegistry.bitIndexOf(GL11.GL_SCISSOR_TEST);
        final long scissorCapBit = 1L << scissorBitIdx;
        final boolean scissor0Valid = (snapshot.capValidBits & scissorCapBit) != 0L;
        scissorEnabledMask = (scissor0Valid && (snapshot.capEnabledBits & scissorCapBit) != 0L) ? 1 : 0;
        scissorValidMask = scissor0Valid ? 1 : 0;

        viewports[0] = snapshot.viewport[0];
        viewports[1] = snapshot.viewport[1];
        viewports[2] = snapshot.viewport[2];
        viewports[3] = snapshot.viewport[3];
        viewportValidMask = 1;

        scissorBoxes[0] = snapshot.scissorBox[0];
        scissorBoxes[1] = snapshot.scissorBox[1];
        scissorBoxes[2] = snapshot.scissorBox[2];
        scissorBoxes[3] = snapshot.scissorBox[3];
        scissorBoxValidMask = 1;

        depthRangeNear[0] = snapshot.depthRangeNear;
        depthRangeFar[0] = snapshot.depthRangeFar;
        depthRangeValidMask = 1;
    }

    void onBindBufferBase(final int target, final int index, final int buffer) {
        final int slot = bufferTargetSlot(target);
        if (slot >= 0) {
            bufferTables[slot].setBase(index, buffer);
        }
    }

    void onBindBufferRange(final int target, final int index, final int buffer,
                           final long offset, final long size) {
        final int slot = bufferTargetSlot(target);
        if (slot >= 0) {
            bufferTables[slot].setRange(index, buffer, offset, size);
        }
    }

    void onBindBufferOffset(final int target, final int index, final int buffer, final long offset) {
        final int slot = bufferTargetSlot(target);
        if (slot >= 0) {
            bufferTables[slot].setOffset(index, buffer, offset);
        }
    }

    void onBindBuffersBase(final int target, final int first, final int count, final @Nullable IntBuffer buffers) {
        final int slot = bufferTargetSlot(target);
        if (slot < 0 || first < 0 || count <= 0) {
            return;
        }
        final BufferBindingTable table = bufferTables[slot];
        if (buffers == null) {
            for (int i = 0; i < count; i++) {
                table.setBase(first + i, 0);
            }
            return;
        }
        final int base = buffers.position();
        final int avail = buffers.remaining();
        for (int i = 0; i < count; i++) {
            if (i < avail) {
                table.setBase(first + i, buffers.get(base + i));
            } else {
                table.invalidateSlot(first + i);
            }
        }
    }

    void onBindBuffersRange(final int target, final int first, final int count,
                            final int @Nullable [] buffers, final long @Nullable [] offsets, final long @Nullable [] sizes) {
        final int slot = bufferTargetSlot(target);
        if (slot < 0 || first < 0 || count <= 0) {
            return;
        }
        final BufferBindingTable table = bufferTables[slot];
        if (buffers == null) {
            for (int i = 0; i < count; i++) {
                table.setBase(first + i, 0);
            }
            return;
        }
        for (int i = 0; i < count; i++) {
            if (i < buffers.length && offsets != null && i < offsets.length && sizes != null && i < sizes.length) {
                table.setRange(first + i, buffers[i], offsets[i], sizes[i]);
            } else {
                table.invalidateSlot(first + i);
            }
        }
    }

    void onDeleteBuffer(final int buffer) {
        if (buffer <= 0) {
            return;
        }
        for (final BufferBindingTable table : bufferTables) {
            table.onDeleteBuffer(buffer);
        }
    }

    void onBindImageTexture(final int unit, final int texture, final int level, final boolean layered,
                            final int layer, final int access, final int format) {
        if (unit < 0 || unit >= MAX_IMAGE_UNITS) {
            return;
        }
        final int bit = 1 << unit;
        if (texture == 0) {
            imageNames[unit] = 0;
            imageLevels[unit] = 0;
            imageLayeredMask &= ~bit;
            imageLayers[unit] = 0;
            imageAccess[unit] = GL15.GL_READ_ONLY;
            imageFormats[unit] = GL30.GL_R8;
        } else {
            imageNames[unit] = texture;
            imageLevels[unit] = level;
            if (layered) {
                imageLayeredMask |= bit;
            } else {
                imageLayeredMask &= ~bit;
            }
            imageLayers[unit] = layer;
            imageAccess[unit] = access;
            imageFormats[unit] = format;
        }
        imageValidMask |= bit;
        imageLayeredValidMask |= bit;
        imageFormatValidMask |= bit;
    }

    void onBindImageTextures(final int first, final int count, final @Nullable IntBuffer textures,
                             final java.util.function.IntUnaryOperator knownInternalFormatLookup,
                             final java.util.function.IntUnaryOperator knownLayeredLookup) {
        if (first < 0 || count <= 0) {
            return;
        }
        final int base = textures != null ? textures.position() : 0;
        final int avail = textures != null ? textures.remaining() : 0;
        for (int i = 0; i < count; i++) {
            final int unit = first + i;
            if (unit < 0 || unit >= MAX_IMAGE_UNITS) {
                continue;
            }
            final int bit = 1 << unit;
            if (textures == null) {
                onBindImageTexture(unit, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R8);
            } else if (i < avail) {
                final int tex = textures.get(base + i);
                if (tex == 0) {
                    onBindImageTexture(unit, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R8);
                } else {
                    imageNames[unit] = tex;
                    imageLevels[unit] = 0;
                    imageLayers[unit] = 0;
                    imageAccess[unit] = GL15.GL_READ_WRITE;
                    imageValidMask |= bit;
                    final int layeredState = knownLayeredLookup.applyAsInt(tex);
                    if (layeredState > 0) {
                        imageLayeredMask |= bit;
                        imageLayeredValidMask |= bit;
                    } else if (layeredState == 0) {
                        imageLayeredMask &= ~bit;
                        imageLayeredValidMask |= bit;
                    } else {
                        imageLayeredValidMask &= ~bit;
                    }
                    final int fmt = knownInternalFormatLookup.applyAsInt(tex);
                    if (fmt != 0) {
                        imageFormats[unit] = fmt;
                        imageFormatValidMask |= bit;
                    } else {
                        imageFormatValidMask &= ~bit;
                    }
                }
            } else {
                imageValidMask &= ~bit;
                imageLayeredValidMask &= ~bit;
                imageFormatValidMask &= ~bit;
            }
        }
    }

    void onDeleteTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        for (int unit = 0; unit < MAX_IMAGE_UNITS; unit++) {
            final int bit = 1 << unit;
            if ((imageValidMask & bit) != 0 && imageNames[unit] == texture) {
                onBindImageTexture(unit, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R8);
            }
        }
    }

    void onBroadcastBlendEnabled(final boolean enabled) {
        blendEnabledMask = enabled ? ALL_DRAW_BUFFERS_MASK : 0;
        blendValidMask = ALL_DRAW_BUFFERS_MASK;
    }

    void onEnableDisableBlendIndexed(final int index, final boolean enabled) {
        if (index < 0 || index >= MAX_DRAW_BUFFERS) {
            return;
        }
        final int bit = 1 << index;
        blendEnabledMask = enabled ? (blendEnabledMask | bit) : (blendEnabledMask & ~bit);
        blendValidMask |= bit;
    }

    void invalidateBlendEnabledAll() {
        blendValidMask = 0;
    }

    void onBroadcastScissorEnabled(final boolean enabled) {
        scissorEnabledMask = enabled ? ALL_VIEWPORTS_MASK : 0;
        scissorValidMask = ALL_VIEWPORTS_MASK;
    }

    void onEnableDisableScissorIndexed(final int index, final boolean enabled) {
        if (index < 0 || index >= MAX_VIEWPORTS) {
            return;
        }
        final int bit = 1 << index;
        scissorEnabledMask = enabled ? (scissorEnabledMask | bit) : (scissorEnabledMask & ~bit);
        scissorValidMask |= bit;
    }

    void invalidateScissorEnabledAll() {
        scissorValidMask = 0;
    }

    void onBroadcastColorMask(final int maskBits) {
        Arrays.fill(colorMaskBits, maskBits);
        colorMaskValidMask = ALL_DRAW_BUFFERS_MASK;
    }

    void onColorMaskIndexed(final int index, final int maskBits) {
        if (index < 0 || index >= MAX_DRAW_BUFFERS) {
            return;
        }
        colorMaskBits[index] = maskBits;
        colorMaskValidMask |= (1 << index);
    }

    void invalidateColorMaskAll() {
        colorMaskValidMask = 0;
    }

    void onBroadcastBlendFunc(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        if (blendFuncUniform
                && uniformBlendSrcRgb == srcRgb && uniformBlendDstRgb == dstRgb
                && uniformBlendSrcAlpha == srcAlpha && uniformBlendDstAlpha == dstAlpha) {
            return;
        }
        Arrays.fill(blendSrcRgb, srcRgb);
        Arrays.fill(blendDstRgb, dstRgb);
        Arrays.fill(blendSrcAlpha, srcAlpha);
        Arrays.fill(blendDstAlpha, dstAlpha);
        Arrays.fill(blendFuncValidMask, BLEND_FUNC_ALL_VALID);
        blendFuncUniform = true;
        uniformBlendSrcRgb = srcRgb;
        uniformBlendDstRgb = dstRgb;
        uniformBlendSrcAlpha = srcAlpha;
        uniformBlendDstAlpha = dstAlpha;
    }

    void onBlendFuncIndexed(final int index, final int srcRgb, final int dstRgb,
                            final int srcAlpha, final int dstAlpha) {
        if (index < 0 || index >= MAX_DRAW_BUFFERS) {
            return;
        }
        blendSrcRgb[index] = srcRgb;
        blendDstRgb[index] = dstRgb;
        blendSrcAlpha[index] = srcAlpha;
        blendDstAlpha[index] = dstAlpha;
        blendFuncValidMask[index] = BLEND_FUNC_ALL_VALID;
        blendFuncUniform = false;
    }

    void invalidateBlendFuncAll() {
        Arrays.fill(blendFuncValidMask, 0);
        blendFuncUniform = false;
    }

    void onBroadcastBlendEquation(final int modeRgb, final int modeAlpha) {
        Arrays.fill(blendEqRgb, modeRgb);
        Arrays.fill(blendEqAlpha, modeAlpha);
        Arrays.fill(blendEqValidMask, BLEND_EQ_ALL_VALID);
    }

    void onBlendEquationIndexed(final int index, final int modeRgb, final int modeAlpha) {
        if (index < 0 || index >= MAX_DRAW_BUFFERS) {
            return;
        }
        blendEqRgb[index] = modeRgb;
        blendEqAlpha[index] = modeAlpha;
        blendEqValidMask[index] = BLEND_EQ_ALL_VALID;
    }

    void invalidateBlendEquationAll() {
        Arrays.fill(blendEqValidMask, 0);
    }

    void onBroadcastViewport(final int x, final int y, final int width, final int height) {
        for (int i = 0; i < MAX_VIEWPORTS; i++) {
            final int off = i * 4;
            viewports[off] = x;
            viewports[off + 1] = y;
            viewports[off + 2] = width;
            viewports[off + 3] = height;
        }
        viewportValidMask = ALL_VIEWPORTS_MASK;
    }

    void onViewportIndexed(final int index, final float x, final float y, final float width, final float height) {
        if (index < 0 || index >= MAX_VIEWPORTS) {
            return;
        }
        final int off = index * 4;
        viewports[off] = x;
        viewports[off + 1] = y;
        viewports[off + 2] = width;
        viewports[off + 3] = height;
        viewportValidMask |= (1 << index);
    }

    void invalidateViewportsAll() {
        viewportValidMask = 0;
    }

    void onBroadcastScissorBox(final int x, final int y, final int width, final int height) {
        for (int i = 0; i < MAX_VIEWPORTS; i++) {
            final int off = i * 4;
            scissorBoxes[off] = x;
            scissorBoxes[off + 1] = y;
            scissorBoxes[off + 2] = width;
            scissorBoxes[off + 3] = height;
        }
        scissorBoxValidMask = ALL_VIEWPORTS_MASK;
    }

    void onScissorBoxIndexed(final int index, final int x, final int y, final int width, final int height) {
        if (index < 0 || index >= MAX_VIEWPORTS) {
            return;
        }
        final int off = index * 4;
        scissorBoxes[off] = x;
        scissorBoxes[off + 1] = y;
        scissorBoxes[off + 2] = width;
        scissorBoxes[off + 3] = height;
        scissorBoxValidMask |= (1 << index);
    }

    void invalidateScissorBoxesAll() {
        scissorBoxValidMask = 0;
    }

    void onBroadcastDepthRange(final double near, final double far) {
        Arrays.fill(depthRangeNear, near);
        Arrays.fill(depthRangeFar, far);
        depthRangeValidMask = ALL_VIEWPORTS_MASK;
    }

    void onDepthRangeIndexed(final int index, final double near, final double far) {
        if (index < 0 || index >= MAX_VIEWPORTS) {
            return;
        }
        depthRangeNear[index] = near;
        depthRangeFar[index] = far;
        depthRangeValidMask |= (1 << index);
    }

    void invalidateDepthRangesAll() {
        depthRangeValidMask = 0;
    }

    void pushAttrib(final AttribSnap snap, final int mask) {
        if ((mask & GL11.GL_VIEWPORT_BIT) != 0) {
            snap.viewportValidMask = viewportValidMask;
            if (viewportValidMask != 0) {
                System.arraycopy(viewports, 0, snap.viewports, 0, viewports.length);
            }
            snap.depthRangeValidMask = depthRangeValidMask;
            if (depthRangeValidMask != 0) {
                System.arraycopy(depthRangeNear, 0, snap.depthRangeNear, 0, MAX_VIEWPORTS);
                System.arraycopy(depthRangeFar, 0, snap.depthRangeFar, 0, MAX_VIEWPORTS);
            }
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0) {
            snap.scissorBoxValidMask = scissorBoxValidMask;
            if (scissorBoxValidMask != 0) {
                System.arraycopy(scissorBoxes, 0, snap.scissorBoxes, 0, scissorBoxes.length);
            }
        }
        if ((mask & (GL11.GL_SCISSOR_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            snap.scissorEnabledMask = scissorEnabledMask;
            snap.scissorValidMask = scissorValidMask;
        }
        if ((mask & (GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            snap.blendEnabledMask = blendEnabledMask;
            snap.blendValidMask = blendValidMask;
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            snap.colorMaskValidMask = colorMaskValidMask;
            System.arraycopy(colorMaskBits, 0, snap.colorMaskBits, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendSrcRgb, 0, snap.blendSrcRgb, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendDstRgb, 0, snap.blendDstRgb, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendSrcAlpha, 0, snap.blendSrcAlpha, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendDstAlpha, 0, snap.blendDstAlpha, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendFuncValidMask, 0, snap.blendFuncValidMask, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendEqRgb, 0, snap.blendEqRgb, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendEqAlpha, 0, snap.blendEqAlpha, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(blendEqValidMask, 0, snap.blendEqValidMask, 0, MAX_DRAW_BUFFERS);
        }
    }

    void popAttrib(final AttribSnap snap, final int mask) {
        if ((mask & GL11.GL_VIEWPORT_BIT) != 0) {
            viewportValidMask = snap.viewportValidMask;
            if (viewportValidMask != 0) {
                System.arraycopy(snap.viewports, 0, viewports, 0, viewports.length);
            }
            depthRangeValidMask = snap.depthRangeValidMask;
            if (depthRangeValidMask != 0) {
                System.arraycopy(snap.depthRangeNear, 0, depthRangeNear, 0, MAX_VIEWPORTS);
                System.arraycopy(snap.depthRangeFar, 0, depthRangeFar, 0, MAX_VIEWPORTS);
            }
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0) {
            scissorBoxValidMask = snap.scissorBoxValidMask;
            if (scissorBoxValidMask != 0) {
                System.arraycopy(snap.scissorBoxes, 0, scissorBoxes, 0, scissorBoxes.length);
            }
        }
        if ((mask & (GL11.GL_SCISSOR_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            scissorEnabledMask = snap.scissorEnabledMask;
            scissorValidMask = snap.scissorValidMask;
        }
        if ((mask & (GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            blendEnabledMask = snap.blendEnabledMask;
            blendValidMask = snap.blendValidMask;
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            colorMaskValidMask = snap.colorMaskValidMask;
            System.arraycopy(snap.colorMaskBits, 0, colorMaskBits, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(snap.blendSrcRgb, 0, blendSrcRgb, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(snap.blendDstRgb, 0, blendDstRgb, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(snap.blendSrcAlpha, 0, blendSrcAlpha, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(snap.blendDstAlpha, 0, blendDstAlpha, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(snap.blendFuncValidMask, 0, blendFuncValidMask, 0, MAX_DRAW_BUFFERS);
            blendFuncUniform = false;
            System.arraycopy(snap.blendEqRgb, 0, blendEqRgb, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(snap.blendEqAlpha, 0, blendEqAlpha, 0, MAX_DRAW_BUFFERS);
            System.arraycopy(snap.blendEqValidMask, 0, blendEqValidMask, 0, MAX_DRAW_BUFFERS);
        }
    }

    @Nullable
    Boolean isEnabledIndexed(final int cap, final int index) {
        if (cap == GL11.GL_BLEND) {
            if (index < 0 || index >= MAX_DRAW_BUFFERS || (blendValidMask & (1 << index)) == 0) {
                return null;
            }
            return (blendEnabledMask & (1 << index)) != 0;
        }
        if (cap == GL11.GL_SCISSOR_TEST) {
            if (index < 0 || index >= MAX_VIEWPORTS || (scissorValidMask & (1 << index)) == 0) {
                return null;
            }
            return (scissorEnabledMask & (1 << index)) != 0;
        }
        return null;
    }

    @Nullable
    Boolean getBooleanIndexed(final int pname, final int index) {
        if (pname == GL11.GL_BLEND || pname == GL11.GL_SCISSOR_TEST) {
            return isEnabledIndexed(pname, index);
        }
        if (pname == GL42.GL_IMAGE_BINDING_LAYERED) {
            if (index < 0 || index >= MAX_IMAGE_UNITS || (imageLayeredValidMask & (1 << index)) == 0) {
                return null;
            }
            return (imageLayeredMask & (1 << index)) != 0;
        }
        if (pname == GL11.GL_COLOR_WRITEMASK) {
            if (index < 0 || index >= MAX_DRAW_BUFFERS || (colorMaskValidMask & (1 << index)) == 0) {
                return null;
            }
            return (colorMaskBits[index] & 1) != 0;
        }
        final Long longVal = getInteger64IndexedDirect(pname, index);
        if (longVal != null) {
            return longVal != 0L;
        }
        return null;
    }

    boolean getBooleanIndexed(final int pname, final int index, final ByteBuffer params) {
        final int pos = params.position();
        if (pname == GL11.GL_COLOR_WRITEMASK) {
            if (index < 0 || index >= MAX_DRAW_BUFFERS
                    || (colorMaskValidMask & (1 << index)) == 0
                    || params.remaining() < 4) {
                return false;
            }
            final int bits = colorMaskBits[index];
            params.put(pos, (byte) ((bits & 1) != 0 ? 1 : 0));
            params.put(pos + 1, (byte) ((bits & 2) != 0 ? 1 : 0));
            params.put(pos + 2, (byte) ((bits & 4) != 0 ? 1 : 0));
            params.put(pos + 3, (byte) ((bits & 8) != 0 ? 1 : 0));
            return true;
        }
        if (isMultiValueIndexedPname(pname) || params.remaining() < 1) {
            return false;
        }
        final Boolean single = getBooleanIndexed(pname, index);
        if (single == null) {
            return false;
        }
        params.put(pos, (byte) (single ? 1 : 0));
        return true;
    }

    @Nullable
    Integer getIntegerIndexed(final int pname, final int index) {
        final Long direct = getInteger64IndexedDirect(pname, index);
        if (direct != null) {
            return clampToInt(direct);
        }
        final Boolean boolVal = getBooleanIndexedDirectOnly(pname, index);
        if (boolVal != null) {
            return boolVal ? 1 : 0;
        }
        if (pname == GL11.GL_VIEWPORT) {
            if (index < 0 || index >= MAX_VIEWPORTS || (viewportValidMask & (1 << index)) == 0) {
                return null;
            }
            return Math.round(viewports[index * 4]);
        }
        return null;
    }

    boolean getIntegerIndexed(final int pname, final int index, final IntBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_SCISSOR_BOX :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (scissorBoxValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, scissorBoxes, index * 4, 4);
                return true;
            case GL11.GL_VIEWPORT :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (viewportValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int vOff = index * 4;
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, Math.round(viewports[vOff + i]));
                }
                return true;
            case GL11.GL_COLOR_WRITEMASK :
                if (index < 0 || index >= MAX_DRAW_BUFFERS
                        || (colorMaskValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int bits = colorMaskBits[index];
                params.put(pos, (bits & 1) != 0 ? 1 : 0);
                params.put(pos + 1, (bits & 2) != 0 ? 1 : 0);
                params.put(pos + 2, (bits & 4) != 0 ? 1 : 0);
                params.put(pos + 3, (bits & 8) != 0 ? 1 : 0);
                return true;
            default :
                break;
        }
        if (isMultiValueIndexedPname(pname) || params.remaining() < 1) {
            return false;
        }
        final Integer single = getIntegerIndexed(pname, index);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    @Nullable
    Long getInteger64Indexed(final int pname, final int index) {
        final Long direct = getInteger64IndexedDirect(pname, index);
        if (direct != null) {
            return direct;
        }
        final Boolean boolVal = getBooleanIndexedDirectOnly(pname, index);
        if (boolVal != null) {
            return boolVal ? 1L : 0L;
        }
        if (pname == GL11.GL_VIEWPORT) {
            if (index < 0 || index >= MAX_VIEWPORTS || (viewportValidMask & (1 << index)) == 0) {
                return null;
            }
            return (long) Math.round(viewports[index * 4]);
        }
        return null;
    }

    boolean getInteger64Indexed(final int pname, final int index, final LongBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_SCISSOR_BOX :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (scissorBoxValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int sOff = index * 4;
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, scissorBoxes[sOff + i]);
                }
                return true;
            case GL11.GL_VIEWPORT :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (viewportValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int vOff = index * 4;
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, Math.round(viewports[vOff + i]));
                }
                return true;
            case GL11.GL_COLOR_WRITEMASK :
                if (index < 0 || index >= MAX_DRAW_BUFFERS
                        || (colorMaskValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int bits = colorMaskBits[index];
                params.put(pos, (bits & 1) != 0 ? 1L : 0L);
                params.put(pos + 1, (bits & 2) != 0 ? 1L : 0L);
                params.put(pos + 2, (bits & 4) != 0 ? 1L : 0L);
                params.put(pos + 3, (bits & 8) != 0 ? 1L : 0L);
                return true;
            default :
                break;
        }
        if (isMultiValueIndexedPname(pname) || params.remaining() < 1) {
            return false;
        }
        final Long single = getInteger64Indexed(pname, index);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    @Nullable
    Float getFloatIndexed(final int pname, final int index) {
        if (pname == GL11.GL_VIEWPORT) {
            if (index < 0 || index >= MAX_VIEWPORTS || (viewportValidMask & (1 << index)) == 0) {
                return null;
            }
            return viewports[index * 4];
        }
        if (pname == GL11.GL_DEPTH_RANGE) {
            if (index < 0 || index >= MAX_VIEWPORTS || (depthRangeValidMask & (1 << index)) == 0) {
                return null;
            }
            return (float) depthRangeNear[index];
        }
        final Long longVal = getInteger64Indexed(pname, index);
        return longVal != null ? longVal.floatValue() : null;
    }

    boolean getFloatIndexed(final int pname, final int index, final FloatBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_VIEWPORT :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (viewportValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, viewports, index * 4, 4);
                return true;
            case GL11.GL_SCISSOR_BOX :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (scissorBoxValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int sOff = index * 4;
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, scissorBoxes[sOff + i]);
                }
                return true;
            case GL11.GL_DEPTH_RANGE :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (depthRangeValidMask & (1 << index)) == 0
                        || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, (float) depthRangeNear[index]);
                params.put(pos + 1, (float) depthRangeFar[index]);
                return true;
            default :
                break;
        }
        if (isMultiValueIndexedPname(pname) || params.remaining() < 1) {
            return false;
        }
        final Float single = getFloatIndexed(pname, index);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    @Nullable
    Double getDoubleIndexed(final int pname, final int index) {
        if (pname == GL11.GL_DEPTH_RANGE) {
            if (index < 0 || index >= MAX_VIEWPORTS || (depthRangeValidMask & (1 << index)) == 0) {
                return null;
            }
            return depthRangeNear[index];
        }
        if (pname == GL11.GL_VIEWPORT) {
            if (index < 0 || index >= MAX_VIEWPORTS || (viewportValidMask & (1 << index)) == 0) {
                return null;
            }
            return (double) viewports[index * 4];
        }
        final Long longVal = getInteger64Indexed(pname, index);
        return longVal != null ? longVal.doubleValue() : null;
    }

    boolean getDoubleIndexed(final int pname, final int index, final DoubleBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_DEPTH_RANGE :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (depthRangeValidMask & (1 << index)) == 0
                        || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, depthRangeNear[index]);
                params.put(pos + 1, depthRangeFar[index]);
                return true;
            case GL11.GL_VIEWPORT :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (viewportValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int vOff = index * 4;
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, viewports[vOff + i]);
                }
                return true;
            case GL11.GL_SCISSOR_BOX :
                if (index < 0 || index >= MAX_VIEWPORTS
                        || (scissorBoxValidMask & (1 << index)) == 0
                        || params.remaining() < 4) {
                    return false;
                }
                final int sOff = index * 4;
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, scissorBoxes[sOff + i]);
                }
                return true;
            default :
                break;
        }
        if (isMultiValueIndexedPname(pname) || params.remaining() < 1) {
            return false;
        }
        final Double single = getDoubleIndexed(pname, index);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    void adoptInteger64Indexed(final int pname, final int index, final long value) {
        switch (pname) {
            case GL31.GL_UNIFORM_BUFFER_BINDING :
                bufferTables[BUF_UNIFORM].adoptBinding(index, (int) value);
                break;
            case GL31.GL_UNIFORM_BUFFER_START :
                bufferTables[BUF_UNIFORM].adoptStart(index, value);
                break;
            case GL31.GL_UNIFORM_BUFFER_SIZE :
                bufferTables[BUF_UNIFORM].adoptSize(index, value);
                break;
            case GL43.GL_SHADER_STORAGE_BUFFER_BINDING :
                bufferTables[BUF_SHADER_STORAGE].adoptBinding(index, (int) value);
                break;
            case GL43.GL_SHADER_STORAGE_BUFFER_START :
                bufferTables[BUF_SHADER_STORAGE].adoptStart(index, value);
                break;
            case GL43.GL_SHADER_STORAGE_BUFFER_SIZE :
                bufferTables[BUF_SHADER_STORAGE].adoptSize(index, value);
                break;
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_BINDING :
                bufferTables[BUF_TRANSFORM_FEEDBACK].adoptBinding(index, (int) value);
                break;
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_START :
                bufferTables[BUF_TRANSFORM_FEEDBACK].adoptStart(index, value);
                break;
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_SIZE :
                bufferTables[BUF_TRANSFORM_FEEDBACK].adoptSize(index, value);
                break;
            case GL42.GL_ATOMIC_COUNTER_BUFFER_BINDING :
                bufferTables[BUF_ATOMIC_COUNTER].adoptBinding(index, (int) value);
                break;
            case GL42.GL_ATOMIC_COUNTER_BUFFER_START :
                bufferTables[BUF_ATOMIC_COUNTER].adoptStart(index, value);
                break;
            case GL42.GL_ATOMIC_COUNTER_BUFFER_SIZE :
                bufferTables[BUF_ATOMIC_COUNTER].adoptSize(index, value);
                break;
            case GL42.GL_IMAGE_BINDING_LAYERED :
                if (index >= 0 && index < MAX_IMAGE_UNITS) {
                    final int bit = 1 << index;
                    if (value != 0L) {
                        imageLayeredMask |= bit;
                    } else {
                        imageLayeredMask &= ~bit;
                    }
                    imageLayeredValidMask |= bit;
                }
                break;
            case GL42.GL_IMAGE_BINDING_FORMAT :
                if (index >= 0 && index < MAX_IMAGE_UNITS) {
                    imageFormats[index] = (int) value;
                    imageFormatValidMask |= (1 << index);
                }
                break;
            case GL11.GL_BLEND_SRC :
            case GL14.GL_BLEND_SRC_RGB :
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    blendSrcRgb[index] = (int) value;
                    blendFuncValidMask[index] |= BLEND_SRC_RGB_VALID;
                    blendFuncUniform = false;
                }
                break;
            case GL11.GL_BLEND_DST :
            case GL14.GL_BLEND_DST_RGB :
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    blendDstRgb[index] = (int) value;
                    blendFuncValidMask[index] |= BLEND_DST_RGB_VALID;
                    blendFuncUniform = false;
                }
                break;
            case GL14.GL_BLEND_SRC_ALPHA :
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    blendSrcAlpha[index] = (int) value;
                    blendFuncValidMask[index] |= BLEND_SRC_ALPHA_VALID;
                    blendFuncUniform = false;
                }
                break;
            case GL14.GL_BLEND_DST_ALPHA :
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    blendDstAlpha[index] = (int) value;
                    blendFuncValidMask[index] |= BLEND_DST_ALPHA_VALID;
                    blendFuncUniform = false;
                }
                break;
            case GL14.GL_BLEND_EQUATION :
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    blendEqRgb[index] = (int) value;
                    blendEqValidMask[index] |= BLEND_EQ_RGB_VALID;
                }
                break;
            case GL20.GL_BLEND_EQUATION_ALPHA :
                if (index >= 0 && index < MAX_DRAW_BUFFERS) {
                    blendEqAlpha[index] = (int) value;
                    blendEqValidMask[index] |= BLEND_EQ_ALPHA_VALID;
                }
                break;
            case GL11.GL_BLEND :
                onEnableDisableBlendIndexed(index, value != 0L);
                break;
            case GL11.GL_SCISSOR_TEST :
                onEnableDisableScissorIndexed(index, value != 0L);
                break;
            default :
                break;
        }
    }

    private @Nullable Boolean getBooleanIndexedDirectOnly(final int pname, final int index) {
        if (pname == GL11.GL_BLEND || pname == GL11.GL_SCISSOR_TEST) {
            return isEnabledIndexed(pname, index);
        }
        if (pname == GL42.GL_IMAGE_BINDING_LAYERED) {
            if (index < 0 || index >= MAX_IMAGE_UNITS || (imageLayeredValidMask & (1 << index)) == 0) {
                return null;
            }
            return (imageLayeredMask & (1 << index)) != 0;
        }
        return null;
    }

    private @Nullable Long getInteger64IndexedDirect(final int pname, final int index) {
        switch (pname) {
            case GL31.GL_UNIFORM_BUFFER_BINDING : {
                final Integer v = bufferTables[BUF_UNIFORM].getBinding(index);
                return v != null ? v.longValue() : null;
            }
            case GL31.GL_UNIFORM_BUFFER_START :
                return bufferTables[BUF_UNIFORM].getStart(index);
            case GL31.GL_UNIFORM_BUFFER_SIZE :
                return bufferTables[BUF_UNIFORM].getSize(index);
            case GL43.GL_SHADER_STORAGE_BUFFER_BINDING : {
                final Integer v = bufferTables[BUF_SHADER_STORAGE].getBinding(index);
                return v != null ? v.longValue() : null;
            }
            case GL43.GL_SHADER_STORAGE_BUFFER_START :
                return bufferTables[BUF_SHADER_STORAGE].getStart(index);
            case GL43.GL_SHADER_STORAGE_BUFFER_SIZE :
                return bufferTables[BUF_SHADER_STORAGE].getSize(index);
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_BINDING : {
                final Integer v = bufferTables[BUF_TRANSFORM_FEEDBACK].getBinding(index);
                return v != null ? v.longValue() : null;
            }
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_START :
                return bufferTables[BUF_TRANSFORM_FEEDBACK].getStart(index);
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_SIZE :
                return bufferTables[BUF_TRANSFORM_FEEDBACK].getSize(index);
            case GL42.GL_ATOMIC_COUNTER_BUFFER_BINDING : {
                final Integer v = bufferTables[BUF_ATOMIC_COUNTER].getBinding(index);
                return v != null ? v.longValue() : null;
            }
            case GL42.GL_ATOMIC_COUNTER_BUFFER_START :
                return bufferTables[BUF_ATOMIC_COUNTER].getStart(index);
            case GL42.GL_ATOMIC_COUNTER_BUFFER_SIZE :
                return bufferTables[BUF_ATOMIC_COUNTER].getSize(index);
            case GL42.GL_IMAGE_BINDING_NAME :
                return (index >= 0 && index < MAX_IMAGE_UNITS && (imageValidMask & (1 << index)) != 0)
                        ? (long) imageNames[index]
                        : null;
            case GL42.GL_IMAGE_BINDING_LEVEL :
                return (index >= 0 && index < MAX_IMAGE_UNITS && (imageValidMask & (1 << index)) != 0)
                        ? (long) imageLevels[index]
                        : null;
            case GL42.GL_IMAGE_BINDING_LAYER :
                return (index >= 0 && index < MAX_IMAGE_UNITS && (imageValidMask & (1 << index)) != 0)
                        ? (long) imageLayers[index]
                        : null;
            case GL42.GL_IMAGE_BINDING_ACCESS :
                return (index >= 0 && index < MAX_IMAGE_UNITS && (imageValidMask & (1 << index)) != 0)
                        ? (long) imageAccess[index]
                        : null;
            case GL42.GL_IMAGE_BINDING_FORMAT :
                return (index >= 0 && index < MAX_IMAGE_UNITS && (imageFormatValidMask & (1 << index)) != 0)
                        ? (long) imageFormats[index]
                        : null;
            case GL11.GL_BLEND_SRC :
            case GL14.GL_BLEND_SRC_RGB :
                return (index >= 0 && index < MAX_DRAW_BUFFERS
                        && (blendFuncValidMask[index] & BLEND_SRC_RGB_VALID) != 0)
                                ? (long) blendSrcRgb[index]
                                : null;
            case GL11.GL_BLEND_DST :
            case GL14.GL_BLEND_DST_RGB :
                return (index >= 0 && index < MAX_DRAW_BUFFERS
                        && (blendFuncValidMask[index] & BLEND_DST_RGB_VALID) != 0)
                                ? (long) blendDstRgb[index]
                                : null;
            case GL14.GL_BLEND_SRC_ALPHA :
                return (index >= 0 && index < MAX_DRAW_BUFFERS
                        && (blendFuncValidMask[index] & BLEND_SRC_ALPHA_VALID) != 0)
                                ? (long) blendSrcAlpha[index]
                                : null;
            case GL14.GL_BLEND_DST_ALPHA :
                return (index >= 0 && index < MAX_DRAW_BUFFERS
                        && (blendFuncValidMask[index] & BLEND_DST_ALPHA_VALID) != 0)
                                ? (long) blendDstAlpha[index]
                                : null;
            case GL14.GL_BLEND_EQUATION :
                return (index >= 0 && index < MAX_DRAW_BUFFERS
                        && (blendEqValidMask[index] & BLEND_EQ_RGB_VALID) != 0)
                                ? (long) blendEqRgb[index]
                                : null;
            case GL20.GL_BLEND_EQUATION_ALPHA :
                return (index >= 0 && index < MAX_DRAW_BUFFERS
                        && (blendEqValidMask[index] & BLEND_EQ_ALPHA_VALID) != 0)
                                ? (long) blendEqAlpha[index]
                                : null;
            case GL11.GL_SCISSOR_BOX :
                return (index >= 0 && index < MAX_VIEWPORTS && (scissorBoxValidMask & (1 << index)) != 0)
                        ? (long) scissorBoxes[index * 4]
                        : null;
            default :
                return null;
        }
    }

    private static int bufferTargetSlot(final int target) {
        switch (target) {
            case GL31.GL_UNIFORM_BUFFER :
                return BUF_UNIFORM;
            case GL43.GL_SHADER_STORAGE_BUFFER :
                return BUF_SHADER_STORAGE;
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER :
                return BUF_TRANSFORM_FEEDBACK;
            case GL42.GL_ATOMIC_COUNTER_BUFFER :
                return BUF_ATOMIC_COUNTER;
            default :
                return -1;
        }
    }

    static boolean isMultiValueIndexedPname(final int pname) {
        return pname == GL11.GL_VIEWPORT
                || pname == GL11.GL_SCISSOR_BOX
                || pname == GL11.GL_COLOR_WRITEMASK
                || pname == GL11.GL_DEPTH_RANGE;
    }

    static int clampToInt(final long value) {
        if (value > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (value < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) value;
    }

}
