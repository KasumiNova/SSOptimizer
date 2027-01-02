package github.kasuminova.ssoptimizer.common.ime.fcitx5;

import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Fcitx5 D-Bus JNI 扁平字符串数组快照解码器。
 *
 * <p>协议格式：{@code [preedit, preeditCursor, auxUp, auxDown, selectedIndex, vertical("0"/"1"),
 * hasPrev("0"/"1"), hasNext("0"/"1"), label0, text0, label1, text1, ...]}。</p>
 */
final class Fcitx5SnapshotCodec {

    static final int HEADER_LENGTH = 8;

    private Fcitx5SnapshotCodec() {
    }

    static ImeCandidateState decode(final @Nullable String @Nullable [] raw) {
        if (raw == null || raw.length < HEADER_LENGTH) {
            return ImeCandidateState.EMPTY;
        }
        final String rawPreedit = raw[0];
        final String preedit = rawPreedit != null ? rawPreedit : "";
        final String rawCursor = raw[1];
        final int preeditCursor = rawCursor != null && !rawCursor.isEmpty()
                ? Integer.parseInt(rawCursor)
                : preedit.length();
        final String rawAuxUp = raw[2];
        final String auxUp = rawAuxUp != null ? rawAuxUp : "";
        final String rawAuxDown = raw[3];
        final String auxDown = rawAuxDown != null ? rawAuxDown : "";
        final String rawSelected = raw[4];
        final int selectedIndex = rawSelected != null && !rawSelected.isEmpty()
                ? Integer.parseInt(rawSelected)
                : -1;
        final boolean vertical = "1".equals(raw[5]);
        final boolean hasPrev = "1".equals(raw[6]);
        final boolean hasNext = "1".equals(raw[7]);

        final int pairCount = (raw.length - HEADER_LENGTH) / 2;
        if (pairCount <= 0 && preedit.isEmpty() && auxUp.isEmpty() && auxDown.isEmpty()) {
            return ImeCandidateState.EMPTY;
        }
        final List<String> labels = pairCount > 0 ? new ArrayList<>(pairCount) : List.of();
        final List<String> candidates = pairCount > 0 ? new ArrayList<>(pairCount) : List.of();
        for (int i = 0; i < pairCount; i++) {
            final String label = raw[HEADER_LENGTH + i * 2];
            final String text = raw[HEADER_LENGTH + i * 2 + 1];
            labels.add(label != null ? label : "");
            candidates.add(text != null ? text : "");
        }
        return new ImeCandidateState(
                preedit,
                preeditCursor,
                auxUp,
                auxDown,
                labels,
                candidates,
                selectedIndex,
                vertical,
                hasPrev,
                hasNext
        );
    }

}
