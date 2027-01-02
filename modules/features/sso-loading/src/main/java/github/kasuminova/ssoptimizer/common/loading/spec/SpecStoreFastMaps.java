package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.CommoditySpec;
import com.fs.starfarer.loading.SkillSpec;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.IndustrySpec;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class SpecStoreFastMaps {

    private static final ConcurrentHashMap<Class<?>, Map<String, Object>> SPEC_MAPS = new ConcurrentHashMap<>();

    private static volatile @Nullable Map<String, Object> hullModSpecMap;
    private static volatile @Nullable Map<String, Object> commoditySpecMap;
    private static volatile @Nullable Map<String, Object> skillSpecMap;
    private static volatile @Nullable Map<String, Object> industrySpecMap;

    private SpecStoreFastMaps() {
    }

    public static Map<String, Object> getSpecMap(final Class<?> cls) {
        if (cls == HullModSpec.class) {
            final Map<String, Object> map = hullModSpecMap;
            if (map != null) {
                return map;
            }
        } else if (cls == CommoditySpec.class) {
            final Map<String, Object> map = commoditySpecMap;
            if (map != null) {
                return map;
            }
        } else if (cls == SkillSpec.class) {
            final Map<String, Object> map = skillSpecMap;
            if (map != null) {
                return map;
            }
        } else if (cls == IndustrySpec.class) {
            final Map<String, Object> map = industrySpecMap;
            if (map != null) {
                return map;
            }
        }
        Map<String, Object> map = SPEC_MAPS.get(cls);
        if (map == null) {
            map = SPEC_MAPS.computeIfAbsent(cls, key -> new LinkedHashMap<>());
        }
        if (cls == HullModSpec.class) {
            hullModSpecMap = map;
        } else if (cls == CommoditySpec.class) {
            commoditySpecMap = map;
        } else if (cls == SkillSpec.class) {
            skillSpecMap = map;
        } else if (cls == IndustrySpec.class) {
            industrySpecMap = map;
        }
        return map;
    }

}
