package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 仅在渲染线程观测开启时记录断批转移与管线工作量；管线计数以对象身份键聚合，避免热路径字符串拼接与装箱分配。
 */
final class FlareReplayDiagnostics {

    private static final class PipelineWork {

        int  draws;
        int  batches;
        long bytes;

    }

    private record StateBreakKey(@Nullable BlendMode from, @Nullable BlendMode to, boolean autoMultiTexMismatch) {
    }

    private final IdentityHashMap<RenderPipeline, PipelineWork> pipelineWork = new IdentityHashMap<>();

    private final IdentityHashMap<RenderPipeline, IdentityHashMap<RenderPipeline, int[]>> pipelineBreaks = new IdentityHashMap<>();
    private final IdentityHashMap<RenderPipeline, HashMap<StateBreakKey, int[]>>          stateBreaks    = new IdentityHashMap<>();

    private final IdentityHashMap<RenderPipeline, int[]> textureBreaks = new IdentityHashMap<>();
    private final IdentityHashMap<RenderPipeline, int[]> legacyBreaks  = new IdentityHashMap<>();

    void recordDraw(final @Nullable RenderPipeline pipeline, final int byteLength) {
        if (pipeline == null) {
            return;
        }
        PipelineWork work = pipelineWork.get(pipeline);
        if (work == null) {
            work = new PipelineWork();
            pipelineWork.put(pipeline, work);
        }
        work.draws++;
        if (byteLength > 0) {
            work.bytes += byteLength;
        }
    }

    void recordBatch(final @Nullable RenderPipeline pipeline) {
        if (pipeline == null) {
            return;
        }
        PipelineWork work = pipelineWork.get(pipeline);
        if (work == null) {
            work = new PipelineWork();
            pipelineWork.put(pipeline, work);
        }
        work.batches++;
    }

    void recordPipelineBreak(final @Nullable RenderPipeline from, final @Nullable RenderPipeline to) {
        if (from == null || to == null) {
            return;
        }
        IdentityHashMap<RenderPipeline, int[]> inner = pipelineBreaks.get(from);
        if (inner == null) {
            inner = new IdentityHashMap<>();
            pipelineBreaks.put(from, inner);
        }
        int[] counter = inner.get(to);
        if (counter == null) {
            counter = new int[1];
            inner.put(to, counter);
        }
        counter[0]++;
    }

    void recordStateBreak(final @Nullable RenderPipeline pipeline,
                          final @Nullable BlendMode from,
                          final @Nullable BlendMode to,
                          final boolean autoMultiTexMismatch) {
        if (pipeline == null) {
            return;
        }
        HashMap<StateBreakKey, int[]> inner = stateBreaks.get(pipeline);
        if (inner == null) {
            inner = new HashMap<>();
            stateBreaks.put(pipeline, inner);
        }
        final StateBreakKey key = autoMultiTexMismatch
                ? new StateBreakKey(null, null, true)
                : new StateBreakKey(from, to, false);
        int[] counter = inner.get(key);
        if (counter == null) {
            counter = new int[1];
            inner.put(key, counter);
        }
        counter[0]++;
    }

    void recordTextureBreak(final @Nullable RenderPipeline pipeline) {
        if (pipeline == null) {
            return;
        }
        int[] counter = textureBreaks.get(pipeline);
        if (counter == null) {
            counter = new int[1];
            textureBreaks.put(pipeline, counter);
        }
        counter[0]++;
    }

    void recordLegacyBreak(final @Nullable RenderPipeline pipeline) {
        if (pipeline == null) {
            return;
        }
        int[] counter = legacyBreaks.get(pipeline);
        if (counter == null) {
            counter = new int[1];
            legacyBreaks.put(pipeline, counter);
        }
        counter[0]++;
    }

    FlareReplayDiagnosticsSnapshot drainSnapshot(final int topLimit) {
        final int limit = Math.max(1, topLimit);
        final String topPipe = formatPipelineBreaks(limit);
        final String topState = formatStateBreaks(limit);
        final String topTex = formatPipelineCounts(textureBreaks, limit);
        final String topLegacy = formatPipelineCounts(legacyBreaks, limit);
        final String topWork = formatPipelineWork(limit);
        reset();
        if (topPipe.isEmpty() && topState.isEmpty() && topTex.isEmpty() && topLegacy.isEmpty() && topWork.isEmpty()) {
            return FlareReplayDiagnosticsSnapshot.EMPTY;
        }
        return new FlareReplayDiagnosticsSnapshot(topPipe, topState, topTex, topLegacy, topWork);
    }

