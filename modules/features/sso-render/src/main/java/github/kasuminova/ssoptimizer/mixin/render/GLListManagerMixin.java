package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.util.GLListManager;
import com.fs.graphics.util.GLListManager.GLListToken;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 在渲染线程分离模式下全面接管 {@link GLListManager}，
 * 改由线程安全、零 Display List 的 {@link RetainedListManager} 提供流式字节缓存与回放。
 */
@Mixin(GLListManager.class)
public abstract class GLListManagerMixin {

    @Inject(method = "beginList()Lcom/fs/graphics/util/GLListManager$GLListToken;", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$beginList(final CallbackInfoReturnable<GLListToken> cir) {
        cir.setReturnValue(RetainedListManager.beginList());
    }

    @Inject(method = "endList()V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$endList(final CallbackInfo ci) {
        RetainedListManager.endList();
        ci.cancel();
    }

    @Inject(method = "callList(Lcom/fs/graphics/util/GLListManager$GLListToken;)Z", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$callList(final GLListToken token, final CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(RetainedListManager.callList(token));
    }

    @Inject(method = "invalidateList(Lcom/fs/graphics/util/GLListManager$GLListToken;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$invalidateList(final GLListToken token, final CallbackInfo ci) {
        RetainedListManager.invalidateList(token);
        ci.cancel();
    }

    @Inject(method = "nextFrame()V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$nextFrame(final CallbackInfo ci) {
        RetainedListManager.nextFrame();
        ci.cancel();
    }

    /**
     * 0.985 新增方法，0.98a 中不存在；0.98a 的上下文重建失效由 BridgeSupport.onContextRecreated 同步触发。
     */
    @Inject(method = "reset()V", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void ssoptimizer$reset(final CallbackInfo ci) {
        RetainedListManager.reset();
        ci.cancel();
    }

}
