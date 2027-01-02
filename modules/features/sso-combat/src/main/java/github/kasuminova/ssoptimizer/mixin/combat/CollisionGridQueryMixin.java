package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.CollisionGridQuery;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridBvh;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridBvhAccess;
import github.kasuminova.ssoptimizer.common.combat.ai.grid.CollisionGridQueryHelper;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 默认使用 {@link CollisionGridBvh} 处理碰撞网格写入与查询，并在构造期跳过废弃的 {@code List[][]} 分配。
 * {@code combat.collisionBvh=false} 时保留均匀网格写入，并使用 fastutil 收集查询结果。
 */
@Mixin(targets = GameClassNames.COLLISION_GRID_QUERY_DOTTED)
public abstract class CollisionGridQueryMixin implements CollisionGridBvhAccess {

    @Shadow(remap = false, aliases = "cells")
    private List<Object>[][] ssoptimizer$cells;

    @Shadow(remap = false, aliases = "gridWidth")
    private int ssoptimizer$gridWidth;

    @Shadow(remap = false, aliases = "gridHeight")
    private int ssoptimizer$gridHeight;

    @Shadow(remap = false, aliases = "baseX")
    private int ssoptimizer$baseX;

    @Shadow(remap = false, aliases = "baseY")
    private int ssoptimizer$baseY;

    @Shadow(remap = false, aliases = "cellSize")
    private float ssoptimizer$cellSize;

    @Unique
    private @Nullable CollisionGridBvh ssoptimizer$bvh;

    @Redirect(
            method = "<init>(FFFFF)V",
            remap = false,
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/starfarer/combat/CollisionGridQuery;gridWidth:I",
                    opcode = Opcodes.GETFIELD
            )
    )
    private int ssoptimizer$skipCellsAllocWidth(final CollisionGridQuery self) {
        return CollisionGridBvh.isEnabled() ? 0 : this.ssoptimizer$gridWidth;
    }

    @Redirect(
            method = "<init>(FFFFF)V",
            remap = false,
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/starfarer/combat/CollisionGridQuery;gridHeight:I",
                    opcode = Opcodes.GETFIELD
            )
    )
    private int ssoptimizer$skipCellsAllocHeight(final CollisionGridQuery self) {
        return CollisionGridBvh.isEnabled() ? 0 : this.ssoptimizer$gridHeight;
    }

    @Unique
    private CollisionGridBvh ssoptimizer$bvh() {
        CollisionGridBvh bvh = ssoptimizer$bvh;
        if (bvh == null) {
            bvh = new CollisionGridBvh(
                    ssoptimizer$baseX, ssoptimizer$baseY,
                    ssoptimizer$gridWidth, ssoptimizer$gridHeight,
                    ssoptimizer$cellSize);
            ssoptimizer$bvh = bvh;
        }
        return bvh;
    }

    @Override
    @Unique
    public @Nullable CollisionGridBvh ssoptimizer$getBvhOrNull() {
        return CollisionGridBvh.isEnabled() ? ssoptimizer$bvh() : null;
    }

    @Override
    @Unique
    public void ssoptimizer$ensureBuilt() {
        if (CollisionGridBvh.isEnabled()) {
            ssoptimizer$bvh().ensureBuilt();
        }
    }

    @Override
    @Unique
    public boolean ssoptimizer$updateObjectIfBvh(final @Nullable Object object,
                                                 final float centerX,
                                                 final float centerY,
                                                 final float width,
                                                 final float height) {
        if (!CollisionGridBvh.isEnabled()) {
            return false;
        }
        ssoptimizer$bvh().updateObject(object, centerX, centerY, width, height);
        return true;
    }

    @Override
    @Unique
    public void ssoptimizer$recycleForReuse() {
        final CollisionGridBvh bvh = ssoptimizer$bvh;
        if (bvh != null) {
            bvh.recycleForReuse();
        }
    }

    @Overwrite(remap = false)
    public void addObject(final @Nullable Object object, final Vector2f location, final float width, final float height) {
        if (CollisionGridBvh.isEnabled()) {
            ssoptimizer$bvh().addObject(object, location.x, location.y, width, height);
            return;
        }
        ssoptimizer$writeCells(object, location, width, height, true);
    }

    @Overwrite(remap = false)
    public void removeObject(final @Nullable Object object, final Vector2f location, final float width, final float height) {
        if (CollisionGridBvh.isEnabled()) {
            ssoptimizer$bvh().removeObject(object, location.x, location.y, width, height);
            return;
        }
        ssoptimizer$writeCells(object, location, width, height, false);
    }

    @Overwrite(remap = false)
    public Iterator<? extends @Nullable Object> getCheckIterator(final Vector2f center, final float width, final float height) {
        if (CollisionGridBvh.isEnabled()) {
            return ssoptimizer$bvh().getCheckIterator(center.x, center.y, width, height);
        }
        return CollisionGridQueryHelper.getCheckIterator(
                ssoptimizer$cells, ssoptimizer$gridWidth, ssoptimizer$gridHeight,
                ssoptimizer$baseX, ssoptimizer$baseY, ssoptimizer$cellSize,
                center.x, center.y, width, height);
    }

    @Unique
    private void ssoptimizer$writeCells(final @Nullable Object object,
                                        final Vector2f location,
                                        final float width,
                                        final float height,
                                        final boolean add) {
        final int minX = (int) (ssoptimizer$baseX + (location.x - width / 2.0F) / ssoptimizer$cellSize);
        final int minY = (int) (ssoptimizer$baseY + (location.y - height / 2.0F) / ssoptimizer$cellSize);
        final int maxX = (int) (ssoptimizer$baseX + (location.x + width / 2.0F) / ssoptimizer$cellSize);
        final int maxY = (int) (ssoptimizer$baseY + (location.y + height / 2.0F) / ssoptimizer$cellSize);

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                if (x < 0 || x >= ssoptimizer$gridWidth || y < 0 || y >= ssoptimizer$gridHeight) {
                    continue;
                }
                if (add) {
                    if (ssoptimizer$cells[x][y] == null) {
                        ssoptimizer$cells[x][y] = new ArrayList<>();
                    }
                    ssoptimizer$cells[x][y].add(object);
                } else if (ssoptimizer$cells[x][y] != null) {
                    ssoptimizer$cells[x][y].remove(object);
                }
            }
        }
    }

}
