package github.kasuminova.ssoglib.pipeline;

import java.util.ArrayList;
import java.util.List;

public final class DistortionShaderState<T> {

    public List<T> currentDistortions;

    public final ArrayList<T> visibleDistortions = new ArrayList<>(64);

}
