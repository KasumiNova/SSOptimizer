package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteBatchBridge;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasRenderDiag;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvMapper;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
import github.kasuminova.ssoptimizer.common.runtime.ResidentTextureState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** AtlasUvState 用于跨 Mixin 传递图集状态，避免直接引用 Mixin 类。 */
@Mixin(targets = GameClassNames.SPRITE_DOTTED)
public abstract class SpriteAtlasMixin implements AtlasUvState {
    @Shadow(remap = false)
    protected float texX;

    @Shadow(remap = false)
    protected float texY;

    @Shadow(remap = false)
    protected float texWidth;

    @Shadow(remap = false)
    protected float texHeight;

    @Shadow(remap = false)
    protected TextureObject texture;

    // 图集派生状态不参与 XStream 持久化。
    @Unique
    private transient boolean ssoptimizer$atlasRemapped;

    @Unique
    private transient float ssoptimizer$atlasInsetU;

    @Unique
    private transient float ssoptimizer$atlasInsetV;

    @Unique
    private transient boolean ssoptimizer$atlasOriginCached;
    @Unique
    private transient float ssoptimizer$atlasOriginTexX;
    @Unique
    private transient float ssoptimizer$atlasOriginTexY;
    @Unique
    private transient float ssoptimizer$atlasOriginTexWidth;
    @Unique
    private transient float ssoptimizer$atlasOriginTexHeight;
    @Unique
    private transient float ssoptimizer$atlasLastTexX;
    @Unique
    private transient float ssoptimizer$atlasLastTexY;
    @Unique
    private transient float ssoptimizer$atlasLastTexWidth;
    @Unique
    private transient float ssoptimizer$atlasLastTexHeight;

    @Unique
    private transient float ssoptimizer$atlasOriginU;
    @Unique
    private transient float ssoptimizer$atlasOriginV;
    @Unique
    private transient float ssoptimizer$atlasScaleU;
    @Unique
    private transient float ssoptimizer$atlasScaleV;

    @Unique
    private transient String ssoptimizer$diagCheckedPath;
    @Unique
    private transient boolean ssoptimizer$diagAtlased;

    @Unique
    private transient int ssoptimizer$atlasTextureId;
    @Unique
    private transient TextureObject ssoptimizer$checkedTexture;

    @Inject(method = "setTexture", at = @At("RETURN"), remap = false)
    private void ssoptimizer$remapToAtlas(final TextureObject newTexture, final CallbackInfo ci) {
        // 原版 setTexture 不重置 texX/texY，必须先将旧图集原点还原回原始 UV 空间，避免跨贴图或经 null 切换时污染后续采样。
        this.ssoptimizer$restoreOriginalTexOrigin();
        if (newTexture == null) {
            this.ssoptimizer$resetAtlasState();
            return;
        }
        if (newTexture.getClass() != TextureObject.class) {
            this.ssoptimizer$resetAtlasState();
            this.ssoptimizer$checkedTexture = newTexture;
            return;
        }
        this.ssoptimizer$atlasRemapped = this.ssoptimizer$cacheOriginAndRemap(newTexture);
    }

    @Inject(method = "readResolve", at = @At("RETURN"), remap = false)
    private void ssoptimizer$remapToAtlasAfterDeserialize(final CallbackInfoReturnable<Object> cir) {
        if (this.texture == null) {
            this.ssoptimizer$resetAtlasState();
            return;
        }
        this.ssoptimizer$atlasRemapped = this.ssoptimizer$cacheOriginAndRemap(this.texture);
    }

    @Redirect(method = {"renderWithCorners(FFFFFFFF)V", "renderAtCenterWithCornerColors(FF)V"},
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/graphics/TextureObject;bind()V"),
            remap = false)
    private void ssoptimizer$bindSpriteTextureRequired(final TextureObject targetTexture) {
        this.ssoptimizer$bindSpriteTexture(targetTexture);
    }

    @Redirect(method = {"renderNoBlendOrRotate(FFZ)V", "renderNoBlendOrRotate(FFZZ)V"},
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/graphics/TextureObject;bind()V"),
            remap = false,
            require = 0)
    private void ssoptimizer$bindSpriteTextureOptional(final TextureObject targetTexture) {
        this.ssoptimizer$bindSpriteTexture(targetTexture);
    }

