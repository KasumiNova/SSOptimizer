package github.kasuminova.sectorbench.metrics;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class OfficerSkillPlanner {

    public static final int MAX_HUMAN_LEVEL   = 14;
    public static final int MAX_AI_CORE_LEVEL = 12;

    public static final String PERSONALITY_AGGRESSIVE = "aggressive";
    public static final String PERSONALITY_RECKLESS   = "reckless";

    public static final String CORE_ALPHA = "alpha_core";
    public static final String CORE_BETA  = "beta_core";
    public static final String CORE_GAMMA = "gamma_core";

    public static final String SKILL_HELMSMANSHIP           = "helmsmanship";
    public static final String SKILL_COMBAT_ENDURANCE       = "combat_endurance";
    public static final String SKILL_IMPACT_MITIGATION      = "impact_mitigation";
    public static final String SKILL_DAMAGE_CONTROL         = "damage_control";
    public static final String SKILL_FIELD_MODULATION       = "field_modulation";
    public static final String SKILL_POINT_DEFENSE          = "point_defense";
    public static final String SKILL_TARGET_ANALYSIS        = "target_analysis";
    public static final String SKILL_BALLISTIC_MASTERY      = "ballistic_mastery";
    public static final String SKILL_SYSTEMS_EXPERTISE      = "systems_expertise";
    public static final String SKILL_MISSILE_SPECIALIZATION = "missile_specialization";
    public static final String SKILL_GUNNERY_IMPLANTS       = "gunnery_implants";
    public static final String SKILL_ENERGY_WEAPON_MASTERY  = "energy_weapon_mastery";
    public static final String SKILL_ORDNANCE_EXPERTISE     = "ordnance_expert";
    public static final String SKILL_POLARIZED_ARMOR        = "polarized_armor";

    private static final String[] ALL_COMBAT_SKILLS = {
            SKILL_TARGET_ANALYSIS,
            SKILL_HELMSMANSHIP,
            SKILL_COMBAT_ENDURANCE,
            SKILL_FIELD_MODULATION,
            SKILL_ORDNANCE_EXPERTISE,
            SKILL_GUNNERY_IMPLANTS,
            SKILL_SYSTEMS_EXPERTISE,
            SKILL_BALLISTIC_MASTERY,
            SKILL_ENERGY_WEAPON_MASTERY,
            SKILL_MISSILE_SPECIALIZATION,
            SKILL_IMPACT_MITIGATION,
            SKILL_DAMAGE_CONTROL,
            SKILL_POLARIZED_ARMOR,
            SKILL_POINT_DEFENSE
    };

    public record ShipTraitProfile(
            boolean automated,
            boolean hasShield,
            boolean phaseShip,
            boolean hasSystem,
            boolean highArmor,
            boolean carrier,
            boolean smallAgile,
            int ballisticWeight,
            int energyWeight,
            int missileWeight,
            int pdWeight
    ) {
    }

    public record SkillGrant(String skillId, int level) {

        public boolean isElite() {
            return level >= 2;
        }

    }

    public record CaptainPlan(
            boolean aiCore,
            int level,
            String personalityId,
            @Nullable String aiCoreId,
            List<SkillGrant> skills
    ) {
    }

    private record ScoredSkill(String skillId, double score, int tieOrder) {
    }

    private OfficerSkillPlanner() {
    }

    public static CaptainPlan plan(ShipTraitProfile traits, int shipDp, int maxDpInBucket) {
        double ratio = computeDpRatio(shipDp, maxDpInBucket);
        boolean isAi = traits.automated();
        int maxLevel = isAi ? MAX_AI_CORE_LEVEL : MAX_HUMAN_LEVEL;
        int level = Math.max(1, Math.min(maxLevel, (int) Math.round(ratio * maxLevel)));

        List<ScoredSkill> ranked = rankSkills(traits);
        int skillCount = Math.min(level, ranked.size());
        int eliteCount = isAi ? skillCount : (skillCount / 2);

        List<SkillGrant> grants = new ArrayList<>(skillCount);
        for (int i = 0; i < skillCount; i++) {
            int skillLevel = i < eliteCount ? 2 : 1;
            grants.add(new SkillGrant(ranked.get(i).skillId(), skillLevel));
        }

        String personality = PERSONALITY_RECKLESS;
        String coreId = isAi ? resolveAiCoreId(level) : null;
        return new CaptainPlan(isAi, level, personality, coreId, List.copyOf(grants));
    }

    static double computeDpRatio(int shipDp, int maxDpInBucket) {
        if (maxDpInBucket <= 0) {
            return 1.0;
        }
        double raw = Math.max(1, shipDp) / (double) maxDpInBucket;
        return Math.max(0.0, Math.min(1.0, raw));
    }

    private static String resolveAiCoreId(int level) {
        if (level >= 8) {
            return CORE_ALPHA;
        }
        if (level >= 5) {
            return CORE_BETA;
        }
        return CORE_GAMMA;
    }

    private static List<ScoredSkill> rankSkills(ShipTraitProfile t) {
        int gunWeight = t.ballisticWeight() + t.energyWeight();
        int totalWeaponWeight = gunWeight + t.missileWeight();
        List<ScoredSkill> scored = new ArrayList<>(ALL_COMBAT_SKILLS.length);

        for (int i = 0; i < ALL_COMBAT_SKILLS.length; i++) {
            String id = ALL_COMBAT_SKILLS[i];
            double score = scoreSkill(id, t, gunWeight, totalWeaponWeight);
            scored.add(new ScoredSkill(id, score, i));
        }

        scored.sort(Comparator.comparingDouble(ScoredSkill::score).reversed()
                .thenComparingInt(ScoredSkill::tieOrder));
        return scored;
    }

    private static double scoreSkill(String skillId, ShipTraitProfile t, int gunWeight, int totalWeaponWeight) {
        return switch (skillId) {
            case SKILL_BALLISTIC_MASTERY -> t.ballisticWeight() > 0
                    ? 60.0 + Math.min(45.0, t.ballisticWeight() * 5.0)
                    : 1.0;
            case SKILL_ENERGY_WEAPON_MASTERY -> t.energyWeight() > 0
                    ? 60.0 + Math.min(45.0, t.energyWeight() * 5.0)
                    : 1.0;
            case SKILL_MISSILE_SPECIALIZATION -> t.missileWeight() > 0
                    ? 55.0 + Math.min(48.0, t.missileWeight() * 6.0)
                    : 1.0;
            case SKILL_FIELD_MODULATION -> {
                if (t.phaseShip()) {
                    yield 96.0;
                }
                if (t.hasShield()) {
                    yield 88.0 + (t.highArmor() ? -4.0 : 4.0);
                }
                yield 0.5;
            }
            case SKILL_SYSTEMS_EXPERTISE -> {
                if (!t.hasSystem()) {
                    yield 2.0;
                }
                yield 70.0 + (t.phaseShip() ? 22.0 : 0.0) + (t.carrier() ? 10.0 : 0.0) + (t.smallAgile() ? 8.0 : 0.0);
            }
            case SKILL_TARGET_ANALYSIS -> 74.0 + Math.min(20.0, totalWeaponWeight * 1.5);
            case SKILL_HELMSMANSHIP -> 68.0 + (t.smallAgile() ? 24.0 : 0.0) + (t.phaseShip() ? 12.0 : 0.0);
            case SKILL_ORDNANCE_EXPERTISE -> gunWeight > 0
                    ? 66.0 + Math.min(24.0, gunWeight * 2.2)
                    : 20.0;
            case SKILL_GUNNERY_IMPLANTS -> gunWeight > 0
                    ? 62.0 + Math.min(20.0, gunWeight * 1.8)
                    : 18.0;
            case SKILL_COMBAT_ENDURANCE -> 72.0 + (t.smallAgile() ? 6.0 : 4.0);
            case SKILL_IMPACT_MITIGATION -> (t.highArmor() ? 84.0 : 50.0) + (!t.hasShield() && !t.phaseShip() ? 18.0 : 0.0);
            case SKILL_DAMAGE_CONTROL -> (t.highArmor() ? 76.0 : 46.0) + (!t.hasShield() && !t.phaseShip() ? 16.0 : 0.0);
            case SKILL_POLARIZED_ARMOR -> (t.highArmor() ? 70.0 : 40.0) + (!t.hasShield() && !t.phaseShip() ? 10.0 : 0.0);
            case SKILL_POINT_DEFENSE -> t.pdWeight() > 0
                    ? 48.0 + Math.min(34.0, t.pdWeight() * 5.0) + (t.carrier() ? 12.0 : 0.0)
                    : (t.carrier() ? 45.0 : 12.0);
            default -> 0.0;
        };
    }

}
