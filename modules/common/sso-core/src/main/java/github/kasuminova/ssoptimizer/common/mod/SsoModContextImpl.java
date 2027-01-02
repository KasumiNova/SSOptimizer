package github.kasuminova.ssoptimizer.common.mod;

import github.kasuminova.ssoptimizer.api.mod.SsoModContext;
import github.kasuminova.ssoptimizer.api.mod.SsoModMetadata;
import github.kasuminova.ssoptimizer.api.mod.SsoModRecord;
import github.kasuminova.ssoptimizer.bootstrap.HybridWeaverTransformer;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

final class SsoModContextImpl implements SsoModContext {

    private final SsoModMetadata self;
    private final String         ssoVersion;
    private final String         gameProfile;
    private final String         targetNamespace;
    private final boolean        scriptSandboxEnabled;

    private final Path ssoHomeDir;
    private final Path gameRootDir;
    private final Path configDir;
    private final Path sourcePath;

    private final Map<String, String> enabledGameMods;

    private final Supplier<List<SsoModRecord>> discoveredSsoModsSupplier;

    private volatile boolean closed;

    private SsoModContextImpl(final Builder builder) {
        this.self = Objects.requireNonNull(builder.self, "self");
        this.ssoVersion = Objects.requireNonNull(builder.ssoVersion, "ssoVersion");
        this.gameProfile = Objects.requireNonNull(builder.gameProfile, "gameProfile");
        this.targetNamespace = Objects.requireNonNull(builder.targetNamespace, "targetNamespace");
        this.scriptSandboxEnabled = builder.scriptSandboxEnabled;
        this.ssoHomeDir = Objects.requireNonNull(builder.ssoHomeDir, "ssoHomeDir");
        this.gameRootDir = Objects.requireNonNull(builder.gameRootDir, "gameRootDir");
        this.configDir = Objects.requireNonNull(builder.configDir, "configDir");
        this.sourcePath = Objects.requireNonNull(builder.sourcePath, "sourcePath");
        this.enabledGameMods = Map.copyOf(Objects.requireNonNull(builder.enabledGameMods, "enabledGameMods"));
        this.discoveredSsoModsSupplier = Objects.requireNonNull(
                builder.discoveredSsoModsSupplier, "discoveredSsoModsSupplier");
    }

    static Builder builder() {
        return new Builder();
    }

    void close() {
        closed = true;
    }

    @Override
    public SsoModMetadata self() {
        return self;
    }

    @Override
    public String ssoVersion() {
        return ssoVersion;
    }

    @Override
    public String gameProfile() {
        return gameProfile;
    }

    @Override
    public String targetNamespace() {
        return targetNamespace;
    }

    @Override
    @Deprecated(forRemoval = true)
    public boolean isRenderThreadEnabled() {
        return true;
    }

    @Override
    public boolean isScriptSandboxEnabled() {
        return scriptSandboxEnabled;
    }

    @Override
    public Path ssoHomeDir() {
        return ssoHomeDir;
    }

    @Override
    public Path gameRootDir() {
        return gameRootDir;
    }

    @Override
    public Path configDir() {
        return configDir;
    }

    @Override
    public Path sourcePath() {
        return sourcePath;
    }

    @Override
    public Map<String, String> enabledGameMods() {
        return enabledGameMods;
    }

    @Override
    public List<SsoModRecord> discoveredSsoMods() {
        return List.copyOf(discoveredSsoModsSupplier.get());
    }

    @Override
    public void registerClassProcessor(final String targetClassName, final UnaryOperator<byte @Nullable []> processor) {
        ensureOpen();
        Objects.requireNonNull(targetClassName, "targetClassName");
        Objects.requireNonNull(processor, "processor");
        if (targetClassName.isBlank()) {
            throw new IllegalArgumentException("targetClassName 不能为空");
        }
        HybridWeaverTransformer.registerProcessor(targetClassName, processor::apply);
    }

    @Override
    public <T> Optional<T> findService(final Class<T> serviceType) {
        Objects.requireNonNull(serviceType, "serviceType");
        return Optional.ofNullable(ServiceRegistry.getOrNull(serviceType));
    }

    @Override
    public <T> void registerService(final Class<T> serviceType, final T implementation) {
        ensureOpen();
        Objects.requireNonNull(serviceType, "serviceType");
        Objects.requireNonNull(implementation, "implementation");
        ServiceRegistry.register(serviceType, implementation);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("SsoModContext 仅允许在 onBootstrap 启动初始化阶段调用注册方法: " + self.id());
        }
    }

    static final class Builder {

        private @Nullable SsoModMetadata self;
        private @Nullable String         ssoVersion;
        private @Nullable String         gameProfile;
        private @Nullable String         targetNamespace;

        private boolean scriptSandboxEnabled;

        private @Nullable Path ssoHomeDir;
        private @Nullable Path gameRootDir;
        private @Nullable Path configDir;
        private @Nullable Path sourcePath;

        private Map<String, String> enabledGameMods = Map.of();

        private Supplier<List<SsoModRecord>> discoveredSsoModsSupplier = List::of;

        Builder self(final SsoModMetadata value) {
            this.self = value;
            return this;
        }

        Builder ssoVersion(final String value) {
            this.ssoVersion = value;
            return this;
        }

        Builder gameProfile(final String value) {
            this.gameProfile = value;
            return this;
        }

        Builder targetNamespace(final String value) {
            this.targetNamespace = value;
            return this;
        }

        Builder scriptSandboxEnabled(final boolean value) {
            this.scriptSandboxEnabled = value;
            return this;
        }

        Builder ssoHomeDir(final Path value) {
            this.ssoHomeDir = value;
            return this;
        }

        Builder gameRootDir(final Path value) {
            this.gameRootDir = value;
            return this;
        }

        Builder configDir(final Path value) {
            this.configDir = value;
            return this;
        }

        Builder sourcePath(final Path value) {
            this.sourcePath = value;
            return this;
        }

        Builder enabledGameMods(final Map<String, String> value) {
            this.enabledGameMods = value;
            return this;
        }

        Builder discoveredSsoModsSupplier(final Supplier<List<SsoModRecord>> value) {
            this.discoveredSsoModsSupplier = value;
            return this;
        }

        SsoModContextImpl build() {
            return new SsoModContextImpl(this);
        }

    }

}
