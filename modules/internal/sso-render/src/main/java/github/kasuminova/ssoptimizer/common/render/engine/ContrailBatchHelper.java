package github.kasuminova.ssoptimizer.common.render.engine;

import com.fs.graphics.TextureObject;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.ssoptimizer.bridge.opengl.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.runtime.RenderThreadMode;
import github.kasuminova.ssoptimizer.common.render.spritebatch.SpriteBatch;
import github.kasuminova.ssoptimizer.mixin.accessor.ContrailGroupAccessor;
import org.lwjgl.opengl.GL11;

import java.util.List;
import java.util.Map;

public final class ContrailBatchHelper {

    public static final String CULL_PROPERTY = "ssoptimizer.render.combatcontrail.cull";
    static final float CULL_PADDING = 64.0f;

    private static final boolean CULL_ENABLED =
            Boolean.parseBoolean(System.getProperty(CULL_PROPERTY, "true"));

    private ContrailBatchHelper() {
    }

    public static boolean renderContrails(Map<?, ?> groups, float alphaScale) {
        boolean queued = RenderThreadMode.isEnabled();
        if (queued ? !GlDispatch.canSubmitOwnedDraw() : GLListManager.buildingList) {
            return false;
        }

        boolean cullActive = false;
        float viewMinX = 0.0f;
        float viewMinY = 0.0f;
        float viewMaxX = 0.0f;
        float viewMaxY = 0.0f;
        if (CULL_ENABLED) {
            CombatEngineAPI engine = Global.getCombatEngine();
            ViewportAPI viewport = engine != null ? engine.getViewport() : null;
            if (viewport != null
                    && !viewport.isEverythingNearViewport()
                    && viewport.getVisibleWidth() > 0.0f
                    && viewport.getVisibleHeight() > 0.0f) {
                viewMinX = viewport.getLLX();
                viewMinY = viewport.getLLY();
                viewMaxX = viewMinX + viewport.getVisibleWidth();
                viewMaxY = viewMinY + viewport.getVisibleHeight();
                cullActive = true;
            }
        }

        SpriteBatch.getInstance().flushPending();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        boolean blendSet = false;
        EngineSlot.BlendMode activeBlend = null;
        TextureObject boundTexture = null;
        try (ContrailRecorder recorder = new ContrailRecorder(alphaScale,
                queued ? ContrailBatch::enqueue : ContrailBatch::drawDirect)) {
            for (Object value : groups.values()) {
                ContrailGroupAccessor group = (ContrailGroupAccessor) value;
                if (group == null) {
                    continue;
                }
                TextureObject texture = group.ssoptimizer$getTexture();
                List<Object> segments = group.ssoptimizer$getSegments();
                if (texture == null || segments == null || segments.size() <= 1) {
                    continue;
                }
                if (cullActive && value instanceof ContrailGroupBoundsBridge bounds
                        && bounds.ssoptimizer$isBoundsValid()
                        && isBoundsOutsideViewport(
                                bounds.ssoptimizer$getBoundsMinX(),
                                bounds.ssoptimizer$getBoundsMinY(),
                                bounds.ssoptimizer$getBoundsMaxX(),
                                bounds.ssoptimizer$getBoundsMaxY(),
                                bounds.ssoptimizer$getBoundsMaxHalfWidth(),
                                viewMinX, viewMinY, viewMaxX, viewMaxY)) {
                    continue;
                }
                EngineSlot.BlendMode blend = group.ssoptimizer$getBlendMode();
                boolean changeBlend = !blendSet || activeBlend != blend;
                if (changeBlend) {
                    recorder.flush();
                    GL11.glBlendFunc(GL11.GL_SRC_ALPHA,
                            blend == EngineSlot.BlendMode.GLOW ? GL11.GL_ONE : GL11.GL_ONE_MINUS_SRC_ALPHA);
                    blendSet = true;
                    activeBlend = blend;
                }
                if (texture != boundTexture) {
                    recorder.flush();
                    texture.bind();
                    boundTexture = texture;
                }
                recorder.capture(group, segments);
            }
            recorder.finish(queued);
        }
        return true;
    }

    static boolean isBoundsOutsideViewport(
            float minX, float minY, float maxX, float maxY, float maxHalfWidth,
            float viewMinX, float viewMinY, float viewMaxX, float viewMaxY
    ) {
        float pad = maxHalfWidth + CULL_PADDING;
        return (maxX + pad) < viewMinX
                || (minX - pad) > viewMaxX
                || (maxY + pad) < viewMinY
                || (minY - pad) > viewMaxY;
    }
}
