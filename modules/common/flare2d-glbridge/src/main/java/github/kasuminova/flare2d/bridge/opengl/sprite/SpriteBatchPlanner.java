package github.kasuminova.flare2d.bridge.opengl.sprite;

import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

/**
 * Sprite 合批与多纹理槽位分配状态机。
 */
public final class SpriteBatchPlanner {

    public static final int MAX_TEXTURE_SLOTS = 16;

    public enum Mode {
        VBO,
        QUAD_MULTI,
        INSTANCED
    }

    public enum FlushReason {
        END_OF_BATCH,
        OP_DRAW,
        NON_SPRITE_STATE,
        BLEND_CHANGE,
        BIND_TEX_CHANGE,
        CLAMP,
        MODE_SWITCH,
        SLOT_FULL,
        BATCH_FULL,
        MATRIX_SYNC,
        UNIFORM
    }

    public static final class PlanResult {

        public boolean flushBefore;
        public boolean isolatedClamp;
        public int     textureSlot;

        public @Nullable FlushReason flushReason;

    }

    private final int   maxInstancedSlots;
    private final int   maxInstancedBatchSize;
    private final int   maxVboBatchSize;
    private final int[] slotTextures = new int[MAX_TEXTURE_SLOTS];

    private Mode    activeMode = Mode.VBO;
    private boolean activeBindTexture;
    private int     activeBlendSrc;
    private int     activeBlendDest;
    private int     lastBlendSrc;
    private int     lastBlendDest;
    private boolean activeMergedAlphaAdd;
    private int     slotCount;
    private int     spriteCount;
    private int     lastBoundTexture;
    private boolean hasLastBoundTexture;

    public SpriteBatchPlanner(final int maxInstancedSlots, final int maxInstancedBatchSize, final int maxVboBatchSize) {
        this.maxInstancedSlots = Math.max(1, Math.min(MAX_TEXTURE_SLOTS, maxInstancedSlots));
        this.maxInstancedBatchSize = Math.max(1, maxInstancedBatchSize);
        this.maxVboBatchSize = Math.max(1, maxVboBatchSize);
    }

    public void plan(final Mode requestedMode, final boolean bindTexture, final boolean clamp,
                     final int textureId, final int blendSrc, final int blendDest,
                     final PlanResult out) {
        plan(requestedMode, maxInstancedSlots, bindTexture, clamp, textureId, blendSrc, blendDest, out);
    }

    public void plan(final Mode requestedMode, final int allowedInstancedSlots,
                     final boolean bindTexture, final boolean clamp,
                     final int textureId, final int blendSrc, final int blendDest,
                     final PlanResult out) {
        out.flushBefore = false;
        out.isolatedClamp = false;
        out.textureSlot = 0;
        out.flushReason = null;

        if (clamp) {
            out.flushBefore = spriteCount > 0;
            out.flushReason = out.flushBefore ? FlushReason.CLAMP : null;
            out.isolatedClamp = true;
            return;
        }

        if (spriteCount > 0) {
            final int maxSize = activeMode == Mode.INSTANCED ? maxInstancedBatchSize : maxVboBatchSize;
            if (activeMode != requestedMode) {
                out.flushBefore = true;
                out.flushReason = FlushReason.MODE_SWITCH;
            } else if (activeBindTexture != bindTexture) {
                out.flushBefore = true;
                out.flushReason = FlushReason.BIND_TEX_CHANGE;
            } else if (!isBlendCompatible(activeMode, activeBlendSrc, activeBlendDest, blendSrc, blendDest)) {
                out.flushBefore = true;
                out.flushReason = FlushReason.BLEND_CHANGE;
            } else if (spriteCount >= maxSize) {
                out.flushBefore = true;
                out.flushReason = FlushReason.BATCH_FULL;
            } else if (bindTexture) {
                final int slot = findSlot(textureId);
                if (slot >= 0) {
                    out.textureSlot = slot;
                    return;
                }
                final int multiLimit = Math.max(1, Math.min(maxInstancedSlots, allowedInstancedSlots));
                final int slotLimit = activeMode != Mode.VBO ? multiLimit : 1;
                if (slotCount >= slotLimit) {
                    out.flushBefore = true;
                    out.flushReason = FlushReason.SLOT_FULL;
                }
            }
        }
    }

    public static boolean isStandardAlphaOrAdditive(final int src, final int dst) {
        return src == GL11.GL_SRC_ALPHA
                && (dst == GL11.GL_ONE_MINUS_SRC_ALPHA || dst == GL11.GL_ONE);
    }

    private static boolean isBlendCompatible(final Mode mode,
                                             final int activeSrc, final int activeDst,
                                             final int nextSrc, final int nextDst) {
        if (activeSrc == nextSrc && activeDst == nextDst) {
            return true;
        }
        return mode == Mode.QUAD_MULTI
                && isStandardAlphaOrAdditive(activeSrc, activeDst)
                && isStandardAlphaOrAdditive(nextSrc, nextDst);
    }

    public int accept(final Mode mode, final boolean bindTexture, final int textureId,
                      final int blendSrc, final int blendDest) {
        if (spriteCount == 0) {
            activeMode = mode;
            activeBindTexture = bindTexture;
            activeBlendSrc = blendSrc;
            activeBlendDest = blendDest;
            activeMergedAlphaAdd = mode == Mode.QUAD_MULTI && isStandardAlphaOrAdditive(blendSrc, blendDest);
            slotCount = 0;
        } else if (activeBlendSrc != blendSrc || activeBlendDest != blendDest) {
            activeMergedAlphaAdd = true;
        }
        lastBlendSrc = blendSrc;
        lastBlendDest = blendDest;
        final int slot;
        if (bindTexture) {
            final int existing = findSlot(textureId);
            if (existing >= 0) {
                slot = existing;
            } else {
                slot = slotCount++;
                slotTextures[slot] = textureId;
            }
            lastBoundTexture = textureId;
            hasLastBoundTexture = true;
        } else {
            slot = 0;
        }
        spriteCount++;
        return slot;
    }

    public void resetBatch() {
        spriteCount = 0;
        slotCount = 0;
        hasLastBoundTexture = false;
        activeMergedAlphaAdd = false;
    }

    public boolean activeMergedAlphaAdd() {
        return activeMergedAlphaAdd;
    }

    public Mode activeMode() {
        return activeMode;
    }

    public boolean activeBindTexture() {
        return activeBindTexture;
    }

    public int activeBlendSrc() {
        return activeBlendSrc;
    }

    public int activeBlendDest() {
        return activeBlendDest;
    }

    public int lastBlendSrc() {
        return lastBlendSrc;
    }

    public int lastBlendDest() {
        return lastBlendDest;
    }

    public int spriteCount() {
        return spriteCount;
    }

    public int slotCount() {
        return slotCount;
    }

    public int slotTexture(final int slot) {
        return slotTextures[slot];
    }

    public boolean hasLastBoundTexture() {
        return hasLastBoundTexture;
    }

    public int lastBoundTexture() {
        return lastBoundTexture;
    }

    private int findSlot(final int textureId) {
        for (int i = 0; i < slotCount; i++) {
            if (slotTextures[i] == textureId) {
                return i;
            }
        }
        return -1;
    }

}
