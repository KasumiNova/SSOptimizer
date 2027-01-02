package github.kasuminova.ssoptimizer.common.campaign;

public interface MemoryHostilityFlagsBridge {

    int FLAG_MAKE_NON_HOSTILE_PREFIX     = 1;
    int FLAG_MAKE_HOSTILE_PREFIX         = 2;
    int FLAG_MAKE_HOSTILE_TO_ALL_TRADERS = 4;
    int FLAG_ALL                         = FLAG_MAKE_NON_HOSTILE_PREFIX
            | FLAG_MAKE_HOSTILE_PREFIX
            | FLAG_MAKE_HOSTILE_TO_ALL_TRADERS;

    int ssoptimizer$getCfaiHostilityFlags();

}
