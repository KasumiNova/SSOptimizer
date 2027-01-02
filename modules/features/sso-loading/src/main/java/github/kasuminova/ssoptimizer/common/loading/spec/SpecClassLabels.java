package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.api.impl.campaign.procgen.AgeGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.CategoryGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.ConditionGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.DropGroupRow;
import com.fs.starfarer.api.impl.campaign.procgen.LocationGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.NameGenData;
import com.fs.starfarer.api.impl.campaign.procgen.ObjectiveGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.PlanetGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.StarGenDataSpec;
import com.fs.starfarer.api.impl.campaign.procgen.TerrainGenDataSpec;
import com.fs.starfarer.api.loading.BarEventSpec;
import com.fs.starfarer.api.loading.CampaignPingSpec;
import com.fs.starfarer.api.loading.ContactTagSpec;
import com.fs.starfarer.api.loading.Description;
import com.fs.starfarer.api.loading.PersonMissionSpec;
import com.fs.starfarer.loading.AptitudeSpec;
import com.fs.starfarer.loading.CommoditySpec;
import com.fs.starfarer.loading.FactionSpec;
import com.fs.starfarer.loading.IntelTagSpec;
import com.fs.starfarer.loading.LoadingUtils;
import com.fs.starfarer.loading.MarketConditionSpec;
import com.fs.starfarer.loading.SectorGenPluginLoader;
import com.fs.starfarer.loading.SkillSpec;
import com.fs.starfarer.loading.SpecialItemSpec;
import com.fs.starfarer.loading.SubmarketSpec;
import com.fs.starfarer.loading.specs.AbilitySpec;
import com.fs.starfarer.loading.specs.BattleObjectiveSpec;
import com.fs.starfarer.loading.specs.ChannelSpec;
import com.fs.starfarer.loading.specs.CustomEntitySpec;
import com.fs.starfarer.loading.specs.EventSpec;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullStyle;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.IndustrySpec;
import com.fs.starfarer.loading.specs.MusicTrackSpec;
import com.fs.starfarer.loading.specs.PlanetSpec;
import com.fs.starfarer.loading.specs.ShipEngineSlot;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import com.fs.starfarer.loading.specs.ShipSystemSpec;
import com.fs.starfarer.loading.specs.SoundSet;
import com.fs.starfarer.loading.specs.TerrainSpec;
import com.fs.starfarer.rpg.PersonalityImpl;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;

public final class SpecClassLabels {

    private static final Map<Class<?>, String> KNOWN_LABELS = buildKnownLabels();

    private SpecClassLabels() {
    }

    public static String labelOf(final @Nullable Class<?> specClass) {
        if (specClass == null) {
            return "unknown";
        }
        final String friendly = KNOWN_LABELS.get(specClass);
        if (friendly == null) {
            return specClass.getName();
        }
        final String simpleName = specClass.getSimpleName();
        if (friendly.equals(simpleName)) {
            return friendly;
        }
        return friendly + " (" + specClass.getName() + ")";
    }

    public static void traceCsvRow(final @Nullable JSONObject row, final int rowIndex) {
        if (!LoadingTraceContext.isTrackingActive() || row == null) {
            return;
        }
        final String rowSource = row.optString(LoadingUtils.rowSourceKey, null);
        if (rowSource == null || rowSource.isEmpty()) {
            return;
        }
        LoadingTraceContext.setCurrentRowSource(rowSource + " (entry #" + (rowIndex + 1) + ")");
        final String id = firstNonEmpty(row, "id", "faction", "mission id", "bar event id", "category");
        if (id != null) {
            LoadingTraceContext.setCurrentItem("csvRow: " + id);
        }
    }

    private static @Nullable String firstNonEmpty(final JSONObject row, final String... keys) {
        for (final String key : keys) {
            final String val = row.optString(key, null);
            if (val != null && !val.isEmpty()) {
                return val;
            }
        }
        return null;
    }

    private static Map<Class<?>, String> buildKnownLabels() {
        final Map<Class<?>, String> map = new IdentityHashMap<>(48);
        map.put(FactionSpec.class, "FactionSpec");
        map.put(HullModSpec.class, "HullModSpec");
        map.put(HullVariantSpec.class, "HullVariantSpec");
        map.put(ShipHullSpec.class, "ShipHullSpec");
        map.put(ShipSystemSpec.class, "ShipSystemSpec");
        map.put(CommoditySpec.class, "CommoditySpec");
        map.put(SpecialItemSpec.class, "SpecialItemSpec");
        map.put(IndustrySpec.class, "IndustrySpec");
        map.put(SubmarketSpec.class, "SubmarketSpec");
        map.put(MarketConditionSpec.class, "MarketConditionSpec");
        map.put(SkillSpec.class, "SkillSpec");
        map.put(AptitudeSpec.class, "AptitudeSpec");
        map.put(AbilitySpec.class, "AbilitySpec");
        map.put(EventSpec.class, "EventSpec");
        map.put(TerrainSpec.class, "TerrainSpec");
        map.put(PlanetSpec.class, "PlanetSpec");
        map.put(CustomEntitySpec.class, "CustomEntitySpec");
        map.put(BattleObjectiveSpec.class, "BattleObjectiveSpec");
        map.put(ChannelSpec.class, "ChannelSpec");
        map.put(SoundSet.class, "SoundSet");
        map.put(MusicTrackSpec.class, "MusicTrackSpec");
        map.put(HullStyle.class, "HullStyle");
        map.put(ShipEngineSlot.EngineStyle.class, "EngineStyle");
        map.put(IntelTagSpec.class, "IntelTagSpec");
        map.put(CampaignPingSpec.class, "CampaignPingSpec");
        map.put(ContactTagSpec.class, "ContactTagSpec");
        map.put(Description.class, "Description");
        map.put(PersonalityImpl.class, "PersonalityImpl");
        map.put(SectorGenPluginLoader.class, "SectorGenPluginLoader");
        map.put(PersonMissionSpec.class, "PersonMissionSpec");
        map.put(BarEventSpec.class, "BarEventSpec");
        map.put(StarGenDataSpec.class, "StarGenDataSpec");
        map.put(AgeGenDataSpec.class, "AgeGenDataSpec");
        map.put(ObjectiveGenDataSpec.class, "ObjectiveGenDataSpec");
        map.put(LocationGenDataSpec.class, "LocationGenDataSpec");
        map.put(NameGenData.class, "NameGenData");
        map.put(PlanetGenDataSpec.class, "PlanetGenDataSpec");
        map.put(CategoryGenDataSpec.class, "CategoryGenDataSpec");
        map.put(TerrainGenDataSpec.class, "TerrainGenDataSpec");
        map.put(ConditionGenDataSpec.class, "ConditionGenDataSpec");
        map.put(DropGroupRow.class, "DropGroupRow");
        map.put(SalvageEntityGenDataSpec.class, "SalvageEntityGenDataSpec");
        return map;
    }

}
