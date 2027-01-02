package github.kasuminova.ssoptimizer.api.mod;

import java.util.List;
import java.util.Objects;

/**
 * 描述单个 SSO 模组的声明元数据。
 * 实例不可变，可安全在任意线程读取。
 */
public record SsoModMetadata(
        String id,
        String name,
        String version,
        String description,
        List<String> authors,
        int apiVersion
) {

    public SsoModMetadata {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(version, "version");
        description = description == null ? "" : description;
        authors = authors == null ? List.of() : List.copyOf(authors);
    }

}
