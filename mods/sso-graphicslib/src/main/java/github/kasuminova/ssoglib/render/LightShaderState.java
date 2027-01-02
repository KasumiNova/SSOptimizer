package github.kasuminova.ssoglib.render;

import com.fs.starfarer.api.loading.MissileSpecAPI;
import github.kasuminova.ssoglib.pipeline.BarrelCaptureSprite;
import github.kasuminova.ssoglib.pipeline.EmptySlotCache;
import github.kasuminova.ssoglib.pipeline.LightBatchPacker;
import github.kasuminova.ssoglib.pipeline.LightFrameData;
import github.kasuminova.ssoglib.pipeline.MrtFrameBatch;
import github.kasuminova.ssoglib.pipeline.MrtFrameData;
import github.kasuminova.ssoglib.pipeline.MrtSliceWorkspace;
import github.kasuminova.ssoglib.pipeline.ShipGlibCache;
import github.kasuminova.ssoglib.pipeline.ShipSortBuffer;
import github.kasuminova.ssoglib.render.direct.DirectLightAndBloomRenderer;
import github.kasuminova.ssoglib.render.direct.DirectMrtRenderer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;

public final class LightShaderState<L, T> {

    public @Nullable DirectMrtRenderer           directMrt;
    public @Nullable DirectLightAndBloomRenderer directLightAndBloom;
    public MrtFrameData.@Nullable Pool           framePool;
    public MrtFrameBatch.@Nullable Pool          batchPool;
    public LightFrameData.@Nullable Pool         lightFramePool;
    public @Nullable BarrelCaptureSprite         barrelCapture;

    public @Nullable IntBuffer compatDrawBuffers3;
    public @Nullable IntBuffer compatDrawBuffer1;

    public boolean fallbackLogged;

    public @Nullable LightBatchPacker  lightPacker;
    public @Nullable EmptySlotCache    emptySlotCache;
    public @Nullable ShipGlibCache<T>  shipGlibCache;
    public @Nullable MrtSliceWorkspace sliceWorkspace;
    public @Nullable List<L>           currentLights;

    public @Nullable ShipSortBuffer<ShipGlibCache.ShipCacheEntry<T>> shipSortBuffer;

    public int cachedAuxTexEpoch = -1;
    public int frameSeq;

    public final HashMap<String, ShipGlibCache.ChannelTexEntry<T>>  missileTexCache  = new HashMap<>(256);
    public final HashMap<Integer, ShipGlibCache.ChannelTexEntry<T>> asteroidTexCache = new HashMap<>(64);

    public final HashMap<String, ShipGlibCache.@Nullable ChannelTexEntry<T>[]> coverTexCache = new HashMap<>(64);

    public final IdentityHashMap<MissileSpecAPI, ShipGlibCache.ChannelTexEntry<T>> missileSpecCache = new IdentityHashMap<>(128);

    public int lastAsteroidTexId = -1;

    public ShipGlibCache.@Nullable ChannelTexEntry<T> lastAsteroidTex;

    public final Vector2f scratchUv  = new Vector2f();
    public final Vector2f scratchUv2 = new Vector2f();
    public final Vector2f scratchPos = new Vector2f();

    public void clearCombatCaches() {
        if (emptySlotCache != null) {
            emptySlotCache.clear();
        }
        if (shipGlibCache != null) {
            shipGlibCache.clear();
        }
        if (sliceWorkspace != null) {
            sliceWorkspace.resetAll();
        }
        missileTexCache.clear();
        missileSpecCache.clear();
        asteroidTexCache.clear();
        coverTexCache.clear();
        clearAuxMruCaches();
        cachedAuxTexEpoch = -1;
        frameSeq = 0;
        currentLights = null;
    }

    public void syncAuxTexCachesEpoch(int textureEpoch) {
        if (cachedAuxTexEpoch != textureEpoch) {
            missileTexCache.clear();
            missileSpecCache.clear();
            asteroidTexCache.clear();
            coverTexCache.clear();
            clearAuxMruCaches();
            cachedAuxTexEpoch = textureEpoch;
        }
    }

    public void clearAuxMruCaches() {
        lastAsteroidTexId = -1;
        lastAsteroidTex = null;
    }

}
