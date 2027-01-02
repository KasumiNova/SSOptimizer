package github.kasuminova.ssoglib.mixin;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import github.kasuminova.ssoglib.pipeline.DistortionShaderState;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import org.apache.log4j.Level;
import org.dark.shaders.distortion.DistortionAPI;
import org.dark.shaders.distortion.DistortionShader;
import org.dark.shaders.util.GraphicsLibSettings;
import org.dark.shaders.util.ShaderLib;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

@Mixin(value = DistortionShader.class, remap = false)
public abstract class DistortionShaderMixin {

    @Shadow
    private boolean enabled;

    @Shadow
    private int[] index;

    @Shadow
    private int[] indexAux;

    @Shadow
    private int program;

    @Shadow
    private int programAux;

    @Shadow
    private boolean validated;

    @Shadow
    private boolean validatedAux;

    @Unique
    private final DistortionShaderState<DistortionAPI> ssoGlib$state = new DistortionShaderState<>();

    @Redirect(
            method = "renderInWorldCoords",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/Collections;sort(Ljava/util/List;Ljava/util/Comparator;)V"
            )
    )
    private void ssoGlib$captureDistortions(List<DistortionAPI> list, Comparator<DistortionAPI> comparator) {
        if (list.size() > 1) {
            Collections.sort(list, comparator);
        }
        ssoGlib$state.currentDistortions = list;
    }

    @Inject(method = "drawDistortion", at = @At("HEAD"), cancellable = true)
    private void ssoGlib$fastDrawDistortion(ViewportAPI viewport, CallbackInfo ci) {
        DistortionShaderState<DistortionAPI> state = ssoGlib$state;
        List<DistortionAPI> distortions = state.currentDistortions;
        state.currentDistortions = null;
        if (distortions == null) {
            return;
        }
        ci.cancel();

        int maxDistortions = GraphicsLibSettings.maximumDistortions();
        if (maxDistortions <= 0 || distortions.isEmpty()) {
            return;
        }

        ArrayList<DistortionAPI> visibleDistortions = state.visibleDistortions;
        visibleDistortions.clear();
        float maxScale = 0f;
        float minScale = 0f;
        for (DistortionAPI distortion : distortions) {
            Vector2f location = distortion.getLocation();
            SpriteAPI sprite = distortion.getSprite();
            if (location == null || sprite == null
                    || !ShaderLib.isOnScreen(location, Math.max(sprite.getHeight(), sprite.getWidth()))) {
                continue;
            }
            // 归一化统计保留原始强度（含负值），仅在下方绘制阶段按原版逻辑截断为非负值。
            float scale = ShaderLib.unitsToUV(distortion.getIntensity());
            if (scale > maxScale) {
                maxScale = scale;
            }
            if (scale < minScale) {
                minScale = scale;
            }
            visibleDistortions.add(distortion);
            if (visibleDistortions.size() >= maxDistortions) {
                break;
            }
        }

        if (visibleDistortions.isEmpty()) {
            return;
        }

        if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
            GL11.glEnable(GL43.GL_DEBUG_OUTPUT);
        }

        Vector2f normS = ShaderLib.getTextureDataNormalization(minScale, maxScale);

        GL20.glUseProgram(programAux);
        GL20.glUniform2f(indexAux[3], normS.x, normS.y);

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        if (ShaderLib.useBufferCore()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, ShaderLib.getAuxiliaryBufferId());
        } else if (ShaderLib.useBufferARB()) {
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, ShaderLib.getAuxiliaryBufferId());
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, ShaderLib.getAuxiliaryBufferId());
        }

        float scaleFactor = GlibRuntimeBridge.displayPixelScaleFactor();
        GL11.glViewport(0, 0,
                (int) (Global.getSettings().getScreenWidthPixels() * scaleFactor),
                (int) (Global.getSettings().getScreenHeightPixels() * scaleFactor));

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(viewport.getLLX(), viewport.getLLX() + viewport.getVisibleWidth(),
                viewport.getLLY(), viewport.getLLY() + viewport.getVisibleHeight(),
                -2000, 2000);
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();

        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glColorMask(true, true, true, true);
        GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

        float lastFacing = Float.NaN;
        float lastScale = Float.NaN;
        float lastFlip = Float.NaN;
        float lastArcStart = Float.NaN;
        float lastArcEnd = Float.NaN;
        float lastAttWidth = Float.NaN;

        for (int i = visibleDistortions.size() - 1; i >= 0; i--) {
            DistortionAPI distortion = visibleDistortions.get(i);
            Vector2f location = distortion.getLocation();
            SpriteAPI sprite = distortion.getSprite();

            float facing = distortion.getFacing();
            float scale = ShaderLib.unitsToUV(Math.max(distortion.getIntensity(), 0f));
            float flip = distortion.isFlipped() ? -1f : 1f;
            float arcStart = (float) Math.toRadians(distortion.getArcStart());
            float arcEnd = (float) Math.toRadians(distortion.getArcEnd());
            float attWidth = (float) Math.toRadians(distortion.getArcAttenuationWidth());

            if (facing != lastFacing) {
                lastFacing = facing;
                GL20.glUniform1f(indexAux[1], facing);
            }
            if (scale != lastScale) {
                lastScale = scale;
                GL20.glUniform1f(indexAux[2], scale);
            }
            if (flip != lastFlip) {
                lastFlip = flip;
                GL20.glUniform1f(indexAux[4], flip);
            }
            if (arcStart != lastArcStart || arcEnd != lastArcEnd) {
                lastArcStart = arcStart;
                lastArcEnd = arcEnd;
                GL20.glUniform2f(indexAux[5], arcStart, arcEnd);
            }
            if (attWidth != lastAttWidth) {
                lastAttWidth = attWidth;
                GL20.glUniform1f(indexAux[6], attWidth);
            }

            if (!validatedAux) {
                if (!ShaderLib.VALIDATE_EVERY_FRAME) {
                    validatedAux = true;
                }
                GL20.glValidateProgram(programAux);
                if (GL20.glGetProgrami(programAux, GL20.GL_VALIDATE_STATUS) == GL11.GL_FALSE) {
                    Global.getLogger(ShaderLib.class).log(Level.ERROR, ShaderLib.getProgramLogInfo(programAux));
                    ssoGlib$cleanupAuxFbo();
                    enabled = false;
                    if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
                        GL11.glDisable(GL43.GL_DEBUG_OUTPUT);
                    }
                    return;
                }
            }

            sprite.renderAtCenter(location.x, location.y);
        }

        visibleDistortions.clear();
        ssoGlib$cleanupAuxFbo();

        ShaderLib.beginDraw(program);
        GL20.glUniform2f(index[3], normS.x, normS.y);

        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, ShaderLib.getScreenTexture());
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, ShaderLib.getAuxiliaryBufferTexture());

        if (!validated) {
            if (!ShaderLib.VALIDATE_EVERY_FRAME) {
                validated = true;
            }
            GL20.glValidateProgram(program);
            if (GL20.glGetProgrami(program, GL20.GL_VALIDATE_STATUS) == GL11.GL_FALSE) {
                Global.getLogger(ShaderLib.class).log(Level.ERROR, ShaderLib.getProgramLogInfo(program));
                ShaderLib.exitDraw();
                enabled = false;
                if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
                    GL11.glDisable(GL43.GL_DEBUG_OUTPUT);
                }
                return;
            }
        }

        GL11.glDisable(GL11.GL_BLEND);
        ShaderLib.screenDraw(ShaderLib.getScreenTexture(), GL13.GL_TEXTURE0);
        ShaderLib.exitDraw();
        if (ShaderLib.DEBUG_CALLBACK_NO_VANILLA) {
            GL11.glDisable(GL43.GL_DEBUG_OUTPUT);
        }
    }

    @Unique
    private static void ssoGlib$cleanupAuxFbo() {
        GL20.glUseProgram(0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_TEXTURE);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        if (ShaderLib.useBufferCore()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        } else if (ShaderLib.useBufferARB()) {
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, 0);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, 0);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glPopAttrib();
    }

}
