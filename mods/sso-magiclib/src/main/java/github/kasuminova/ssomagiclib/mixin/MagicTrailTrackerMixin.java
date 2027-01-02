package github.kasuminova.ssomagiclib.mixin;

import github.kasuminova.ssomagiclib.pipeline.TrailFrameData;
import github.kasuminova.ssomagiclib.pipeline.TrailPartAccess;
import github.kasuminova.ssomagiclib.pipeline.TrailPartMath;
import github.kasuminova.ssomagiclib.pipeline.TrailTrackerAccess;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.magiclib.util.MagicTrailObject;
import org.magiclib.util.MagicTrailTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;

@Mixin(value = MagicTrailTracker.class, remap = false)
public abstract class MagicTrailTrackerMixin implements TrailTrackerAccess {

    @Shadow
    private float   scrollingTextureOffset;
    @Shadow
    public float    scrollSpeed;
    @Shadow
    public boolean  usesForwardPropagation;
    @Shadow
    public boolean  isAnimated;
    @Shadow
    public int      currentAnimRenderTexture;
    @Shadow
    private boolean isExpired;
    @Shadow
    private float   remainEmptyElapsed;

    @Shadow
    private List<MagicTrailObject>     allTrailParts;
    @Shadow
    private @Nullable MagicTrailObject latestTrailObject;

    @Unique
    private boolean ssoHasBounds;
    @Unique
    private float   ssoMinX;
    @Unique
    private float   ssoMinY;
    @Unique
    private float   ssoMaxX;
    @Unique
    private float   ssoMaxY;
    @Unique
    private float   ssoMaxPad;

    @Inject(method = "addNewTrailObject", at = @At("RETURN"))
    private void ssoOnAddNewTrailObject(@Nullable MagicTrailObject object, CallbackInfo ci) {
        if (object == null || object.currentLocation == null) {
            return;
        }
        Vector2f loc = object.currentLocation;
        float x = loc.x;
        float y = loc.y;
        float pad = Math.abs(object.currentSize) * 0.5f;

        int size = allTrailParts.size();
        if (size >= 2) {
            MagicTrailObject prev = allTrailParts.get(size - 2);
            if (prev != null && prev.currentLocation != null) {
                float manhattan = Math.abs(x - prev.currentLocation.x) + Math.abs(y - prev.currentLocation.y);
                float segPad = manhattan * 2.0f;
                if (segPad > pad) {
                    pad = segPad;
                }
            }
        }

        if (!ssoHasBounds) {
            ssoMinX = x;
            ssoMinY = y;
            ssoMaxX = x;
            ssoMaxY = y;
            ssoMaxPad = pad;
            ssoHasBounds = true;
        } else {
            if (x < ssoMinX) {
                ssoMinX = x;
            }
            if (x > ssoMaxX) {
                ssoMaxX = x;
            }
            if (y < ssoMinY) {
                ssoMinY = y;
            }
            if (y > ssoMaxY) {
                ssoMaxY = y;
            }
            if (pad > ssoMaxPad) {
                ssoMaxPad = pad;
            }
        }
    }

    @Inject(method = "tickTimersInTrail", at = @At("HEAD"), cancellable = true)
    private void ssoOnTickTimers(float amount, CallbackInfo ci) {
        ssoTickTimers(amount);
        ci.cancel();
    }

    @Override
    public int ssoPartCount() {
        return allTrailParts.size();
    }

