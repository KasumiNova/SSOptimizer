package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.util.ScissorStack;
import github.kasuminova.ssoptimizer.common.render.ui.UiScissorClip;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ScissorStack.class, remap = false)
public abstract class ScissorStackMixin {

    @Overwrite(remap = false)
    public static ScissorStack.ScissorRect peek() {
        return UiScissorClip.peekRect();
    }

    @Overwrite(remap = false)
    public static void applyCurrentRect() {
        UiScissorClip.applyCurrentRect();
    }

    @Overwrite(remap = false)
    public static void push(final int x, final int y, final int width, final int height) {
        UiScissorClip.pushRect(x, y, width, height);
    }

    @Overwrite(remap = false)
    public static void pop() {
        UiScissorClip.popRect();
    }

    @Inject(method = "disableScissor()V", at = @At("TAIL"), remap = false)
    private static void ssoptimizer$onDisableScissor(final CallbackInfo ci) {
        UiScissorClip.onDisable();
    }

}
