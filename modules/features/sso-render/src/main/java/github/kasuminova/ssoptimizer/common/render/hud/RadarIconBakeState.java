package github.kasuminova.ssoptimizer.common.render.hud;

import com.fs.graphics.Sprite;

import java.awt.Color;

public final class RadarIconBakeState {

    public static final Color WHITE = new Color(255, 255, 255);

    public int           cellMember     = -1;
    public int           cellGhost      = -1;
    public Sprite        compositeMember;
    public Sprite        compositeGhost;
    public float         bakedWidth     = -1.0F;
    public float         bakedHeight    = -1.0F;
    public int           bakedIconAlpha = -1;
    public final float[] uvBuf          = new float[4];

}
