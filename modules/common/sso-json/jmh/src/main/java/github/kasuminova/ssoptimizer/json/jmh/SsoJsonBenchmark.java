package github.kasuminova.ssoptimizer.json.jmh;

import github.kasuminova.ssoptimizer.util.text.JsonCommentStripper;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.SsoJsonAccess;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;

import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Thread)
public class SsoJsonBenchmark {

    private static final String[] OPT_BOOL_KEYS   = {
            "no_sell", "no_drop", "builtIn", "hidden", "flagA", "flagB", "requiresShield", "allowAutofit"
    };
    private static final String[] OPT_INT_KEYS    = {
            "width", "height", "ordnancePoints", "fleetPoints", "missingInt1", "missingInt2", "missingInt3", "missingInt4"
    };
    private static final String[] OPT_DOUBLE_KEYS = {
            "collisionRadius", "shieldRadius", "viewOffset", "missingD1", "missingD2", "missingD3"
    };

    private String     shipSpecJson      = "";
    private String     commentedSpecJson = "";
    private JSONObject parsedShipSpec    = new JSONObject();

    @Setup(Level.Trial)
    public void setup() throws JSONException {
        shipSpecJson = buildRealisticShipSpec(false);
        commentedSpecJson = buildRealisticShipSpec(true);
        parsedShipSpec = new JSONObject(shipSpecJson);
    }

    @Benchmark
    public JSONObject parseShipLikeSpec() throws JSONException {
        return new JSONObject(shipSpecJson);
    }

    @Benchmark
    public JSONObject parseCommentedSpec_stripThenParse() throws JSONException {
        return new JSONObject(JsonCommentStripper.strip(commentedSpecJson));
    }

    @Benchmark
    public JSONObject parseCommentedSpec_direct() throws JSONException {
        return SsoJsonAccess.parseObjectStrippingComments(commentedSpecJson);
    }

    @Benchmark
    public void optReads_mixedHitAndMiss(final Blackhole bh) {
        final JSONObject obj = parsedShipSpec;
        for (final String k : OPT_BOOL_KEYS) {
            bh.consume(obj.optBoolean(k, false));
        }
        for (final String k : OPT_INT_KEYS) {
            bh.consume(obj.optInt(k, -1));
        }
        for (final String k : OPT_DOUBLE_KEYS) {
            bh.consume(obj.optDouble(k, 0.0));
        }
        bh.consume(obj.optString("hullName", ""));
        bh.consume(obj.optString("missingStr", "default"));
        bh.consume(obj.optJSONArray("weaponSlots"));
        bh.consume(obj.optJSONObject("missingNested"));
    }

    @Benchmark
    public @Nullable String serializeCompact() {
        return parsedShipSpec.toString();
    }

    @Benchmark
    public String serializePrettyIndent2() throws JSONException {
        return parsedShipSpec.toString(2);
    }

    private static String buildRealisticShipSpec(final boolean withComments) {
        final StringBuilder sb = new StringBuilder(8192);
        if (withComments) {
            sb.append("# Starsector ship hull specification\n");
        }
        sb.append("{\n");
        sb.append("  \"hullName\": \"Paragon\",\n");
        sb.append("  \"hullId\": \"paragon\",\n");
        sb.append("  \"hullSize\": \"CAPITAL_SHIP\",\n");
        sb.append("  \"spriteName\": \"graphics/ships/paragon.png\",\n");
        sb.append("  \"style\": \"HIGH_TECH\",\n");
        sb.append("  \"height\": 384,\n");
        sb.append("  \"width\": 384,\n");
        sb.append("  \"center\": [192, 192],\n");
        sb.append("  \"collisionRadius\": 225.5,\n");
        sb.append("  \"shieldCenter\": [0, -2.5],\n");
        sb.append("  \"shieldRadius\": 220.25,\n");
        sb.append("  \"viewOffset\": 0.0,\n");
        sb.append("  \"builtIn\": false,\n");
        sb.append("  \"allowAutofit\": true,\n");
        sb.append("  \"ordnancePoints\": 330,\n");
        sb.append("  \"fleetPoints\": 30,\n");
        sb.append("  \"builtInMods\": [\"advancedoptics\", \"high_maintenance\", \"targetingunit\"],\n");
        if (withComments) {
            sb.append("  # Weapon slots section\n");
        }
        sb.append("  \"weaponSlots\": [\n");
        for (int i = 0; i < 24; i++) {
            sb.append("    {\"id\": \"WS ").append(String.format("%04d", i)).append('"')
                    .append(", \"size\": \"").append(i < 4 ? "LARGE" : (i < 12 ? "MEDIUM" : "SMALL")).append('"')
                    .append(", \"type\": \"").append((i & 1) == 0 ? "ENERGY" : "UNIVERSAL").append('"')
                    .append(", \"mount\": \"").append(i < 2 ? "HARDPOINT" : "TURRET").append('"')
                    .append(", \"arc\": ").append(90 + (i % 5) * 30)
                    .append(", \"angle\": ").append((i - 12) * 12.5)
                    .append(", \"locations\": [").append(i * 4.5 - 50.0).append(", ").append((i & 1) == 0 ? 32.5 : -32.5).append("]}");
            if (i < 23) {
                sb.append(',');
            }
            if (withComments && (i % 4 == 0)) {
                sb.append(" # slot ").append(i);
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"engineSlots\": [\n");
        for (int i = 0; i < 10; i++) {
            sb.append("    {\"location\": [-180.5, ").append((i - 5) * 14.0)
                    .append("], \"length\": 64.0, \"width\": 18.5, \"angle\": 180.0, \"contrailSize\": 32, \"style\": \"HIGH_TECH\"}");
            if (i < 9) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"bounds\": [");
        for (int i = 0; i < 64; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append((i - 32) * 5.25);
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

}
