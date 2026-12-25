package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.state.RenderExecutionState;
import github.kasuminova.ssoptimizer.common.render.engine.EngineBatchNative;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import org.lwjgl.opengl.GL13;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.ObjIntConsumer;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;

public final class EngineNativeExecutor {
    public static final EngineNativeExecutor INSTANCE = new EngineNativeExecutor();
    private static final BlendMode ENGINE_BLEND = BlendMode.ofInheritingEquation(GL_SRC_ALPHA, GL_ONE);

    private final StreamBuffer vertices = new StreamBuffer(GL_ARRAY_BUFFER, 512 * 1024);
    private final StreamBuffer indices = new StreamBuffer(GL_ELEMENT_ARRAY_BUFFER, 128 * 1024);
    // LWJGL2 的 glGetFloat 会校验缓冲区剩余元素至少为 16 个。
    private final FloatBuffer savedColor = ByteBuffer.allocateDirect(16 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private Object contextToken;
    private ByteBuffer encoded;

    private EngineNativeExecutor() {
    }

    public void execute(final CollectedBatch batch) {
        final Object currentContext = BridgeSupport.mainGlContextToken();
        if (contextToken != currentContext) {
            vertices.forget();
            indices.forget();
            contextToken = currentContext;
        }
        final GlStateTracker tracker = BridgeSupport.flareDevice().stateTracker();
        tracker.ensureLegacy();
        if (BridgeSupport.isCompilingDisplayList()) {
            compileDraw(batch);
            return;
        }
        final int size = EngineInstanceCollector.flattenedBytes(batch);
        if (encoded == null || encoded.capacity() < size) {
            encoded = ByteBuffer.allocateDirect(Math.max(size, encoded == null ? 4096 : encoded.capacity() * 2))
                    .order(ByteOrder.nativeOrder());
        }
        final int commands = EngineInstanceCollector.flatten(batch, encoded);
        if (commands <= 0) {
            return;
        }
        final int lastTextureId = lastBoundTextureId(batch);
        calibrateLegacyTexture0IfUnknown(BridgeSupport.executionState(), tracker);

        savedColor.clear();
        glGetFloat(GL_CURRENT_COLOR, savedColor);
        final float prevR = savedColor.get(0);
        final float prevG = savedColor.get(1);
        final float prevB = savedColor.get(2);
        final float prevA = savedColor.get(3);

        try {
            tracker.setModernVao(0);
            tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
            tracker.setModernTexture2dEnabled(0, true);
            tracker.setModernBlend(ENGINE_BLEND);

            vertices.reserve(EngineInstanceCollector.expandedVertexBytes(batch), tracker);
            indices.reserve(EngineInstanceCollector.expandedIndexBytes(batch), tracker);

            // 原生批处理会绑定组纹理与 VBO/EBO，提前标记未知脏位以保证异常退出时也强制还原。
            tracker.invalidateModernTexture2d(0);
            tracker.invalidateModernVao0Buffers();

            final long offsets = EngineBatchNative.nativeFlushBatch(encoded, commands,
                    vertices.id, vertices.capacity, vertices.offset, indices.id, indices.capacity, indices.offset);
            vertices.offset = (int) (offsets >>> 32);
            indices.offset = (int) offsets;
            if (lastTextureId >= 0) {
                tracker.onModernTexture2dBound(0, lastTextureId);
            }
        } finally {
            try {
                tracker.ensureLegacy();
            } finally {
                try {
                    glColor4f(prevR, prevG, prevB, prevA);
                } finally {
                    GlDispatch.onExternalGlStateChange();
                }
            }
        }
    }

    private static void calibrateLegacyTexture0IfUnknown(final RenderExecutionState execState,
                                                         final GlStateTracker tracker) {
        final boolean enableKnown = tracker.isLegacyTexture2dEnableKnown(0);
        final boolean bindingKnown = tracker.isLegacyTexture2dKnown(0);
        if (enableKnown && bindingKnown) {
            return;
        }
        final boolean needSwitchUnit = execState.isActiveTextureUnitBlocking();
        int savedActiveUnit = GL13.GL_TEXTURE0;
        if (needSwitchUnit) {
            savedActiveUnit = glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            execState.onActiveTexture(savedActiveUnit);
            if (savedActiveUnit != GL13.GL_TEXTURE0) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }
        }
        try {
            if (!enableKnown) {
                execState.onTexture2dEnabledUnit(0, glIsEnabled(GL_TEXTURE_2D));
            }
            if (!bindingKnown) {
                execState.onTexture2dBoundUnit(0, glGetInteger(GL_TEXTURE_BINDING_2D));
            }
        } finally {
            if (needSwitchUnit && savedActiveUnit != GL13.GL_TEXTURE0) {
                GL13.glActiveTexture(savedActiveUnit);
            }
        }
    }

