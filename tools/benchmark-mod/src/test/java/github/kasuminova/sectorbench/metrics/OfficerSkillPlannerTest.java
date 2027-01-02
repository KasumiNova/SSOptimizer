package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.metrics.OfficerSkillPlanner.CaptainPlan;
import github.kasuminova.sectorbench.metrics.OfficerSkillPlanner.ShipTraitProfile;
import github.kasuminova.sectorbench.metrics.OfficerSkillPlanner.SkillGrant;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfficerSkillPlannerTest {

    @Test
    void scalesHumanOfficerUpTo14WithHalfEliteAndAggressivePersonality() {
        ShipTraitProfile paragon = new ShipTraitProfile(
                false, true, false, true, true, false, false, 0, 16, 4, 4);

        CaptainPlan top = OfficerSkillPlanner.plan(paragon, 60, 60);
        assertFalse(top.aiCore());
        assertNull(top.aiCoreId());
        assertEquals(14, top.level());
        assertEquals(14, top.skills().size());
        assertEquals(OfficerSkillPlanner.PERSONALITY_RECKLESS, top.personalityId());
        long topEliteCount = top.skills().stream().filter(SkillGrant::isElite).count();
        assertEquals(7, topEliteCount);

        Set<String> topEliteIds = top.skills().stream()
                .filter(SkillGrant::isElite)
                .map(SkillGrant::skillId)
                .collect(Collectors.toSet());
        assertTrue(topEliteIds.contains(OfficerSkillPlanner.SKILL_ENERGY_WEAPON_MASTERY));
        assertTrue(topEliteIds.contains(OfficerSkillPlanner.SKILL_FIELD_MODULATION));
        assertFalse(topEliteIds.contains(OfficerSkillPlanner.SKILL_BALLISTIC_MASTERY));

        CaptainPlan mid = OfficerSkillPlanner.plan(paragon, 30, 60);
        assertEquals(7, mid.level());
        assertEquals(7, mid.skills().size());
        assertEquals(3, mid.skills().stream().filter(SkillGrant::isElite).count());
    }

    @Test
    void scalesAiCoreUpTo12WithAllEliteAndRecklessPersonality() {
        ShipTraitProfile radiant = new ShipTraitProfile(
                true, true, false, true, true, false, false, 0, 20, 0, 4);

        CaptainPlan maxCore = OfficerSkillPlanner.plan(radiant, 60, 60);
        assertTrue(maxCore.aiCore());
        assertEquals(12, maxCore.level());
        assertEquals(12, maxCore.skills().size());
        assertEquals(OfficerSkillPlanner.PERSONALITY_RECKLESS, maxCore.personalityId());
        assertEquals(OfficerSkillPlanner.CORE_ALPHA, maxCore.aiCoreId());
        assertTrue(maxCore.skills().stream().allMatch(SkillGrant::isElite));

        CaptainPlan smallCore = OfficerSkillPlanner.plan(radiant, 10, 60);
        assertEquals(2, smallCore.level());
        assertEquals(2, smallCore.skills().size());
        assertEquals(OfficerSkillPlanner.CORE_GAMMA, smallCore.aiCoreId());
        assertTrue(smallCore.skills().stream().allMatch(SkillGrant::isElite));
    }

    @Test
    void selectsTraitMatchedSkillsDeterministically() {
        ShipTraitProfile ballisticArmor = new ShipTraitProfile(
                false, false, false, true, true, false, false, 14, 0, 2, 2);
        CaptainPlan planA = OfficerSkillPlanner.plan(ballisticArmor, 40, 60);
        CaptainPlan planB = OfficerSkillPlanner.plan(ballisticArmor, 40, 60);
        assertEquals(planA, planB);

        Set<String> eliteIds = planA.skills().stream()
                .filter(SkillGrant::isElite)
                .map(SkillGrant::skillId)
                .collect(Collectors.toSet());
        assertTrue(eliteIds.contains(OfficerSkillPlanner.SKILL_BALLISTIC_MASTERY));
        assertTrue(eliteIds.contains(OfficerSkillPlanner.SKILL_IMPACT_MITIGATION));
        assertFalse(eliteIds.contains(OfficerSkillPlanner.SKILL_FIELD_MODULATION));
    }

}
