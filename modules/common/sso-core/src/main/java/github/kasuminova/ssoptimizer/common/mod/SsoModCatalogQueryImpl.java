package github.kasuminova.ssoptimizer.common.mod;

import github.kasuminova.ssoptimizer.api.mod.SsoModCatalogQuery;
import github.kasuminova.ssoptimizer.api.mod.SsoModRecord;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

final class SsoModCatalogQueryImpl implements SsoModCatalogQuery {

    private final Path modsDirectory;
    private final Path disabledModsFile;

    private final List<SsoModRecord> records;

    SsoModCatalogQueryImpl(final Path modsDirectory,
                           final Path disabledModsFile,
                           final List<SsoModRecord> records) {
        this.modsDirectory = Objects.requireNonNull(modsDirectory, "modsDirectory");
        this.disabledModsFile = Objects.requireNonNull(disabledModsFile, "disabledModsFile");
        this.records = List.copyOf(Objects.requireNonNull(records, "records"));
    }

    @Override
    public Path modsDirectory() {
        return modsDirectory;
    }

    @Override
    public Path disabledModsFile() {
        return disabledModsFile;
    }

    @Override
    public List<SsoModRecord> records() {
        return records;
    }

}
