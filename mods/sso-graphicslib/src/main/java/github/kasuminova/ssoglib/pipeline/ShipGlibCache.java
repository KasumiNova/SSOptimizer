package github.kasuminova.ssoglib.pipeline;

import com.fs.starfarer.api.AnimationAPI;
import com.fs.starfarer.api.combat.BoundsAPI;
import com.fs.starfarer.api.combat.MissileRenderDataAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI.ShipTypeHints;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.loading.MissileSpecAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import github.kasuminova.ssoptimizer.api.geometry.PolygonTriangulator;
import org.lwjgl.util.vector.Vector2f;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;

public final class ShipGlibCache<T> {
    private static final int MAX_ENTRIES = 2048;
    public static final int MAX_CACHED_ANIM_FRAMES = 64;
    private static final WeaponAPI[] EMPTY_WEAPONS = new WeaponAPI[0];
    private static final float[] EMPTY_TRIS = new float[0];

    public static final class SpriteMeta {
        public SpriteAPI sprite;
        public int baseTexId;
        public int blendSrc;
        public int blendDst;
        public float width;
        public float height;
        public float rawCenterX;
        public float rawCenterY;
        public float resolvedCenterX;
        public float resolvedCenterY;
        public float texX;
        public float texY;
        public float texWidth;
        public float texHeight;

        public void capture(SpriteAPI current) {
            if (current == null) {
                clear();
                return;
            }
            captureWithTexId(current, current.getTextureId());
        }

        public void captureWithTexId(SpriteAPI current, int texId) {
            if (current == null) {
                clear();
                return;
            }
            this.sprite = current;
            this.baseTexId = texId;
            if (texId <= 0) {
                return;
            }
            this.blendSrc = current.getBlendSrc();
            this.blendDst = current.getBlendDest();
            float w = current.getWidth();
            float h = current.getHeight();
            float rawCx = current.getCenterX();
            float rawCy = current.getCenterY();
            this.width = w;
            this.height = h;
            this.rawCenterX = rawCx;
            this.rawCenterY = rawCy;
            this.resolvedCenterX = MrtFrameData.resolveCenterX(rawCx, rawCy, w);
            this.resolvedCenterY = MrtFrameData.resolveCenterY(rawCx, rawCy, h);
            this.texX = current.getTexX();
            this.texY = current.getTexY();
            this.texWidth = current.getTexWidth();
            this.texHeight = current.getTexHeight();
        }

        public void clear() {
            this.sprite = null;
            this.baseTexId = 0;
        }
    }

    public static final class ChannelTexEntry<T> {
        public int mask = -1;
        public T matEntry;
        public T normEntry;
        public T surfEntry;
        public int matTexId;
        public int normTexId;
        public int surfTexId;
        public float normMagnitude = 1.0f;
        public boolean allLoaded;
    }

    public static final class WeaponCacheEntry<T> {
        public final WeaponAPI weapon;
        public final Vector2f slotLocalPos;
        public boolean isHardpoint;
        public boolean isDecoBeam;
        public boolean canHaveMissiles;

        public boolean spritesInitialized;
        public boolean hasBarrel;
        public boolean hasUnder;
        public boolean hasMain;
        public boolean renderBarrelBelow;
        public boolean hasAnimation;
        public AnimationAPI animation;

        public SpriteAPI underSprite;
        public final SpriteMeta underMeta = new SpriteMeta();
        public SpriteAPI barrelSprite;
        public final SpriteMeta barrelMeta = new SpriteMeta();
        public SpriteAPI mainSprite;
        public final SpriteMeta mainMeta = new SpriteMeta();

        public SpriteMeta[] animFrameMetas;
        public ChannelTexEntry<T>[] animMainTexEntries;

        public String lastWpnOvd;
        public int lastWpnMask = -1;
        public int lastAnimFrame = -1;

