package github.kasuminova.ssomagiclib.pipeline;

import com.fs.starfarer.api.combat.CombatEngineLayers;

import java.awt.Color;

public interface TrailDataAccess {

    String ssoGetSprite();

    float ssoGetMinLength();

    float ssoGetFadeIn();

    float ssoGetDuration();

    float ssoGetFadeOut();

    float ssoGetSizeIn();

    float ssoGetSizeOut();

    Color ssoGetColorIn();

    Color ssoGetColorOut();

    float ssoGetOpacity();

    int ssoGetBlendOut();

    float ssoGetTextLength();

    float ssoGetTextScroll();

    float ssoGetTextOffset();

    float ssoGetDistance();

    float ssoGetDrift();

    boolean ssoIsFadeOnFadeOut();

    boolean ssoIsAngleAdjustment();

    float ssoGetDispersion();

    float ssoGetVelocityIn();

    float ssoGetVelocityOut();

    float ssoGetRandomVelocity();

    float ssoGetAngle();

    float ssoGetRotationIn();

    float ssoGetRotationOut();

    boolean ssoIsRandomRotation();

    CombatEngineLayers ssoGetLayer();

    float ssoGetFrameOffsetMult();

}