    @Override
    public void ssoTickTimers(float amount) {
        if (isExpired) {
            return;
        }

        List<MagicTrailObject> parts = allTrailParts;
        int size = parts.size();
        int writeIdx = 0;

        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxPad = 0.0f;
        float prevX = 0.0f;
        float prevY = 0.0f;

        if (parts instanceof RandomAccess) {
            for (int i = 0; i < size; i++) {
                MagicTrailObject part = parts.get(i);
                if (part.getSpentLifetime() >= part.getTotalLifetime()) {
                    continue;
                }
                ((TrailPartAccess) (Object) part).ssoTick(amount);
                if (writeIdx != i) {
                    parts.set(writeIdx, part);
                }
                Vector2f loc = part.currentLocation;
                float x = loc.x;
                float y = loc.y;
                if (x < minX) {
                    minX = x;
                }
                if (x > maxX) {
                    maxX = x;
                }
                if (y < minY) {
                    minY = y;
                }
                if (y > maxY) {
                    maxY = y;
                }
                float half = Math.abs(part.currentSize) * 0.5f;
                if (half > maxPad) {
                    maxPad = half;
                }
                if (writeIdx > 0) {
                    float segPad = (Math.abs(x - prevX) + Math.abs(y - prevY)) * 2.0f;
                    if (segPad > maxPad) {
                        maxPad = segPad;
                    }
                }
                prevX = x;
                prevY = y;
                writeIdx++;
            }
            if (writeIdx < size) {
                parts.subList(writeIdx, size).clear();
            }
        } else {
            Iterator<MagicTrailObject> it = parts.iterator();
            while (it.hasNext()) {
                MagicTrailObject part = it.next();
                if (part.getSpentLifetime() >= part.getTotalLifetime()) {
                    it.remove();
                    continue;
                }
                ((TrailPartAccess) (Object) part).ssoTick(amount);
                Vector2f loc = part.currentLocation;
                float x = loc.x;
                float y = loc.y;
                if (x < minX) {
                    minX = x;
                }
                if (x > maxX) {
                    maxX = x;
                }
                if (y < minY) {
                    minY = y;
                }
                if (y > maxY) {
                    maxY = y;
                }
                float half = Math.abs(part.currentSize) * 0.5f;
                if (half > maxPad) {
                    maxPad = half;
                }
                if (writeIdx > 0) {
                    float segPad = (Math.abs(x - prevX) + Math.abs(y - prevY)) * 2.0f;
                    if (segPad > maxPad) {
                        maxPad = segPad;
                    }
                }
                prevX = x;
                prevY = y;
                writeIdx++;
            }
        }

        if (writeIdx > 0) {
            remainEmptyElapsed = 0.0f;
            ssoMinX = minX;
            ssoMinY = minY;
            ssoMaxX = maxX;
            ssoMaxY = maxY;
            ssoMaxPad = maxPad;
            ssoHasBounds = true;
        } else {
            latestTrailObject = null;
            remainEmptyElapsed += amount;
            if (remainEmptyElapsed >= 3.0f) {
                isExpired = true;
            }
            ssoHasBounds = false;
        }

        scrollingTextureOffset -= (amount * scrollSpeed) / 1000.0f;
    }

    @Override
    public void ssoCollectIfVisible(int mapTextureId,
                                    TrailFrameData data,
                                    float llx,
                                    float lly,
                                    float vpMaxX,
                                    float vpMaxY,
                                    boolean everythingNear) {
        List<MagicTrailObject> parts = allTrailParts;
        int size = parts.size();
        if (size <= 1) {
            return;
        }

        MagicTrailObject newest = parts.get(size - 1);
        MagicTrailObject prevLatest = latestTrailObject;
        if (prevLatest == null) {
            latestTrailObject = newest;
        } else if (prevLatest != newest) {
            float dx = prevLatest.currentLocation.x - newest.currentLocation.x;
            float dy = prevLatest.currentLocation.y - newest.currentLocation.y;
            float dist = (float) Math.sqrt((double) dx * dx + (double) dy * dy);
            scrollingTextureOffset -= dist / newest.textureLoopLength;
            latestTrailObject = newest;
        }

        if (!everythingNear && ssoHasBounds
                && !TrailPartMath.intersectsViewport(ssoMinX, ssoMinY, ssoMaxX, ssoMaxY, ssoMaxPad, llx, lly, vpMaxX, vpMaxY)) {
            return;
        }

        int texId = isAnimated ? currentAnimRenderTexture : mapTextureId;
        int partStart = data.reserveParts(size);
        for (int i = 0; i < size; i++) {
            ((TrailPartAccess) (Object) parts.get(i)).ssoAppendPart(data, partStart + i);
        }
        data.addTrail(
                partStart,
                size,
                newest.blendModeSRC,
                newest.blendModeDEST,
                texId,
                scrollingTextureOffset,
                newest.textureOffset,
                usesForwardPropagation);
    }

}
