package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import github.kasuminova.ssoptimizer.bridge.state.RetainedListManager;
import org.lwjgl.opengl.GL11;

import java.util.Iterator;
import java.util.LinkedList;

/**
 * {@code DynamicParticleGroup} 的渲染与就地推进辅助；放在非 Mixin 类中以统一接受
 * {@code RenderThreadRedirectTransformer} 对 GL11 调用的自动重定向。
 */
public final class DynamicParticleGroupRenderHelper {
    static final float CULL_MARGIN = 1024.0f;

    private DynamicParticleGroupRenderHelper() {
    }

    public static void renderRing(ParticleRingBuffer ring, float dx, float dy) {
        int size = ring.size();
        if (size == 0) {
            return;
        }
        ViewportAPI viewport = resolveCombatCullViewport(dx, dy);
        if (ParticleParallelCoordinator.tryRenderSingleGroupParallel(ring, dx, dy, viewport)) {
            return;
        }
        renderRingSerial(ring, dx, dy, viewport);
    }

    static void renderRingSerial(ParticleRingBuffer ring, float dx, float dy, ViewportAPI viewport) {
        int size = ring.size();
        if (size == 0) {
            return;
        }
        BaseParticle[] arr = ring.rawElements();
        int head = ring.rawHead();
        int firstEnd = Math.min(arr.length, head + size);
        int secondEnd = size - (firstEnd - head);

        if (viewport == null) {
            BaseParticle first = arr[head];
            GL11.glPushMatrix();
            GL11.glTranslatef(dx, dy, 0.0f);
            first.preBatch();
            for (int i = head; i < firstEnd; i++) {
                arr[i].render();
            }
            for (int i = 0; i < secondEnd; i++) {
                arr[i].render();
            }
            first.postBatch();
            GL11.glTranslatef(-dx, -dy, 0.0f);
            GL11.glPopMatrix();
            return;
        }

        float viewMinX = viewport.getLLX();
        float viewMinY = viewport.getLLY();
        float viewMaxX = viewMinX + viewport.getVisibleWidth();
        float viewMaxY = viewMinY + viewport.getVisibleHeight();
        float margin = CULL_MARGIN;

        BaseParticle batchAnchor = null;
        for (int i = head; i < firstEnd; i++) {
            BaseParticle particle = arr[i];
            if (!ParticleRingBuffer.isParticleVisible(
                    particle.getX(), particle.getY(), dx, dy,
                    viewMinX, viewMinY, viewMaxX, viewMaxY, margin)) {
                continue;
            }
            if (batchAnchor == null) {
                batchAnchor = arr[head];
                GL11.glPushMatrix();
                GL11.glTranslatef(dx, dy, 0.0f);
                batchAnchor.preBatch();
            }
            particle.render();
        }
        for (int i = 0; i < secondEnd; i++) {
            BaseParticle particle = arr[i];
            if (!ParticleRingBuffer.isParticleVisible(
                    particle.getX(), particle.getY(), dx, dy,
                    viewMinX, viewMinY, viewMaxX, viewMaxY, margin)) {
                continue;
            }
            if (batchAnchor == null) {
                batchAnchor = arr[head];
                GL11.glPushMatrix();
                GL11.glTranslatef(dx, dy, 0.0f);
                batchAnchor.preBatch();
            }
            particle.render();
        }
        if (batchAnchor != null) {
            batchAnchor.postBatch();
            GL11.glTranslatef(-dx, -dy, 0.0f);
            GL11.glPopMatrix();
        }
    }

    public static void renderList(LinkedList<BaseParticle> particles, float dx, float dy) {
        if (particles == null || particles.isEmpty()) {
            return;
        }
        BaseParticle first = particles.get(0);
        GL11.glPushMatrix();
        GL11.glTranslatef(dx, dy, 0.0f);
        first.preBatch();
        for (BaseParticle particle : particles) {
            particle.render();
        }
        first.postBatch();
        GL11.glTranslatef(-dx, -dy, 0.0f);
        GL11.glPopMatrix();
    }

    public static void advanceListInPlace(LinkedList<BaseParticle> particles, float amount) {
        if (particles == null || particles.isEmpty()) {
            return;
        }
        Iterator<BaseParticle> iterator = particles.iterator();
        while (iterator.hasNext()) {
            BaseParticle particle = iterator.next();
            particle.advance(amount);
            if (particle.isExpired()) {
                iterator.remove();
            }
        }
    }

    static ViewportAPI resolveCombatCullViewport(float dx, float dy) {
        if (dx != 0.0f || dy != 0.0f || RetainedListManager.isRecordingList()) {
            return null;
        }
        if (Global.getCurrentState() != GameState.COMBAT) {
            return null;
        }
        CombatEngineAPI engine = Global.getCombatEngine();
        ViewportAPI viewport = engine != null ? engine.getViewport() : null;
        if (viewport == null
                || viewport.isEverythingNearViewport()
                || viewport.getVisibleWidth() <= 0.0f
                || viewport.getVisibleHeight() <= 0.0f) {
            return null;
        }
        return viewport;
    }
}
