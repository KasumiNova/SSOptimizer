package github.kasuminova.ssoptimizer.util.window;

import java.util.List;

/**
 * 跨平台输入法预编辑与候选词面板不可变快照。
 *
 * <p>同时承载 Windows / IBus（SDL3 {@code SDL_EVENT_TEXT_EDITING_CANDIDATES}）与
 * Linux Fcitx5 D-Bus（{@code UpdateClientSideUI}）的候选词状态，供游戏内科幻风格候选框统一渲染。</p>
 */
public record ImeCandidateState(
        String preedit,
        int preeditCursor,
        String auxUp,
        String auxDown,
        List<String> labels,
        List<String> candidates,
        int selectedIndex,
        boolean vertical,
        boolean hasPrev,
        boolean hasNext
) {

    public static final ImeCandidateState EMPTY = new ImeCandidateState(
            "", 0, "", "", List.of(), List.of(), -1, false, false, false
    );

    public ImeCandidateState {
        preedit = preedit != null ? preedit : "";
        auxUp = auxUp != null ? auxUp : "";
        auxDown = auxDown != null ? auxDown : "";
        labels = labels != null ? List.copyOf(labels) : List.of();
        candidates = candidates != null ? List.copyOf(candidates) : List.of();
        if (selectedIndex < 0 || selectedIndex >= candidates.size()) {
            selectedIndex = candidates.isEmpty() ? -1 : 0;
        }
    }

    public boolean hasCandidates() {
        return !candidates.isEmpty();
    }

    public boolean isPanelVisible() {
        return !candidates.isEmpty()
                || (!preedit.isEmpty() && (!auxUp.isEmpty() || !auxDown.isEmpty()));
    }

    public String labelAt(final int index) {
        if (index >= 0 && index < labels.size()) {
            final String raw = labels.get(index);
            if (raw != null && !raw.isBlank()) {
                return raw.trim();
            }
        }
        return Integer.toString((index + 1) % 10);
    }

}
