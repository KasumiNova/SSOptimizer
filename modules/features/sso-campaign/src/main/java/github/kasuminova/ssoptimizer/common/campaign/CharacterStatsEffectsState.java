package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.campaign.CharacterStats;
import org.jspecify.annotations.Nullable;

public final class CharacterStatsEffectsState {

    public static final CharacterStats.SkillEffectEntry[] EMPTY_ENTRIES = new CharacterStats.SkillEffectEntry[0];

    // 绑定宿主实例，防止 CharacterStats 浅拷贝后与原实例共享技能缓存。
    public final Object owner;

    public int  cachedSkillsSize = -1;
    public long cachedSkillsSignature;

    public CharacterStats.SkillEffectEntry @Nullable [] @Nullable [] effectCaches;

    public CharacterStatsEffectsState(final Object owner) {
        this.owner = owner;
    }

}