        public T underMat;
        public T underNorm;
        public T underSurf;
        public int underMatTexId;
        public int underNormTexId;
        public int underSurfTexId;
        public float underNormMagnitude = 1.0f;

        public T barrelMat;
        public T barrelNorm;
        public T barrelSurf;
        public int barrelMatTexId;
        public int barrelNormTexId;
        public int barrelSurfTexId;
        public float barrelNormMagnitude = 1.0f;

        public T mainMat;
        public T mainNorm;
        public T mainSurf;
        public int mainMatTexId;
        public int mainNormTexId;
        public int mainSurfTexId;
        public float mainNormMagnitude = 1.0f;

        public boolean staticAllLoaded;
        public boolean mainAllLoaded;

        public SpriteAPI frameMainSprite;
        public SpriteMeta frameMainMeta;

        public String cachedMissileSpecId;
        public ChannelTexEntry<T> cachedMissileTex;
        public final SpriteMeta cachedMissileMeta = new SpriteMeta();
        public List<MissileRenderDataAPI> frameMissileData;
        public ChannelTexEntry<T>[] frameMissileMultiTex;
        public SpriteMeta[] frameMissileMultiMeta;

        public WeaponCacheEntry(WeaponAPI weapon, Vector2f slotLocalPos) {
            this.weapon = weapon;
            this.slotLocalPos = slotLocalPos;
        }

        public SpriteMeta getOrCreateAnimMeta(int frame) {
            if (frame < 0 || frame >= MAX_CACHED_ANIM_FRAMES) {
                return mainMeta;
            }
            if (animFrameMetas == null || animFrameMetas.length <= frame) {
                int next = animFrameMetas == null ? Math.max(8, frame + 1) : Math.max(animFrameMetas.length * 2, frame + 1);
                animFrameMetas = animFrameMetas == null
                        ? new SpriteMeta[Math.min(next, MAX_CACHED_ANIM_FRAMES)]
                        : Arrays.copyOf(animFrameMetas, Math.min(next, MAX_CACHED_ANIM_FRAMES));
            }
            SpriteMeta meta = animFrameMetas[frame];
            if (meta == null) {
                meta = new SpriteMeta();
                animFrameMetas[frame] = meta;
            }
            return meta;
        }

        @SuppressWarnings("unchecked")
        public ChannelTexEntry<T> getOrCreateAnimMainTex(int frame) {
            if (frame < 0 || frame >= MAX_CACHED_ANIM_FRAMES) {
                return null;
            }
            if (animMainTexEntries == null || animMainTexEntries.length <= frame) {
                int next = animMainTexEntries == null ? Math.max(8, frame + 1) : Math.max(animMainTexEntries.length * 2, frame + 1);
                int clamped = Math.min(next, MAX_CACHED_ANIM_FRAMES);
                animMainTexEntries = animMainTexEntries == null
                        ? (ChannelTexEntry<T>[]) new ChannelTexEntry<?>[clamped]
                        : Arrays.copyOf(animMainTexEntries, clamped);
            }
            ChannelTexEntry<T> entry = animMainTexEntries[frame];
            if (entry == null) {
                entry = new ChannelTexEntry<>();
                animMainTexEntries[frame] = entry;
            }
            return entry;
        }

        public void clearAnimMainTexCache() {
            if (animMainTexEntries != null) {
                Arrays.fill(animMainTexEntries, null);
            }
        }
    }

    public static final class ShipCacheEntry<T> {
        public final int entryId;

        public boolean hullMetaInitialized;
        public String hullId = "";
        public String hullStyleId;
        public boolean underParent;

        public final SpriteMeta shipSpriteMeta = new SpriteMeta();
        public T shipMat;
        public T shipNorm;
        public T shipSurf;
        public int shipMatTexId;
        public int shipNormTexId;
        public int shipSurfTexId;
        public float shipNormMagnitude = 1.0f;
        public String lastShipOvd;
        public int lastShipMask = -1;
        public boolean shipAllLoaded;

