package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.graphics.TextureObject;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.ResidencyAwareTextureMap;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResidency;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * 禁止在此 Mixin 新增字段，以免破坏按字段数量探测 TextureManager 的外部代码。
 */
@Mixin(targets = GameClassNames.TEXTURE_MANAGER_DOTTED)
public abstract class TextureManagerMixin {

    @Shadow(remap = false)
    protected static Map<String, TextureObject> textureMap;

    @Inject(method = "<clinit>", at = @At("TAIL"), remap = false)
    private static void ssoptimizer$wrapTextureMap(final CallbackInfo ci) {
        textureMap = ResidencyAwareTextureMap.wrap(
                textureMap,
                TextureResidency::ensureMaterializedForExternalAccess,
                TextureResidency::markExternallyReplaced
        );
    }

    @Redirect(
            method = {"getTexture(Ljava/lang/String;)Lcom/fs/graphics/TextureObject;",
                    "reloadTexturesWithPrefix(Ljava/lang/String;)V",
                    "reloadDeferredTextures()V"},
            at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"),
            remap = false
    )
    private static @Nullable Object ssoptimizer$internalGet(final Map<String, TextureObject> map, final Object key) {
        return ResidencyAwareTextureMap.internalGet(map, key);
    }

    @Redirect(
            method = "registerTexture(Ljava/lang/String;Lcom/fs/graphics/TextureObject;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
            remap = false
    )
    private static @Nullable Object ssoptimizer$internalPut(final Map<String, TextureObject> map,
                                                            final Object key,
                                                            final Object value) {
        return ResidencyAwareTextureMap.internalPut(map, (String) key, (TextureObject) value);
    }

    @Redirect(
            method = "removeTexture(Ljava/lang/String;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;remove(Ljava/lang/Object;)Ljava/lang/Object;"),
            remap = false
    )
    private static @Nullable Object ssoptimizer$internalRemove(final Map<String, TextureObject> map, final Object key) {
        return ResidencyAwareTextureMap.internalRemove(map, key);
    }

    @Redirect(
            method = "clearTextures()V",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;clear()V"),
            remap = false
    )
    private static void ssoptimizer$internalClear(final Map<String, TextureObject> map) {
        ResidencyAwareTextureMap.internalClear(map);
    }

}
