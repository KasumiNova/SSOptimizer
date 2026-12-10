package github.kasuminova.ssoptimizer.bridge.opengl;

/** Sprite 合批与多纹理槽位分配状态机。 */
final class SpriteBatchPlanner {
    static final int MAX_TEXTURE_SLOTS = 16;

    enum Mode {
        VBO,
        INSTANCED
    }

    static final class PlanResult {
        boolean flushBefore;
        boolean isolatedClamp;
        int textureSlot;
    }

    private final int maxInstancedSlots;
    private final int maxInstancedBatchSize;
    private final int maxVboBatchSize;
    private final int[] slotTextures = new int[MAX_TEXTURE_SLOTS];

    private Mode activeMode;
    private boolean activeBindTexture;
    private int activeBlendSrc;
    private int activeBlendDest;
    private int slotCount;
    private int spriteCount;
    private int lastBoundTexture;
    private boolean hasLastBoundTexture;

    SpriteBatchPlanner(final int maxInstancedSlots, final int maxInstancedBatchSize, final int maxVboBatchSize) {
        this.maxInstancedSlots = Math.max(1, Math.min(MAX_TEXTURE_SLOTS, maxInstancedSlots));
        this.maxInstancedBatchSize = Math.max(1, maxInstancedBatchSize);
        this.maxVboBatchSize = Math.max(1, maxVboBatchSize);
    }

    void plan(final Mode requestedMode, final boolean bindTexture, final boolean clamp,
              final int textureId, final int blendSrc, final int blendDest,
              final PlanResult out) {
        plan(requestedMode, maxInstancedSlots, bindTexture, clamp, textureId, blendSrc, blendDest, out);
    }

    void plan(final Mode requestedMode, final int allowedInstancedSlots,
              final boolean bindTexture, final boolean clamp,
              final int textureId, final int blendSrc, final int blendDest,
              final PlanResult out) {
        out.flushBefore = false;
        out.isolatedClamp = false;
        out.textureSlot = 0;

        if (clamp) {
            out.flushBefore = spriteCount > 0;
            out.isolatedClamp = true;
            return;
        }

        if (spriteCount > 0) {
            final int maxSize = activeMode == Mode.INSTANCED ? maxInstancedBatchSize : maxVboBatchSize;
            if (activeMode != requestedMode
                    || activeBindTexture != bindTexture
                    || activeBlendSrc != blendSrc
                    || activeBlendDest != blendDest
                    || spriteCount >= maxSize) {
                out.flushBefore = true;
            } else if (bindTexture) {
                final int slot = findSlot(textureId);
                if (slot >= 0) {
                    out.textureSlot = slot;
                    return;
                }
                final int instancedLimit = Math.max(1, Math.min(maxInstancedSlots, allowedInstancedSlots));
                final int slotLimit = activeMode == Mode.INSTANCED ? instancedLimit : 1;
                if (slotCount >= slotLimit) {
                    out.flushBefore = true;
                }
            }
        }
    }

    int accept(final Mode mode, final boolean bindTexture, final int textureId,
               final int blendSrc, final int blendDest) {
        if (spriteCount == 0) {
            activeMode = mode;
            activeBindTexture = bindTexture;
            activeBlendSrc = blendSrc;
            activeBlendDest = blendDest;
            slotCount = 0;
        }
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

    void resetBatch() {
        spriteCount = 0;
        slotCount = 0;
        hasLastBoundTexture = false;
    }

    Mode activeMode() {
        return activeMode;
    }

    boolean activeBindTexture() {
        return activeBindTexture;
    }

    int activeBlendSrc() {
        return activeBlendSrc;
    }

    int activeBlendDest() {
        return activeBlendDest;
    }

    int spriteCount() {
        return spriteCount;
    }

    int slotCount() {
        return slotCount;
    }

    int slotTexture(final int slot) {
        return slotTextures[slot];
    }

    boolean hasLastBoundTexture() {
        return hasLastBoundTexture;
    }

    int lastBoundTexture() {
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
