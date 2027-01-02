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

    private static final int MAX_ENTRIES      = 2048;
    private static final int LINEAR_LOOKAHEAD = 6;

    public static final int MAX_CACHED_ANIM_FRAMES = 64;

    private static final WeaponAPI[]           EMPTY_WEAPONS        = new WeaponAPI[0];
    private static final WeaponCacheEntry<?>[] EMPTY_WEAPON_ENTRIES = new WeaponCacheEntry<?>[0];

    private static final float[] EMPTY_TRIS = new float[0];

    public static final class SpriteMeta {

        public SpriteAPI sprite;
        public int       baseTexId;
        public int       blendSrc;
        public int       blendDst;
        public float     width;
        public float     height;
        public float     rawCenterX;
        public float     rawCenterY;
        public float     resolvedCenterX;
        public float     resolvedCenterY;
        public float     texX;
        public float     texY;
        public float     texWidth;
        public float     texHeight;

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

        public boolean matchesGeometry(SpriteAPI current) {
            return baseTexId > 0
                    && current.getWidth() == width
                    && current.getHeight() == height
                    && current.getTexX() == texX
                    && current.getTexY() == texY;
        }

        public boolean matchesInstanceAndGeometry(SpriteAPI current) {
            return current == sprite && matchesGeometry(current);
        }

        public void clear() {
            this.sprite = null;
            this.baseTexId = 0;
        }

    }

    public static final class ChannelTexEntry<T> {

        public int     mask = -1;
        public boolean allLoaded;

        public T     matEntry;
        public T     normEntry;
        public T     surfEntry;
        public int   matTexId;
        public int   normTexId;
        public int   surfTexId;
        public float normMagnitude = 1.0f;

        public final SpriteMeta defaultSpriteMeta = new SpriteMeta();

    }

    public static final class WeaponCacheEntry<T> {

        public final WeaponAPI weapon;
        public final Vector2f  slotLocalPos;
        public boolean         isHardpoint;
        public boolean         isDecoBeam;
        public boolean         canHaveMissiles;
        public boolean         usesAmmo;

        public boolean      spritesInitialized;
        public boolean      hasBarrel;
        public boolean      hasUnder;
        public boolean      hasMain;
        public boolean      renderBarrelBelow;
        public boolean      hasAnimation;
        public AnimationAPI animation;

        public SpriteAPI        underSprite;
        public final SpriteMeta underMeta  = new SpriteMeta();
        public SpriteAPI        barrelSprite;
        public final SpriteMeta barrelMeta = new SpriteMeta();
        public SpriteAPI        mainSprite;
        public final SpriteMeta mainMeta   = new SpriteMeta();

        public SpriteMeta[]         animFrameMetas;
        public ChannelTexEntry<T>[] animMainTexEntries;

        public String lastWpnOvd;
        public int    lastWpnMask   = -1;
        public int    lastAnimFrame = -1;

        public T     underMat;
        public T     underNorm;
        public T     underSurf;
        public int   underMatTexId;
        public int   underNormTexId;
        public int   underSurfTexId;
        public float underNormMagnitude = 1.0f;

        public T     barrelMat;
        public T     barrelNorm;
        public T     barrelSurf;
        public int   barrelMatTexId;
        public int   barrelNormTexId;
        public int   barrelSurfTexId;
        public float barrelNormMagnitude = 1.0f;

        public T     mainMat;
        public T     mainNorm;
        public T     mainSurf;
        public int   mainMatTexId;
        public int   mainNormTexId;
        public int   mainSurfTexId;
        public float mainNormMagnitude = 1.0f;

        public boolean staticAllLoaded;
        public boolean mainAllLoaded;
        // bit0=under, bit1=barrel, bit2=main，记录连续两次捕获均无有效纹理 ID 的静态精灵，避免每帧重复调用 getTextureId。
        public byte emptySpriteMask;

        public SpriteAPI  frameMainSprite;
        public SpriteMeta frameMainMeta;

        public String  cachedMissileSpecId;
        public int     missilePreparedMask = -1;
        public boolean missileUniformReady;
        public boolean missileCheckedEmpty;
        public boolean missileStaticEmpty;
        public boolean missileNeedsMainPrepare;

        public ChannelTexEntry<T> cachedMissileTex;
        public final SpriteMeta   cachedMissileMeta = new SpriteMeta();

        public List<MissileRenderDataAPI> frameMissileData;

        public ChannelTexEntry<T>[] frameMissileMultiTex;
        public SpriteMeta[]         frameMissileMultiMeta;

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
        public String  hullId = "";
        public long    hullSortPrefix;
        public String  hullStyleId;
        public boolean underParent;

        public final SpriteMeta shipSpriteMeta = new SpriteMeta();

        public boolean dynamicShipSprite;
        public boolean shipSpriteEmptyConfirmed;
        public boolean shipSpriteRecheck;
        public int     spriteVerifyCountdown;

        public int     lastVisibleFrameSeq;
        public int     shipOvdFrameSeq;
        public String  frameShipOvd;
        public int     wpnOvdFrameSeq;
        public boolean hadWpnOvd;

        public T       shipMat;
        public T       shipNorm;
        public T       shipSurf;
        public int     shipMatTexId;
        public int     shipNormTexId;
        public int     shipSurfTexId;
        public float   shipNormMagnitude = 1.0f;
        public String  lastShipOvd;
        public int     lastShipMask      = -1;
        public boolean shipAllLoaded;

        public BoundsAPI lastBounds;
        public int       lastBoundsSegCount = -1;
        public double    lastBoundsChecksum = Double.NaN;
        public float[]   stencilLocalTrisXy;

        public boolean weaponsSynced;
        public boolean lastHulkState;
        public int     weaponsResyncCountdown;
        public int     lastAllWeaponCount  = -1;
        public int     allWeaponsReadyMask = -1;

        public WeaponAPI   lastFirstWeapon;
        public WeaponAPI   lastLastWeapon;
        public WeaponAPI[] visibleWeapons = EMPTY_WEAPONS;

        public WeaponCacheEntry<T>[] weaponEntries;
        public WeaponCacheEntry<T>[] animatedWeapons;

        public EmptySlotCache.CoverSlots coverSlots;

        public final SpriteAPI[]  coverTypeSprites = new SpriteAPI[6];
        public final boolean[]    coverTypeProbed  = new boolean[6];
        public final SpriteMeta[] coverTypeMetas   = new SpriteMeta[6];

        @SuppressWarnings("unchecked")
        public final ChannelTexEntry<T>[] coverTypeTexEntries = (ChannelTexEntry<T>[]) new ChannelTexEntry<?>[6];

        public int     coverSlotsWeaponCount = -1;
        public int     coverPreparedMask     = -1;
        public boolean coverAllLoaded;

        // 主线程准备阶段写入的本帧快照，并行打包阶段只读。
        public boolean   frameIsHulk;
        public boolean   frameSkipNormSurf;
        public boolean   frameRenderSprite;
        public boolean   frameRenderWeapons;
        public int       frameWpnMask;
        public BoundsAPI frameBounds;
        public SpriteAPI frameShipSprite;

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
            this.hullSortPrefix = ShipSortBuffer.computeHullPrefix(this.hullId);
            this.underParent = hullSpec != null && hullSpec.getHints().contains(ShipTypeHints.UNDER_PARENT);
            this.hullStyleId = ship.getHullStyleId();
            this.hullMetaInitialized = true;
        }

        @SuppressWarnings("unchecked")
        public void rebuildAnimatedWeaponsList() {
            WeaponCacheEntry<T>[] all = weaponEntries;
            if (all == null || all.length == 0) {
                animatedWeapons = (WeaponCacheEntry<T>[]) EMPTY_WEAPON_ENTRIES;
                return;
            }
            int animCount = 0;
            for (int i = 0; i < all.length; i++) {
                if (all[i].hasAnimation) {
                    animCount++;
                }
            }
            if (animCount == 0) {
                animatedWeapons = (WeaponCacheEntry<T>[]) EMPTY_WEAPON_ENTRIES;
                return;
            }
            WeaponCacheEntry<T>[] compacted = (WeaponCacheEntry<T>[]) new WeaponCacheEntry<?>[animCount];
            int dst = 0;
            for (int i = 0; i < all.length; i++) {
                if (all[i].hasAnimation) {
                    compacted[dst++] = all[i];
                }
            }
            animatedWeapons = compacted;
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

    private final IdentityHashMap<Object, ShipCacheEntry<T>> shipMap = new IdentityHashMap<>(256);

    private Object[] prevShips = new Object[128];

    @SuppressWarnings("unchecked")
    private ShipCacheEntry<T>[] prevEntries = (ShipCacheEntry<T>[]) new ShipCacheEntry<?>[128];

    private int prevCount;
    private int prevCursor;

    private Object[] currShips = new Object[128];

    @SuppressWarnings("unchecked")
    private ShipCacheEntry<T>[] currEntries = (ShipCacheEntry<T>[]) new ShipCacheEntry<?>[128];

    private int currCount;

    private int cachedEpoch = -1;
    private int nextEntryId;

    public void syncEpoch(int textureEpoch) {
        if (cachedEpoch != textureEpoch) {
            clear();
            cachedEpoch = textureEpoch;
        }
    }

    public void clear() {
        shipMap.clear();
        if (prevCount > 0) {
            Arrays.fill(prevShips, 0, prevCount, null);
            Arrays.fill(prevEntries, 0, prevCount, null);
            prevCount = 0;
        }
        if (currCount > 0) {
            Arrays.fill(currShips, 0, currCount, null);
            Arrays.fill(currEntries, 0, currCount, null);
            currCount = 0;
        }
        prevCursor = 0;
    }

    public void beginFrame() {
        prevCursor = 0;
        if (currCount > 0) {
            Arrays.fill(currShips, 0, currCount, null);
            Arrays.fill(currEntries, 0, currCount, null);
            currCount = 0;
        }
    }

    public void endFrame() {
        if (shipMap.size() > MAX_ENTRIES) {
            // 仅保留本帧活跃可见舰船，避免整表清空引起缓存重建卡顿。
            shipMap.clear();
            for (int i = 0; i < currCount; i++) {
                shipMap.put(currShips[i], currEntries[i]);
            }
        }
        if (prevCount > 0) {
            Arrays.fill(prevShips, 0, prevCount, null);
            Arrays.fill(prevEntries, 0, prevCount, null);
        }
        Object[] tmpShips = prevShips;
        prevShips = currShips;
        currShips = tmpShips;

        ShipCacheEntry<T>[] tmpEntries = prevEntries;
        prevEntries = currEntries;
        currEntries = tmpEntries;

        prevCount = currCount;
        currCount = 0;
        prevCursor = 0;
    }

    public ShipCacheEntry<T> getOrCreate(ShipAPI ship) {
        return getOrCreateByKey(ship);
    }

    public ShipCacheEntry<T> getExisting(ShipAPI ship) {
        return getExistingByKey(ship);
    }

    ShipCacheEntry<T> getExistingByKey(Object ship) {
        return ship != null ? shipMap.get(ship) : null;
    }

    ShipCacheEntry<T> getOrCreateByKey(Object ship) {
        ShipCacheEntry<T> entry = null;
        int cursor = prevCursor;
        int pCount = prevCount;
        if (cursor < pCount) {
            if (prevShips[cursor] == ship) {
                entry = prevEntries[cursor];
                prevCursor = cursor + 1;
            } else {
                int scanLimit = Math.min(cursor + LINEAR_LOOKAHEAD, pCount);
                for (int k = cursor + 1; k < scanLimit; k++) {
                    if (prevShips[k] == ship) {
                        entry = prevEntries[k];
                        prevCursor = k + 1;
                        break;
                    }
                }
            }
        }
        if (entry == null) {
            entry = shipMap.get(ship);
            if (entry == null) {
                entry = new ShipCacheEntry<>(nextEntryId++);
                shipMap.put(ship, entry);
            }
        }
        recordCurrentFrameShip(ship, entry);
        return entry;
    }

    private void recordCurrentFrameShip(Object ship, ShipCacheEntry<T> entry) {
        int idx = currCount;
        if (idx == currShips.length) {
            int nextLen = currShips.length << 1;
            currShips = Arrays.copyOf(currShips, nextLen);
            currEntries = Arrays.copyOf(currEntries, nextLen);
        }
        currShips[idx] = ship;
        currEntries[idx] = entry;
        currCount = idx + 1;
    }

    public int mapSize() {
        return shipMap.size();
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
                we.usesAmmo = we.canHaveMissiles && weapon.usesAmmo();
            }
            entries[dst] = we;
            dst++;
        }

        entry.lastAllWeaponCount = allSize;
        entry.lastFirstWeapon = first;
        entry.lastLastWeapon = last;
        entry.visibleWeapons = visible;
        entry.weaponEntries = entries;
        entry.allWeaponsReadyMask = -1;
        entry.animatedWeapons = null;
        return true;
    }

}
