package github.kasuminova.ssoglib.pipeline;

import com.fs.starfarer.api.graphics.SpriteAPI;
import org.jspecify.annotations.Nullable;

import java.awt.Color;

public final class BarrelCaptureSprite implements SpriteAPI {

    private static final float INV_255         = 1.0f / 255.0f;
    private static final float REGION_UV_INSET = 0.001f;

    // sso-audit:ignore-field-alignment
    private static final int GL_SRC_ALPHA           = 0x0302;
    private static final int GL_ONE_MINUS_SRC_ALPHA = 0x0303;
    private static final int GL_ONE                 = 1;

    private @Nullable MrtFrameData target;
    private @Nullable SpriteAPI    source;

    private int   baseTexId;
    private int   matTexId;
    private int   normTexId;
    private int   surfTexId;
    private float oneMinusFlatness;

    private float   width;
    private float   height;
    private float   centerX;
    private float   centerY;
    private float   angle;
    private float   texX;
    private float   texY;
    private float   texWidth;
    private float   texHeight;
    private Color   color     = Color.WHITE;
    private float   alphaMult = 1.0f;
    private int     blendSrc  = GL_SRC_ALPHA;
    private int     blendDst  = GL_ONE_MINUS_SRC_ALPHA;
    private boolean texClamp;

    public void beginCapture(MrtFrameData frameData, SpriteAPI origBarrel,
                             int matTexId, int normTexId, int surfTexId, float oneMinusFlatness) {
        this.target = frameData;
        this.source = origBarrel;
        this.baseTexId = origBarrel.getTextureId();
        this.matTexId = matTexId;
        this.normTexId = normTexId;
        this.surfTexId = surfTexId;
        this.oneMinusFlatness = oneMinusFlatness;

        this.width = origBarrel.getWidth();
        this.height = origBarrel.getHeight();
        this.centerX = origBarrel.getCenterX();
        this.centerY = origBarrel.getCenterY();
        this.angle = origBarrel.getAngle();
        this.texX = origBarrel.getTexX();
        this.texY = origBarrel.getTexY();
        this.texWidth = origBarrel.getTexWidth();
        this.texHeight = origBarrel.getTexHeight();
        Color srcColor = origBarrel.getColor();
        this.color = srcColor != null ? srcColor : Color.WHITE;
        this.alphaMult = origBarrel.getAlphaMult();
        this.blendSrc = origBarrel.getBlendSrc();
        this.blendDst = origBarrel.getBlendDest();
        this.texClamp = false;
    }

    public void beginCaptureCached(MrtFrameData frameData, SpriteAPI origBarrel,
                                   ShipGlibCache.SpriteMeta meta,
                                   int matTexId, int normTexId, int surfTexId,
                                   float angle, @Nullable Color color, float alphaMult,
                                   float oneMinusFlatness) {
        this.target = frameData;
        this.source = origBarrel;
        this.baseTexId = meta.baseTexId;
        this.matTexId = matTexId;
        this.normTexId = normTexId;
        this.surfTexId = surfTexId;
        this.oneMinusFlatness = oneMinusFlatness;

        this.width = meta.width;
        this.height = meta.height;
        this.centerX = meta.rawCenterX;
        this.centerY = meta.rawCenterY;
        this.angle = angle;
        this.texX = meta.texX;
        this.texY = meta.texY;
        this.texWidth = meta.texWidth;
        this.texHeight = meta.texHeight;
        this.color = color != null ? color : Color.WHITE;
        this.alphaMult = alphaMult;
        this.blendSrc = meta.blendSrc;
        this.blendDst = meta.blendDst;
        this.texClamp = false;
    }