    void reset() {
        pipelineWork.clear();
        pipelineBreaks.clear();
        stateBreaks.clear();
        textureBreaks.clear();
        legacyBreaks.clear();
    }

    private String formatPipelineBreaks(final int limit) {
        if (pipelineBreaks.isEmpty()) {
            return "";
        }
        final List<Map.Entry<String, Integer>> list = new ArrayList<>();
        for (final Map.Entry<RenderPipeline, IdentityHashMap<RenderPipeline, int[]>> e1 : pipelineBreaks.entrySet()) {
            final String fromName = e1.getKey().descriptor().name();
            for (final Map.Entry<RenderPipeline, int[]> e2 : e1.getValue().entrySet()) {
                final int count = e2.getValue()[0];
                if (count > 0) {
                    list.add(Map.entry(fromName + "->" + e2.getKey().descriptor().name(), count));
                }
            }
        }
        return formatRankedEntries(list, limit);
    }

    private String formatStateBreaks(final int limit) {
        if (stateBreaks.isEmpty()) {
            return "";
        }
        final List<Map.Entry<String, Integer>> list = new ArrayList<>();
        for (final Map.Entry<RenderPipeline, HashMap<StateBreakKey, int[]>> e1 : stateBreaks.entrySet()) {
            final String pipeName = e1.getKey().descriptor().name();
            for (final Map.Entry<StateBreakKey, int[]> e2 : e1.getValue().entrySet()) {
                final int count = e2.getValue()[0];
                if (count > 0) {
                    final StateBreakKey k = e2.getKey();
                    final String label = k.autoMultiTexMismatch()
                            ? pipeName + ":autoMultiTexMismatch"
                            : pipeName + ":" + formatBlend(k.from()) + "->" + formatBlend(k.to());
                    list.add(Map.entry(label, count));
                }
            }
        }
        return formatRankedEntries(list, limit);
    }

    private static String formatPipelineCounts(final IdentityHashMap<RenderPipeline, int[]> map, final int limit) {
        if (map.isEmpty()) {
            return "";
        }
        final List<Map.Entry<String, Integer>> list = new ArrayList<>(map.size());
        for (final Map.Entry<RenderPipeline, int[]> e : map.entrySet()) {
            final int count = e.getValue()[0];
            if (count > 0) {
                list.add(Map.entry(e.getKey().descriptor().name(), count));
            }
        }
        return formatRankedEntries(list, limit);
    }

    private String formatPipelineWork(final int limit) {
        if (pipelineWork.isEmpty()) {
            return "";
        }
        final List<Map.Entry<RenderPipeline, PipelineWork>> list = new ArrayList<>(pipelineWork.entrySet());
        list.sort(Comparator.comparingInt((Map.Entry<RenderPipeline, PipelineWork> e) -> e.getValue().batches)
                .thenComparingInt(e -> e.getValue().draws)
                .reversed());
        final StringBuilder sb = new StringBuilder(256);
        final int n = Math.min(limit, list.size());
        for (int i = 0; i < n; i++) {
            final Map.Entry<RenderPipeline, PipelineWork> e = list.get(i);
            final PipelineWork w = e.getValue();
            if (i > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey().descriptor().name())
                    .append("(d=").append(w.draws)
                    .append(",b=").append(w.batches)
                    .append(",mb=").append(String.format(Locale.ROOT, "%.2f", w.bytes / (1024.0 * 1024.0)))
                    .append(')');
        }
        return sb.toString();
    }

    private static String formatRankedEntries(final List<Map.Entry<String, Integer>> list, final int limit) {
        if (list.isEmpty()) {
            return "";
        }
        list.sort(Comparator.comparingInt((Map.Entry<String, Integer> e) -> e.getValue()).reversed());
        final StringBuilder sb = new StringBuilder(256);
        final int n = Math.min(limit, list.size());
        for (int i = 0; i < n; i++) {
            final Map.Entry<String, Integer> e = list.get(i);
            if (i > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static String formatBlend(final @Nullable BlendMode blend) {
        if (blend == null) {
            return "NONE";
        }
        if (blend.equals(BlendMode.ALPHA)) {
            return "ALPHA";
        }
        if (blend.equals(BlendMode.ADDITIVE)) {
            return "ADD";
        }
        if (blend.equals(BlendMode.PREMULTIPLIED_ALPHA)) {
            return "PREMULT";
        }
        if (blend.equals(BlendMode.DISABLED)) {
            return "DISABLED";
        }
        if (!blend.enabled()) {
            return "OFF";
        }
        return blend.srcRgb() + "/" + blend.dstRgb();
    }

}