        public BoundsAPI lastBounds;
        public int lastBoundsSegCount = -1;
        public double lastBoundsChecksum = Double.NaN;
        public float[] stencilLocalTrisXy;

        public boolean weaponsSynced;
        public boolean lastHulkState;
        public int weaponsResyncCountdown;
        public int lastAllWeaponCount = -1;
        public WeaponAPI lastFirstWeapon;
        public WeaponAPI lastLastWeapon;
        public WeaponAPI[] visibleWeapons = EMPTY_WEAPONS;
        public WeaponCacheEntry<T>[] weaponEntries;

        public EmptySlotCache.CoverSlots coverSlots;
        public int coverSlotsWeaponCount = -1;
        public final SpriteAPI[] coverTypeSprites = new SpriteAPI[6];
        public final boolean[] coverTypeProbed = new boolean[6];
        public final SpriteMeta[] coverTypeMetas = new SpriteMeta[6];
        @SuppressWarnings("unchecked")
        public final ChannelTexEntry<T>[] coverTypeTexEntries = (ChannelTexEntry<T>[]) new ChannelTexEntry<?>[6];
        public int coverPreparedMask = -1;
        public boolean coverAllLoaded;

        // 主线程准备阶段写入的本帧快照，并行打包阶段只读。
        public boolean frameIsHulk;
        public boolean frameSkipNormSurf;
        public boolean frameRenderSprite;
        public boolean frameRenderWeapons;
        public BoundsAPI frameBounds;
        public SpriteAPI frameShipSprite;
        public float[] frameStencilTris;

        ShipCacheEntry(int entryId) {
            this.entryId = entryId;
        }

        public void ensureHullMeta(ShipAPI ship) {
            if (hullMetaInitialized) {
                return;
            }
            ShipHullSpecAPI hullSpec = ship.getHullSpec();
            String id = hullSpec != null ? hullSpec.getHullId() : null;
            this.hullId = id != null ? id : "";
            this.underParent = hullSpec != null && hullSpec.getHints().contains(ShipTypeHints.UNDER_PARENT);
            this.hullStyleId = ship.getHullStyleId();
            this.hullMetaInitialized = true;
        }

        public SpriteMeta getOrCreateCoverMeta(int coverIdx) {
            SpriteMeta meta = coverTypeMetas[coverIdx];
            if (meta == null) {
                meta = new SpriteMeta();
                coverTypeMetas[coverIdx] = meta;
            }
            return meta;
        }
    }

    private final IdentityHashMap<ShipAPI, ShipCacheEntry<T>> shipMap = new IdentityHashMap<>(256);
    private int cachedEpoch = -1;
    private int nextEntryId;

    public void syncEpoch(int textureEpoch) {
        if (cachedEpoch != textureEpoch) {
            shipMap.clear();
            cachedEpoch = textureEpoch;
        }
    }

    public void clear() {
        shipMap.clear();
    }

    public ShipCacheEntry<T> getOrCreate(ShipAPI ship) {
        if (shipMap.size() > MAX_ENTRIES) {
            shipMap.clear();
        }
        ShipCacheEntry<T> entry = shipMap.get(ship);
        if (entry == null) {
            entry = new ShipCacheEntry<>(nextEntryId++);
            shipMap.put(ship, entry);
        }
        return entry;
    }

