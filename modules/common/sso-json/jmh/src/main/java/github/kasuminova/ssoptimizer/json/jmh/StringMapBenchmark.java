package github.kasuminova.ssoptimizer.json.jmh;

import github.kasuminova.ssoptimizer.util.collection.SchemaStringMap;
import github.kasuminova.ssoptimizer.util.collection.StringKeySchema;
import github.kasuminova.ssoptimizer.util.collection.StringMap;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;

import java.util.HashMap;
import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class StringMapBenchmark {

    private static final String[] SMALL_KEYS  = {
            "id", "type", "mount", "size", "arc", "angle"
    };
    private static final String[] MEDIUM_KEYS = {
            "id", "hullName", "hullId", "hullSize", "spriteName", "style", "height", "width",
            "center", "collisionRadius", "coversColor", "shieldCenter", "shieldRadius", "viewOffset",
            "builtInMods", "builtInWeapons", "weaponSlots", "engineSlots", "bounds", "tags",
            "hints", "baseValue", "fleetPoints", "ordnancePoints"
    };
    private static final String[] MISS_KEYS   = {
            "no_sell", "no_drop", "customField", "overrideIcon", "specialTag", "hiddenFlag"
    };

    private String[] largeKeys         = new String[0];
    private String[] largeLookupFresh  = new String[0];
    private String[] mediumLookupFresh = new String[0];
    private String[] smallLookupFresh  = new String[0];

    private HashMap<String, Object> hashSmall    = new HashMap<>();
    private StringMap<Object>       stringSmall  = new StringMap<>();
    private HashMap<String, Object> hashMedium   = new HashMap<>();
    private StringMap<Object>       stringMedium = new StringMap<>();
    private StringKeySchema         mediumSchema = StringKeySchema.of(MEDIUM_KEYS);
    private SchemaStringMap<Object> schemaMedium = new SchemaStringMap<>(mediumSchema);
    private HashMap<String, Object> hashLarge    = new HashMap<>();
    private StringMap<Object>       stringLarge  = new StringMap<>();

    @Setup(Level.Trial)
    public void setup() {
        largeKeys = new String[128];
        largeLookupFresh = new String[128];
        for (int i = 0; i < largeKeys.length; i++) {
            largeKeys[i] = "starsector_spec_field_" + i;
            largeLookupFresh[i] = new String(largeKeys[i].toCharArray());
        }
        smallLookupFresh = new String[SMALL_KEYS.length];
        for (int i = 0; i < SMALL_KEYS.length; i++) {
            smallLookupFresh[i] = new String(SMALL_KEYS[i].toCharArray());
        }
        mediumLookupFresh = new String[MEDIUM_KEYS.length];
        for (int i = 0; i < MEDIUM_KEYS.length; i++) {
            mediumLookupFresh[i] = new String(MEDIUM_KEYS[i].toCharArray());
        }

        hashSmall = new HashMap<>();
        stringSmall = new StringMap<>();
        for (int i = 0; i < SMALL_KEYS.length; i++) {
            hashSmall.put(SMALL_KEYS[i], "val_" + i);
            stringSmall.put(SMALL_KEYS[i], "val_" + i);
        }

        mediumSchema = StringKeySchema.of(MEDIUM_KEYS);
        hashMedium = new HashMap<>();
        stringMedium = new StringMap<>();
        schemaMedium = new SchemaStringMap<>(mediumSchema);
        for (int i = 0; i < MEDIUM_KEYS.length; i++) {
            final Object val = Integer.valueOf(i);
            hashMedium.put(MEDIUM_KEYS[i], val);
            stringMedium.put(MEDIUM_KEYS[i], val);
            schemaMedium.setAtSlot(i, val);
        }

        hashLarge = new HashMap<>();
        stringLarge = new StringMap<>();
        for (int i = 0; i < largeKeys.length; i++) {
            final Object val = Integer.valueOf(i);
            hashLarge.put(largeKeys[i], val);
            stringLarge.put(largeKeys[i], val);
        }
    }

    @Benchmark
    public void getHit_small6_hashMap(final Blackhole bh) {
        for (final String key : smallLookupFresh) {
            bh.consume(hashSmall.get(key));
        }
    }

    @Benchmark
    public void getHit_small6_stringMap(final Blackhole bh) {
        for (final String key : smallLookupFresh) {
            bh.consume(stringSmall.get(key));
        }
    }

    @Benchmark
    public void getHit_small6_sameRef_stringMap(final Blackhole bh) {
        for (final String key : SMALL_KEYS) {
            bh.consume(stringSmall.get(key));
        }
    }

    @Benchmark
    public void getHit_medium24_hashMap(final Blackhole bh) {
        for (final String key : mediumLookupFresh) {
            bh.consume(hashMedium.get(key));
        }
    }

    @Benchmark
    public void getHit_medium24_stringMap(final Blackhole bh) {
        for (final String key : mediumLookupFresh) {
            bh.consume(stringMedium.get(key));
        }
    }

    @Benchmark
    public void getHit_medium24_schemaMap(final Blackhole bh) {
        for (final String key : mediumLookupFresh) {
            bh.consume(schemaMedium.get(key));
        }
    }

    @Benchmark
    public void getMiss_medium24_hashMap(final Blackhole bh) {
        for (final String key : MISS_KEYS) {
            bh.consume(hashMedium.get(key));
        }
    }

    @Benchmark
    public void getMiss_medium24_stringMap(final Blackhole bh) {
        for (final String key : MISS_KEYS) {
            bh.consume(stringMedium.get(key));
        }
    }

    @Benchmark
    public void getHit_large128_hashMap(final Blackhole bh) {
        for (final String key : largeLookupFresh) {
            bh.consume(hashLarge.get(key));
        }
    }

    @Benchmark
    public void getHit_large128_stringMap(final Blackhole bh) {
        for (final String key : largeLookupFresh) {
            bh.consume(stringLarge.get(key));
        }
    }

    @Benchmark
    public HashMap<String, Object> build_small6_hashMap() {
        final HashMap<String, Object> m = new HashMap<>();
        for (int i = 0; i < SMALL_KEYS.length; i++) {
            m.put(SMALL_KEYS[i], SMALL_KEYS[i]);
        }
        return m;
    }

    @Benchmark
    public StringMap<Object> build_small6_stringMap() {
        final StringMap<Object> m = new StringMap<>();
        for (int i = 0; i < SMALL_KEYS.length; i++) {
            m.put(SMALL_KEYS[i], SMALL_KEYS[i]);
        }
        return m;
    }

    @Benchmark
    public HashMap<String, Object> build_medium24_hashMap() {
        final HashMap<String, Object> m = new HashMap<>();
        for (int i = 0; i < MEDIUM_KEYS.length; i++) {
            m.put(MEDIUM_KEYS[i], MEDIUM_KEYS[i]);
        }
        return m;
    }

    @Benchmark
    public StringMap<Object> build_medium24_stringMap() {
        final StringMap<Object> m = new StringMap<>();
        for (int i = 0; i < MEDIUM_KEYS.length; i++) {
            m.put(MEDIUM_KEYS[i], MEDIUM_KEYS[i]);
        }
        return m;
    }

    @Benchmark
    public SchemaStringMap<Object> build_medium24_schemaMap() {
        final SchemaStringMap<Object> m = new SchemaStringMap<>(mediumSchema);
        for (int i = 0; i < MEDIUM_KEYS.length; i++) {
            m.setAtSlot(i, MEDIUM_KEYS[i]);
        }
        return m;
    }

}
