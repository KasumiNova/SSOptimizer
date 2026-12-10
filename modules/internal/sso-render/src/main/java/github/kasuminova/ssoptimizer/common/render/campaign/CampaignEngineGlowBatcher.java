package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import github.kasuminova.ssoptimizer.bridge.opengl.CampaignArrayDraw;
import github.kasuminova.ssoptimizer.bridge.opengl.GlDispatch;
import github.kasuminova.ssoptimizer.mixin.accessor.EngineGlowSlotAccessor;
import github.kasuminova.ssoptimizer.mixin.accessor.SpriteUvAccessor;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class CampaignEngineGlowBatcher {
    private static final float HEAD_BACKOFF = 3.0f;
    private static final int GLOW_FLOAT_STRIDE = 10;
    private static final int HIT_FLOAT_STRIDE = 10;

    private static final ThreadLocal<BatchState> STATE = ThreadLocal.withInitial(BatchState::new);
    private static final ThreadLocal<CampaignMeshBuffers> DIRECT = ThreadLocal.withInitial(CampaignMeshBuffers::new);

    private CampaignEngineGlowBatcher() {
    }

    public static void beginFleetBatch() {
        STATE.get().begin();
    }

    public static void abortFleetBatch() {
        STATE.get().abort();
    }

    public static void setCurrentShipOffset(final float shipX, final float shipY) {
        final BatchState state = STATE.get();
        if (state.active) {
            state.shipX = shipX;
            state.shipY = shipY;
        }
    }

    public static boolean isBatching() {
        return STATE.get().active;
    }

    static void enqueueShipGlow(final List<?> slots,
                                final TextureObject glowTexture,
                                final Sprite hitGlow,
                                final Color engineColor,
                                final float widthMult,
                                final float heightMult,
                                final float fullBrightness,
                                final float lengthScale,
                                final float alphaMult,
                                final boolean renderHitGlow,
                                final Color hitGlowColor,
                                final float sizeScale,
                                final float glowSizeMult,
                                final float facing,
                                final CampaignEngineGlowRenderHelper.GlowGeometryCache cache) {
        if (slots.isEmpty()) {
            return;
        }
        final BatchState state = STATE.get();
        final float shipX = state.shipX;
        final float shipY = state.shipY;
        final double rad = Math.toRadians(facing);
        final float cos = (float) Math.cos(rad);
        final float sin = (float) Math.sin(rad);

        if (glowTexture != null) {
            float effectiveWidthMult = widthMult;
            if (effectiveWidthMult > 1.0f) {
                effectiveWidthMult = 1.0f + (effectiveWidthMult - 1.0f) * fullBrightness;
            }
            final byte r = (byte) engineColor.getRed();
            final byte g = (byte) engineColor.getGreen();
            final byte b = (byte) engineColor.getBlue();
            final byte zeroA = (byte) (engineColor.getAlpha() * 0.0f);
            final byte fullA = (byte) (engineColor.getAlpha() * alphaMult);
            final int rgb = (r & 255) << 24 | (g & 255) << 16 | (b & 255) << 8;
            final int zeroRgba = rgb | (zeroA & 255);
            final int fullRgba = rgb | (fullA & 255);

            final GlowGroup group = state.getOrCreateGlowGroup(glowTexture);
            for (int i = 0, n = slots.size(); i < n; i++) {
                final CampaignEngineGlowRenderHelper.GlowSlot gs = cache.capture(
                        i, (EngineGlowSlotAccessor) slots.get(i),
                        effectiveWidthMult, lengthScale, heightMult, fullBrightness);
                group.appendSlot(gs.x(), gs.y(), gs.dirX(), gs.dirY(), gs.halfWidth(), gs.length(),
                        shipX, shipY, cos, sin, zeroRgba, fullRgba);
            }
        }

        if (renderHitGlow && hitGlow != null) {
            final TextureObject hitTexture = hitGlow.getTexture();
            if (hitTexture != null) {
                final SpriteUvAccessor uv = (SpriteUvAccessor) hitGlow;
                final float u0 = uv.ssoptimizer$getTexX();
                final float v0 = uv.ssoptimizer$getTexY();
                final float u1 = u0 + uv.ssoptimizer$getTexWidth();
                final float v1 = v0 + uv.ssoptimizer$getTexHeight();
                final int offsetX = hitGlow.getOffsetX();
                final int offsetY = hitGlow.getOffsetY();
                final byte r = (byte) hitGlowColor.getRed();
                final byte g = (byte) hitGlowColor.getGreen();
                final byte b = (byte) hitGlowColor.getBlue();
                final byte a = (byte) (int) (hitGlowColor.getAlpha() * alphaMult);
                final int rgba = (r & 255) << 24 | (g & 255) << 16 | (b & 255) << 8 | (a & 255);

                final HitGroup group = state.getOrCreateHitGroup(
                        hitTexture, hitGlow.getBlendSrc(), hitGlow.getBlendDest());
                for (int i = 0, n = slots.size(); i < n; i++) {
                    final EngineGlowSlotAccessor slot = (EngineGlowSlotAccessor) slots.get(i);
                    final float size = slot.ssoptimizer$getGlowSize() * sizeScale * glowSizeMult;
                    final Vector2f offset = slot.ssoptimizer$getOffset();
                    group.appendHit(offset.x, offset.y, size, offsetX, offsetY,
                            shipX, shipY, cos, sin, u0, v0, u1, v1, rgba);
                }
            }
        }
    }

    public static void endFleetBatch() {
        final BatchState state = STATE.get();
        if (!state.active) {
            return;
        }
        state.active = false;

        final boolean hasGlow = state.glowGroupCount > 0;
        final boolean hasHit = state.hitGroupCount > 0;
        if (!hasGlow && !hasHit) {
            return;
        }

        boolean drewHit = false;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);

            if (hasGlow) {
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
                int lastColor = 0;
                boolean hasLastColor = false;
                for (int i = 0; i < state.glowGroupCount; i++) {
                    final GlowGroup group = state.glowGroups.get(i);
                    if (group.count > 0) {
                        group.texture.bind();
                        lastColor = group.colors[(group.count - 1) * 2];
                        hasLastColor = true;
                        submitMesh(group.detachMesh());
                    }
                    group.reset();
                }
                if (hasLastColor) {
                    GL11.glColor4ub((byte) (lastColor >>> 24), (byte) (lastColor >>> 16),
                            (byte) (lastColor >>> 8), (byte) lastColor);
                }
            }

            if (hasHit) {
                int lastColor = 0;
                for (int i = 0; i < state.hitGroupCount; i++) {
                    final HitGroup group = state.hitGroups.get(i);
                    if (group.count > 0) {
                        group.texture.bind();
                        GL11.glBlendFunc(group.blendSrc, group.blendDest);
                        lastColor = group.colors[group.count - 1];
                        drewHit = true;
                        submitMesh(group.detachMesh());
                    }
                    group.reset();
                }
                if (drewHit) {
                    GL11.glColor4ub((byte) (lastColor >>> 24), (byte) (lastColor >>> 16),
                            (byte) (lastColor >>> 8), (byte) lastColor);
                }
            }
        } finally {
            state.glowGroupCount = 0;
            state.hitGroupCount = 0;
            GL11.glPopClientAttrib();
        }
        if (drewHit) {
            GL11.glDisable(GL11.GL_BLEND);
        }
    }

    private static void submitMesh(final CampaignArrayMesh mesh) {
        if (GlDispatch.canSubmitOwnedDraw()) {
            CampaignArrayDraw.submit(mesh);
        } else {
            DIRECT.get().drawRecorded(mesh);
        }
    }

    static CampaignArrayMesh createTransformedGlowMesh(final float x, final float y,
                                                       final float dirX, final float dirY,
                                                       final float halfWidth, final float length,
                                                       final float shipX, final float shipY,
                                                       final float facing,
                                                       final int zeroRgba, final int fullRgba) {
        final GlowGroup group = new GlowGroup();
        final double rad = Math.toRadians(facing);
        group.appendSlot(x, y, dirX, dirY, halfWidth, length,
                shipX, shipY, (float) Math.cos(rad), (float) Math.sin(rad), zeroRgba, fullRgba);
        return group.detachMesh();
    }

    static CampaignArrayMesh createTransformedHitMesh(final float localX, final float localY,
                                                      final float size,
                                                      final int offsetX, final int offsetY,
                                                      final float shipX, final float shipY,
                                                      final float facing,
                                                      final float u0, final float v0,
                                                      final float u1, final float v1,
                                                      final int rgba) {
        final HitGroup group = new HitGroup();
        final double rad = Math.toRadians(facing);
        group.appendHit(localX, localY, size, offsetX, offsetY,
                shipX, shipY, (float) Math.cos(rad), (float) Math.sin(rad), u0, v0, u1, v1, rgba);
        return group.detachMesh();
    }

    private static final class BatchState {
        private boolean active;
        private float shipX;
        private float shipY;
        private final List<GlowGroup> glowGroups = new ArrayList<>(4);
        private int glowGroupCount;
        private final List<HitGroup> hitGroups = new ArrayList<>(4);
        private int hitGroupCount;

        private void begin() {
            abort();
            active = true;
        }

        private void abort() {
            for (int i = 0; i < glowGroupCount; i++) {
                glowGroups.get(i).reset();
            }
            for (int i = 0; i < hitGroupCount; i++) {
                hitGroups.get(i).reset();
            }
            glowGroupCount = 0;
            hitGroupCount = 0;
            shipX = 0.0f;
            shipY = 0.0f;
            active = false;
        }

        private GlowGroup getOrCreateGlowGroup(final TextureObject texture) {
            for (int i = 0; i < glowGroupCount; i++) {
                final GlowGroup existing = glowGroups.get(i);
                if (existing.texture == texture) {
                    return existing;
                }
            }
            final GlowGroup group;
            if (glowGroupCount < glowGroups.size()) {
                group = glowGroups.get(glowGroupCount);
            } else {
                group = new GlowGroup();
                glowGroups.add(group);
            }
            group.texture = texture;
            group.count = 0;
            glowGroupCount++;
            return group;
        }

        private HitGroup getOrCreateHitGroup(final TextureObject texture,
                                             final int blendSrc,
                                             final int blendDest) {
            for (int i = 0; i < hitGroupCount; i++) {
                final HitGroup existing = hitGroups.get(i);
                if (existing.texture == texture
                        && existing.blendSrc == blendSrc
                        && existing.blendDest == blendDest) {
                    return existing;
                }
            }
            final HitGroup group;
            if (hitGroupCount < hitGroups.size()) {
                group = hitGroups.get(hitGroupCount);
            } else {
                group = new HitGroup();
                hitGroups.add(group);
            }
            group.texture = texture;
            group.blendSrc = blendSrc;
            group.blendDest = blendDest;
            group.count = 0;
            hitGroupCount++;
            return group;
        }
    }

    private static final class GlowGroup {
        private TextureObject texture;
        private float[] geom;
        private int[] colors;
        private int count;

        private void appendSlot(final float x, final float y, final float dirX, final float dirY,
                                final float halfWidth, final float length,
                                final float shipX, final float shipY, final float cos, final float sin,
                                final int zeroRgba, final int fullRgba) {
            ensureCapacity(count + 1);
            final float tailX = dirX * length + x;
            final float tailY = dirY * length + y;
            final float headX = dirX * -HEAD_BACKOFF + x;
            final float headY = dirY * -HEAD_BACKOFF + y;
            final float halfHead = halfWidth * 0.5f;

            final int base = count * GLOW_FLOAT_STRIDE;
            geom[base] = shipX + headX * cos - headY * sin;
            geom[base + 1] = shipY + headX * sin + headY * cos;
            geom[base + 2] = shipX + x * cos - y * sin;
            geom[base + 3] = shipY + x * sin + y * cos;
            geom[base + 4] = shipX + tailX * cos - tailY * sin;
            geom[base + 5] = shipY + tailX * sin + tailY * cos;
            geom[base + 6] = -halfHead * sin;
            geom[base + 7] = halfHead * cos;
            geom[base + 8] = -halfWidth * sin;
            geom[base + 9] = halfWidth * cos;

            final int cBase = count * 2;
            colors[cBase] = zeroRgba;
            colors[cBase + 1] = fullRgba;
            count++;
        }

        private void ensureCapacity(final int needed) {
            if (geom == null) {
                final int cap = Math.max(32, needed);
                geom = new float[cap * GLOW_FLOAT_STRIDE];
                colors = new int[cap * 2];
                return;
            }
            final int currentCap = colors.length / 2;
            if (needed > currentCap) {
                final int newCap = Math.max(needed, currentCap * 2);
                geom = Arrays.copyOf(geom, newCap * GLOW_FLOAT_STRIDE);
                colors = Arrays.copyOf(colors, newCap * 2);
            }
        }

        private CampaignArrayMesh detachMesh() {
            final TransformedGlowQuads mesh = new TransformedGlowQuads(geom, colors, count);
            geom = null;
            colors = null;
            count = 0;
            return mesh;
        }

        private void reset() {
            texture = null;
            count = 0;
        }
    }

    private static final class HitGroup {
        private TextureObject texture;
        private int blendSrc;
        private int blendDest;
        private float[] geom;
        private int[] colors;
        private int count;

        private void appendHit(final float localX, final float localY, final float size,
                               final int offsetX, final int offsetY,
                               final float shipX, final float shipY, final float cos, final float sin,
                               final float u0, final float v0, final float u1, final float v1,
                               final int rgba) {
            ensureCapacity(count + 1);
            final float qx = localX - size * 0.5f + offsetX;
            final float qy = localY - size * 0.5f + offsetY;
            final int base = count * HIT_FLOAT_STRIDE;
            geom[base] = shipX + qx * cos - qy * sin;
            geom[base + 1] = shipY + qx * sin + qy * cos;
            geom[base + 2] = size * cos;
            geom[base + 3] = size * sin;
            geom[base + 4] = -size * sin;
            geom[base + 5] = size * cos;
            geom[base + 6] = u0;
            geom[base + 7] = v0;
            geom[base + 8] = u1;
            geom[base + 9] = v1;
            colors[count] = rgba;
            count++;
        }

        private void ensureCapacity(final int needed) {
            if (geom == null) {
                final int cap = Math.max(32, needed);
                geom = new float[cap * HIT_FLOAT_STRIDE];
                colors = new int[cap];
                return;
            }
            if (needed > colors.length) {
                final int newCap = Math.max(needed, colors.length * 2);
                geom = Arrays.copyOf(geom, newCap * HIT_FLOAT_STRIDE);
                colors = Arrays.copyOf(colors, newCap);
            }
        }

        private CampaignArrayMesh detachMesh() {
            final TransformedHitQuads mesh = new TransformedHitQuads(geom, colors, count);
            geom = null;
            colors = null;
            count = 0;
            return mesh;
        }

        private void reset() {
            texture = null;
            count = 0;
        }
    }

    private record TransformedGlowQuads(float[] geom, int[] colors, int count) implements CampaignArrayMesh {
        @Override
        public int mode() {
            return GL11.GL_QUADS;
        }

        @Override
        public int vertexCount() {
            return count * 8;
        }

        @Override
        public void expand(final Vertex out) {
            for (int i = 0; i < count; i++) {
                final int b = i * GLOW_FLOAT_STRIDE;
                final float hx = geom[b];
                final float hy = geom[b + 1];
                final float cx = geom[b + 2];
                final float cy = geom[b + 3];
                final float tx = geom[b + 4];
                final float ty = geom[b + 5];
                final float hyX = geom[b + 6];
                final float hyY = geom[b + 7];
                final float wyX = geom[b + 8];
                final float wyY = geom[b + 9];
                final int zero = colors[i * 2];
                final int full = colors[i * 2 + 1];

                out.put(hx + hyX, hy + hyY, 1.0f, 1.0f, zero);
                out.put(hx - hyX, hy - hyY, 1.0f, 0.0f, zero);
                out.put(cx - wyX, cy - wyY, 0.0f, 0.0f, full);
                out.put(cx + wyX, cy + wyY, 0.0f, 1.0f, full);
                out.put(cx - wyX, cy - wyY, 0.0f, 0.0f, full);
                out.put(cx + wyX, cy + wyY, 0.0f, 1.0f, full);
                out.put(tx + hyX, ty + hyY, 1.0f, 1.0f, zero);
                out.put(tx - hyX, ty - hyY, 1.0f, 0.0f, zero);
            }
        }
    }

    private record TransformedHitQuads(float[] geom, int[] colors, int count) implements CampaignArrayMesh {
        @Override
        public int mode() {
            return GL11.GL_QUADS;
        }

        @Override
        public int vertexCount() {
            return count * 4;
        }

        @Override
        public void expand(final Vertex out) {
            for (int i = 0; i < count; i++) {
                final int b = i * HIT_FLOAT_STRIDE;
                final float bx = geom[b];
                final float by = geom[b + 1];
                final float ux = geom[b + 2];
                final float uy = geom[b + 3];
                final float vx = geom[b + 4];
                final float vy = geom[b + 5];
                final float u0 = geom[b + 6];
                final float v0 = geom[b + 7];
                final float u1 = geom[b + 8];
                final float v1 = geom[b + 9];
                final int rgba = colors[i];

                out.put(bx, by, u0, v0, rgba);
                out.put(bx + vx, by + vy, u0, v1, rgba);
                out.put(bx + ux + vx, by + uy + vy, u1, v1, rgba);
                out.put(bx + ux, by + uy, u1, v0, rgba);
            }
        }
    }
}
