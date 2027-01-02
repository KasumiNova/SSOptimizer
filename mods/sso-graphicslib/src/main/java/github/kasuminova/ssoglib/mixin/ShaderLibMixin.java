package github.kasuminova.ssoglib.mixin;

import com.fs.starfarer.api.Global;
import github.kasuminova.ssoglib.pipeline.ViewportSizing;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import org.apache.log4j.Level;
import org.dark.shaders.util.ShaderLib;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ShaderLib.class, remap = false)
public abstract class ShaderLibMixin {

    @Shadow
    private static int RTTSizeX;

    @Shadow
    private static int RTTSizeY;

    @Shadow
    private static int displayWidth;

    @Shadow
    private static int displayHeight;

    @Shadow
    private static double texCXRatio;

    @Shadow
    private static double texCYRatio;

    @Shadow
    private static float squareTrans;

    @Shadow
    private static boolean enabled;

    @Shadow
    private static boolean isForegroundRendered;

    @Shadow
    private static boolean isForegroundEmpty;

    @Shadow
    private static boolean isFirstFrame;

    @Shadow
    private static int foregroundBufferId;

    @Shadow
    private static int auxiliaryBufferId;

    @Shadow
    private static int foregroundBufferTex;

    @Shadow
    private static int auxiliaryBufferTex;

    @Inject(
            method = "init",
            at = @At(value = "INVOKE", target = "Lorg/dark/shaders/util/GraphicsLibSettings;load()V")
    )
    private static void ssoGlib$applyNpotSizingAndBindBridge(CallbackInfo ci) {
        GlibRuntimeBridge.bindShaderLibState(
                () -> enabled,
                () -> isForegroundRendered,
                value -> isForegroundRendered = value,
                value -> isForegroundEmpty = value,
                () -> foregroundBufferTex,
                () -> auxiliaryBufferTex
        );
        GlibRuntimeBridge.bindScreenCopyState(
                () -> isFirstFrame,
                value -> isFirstFrame = value
        );

        boolean npotSupported = GlibRuntimeBridge.isNpotTextureSupported();
        if (!npotSupported || displayWidth <= 0 || displayHeight <= 0) {
            return;
        }

        int oldW = RTTSizeX;
        int oldH = RTTSizeY;
        ViewportSizing sizing = ViewportSizing.compute(
                displayWidth, displayHeight, GlibRuntimeBridge.displayPixelScaleFactor(), true);
        RTTSizeX = sizing.rttWidth();
        RTTSizeY = sizing.rttHeight();
        texCXRatio = sizing.texCXRatio();
        texCYRatio = sizing.texCYRatio();
        squareTrans = sizing.squareTrans();

        Global.getLogger(ShaderLib.class).log(Level.INFO,
                "[SSO-GraphicsLib] 已启用精确视口 FBO 尺寸: " + RTTSizeX + "x" + RTTSizeY
                        + "（原 POT=" + oldW + "x" + oldH + ", display=" + displayWidth + "x" + displayHeight + "）");
    }

    @Inject(method = "makeFramebuffer", at = @At("HEAD"), cancellable = true)
    private static void ssoGlib$makeTrackedFramebuffer(int attachment, int texture, int texWidth,
                                                       int texHeight, int mipLevel,
                                                       CallbackInfoReturnable<Integer> cir) {
        int bufferId = GlibRuntimeBridge.makeTrackedFramebuffer(attachment, texture, texWidth, texHeight, mipLevel);
        cir.setReturnValue(bufferId);
    }

    @Inject(method = "unloadCoreData", at = @At("HEAD"))
    private static void ssoGlib$releaseTrackedRenderbuffers(CallbackInfo ci) {
        GlibRuntimeBridge.releaseRenderbufferForFbo(foregroundBufferId);
        GlibRuntimeBridge.releaseRenderbufferForFbo(auxiliaryBufferId);
    }

}
