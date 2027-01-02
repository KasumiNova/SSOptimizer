package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.draw.GluSphereMeshCache;
import org.lwjgl.util.glu.Sphere;

/**
 * 将 System 类加载器中的 GLU 调用提交到渲染线程，供字节码重定向入口使用。
 */
public final class GluSupport {

    private GluSupport() {
    }

    /**
     * 满足加速条件时在调用线程捕获球体配置快照并走单位球 VBO 缓存绘制，不跨线程持有 {@code Sphere} 实例；
     * 非 {@code GLU_FILL}、{@code GLU_FLAT}、辅助上下文或显示列表录制期间回退原版 {@code sphere.draw}。
     */
    public static void enqueueSphereDraw(final Sphere sphere, final float radius,
                                         final int slices, final int stacks) {
        final int drawStyle = sphere.getDrawStyle();
        final int normals = sphere.getNormals();
        final int orientation = sphere.getOrientation();
        final boolean textureFlag = sphere.getTextureFlag();
        final RecordingContext ctx = BridgeSupport.recordingContext();
        if (!ctx.auxNative
                && !ctx.isRecordingDisplayList()
                && !BridgeSupport.isCompilingDisplayList()
                && GluSphereMeshCache.canAccelerate(drawStyle, normals, slices, stacks, radius)) {
            BridgeSupport.enqueue(ctx, () -> GluSphereMeshCache.drawOnRenderThread(
                    radius, slices, stacks, normals, orientation, textureFlag));
            return;
        }
        BridgeSupport.enqueue(ctx, () -> sphere.draw(radius, slices, stacks));
    }

}
