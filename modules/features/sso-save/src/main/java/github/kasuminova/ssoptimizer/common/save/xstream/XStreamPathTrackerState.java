package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.io.path.Path;
import org.jspecify.annotations.Nullable;

public final class XStreamPathTrackerState {

    private @Nullable String[] formattedPathStack;

    public XStreamPathTrackerState(final int initialCapacity) {
        this.formattedPathStack = XStreamPathTrackerHelper.createFormattedPathStack(initialCapacity);
    }

    public void resize(final int newCapacity) {
        this.formattedPathStack = XStreamPathTrackerHelper.resizeFormattedPathStack(
                this.formattedPathStack,
                newCapacity
        );
    }

    public void setFormatted(final int index, final String name, final int nextIndex) {
        this.formattedPathStack[index] = XStreamPathTrackerHelper.formatElement(name, nextIndex);
    }

    public void clearSlot(final int index) {
        this.formattedPathStack[index] = null;
    }

    public @Nullable String get(final int index) {
        return this.formattedPathStack[index];
    }

    public Path buildPath(final int depth) {
        return XStreamPathTrackerHelper.buildPath(this.formattedPathStack, depth);
    }

}
