package github.kasuminova.flare2d.bridge.opengl.state;

import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntConsumer;

final class DisplayListEffectTracker {

    private final Map<Integer, Integer> sideEffects = new HashMap<>();

    private final int[] attribMasks;
    private int         maxAttribStackDepth;
    private int         attribDepth;

    private int listBase;
    private int compilingListId;
    private int compilingListMode;
    private int compilingEffects;
    private int tentativeEffects;

    DisplayListEffectTracker(final int maxAttribStackCapacity, final int initialMaxAttribDepth) {
        this.attribMasks = new int[maxAttribStackCapacity];
        this.maxAttribStackDepth = Math.min(maxAttribStackCapacity, Math.max(1, initialMaxAttribDepth));
    }

    void setMaxAttribStackDepth(final int maxDepth) {
        maxAttribStackDepth = Math.min(attribMasks.length, Math.max(1, maxDepth));
        if (attribDepth > maxAttribStackDepth) {
            attribDepth = maxAttribStackDepth;
        }
    }

    boolean isCompiling() {
        return compilingListId != 0;
    }

    boolean isCompileOnly() {
        return compilingListId != 0 && compilingListMode == GL11.GL_COMPILE;
    }

    boolean beginList(final int list, final int mode) {
        if (list == 0) {
            return false;
        }
        compilingListId = list;
        compilingListMode = mode;
        compilingEffects = 0;
        tentativeEffects = 0;
        attribDepth = 0;
        return true;
    }

    void finishList(final int extraEffects, final int unpairedAttribEffect) {
        if (compilingListId == 0) {
            return;
        }
        int effects = compilingEffects | extraEffects;
        if (attribDepth != 0) {
            effects |= tentativeEffects | unpairedAttribEffect;
        }
        sideEffects.put(compilingListId, effects);
        resetCompileState();
    }

    void deleteLists(final int list, final int range) {
        if (range <= 0 || sideEffects.isEmpty()) {
            return;
        }
        if (range <= sideEffects.size()) {
            for (int i = 0; i < range; i++) {
                sideEffects.remove(list + i);
            }
        } else {
            final long endExclusive = (long) list + range;
            sideEffects.keySet().removeIf(id -> id >= list && id < endExclusive);
        }
    }

    void setListBase(final int base) {
        if (isCompileOnly()) {
            return;
        }
        listBase = base;
    }

    int listBase() {
        return listBase;
    }

    void restoreListBase(final int base) {
        listBase = base;
    }

    @Nullable
    Integer recordedEffects(final int list) {
        if (list == 0) {
            return null;
        }
        return sideEffects.get(list);
    }

    boolean recordAndCheckCompileOnly(final int sideEffectBit, final int coveringAttribMask) {
        if (compilingListId == 0) {
            return false;
        }
        recordSideEffect(sideEffectBit, coveringAttribMask);
        return compilingListMode == GL11.GL_COMPILE;
    }

    void recordSideEffect(final int sideEffectBit, final int coveringAttribMask) {
        if (coveringAttribMask != 0 && isCoveredByAttrib(coveringAttribMask)) {
            tentativeEffects |= sideEffectBit;
        } else {
            compilingEffects |= sideEffectBit;
        }
    }

    void addImmediateSideEffect(final int sideEffectBit) {
        compilingEffects |= sideEffectBit;
    }

    void clearImmediateSideEffect(final int sideEffectBit) {
        compilingEffects &= ~sideEffectBit;
    }

    void clearSideEffectIfUncovered(final int sideEffectBit, final int coveringAttribMask) {
        if (!isCoveredByAttrib(coveringAttribMask)) {
            compilingEffects &= ~sideEffectBit;
        }
    }

    boolean isCoveredByAttrib(final int coveringAttribMask) {
        final int limit = Math.min(attribDepth, attribMasks.length);
        for (int i = 0; i < limit; i++) {
            if ((attribMasks[i] & coveringAttribMask) != 0) {
                return true;
            }
        }
        return false;
    }

    int pushAttrib(final int mask, final int overflowEffect) {
        if (attribDepth < maxAttribStackDepth) {
            final int slot = attribDepth++;
            attribMasks[slot] = mask;
            return slot;
        }
        compilingEffects |= overflowEffect;
        return -1;
    }

    int popAttrib(final int underflowEffect) {
        if (attribDepth > 0) {
            return --attribDepth;
        }
        compilingEffects |= underflowEffect;
        return -1;
    }

    int attribMaskAt(final int slot) {
        return attribMasks[slot];
    }

    void callLists(final @Nullable ByteBuffer lists, final IntConsumer callList) {
        if (lists == null) {
            return;
        }
        for (int i = lists.position(); i < lists.limit(); i++) {
            callList.accept(listBase + (lists.get(i) & 0xFF));
        }
    }

    void callLists(final @Nullable ShortBuffer lists, final IntConsumer callList) {
        if (lists == null) {
            return;
        }
        for (int i = lists.position(); i < lists.limit(); i++) {
            callList.accept(listBase + (lists.get(i) & 0xFFFF));
        }
    }

    void callLists(final @Nullable IntBuffer lists, final IntConsumer callList) {
        if (lists == null) {
            return;
        }
        for (int i = lists.position(); i < lists.limit(); i++) {
            callList.accept(listBase + lists.get(i));
        }
    }

    void reset(final int restoredMaxAttribDepth) {
        sideEffects.clear();
        listBase = 0;
        maxAttribStackDepth = Math.min(attribMasks.length, Math.max(1, restoredMaxAttribDepth));
        resetCompileState();
    }

    private void resetCompileState() {
        compilingListId = 0;
        compilingListMode = 0;
        compilingEffects = 0;
        tentativeEffects = 0;
        attribDepth = 0;
    }

}
