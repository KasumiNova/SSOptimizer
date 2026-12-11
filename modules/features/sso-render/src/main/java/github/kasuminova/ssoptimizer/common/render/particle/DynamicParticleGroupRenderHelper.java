package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;

import java.util.Iterator;
import java.util.LinkedList;

/**
 * {@code DynamicParticleGroup} 的渲染与就地推进辅助；放在非 Mixin 类中以统一接受
 * {@code RenderThreadRedirectTransformer} 对 GL11 调用的自动重定向。
 */
public final class DynamicParticleGroupRenderHelper {

    public static final String CULL_MARGIN_PROPERTY = "ssoptimizer.render.particle.cull.margin";
    private static final float DEFAULT_CULL_MARGIN = 1024.0f;

    private static final Logger LOGGER = Logger.getLogger(DynamicParticleGroupRenderHelper.class);
    private static final float CULL_MARGIN = parseCullMargin(CULL_MARGIN_PROPERTY, DEFAULT_CULL_MARGIN);

    private DynamicParticleGroupRenderHelper() {
    }

    public static void renderRing(ParticleRingBuffer ring, float dx, float dy) {
        int size = ring.size();
        if (size == 0) {
            return;
        }

        ViewportAPI viewport = resolveCombatCullViewport(dx, dy);
        if (viewport == null) {
            BaseParticle first = ring.get(0);
            GL11.glPushMatrix();
            GL11.glTranslatef(dx, dy, 0.0f);
            first.preBatch();
            for (int i = 0; i < size; i++) {
                ring.get(i).render();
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
        for (int i = 0; i < size; i++) {
            BaseParticle particle = ring.get(i);
            if (!ParticleRingBuffer.isParticleVisible(
                    particle.getX(), particle.getY(), dx, dy,
                    viewMinX, viewMinY, viewMaxX, viewMaxY, margin)) {
                continue;
            }
            if (batchAnchor == null) {
                batchAnchor = ring.get(0);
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

    private static ViewportAPI resolveCombatCullViewport(float dx, float dy) {
        if (CULL_MARGIN <= 0.0f || dx != 0.0f || dy != 0.0f || GLListManager.buildingList) {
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

    private static float parseCullMargin(String property, float fallback) {
        String raw = System.getProperty(property);
        if (raw == null || raw.isEmpty()) {
            return fallback;
        }
        try {
            float parsed = Float.parseFloat(raw.trim());
            if (!Float.isNaN(parsed) && !Float.isInfinite(parsed)) {
                return parsed;
            }
            LOGGER.warn("[SSOptimizer] " + property + " 取值 \"" + raw + "\" 非有限浮点，按默认 " + fallback + " 处理");
        } catch (NumberFormatException e) {
            LOGGER.warn("[SSOptimizer] " + property + " 取值 \"" + raw + "\" 无法解析，按默认 " + fallback + " 处理", e);
        }
        return fallback;
    }
}
