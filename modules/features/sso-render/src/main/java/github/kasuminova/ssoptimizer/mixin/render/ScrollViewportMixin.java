package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.ui.PositionImpl;
import com.fs.starfarer.ui.ScrollPanelImpl;
import github.kasuminova.ssoptimizer.common.render.ui.UiScissorClip;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = ScrollPanelImpl.ScrollViewport.class, remap = false)
public abstract class ScrollViewportMixin {

    @Redirect(
            method = "renderImpl(F)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/ui/PositionImpl;intersects(Lcom/fs/starfarer/ui/PositionImpl;)Z",
                    ordinal = 0
            ),
            remap = false
    )
    private boolean ssoptimizer$intersectsWithActiveScissor(final PositionImpl childPos,
                                                            final PositionImpl viewportPos) {
        return childPos.intersects(viewportPos) && UiScissorClip.intersectsActiveClip(childPos);
    }

}
