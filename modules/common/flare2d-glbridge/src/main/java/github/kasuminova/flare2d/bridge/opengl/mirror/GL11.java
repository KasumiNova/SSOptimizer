package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.batch.ClientPointerState;
import github.kasuminova.flare2d.bridge.opengl.batch.DrawCommand;
import github.kasuminova.flare2d.bridge.opengl.batch.ImmediateVertexSink;
import github.kasuminova.flare2d.bridge.opengl.batch.PointerSnapshot;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import github.kasuminova.flare2d.bridge.opengl.queue.FlushGlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GetBufferFill;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.flare2d.bridge.opengl.state.StateDedup;
import github.kasuminova.flare2d.bridge.opengl.state.TexImageStorageChecks;
import github.kasuminova.flare2d.bridge.opengl.state.TextureDeleteNotifier;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class GL11 extends GL11Gen {

    /**
     * 缓存上下文生命周期内不变的字符串；卸载时清空。
     */
    private static final AtomicReferenceArray<@Nullable String> STRING_CACHE = new AtomicReferenceArray<>(5);

    private static final FlushGlCommand FLUSH_COMMAND = new FlushGlCommand(org.lwjgl.opengl.GL11::glFlush);

    private GL11() {
    }

    public static void glFlush() {
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.auxNative) {
            BridgeSupport.runAuxSyncGl("glFlush", org.lwjgl.opengl.GL11::glFlush);
            return;
        }
        if (ctx.isRecordingDisplayList()
                || BridgeSupport.isCompilingDisplayList()
                || BridgeSupport.queue().isRenderThread()) {
            GL11Gen.glFlush();
            return;
        }
        if (BridgeSupport.isMainStreamAlreadyFlushed(ctx)) {
            return;
        }
        BridgeSupport.enqueue(ctx, FLUSH_COMMAND);
        BridgeSupport.markMainStreamFlushed(ctx);
    }

    public static void glFinish() {
        if (BridgeSupport.recordingContext().auxNative) {
            BridgeSupport.runAuxSyncGl("glFinish", org.lwjgl.opengl.GL11::glFinish);
            return;
        }
        GL11Gen.glFinish();
    }

    public static void install(RenderQueue renderQueue) {
        BridgeSupport.install(renderQueue);
    }

    public static void uninstall() {
        BridgeSupport.uninstall();
        for (int i = 0; i < STRING_CACHE.length(); i++) {
            STRING_CACHE.set(i, null);
        }
    }

    public static void glBegin(int mode) {
        BridgeSupport.recordingContext().vertexStream.begin(mode);
    }

    public static void glEnd() {
        // 延迟刷出顶点流期间，aux 生产者命令可能先于挂起流段入帧；关闭该开关可恢复严格实时序。
        RecordingContext context = BridgeSupport.recordingContext();
        context.vertexStream.end();
        BridgeSupport.flushVertexStreamOnGlEnd(context);
    }

    public static void streamEnable(int cap) {
        // 流内状态在录制点更新簿记，保证 getter 与 shadow state 按命令流顺序一致。
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onEnable(cap);
        if (BridgeSupport.canTrackStreamShadowState(ctx)) {
            ctx.stateDedup.recordStreamEnable(BridgeSupport.currentDedupFrame(ctx), cap);
        } else {
            ctx.stateDedup.invalidateCap(cap);
        }
        ctx.vertexStream.enable(cap);
    }

    public static void streamDisable(int cap) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onDisable(cap);
        if (BridgeSupport.canTrackStreamShadowState(ctx)) {
            ctx.stateDedup.recordStreamDisable(BridgeSupport.currentDedupFrame(ctx), cap);
        } else {
            ctx.stateDedup.invalidateCap(cap);
        }
        ctx.vertexStream.disable(cap);
    }

    public static void streamBlendFunc(int src, int dst) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onBlendFunc(src, dst);
        if (BridgeSupport.canTrackStreamShadowState(ctx)) {
            ctx.stateDedup.recordStreamBlendFunc(BridgeSupport.currentDedupFrame(ctx), src, dst);
        } else {
            ctx.stateDedup.invalidateBlend();
        }
        ctx.vertexStream.blendFunc(src, dst);
    }

    public static void streamBindTexture(int texture) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, texture);
        if (texture > 0) {
            BridgeSupport.onSharedTextureCreated(texture);
            BridgeSupport.onSharedTextureTarget(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, texture);
        }
        if (BridgeSupport.canTrackStreamShadowState(ctx)) {
            ctx.stateDedup.recordStreamBindTexture(BridgeSupport.currentDedupFrame(ctx), texture);
        } else {
            ctx.stateDedup.invalidateActiveTex2d();
        }
        ctx.vertexStream.bindTexture(texture);
    }

    /**
     * 尝试获取可用于批量直写 {@link VertexStream#sprite} 的录制上下文；
     * 渲染线程、直连模式或 aux 原生线程返回 {@code null}，调用方应回退到逐条 {@link #streamSprite}。
     */
    public static @Nullable RecordingContext tryBeginSpriteBatch() {
        final RenderQueue q = BridgeSupport.installedQueue();
        if (q == null || q.isRenderThread()) {
            return null;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        return ctx.auxNative ? null : ctx;
    }

    /**
     * 在主录制线程批量写入共享状态的 sprite 前同步一次 {@link SimulatedGlState} 与 {@link StateDedup}。
     * 调用方应在确认至少写入一条 sprite 时再调用，避免空批次或全部被跳过时误改状态簿记。
     */
    public static void recordSpriteBatchState(final RecordingContext ctx, final boolean bindTexture, final int textureId,
                                              final int blendSrc, final int blendDest) {
        final SimulatedGlState sim = ctx.simulatedState;
        if (bindTexture) {
            sim.onBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, textureId);
            if (textureId > 0) {
                BridgeSupport.onSharedTextureCreated(textureId);
                BridgeSupport.onSharedTextureTarget(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, textureId);
            }
        }
        sim.onEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        sim.onBlendFunc(blendSrc, blendDest);
        sim.onDisable(org.lwjgl.opengl.GL11.GL_BLEND);

        if (!ctx.isRecordingDisplayList()
                && !ctx.vertexStream.hasOpenSegment()
                && BridgeSupport.canTrackStreamShadowState(ctx)) {
            ctx.stateDedup.recordStreamSpriteState(
                    BridgeSupport.currentDedupFrame(ctx), bindTexture, textureId, blendSrc, blendDest);
        } else {
            ctx.stateDedup.invalidate();
        }
    }

    /**
     * 向已同步状态的 {@link RecordingContext} 追加一条 sprite，超出刷出阈值时自动刷出并重新同步状态。
     */
    public static void appendSpriteBatchItem(final RecordingContext ctx,
                                             final int flags, final int textureId, final int rgba, final int blendSrc, final int blendDest,
                                             final float x, final float y, final float width, final float height,
                                             final float centerX, final float centerY, final float angle,
                                             final float u, final float v, final float texWidth, final float texHeight) {
        final VertexStream stream = ctx.vertexStream;
        stream.sprite(flags, textureId, rgba, blendSrc, blendDest,
                x, y, width, height, centerX, centerY, angle, u, v, texWidth, texHeight);
        if (stream.length() >= BridgeSupport.deferredGlEndThresholdBytes) {
            BridgeSupport.flushVertexStream(ctx);
            recordSpriteBatchState(ctx, (flags & VertexStream.SPRITE_FLAG_BIND_TEXTURE) != 0,
                    textureId, blendSrc, blendDest);
        }
    }

    public static void streamSprite(int textureId, boolean bindTexture, boolean clamp, int rgba, int blendSrc, int blendDest,
                                    float x, float y, float width, float height,
                                    float centerX, float centerY, float angle,
                                    float u, float v, float texWidth, float texHeight) {
        final int flags = (bindTexture ? VertexStream.SPRITE_FLAG_BIND_TEXTURE : 0)
                | (clamp ? VertexStream.SPRITE_FLAG_CLAMP : 0);
        final RenderQueue q = BridgeSupport.installedQueue();
        if (q == null || q.isRenderThread()) {
            ImmediateVertexSink.INSTANCE.sprite(flags, textureId, rgba, blendSrc, blendDest,
                    x, y, width, height, centerX, centerY, angle, u, v, texWidth, texHeight);
            return;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (ctx.auxNative) {
            BridgeSupport.flushVertexStream(ctx);
            BridgeSupport.runWithSharedContextLock(() -> ImmediateVertexSink.INSTANCE.sprite(
                    flags, textureId, rgba, blendSrc, blendDest,
                    x, y, width, height, centerX, centerY, angle, u, v, texWidth, texHeight));
            return;
        }
        recordSpriteBatchState(ctx, bindTexture, textureId, blendSrc, blendDest);
        ctx.vertexStream.sprite(flags, textureId, rgba, blendSrc, blendDest,
                x, y, width, height, centerX, centerY, angle, u, v, texWidth, texHeight);
        if (ctx.vertexStream.length() >= BridgeSupport.deferredGlEndThresholdBytes) {
            BridgeSupport.flushVertexStream(ctx);
        }
    }

    public static void streamSpriteQuad(float x0, float y0, float x1, float y1,
                                        float x2, float y2, float x3, float y3,
                                        float texX, float texY, float texWidth, float texHeight) {
        BridgeSupport.recordingContext().vertexStream.spriteQuad(
                x0, y0, x1, y1, x2, y2, x3, y3, texX, texY, texWidth, texHeight);
    }

    public static void glVertex2f(float x, float y) {
        BridgeSupport.recordingContext().vertexStream.vertex2f(x, y);
    }

    public static void glVertex3f(float x, float y, float z) {
        BridgeSupport.recordingContext().vertexStream.vertex3f(x, y, z);
    }

    public static void glVertex2d(double x, double y) {
        BridgeSupport.recordingContext().vertexStream.vertex2d(x, y);
    }

    public static void glVertex3d(double x, double y, double z) {
        BridgeSupport.recordingContext().vertexStream.vertex3d(x, y, z);
    }

    public static void glTexCoord2f(float s, float t) {
        BridgeSupport.recordingContext().vertexStream.texCoord2f(s, t);
    }

    public static void glTexCoord2d(double s, double t) {
        BridgeSupport.recordingContext().vertexStream.texCoord2d(s, t);
    }

    public static void glColor4ub(byte red, byte green, byte blue, byte alpha) {
        BridgeSupport.recordingContext().vertexStream.color4ub(red, green, blue, alpha);
    }

    public static void glColor3ub(byte red, byte green, byte blue) {
        BridgeSupport.recordingContext().vertexStream.color3ub(red, green, blue);
    }

    public static void glColor3f(float red, float green, float blue) {
        BridgeSupport.recordingContext().vertexStream.color3f(red, green, blue);
    }

    public static void glColor4f(float red, float green, float blue, float alpha) {
        BridgeSupport.recordingContext().vertexStream.color4f(red, green, blue, alpha);
    }

    public static void glColor3d(double red, double green, double blue) {
        BridgeSupport.recordingContext().vertexStream.color3d(red, green, blue);
    }

    public static void glNormal3f(float nx, float ny, float nz) {
        BridgeSupport.recordingContext().vertexStream.normal3f(nx, ny, nz);
    }

    public static void glArrayElement(int index) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setArrayElement(index, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glMatrixMode(int mode) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onMatrixMode(mode);
        if (BridgeSupport.shouldStreamMatrixOps(ctx)) {
            if (BridgeSupport.canTrackStreamShadowState(ctx)) {
                ctx.stateDedup.recordStreamMatrixMode(BridgeSupport.currentDedupFrame(ctx), mode);
            } else {
                ctx.stateDedup.invalidateMatrixMode();
            }
            ctx.vertexStream.matrixMode(mode);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_MATRIX_MODE, mode, 0, 0, 0, () -> {
            org.lwjgl.opengl.GL11.glMatrixMode(mode);
            BridgeSupport.onExecutedMatrixMode(mode);
        });
    }

    public static void glLoadIdentity() {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onLoadIdentity();
        if (BridgeSupport.shouldStreamMatrixOps(ctx)) {
            ctx.vertexStream.loadIdentity();
            return;
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glLoadIdentity();
            BridgeSupport.onExecutedMatrixLoadIdentity();
        });
    }

    public static void glOrtho(double left, double right, double bottom, double top, double zNear, double zFar) {
        BridgeSupport.simulatedState().onOrtho(left, right, bottom, top, zNear, zFar);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glOrtho(left, right, bottom, top, zNear, zFar);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glFrustum(double left, double right, double bottom, double top, double zNear, double zFar) {
        BridgeSupport.simulatedState().onFrustum(left, right, bottom, top, zNear, zFar);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glFrustum(left, right, bottom, top, zNear, zFar);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glPushMatrix() {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onPushMatrix();
        if (BridgeSupport.shouldStreamMatrixOps(ctx)) {
            ctx.vertexStream.pushMatrix();
            return;
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glPushMatrix();
            BridgeSupport.onExecutedPushMatrix();
        });
    }

    public static void glPopMatrix() {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onPopMatrix();
        if (BridgeSupport.shouldStreamMatrixOps(ctx)) {
            ctx.vertexStream.popMatrix();
            return;
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glPopMatrix();
            BridgeSupport.onExecutedPopMatrix();
        });
    }

    public static void glTranslatef(float x, float y, float z) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onTranslate(x, y, z);
        if (BridgeSupport.shouldStreamMatrixOps(ctx)) {
            ctx.vertexStream.translatef(x, y, z);
            return;
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glTranslatef(x, y, z);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glTranslated(double x, double y, double z) {
        BridgeSupport.simulatedState().onTranslate(x, y, z);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glTranslated(x, y, z);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glRotatef(float angle, float x, float y, float z) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onRotate(angle, x, y, z);
        if (BridgeSupport.shouldStreamMatrixOps(ctx)) {
            ctx.vertexStream.rotatef(angle, x, y, z);
            return;
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glRotatef(angle, x, y, z);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glRotated(double angle, double x, double y, double z) {
        BridgeSupport.simulatedState().onRotate(angle, x, y, z);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glRotated(angle, x, y, z);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glScalef(float x, float y, float z) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onScale(x, y, z);
        if (BridgeSupport.shouldStreamMatrixOps(ctx)) {
            ctx.vertexStream.scalef(x, y, z);
            return;
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glScalef(x, y, z);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glScaled(double x, double y, double z) {
        BridgeSupport.simulatedState().onScale(x, y, z);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glScaled(x, y, z);
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glLoadMatrix(FloatBuffer matrix) {
        BridgeSupport.simulatedState().onLoadMatrix(matrix);
        BridgeSupport.enqueueSnapshot(matrix, snapshot -> {
            org.lwjgl.opengl.GL11.glLoadMatrix(snapshot.asFloatBuffer());
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glLoadMatrix(DoubleBuffer matrix) {
        BridgeSupport.simulatedState().onLoadMatrix(matrix);
        BridgeSupport.enqueueSnapshot(matrix, snapshot -> {
            org.lwjgl.opengl.GL11.glLoadMatrix(snapshot.asDoubleBuffer());
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glMultMatrix(FloatBuffer matrix) {
        BridgeSupport.simulatedState().onMultMatrix(matrix);
        BridgeSupport.enqueueSnapshot(matrix, snapshot -> {
            org.lwjgl.opengl.GL11.glMultMatrix(snapshot.asFloatBuffer());
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glMultMatrix(DoubleBuffer matrix) {
        BridgeSupport.simulatedState().onMultMatrix(matrix);
        BridgeSupport.enqueueSnapshot(matrix, snapshot -> {
            org.lwjgl.opengl.GL11.glMultMatrix(snapshot.asDoubleBuffer());
            BridgeSupport.onExecutedMatrixModified();
        });
    }

    public static void glEnable(int cap) {
        // 状态仿真簿记先行：去重丢弃重复命令时簿记仍正确（enable 幂等）
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onEnable(cap);
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_ENABLE, cap, 0);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_ENABLE, cap, 0, 0, 0, () -> {
            org.lwjgl.opengl.GL11.glEnable(cap);
            BridgeSupport.onExecutedEnable(cap);
        });
    }

    public static void glDisable(int cap) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onDisable(cap);
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_DISABLE, cap, 0);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_DISABLE, cap, 0, 0, 0, () -> {
            org.lwjgl.opengl.GL11.glDisable(cap);
            BridgeSupport.onExecutedDisable(cap);
        });
    }

    public static void glBlendFunc(int sfactor, int dfactor) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onBlendFunc(sfactor, dfactor);
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_BLEND_FUNC, sfactor, dfactor);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_BLEND_FUNC, sfactor, dfactor, 0, 0, () -> {
            org.lwjgl.opengl.GL11.glBlendFunc(sfactor, dfactor);
            BridgeSupport.onExecutedBlendFunc(sfactor, dfactor);
        });
    }

    public static void glAlphaFunc(int func, float ref) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onAlphaFunc(func, ref);
        final int refBits = Float.floatToRawIntBits(ref);
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_ALPHA_FUNC, func, refBits, 0, 0);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_ALPHA_FUNC, func, refBits, 0, 0, () -> {
            org.lwjgl.opengl.GL11.glAlphaFunc(func, ref);
            BridgeSupport.onExecutedAlphaFunc(func, ref);
        });
    }

    public static void glShadeModel(int mode) {
        BridgeSupport.simulatedState().onShadeModel(mode);
        BridgeSupport.enqueueState(StateDedup.TYPE_SHADE_MODEL, mode, 0, 0, 0,
                () -> org.lwjgl.opengl.GL11.glShadeModel(mode));
    }

    public static void glLineWidth(float width) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onLineWidth(width);
        final int widthBits = Float.floatToRawIntBits(width);
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_LINE_WIDTH, widthBits, 0);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_LINE_WIDTH, widthBits, 0, 0, 0,
                () -> org.lwjgl.opengl.GL11.glLineWidth(width));
    }

    public static void glPointSize(float size) {
        BridgeSupport.simulatedState().onPointSize(size);
        BridgeSupport.enqueueState(StateDedup.TYPE_POINT_SIZE, Float.floatToRawIntBits(size), 0, 0, 0,
                () -> org.lwjgl.opengl.GL11.glPointSize(size));
    }

    public static void glPolygonMode(int face, int mode) {
        BridgeSupport.simulatedState().onPolygonMode(face, mode);
        BridgeSupport.enqueueState(StateDedup.TYPE_POLYGON_MODE, face, mode, 0, 0, () -> {
            org.lwjgl.opengl.GL11.glPolygonMode(face, mode);
            BridgeSupport.onExecutedPolygonMode(face, mode);
        });
    }

    public static void glHint(int target, int mode) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_HINT, target, mode);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_HINT, target, mode, 0, 0,
                () -> org.lwjgl.opengl.GL11.glHint(target, mode));
    }

    public static void glDepthMask(boolean flag) {
        BridgeSupport.simulatedState().onDepthMask(flag);
        BridgeSupport.enqueueState(StateDedup.TYPE_DEPTH_MASK, flag ? 1 : 0, 0, 0, 0,
                () -> org.lwjgl.opengl.GL11.glDepthMask(flag));
    }

    public static void glDepthFunc(int func) {
        BridgeSupport.simulatedState().onDepthFunc(func);
        BridgeSupport.enqueueState(StateDedup.TYPE_DEPTH_FUNC, func, 0, 0, 0,
                () -> org.lwjgl.opengl.GL11.glDepthFunc(func));
    }

    public static void glDepthRange(double zNear, double zFar) {
        BridgeSupport.simulatedState().onDepthRange(zNear, zFar);
        final long nearBits = Double.doubleToRawLongBits(zNear);
        final long farBits = Double.doubleToRawLongBits(zFar);
        BridgeSupport.enqueueState(StateDedup.TYPE_DEPTH_RANGE,
                (int) (nearBits >>> 32), (int) nearBits,
                (int) (farBits >>> 32), (int) farBits,
                () -> org.lwjgl.opengl.GL11.glDepthRange(zNear, zFar));
    }

    public static void glCullFace(int mode) {
        BridgeSupport.simulatedState().onCullFace(mode);
        BridgeSupport.enqueueState(StateDedup.TYPE_CULL_FACE, mode, 0, 0, 0,
                () -> org.lwjgl.opengl.GL11.glCullFace(mode));
    }

    public static void glFrontFace(int mode) {
        BridgeSupport.simulatedState().onFrontFace(mode);
        BridgeSupport.enqueueState(StateDedup.TYPE_FRONT_FACE, mode, 0, 0, 0,
                () -> org.lwjgl.opengl.GL11.glFrontFace(mode));
    }

    public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onColorMask(red, green, blue, alpha);
        final int r = red ? 1 : 0;
        final int g = green ? 1 : 0;
        final int b = blue ? 1 : 0;
        final int a = alpha ? 1 : 0;
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_COLOR_MASK, r, g, b, a);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_COLOR_MASK, r, g, b, a, () -> {
            org.lwjgl.opengl.GL11.glColorMask(red, green, blue, alpha);
            BridgeSupport.onExecutedColorMask(red, green, blue, alpha);
        });
    }

    public static void glStencilFunc(int func, int ref, int mask) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onStencilFunc(func, ref, mask);
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_STENCIL_FUNC, func, ref, mask, 0);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_STENCIL_FUNC, func, ref, mask, 0,
                () -> {
                    org.lwjgl.opengl.GL11.glStencilFunc(func, ref, mask);
                    BridgeSupport.onExecutedStencilFunc(func, ref, mask);
                });
    }

    public static void glStencilOp(int fail, int zfail, int zpass) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onStencilOp(fail, zfail, zpass);
        if (BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_STENCIL_OP, fail, zfail, zpass, 0);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_STENCIL_OP, fail, zfail, zpass, 0,
                () -> {
                    org.lwjgl.opengl.GL11.glStencilOp(fail, zfail, zpass);
                    BridgeSupport.onExecutedStencilOp(fail, zfail, zpass);
                });
    }

    public static void glStencilMask(int mask) {
        BridgeSupport.simulatedState().onStencilMask(mask);
        BridgeSupport.enqueueState(StateDedup.TYPE_STENCIL_MASK, mask, 0, 0, 0,
                () -> {
                    org.lwjgl.opengl.GL11.glStencilMask(mask);
                    BridgeSupport.onExecutedStencilMask(mask);
                });
    }

    public static void glScissor(int x, int y, int width, int height) {
        BridgeSupport.simulatedState().onScissor(x, y, width, height);
        BridgeSupport.enqueueState(StateDedup.TYPE_SCISSOR, x, y, width, height,
                () -> org.lwjgl.opengl.GL11.glScissor(x, y, width, height));
    }

    public static void glViewport(int x, int y, int width, int height) {
        BridgeSupport.simulatedState().onViewport(x, y, width, height);
        BridgeSupport.enqueueState(StateDedup.TYPE_VIEWPORT, x, y, width, height,
                () -> org.lwjgl.opengl.GL11.glViewport(x, y, width, height));
    }

    public static void glClear(int mask) {
        final boolean clearsDefaultColor = (mask & org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT) != 0
                && BridgeSupport.framebufferBinding() == 0;
        final boolean clearsStencil = (mask & org.lwjgl.opengl.GL11.GL_STENCIL_BUFFER_BIT) != 0;
        if (clearsDefaultColor || clearsStencil) {
            BridgeSupport.enqueue(() -> {
                org.lwjgl.opengl.GL11.glClear(mask);
                if (clearsDefaultColor) {
                    Display.onDefaultColorBufferCleared();
                }
                if (clearsStencil) {
                    BridgeSupport.executionState().stateTracker().onLegacyClearStencilBuffer();
                }
            });
            return;
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glClear(mask));
    }

    public static void glClearColor(float red, float green, float blue, float alpha) {
        BridgeSupport.simulatedState().onClearColor(red, green, blue, alpha);
        BridgeSupport.enqueueState(StateDedup.TYPE_CLEAR_COLOR,
                Float.floatToRawIntBits(red), Float.floatToRawIntBits(green),
                Float.floatToRawIntBits(blue), Float.floatToRawIntBits(alpha),
                () -> org.lwjgl.opengl.GL11.glClearColor(red, green, blue, alpha));
    }

    public static void glClearStencil(int s) {
        BridgeSupport.simulatedState().onClearStencil(s);
        BridgeSupport.enqueueState(StateDedup.TYPE_CLEAR_STENCIL, s, 0, 0, 0,
                () -> {
                    org.lwjgl.opengl.GL11.glClearStencil(s);
                    BridgeSupport.onExecutedClearStencil(s);
                });
    }

    public static void glClearDepth(double depth) {
        BridgeSupport.simulatedState().onClearDepth(depth);
        final long bits = Double.doubleToRawLongBits(depth);
        BridgeSupport.enqueueState(StateDedup.TYPE_CLEAR_DEPTH,
                (int) (bits >>> 32), (int) bits, 0, 0,
                () -> org.lwjgl.opengl.GL11.glClearDepth(depth));
    }

    public static void glPushAttrib(int mask) {
        BridgeSupport.simulatedState().onPushAttrib(mask);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glPushAttrib(mask);
            BridgeSupport.onExecutedPushAttrib(mask);
        });
    }

    public static void glPopAttrib() {
        BridgeSupport.simulatedState().onPopAttrib();
        BridgeSupport.invalidateStateDedup();
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glPopAttrib();
            BridgeSupport.onExecutedPopAttrib();
        });
    }

    public static void glPushClientAttrib(int mask) {
        BridgeSupport.simulatedState().onPushClientAttrib(mask);
        // ARRAY_BUFFER 绑定随 CLIENT_VERTEX_ARRAY_BIT 压栈，录制侧与执行侧簿记同步恢复。
        BridgeSupport.pointerState().pushClientAttrib(mask);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glPushClientAttrib(mask);
            BridgeSupport.onExecutedPushClientAttrib(mask);
        });
    }

    public static void glPopClientAttrib() {
        BridgeSupport.simulatedState().onPopClientAttrib();
        BridgeSupport.pointerState().popClientAttrib();
        final String recordThread = Thread.currentThread().getName();
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glPopClientAttrib();
            BridgeSupport.onExecutedPopClientAttrib(recordThread);
        });
    }

    public static void glEnableClientState(int cap) {
        BridgeSupport.flushVertexStream();
        BridgeSupport.pointerState().setClientStateEnabled(cap, true);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glEnableClientState(cap));
    }

    public static void glDisableClientState(int cap) {
        BridgeSupport.flushVertexStream();
        BridgeSupport.pointerState().setClientStateEnabled(cap, false);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glDisableClientState(cap));
    }

    public static void glVertexPointer(int size, int stride, DoubleBuffer buffer) {
        BridgeSupport.pointerState().setVertex(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.VERTEX,
                size, org.lwjgl.opengl.GL11.GL_DOUBLE, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glVertexPointer(int size, int stride, FloatBuffer buffer) {
        BridgeSupport.pointerState().setVertex(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.VERTEX,
                size, org.lwjgl.opengl.GL11.GL_FLOAT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glVertexPointer(int size, int stride, IntBuffer buffer) {
        BridgeSupport.pointerState().setVertex(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.VERTEX,
                size, org.lwjgl.opengl.GL11.GL_INT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glVertexPointer(int size, int stride, ShortBuffer buffer) {
        BridgeSupport.pointerState().setVertex(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.VERTEX,
                size, org.lwjgl.opengl.GL11.GL_SHORT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glVertexPointer(int size, int type, int stride, ByteBuffer buffer) {
        BridgeSupport.pointerState().setVertex(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.VERTEX,
                size, type, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glVertexPointer(int size, int type, int stride, long offset) {
        ClientPointerState state = BridgeSupport.pointerState();
        state.setVertex(
                PointerSnapshot.ofOffset(PointerSnapshot.Kind.VERTEX, size, type, stride, offset,
                        state.arrayBufferBinding()));
    }

    public static void glColorPointer(int size, int stride, DoubleBuffer buffer) {
        BridgeSupport.pointerState().setColor(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.COLOR,
                size, org.lwjgl.opengl.GL11.GL_DOUBLE, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glColorPointer(int size, int stride, FloatBuffer buffer) {
        BridgeSupport.pointerState().setColor(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.COLOR,
                size, org.lwjgl.opengl.GL11.GL_FLOAT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glColorPointer(int size, boolean unsigned, int stride, ByteBuffer buffer) {
        BridgeSupport.pointerState().setColor(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.COLOR,
                size, unsigned ? org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE : org.lwjgl.opengl.GL11.GL_BYTE,
                stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glColorPointer(int size, int type, int stride, ByteBuffer buffer) {
        BridgeSupport.pointerState().setColor(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.COLOR,
                size, type, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glColorPointer(int size, int type, int stride, long offset) {
        ClientPointerState state = BridgeSupport.pointerState();
        state.setColor(
                PointerSnapshot.ofOffset(PointerSnapshot.Kind.COLOR, size, type, stride, offset,
                        state.arrayBufferBinding()));
    }

    public static void glTexCoordPointer(int size, int stride, DoubleBuffer buffer) {
        BridgeSupport.pointerState().setTexCoord(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.TEX_COORD,
                size, org.lwjgl.opengl.GL11.GL_DOUBLE, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glTexCoordPointer(int size, int stride, FloatBuffer buffer) {
        BridgeSupport.pointerState().setTexCoord(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.TEX_COORD,
                size, org.lwjgl.opengl.GL11.GL_FLOAT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glTexCoordPointer(int size, int stride, IntBuffer buffer) {
        BridgeSupport.pointerState().setTexCoord(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.TEX_COORD,
                size, org.lwjgl.opengl.GL11.GL_INT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glTexCoordPointer(int size, int stride, ShortBuffer buffer) {
        BridgeSupport.pointerState().setTexCoord(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.TEX_COORD,
                size, org.lwjgl.opengl.GL11.GL_SHORT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glTexCoordPointer(int size, int type, int stride, ByteBuffer buffer) {
        BridgeSupport.pointerState().setTexCoord(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.TEX_COORD,
                size, type, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glTexCoordPointer(int size, int type, int stride, long offset) {
        ClientPointerState state = BridgeSupport.pointerState();
        state.setTexCoord(
                PointerSnapshot.ofOffset(PointerSnapshot.Kind.TEX_COORD, size, type, stride, offset,
                        state.arrayBufferBinding()));
    }

    public static void glNormalPointer(int stride, DoubleBuffer buffer) {
        BridgeSupport.pointerState().setNormal(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.NORMAL,
                0, org.lwjgl.opengl.GL11.GL_DOUBLE, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glNormalPointer(int stride, FloatBuffer buffer) {
        BridgeSupport.pointerState().setNormal(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.NORMAL,
                0, org.lwjgl.opengl.GL11.GL_FLOAT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glNormalPointer(int stride, IntBuffer buffer) {
        BridgeSupport.pointerState().setNormal(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.NORMAL,
                0, org.lwjgl.opengl.GL11.GL_INT, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glNormalPointer(int type, ByteBuffer buffer) {
        BridgeSupport.pointerState().setNormal(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.NORMAL,
                0, type, 0, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glNormalPointer(int type, int stride, ByteBuffer buffer) {
        BridgeSupport.pointerState().setNormal(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.NORMAL,
                0, type, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glNormalPointer(int type, int stride, long offset) {
        ClientPointerState state = BridgeSupport.pointerState();
        state.setNormal(
                PointerSnapshot.ofOffset(PointerSnapshot.Kind.NORMAL, 0, type, stride, offset,
                        state.arrayBufferBinding()));
    }

    /**
     * interleaved 使已记录的离散 pointer 快照失效（简化语义见 ClientPointerState）。
     */
    public static void glInterleavedArrays(int format, int stride, ByteBuffer buffer) {
        BridgeSupport.pointerState().setInterleaved(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.INTERLEAVED,
                format, 0, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glInterleavedArrays(int format, int stride, DoubleBuffer buffer) {
        BridgeSupport.pointerState().setInterleaved(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.INTERLEAVED,
                format, 0, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glInterleavedArrays(int format, int stride, FloatBuffer buffer) {
        BridgeSupport.pointerState().setInterleaved(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.INTERLEAVED,
                format, 0, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glInterleavedArrays(int format, int stride, IntBuffer buffer) {
        BridgeSupport.pointerState().setInterleaved(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.INTERLEAVED,
                format, 0, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glInterleavedArrays(int format, int stride, ShortBuffer buffer) {
        BridgeSupport.pointerState().setInterleaved(PointerSnapshot.ofBuffer(PointerSnapshot.Kind.INTERLEAVED,
                format, 0, stride, BridgeSupport.pool().snapshot(buffer)));
    }

    public static void glDrawArrays(int mode, int first, int count) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawArrays(mode, first, count, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glDrawElements(int mode, ByteBuffer indices) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawElementsSnapshot(mode, BridgeSupport.pool().snapshot(indices),
                DrawCommand.VIEW_BYTE, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glDrawElements(int mode, IntBuffer indices) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawElementsSnapshot(mode, BridgeSupport.pool().snapshot(indices),
                DrawCommand.VIEW_INT, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glDrawElements(int mode, ShortBuffer indices) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawElementsSnapshot(mode, BridgeSupport.pool().snapshot(indices),
                DrawCommand.VIEW_SHORT, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glDrawElements(int mode, int count, int type, long offset) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawElementsOffset(mode, count, type, offset, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glBindTexture(int target, int texture) {
        RecordingContext ctx = BridgeSupport.recordingContext();
        ctx.simulatedState.onBindTexture(target, texture);
        if (texture > 0) {
            BridgeSupport.onSharedTextureCreated(texture);
            BridgeSupport.onSharedTextureTarget(target, texture);
        }
        if (target == org.lwjgl.opengl.GL11.GL_TEXTURE_2D && BridgeSupport.shouldStreamStateOps(ctx)) {
            BridgeSupport.streamStateOp(ctx, StateDedup.TYPE_BIND_TEXTURE, target, texture);
            return;
        }
        BridgeSupport.enqueueState(StateDedup.TYPE_BIND_TEXTURE, target, texture, 0, 0, () -> {
            org.lwjgl.opengl.GL11.glBindTexture(target, texture);
            BridgeSupport.onExecutedBindTexture(target, texture);
        });
    }

    public static int glGenTextures() {
        final int texture = BridgeSupport.acquireTextureId();
        BridgeSupport.simulatedState().onGenTexture(texture);
        BridgeSupport.onSharedTextureCreated(texture);
        return texture;
    }

    public static void glGenTextures(IntBuffer textures) {
        final int base = textures.position();
        final int count = textures.remaining();
        BridgeSupport.acquireTextureIds(textures, base, count);
        final SimulatedGlState sim = BridgeSupport.simulatedState();
        for (int i = base; i < base + count; i++) {
            final int id = textures.get(i);
            sim.onGenTexture(id);
            BridgeSupport.onSharedTextureCreated(id);
        }
    }

    public static void glDeleteTextures(int texture) {
        BridgeSupport.simulatedState().onDeleteTexture(texture);
        BridgeSupport.onSharedTextureDeleted(texture);
        BridgeSupport.onDeleteTexture(texture);
        BridgeSupport.enqueue(() -> {
            TextureDeleteNotifier.notifyBeforeDelete(texture);
            org.lwjgl.opengl.GL11.glDeleteTextures(texture);
            BridgeSupport.onExecutedDeleteTexture(texture);
        });
    }

    public static void glDeleteTextures(IntBuffer textures) {
        // 绝对读取遍历，不改动 buffer 位置；删除后各单元绑定簿记清零
        final SimulatedGlState sim = BridgeSupport.simulatedState();
        for (int i = textures.position(); i < textures.limit(); i++) {
            final int id = textures.get(i);
            sim.onDeleteTexture(id);
            BridgeSupport.onSharedTextureDeleted(id);
        }
        BridgeSupport.onDeleteTextures(textures);
        BridgeSupport.enqueueSnapshot(textures, snapshot -> {
            final IntBuffer view = snapshot.asIntBuffer();
            final int count = view.remaining();
            TextureDeleteNotifier.notifyBeforeDelete(view);
            org.lwjgl.opengl.GL11.glDeleteTextures(view);
            for (int i = 0; i < count; i++) {
                BridgeSupport.onExecutedDeleteTexture(view.get(i));
            }
        });
    }

    public static void glTexImage1D(int target, int level, int internalformat, int width,
                                    int border, int format, int type, @Nullable ByteBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexImage1D(
                    target, level, internalformat, width, border, format, type, (ByteBuffer) null));
        } else {
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexImage1D(
                    target, level, internalformat, width, border, format, type, snapshot));
        }
    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height,
                                    int border, int format, int type, @Nullable ByteBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, (ByteBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexImage2D", target, level, width, height, format, type, pixels, 0);
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, snapshot));
        }
    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height,
                                    int border, int format, int type, @Nullable DoubleBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, (DoubleBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexImage2D", target, level, width, height, format, type, pixels, 3);
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, snapshot.asDoubleBuffer()));
        }
    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height,
                                    int border, int format, int type, @Nullable FloatBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, (FloatBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexImage2D", target, level, width, height, format, type, pixels, 2);
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, snapshot.asFloatBuffer()));
        }
    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height,
                                    int border, int format, int type, @Nullable IntBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, (IntBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexImage2D", target, level, width, height, format, type, pixels, 2);
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, snapshot.asIntBuffer()));
        }
    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height,
                                    int border, int format, int type, @Nullable ShortBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, (ShortBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexImage2D", target, level, width, height, format, type, pixels, 1);
            BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexImage2D(
                    target, level, internalformat, width, height, border, format, type, snapshot.asShortBuffer()));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glTexSubImage2D 标注 @Nullable，需保留原版传 null 像素指针的兼容行为。
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                                       int format, int type, @Nullable ByteBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, (ByteBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexSubImage2D", target, level, width, height, format, type, pixels, 0);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, snapshot));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glTexSubImage2D 标注 @Nullable，需保留原版传 null 像素指针的兼容行为。
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                                       int format, int type, @Nullable DoubleBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, (DoubleBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexSubImage2D", target, level, width, height, format, type, pixels, 3);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, snapshot.asDoubleBuffer()));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glTexSubImage2D 标注 @Nullable，需保留原版传 null 像素指针的兼容行为。
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                                       int format, int type, @Nullable FloatBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, (FloatBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexSubImage2D", target, level, width, height, format, type, pixels, 2);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, snapshot.asFloatBuffer()));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glTexSubImage2D 标注 @Nullable，需保留原版传 null 像素指针的兼容行为。
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                                       int format, int type, @Nullable IntBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, (IntBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexSubImage2D", target, level, width, height, format, type, pixels, 2);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, snapshot.asIntBuffer()));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glTexSubImage2D 标注 @Nullable，需保留原版传 null 像素指针的兼容行为。
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                                       int format, int type, @Nullable ShortBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, (ShortBuffer) null));
        } else {
            TexImageStorageChecks.checkTexImage2D(
                    "glTexSubImage2D", target, level, width, height, format, type, pixels, 1);
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL11.glTexSubImage2D(
                    target, level, xoffset, yoffset, width, height, format, type, snapshot.asShortBuffer()));
        }
    }

    public static void glCopyTexImage2D(int target, int level, int internalformat,
                                        int x, int y, int width, int height, int border) {
        BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glCopyTexImage2D(
                target, level, internalformat, x, y, width, height, border));
    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height,
                                    int border, int format, int type, long pixels) {
        BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glTexImage2D(
                target, level, internalformat, width, height, border, format, type, pixels));
    }

    public static void glTexEnvf(int target, int pname, float param) {
        BridgeSupport.simulatedState().onTexEnv(target, pname, (int) param);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glTexEnvf(target, pname, param);
            BridgeSupport.onExecutedTexEnv(target, pname, (int) param);
        });
    }

    public static void glTexEnvi(int target, int pname, int param) {
        BridgeSupport.simulatedState().onTexEnv(target, pname, param);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glTexEnvi(target, pname, param);
            BridgeSupport.onExecutedTexEnv(target, pname, param);
        });
    }

    public static void glTexEnv(int target, int pname, FloatBuffer params) {
        BridgeSupport.simulatedState().onTexEnvBuffer(target, pname);
        BridgeSupport.enqueueSnapshot(params, snapshot -> {
            org.lwjgl.opengl.GL11.glTexEnv(target, pname, snapshot.asFloatBuffer());
            BridgeSupport.onExecutedTexEnvBuffer(target, pname);
        });
    }

    public static void glTexEnv(int target, int pname, IntBuffer params) {
        BridgeSupport.simulatedState().onTexEnvBuffer(target, pname);
        BridgeSupport.enqueueSnapshot(params, snapshot -> {
            org.lwjgl.opengl.GL11.glTexEnv(target, pname, snapshot.asIntBuffer());
            BridgeSupport.onExecutedTexEnvBuffer(target, pname);
        });
    }

    /**
     * 已簿记纹理的 level 0 属性在主线程本地读取，其余情况阻塞查询。
     */
    public static int glGetTexLevelParameteri(int target, int level, int pname) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final Integer simulated = BridgeSupport.simulatedState().getTexLevelParam(target, level, pname);
            if (simulated != null) {
                return simulated;
            }
        }
        return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetTexLevelParameteri(target, level, pname));
    }

    public static void glPixelStorei(int pname, int param) {
        BridgeSupport.simulatedState().onPixelStorei(pname, param);
        BridgeSupport.enqueueState(StateDedup.TYPE_PIXEL_STOREI, pname, param, 0, 0,
                () -> org.lwjgl.opengl.GL11.glPixelStorei(pname, param));
    }

    public static void glPixelStoref(int pname, float param) {
        BridgeSupport.simulatedState().onPixelStorei(pname, Math.round(param));
        BridgeSupport.invalidateStateDedup();
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glPixelStoref(pname, param));
    }

    public static void glPrioritizeTextures(IntBuffer textures, FloatBuffer priorities) {
        ByteBuffer textureSnapshot = BridgeSupport.pool().snapshot(textures);
        ByteBuffer prioritySnapshot = BridgeSupport.pool().snapshot(priorities);
        BridgeSupport.enqueue(() -> {
            try {
                org.lwjgl.opengl.GL11.glPrioritizeTextures(
                        textureSnapshot.asIntBuffer(), prioritySnapshot.asFloatBuffer());
            } finally {
                BridgeSupport.releaseSnapshot(textureSnapshot);
                BridgeSupport.releaseSnapshot(prioritySnapshot);
            }
        });
    }

    /**
     * 显示列表编译期间逐指令回放，防止列表引用复用的客户端数组。
     */
    public static void glNewList(int list, int mode) {
        RecordingContext context = BridgeSupport.recordingContext();
        context.stateDedup.invalidate();
        if (context.auxNative) {
            BridgeSupport.enqueue(context, () -> org.lwjgl.opengl.GL11.glNewList(list, mode));
            return;
        }
        context.simulatedState.onNewList(list, mode);
        Object contextToken = BridgeSupport.mainGlContextToken();
        BridgeSupport.enqueue(context, () -> {
            org.lwjgl.opengl.GL11.glNewList(list, mode);
            BridgeSupport.onDisplayListCompileStart();
            BridgeSupport.onExecutedNewList(list, mode);
        });
        context.displayListContextToken = contextToken;
    }

    public static void glEndList() {
        RecordingContext context = BridgeSupport.recordingContext();
        context.stateDedup.invalidate();
        if (context.auxNative) {
            BridgeSupport.enqueue(context, org.lwjgl.opengl.GL11::glEndList);
            return;
        }
        context.simulatedState.onEndList();
        BridgeSupport.enqueue(context, () -> {
            org.lwjgl.opengl.GL11.glEndList();
            BridgeSupport.onExecutedEndList();
            BridgeSupport.onDisplayListCompileEnd();
        });
        context.displayListContextToken = null;
    }

    public static void glListBase(int base) {
        BridgeSupport.simulatedState().onListBase(base);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glListBase(base);
            BridgeSupport.onExecutedListBase(base);
        });
    }

    public static void glCallList(int list) {
        BridgeSupport.simulatedState().onCallList(list);
        BridgeSupport.invalidateStateDedup();
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glCallList(list);
            BridgeSupport.onExecutedCallList(list);
        });
    }

    public static void glCallLists(ByteBuffer lists) {
        BridgeSupport.simulatedState().onCallLists(lists);
        BridgeSupport.invalidateStateDedup();
        BridgeSupport.enqueueSnapshot(lists, snapshot -> {
            org.lwjgl.opengl.GL11.glCallLists(snapshot);
            BridgeSupport.onExecutedCallLists(snapshot);
        });
    }

    public static void glCallLists(IntBuffer lists) {
        BridgeSupport.simulatedState().onCallLists(lists);
        BridgeSupport.invalidateStateDedup();
        BridgeSupport.enqueueSnapshot(lists, snapshot -> {
            final IntBuffer intBuf = snapshot.asIntBuffer();
            org.lwjgl.opengl.GL11.glCallLists(intBuf);
            BridgeSupport.onExecutedCallLists(intBuf);
        });
    }

    public static void glCallLists(ShortBuffer lists) {
        BridgeSupport.simulatedState().onCallLists(lists);
        BridgeSupport.invalidateStateDedup();
        BridgeSupport.enqueueSnapshot(lists, snapshot -> {
            final ShortBuffer shortBuf = snapshot.asShortBuffer();
            org.lwjgl.opengl.GL11.glCallLists(shortBuf);
            BridgeSupport.onExecutedCallLists(shortBuf);
        });
    }

    public static void glDeleteLists(int list, int range) {
        BridgeSupport.simulatedState().onDeleteLists(list, range);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL11.glDeleteLists(list, range);
            BridgeSupport.onExecutedDeleteLists(list, range);
        });
    }

    public static int glGetInteger(int pname) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Integer simulated = sim.getInteger(pname);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetInteger", pname);
            }
            final int authoritative = BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetInteger(pname));
            sim.adoptInteger(pname, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetInteger(pname));
    }

    public static void glGetInteger(int pname, IntBuffer params) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getInteger(pname, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetIntegerBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillInts(params, 16,
                    buf -> org.lwjgl.opengl.GL11.glGetInteger(pname, buf)));
            adoptIntBufferResult(sim, pname, params, base);
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillInts(params, 16,
                buf -> org.lwjgl.opengl.GL11.glGetInteger(pname, buf)));
    }

    private static void adoptIntBufferResult(final SimulatedGlState sim, final int pname,
                                             final IntBuffer params, final int base) {
        final int rem = params.remaining();
        switch (pname) {
            case org.lwjgl.opengl.GL11.GL_VIEWPORT -> {
                if (rem >= 4) {
                    sim.adoptViewport(params.get(base), params.get(base + 1), params.get(base + 2), params.get(base + 3));
                }
            }
            case org.lwjgl.opengl.GL11.GL_SCISSOR_BOX -> {
                if (rem >= 4) {
                    sim.adoptScissorBox(params.get(base), params.get(base + 1), params.get(base + 2), params.get(base + 3));
                }
            }
            case org.lwjgl.opengl.GL11.GL_COLOR_WRITEMASK -> {
                if (rem >= 4) {
                    sim.adoptColorMask(params.get(base) != 0, params.get(base + 1) != 0,
                            params.get(base + 2) != 0, params.get(base + 3) != 0);
                }
            }
            case org.lwjgl.opengl.GL11.GL_POLYGON_MODE -> {
                if (rem >= 2) {
                    sim.adoptPolygonMode(params.get(base), params.get(base + 1));
                }
            }
            case org.lwjgl.opengl.GL11.GL_MAX_VIEWPORT_DIMS -> {
                if (rem >= 2) {
                    sim.adoptInt2Constant(pname, params.get(base), params.get(base + 1));
                }
            }
            default -> {
                if (rem >= 1) {
                    sim.adoptInteger(pname, params.get(base));
                }
            }
        }
    }

    public static float glGetFloat(int pname) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Float simulated = sim.getFloat(pname);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetFloat", pname);
            }
            final float authoritative = BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetFloat(pname));
            sim.adoptFloat(pname, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetFloat(pname));
    }

    public static void glGetFloat(int pname, FloatBuffer params) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getFloat(pname, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetFloatBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillFloats(params, 16,
                    buf -> org.lwjgl.opengl.GL11.glGetFloat(pname, buf)));
            adoptFloatBufferResult(sim, pname, params, base);
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillFloats(params, 16,
                buf -> org.lwjgl.opengl.GL11.glGetFloat(pname, buf)));
    }

    private static void adoptFloatBufferResult(final SimulatedGlState sim, final int pname,
                                               final FloatBuffer params, final int base) {
        final int rem = params.remaining();
        switch (pname) {
            case org.lwjgl.opengl.GL14.GL_BLEND_COLOR -> {
                if (rem >= 4) {
                    sim.adoptBlendColor(params.get(base), params.get(base + 1), params.get(base + 2), params.get(base + 3));
                }
            }
            case org.lwjgl.opengl.GL11.GL_COLOR_CLEAR_VALUE -> {
                if (rem >= 4) {
                    sim.adoptClearColor(params.get(base), params.get(base + 1), params.get(base + 2), params.get(base + 3));
                }
            }
            case org.lwjgl.opengl.GL11.GL_DEPTH_RANGE -> {
                if (rem >= 2) {
                    sim.adoptDepthRange(params.get(base), params.get(base + 1));
                }
            }
            case org.lwjgl.opengl.GL12.GL_ALIASED_POINT_SIZE_RANGE,
                 org.lwjgl.opengl.GL12.GL_SMOOTH_POINT_SIZE_RANGE,
                 org.lwjgl.opengl.GL12.GL_ALIASED_LINE_WIDTH_RANGE,
                 org.lwjgl.opengl.GL12.GL_SMOOTH_LINE_WIDTH_RANGE,
                 org.lwjgl.opengl.GL41.GL_VIEWPORT_BOUNDS_RANGE -> {
                if (rem >= 2) {
                    sim.adoptFloat2Constant(pname, params.get(base), params.get(base + 1));
                }
            }
            default -> {
                if (rem >= 1) {
                    sim.adoptFloat(pname, params.get(base));
                }
            }
        }
    }

    public static double glGetDouble(int pname) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Double simulated = sim.getDouble(pname);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetDouble", pname);
            }
            final double authoritative = BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetDouble(pname));
            sim.adoptDouble(pname, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetDouble(pname));
    }

    public static void glGetDouble(int pname, DoubleBuffer params) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getDouble(pname, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetDoubleBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillDoubles(params, 16,
                    buf -> org.lwjgl.opengl.GL11.glGetDouble(pname, buf)));
            final int rem = params.remaining();
            if (pname == org.lwjgl.opengl.GL11.GL_DEPTH_RANGE && rem >= 2) {
                sim.adoptDepthRange(params.get(base), params.get(base + 1));
            } else if ((pname == org.lwjgl.opengl.GL12.GL_ALIASED_POINT_SIZE_RANGE
                    || pname == org.lwjgl.opengl.GL12.GL_SMOOTH_POINT_SIZE_RANGE
                    || pname == org.lwjgl.opengl.GL12.GL_ALIASED_LINE_WIDTH_RANGE
                    || pname == org.lwjgl.opengl.GL12.GL_SMOOTH_LINE_WIDTH_RANGE
                    || pname == org.lwjgl.opengl.GL41.GL_VIEWPORT_BOUNDS_RANGE) && rem >= 2) {
                sim.adoptFloat2Constant(pname, (float) params.get(base), (float) params.get(base + 1));
            } else if (pname == org.lwjgl.opengl.GL14.GL_BLEND_COLOR && rem >= 4) {
                sim.adoptBlendColor((float) params.get(base), (float) params.get(base + 1),
                        (float) params.get(base + 2), (float) params.get(base + 3));
            } else if (pname == org.lwjgl.opengl.GL11.GL_COLOR_CLEAR_VALUE && rem >= 4) {
                sim.adoptClearColor((float) params.get(base), (float) params.get(base + 1),
                        (float) params.get(base + 2), (float) params.get(base + 3));
            } else if (rem >= 1) {
                sim.adoptDouble(pname, params.get(base));
            }
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillDoubles(params, 16,
                buf -> org.lwjgl.opengl.GL11.glGetDouble(pname, buf)));
    }

    public static boolean glGetBoolean(int pname) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Boolean simulated = sim.getBooleanConverted(pname);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetBoolean", pname);
            }
            final boolean authoritative = BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetBoolean(pname));
            sim.adoptBoolean(pname, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetBoolean(pname));
    }

    public static void glGetBoolean(int pname, ByteBuffer params) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getBoolean(pname, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetBooleanBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillBooleans(params, 16,
                    buf -> org.lwjgl.opengl.GL11.glGetBoolean(pname, buf)));
            if (pname == org.lwjgl.opengl.GL11.GL_COLOR_WRITEMASK && params.remaining() >= 4) {
                sim.adoptColorMask(
                        params.get(base) != 0, params.get(base + 1) != 0,
                        params.get(base + 2) != 0, params.get(base + 3) != 0);
            } else if (params.remaining() >= 1) {
                sim.adoptBoolean(pname, params.get(base) != 0);
            }
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillBooleans(params, 16,
                buf -> org.lwjgl.opengl.GL11.glGetBoolean(pname, buf)));
    }

    /**
     * 上下文内不变的五类字符串首次阻塞查询后缓存，其他 pname 不缓存。
     */
    public static @Nullable String glGetString(int name) {
        int slot = switch (name) {
            case org.lwjgl.opengl.GL11.GL_VENDOR -> 0;
            case org.lwjgl.opengl.GL11.GL_RENDERER -> 1;
            case org.lwjgl.opengl.GL11.GL_VERSION -> 2;
            case org.lwjgl.opengl.GL11.GL_EXTENSIONS -> 3;
            case org.lwjgl.opengl.GL20.GL_SHADING_LANGUAGE_VERSION -> 4;
            default -> -1;
        };
        if (slot < 0) {
            return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetString(name));
        }
        String cached = STRING_CACHE.get(slot);
        if (cached != null) {
            return cached;
        }
        String value = BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glGetString(name));
        STRING_CACHE.set(slot, value);
        return value;
    }

    public static boolean glIsEnabled(int cap) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final Boolean simulated = BridgeSupport.simulatedState().getBoolean(cap);
            if (simulated != null) {
                return simulated;
            }
            BridgeSupport.recordBlockingGlPname("glIsEnabled", cap);
            final boolean authoritative = BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glIsEnabled(cap));
            BridgeSupport.simulatedState().adoptBoolean(cap, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL11.glIsEnabled(cap));
    }

    /**
     * 主线程先查询跨线程共享句柄表与本地状态，未命中且存在跨线程活动时回退阻塞查询并回填。
     */
    public static boolean glIsTexture(int texture) {
        return BridgeSupport.queryIsTexture(texture);
    }

    public static void glDrawBuffer(int mode) {
        BridgeSupport.simulatedState().onDrawBuffer(mode);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL11.glDrawBuffer(mode));
    }

}
