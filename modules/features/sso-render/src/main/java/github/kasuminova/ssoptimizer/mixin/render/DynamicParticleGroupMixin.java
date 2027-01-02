package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.DynamicParticleGroup;
import github.kasuminova.ssoptimizer.common.render.particle.DynamicParticleGroupRenderHelper;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleGroupAccess;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleRingBuffer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.LinkedList;
import java.util.List;

/**
 * 将 {@link DynamicParticleGroup} 的内部存储切换为紧凑环形数组 {@link ParticleRingBuffer}，
 * 消除 {@link LinkedList} 节点分配与 {@code advance} 的 {@code removeAll} 平方级遍历，
 * 并在战斗世界空间渲染中启用保守视口 AABB 裁剪。
 */
@Mixin(DynamicParticleGroup.class)
public abstract class DynamicParticleGroupMixin implements ParticleGroupAccess {

    @Shadow(remap = false)
    private LinkedList<BaseParticle> particles;

    @Shadow(remap = false)
    private int limit;

    @Unique
    private transient volatile @Nullable ParticleRingBuffer ssoptimizer$ring;

    @Unique
    private transient volatile boolean ssoptimizer$externalListExposed;

    @Unique
    private transient volatile boolean ssoptimizer$pendingRestoreFromList;

    @Unique
    private synchronized @Nullable ParticleRingBuffer ssoptimizer$ensureRingLocked() {
        if (this.ssoptimizer$externalListExposed) {
            return null;
        }
        ParticleRingBuffer ring = this.ssoptimizer$ring;
        if (ring == null) {
            int initCap = (this.limit > 0 && this.limit < 64) ? this.limit : 16;
            ring = new ParticleRingBuffer(initCap);
        }
        if (this.ssoptimizer$pendingRestoreFromList) {
            if (this.particles != null && !this.particles.isEmpty()) {
                ring.loadFrom(this.particles);
            }
            this.ssoptimizer$ring = ring;
            this.ssoptimizer$pendingRestoreFromList = false;
        } else {
            this.ssoptimizer$ring = ring;
        }
        return ring;
    }

    @Overwrite(remap = false)
    public int size() {
        if (!this.ssoptimizer$externalListExposed && !this.ssoptimizer$pendingRestoreFromList) {
            ParticleRingBuffer ring = this.ssoptimizer$ring;
            if (ring != null) {
                int count = ring.sizeIfActive();
                if (count >= 0) {
                    return count;
                }
            } else if (!this.ssoptimizer$externalListExposed && !this.ssoptimizer$pendingRestoreFromList) {
                return 0;
            }
        }
        synchronized (this) {
            if (this.ssoptimizer$externalListExposed || this.ssoptimizer$pendingRestoreFromList) {
                return this.particles != null ? this.particles.size() : 0;
            }
            ParticleRingBuffer current = this.ssoptimizer$ring;
            return current != null ? current.size() : 0;
        }
    }

    @Overwrite(remap = false)
    public boolean isEmpty() {
        return size() == 0;
    }

    @Overwrite(remap = false)
    public void add(@Nullable BaseParticle particle) {
        if (!this.ssoptimizer$externalListExposed && !this.ssoptimizer$pendingRestoreFromList) {
            ParticleRingBuffer ring = this.ssoptimizer$ring;
            if (ring != null && ring.tryAdd(particle, this.limit)) {
                return;
            }
        }
        synchronized (this) {
            if (!this.ssoptimizer$externalListExposed) {
                ParticleRingBuffer ring = ssoptimizer$ensureRingLocked();
                if (ring != null && ring.tryAdd(particle, this.limit)) {
                    return;
                }
            }
            if (particle == null) {
                DynamicParticleGroupRenderHelper.logNullParticleIgnored("DynamicParticleGroup.add", 1);
                return;
            }
            if (this.particles == null) {
                this.particles = new LinkedList<>();
            }
            if (this.particles.size() >= this.limit && !this.particles.isEmpty()) {
                this.particles.removeFirst();
            }
            this.particles.add(particle);
        }
    }

