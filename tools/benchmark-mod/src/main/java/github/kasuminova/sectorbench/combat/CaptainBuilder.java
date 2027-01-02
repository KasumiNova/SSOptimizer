package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.impl.campaign.ids.HullMods;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import github.kasuminova.sectorbench.metrics.OfficerSkillPlanner;
import github.kasuminova.sectorbench.metrics.OfficerSkillPlanner.CaptainPlan;
import github.kasuminova.sectorbench.metrics.OfficerSkillPlanner.ShipTraitProfile;
import github.kasuminova.sectorbench.metrics.OfficerSkillPlanner.SkillGrant;
import org.apache.log4j.Logger;

import java.io.IOException;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class CaptainBuilder {

    private static final Logger LOG = Global.getLogger(CaptainBuilder.class);

    private static final String PORTRAIT_ALPHA_CORE = "graphics/portraits/portrait_ai2b.png";
    private static final String PORTRAIT_BETA_CORE  = "graphics/portraits/portrait_ai3b.png";
    private static final String PORTRAIT_GAMMA_CORE = "graphics/portraits/portrait_ai1b.png";

    private static final String[] HUMAN_PORTRAITS = {
            "graphics/portraits/portrait12.png",
            "graphics/portraits/portrait13.png",
            "graphics/portraits/portrait14.png",
            "graphics/portraits/portrait15.png",
            "graphics/portraits/portrait16.png",
            "graphics/portraits/portrait17.png",
            "graphics/portraits/portrait18.png",
            "graphics/portraits/portrait20.png",
            "graphics/portraits/portrait21.png",
            "graphics/portraits/portrait22.png",
            "graphics/portraits/portrait23.png",
            "graphics/portraits/portrait24.png",
            "graphics/portraits/portrait25.png",
            "graphics/portraits/portrait26.png",
            "graphics/portraits/portrait27.png",
            "graphics/portraits/portrait28.png",
            "graphics/portraits/portrait29.png",
            "graphics/portraits/portrait30.png",
            "graphics/portraits/portrait31.png",
            "graphics/portraits/portrait32.png",
            "graphics/portraits/portrait33.png",
            "graphics/portraits/portrait34.png",
            "graphics/portraits/portrait35.png",
            "graphics/portraits/portrait36.png",
            "graphics/portraits/portrait38.png",
            "graphics/portraits/portrait39.png",
            "graphics/portraits/portrait40.png",
            "graphics/portraits/portrait41.png",
            "graphics/portraits/portrait42.png",
            "graphics/portraits/portrait43.png",
            "graphics/portraits/portrait44.png",
            "graphics/portraits/portrait45.png",
            "graphics/portraits/portrait46.png",
            "graphics/portraits/portrait47.png",
            "graphics/portraits/portrait48.png"
    };

    private final Map<String, CaptainPlan> planCache = new HashMap<>();

    private final Set<String> loadedPortraits = new HashSet<>();

    public PersonAPI createCaptain(String variantId, int shipDp, int maxDpInBucket) {
        CaptainPlan plan = planFor(variantId, shipDp, maxDpInBucket);
        PersonAPI person = Global.getFactory().createPerson();
        person.setPersonality(plan.personalityId());
        person.setRankId(Ranks.SPACE_LIEUTENANT);
        person.setPostId(Ranks.POST_OFFICER);

        String portraitPath;
        String aiCoreId = plan.aiCoreId();
        if (plan.aiCore() && aiCoreId != null) {
            person.setAICoreId(aiCoreId);
            portraitPath = resolveCorePortrait(aiCoreId);
            person.setName(new FullName(resolveCoreDisplayName(aiCoreId) + " Lv." + plan.level(), "", FullName.Gender.ANY));
        } else {
            portraitPath = resolveHumanPortrait(variantId);
            person.setName(new FullName("SB 军官", "Lv." + plan.level(), FullName.Gender.ANY));
        }

        ensurePortraitLoaded(portraitPath);
        person.setPortraitSprite(portraitPath);

        MutableCharacterStatsAPI stats = person.getStats();
        stats.setSkipRefresh(true);
        stats.setLevel(plan.level());
        for (SkillGrant grant : plan.skills()) {
            stats.setSkillLevel(grant.skillId(), grant.level());
        }
        stats.setSkipRefresh(false);
        return person;
    }

    private void ensurePortraitLoaded(String portraitPath) {
        if (portraitPath == null || !loadedPortraits.add(portraitPath)) {
            return;
        }
        try {
            Global.getSettings().loadTexture(portraitPath);
        } catch (IOException e) {
            LOG.warn("加载军官头像纹理失败: " + portraitPath, e);
        }
    }

    private static String resolveCorePortrait(String aiCoreId) {
        if (OfficerSkillPlanner.CORE_ALPHA.equals(aiCoreId)) {
            return PORTRAIT_ALPHA_CORE;
        }
        if (OfficerSkillPlanner.CORE_BETA.equals(aiCoreId)) {
            return PORTRAIT_BETA_CORE;
        }
        return PORTRAIT_GAMMA_CORE;
    }

    private static String resolveCoreDisplayName(String aiCoreId) {
        if (OfficerSkillPlanner.CORE_ALPHA.equals(aiCoreId)) {
            return "Alpha 核心";
        }
        if (OfficerSkillPlanner.CORE_BETA.equals(aiCoreId)) {
            return "Beta 核心";
        }
        return "Gamma 核心";
    }

    private static String resolveHumanPortrait(String variantId) {
        int idx = Math.floorMod(variantId != null ? variantId.hashCode() : 0, HUMAN_PORTRAITS.length);
        return HUMAN_PORTRAITS[idx];
    }

    private CaptainPlan planFor(String variantId, int shipDp, int maxDpInBucket) {
        String cacheKey = variantId + "#" + shipDp + "/" + maxDpInBucket;
        CaptainPlan cached = planCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        ShipTraitProfile traits = extractTraits(variantId);
        CaptainPlan built = OfficerSkillPlanner.plan(traits, shipDp, maxDpInBucket);
        planCache.put(cacheKey, built);
        return built;
    }

    private static ShipTraitProfile extractTraits(String variantId) {
        ShipVariantAPI variant;
        try {
            variant = Global.getSettings().getVariant(variantId);
        } catch (RuntimeException e) {
            LOG.warn("读取变体属性以配置军官技能失败: " + variantId, e);
            return new ShipTraitProfile(false, true, false, true, false, false, false, 2, 2, 0, 1);
        }
        if (variant == null || variant.getHullSpec() == null) {
            return new ShipTraitProfile(false, true, false, true, false, false, false, 2, 2, 0, 1);
        }

        ShipHullSpecAPI hull = variant.getHullSpec();
        EnumSet<ShipHullSpecAPI.ShipTypeHints> hints = hull.getHints();

        boolean automated = variant.hasHullMod(HullMods.AUTOMATED)
                || hull.hasTag(Tags.AUTOMATED)
                || variant.hasTag(Tags.AUTOMATED)
                || hull.hasTag("automated")
                || variant.hasTag("automated");

        ShieldAPI.ShieldType shieldType = hull.getShieldType();
        boolean phaseShip = shieldType == ShieldAPI.ShieldType.PHASE
                || (hints != null && hints.contains(ShipHullSpecAPI.ShipTypeHints.PHASE));
        boolean hasShield = shieldType == ShieldAPI.ShieldType.FRONT
                || shieldType == ShieldAPI.ShieldType.OMNI;
        boolean hasSystem = hull.getShipSystemId() != null && !hull.getShipSystemId().isBlank();
        boolean highArmor = hull.getArmorRating() >= 900f
                || (!hasShield && !phaseShip && hull.getArmorRating() >= 500f);
        boolean carrier = hull.getFighterBays() > 0
                || (hints != null && hints.contains(ShipHullSpecAPI.ShipTypeHints.CARRIER));
        ShipAPI.HullSize size = hull.getHullSize();
        boolean smallAgile = size == ShipAPI.HullSize.FRIGATE || size == ShipAPI.HullSize.DESTROYER;

        int ballistic = 0;
        int energy = 0;
        int missile = 0;
        int pd = 0;

        for (String slotId : variant.getFittedWeaponSlots()) {
            WeaponSpecAPI spec = variant.getWeaponSpec(slotId);
            if (spec == null) {
                continue;
            }
            int sizeWeight = switch (spec.getSize()) {
                case LARGE -> 4;
                case MEDIUM -> 2;
                case SMALL -> 1;
            };
            WeaponAPI.WeaponType type = spec.getType();
            if (type == WeaponAPI.WeaponType.BALLISTIC) {
                ballistic += sizeWeight;
            } else if (type == WeaponAPI.WeaponType.ENERGY) {
                energy += sizeWeight;
            } else if (type == WeaponAPI.WeaponType.MISSILE) {
                missile += sizeWeight;
            } else if (type == WeaponAPI.WeaponType.HYBRID) {
                ballistic += Math.max(1, sizeWeight / 2);
                energy += Math.max(1, sizeWeight / 2);
            } else if (type == WeaponAPI.WeaponType.SYNERGY) {
                energy += Math.max(1, sizeWeight / 2);
                missile += Math.max(1, sizeWeight / 2);
            } else if (type == WeaponAPI.WeaponType.COMPOSITE) {
                ballistic += Math.max(1, sizeWeight / 2);
                missile += Math.max(1, sizeWeight / 2);
            }

            EnumSet<WeaponAPI.AIHints> aiHints = spec.getAIHints();
            if (aiHints != null && (aiHints.contains(WeaponAPI.AIHints.PD)
                    || aiHints.contains(WeaponAPI.AIHints.PD_ONLY)
                    || aiHints.contains(WeaponAPI.AIHints.PD_ALSO))) {
                pd += sizeWeight;
            }
        }

        return new ShipTraitProfile(
                automated,
                hasShield,
                phaseShip,
                hasSystem,
                highArmor,
                carrier,
                smallAgile,
                ballistic,
                energy,
                missile,
                pd);
    }

}
