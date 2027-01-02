package github.kasuminova.ssoptimizer.api.mod;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 记录启动期扫描到的单个 SSO 模组及其解析结果。
 * 实例不可变，供模组自检与游戏内设置面板展示使用。
 */
public record SsoModRecord(
        SsoModMetadata metadata,
        SsoModState state,
        String detail,
        @Nullable Path sourcePath,
        List<String> mixins,
        List<String> modMixins
) {

    public SsoModRecord {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(state, "state");
        detail = detail == null ? "" : detail;
        mixins = mixins == null ? List.of() : List.copyOf(mixins);
        modMixins = modMixins == null ? List.of() : List.copyOf(modMixins);
    }

    /**
     * 返回该模组是否在当前进程处于激活状态。
     */
    public boolean isActive() {
        return state == SsoModState.ACTIVE;
    }

}
