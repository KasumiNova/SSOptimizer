package ssoptimizer.standalone.launch;

import java.nio.file.Path;

record TargetBundle(Path payload, Path host, Path mapping, Path compilerDirectives) {
}
