package github.kasuminova.ssoglib.mixin;

import com.fs.starfarer.api.Global;
import github.kasuminova.ssoglib.pipeline.ViewportSizing;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import org.apache.log4j.Level;
import org.dark.shaders.util.ShaderLib;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;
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

    @Shadow
    private static boolean useFramebufferCore;

    @Shadow
    private static boolean useFramebufferARB;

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

        boolean npotSupported = GLContext.getCapabilities().OpenGL20
                || GLContext.getCapabilities().GL_ARB_texture_non_power_of_two;
        if (!npotSupported || displayWidth <= 0 || displayHeight <= 0) {
            return;
        }

        int oldW = RTTSizeX;
        int oldH = RTTSizeY;
        ViewportSizing sizing = ViewportSizing.compute(
                displayWidth, displayHeight, Display.getPixelScaleFactor(), true);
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
        if (useFramebufferCore) {
            int rbStencilId = GL30.glGenRenderbuffers();
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, rbStencilId);
            GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_STENCIL_INDEX8, texWidth, texHeight);
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);

            int bufferId = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bufferId);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, texture, mipLevel);
            GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, rbStencilId);

            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                Global.getLogger(ShaderLib.class).log(Level.ERROR, "Couldn't make framebuffer! Error: " + status);
                GL30.glDeleteFramebuffers(bufferId);
                GL30.glDeleteRenderbuffers(rbStencilId);
                cir.setReturnValue(0);
                return;
            }
            GlibRuntimeBridge.trackRenderbuffer(bufferId, rbStencilId, 0);
            cir.setReturnValue(bufferId);
        } else if (useFramebufferARB) {
            int rbStencilId = ARBFramebufferObject.glGenRenderbuffers();
            ARBFramebufferObject.glBindRenderbuffer(ARBFramebufferObject.GL_RENDERBUFFER, rbStencilId);
            ARBFramebufferObject.glRenderbufferStorage(
                    ARBFramebufferObject.GL_RENDERBUFFER, ARBFramebufferObject.GL_STENCIL_INDEX8, texWidth, texHeight);
            ARBFramebufferObject.glBindRenderbuffer(ARBFramebufferObject.GL_RENDERBUFFER, 0);

            int bufferId = ARBFramebufferObject.glGenFramebuffers();
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, bufferId);
            ARBFramebufferObject.glFramebufferTexture2D(
                    ARBFramebufferObject.GL_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, texture, mipLevel);
            ARBFramebufferObject.glFramebufferRenderbuffer(
                    ARBFramebufferObject.GL_FRAMEBUFFER, ARBFramebufferObject.GL_STENCIL_ATTACHMENT,
                    ARBFramebufferObject.GL_RENDERBUFFER, rbStencilId);

            int status = ARBFramebufferObject.glCheckFramebufferStatus(ARBFramebufferObject.GL_FRAMEBUFFER);
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, 0);
            if (status != ARBFramebufferObject.GL_FRAMEBUFFER_COMPLETE) {
                Global.getLogger(ShaderLib.class).log(Level.ERROR, "Couldn't make framebuffer! Error: " + status);
                ARBFramebufferObject.glDeleteFramebuffers(bufferId);
                ARBFramebufferObject.glDeleteRenderbuffers(rbStencilId);
                cir.setReturnValue(0);
                return;
            }
            GlibRuntimeBridge.trackRenderbuffer(bufferId, rbStencilId, 1);
            cir.setReturnValue(bufferId);
        } else {
            int rbStencilId = EXTFramebufferObject.glGenRenderbuffersEXT();
            EXTFramebufferObject.glBindRenderbufferEXT(EXTFramebufferObject.GL_RENDERBUFFER_EXT, rbStencilId);
            EXTFramebufferObject.glRenderbufferStorageEXT(
                    EXTFramebufferObject.GL_RENDERBUFFER_EXT, EXTFramebufferObject.GL_STENCIL_INDEX8_EXT, texWidth, texHeight);
            EXTFramebufferObject.glBindRenderbufferEXT(EXTFramebufferObject.GL_RENDERBUFFER_EXT, 0);

            int bufferId = EXTFramebufferObject.glGenFramebuffersEXT();
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, bufferId);
            EXTFramebufferObject.glFramebufferTexture2DEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT, attachment, GL11.GL_TEXTURE_2D, texture, mipLevel);
            EXTFramebufferObject.glFramebufferRenderbufferEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT, EXTFramebufferObject.GL_STENCIL_ATTACHMENT_EXT,
                    EXTFramebufferObject.GL_RENDERBUFFER_EXT, rbStencilId);

            int status = EXTFramebufferObject.glCheckFramebufferStatusEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT);
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, 0);
            if (status != EXTFramebufferObject.GL_FRAMEBUFFER_COMPLETE_EXT) {
                Global.getLogger(ShaderLib.class).log(Level.ERROR, "Couldn't make framebuffer! Error: " + status);
                EXTFramebufferObject.glDeleteFramebuffersEXT(bufferId);
                EXTFramebufferObject.glDeleteRenderbuffersEXT(rbStencilId);
                cir.setReturnValue(0);
                return;
            }
            GlibRuntimeBridge.trackRenderbuffer(bufferId, rbStencilId, 2);
            cir.setReturnValue(bufferId);
        }
    }

    @Inject(method = "unloadCoreData", at = @At("HEAD"))
    private static void ssoGlib$releaseTrackedRenderbuffers(CallbackInfo ci) {
        GlibRuntimeBridge.releaseRenderbufferForFbo(foregroundBufferId);
        GlibRuntimeBridge.releaseRenderbufferForFbo(auxiliaryBufferId);
    }
}
