package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.io.path.Path;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

public final class XStreamPathTrackerHelper {

    private XStreamPathTrackerHelper() {
    }

    public static @Nullable String[] createFormattedPathStack(final int capacity) {
        return new @Nullable String[Math.max(1, capacity)];
    }

    public static @Nullable String[] resizeFormattedPathStack(final @Nullable String[] original, final int newCapacity) {
        return Arrays.copyOf(original, Math.max(1, newCapacity));
    }

    public static String formatElement(final String elementName, final int index) {
        if (index <= 1) {
            return elementName;
        }
        return elementName + '[' + index + ']';
    }

    public static Path buildPath(final @Nullable String[] formattedPathStack, final int depth) {
        final @Nullable String[] chunks = new @Nullable String[depth + 1];
        chunks[0] = "";
        if (depth > 0) {
            System.arraycopy(formattedPathStack, 0, chunks, 1, depth);
        }
        return new Path(chunks);
    }

}
