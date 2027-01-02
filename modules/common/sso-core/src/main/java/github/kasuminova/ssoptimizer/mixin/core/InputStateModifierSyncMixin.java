package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 原版 InputState 仅在消费 Keyboard.next() 边沿事件后才置起修饰键标志，且 MOUSE_MOVE 生成于键盘事件之前。
 * 窗口激活时在帧首按实时物理键状态补齐修饰键按下态，防止边沿事件丢失或滞后一帧导致 Alt 快速转移等操作失效。
 */
@Mixin(targets = GameClassNames.INPUT_STATE)
public abstract class InputStateModifierSyncMixin {

    @Shadow(remap = false)
    private static boolean leftShiftDown;

    @Shadow(remap = false)
    private static boolean rightShiftDown;

    @Shadow(remap = false)
    private static boolean leftCtrlDown;

    @Shadow(remap = false)
    private static boolean rightCtrlDown;

    @Shadow(remap = false)
    private static boolean leftAltDown;

    @Shadow(remap = false)
    private static boolean rightAltDown;

    @Inject(method = "getEvents()Lcom/fs/starfarer/util/InputEventList;", at = @At("HEAD"), remap = false)
    private static void ssoptimizer$syncPressedModifiers(final CallbackInfoReturnable<InputEventList> cir) {
        if (!Display.isActive()) {
            return;
        }
        if (Keyboard.isKeyDown(Keyboard.KEY_LMENU)) {
            leftAltDown = true;
        }
        if (Keyboard.isKeyDown(Keyboard.KEY_RMENU)) {
            rightAltDown = true;
        }
        if (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_LMETA)) {
            leftCtrlDown = true;
        }
        if (Keyboard.isKeyDown(Keyboard.KEY_RCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RMETA)) {
            rightCtrlDown = true;
        }
        if (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT)) {
            leftShiftDown = true;
        }
        if (Keyboard.isKeyDown(Keyboard.KEY_RSHIFT)) {
            rightShiftDown = true;
        }
    }

}
