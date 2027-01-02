package ssoptimizer.standalone.mods;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

final class ModPaths {

    private ModPaths() {
    }

    static @Nullable Path resolveCaseInsensitiveFile(final Path root, final Path target) throws IOException {
        if (!target.startsWith(root)) {
            return null;
        }
        if (Files.isRegularFile(target)) {
            return target;
        }
        Path current = root;
        for (final Path part : root.relativize(target)) {
            final String name = part.toString();
            final Path exact = current.resolve(name);
            if (Files.exists(exact, LinkOption.NOFOLLOW_LINKS)) {
                current = exact;
                continue;
            }
            if (!Files.isDirectory(current)) {
                return null;
            }
            final String folded = name.toLowerCase(Locale.ROOT);
            try (var entries = Files.list(current)) {
                final List<Path> matches = entries
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).equals(folded))
                        .sorted()
                        .toList();
                if (matches.isEmpty()) {
                    return null;
                }
                current = matches.getFirst();
            }
        }
        return Files.isRegularFile(current) ? current : null;
    }

}
