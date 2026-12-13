package github.kasuminova.ssoptimizer.common.font;

import java.nio.file.Path;
import java.util.Objects;

record FontFaceRef(Path path, int faceIndex, boolean cjkRole) {
    FontFaceRef {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        faceIndex = Math.max(0, faceIndex);
    }

    boolean sameFace(final FontFaceRef other) {
        return other != null && faceIndex == other.faceIndex && path.equals(other.path);
    }
}
