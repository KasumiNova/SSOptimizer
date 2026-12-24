package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.batch.PointerSnapshot;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.CommandPool;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Vertices;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.EXTDirectStateAccess;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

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
        ContextCapabilities caps = GLContext.getCapabilities();
        if (!caps.GL_EXT_direct_state_access) {
            return false;
        }
        // 已绑定具名 VAO 时，重置客户端属性会切换并修改调用方未压栈的默认 VAO。
        return !(caps.OpenGL30 || caps.GL_ARB_vertex_array_object || caps.GL_APPLE_vertex_array_object)
                || GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING) == 0;
    }

    private void drawArrays(Vertices vertices, boolean smooth, boolean compiling) {
        ByteBuffer colors = vertices.colors();
        int count = vertices.positions().remaining() / 2;
        int initialBinding = BridgeSupport.executedArrayBufferBinding();
        int binding = initialBinding;
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            if (smooth) {
                EXTDirectStateAccess.glClientAttribDefaultEXT(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
                binding = 0;
            }
            binding = ClientArrayScratch.prepareArrayBufferForClientPointers(binding, normal);
            ClientArrayScratch.enableColorVertexTexCoordArrays();
            ClientArrayScratch.bindSeparatePointers(colors, vertices.positions(), vertices.texCoords());
            ClientArrayScratch.drawArrays(GL11.GL_QUADS, count, compiling);
        } finally {
            try {
                if (binding != initialBinding) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, initialBinding);
                }
            } finally {
                GL11.glPopClientAttrib();
            }
        }
        int last = colors.limit() - 4;
        GL11.glColor4ub(colors.get(last), colors.get(last + 1), colors.get(last + 2), colors.get(last + 3));
        if (smooth) {
            GL11.glTexCoord2f(1f, 0f);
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
        GL11.glBegin(GL11.GL_QUADS);
        try {
            for (int i = 0; i < count; i++) {
                if ((i & 3) == 0) {
                    int c = i * 4;
                    GL11.glColor4ub(colors.get(c), colors.get(c + 1), colors.get(c + 2), colors.get(c + 3));
                }
                GL11.glTexCoord2f(uv.get(i * 2), uv.get(i * 2 + 1));
                GL11.glVertex2f(positions.get(i * 2), positions.get(i * 2 + 1));
            }
        } finally {
            GL11.glEnd();
        }
    }
}
