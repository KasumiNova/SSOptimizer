package github.kasuminova.ssoptimizer.mapping;

/** ASM 与 Mixin 共用的游戏及外部运行时成员名常量。 */
public final class GameMemberNames {
    public static final class ResourceLoader {
        public static final String OPEN_STREAM = "openStream";
    }

    public static final class SoundManager {
        public static final String LOAD_OBJECT_FAMILY_FROM_STREAM = "loadObjectFamilyFromStream";
        public static final String LOAD_O00000_FAMILY_FROM_STREAM = "loadO00000FamilyFromStream";
        public static final String LOAD_O_ACCENT_FAMILY_FROM_STREAM = "loadOAccentFamilyFromStream";
    }

    private GameMemberNames() {
    }
}
