package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.batch.LegacyFixedFunctionDraw;
import github.kasuminova.ssoptimizer.bridge.batch.PointerSnapshot;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.CommandPool;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Vertices;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

public final class ParticleBatchGl implements DiscardableGlCommand {
    private static final CommandPool<ParticleBatchGl> POOL = new CommandPool<>(ParticleBatchGl::new);
    private ParticleParameters params;
    private PointerSnapshot normal;

    private ParticleBatchGl() {
    }

    public static void submit(ParticleParameters params) {
        ParticleBatchGl command = POOL.acquire();
        command.params = params;
        command.normal = params.smooth() ? null : BridgeSupport.pointerState().retainNormal();
        GlDispatch.submit(command, GlDispatch.STATE_IMPACT_NONE);
    }

    @Override
    public void execute() {
        try {
            ClientArrayScratch.ensureLegacyDomain();
            Vertices vertices = params.expand();
            boolean smooth = params.smooth();
            boolean compiling = BridgeSupport.isCompilingDisplayList();
            if (smooth && (compiling || !canIsolateArrays())) {
                immediate(vertices);
            } else {
                drawArrays(vertices, smooth, compiling);
            }
        } finally {
            try {
                GlDispatch.onExternalGlStateChange();
            } finally {
                discard();
            }
        }
    }

    @Override
    public void discard() {
        if (normal != null) {
            normal.release();
            normal = null;
        }
        params.release();
        params = null;
        POOL.release(this);
    }

    private static boolean canIsolateArrays() {
        // 已绑定具名 VAO 时，重置客户端属性会切换并修改调用方未压栈的默认 VAO。
        return LegacyFixedFunctionDraw.canIsolateClientVertexArrays(BridgeSupport.executionState().boundVao());
    }

    private void drawArrays(Vertices vertices, boolean smooth, boolean compiling) {
        ByteBuffer colors = vertices.colors();
        int count = vertices.positions().remaining() / 2;
        LegacyFixedFunctionDraw.pushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            ClientArrayScratch.drawSeparateArrays(
                    GL11.GL_QUADS,
                    count,
                    vertices.positionBytes(),
                    vertices.positions(),
                    vertices.texCoordBytes(),
                    vertices.texCoords(),
                    colors,
                    true,
                    smooth,
                    true,
                    compiling,
                    normal);
        } finally {
            LegacyFixedFunctionDraw.popClientAttrib();
        }
        int last = colors.limit() - 4;
        LegacyFixedFunctionDraw.color4ub(colors.get(last), colors.get(last + 1), colors.get(last + 2), colors.get(last + 3));
        if (smooth) {
            LegacyFixedFunctionDraw.texCoord2f(1f, 0f);
        }
    }

    private static void immediate(Vertices vertices) {
        ByteBuffer colors = vertices.colors();
        FloatBuffer positions = vertices.positions(), uv = vertices.texCoords();
        int count = positions.remaining() / 2;
        if (NativeRuntime.isQueueGlReady()) {
            vertices.drawNativeImmediate();
            return;
        }
        LegacyFixedFunctionDraw.emitImmediateQuads2d(colors, positions, uv, count);
    }
}
