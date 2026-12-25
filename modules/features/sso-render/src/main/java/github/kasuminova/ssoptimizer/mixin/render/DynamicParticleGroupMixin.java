package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.DynamicParticleGroup;
import github.kasuminova.ssoptimizer.common.render.particle.DynamicParticleGroupRenderHelper;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleGroupAccess;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleRingBuffer;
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
    private transient ParticleRingBuffer ssoptimizer$ring;

    @Unique
    private transient boolean ssoptimizer$externalListExposed;

    @Unique
    private transient boolean ssoptimizer$pendingRestoreFromList;

    @Unique
    private ParticleRingBuffer ssoptimizer$ensureRing() {
        if (this.ssoptimizer$ring == null) {
            int initCap = (this.limit > 0 && this.limit < 64) ? this.limit : 16;
            this.ssoptimizer$ring = new ParticleRingBuffer(initCap);
        }
        if (this.ssoptimizer$pendingRestoreFromList) {
            this.ssoptimizer$pendingRestoreFromList = false;
            if (this.particles != null && !this.particles.isEmpty()) {
                this.ssoptimizer$ring.loadFrom(this.particles);
            }
        }
        return this.ssoptimizer$ring;
    }

    @Overwrite(remap = false)
    public int size() {
        if (this.ssoptimizer$externalListExposed || this.ssoptimizer$pendingRestoreFromList) {
            return this.particles != null ? this.particles.size() : 0;
        }
        return this.ssoptimizer$ring != null ? this.ssoptimizer$ring.size() : 0;
    }

    @Overwrite(remap = false)
    public boolean isEmpty() {
        if (this.ssoptimizer$externalListExposed || this.ssoptimizer$pendingRestoreFromList) {
            return this.particles == null || this.particles.isEmpty();
        }
        return this.ssoptimizer$ring == null || this.ssoptimizer$ring.isEmpty();
    }

    @Overwrite(remap = false)
    public void add(BaseParticle particle) {
        if (this.ssoptimizer$externalListExposed) {
            if (this.particles == null) {
                this.particles = new LinkedList<>();
            }
            if (this.particles.size() >= this.limit && !this.particles.isEmpty()) {
                this.particles.removeFirst();
            }
            this.particles.add(particle);
            return;
        }
        ssoptimizer$ensureRing().add(particle, this.limit);
    }

    @Overwrite(remap = false)
    public void advance(float amount) {
        if (this.ssoptimizer$externalListExposed) {
            DynamicParticleGroupRenderHelper.advanceListInPlace(this.particles, amount);
            return;
        }
        if (this.ssoptimizer$pendingRestoreFromList) {
            ssoptimizer$ensureRing();
        }
        if (this.ssoptimizer$ring != null && !this.ssoptimizer$ring.isEmpty()) {
            this.ssoptimizer$ring.advance(amount);
        }
    }

    @Overwrite(remap = false)
    public void render(float dx, float dy) {
        if (this.ssoptimizer$externalListExposed) {
            DynamicParticleGroupRenderHelper.renderList(this.particles, dx, dy);
            return;
        }
        if (this.ssoptimizer$pendingRestoreFromList) {
            ssoptimizer$ensureRing();
        }
        if (this.ssoptimizer$ring != null && !this.ssoptimizer$ring.isEmpty()) {
            DynamicParticleGroupRenderHelper.renderRing(this.ssoptimizer$ring, dx, dy);
        }
    }

    @Overwrite(remap = false)
    public List<BaseParticle> getParticles() {
        if (!this.ssoptimizer$externalListExposed) {
            if (this.particles == null) {
                this.particles = new LinkedList<>();
            }
            if (this.ssoptimizer$ring != null && !this.ssoptimizer$ring.isEmpty()) {
                this.particles.clear();
                this.ssoptimizer$ring.drainTo(this.particles);
            }
            this.ssoptimizer$ring = null;
            this.ssoptimizer$pendingRestoreFromList = false;
            this.ssoptimizer$externalListExposed = true;
        }
        return this.particles;
    }

    /** XStream 序列化前将环形缓冲同步回原 {@code particles} 链表；不加 @Unique 以保留字面方法名。 */
    private Object writeReplace() {
        if (!this.ssoptimizer$externalListExposed
                && this.ssoptimizer$ring != null
                && !this.ssoptimizer$ring.isEmpty()) {
            if (this.particles == null) {
                this.particles = new LinkedList<>();
            } else {
                this.particles.clear();
            }
            this.ssoptimizer$ring.drainTo(this.particles);
            this.ssoptimizer$ring = null;
            this.ssoptimizer$pendingRestoreFromList = true;
        }
        return this;
    }

    /** XStream 反序列化后重置瞬态状态并由 {@code particles} 懒恢复回环形缓冲；不加 @Unique。 */
    private Object readResolve() {
        this.ssoptimizer$ring = null;
        this.ssoptimizer$externalListExposed = false;
        if (this.particles == null) {
            this.particles = new LinkedList<>();
        }
        this.ssoptimizer$pendingRestoreFromList = !this.particles.isEmpty();
        return this;
    }

    @Override
    public ParticleRingBuffer ssoptimizer$getRingForParallel() {
        if (this.ssoptimizer$externalListExposed) {
            return null;
        }
        if (this.ssoptimizer$pendingRestoreFromList) {
            ssoptimizer$ensureRing();
        }
        return this.ssoptimizer$ring;
    }

    @Override
    public boolean ssoptimizer$isExternalListExposed() {
        return this.ssoptimizer$externalListExposed;
    }
}
