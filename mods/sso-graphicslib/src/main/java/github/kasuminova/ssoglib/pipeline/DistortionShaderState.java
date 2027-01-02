package github.kasuminova.ssoglib.pipeline;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public final class DistortionShaderState<T> {

    public @Nullable List<T> currentDistortions;

    public final ArrayList<T> visibleDistortions = new ArrayList<>(64);

}
