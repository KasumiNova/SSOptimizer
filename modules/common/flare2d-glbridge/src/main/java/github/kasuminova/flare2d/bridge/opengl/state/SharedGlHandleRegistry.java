package github.kasuminova.flare2d.bridge.opengl.state;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

final class SharedGlHandleRegistry {

    private static final int FAST_LIMIT = 65536;

    private final LiveIdSet  liveTextures        = new LiveIdSet();
    private final LiveIdSet  knownTex2d          = new LiveIdSet();
    private final LiveIdSet  deletedTextures     = new LiveIdSet();
    private final LiveIdSet  absentTextures      = new LiveIdSet();
    private final AtomicLong absentTexturesEpoch = new AtomicLong(-1L);

    private final LiveIdSet  livePrograms        = new LiveIdSet();
    private final LiveIdSet  deletedPrograms     = new LiveIdSet();
    private final LiveIdSet  absentPrograms      = new LiveIdSet();
    private final AtomicLong absentProgramsEpoch = new AtomicLong(-1L);

    private volatile boolean auxActivityObserved;

    void markAuxActivity() {
        auxActivityObserved = true;
    }

    boolean hasAuxActivityObserved() {
        return auxActivityObserved;
    }

    void addTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        deletedTextures.remove(texture);
        absentTextures.remove(texture);
        liveTextures.add(texture);
    }

    void removeTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        liveTextures.remove(texture);
        knownTex2d.remove(texture);
        deletedTextures.add(texture);
    }

    void markTexture2d(final int texture) {
        if (texture > 0) {
            knownTex2d.add(texture);
        }
    }

    void markTextureNon2d(final int texture) {
        if (texture > 0) {
            knownTex2d.remove(texture);
        }
    }

    boolean isTexture2d(final int texture) {
        return knownTex2d.contains(texture);
    }

    boolean isTextureLive(final int texture) {
        return liveTextures.contains(texture);
    }

    boolean wasTextureDeleted(final int texture) {
        return deletedTextures.contains(texture);
    }

    boolean isTextureKnownAbsent(final int texture, final long auxEpoch) {
        return absentTexturesEpoch.get() == auxEpoch && absentTextures.contains(texture);
    }

    void markTextureAbsent(final int texture, final long auxEpoch) {
        if (texture <= 0) {
            return;
        }
        final long prev = absentTexturesEpoch.get();
        if (prev != auxEpoch && absentTexturesEpoch.compareAndSet(prev, auxEpoch)) {
            absentTextures.clear();
        }
        if (absentTexturesEpoch.get() == auxEpoch) {
            absentTextures.add(texture);
        }
    }

    void addProgram(final int program) {
        if (program <= 0) {
            return;
        }
        deletedPrograms.remove(program);
        absentPrograms.remove(program);
        livePrograms.add(program);
    }

    void removeProgram(final int program) {
        if (program <= 0) {
            return;
        }
        livePrograms.remove(program);
        deletedPrograms.add(program);
    }

    boolean isProgramLive(final int program) {
        return livePrograms.contains(program);
    }

    boolean wasProgramDeleted(final int program) {
        return deletedPrograms.contains(program);
    }

    boolean isProgramKnownAbsent(final int program, final long auxEpoch) {
        return absentProgramsEpoch.get() == auxEpoch && absentPrograms.contains(program);
    }

    void markProgramAbsent(final int program, final long auxEpoch) {
        if (program <= 0) {
            return;
        }
        final long prev = absentProgramsEpoch.get();
        if (prev != auxEpoch && absentProgramsEpoch.compareAndSet(prev, auxEpoch)) {
            absentPrograms.clear();
        }
        if (absentProgramsEpoch.get() == auxEpoch) {
            absentPrograms.add(program);
        }
    }

    void clear() {
        liveTextures.clear();
        knownTex2d.clear();
        deletedTextures.clear();
        absentTextures.clear();
        absentTexturesEpoch.set(-1L);
        livePrograms.clear();
        deletedPrograms.clear();
        absentPrograms.clear();
        absentProgramsEpoch.set(-1L);
        auxActivityObserved = false;
    }

    private static final class LiveIdSet {

        private final AtomicLongArray words    = new AtomicLongArray(FAST_LIMIT >>> 6);
        private final Set<Integer>    overflow = ConcurrentHashMap.newKeySet();

        void add(final int id) {
            if (id <= 0) {
                return;
            }
            if (id < FAST_LIMIT) {
                final int idx = id >>> 6;
                final long bit = 1L << id;
                long current = words.get(idx);
                if ((current & bit) != 0L) {
                    return;
                }
                while (!words.compareAndSet(idx, current, current | bit)) {
                    current = words.get(idx);
                    if ((current & bit) != 0L) {
                        return;
                    }
                }
                return;
            }
            overflow.add(id);
        }

        void remove(final int id) {
            if (id <= 0) {
                return;
            }
            if (id < FAST_LIMIT) {
                final int idx = id >>> 6;
                final long bit = 1L << id;
                long current = words.get(idx);
                if ((current & bit) == 0L) {
                    return;
                }
                while (!words.compareAndSet(idx, current, current & ~bit)) {
                    current = words.get(idx);
                    if ((current & bit) == 0L) {
                        return;
                    }
                }
                return;
            }
            overflow.remove(id);
        }

        boolean contains(final int id) {
            if (id <= 0) {
                return false;
            }
            if (id < FAST_LIMIT) {
                return (words.get(id >>> 6) & (1L << id)) != 0L;
            }
            return overflow.contains(id);
        }

        void clear() {
            for (int i = 0; i < words.length(); i++) {
                if (words.get(i) != 0L) {
                    words.set(i, 0L);
                }
            }
            if (!overflow.isEmpty()) {
                overflow.clear();
            }
        }

    }

}
