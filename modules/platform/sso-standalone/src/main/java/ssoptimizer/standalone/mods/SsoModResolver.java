package ssoptimizer.standalone.mods;

import github.kasuminova.ssoptimizer.util.mod.ModVersion;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class SsoModResolver {

    // sso-audit:ignore-field-alignment
    public static final String STATE_ACTIVE                      = "ACTIVE";
    public static final String STATE_DISABLED_BY_USER            = "DISABLED_BY_USER";
    public static final String STATE_INACTIVE_MISSING_GAME_MOD   = "INACTIVE_MISSING_GAME_MOD";
    public static final String STATE_INACTIVE_VERSION_MISMATCH   = "INACTIVE_VERSION_MISMATCH";
    public static final String STATE_INACTIVE_MISSING_SSO_MOD    = "INACTIVE_MISSING_SSO_MOD";
    public static final String STATE_INACTIVE_CONFLICT           = "INACTIVE_CONFLICT";
    public static final String STATE_INACTIVE_NAMESPACE_MISMATCH = "INACTIVE_NAMESPACE_MISMATCH";
    public static final String STATE_INVALID_MANIFEST            = "INVALID_MANIFEST";

    public record Environment(
            String ssoVersion,
            int apiVersion,
            String gameProfile,
            String namespace,
            Map<String, String> enabledGameMods,
            Set<String> disabledSsoModIds
    ) {

        public Environment {
            ssoVersion = ssoVersion == null ? "" : ssoVersion.trim();
            gameProfile = gameProfile == null ? "" : gameProfile.trim();
            namespace = namespace == null ? "" : namespace.trim();
            enabledGameMods = enabledGameMods == null ? Map.of() : Map.copyOf(enabledGameMods);
            disabledSsoModIds = disabledSsoModIds == null ? Set.of() : Set.copyOf(disabledSsoModIds);
        }

    }

    public record ResolvedMod(
            String id,
            String name,
            String version,
            String description,
            List<String> authors,
            int apiVersion,
            String state,
            String detail,
            Path sourcePath,
            List<Path> jarPaths,
            String targetNamespace,
            String entrypoint,
            List<String> mixins,
            List<String> modMixins,
            List<String> transformerExclusions,
            List<String> requiredSsoModIds
    ) {

        public boolean isActive() {
            return STATE_ACTIVE.equals(state);
        }

    }

    public record Resolution(List<ResolvedMod> activeInOrder, List<ResolvedMod> allRecords) {
    }

    private SsoModResolver() {
    }

    public static Resolution resolve(final List<SsoModCatalog.DiscoveredMod> discovered, final Environment env) {
        Objects.requireNonNull(discovered, "discovered");
        Objects.requireNonNull(env, "env");
        if (discovered.isEmpty()) {
            return new Resolution(List.of(), List.of());
        }

        final List<ResolvedMod> rejected = new ArrayList<>();
        final Map<String, SsoModCatalog.DiscoveredMod> uniqueById = new LinkedHashMap<>();

        for (final SsoModCatalog.DiscoveredMod item : discovered) {
            final SsoModManifest manifest = item.manifest();
            if (!item.isValid() || manifest == null) {
                final String fallbackId = item.sourcePath().getFileName().toString();
                final String invalidReason = item.invalidReason();
                rejected.add(new ResolvedMod(
                        fallbackId,
                        fallbackId,
                        "",
                        "",
                        List.of(),
                        0,
                        STATE_INVALID_MANIFEST,
                        invalidReason == null ? "清单无效" : invalidReason,
                        item.sourcePath(),
                        List.of(),
                        SsoModManifest.NAMESPACE_ANY,
                        "",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of()
                ));
                continue;
            }
            final SsoModCatalog.DiscoveredMod existing = uniqueById.get(manifest.id());
            if (existing == null) {
                uniqueById.put(manifest.id(), item);
            } else if (compareModVersion(item, existing) > 0) {
                uniqueById.put(manifest.id(), item);
                rejected.add(toRecord(existing, STATE_INACTIVE_CONFLICT,
                        "与已发现的同 ID 更高版本模组重复，保留: " + item.sourcePath().getFileName()
                                + " (" + manifest.version() + ")"));
            } else {
                rejected.add(toRecord(item, STATE_INACTIVE_CONFLICT,
                        "与已发现的同 ID 模组重复，保留: " + existing.sourcePath().getFileName()
                                + " (" + requireManifest(existing).version() + ")"));
            }
        }

        final Map<String, SsoModCatalog.DiscoveredMod> candidates = new LinkedHashMap<>();
        for (final SsoModCatalog.DiscoveredMod item : uniqueById.values()) {
            final SsoModManifest m = requireManifest(item);
            if (env.disabledSsoModIds().contains(m.id())) {
                rejected.add(toRecord(item, STATE_DISABLED_BY_USER, "已由用户手动禁用"));
                continue;
            }
            if (m.apiVersion() != env.apiVersion()) {
                rejected.add(toRecord(item, STATE_INACTIVE_VERSION_MISMATCH,
                        "要求 SSO API v" + m.apiVersion() + "，当前宿主为 v" + env.apiVersion()));
                continue;
            }
            if (!m.ssoVersionRange().isEmpty() && !ModVersion.matchesRange(env.ssoVersion(), m.ssoVersionRange())) {
                rejected.add(toRecord(item, STATE_INACTIVE_VERSION_MISMATCH,
                        "要求 SSOptimizer " + m.ssoVersionRange() + "，当前版本 " + env.ssoVersion()));
                continue;
            }
            if (!m.gameVersions().isEmpty() && !matchesGameProfile(env.gameProfile(), m.gameVersions())) {
                rejected.add(toRecord(item, STATE_INACTIVE_VERSION_MISMATCH,
                        "仅支持游戏版本 " + m.gameVersions() + "，当前为 " + env.gameProfile()));
                continue;
            }
            if (!SsoModManifest.NAMESPACE_ANY.equals(m.targetNamespace())
                    && !m.targetNamespace().equalsIgnoreCase(env.namespace())) {
                rejected.add(toRecord(item, STATE_INACTIVE_NAMESPACE_MISMATCH,
                        "要求命名空间 " + m.targetNamespace() + "，当前运行模式为 " + env.namespace()));
                continue;
            }
            final String missingGameReason = checkGameModRequirements(m.requiresGameMods(), env.enabledGameMods());
            if (missingGameReason != null) {
                rejected.add(toRecord(item, STATE_INACTIVE_MISSING_GAME_MOD, missingGameReason));
                continue;
            }
            final String gameConflict = checkGameModConflicts(m.conflicts(), env.enabledGameMods());
            if (gameConflict != null) {
                rejected.add(toRecord(item, STATE_INACTIVE_CONFLICT, gameConflict));
                continue;
            }
            candidates.put(m.id(), item);
        }

        final Map<String, SsoModCatalog.DiscoveredMod> depReady = new LinkedHashMap<>(candidates);
        pruneUnsatisfiedSsoDependencies(depReady, rejected);
        pruneDependencyCycles(depReady, rejected);

        final Map<String, SsoModCatalog.DiscoveredMod> conflictFree = new LinkedHashMap<>();
        for (final SsoModCatalog.DiscoveredMod item : depReady.values()) {
            final SsoModManifest m = requireManifest(item);
            String conflictPeer = null;
            for (final SsoModCatalog.DiscoveredMod kept : conflictFree.values()) {
                final SsoModManifest keptManifest = requireManifest(kept);
                final String keptId = keptManifest.id();
                if (m.conflicts().contains(keptId) || keptManifest.conflicts().contains(m.id())) {
                    conflictPeer = keptId;
                    break;
                }
            }
            if (conflictPeer != null) {
                rejected.add(toRecord(item, STATE_INACTIVE_CONFLICT, "与 SSO 模组冲突: " + conflictPeer));
            } else {
                conflictFree.put(m.id(), item);
            }
        }

        // 冲突淘汰可能导致依赖被淘汰模组的下游失效，需再次过滤依赖。
        pruneUnsatisfiedSsoDependencies(conflictFree, rejected);
        final List<ResolvedMod> activeOrdered = topologicalSort(conflictFree, rejected);

        final List<ResolvedMod> all = new ArrayList<>(activeOrdered.size() + rejected.size());
        all.addAll(activeOrdered);
        rejected.sort(Comparator.comparing(ResolvedMod::id));
        all.addAll(rejected);
        return new Resolution(List.copyOf(activeOrdered), List.copyOf(all));
    }

    private static void pruneUnsatisfiedSsoDependencies(final Map<String, SsoModCatalog.DiscoveredMod> surviving,
                                                        final List<ResolvedMod> rejected) {
        boolean removedAny;
        do {
            removedAny = false;
            final List<String> toDrop = new ArrayList<>();
            final Map<String, String> dropReasons = new LinkedHashMap<>();
            for (final SsoModCatalog.DiscoveredMod item : surviving.values()) {
                final SsoModManifest manifest = requireManifest(item);
                final String depError = checkSsoModRequirements(manifest.requiresSsoMods(), surviving);
                if (depError != null) {
                    toDrop.add(manifest.id());
                    dropReasons.put(manifest.id(), depError);
                }
            }
            for (final String id : toDrop) {
                final SsoModCatalog.DiscoveredMod dropped = surviving.remove(id);
                if (dropped != null) {
                    rejected.add(toRecord(dropped, STATE_INACTIVE_MISSING_SSO_MOD,
                            dropReasons.getOrDefault(id, "缺少前置 SSO 模组")));
                    removedAny = true;
                }
            }
        } while (removedAny);
    }

    private static void pruneDependencyCycles(final Map<String, SsoModCatalog.DiscoveredMod> surviving,
                                              final List<ResolvedMod> rejected) {
        final List<ResolvedMod> cycleRejected = new ArrayList<>();
        final List<ResolvedMod> acyclic = topologicalSort(surviving, cycleRejected);
        if (cycleRejected.isEmpty()) {
            return;
        }
        for (final ResolvedMod dropped : cycleRejected) {
            surviving.remove(dropped.id());
            rejected.add(dropped);
        }
        // 只保留在拓扑排序中成功出队的无环集合
        if (acyclic.size() < surviving.size()) {
            pruneUnsatisfiedSsoDependencies(surviving, rejected);
        }
    }

    private static List<ResolvedMod> topologicalSort(final Map<String, SsoModCatalog.DiscoveredMod> surviving,
                                                     final List<ResolvedMod> rejected) {
        final Map<String, Integer> inDegree = new LinkedHashMap<>();
        final Map<String, Set<String>> dependents = new LinkedHashMap<>();
        for (final String id : surviving.keySet()) {
            inDegree.put(id, 0);
            dependents.put(id, new LinkedHashSet<>());
        }
        for (final SsoModCatalog.DiscoveredMod item : surviving.values()) {
            final SsoModManifest manifest = requireManifest(item);
            final String id = manifest.id();
            final Set<String> seenDeps = new LinkedHashSet<>();
            for (final SsoModManifest.VersionRequirement req : manifest.requiresSsoMods()) {
                if (req.id().equals(id)) {
                    // 自依赖按循环依赖处理
                    inDegree.merge(id, 1, Integer::sum);
                    continue;
                }
                if (seenDeps.add(req.id()) && surviving.containsKey(req.id())) {
                    Objects.requireNonNull(dependents.get(req.id())).add(id);
                    inDegree.merge(id, 1, Integer::sum);
                }
            }
        }

        final var queue = new ArrayDeque<String>();
        for (final var entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                queue.add(entry.getKey());
            }
        }

        final List<ResolvedMod> ordered = new ArrayList<>(surviving.size());
        final Set<String> visited = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            final String current = queue.poll();
            if (!visited.add(current)) {
                continue;
            }
            final SsoModCatalog.DiscoveredMod currentMod = surviving.get(current);
            if (currentMod != null) {
                ordered.add(toRecord(currentMod, STATE_ACTIVE, "已激活"));
            }
            for (final String next : dependents.getOrDefault(current, Set.of())) {
                final Integer degree = inDegree.get(next);
                if (degree != null) {
                    final int remaining = degree - 1;
                    inDegree.put(next, remaining);
                    if (remaining == 0) {
                        queue.add(next);
                    }
                }
            }
        }

        if (visited.size() < surviving.size()) {
            for (final var entry : surviving.entrySet()) {
                if (!visited.contains(entry.getKey())) {
                    rejected.add(toRecord(entry.getValue(), STATE_INACTIVE_MISSING_SSO_MOD, "存在循环依赖，已跳过激活"));
                }
            }
        }
        return ordered;
    }

    private static boolean matchesGameProfile(final String gameProfile, final List<String> allowed) {
        final String lowerProfile = gameProfile.toLowerCase(Locale.ROOT);
        for (final String candidate : allowed) {
            final String lowerCandidate = candidate.toLowerCase(Locale.ROOT);
            if (lowerCandidate.equals(lowerProfile)
                    || lowerProfile.startsWith(lowerCandidate + "-")
                    || ModVersion.matchesRange(gameProfile, candidate)) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String checkGameModRequirements(final List<SsoModManifest.VersionRequirement> requirements,
                                                             final Map<String, String> enabledGameMods) {
        for (final SsoModManifest.VersionRequirement req : requirements) {
            final String actualVersion = enabledGameMods.get(req.id());
            if (actualVersion == null) {
                return "未启用前置游戏模组: " + req.id();
            }
            if (!req.versionRange().isEmpty() && !ModVersion.matchesRange(actualVersion, req.versionRange())) {
                return "前置游戏模组 " + req.id() + " 版本不匹配（要求 " + req.versionRange()
                        + "，当前 " + (actualVersion.isEmpty() ? "未知" : actualVersion) + "）";
            }
        }
        return null;
    }

    private static @Nullable String checkGameModConflicts(final List<String> conflicts,
                                                          final Map<String, String> enabledGameMods) {
        for (final String conflictId : conflicts) {
            if (enabledGameMods.containsKey(conflictId)) {
                return "与已启用的游戏模组冲突: " + conflictId;
            }
        }
        return null;
    }

    private static @Nullable String checkSsoModRequirements(final List<SsoModManifest.VersionRequirement> requirements,
                                                            final Map<String, SsoModCatalog.DiscoveredMod> surviving) {
        for (final SsoModManifest.VersionRequirement req : requirements) {
            final SsoModCatalog.DiscoveredMod dep = surviving.get(req.id());
            if (dep == null) {
                return "缺少前置 SSO 模组: " + req.id();
            }
            final SsoModManifest depManifest = requireManifest(dep);
            if (!req.versionRange().isEmpty()
                    && !ModVersion.matchesRange(depManifest.version(), req.versionRange())) {
                return "前置 SSO 模组 " + req.id() + " 版本不匹配（要求 " + req.versionRange()
                        + "，当前 " + depManifest.version() + "）";
            }
        }
        return null;
    }

    private static int compareModVersion(final SsoModCatalog.DiscoveredMod left,
                                         final SsoModCatalog.DiscoveredMod right) {
        final ModVersion leftVersion = ModVersion.parseOrNull(requireManifest(left).version());
        final ModVersion rightVersion = ModVersion.parseOrNull(requireManifest(right).version());
        if (leftVersion != null && rightVersion != null) {
            return leftVersion.compareTo(rightVersion);
        }
        if (leftVersion != null) {
            return 1;
        }
        if (rightVersion != null) {
            return -1;
        }
        return 0;
    }

    private static SsoModManifest requireManifest(final SsoModCatalog.DiscoveredMod item) {
        return Objects.requireNonNull(item.manifest(), "valid mod manifest");
    }

    private static ResolvedMod toRecord(final SsoModCatalog.DiscoveredMod item, final String state, final String detail) {
        final SsoModManifest m = requireManifest(item);
        return new ResolvedMod(
                m.id(),
                m.name(),
                m.version(),
                m.description(),
                m.authors(),
                m.apiVersion(),
                state,
                detail,
                item.sourcePath(),
                item.jarPaths(),
                m.targetNamespace(),
                m.entrypoint(),
                m.mixins(),
                m.modMixins(),
                m.transformerExclusions(),
                m.requiresSsoMods().stream().map(SsoModManifest.VersionRequirement::id).toList()
        );
    }

}
