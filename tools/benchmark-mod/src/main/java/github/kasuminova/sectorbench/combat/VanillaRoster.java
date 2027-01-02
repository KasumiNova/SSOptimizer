package github.kasuminova.sectorbench.combat;

import java.util.List;

public final class VanillaRoster {

    private static final RosterPools POOLS = new RosterPools(
            List.of(
                    "onslaught_Standard",
                    "astral_Attack",
                    "paragon_Elite",
                    "legion_Strike",
                    "conquest_Standard",
                    "radiant_Strike",
                    "odyssey_Balanced",
                    "onslaught_Elite",
                    "astral_Strike",
                    "legion_Assault",
                    "paragon_Escort",
                    "conquest_Elite",
                    "onslaught_Outdated",
                    "astral_Elite",
                    "legion_Escort"
            ),
            List.of(
                    "eagle_Balanced",
                    "heron_Attack",
                    "gryphon_Standard",
                    "dominator_Assault",
                    "mora_Strike",
                    "aurora_Balanced",
                    "champion_Elite",
                    "brilliant_Standard",
                    "falcon_Attack",
                    "apogee_Balanced",
                    "doom_Strike",
                    "dominator_Support",
                    "heron_Strike",
                    "gryphon_FS",
                    "eagle_Assault",
                    "mora_Support",
                    "aurora_Assault",
                    "champion_Escort",
                    "falcon_CS",
                    "mora_Assault"
            ),
            List.of(
                    "hammerhead_Balanced",
                    "sunder_Assault",
                    "drover_Strike",
                    "enforcer_Assault",
                    "medusa_Attack",
                    "fulgent_Assault",
                    "shrike_Attack",
                    "harbinger_Strike",
                    "manticore_Balanced",
                    "condor_Strike",
                    "hammerhead_Elite",
                    "sunder_CS",
                    "medusa_PD",
                    "drover_Support",
                    "enforcer_Balanced",
                    "shrike_Support",
                    "enforcer_Elite",
                    "hammerhead_DEM",
                    "condor_Support"
            ),
            List.of(
                    "tempest_Attack",
                    "wolf_Assault",
                    "omen_PD",
                    "lasher_Assault",
                    "brawler_Assault",
                    "glimmer_Assault",
                    "scarab_Experimental",
                    "afflictor_Strike",
                    "monitor_Escort",
                    "centurion_Assault",
                    "vigilance_Standard",
                    "shade_Assault",
                    "hyperion_Attack",
                    "wolf_CS",
                    "lasher_CS",
                    "brawler_tritachyon_Standard",
                    "vigilance_FS",
                    "wolf_Strike",
                    "hyperion_Strike",
                    "hound_Standard",
                    "cerberus_Standard"
            )
    );

    private VanillaRoster() {
    }

    public static RosterPools pools() {
        return POOLS;
    }

}