    private static int lastBoundTextureId(final CollectedBatch batch) {
        for (int i = batch.glows.size() - 1; i >= 0; i--) {
            final var group = batch.glows.get(i);
            if (!group.instances().isEmpty()) {
                return group.textureId();
            }
        }
        for (int i = batch.cores.size() - 1; i >= 0; i--) {
            final var group = batch.cores.get(i);
            if (!group.instances().isEmpty()) {
                return group.textureId();
            }
        }
        for (int i = batch.strips.size() - 1; i >= 0; i--) {
            final var group = batch.strips.get(i);
            if (!group.instances().isEmpty()) {
                return group.textureId();
            }
        }
        return -1;
    }

    private static void compileDraw(final CollectedBatch batch) {
        final ByteBuffer quad = ByteBuffer.allocate(6 * EngineInstanceCollector.VERTEX_BYTES)
                .order(ByteOrder.nativeOrder());
        final ByteBuffer order = ByteBuffer.allocate(12 * Short.BYTES).order(ByteOrder.nativeOrder());
        final int unit = glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        final int attribMask = GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_TEXTURE_BIT | GL_CURRENT_BIT;
        glPushAttrib(attribMask);
        BridgeSupport.onExecutedPushAttrib(attribMask);
        try {
            glEnable(GL_TEXTURE_2D);
            BridgeSupport.onExecutedEnable(GL_TEXTURE_2D);
            glEnable(GL_BLEND);
            BridgeSupport.onExecutedEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE);
            BridgeSupport.onExecutedBlendFunc(GL_SRC_ALPHA, GL_ONE);
            for (var group : batch.strips) {
                compileGroup(group.textureId(), group.instances(), EngineInstanceCollector::expandStripVertices,
                        EngineInstanceCollector::appendStripIndices, quad, order, unit);
            }
            for (var group : batch.cores) {
                compileGroup(group.textureId(), group.instances(), EngineInstanceCollector::expandCoreVertices,
                        EngineInstanceCollector::appendCoreIndices, quad, order, unit);
            }
            for (var group : batch.glows) {
                compileGroup(group.textureId(), group.instances(), EngineInstanceCollector::expandGlowVertices,
                        EngineInstanceCollector::appendGlowIndices, quad, order, unit);
            }
        } finally {
            try {
                glPopAttrib();
                BridgeSupport.onExecutedPopAttrib();
            } finally {
                GlDispatch.onExternalGlStateChange();
            }
        }
    }

    private static <T> void compileGroup(final int texture, final List<T> instances,
                                         final BiConsumer<T, ByteBuffer> expand,
                                         final ObjIntConsumer<ByteBuffer> writeOrder,
                                         final ByteBuffer quad, final ByteBuffer order, final int unit) {
        writeOrder.accept(order.clear(), 0);
        order.flip();
        glBindTexture(GL_TEXTURE_2D, texture);
        BridgeSupport.onExecutedBindTexture(GL_TEXTURE_2D, texture);
        glBegin(GL_TRIANGLES);
        try {
            for (T instance : instances) {
                expand.accept(instance, quad.clear());
                for (int i = 0; i < order.limit(); i += Short.BYTES) {
                    final int p = order.getShort(i) * EngineInstanceCollector.VERTEX_BYTES;
                    glColor4ub(quad.get(p + 16), quad.get(p + 17), quad.get(p + 18), quad.get(p + 19));
                    GL13.glMultiTexCoord2f(unit, quad.getFloat(p + 8), quad.getFloat(p + 12));
                    glVertex2f(quad.getFloat(p), quad.getFloat(p + 4));
                }
            }
        } finally {
            glEnd();
        }
    }

    private static final class StreamBuffer {
        private final int target;
        private final int initialSize;
        private int id;
        private int capacity;
        private int offset;

        private StreamBuffer(final int target, final int initialSize) {
            this.target = target;
            this.initialSize = initialSize;
        }

        private void reserve(final int bytes, final GlStateTracker tracker) {
            if (id != 0 && capacity >= bytes) {
                return;
            }
            if (id == 0) {
                id = glGenBuffers();
            }
            final int newSize = Math.max(bytes, Math.max(initialSize, capacity * 2));
            glBindBuffer(target, id);
            if (target == GL_ARRAY_BUFFER) {
                tracker.onModernArrayBufferBound(id);
            } else if (target == GL_ELEMENT_ARRAY_BUFFER) {
                tracker.onModernVao0ElementArrayBufferBound(id);
            }
            glBufferData(target, newSize, GL_STREAM_DRAW);
            capacity = newSize;
            offset = 0;
        }

        private void forget() {
            id = 0;
            capacity = 0;
            offset = 0;
        }
    }
}