    public void beginCaptureRaw(MrtFrameData frameData,
                                int baseTexId, int matTexId, int normTexId, int surfTexId,
                                float width, float height, float centerX, float centerY, float angle,
                                float texX, float texY, float texWidth, float texHeight,
                                @Nullable Color color, float alphaMult, int blendSrc, int blendDst,
                                float oneMinusFlatness) {
        this.target = frameData;
        this.source = null;
        this.baseTexId = baseTexId;
        this.matTexId = matTexId;
        this.normTexId = normTexId;
        this.surfTexId = surfTexId;
        this.oneMinusFlatness = oneMinusFlatness;

        this.width = width;
        this.height = height;
        this.centerX = centerX;
        this.centerY = centerY;
        this.angle = angle;
        this.texX = texX;
        this.texY = texY;
        this.texWidth = texWidth;
        this.texHeight = texHeight;
        this.color = color != null ? color : Color.WHITE;
        this.alphaMult = alphaMult;
        this.blendSrc = blendSrc;
        this.blendDst = blendDst;
        this.texClamp = false;
    }

    public void endCapture() {
        this.target = null;
        this.source = null;
    }

    private void emitFull(float pivotX, float pivotY) {
        MrtFrameData dst = target;
        if (dst == null || baseTexId <= 0) {
            return;
        }
        float effCx = MrtFrameData.resolveCenterX(centerX, centerY, width);
        float effCy = MrtFrameData.resolveCenterY(centerX, centerY, height);
        emitPacked(dst, pivotX, pivotY, width, height, effCx, effCy, texX, texY, texWidth, texHeight);
    }

    private void emitRegion(float pivotX, float pivotY, float rx, float ry, float rw, float rh) {
        MrtFrameData dst = target;
        if (dst == null || baseTexId <= 0 || rw == 0.0f || rh == 0.0f) {
            return;
        }
        float effCx = MrtFrameData.resolveCenterX(centerX, centerY, width);
        float effCy = MrtFrameData.resolveCenterY(centerX, centerY, height);

        float subW = rw * width;
        float subH = rh * height;
        float subCx = effCx - rx * width;
        float subCy = effCy - ry * height;

        float rawU0 = texX + rx * texWidth;
        float rawU1 = texX + (rx + rw) * texWidth;
        float rawV0 = texY + ry * texHeight;
        float rawV1 = texY + (ry + rh) * texHeight;

        float spanU = rawU1 - rawU0;
        float spanV = rawV1 - rawV0;
        float padU = Math.abs(spanU) > REGION_UV_INSET * 2.0f ? Math.copySign(REGION_UV_INSET, spanU) : 0.0f;
        float padV = Math.abs(spanV) > REGION_UV_INSET * 2.0f ? Math.copySign(REGION_UV_INSET, spanV) : 0.0f;
        float u0 = rawU0 + padU;
        float u1 = rawU1 - padU;
        float v0 = rawV0 + padV;
        float v1 = rawV1 - padV;

        emitPacked(dst, pivotX, pivotY, subW, subH, subCx, subCy, u0, v0, u1 - u0, v1 - v0);
    }

    private void emitPacked(MrtFrameData dst, float pivotX, float pivotY,
                            float subW, float subH, float subCx, float subCy,
                            float u0, float v0, float uW, float vH) {
        Color c = color;
        float cr = c != null ? c.getRed() * INV_255 : 1.0f;
        float cg = c != null ? c.getGreen() * INV_255 : 1.0f;
        float cb = c != null ? c.getBlue() * INV_255 : 1.0f;
        float ca = (c != null ? c.getAlpha() * INV_255 : 1.0f) * alphaMult;
        int packedRgba = MrtFrameData.packRgbaUnorm8(cr, cg, cb, ca);

        dst.addInstance(
                baseTexId, matTexId, normTexId, surfTexId,
                blendSrc, blendDst,
                pivotX, pivotY,
                subW, subH,
                subCx, subCy,
                angle,
                u0, v0, uW, vH,
                packedRgba,
                angle, oneMinusFlatness, ca
        );
    }

    @Override
    public void renderAtCenter(float x, float y) {
        emitFull(x, y);
    }

    @Override
    public void render(float x, float y) {
        emitFull(x + width * 0.5f, y + height * 0.5f);
    }

    @Override
    public void renderAtCenterNoBind(float x, float y) {
        emitFull(x, y);
    }

    @Override
    public void renderNoBind(float x, float y) {
        emitFull(x + width * 0.5f, y + height * 0.5f);
    }