    @Overwrite(remap = false)
    public void advance(float amount) {
        if (!this.ssoptimizer$externalListExposed && !this.ssoptimizer$pendingRestoreFromList) {
            ParticleRingBuffer ring = this.ssoptimizer$ring;
            if (ring != null) {
                if (ring.tryAdvance(amount)) {
                    return;
                }
            } else if (!this.ssoptimizer$externalListExposed && !this.ssoptimizer$pendingRestoreFromList) {
                return;
            }
        }
        while (true) {
            ParticleRingBuffer ring;
            synchronized (this) {
                if (this.ssoptimizer$externalListExposed) {
                    DynamicParticleGroupRenderHelper.advanceListInPlace(this.particles, amount);
                    return;
                }
                ring = this.ssoptimizer$pendingRestoreFromList
                        ? ssoptimizer$ensureRingLocked()
                        : this.ssoptimizer$ring;
                if (ring == null) {
                    return;
                }
            }
            if (ring.tryAdvance(amount)) {
                return;
            }
        }
    }

    @Overwrite(remap = false)
    public void render(float dx, float dy) {
        if (!this.ssoptimizer$externalListExposed && !this.ssoptimizer$pendingRestoreFromList) {
            ParticleRingBuffer ring = this.ssoptimizer$ring;
            if (ring != null) {
                if (DynamicParticleGroupRenderHelper.tryRenderRing(ring, dx, dy)) {
                    return;
                }
            } else if (!this.ssoptimizer$externalListExposed && !this.ssoptimizer$pendingRestoreFromList) {
                return;
            }
        }
        while (true) {
            ParticleRingBuffer ring;
            synchronized (this) {
                if (this.ssoptimizer$externalListExposed) {
                    DynamicParticleGroupRenderHelper.renderList(this.particles, dx, dy);
                    return;
                }
                ring = this.ssoptimizer$pendingRestoreFromList
                        ? ssoptimizer$ensureRingLocked()
                        : this.ssoptimizer$ring;
                if (ring == null) {
                    return;
                }
            }
            if (DynamicParticleGroupRenderHelper.tryRenderRing(ring, dx, dy)) {
                return;
            }
        }
    }

    @Overwrite(remap = false)
    public synchronized List<BaseParticle> getParticles() {
        if (!this.ssoptimizer$externalListExposed) {
            if (this.particles == null) {
                this.particles = new LinkedList<>();
            }
            ParticleRingBuffer ring = this.ssoptimizer$ring;
            if (ring != null) {
                this.particles.clear();
                ring.drainAndRetire(this.particles);
            }
            this.ssoptimizer$pendingRestoreFromList = false;
            this.ssoptimizer$externalListExposed = true;
            this.ssoptimizer$ring = null;
        }
        return this.particles;
    }

    /**
     * XStream 序列化前将环形缓冲同步回原 {@code particles} 链表；不加 @Unique 以保留字面方法名。
     */
    private synchronized Object writeReplace() {
        ParticleRingBuffer ring = this.ssoptimizer$ring;
        if (!this.ssoptimizer$externalListExposed && ring != null) {
            if (this.particles == null) {
                this.particles = new LinkedList<>();
            } else {
                this.particles.clear();
            }
            ring.drainAndRetire(this.particles);
            this.ssoptimizer$pendingRestoreFromList = !this.particles.isEmpty();
            this.ssoptimizer$ring = null;
        }
        return this;
    }

    /**
     * XStream 反序列化后重置瞬态状态并由 {@code particles} 懒恢复回环形缓冲；不加 @Unique。
     */
    private synchronized Object readResolve() {
        this.ssoptimizer$ring = null;
        if (this.particles == null) {
            this.particles = new LinkedList<>();
        }
        this.ssoptimizer$pendingRestoreFromList = !this.particles.isEmpty();
        this.ssoptimizer$externalListExposed = false;
        return this;
    }

    @Override
    public @Nullable ParticleRingBuffer ssoptimizer$getRingForParallel() {
        if (this.ssoptimizer$externalListExposed) {
            return null;
        }
        if (this.ssoptimizer$pendingRestoreFromList) {
            return ssoptimizer$ensureRingLocked();
        }
        return this.ssoptimizer$ring;
    }

    @Override
    public boolean ssoptimizer$isExternalListExposed() {
        return this.ssoptimizer$externalListExposed;
    }

}
