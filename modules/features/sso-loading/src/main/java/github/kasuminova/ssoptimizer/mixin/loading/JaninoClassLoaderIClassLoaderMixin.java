package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.spec.Lwjgl2ClassArchive;
import org.codehaus.janino.IClass;
import org.codehaus.janino.IClassLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 拦截 ClassLoaderIClassLoader，使 ReflectionIClass 与 LWJGL 2 的 ClassFileIClass 共用同一个 IClassLoader，
 * 避免跨加载器引用 org.lwjgl.* 类型时出现同名类不等价问题。
 */
@Mixin(targets = "org.codehaus.janino.ClassLoaderIClassLoader")
public abstract class JaninoClassLoaderIClassLoaderMixin extends IClassLoader {

    protected JaninoClassLoaderIClassLoaderMixin() {
        super(null);
    }

    @Inject(
            method = "findIClass(Ljava/lang/String;)Lorg/codehaus/janino/IClass;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$resolveLwjgl2IClass(final String type,
                                                 final CallbackInfoReturnable<IClass> cir)
            throws ClassNotFoundException {
        final IClass iClass = Lwjgl2ClassArchive.defaultInstance().findIClass(this, type);
        if (iClass != null) {
            this.defineIClass(iClass);
            cir.setReturnValue(iClass);
        }
    }

}