    @Override
    public void renderRegionAtCenter(float x, float y, float tx, float ty, float tw, float th) {
        emitRegion(x, y, tx, ty, tw, th);
    }

    @Override
    public void renderRegion(float x, float y, float tx, float ty, float tw, float th) {
        emitRegion(x + width * 0.5f, y + height * 0.5f, tx, ty, tw, th);
    }

    @Override
    public void renderWithCorners(float blX, float blY, float tlX, float tlY,
                                  float trX, float trY, float brX, float brY) {
        float cx = (blX + tlX + trX + brX) * 0.25f;
        float cy = (blY + tlY + trY + brY) * 0.25f;
        emitFull(cx, cy);
    }

    @Override
    public void bindTexture() {
    }

    @Override
    public int getTextureId() {
        return baseTexId;
    }

    @Override
    public void setBlendFunc(int src, int dest) {
        this.blendSrc = src;
        this.blendDst = dest;
    }

    @Override
    public void setNormalBlend() {
        this.blendSrc = GL_SRC_ALPHA;
        this.blendDst = GL_ONE_MINUS_SRC_ALPHA;
    }

    @Override
    public void setAdditiveBlend() {
        this.blendSrc = GL_SRC_ALPHA;
        this.blendDst = GL_ONE;
    }

    @Override
    public int getBlendSrc() {
        return blendSrc;
    }

    @Override
    public int getBlendDest() {
        return blendDst;
    }

    @Override
    public void setCenter(float x, float y) {
        this.centerX = x;
        this.centerY = y;
    }

    @Override
    public void setCenterX(float cx) {
        this.centerX = cx;
    }

    @Override
    public void setCenterY(float cy) {
        this.centerY = cy;
    }

    @Override
    public float getCenterX() {
        return centerX;
    }

    @Override
    public float getCenterY() {
        return centerY;
    }

    @Override
    public void setSize(float width, float height) {
        this.width = width;
        this.height = height;
    }

    @Override
    public void setWidth(float width) {
        this.width = width;
    }

    @Override
    public void setHeight(float height) {
        this.height = height;
    }

    @Override
    public float getWidth() {
        return width;
    }

    @Override
    public float getHeight() {
        return height;
    }

    @Override
    public float getAngle() {
        return angle;
    }

    @Override
    public void setAngle(float angle) {
        this.angle = angle;
    }

    @Override
    public Color getColor() {
        return color;
    }

    @Override
    public void setColor(@Nullable Color color) {
        this.color = color != null ? color : Color.WHITE;
    }

    @Override
    public float getAlphaMult() {
        return alphaMult;
    }

    @Override
    public void setAlphaMult(float alphaMult) {
        this.alphaMult = alphaMult;
    }

    @Override
    public float getTexX() {
        return texX;
    }

    @Override
    public void setTexX(float texX) {
        this.texX = texX;
    }

    @Override
    public float getTexY() {
        return texY;
    }

    @Override
    public void setTexY(float texY) {
        this.texY = texY;
    }

    @Override
    public float getTexWidth() {
        return texWidth;
    }

    @Override
    public void setTexWidth(float texWidth) {
        this.texWidth = texWidth;
    }

    @Override
    public float getTexHeight() {
        return texHeight;
    }

    @Override
    public void setTexHeight(float texHeight) {
        this.texHeight = texHeight;
    }

    @Override
    public float getTextureWidth() {
        SpriteAPI src = source;
        return src != null ? src.getTextureWidth() : texWidth;
    }

    @Override
    public float getTextureHeight() {
        SpriteAPI src = source;
        return src != null ? src.getTextureHeight() : texHeight;
    }

    @Override
    public Color getAverageColor() {
        SpriteAPI src = source;
        return src != null ? src.getAverageColor() : color;
    }

    @Override
    public Color getAverageBrightColor() {
        SpriteAPI src = source;
        return src != null ? src.getAverageBrightColor() : color;
    }

    public void setTexture(String textureId) {
    }

    public boolean isTexClamp() {
        return texClamp;
    }

    public void setTexClamp(boolean texClamp) {
        this.texClamp = texClamp;
    }

}
