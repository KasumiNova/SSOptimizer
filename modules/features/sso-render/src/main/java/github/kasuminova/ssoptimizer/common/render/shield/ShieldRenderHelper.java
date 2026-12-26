package github.kasuminova.ssoptimizer.common.render.shield;

import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.render.EffectVertices;
import org.apache.log4j.Logger;

import java.awt.Color;

public final class ShieldRenderHelper {
    private static final Logger LOGGER = Logger.getLogger(ShieldRenderHelper.class);

    private static volatile boolean enabled = SsoConfig.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT);

    private static final int GL_TEXTURE_2D          = 3553;
    private static final int GL_BLEND               = 3042;
    private static final int GL_SRC_ALPHA           = 770;
    private static final int GL_ONE                 = 1;
    private static final int GL_ONE_MINUS_SRC_ALPHA = 771;

    static {
        SsoConfig.addChangeListener(cfg -> enabled = cfg.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        LOGGER.debug("[SSOptimizer] 护盾渲染优化已" + (enabled ? "启用" : "禁用"));
    }

    private ShieldRenderHelper() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static final class Params {
        public float amount;
        public float arc;
        public float radius;
        public int segmentCount;
        public float[] segmentAlpha;
        public float segmentAlphaMax;
        public Color innerColor;
        public Color ringColor;
        public float ringAngle;
        public float innerAngle;
        public float textureScale;
        public boolean renderAdditive;
        public boolean shipFighter;
        public boolean shipFrigate;
        public float offsetX;
        public float offsetY;
        public float facing;
        public float chargeLevel;
        public float chargeDamageMult;
        public float effectBrightness;
        public float effectStrength;
        public float effectSizeMult;
        public float effectRadiusMult;
        public TextureObject innerTexture;
        public TextureObject bandTexture;
    }

    public static void render(final Params p) {
        float arcDeg = (p.arc + 10.0F) * p.chargeLevel;
        if (arcDeg <= 0.0F) {
            return;
        }
        renderImmediate(p, arcDeg);
    }

    private static void renderImmediate(final Params p, final float arcDeg) {
        float damageMult = p.chargeDamageMult * p.amount;
        float startDeg = p.facing - arcDeg / 2.0F;

        p.innerTexture.bind();
        GL11.glEnable(GL_TEXTURE_2D);
        GL11.glEnable(GL_BLEND);
        GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE);
        GL11.glPushMatrix();
        GL11.glTranslatef(p.offsetX, p.offsetY, 0.0F);
        GL11.glRotatef(startDeg, 0.0F, 0.0F, 1.0F);

        var fan = new Fan(arcDeg, p.radius, p.innerAngle, damageMult, p.segmentAlphaMax, p.innerColor);
        emit(p, fan.color(), fan::emit);

        GL11.glPopMatrix();
        renderBandImmediate(p, arcDeg, damageMult, startDeg);
    }

    private static void renderBandImmediate(final Params p, final float arcDeg,
                                            final float damageMult, final float startDeg) {
        float bandWidth = 5.0F;
        if (p.shipFighter) {
            bandWidth = 3.0F;
        }
        if (p.shipFrigate) {
            bandWidth = 4.0F;
        }
        bandWidth = bandWidth + bandWidth * p.effectStrength * p.effectSizeMult * p.effectBrightness;

        float bandArcRad = ShieldArcGeometry.bandArcRadians(startDeg, arcDeg);

        GL11.glPushMatrix();
        GL11.glTranslatef(p.offsetX, p.offsetY, 0.0F);
        GL11.glRotatef(startDeg, 0.0F, 0.0F, 1.0F);
        GL11.glEnable(GL_TEXTURE_2D);
        p.bandTexture.bind();
        GL11.glEnable(GL_BLEND);
        if (p.renderAdditive) {
            GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE);
        } else {
            GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        }

        float scale = p.textureScale + p.textureScale * p.effectStrength * p.effectRadiusMult * p.effectBrightness;
        var band = new Band(bandArcRad, p.radius, bandWidth, scale, p.ringAngle, damageMult,
                p.segmentAlphaMax, p.ringColor);
        emit(p, band.color(), band::emit);
        GL11.glPopMatrix();
    }

    @FunctionalInterface
    private interface Segments {
        void emit(EffectVertices out, float[] alpha, int count);
    }

    private static void emit(Params p, Color color, Segments geometry) {
        int count = p.segmentCount;
        if (enabled && count > 0 && GlDispatch.canSubmitOwnedDraw() && color != null && color.getClass() == Color.class) {
            float[] alpha = new float[count];
            System.arraycopy(p.segmentAlpha, 0, alpha, 0, count);
            EffectVertices.submit(out -> geometry.emit(out, alpha, count));
        } else {
            geometry.emit(EffectVertices.RECORDED, p.segmentAlpha, count);
        }
    }

    record Fan(float arc, float radius, float angle, float damage, float alphaMax, Color color) {
        void emit(EffectVertices out, float[] alpha, int count) {
            float delta = (float) Math.toRadians(arc) / (count - 1);
            float r = radius * 1.07F;
            for (int pass = 0; pass < 2; pass++) {
                float phase = (pass == 0 ? angle : -angle) - (float) Math.toRadians(arc / 2.0F);
                out.begin(org.lwjgl.opengl.GL11.GL_TRIANGLE_FAN);
                try {
                    setColor(out, color, 0);
                    out.uv(0.5F, 0.5F);
                    out.vertex(0.0F, 0.0F);
                    for (int k = 0; k < count; k++) {
                        setColor(out, color, ShieldArcGeometry.fanVertexAlpha(k, count, arc,
                                damage, alpha[k], alphaMax, color.getAlpha()));
                        float a = k * delta;
                        out.uv(0.5F + (float) Math.cos(a + phase) / 2.0F,
                                0.5F + (float) Math.sin(a + phase) / 2.0F);
                        out.vertex(r * (float) Math.cos(a), r * (float) Math.sin(a));
                    }
                } finally {
                    out.end();
                }
            }
        }
    }

    record Band(float arc, float radius, float width, float scale, float angle,
                float damage, float alphaMax, Color color) {
        void emit(EffectVertices out, float[] alpha, int count) {
            float delta = arc / (count - 1);
            out.begin(org.lwjgl.opengl.GL11.GL_QUAD_STRIP);
            try {
                for (int k = 0; k < count; k++) {
                    float r = radius + scale * (float) Math.sin(angle * 10.0F + k * delta * 10.0F);
                    setColor(out, color, ShieldArcGeometry.bandAlpha(k, count, arc, damage, alpha[k], alphaMax));
                    float c = (float) Math.cos(delta * k);
                    float s = (float) Math.sin(delta * k);
                    out.uv(0.0F, 0.0F);
                    out.vertex(c * r, s * r);
                    out.uv(0.0F, 1.0F);
                    out.vertex(c * (r - width), s * (r - width));
                }
            } finally {
                out.end();
            }
        }
    }

    private static void setColor(EffectVertices out, Color color, int alpha) {
        out.color((byte) color.getRed(), (byte) color.getGreen(), (byte) color.getBlue(), (byte) alpha);
    }
}
