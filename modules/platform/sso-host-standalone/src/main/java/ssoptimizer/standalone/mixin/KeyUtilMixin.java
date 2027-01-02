package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.lang.reflect.Field;

/**
 * LWJGLY 将 Keyboard.KEY_* 常量定义在实现的常量接口中，Class.getDeclaredFields() 无法读取继承的接口常量，
 * 导致 KeyUtil 无法建立键名映射而显示为 unknown_&lt;code&gt;。重定向为 Class.getFields() 以读取全部公开键位常量。
 */
@Mixin(targets = "com.fs.starfarer.title.KeyUtil", remap = false)
public abstract class KeyUtilMixin {

    @Redirect(
            method = "initKeyMaps()V",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/lang/Class;getDeclaredFields()[Ljava/lang/reflect/Field;"
            )
    )
    private static Field[] ssoptimizer$readInheritedKeyConstants(Class<?> clazz) {
        return clazz.getFields();
    }

}
