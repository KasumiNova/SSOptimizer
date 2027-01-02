package ssoptimizer.standalone.launch;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;

record TargetBundle(Path payload, @Nullable Path host, @Nullable Path mapping, @Nullable Path compilerDirectives) {
}
