package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.io.path.Path;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamPathTrackerState;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(targets = "com.thoughtworks.xstream.io.path.PathTracker")
public abstract class XStreamPathTrackerMixin {

    @Shadow(remap = false)
    private int pointer;

    @Shadow(remap = false)
    private int capacity;

    @Shadow(remap = false)
    private @Nullable String[] pathStack;

    @Shadow(remap = false)
    private @Nullable Map[] indexMapStack;

    @Shadow(remap = false)
    private @Nullable Path currentPath;

    @Shadow(remap = false)
    private void resizeStacks(final int newCapacity) {
        throw new AssertionError();
    }

    @Unique
    private @Nullable XStreamPathTrackerState ssoptimizer$trackerState;

    @Unique
    private XStreamPathTrackerState ssoptimizer$state() {
        XStreamPathTrackerState state = this.ssoptimizer$trackerState;
        if (state == null) {
            state = new XStreamPathTrackerState(capacity);
            this.ssoptimizer$trackerState = state;
        }
        return state;
    }

    @Inject(method = "<init>(I)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$initFormattedPathStack(final int initialCapacity, final CallbackInfo callbackInfo) {
        this.ssoptimizer$trackerState = new XStreamPathTrackerState(capacity);
    }

    @Overwrite(remap = false)
    public void pushElement(final String name) {
        final XStreamPathTrackerState state = ssoptimizer$state();
        if (pointer + 1 >= capacity) {
            resizeStacks(capacity * 2);
            state.resize(capacity);
        }

        pathStack[pointer] = name;
        Map<String, Integer> indexMap = indexMapStack[pointer];
        if (indexMap == null) {
            indexMap = new Object2ObjectOpenHashMap<>();
            indexMapStack[pointer] = indexMap;
        }

        final Integer currentIndex = indexMap.get(name);
        final int nextIndex = currentIndex != null ? currentIndex + 1 : 1;
        indexMap.put(name, nextIndex);
        state.setFormatted(pointer, name, nextIndex);

        pointer++;
        currentPath = null;
    }

    @Overwrite(remap = false)
    public void popElement() {
        indexMapStack[pointer] = null;
        pathStack[pointer] = null;
        ssoptimizer$state().clearSlot(pointer);
        currentPath = null;
        pointer--;
    }

    @Overwrite(remap = false)
    public @Nullable String peekElement() {
        return peekElement(0);
    }

    @Overwrite(remap = false)
    public @Nullable String peekElement(final int offset) {
        if (offset < -pointer || offset > 0) {
            throw new ArrayIndexOutOfBoundsException(offset);
        }
        return ssoptimizer$state().get(pointer + offset - 1);
    }

    @Overwrite(remap = false)
    public Path getPath() {
        Path path = currentPath;
        if (path == null) {
            path = ssoptimizer$state().buildPath(pointer);
            currentPath = path;
        }
        return path;
    }

}
