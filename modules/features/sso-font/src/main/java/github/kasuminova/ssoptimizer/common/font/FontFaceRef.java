package github.kasuminova.ssoptimizer.common.font;

import java.nio.file.Path;
import java.util.Objects;

record FontFaceRef(Path path,
                   int faceIndex,
                   int namedInstanceIndex,
                   int weightOverride,
                   int intrinsicWeightClass,
                   boolean variableFont,
                   boolean cjkRole) {
    FontFaceRef {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        faceIndex = Math.max(0, faceIndex);
        namedInstanceIndex = Math.max(0, namedInstanceIndex);
        weightOverride = weightOverride > 0 ? Math.max(100, Math.min(1000, weightOverride)) : 0;
        intrinsicWeightClass = intrinsicWeightClass > 0 ? Math.max(100, Math.min(1000, intrinsicWeightClass)) : 400;
    }

    FontFaceRef(final Path path, final int faceIndex, final boolean cjkRole) {
        this(path, faceIndex, 0, 0, 400, false, cjkRole);
    }

    boolean sameFace(final FontFaceRef other) {
        return other != null
                && faceIndex == other.faceIndex
                && namedInstanceIndex == other.namedInstanceIndex
                && weightOverride == other.weightOverride
                && path.equals(other.path);
    }
}