    @Unique
    private void ssoptimizer$bindSpriteTexture(final TextureObject targetTexture) {
        if (targetTexture == null) {
            return;
        }
        if (targetTexture.getClass() != TextureObject.class) {
            this.ssoptimizer$ensureAtlasRemapped("bindSpriteTexture");
            targetTexture.bind();
            return;
        }
        if (targetTexture == this.texture) {
            BridgeSupport.recordBindTexture2d(this.ssoptimizer$resolveSpriteTextureId());
            return;
        }
        targetTexture.bind();
    }

    @Redirect(method = "renderAtCenterWithCornerColors(FF)V",
            at = @At(value = "INVOKE",
                    target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/GL11;glTexCoord2f(FF)V"),
            remap = false)
    private void ssoptimizer$texCoordCornerColors(final float u, final float v) {
        this.ssoptimizer$emitResolvedTexCoord(u, v);
    }

    @Redirect(method = {
            "renderNoBlendOrRotate(FFZ)V",
            "renderNoBlendOrRotate(FFZZ)V",
            "renderVerticesAndTexCoordsOnly(FF)V",
            "renderVerticesAndTexCoordsAndColorsOnly(FFLjava/awt/Color;Ljava/awt/Color;Ljava/awt/Color;Ljava/awt/Color;F)V"
    },
            at = @At(value = "INVOKE",
                    target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/GL11;glTexCoord2f(FF)V"),
            remap = false,
            require = 0)
    private void ssoptimizer$texCoordWithAtlasOriginBridged(final float u, final float v) {
        this.ssoptimizer$emitResolvedTexCoord(u, v);
    }

    @Unique
    private void ssoptimizer$emitResolvedTexCoord(final float u, final float v) {
        if (!this.ssoptimizer$ensureAtlasRemapped("texCoordOriginFixup")) {
            SpriteBatchBridge.setTexCoord2f(u, v);
            return;
        }
        final int boundTexId = BridgeSupport.currentRecordingTexture2dOrUnknown();
        if (boundTexId < 0 || (this.ssoptimizer$atlasTextureId > 0 && boundTexId == this.ssoptimizer$atlasTextureId)) {
            SpriteBatchBridge.setTexCoord2f(u + this.texX, v + this.texY);
            return;
        }
        // 外部明确绑定了非图集纹理时，将原版基于图集子区域 texWidth/texHeight 算出的 UV 还原回原始单图 UV 空间。
        final float resolvedU = ssoptimizer$restoreNonAtlasCoord(
                u, this.texWidth, this.ssoptimizer$originTexX(), this.ssoptimizer$originTexWidth(),
                this.ssoptimizer$atlasScaleU);
        final float resolvedV = ssoptimizer$restoreNonAtlasCoord(
                v, this.texHeight, this.ssoptimizer$originTexY(), this.ssoptimizer$originTexHeight(),
                this.ssoptimizer$atlasScaleV);
        SpriteBatchBridge.setTexCoord2f(resolvedU, resolvedV);
    }

    @Unique
    private static float ssoptimizer$restoreNonAtlasCoord(final float coord,
                                                          final float atlasSpan,
                                                          final float originOffset,
                                                          final float originSpan,
                                                          final float scale) {
        if (coord == 0.0f) {
            return originOffset;
        }
        if (coord == 0.001f) {
            return originOffset + 0.001f;
        }
        if (coord == atlasSpan) {
            return originOffset + originSpan;
        }
        if (coord == atlasSpan - 0.001f) {
            return originOffset + originSpan - 0.001f;
        }
        return originOffset + AtlasUvMapper.atlasToOriginal(0.0f, scale, coord);
    }

    @Override
    public boolean ssoptimizer$isAtlasRemapped() {
        return this.ssoptimizer$atlasRemapped;
    }

    @Override
    public int ssoptimizer$atlasTextureId() {
        return this.ssoptimizer$atlasRemapped ? this.ssoptimizer$atlasTextureId : 0;
    }

    @Override
    public float ssoptimizer$atlasInsetU() {
        return this.ssoptimizer$atlasInsetU;
    }

    @Override
    public float ssoptimizer$atlasInsetV() {
        return this.ssoptimizer$atlasInsetV;
    }

    @Override
    public boolean ssoptimizer$ensureAtlasRemapped(final String renderMethod) {
        if (this.ssoptimizer$atlasRemapped && this.texture == this.ssoptimizer$checkedTexture) {
            return true;
        }
        if (this.texture == null) {
            this.ssoptimizer$resetAtlasState();
            return false;
        }
        if (this.texture == this.ssoptimizer$checkedTexture) {
            return false;
        }
        // 绕过 setTexture 直接替换 texture 字段时，先还原旧图集 UV 状态再按新贴图重判。
        if (this.ssoptimizer$atlasOriginCached) {
            this.ssoptimizer$resetAtlasState();
        }
        if (this.texture.getClass() != TextureObject.class) {
            this.ssoptimizer$checkedTexture = this.texture;
            this.ssoptimizer$atlasTextureId = 0;
            return false;
        }
        final String path = this.texture.getTexturePath();
        if (path == null) {
            if (GameLoadingState.isLoadingFinished()) {
                this.ssoptimizer$checkedTexture = this.texture;
                this.ssoptimizer$atlasTextureId = 0;
            }
            return false;
        }
        if (!path.equals(this.ssoptimizer$diagCheckedPath)) {
            final boolean atlased = ShipWeaponAtlas.lookup(path) != null;
            // 加载完成前的未命中不缓存，避免遮蔽随后创建的图集。
            if (atlased || GameLoadingState.isLoadingFinished()) {
                this.ssoptimizer$diagCheckedPath = path;
                this.ssoptimizer$diagAtlased = atlased;
                if (!atlased) {
                    this.ssoptimizer$checkedTexture = this.texture;
                    this.ssoptimizer$atlasTextureId = 0;
                }
            }
            if (!atlased) {
                return false;
            }
        } else if (!this.ssoptimizer$diagAtlased) {
            if (GameLoadingState.isLoadingFinished()) {
                this.ssoptimizer$checkedTexture = this.texture;
                this.ssoptimizer$atlasTextureId = 0;
            }
            return false;
        }
        AtlasRenderDiag.warnUnremappedSample(path, renderMethod,
                this.texX, this.texY, this.texWidth, this.texHeight);
        this.ssoptimizer$atlasRemapped = this.ssoptimizer$cacheOriginAndRemap(this.texture);
        return this.ssoptimizer$atlasRemapped;
    }

    @Override
    public int ssoptimizer$resolveSpriteTextureId() {
        final TextureObject current = this.texture;
        if (current == null) {
            return 0;
        }
        if (current == this.ssoptimizer$checkedTexture) {
            return this.ssoptimizer$atlasRemapped
                    ? this.ssoptimizer$atlasTextureId
                    : current.getTextureId();
        }
        if (this.ssoptimizer$ensureAtlasRemapped("resolveSpriteTextureId")) {
            return this.ssoptimizer$atlasTextureId;
        }
        return current.getTextureId();
    }

    @Override
    public int ssoptimizer$peekSpriteTextureId(final long expectedContextGen) {
        if (expectedContextGen <= 0L) {
            return -1;
        }
        final TextureObject current = this.texture;
        if (current == null) {
            return 0;
        }
        if (current.getClass() != TextureObject.class) {
            return -1;
        }
        if (current != this.ssoptimizer$checkedTexture) {
            // 加载完成后 ShipWeaponAtlas 映射表已只读；明确不属于图集的纹理可直接读取驻留句柄，避免新构造精灵首帧回退。
            if (!GameLoadingState.isLoadingFinished()
                    || ShipWeaponAtlas.lookup(current.getTexturePath()) != null) {
                return -1;
            }
            if (current instanceof ResidentTextureState resident) {
                final int id = resident.ssoptimizer$peekResidentTextureId(expectedContextGen);
                return id > 0 ? id : -1;
            }
            return -1;
        }
        if (this.ssoptimizer$atlasRemapped) {
            final int atlasId = this.ssoptimizer$atlasTextureId;
            return atlasId > 0 ? atlasId : -1;
        }
        if (current instanceof ResidentTextureState resident) {
            final int id = resident.ssoptimizer$peekResidentTextureId(expectedContextGen);
            return id > 0 ? id : -1;
        }
        return -1;
    }

    @Override
    public TextureObject ssoptimizer$rawTexture() {
        return this.texture;
    }

    @Override
    public float ssoptimizer$rawTexX() {
        return this.texX;
    }

    @Override
    public float ssoptimizer$rawTexY() {
        return this.texY;
    }

    @Override
    public float ssoptimizer$rawTexWidth() {
        return this.texWidth;
    }

    @Override
    public float ssoptimizer$rawTexHeight() {
        return this.texHeight;
    }

    @Override
    public float ssoptimizer$originTexX() {
        if (!this.ssoptimizer$atlasRemapped) {
            return this.texX;
        }
        return this.texX == this.ssoptimizer$atlasLastTexX
                ? this.ssoptimizer$atlasOriginTexX
                : AtlasUvMapper.atlasToOriginal(this.ssoptimizer$atlasOriginU, this.ssoptimizer$atlasScaleU, this.texX);
    }

    @Override
    public float ssoptimizer$originTexY() {
        if (!this.ssoptimizer$atlasRemapped) {
            return this.texY;
        }
        return this.texY == this.ssoptimizer$atlasLastTexY
                ? this.ssoptimizer$atlasOriginTexY
                : AtlasUvMapper.atlasToOriginal(this.ssoptimizer$atlasOriginV, this.ssoptimizer$atlasScaleV, this.texY);
    }

    @Override
    public float ssoptimizer$originTexWidth() {
        if (!this.ssoptimizer$atlasRemapped) {
            return this.texWidth;
        }
        return this.texWidth == this.ssoptimizer$atlasLastTexWidth
                ? this.ssoptimizer$atlasOriginTexWidth
                : AtlasUvMapper.atlasToOriginal(0.0F, this.ssoptimizer$atlasScaleU, this.texWidth);
    }

    @Override
    public float ssoptimizer$originTexHeight() {
        if (!this.ssoptimizer$atlasRemapped) {
            return this.texHeight;
        }
        return this.texHeight == this.ssoptimizer$atlasLastTexHeight
                ? this.ssoptimizer$atlasOriginTexHeight
                : AtlasUvMapper.atlasToOriginal(0.0F, this.ssoptimizer$atlasScaleV, this.texHeight);
    }

    private boolean ssoptimizer$cacheOriginAndRemap(final TextureObject source) {
        this.ssoptimizer$atlasOriginCached = true;
        this.ssoptimizer$atlasOriginTexX = this.texX;
        this.ssoptimizer$atlasOriginTexY = this.texY;
        this.ssoptimizer$atlasOriginTexWidth = this.texWidth;
        this.ssoptimizer$atlasOriginTexHeight = this.texHeight;
        return this.ssoptimizer$remapFromOrigin(source);
    }

    private void ssoptimizer$restoreOriginalTexOrigin() {
        if (!this.ssoptimizer$atlasOriginCached) {
            return;
        }
        if (this.texX == this.ssoptimizer$atlasLastTexX) {
            this.texX = this.ssoptimizer$atlasOriginTexX;
        }
        if (this.texY == this.ssoptimizer$atlasLastTexY) {
            this.texY = this.ssoptimizer$atlasOriginTexY;
        }
    }

    private void ssoptimizer$restoreOriginalTexSize() {
        if (!this.ssoptimizer$atlasRemapped) {
            return;
        }
        if (this.texWidth == this.ssoptimizer$atlasLastTexWidth) {
            this.texWidth = this.ssoptimizer$atlasOriginTexWidth;
        }
        if (this.texHeight == this.ssoptimizer$atlasLastTexHeight) {
            this.texHeight = this.ssoptimizer$atlasOriginTexHeight;
        }
    }

    private void ssoptimizer$resetAtlasState() {
        this.ssoptimizer$restoreOriginalTexOrigin();
        this.ssoptimizer$restoreOriginalTexSize();
        this.ssoptimizer$atlasRemapped = false;
        this.ssoptimizer$atlasTextureId = 0;
        this.ssoptimizer$checkedTexture = null;
        this.ssoptimizer$clearAtlasOriginCache();
    }

    private void ssoptimizer$clearAtlasOriginCache() {
        this.ssoptimizer$atlasOriginCached = false;
    }

    private boolean ssoptimizer$remapFromOrigin(final TextureObject source) {
        if (source.getClass() != TextureObject.class) {
            this.ssoptimizer$clearAtlasOriginCache();
            this.ssoptimizer$atlasTextureId = 0;
            this.ssoptimizer$checkedTexture = source;
            return false;
        }
        final ShipWeaponAtlas.Region region = ShipWeaponAtlas.lookup(source.getTexturePath());
        if (region == null) {
            this.ssoptimizer$clearAtlasOriginCache();
            this.ssoptimizer$atlasTextureId = 0;
            this.ssoptimizer$checkedTexture = GameLoadingState.isLoadingFinished() ? source : null;
            return false;
        }
        final float srcW = source.getImageWidth() / source.getUScale();
        final float srcH = source.getImageHeight() / source.getVScale();
        final AtlasUvMapper.RemappedUv uv = AtlasUvMapper.remapFromOrigin(
                this.ssoptimizer$atlasOriginTexX, this.ssoptimizer$atlasOriginTexY,
                this.ssoptimizer$atlasOriginTexWidth, this.ssoptimizer$atlasOriginTexHeight,
                srcW, srcH, region.x(), region.y(), region.atlasSize());
        this.texX = uv.texX();
        this.texY = uv.texY();
        this.texWidth = uv.texWidth();
        this.texHeight = uv.texHeight();
        this.ssoptimizer$atlasInsetU = uv.insetU();
        this.ssoptimizer$atlasInsetV = uv.insetV();
        this.ssoptimizer$atlasOriginU = uv.originU();
        this.ssoptimizer$atlasOriginV = uv.originV();
        this.ssoptimizer$atlasScaleU = uv.scaleU();
        this.ssoptimizer$atlasScaleV = uv.scaleV();
        this.ssoptimizer$atlasLastTexX = this.texX;
        this.ssoptimizer$atlasLastTexY = this.texY;
        this.ssoptimizer$atlasLastTexWidth = this.texWidth;
        this.ssoptimizer$atlasLastTexHeight = this.texHeight;
        this.ssoptimizer$atlasTextureId = region.textureId();
        this.ssoptimizer$checkedTexture = source;
        return true;
    }

    @Overwrite(remap = false)
    public void setTexX(final float x) {
        if (this.ssoptimizer$atlasRemapped) {
            this.ssoptimizer$atlasOriginTexX = x;
            this.texX = AtlasUvMapper.originalToAtlas(
                    this.ssoptimizer$atlasOriginU, this.ssoptimizer$atlasScaleU, x);
            this.ssoptimizer$atlasLastTexX = this.texX;
        } else {
            this.texX = x;
        }
    }

    @Overwrite(remap = false)
    public void setTexY(final float y) {
        if (this.ssoptimizer$atlasRemapped) {
            this.ssoptimizer$atlasOriginTexY = y;
            this.texY = AtlasUvMapper.originalToAtlas(
                    this.ssoptimizer$atlasOriginV, this.ssoptimizer$atlasScaleV, y);
            this.ssoptimizer$atlasLastTexY = this.texY;
        } else {
            this.texY = y;
        }
    }

    @Overwrite(remap = false)
    public void setTexWidth(final float width) {
        if (this.ssoptimizer$atlasRemapped) {
            this.ssoptimizer$atlasOriginTexWidth = width;
            this.texWidth = AtlasUvMapper.originalToAtlas(0.0F, this.ssoptimizer$atlasScaleU, width);
            this.ssoptimizer$atlasLastTexWidth = this.texWidth;
        } else {
            this.texWidth = width;
        }
    }

    @Overwrite(remap = false)
    public void setTexHeight(final float height) {
        if (this.ssoptimizer$atlasRemapped) {
            this.ssoptimizer$atlasOriginTexHeight = height;
            this.texHeight = AtlasUvMapper.originalToAtlas(0.0F, this.ssoptimizer$atlasScaleV, height);
            this.ssoptimizer$atlasLastTexHeight = this.texHeight;
        } else {
            this.texHeight = height;
        }
    }

    @Overwrite(remap = false)
    public float getTexX() {
        if (this.ssoptimizer$atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(
                    this.ssoptimizer$atlasOriginU, this.ssoptimizer$atlasScaleU, this.texX);
        }
        return this.texX;
    }

    @Overwrite(remap = false)
    public float getTexY() {
        if (this.ssoptimizer$atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(
                    this.ssoptimizer$atlasOriginV, this.ssoptimizer$atlasScaleV, this.texY);
        }
        return this.texY;
    }

    @Overwrite(remap = false)
    public float getTexWidth() {
        if (this.ssoptimizer$atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(0.0F, this.ssoptimizer$atlasScaleU, this.texWidth);
        }
        return this.texWidth;
    }

    @Overwrite(remap = false)
    public float getTexHeight() {
        if (this.ssoptimizer$atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(0.0F, this.ssoptimizer$atlasScaleV, this.texHeight);
        }
        return this.texHeight;
    }
}