    public static float[] resolveStencilTriangles(ShipCacheEntry<?> entry,
                                                  BoundsAPI bounds,
                                                  PolygonTriangulator triangulator) {
        if (bounds == null || triangulator == null) {
            return EMPTY_TRIS;
        }
        List<BoundsAPI.SegmentAPI> origSegs = bounds.getOrigSegments();
        int segCount = origSegs != null ? origSegs.size() : 0;
        if (segCount < 3) {
            entry.lastBounds = bounds;
            entry.lastBoundsSegCount = segCount;
            entry.lastBoundsChecksum = 0.0;
            entry.stencilLocalTrisXy = EMPTY_TRIS;
            return EMPTY_TRIS;
        }

        double checksum = 0.0;
        for (int i = 0; i < segCount; i++) {
            Vector2f p1 = origSegs.get(i).getP1();
            checksum = checksum * 1.000003 + p1.x + p1.y * 1.37;
        }

        if (entry.lastBounds == bounds
                && entry.lastBoundsSegCount == segCount
                && Double.doubleToLongBits(entry.lastBoundsChecksum) == Double.doubleToLongBits(checksum)
                && entry.stencilLocalTrisXy != null) {
            return entry.stencilLocalTrisXy;
        }

        float[] contourXy = new float[segCount * 2];
        for (int i = 0; i < segCount; i++) {
            Vector2f p1 = origSegs.get(i).getP1();
            contourXy[i * 2] = p1.x;
            contourXy[i * 2 + 1] = p1.y;
        }
        float[] rawTris = triangulator.triangulate(contourXy, segCount);
        float[] tris = (rawTris != null && rawTris.length >= 6) ? rawTris : EMPTY_TRIS;
        entry.lastBounds = bounds;
        entry.lastBoundsSegCount = segCount;
        entry.lastBoundsChecksum = checksum;
        entry.stencilLocalTrisXy = tris;
        return tris;
    }

    @SuppressWarnings("unchecked")
    public boolean syncVisibleWeapons(ShipCacheEntry<T> entry, List<WeaponAPI> allWeapons) {
        int allSize = allWeapons.size();
        WeaponAPI first = allSize > 0 ? allWeapons.get(0) : null;
        WeaponAPI last = allSize > 0 ? allWeapons.get(allSize - 1) : null;
        if (entry.lastAllWeaponCount == allSize
                && entry.lastFirstWeapon == first
                && entry.lastLastWeapon == last
                && entry.weaponEntries != null) {
            return false;
        }

        int visibleCount = 0;
        for (int i = 0; i < allSize; i++) {
            WeaponSlotAPI slot = allWeapons.get(i).getSlot();
            if (slot != null && !slot.isHidden()) {
                visibleCount++;
            }
        }

        IdentityHashMap<WeaponAPI, WeaponCacheEntry<T>> previous = null;
        if (entry.weaponEntries != null && entry.weaponEntries.length > 0) {
            previous = new IdentityHashMap<>(entry.weaponEntries.length * 2);
            for (WeaponCacheEntry<T> old : entry.weaponEntries) {
                previous.put(old.weapon, old);
            }
        }

        WeaponAPI[] visible = visibleCount == 0 ? EMPTY_WEAPONS : new WeaponAPI[visibleCount];
        WeaponCacheEntry<T>[] entries = (WeaponCacheEntry<T>[]) new WeaponCacheEntry<?>[visibleCount];
        int dst = 0;
        for (int i = 0; i < allSize; i++) {
            WeaponAPI weapon = allWeapons.get(i);
            WeaponSlotAPI slot = weapon.getSlot();
            if (slot == null || slot.isHidden()) {
                continue;
            }
            visible[dst] = weapon;
            WeaponCacheEntry<T> we = previous != null ? previous.get(weapon) : null;
            if (we == null) {
                we = new WeaponCacheEntry<>(weapon, slot.getLocation());
                we.isHardpoint = slot.isHardpoint();
                we.isDecoBeam = weapon.isDecorative() && weapon.isBeam();
                WeaponSpecAPI spec = weapon.getSpec();
                we.canHaveMissiles = spec != null && spec.getProjectileSpec() instanceof MissileSpecAPI;
            }
            entries[dst] = we;
            dst++;
        }

        entry.lastAllWeaponCount = allSize;
        entry.lastFirstWeapon = first;
        entry.lastLastWeapon = last;
        entry.visibleWeapons = visible;
        entry.weaponEntries = entries;
        return true;
    }
}
