package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteBatchBridge;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasRenderDiag;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvMapper;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.ssoptimizer.common.render.atlas.SpriteAtlasState;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
import github.kasuminova.ssoptimizer.common.runtime.ResidentTextureState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * AtlasUvState 用于跨 Mixin 传递图集状态，避免直接引用 Mixin 类。
 */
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
    protected @Nullable TextureObject texture;

    // 图集派生状态不参与 XStream 持久化。
    @Unique
    private transient @Nullable SpriteAtlasState ssoptimizer$atlasState;

    @Unique
    private @Nullable SpriteAtlasState ssoptimizer$stateOrNullForWrite() {
        SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state != null && state.owner != this) {
            state = state.copyFor(this);
            this.ssoptimizer$atlasState = state;
        }
        return state;
    }

    @Unique
    private SpriteAtlasState ssoptimizer$state() {
        SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state == null) {
            state = new SpriteAtlasState(this);
            this.ssoptimizer$atlasState = state;
        } else if (state.owner != this) {
            state = state.copyFor(this);
            this.ssoptimizer$atlasState = state;
        }
        return state;
    }

    @Override
    public void ssoptimizer$adoptClonedAtlasState(final SpriteAtlasState state) {
        this.ssoptimizer$atlasState = state;
    }

    @Inject(method = "clone()Lcom/fs/graphics/Sprite;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$copyAtlasStateOnClone(final CallbackInfoReturnable<Sprite> cir) {
        final Sprite cloned = cir.getReturnValue();
        if (cloned != null && cloned != (Object) this) {
            final SpriteAtlasState source = this.ssoptimizer$atlasState;
            if (source != null) {
                ((AtlasUvState) (Object) cloned).ssoptimizer$adoptClonedAtlasState(source.copyFor(cloned));
            }
        }
    }

    @Inject(method = "setTexture", at = @At("RETURN"), remap = false)
    private void ssoptimizer$remapToAtlas(final @Nullable TextureObject newTexture, final CallbackInfo ci) {
        // 原版 setTexture 不重置 texX/texY，必须先将旧图集原点还原回原始 UV 空间，避免跨贴图或经 null 切换时污染后续采样。
        final SpriteAtlasState existing = this.ssoptimizer$stateOrNullForWrite();
        if (existing != null) {
            this.ssoptimizer$restoreOriginalTexOrigin(existing);
        }
        if (newTexture == null) {
            if (existing != null) {
                this.ssoptimizer$resetAtlasState(existing);
            }
            return;
        }
        if (newTexture.getClass() != TextureObject.class) {
            final SpriteAtlasState state = existing != null ? existing : this.ssoptimizer$state();
            if (existing != null) {
                this.ssoptimizer$resetAtlasState(state);
            }
            state.checkedTexture = newTexture;
            return;
        }
        final SpriteAtlasState state = existing != null ? existing : this.ssoptimizer$state();
        state.atlasRemapped = this.ssoptimizer$cacheOriginAndRemap(state, newTexture);
    }

    @Inject(method = "readResolve", at = @At("RETURN"), remap = false)
    private void ssoptimizer$remapToAtlasAfterDeserialize(final CallbackInfoReturnable<Object> cir) {
        final TextureObject current = this.texture;
        if (current == null) {
            final SpriteAtlasState existing = this.ssoptimizer$stateOrNullForWrite();
            if (existing != null) {
                this.ssoptimizer$resetAtlasState(existing);
            }
            return;
        }
        final SpriteAtlasState state = this.ssoptimizer$state();
        state.atlasRemapped = this.ssoptimizer$cacheOriginAndRemap(state, current);
    }

    @Redirect(
            method = {"renderWithCorners(FFFFFFFF)V", "renderAtCenterWithCornerColors(FF)V"},
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/graphics/TextureObject;bind()V"
            ),
            remap = false
    )
    private void ssoptimizer$bindSpriteTextureRequired(final TextureObject targetTexture) {
        this.ssoptimizer$bindSpriteTexture(targetTexture);
    }

    @Redirect(
            method = {"renderNoBlendOrRotate(FFZ)V", "renderNoBlendOrRotate(FFZZ)V"},
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/graphics/TextureObject;bind()V"
            ),
            remap = false,
            require = 0
    )
    private void ssoptimizer$bindSpriteTextureOptional(final TextureObject targetTexture) {
        this.ssoptimizer$bindSpriteTexture(targetTexture);
    }

    @Unique
    private void ssoptimizer$bindSpriteTexture(final @Nullable TextureObject targetTexture) {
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

    @Redirect(
            method = "renderAtCenterWithCornerColors(FF)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/GL11;glTexCoord2f(FF)V"
            ),
            remap = false
    )
    private void ssoptimizer$texCoordCornerColors(final float u, final float v) {
        this.ssoptimizer$emitResolvedTexCoord(u, v);
    }

    @Redirect(
            method = {
                    "renderNoBlendOrRotate(FFZ)V",
                    "renderNoBlendOrRotate(FFZZ)V",
                    "renderVerticesAndTexCoordsOnly(FF)V",
                    "renderVerticesAndTexCoordsAndColorsOnly(FFLjava/awt/Color;Ljava/awt/Color;Ljava/awt/Color;Ljava/awt/Color;F)V"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/GL11;glTexCoord2f(FF)V"
            ),
            remap = false,
            require = 0
    )
    private void ssoptimizer$texCoordWithAtlasOriginBridged(final float u, final float v) {
        this.ssoptimizer$emitResolvedTexCoord(u, v);
    }

    @Unique
    private void ssoptimizer$emitResolvedTexCoord(final float u, final float v) {
        if (!this.ssoptimizer$ensureAtlasRemapped("texCoordOriginFixup")) {
            SpriteBatchBridge.setTexCoord2f(u, v);
            return;
        }
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state == null) {
            SpriteBatchBridge.setTexCoord2f(u, v);
            return;
        }
        final int boundTexId = BridgeSupport.currentRecordingTexture2dOrUnknown();
        if (boundTexId < 0 || (state.atlasTextureId > 0 && boundTexId == state.atlasTextureId)) {
            SpriteBatchBridge.setTexCoord2f(u + this.texX, v + this.texY);
            return;
        }
        // 外部明确绑定了非图集纹理时，将原版基于图集子区域 texWidth/texHeight 算出的 UV 还原回原始单图 UV 空间。
        final float resolvedU = ssoptimizer$restoreNonAtlasCoord(
                u, this.texWidth, this.ssoptimizer$originTexX(), this.ssoptimizer$originTexWidth(),
                state.atlasScaleU);
        final float resolvedV = ssoptimizer$restoreNonAtlasCoord(
                v, this.texHeight, this.ssoptimizer$originTexY(), this.ssoptimizer$originTexHeight(),
                state.atlasScaleV);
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
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        return state != null && state.atlasRemapped;
    }

    @Override
    public int ssoptimizer$atlasTextureId() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        return state != null && state.atlasRemapped ? state.atlasTextureId : 0;
    }

    @Override
    public float ssoptimizer$atlasInsetU() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        return state != null ? state.atlasInsetU : 0.0f;
    }

    @Override
    public float ssoptimizer$atlasInsetV() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        return state != null ? state.atlasInsetV : 0.0f;
    }

    @Override
    public boolean ssoptimizer$ensureAtlasRemapped(final String renderMethod) {
        final TextureObject current = this.texture;
        SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state != null && state.atlasRemapped && current == state.checkedTexture) {
            return true;
        }
        if (current == null) {
            final SpriteAtlasState owned = this.ssoptimizer$stateOrNullForWrite();
            if (owned != null) {
                this.ssoptimizer$resetAtlasState(owned);
            }
            return false;
        }
        if (state != null && current == state.checkedTexture) {
            return false;
        }
        state = this.ssoptimizer$state();
        // 绕过 setTexture 直接替换 texture 字段时，先还原旧图集 UV 状态再按新贴图重判。
        if (state.atlasOriginCached) {
            this.ssoptimizer$resetAtlasState(state);
        }
        if (current.getClass() != TextureObject.class) {
            state.checkedTexture = current;
            state.atlasTextureId = 0;
            return false;
        }
        final String path = current.getTexturePath();
        if (path == null) {
            if (GameLoadingState.isLoadingFinished()) {
                state.checkedTexture = current;
                state.atlasTextureId = 0;
            }
            return false;
        }
        if (!path.equals(state.diagCheckedPath)) {
            final boolean atlased = ShipWeaponAtlas.lookup(path) != null;
            // 加载完成前的未命中不缓存，避免遮蔽随后创建的图集。
            if (atlased || GameLoadingState.isLoadingFinished()) {
                state.diagCheckedPath = path;
                state.diagAtlased = atlased;
                if (!atlased) {
                    state.checkedTexture = current;
                    state.atlasTextureId = 0;
                }
            }
            if (!atlased) {
                return false;
            }
        } else if (!state.diagAtlased) {
            if (GameLoadingState.isLoadingFinished()) {
                state.checkedTexture = current;
                state.atlasTextureId = 0;
            }
            return false;
        }
        AtlasRenderDiag.warnUnremappedSample(path, renderMethod,
                this.texX, this.texY, this.texWidth, this.texHeight);
        state.atlasRemapped = this.ssoptimizer$cacheOriginAndRemap(state, current);
        return state.atlasRemapped;
    }

    @Override
    public int ssoptimizer$resolveSpriteTextureId() {
        final TextureObject current = this.texture;
        if (current == null) {
            return 0;
        }
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state != null && current == state.checkedTexture) {
            return state.atlasRemapped
                    ? state.atlasTextureId
                    : current.getTextureId();
        }
        if (this.ssoptimizer$ensureAtlasRemapped("resolveSpriteTextureId")) {
            final SpriteAtlasState remapped = this.ssoptimizer$atlasState;
            return remapped != null ? remapped.atlasTextureId : current.getTextureId();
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
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state == null || current != state.checkedTexture) {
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
        if (state.atlasRemapped) {
            final int atlasId = state.atlasTextureId;
            return atlasId > 0 ? atlasId : -1;
        }
        if (current instanceof ResidentTextureState resident) {
            final int id = resident.ssoptimizer$peekResidentTextureId(expectedContextGen);
            return id > 0 ? id : -1;
        }
        return -1;
    }

    @Override
    public @Nullable TextureObject ssoptimizer$rawTexture() {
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
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state == null || !state.atlasRemapped) {
            return this.texX;
        }
        return this.texX == state.atlasLastTexX
                ? state.atlasOriginTexX
                : AtlasUvMapper.atlasToOriginal(state.atlasOriginU, state.atlasScaleU, this.texX);
    }

    @Override
    public float ssoptimizer$originTexY() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state == null || !state.atlasRemapped) {
            return this.texY;
        }
        return this.texY == state.atlasLastTexY
                ? state.atlasOriginTexY
                : AtlasUvMapper.atlasToOriginal(state.atlasOriginV, state.atlasScaleV, this.texY);
    }

    @Override
    public float ssoptimizer$originTexWidth() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state == null || !state.atlasRemapped) {
            return this.texWidth;
        }
        return this.texWidth == state.atlasLastTexWidth
                ? state.atlasOriginTexWidth
                : AtlasUvMapper.atlasToOriginal(0.0F, state.atlasScaleU, this.texWidth);
    }

    @Override
    public float ssoptimizer$originTexHeight() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state == null || !state.atlasRemapped) {
            return this.texHeight;
        }
        return this.texHeight == state.atlasLastTexHeight
                ? state.atlasOriginTexHeight
                : AtlasUvMapper.atlasToOriginal(0.0F, state.atlasScaleV, this.texHeight);
    }

    @Unique
    private boolean ssoptimizer$cacheOriginAndRemap(final SpriteAtlasState state, final TextureObject source) {
        state.atlasOriginCached = true;
        state.atlasOriginTexX = this.texX;
        state.atlasOriginTexY = this.texY;
        state.atlasOriginTexWidth = this.texWidth;
        state.atlasOriginTexHeight = this.texHeight;
        return this.ssoptimizer$remapFromOrigin(state, source);
    }

    @Unique
    private void ssoptimizer$restoreOriginalTexOrigin(final SpriteAtlasState state) {
        if (!state.atlasOriginCached) {
            return;
        }
        if (this.texX == state.atlasLastTexX) {
            this.texX = state.atlasOriginTexX;
        }
        if (this.texY == state.atlasLastTexY) {
            this.texY = state.atlasOriginTexY;
        }
    }

    @Unique
    private void ssoptimizer$restoreOriginalTexSize(final SpriteAtlasState state) {
        if (!state.atlasRemapped) {
            return;
        }
        if (this.texWidth == state.atlasLastTexWidth) {
            this.texWidth = state.atlasOriginTexWidth;
        }
        if (this.texHeight == state.atlasLastTexHeight) {
            this.texHeight = state.atlasOriginTexHeight;
        }
    }

    @Unique
    private void ssoptimizer$resetAtlasState(final SpriteAtlasState state) {
        this.ssoptimizer$restoreOriginalTexOrigin(state);
        this.ssoptimizer$restoreOriginalTexSize(state);
        state.atlasRemapped = false;
        state.atlasTextureId = 0;
        state.checkedTexture = null;
        state.atlasOriginCached = false;
    }

    @Unique
    private boolean ssoptimizer$remapFromOrigin(final SpriteAtlasState state, final TextureObject source) {
        if (source.getClass() != TextureObject.class) {
            state.atlasOriginCached = false;
            state.atlasTextureId = 0;
            state.checkedTexture = source;
            return false;
        }
        final ShipWeaponAtlas.Region region = ShipWeaponAtlas.lookup(source.getTexturePath());
        if (region == null) {
            state.atlasOriginCached = false;
            state.atlasTextureId = 0;
            state.checkedTexture = GameLoadingState.isLoadingFinished() ? source : null;
            return false;
        }
        final float srcW = source.getImageWidth() / source.getUScale();
        final float srcH = source.getImageHeight() / source.getVScale();
        final AtlasUvMapper.RemappedUv uv = AtlasUvMapper.remapFromOrigin(
                state.atlasOriginTexX, state.atlasOriginTexY,
                state.atlasOriginTexWidth, state.atlasOriginTexHeight,
                srcW, srcH, region.x(), region.y(), region.atlasSize());
        this.texX = uv.texX();
        this.texY = uv.texY();
        this.texWidth = uv.texWidth();
        this.texHeight = uv.texHeight();
        state.atlasInsetU = uv.insetU();
        state.atlasInsetV = uv.insetV();
        state.atlasOriginU = uv.originU();
        state.atlasOriginV = uv.originV();
        state.atlasScaleU = uv.scaleU();
        state.atlasScaleV = uv.scaleV();
        state.atlasLastTexX = this.texX;
        state.atlasLastTexY = this.texY;
        state.atlasLastTexWidth = this.texWidth;
        state.atlasLastTexHeight = this.texHeight;
        state.atlasTextureId = region.textureId();
        state.checkedTexture = source;
        return true;
    }

    @Overwrite(remap = false)
    public void setTexX(final float x) {
        final SpriteAtlasState state = this.ssoptimizer$stateOrNullForWrite();
        if (state != null && state.atlasRemapped) {
            state.atlasOriginTexX = x;
            this.texX = AtlasUvMapper.originalToAtlas(state.atlasOriginU, state.atlasScaleU, x);
            state.atlasLastTexX = this.texX;
        } else {
            this.texX = x;
        }
    }

    @Overwrite(remap = false)
    public void setTexY(final float y) {
        final SpriteAtlasState state = this.ssoptimizer$stateOrNullForWrite();
        if (state != null && state.atlasRemapped) {
            state.atlasOriginTexY = y;
            this.texY = AtlasUvMapper.originalToAtlas(state.atlasOriginV, state.atlasScaleV, y);
            state.atlasLastTexY = this.texY;
        } else {
            this.texY = y;
        }
    }

    @Overwrite(remap = false)
    public void setTexWidth(final float width) {
        final SpriteAtlasState state = this.ssoptimizer$stateOrNullForWrite();
        if (state != null && state.atlasRemapped) {
            state.atlasOriginTexWidth = width;
            this.texWidth = AtlasUvMapper.originalToAtlas(0.0F, state.atlasScaleU, width);
            state.atlasLastTexWidth = this.texWidth;
        } else {
            this.texWidth = width;
        }
    }

    @Overwrite(remap = false)
    public void setTexHeight(final float height) {
        final SpriteAtlasState state = this.ssoptimizer$stateOrNullForWrite();
        if (state != null && state.atlasRemapped) {
            state.atlasOriginTexHeight = height;
            this.texHeight = AtlasUvMapper.originalToAtlas(0.0F, state.atlasScaleV, height);
            state.atlasLastTexHeight = this.texHeight;
        } else {
            this.texHeight = height;
        }
    }

    @Overwrite(remap = false)
    public float getTexX() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state != null && state.atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(state.atlasOriginU, state.atlasScaleU, this.texX);
        }
        return this.texX;
    }

    @Overwrite(remap = false)
    public float getTexY() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state != null && state.atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(state.atlasOriginV, state.atlasScaleV, this.texY);
        }
        return this.texY;
    }

    @Overwrite(remap = false)
    public float getTexWidth() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state != null && state.atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(0.0F, state.atlasScaleU, this.texWidth);
        }
        return this.texWidth;
    }

    @Overwrite(remap = false)
    public float getTexHeight() {
        final SpriteAtlasState state = this.ssoptimizer$atlasState;
        if (state != null && state.atlasRemapped) {
            return AtlasUvMapper.atlasToOriginal(0.0F, state.atlasScaleV, this.texHeight);
        }
        return this.texHeight;
    }

}
