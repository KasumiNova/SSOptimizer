package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.api.ui.UIComponentAPI;
import com.fs.starfarer.api.ui.UIPanelAPI;
import org.junit.jupiter.api.Test;

import java.awt.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ImeCoordinatorTest {
    private static ImeCaretLocator.ViewportMetrics viewport(final int width,
                                                            final int height,
                                                            final float scale) {
        return new ImeCaretLocator.ViewportMetrics(width, height, width / scale, height / scale, scale);
    }

    @Test
    void selectsFocusedTextFieldAndComputesSpotFromPublicApi() {
        FakeTextField unfocused = new FakeTextField(false, 100f, 200f, 160f, 24f, "abc", 24f);
        FakeTextField focused = new FakeTextField(true, 300f, 400f, 220f, 24f, "中文", 36f);

        ImeCoordinator coordinator = new ImeCoordinator(new NoopImeBackend(), () -> viewport(1280, 824, 1.0f));
        coordinator.register(unfocused);
        coordinator.register(focused);

        ImeCaretRect rect = coordinator.computeCurrentCaretRect();
        assertNotNull(rect);
        assertEquals(336, rect.x());
        assertEquals(400, rect.y());
        assertEquals(24, rect.height());
    }

    @Test
    void appliesCommittedTextAfterTransientFocusLossToExplicitField() {
        FakeTextField focused = new FakeTextField(true, 10f, 20f, 200f, 24f, "", 0f);
        FakeImeBackend backend = new FakeImeBackend(List.of("中", "文"));

        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(1280, 824, 1.0f));
        coordinator.onFocusGained(focused);
        focused.setFocused(false);

        coordinator.pollAndApplyCommittedText();

        assertEquals("中文", focused.getText());
    }

    @Test
    void registeringAlreadyFocusedTextFieldImplicitlyActivatesIme() {
        FakeTextField focused = new FakeTextField(true, 300f, 400f, 220f, 24f, "中文", 36f);
        FakeImeBackend backend = new FakeImeBackend(List.of());

        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(1280, 824, 1.0f));
        coordinator.register(focused);

        assertEquals(1, backend.focusInCount);
        assertTrue(coordinator.shouldCaptureImeInput());
        assertNotNull(backend.lastSpot);
        assertEquals(336, backend.lastSpot.x());
        assertEquals(400, backend.lastSpot.y());
        assertEquals(24, backend.lastSpot.height());
    }

    @Test
    void ignoresControlCharactersInCommittedText() {
        FakeTextField focused = new FakeTextField(true, 10f, 20f, 200f, 24f, "abc", 0f);
        FakeImeBackend backend = new FakeImeBackend(List.of("\b", "中"));

        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(1280, 824, 1.0f));
        coordinator.register(focused);
        coordinator.pollAndApplyCommittedText();

        assertEquals("abc中", focused.getText());
    }

    @Test
    void windowFocusGainDoesNotActivateImeWithoutFocusedTextField() {
        FakeImeBackend backend = new FakeImeBackend(List.of());
        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(1280, 824, 1.0f));

        coordinator.onWindowFocusChanged(false);
        coordinator.onWindowFocusChanged(true);

        assertEquals(0, backend.focusInCount);
        assertEquals(1, backend.focusOutCount);
        assertFalse(coordinator.shouldCaptureImeInput());
    }

    @Test
    void windowFocusGainReactivatesImeOnlyWhenTextFieldRemainsFocused() {
        FakeTextField focused = new FakeTextField(true, 300f, 400f, 220f, 24f, "中文", 36f);
        FakeImeBackend backend = new FakeImeBackend(List.of());
        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(1280, 824, 1.0f));

        coordinator.onFocusGained(focused);
        coordinator.onWindowFocusChanged(false);
        coordinator.onWindowFocusChanged(true);

        assertEquals(2, backend.focusInCount);
        assertEquals(1, backend.focusOutCount);
        assertTrue(coordinator.shouldCaptureImeInput());
        assertNotNull(backend.lastSpot);
    }

    @Test
    void staleExplicitFocusFallsBackToStillFocusedRegisteredField() {
        FakeTextField first = new FakeTextField(true, 100f, 200f, 160f, 24f, "a", 12f);
        FakeTextField second = new FakeTextField(true, 300f, 400f, 220f, 24f, "中文", 36f);
        FakeImeBackend backend = new FakeImeBackend(List.of());
        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(1280, 824, 1.0f));

        coordinator.onFocusGained(first);
        coordinator.register(second);
        first.setFocused(false);

        ImeCaretRect rect = coordinator.computeCurrentCaretRect();

        assertNotNull(rect);
        assertEquals(336, rect.x());
        assertEquals(400, rect.y());
        assertEquals(24, rect.height());
        assertEquals(2, backend.focusInCount);
    }

    @Test
    void scalesCaretSpotByViewportRatio() {
        FakeTextField focused = new FakeTextField(true, 300f, 400f, 220f, 24f, "中文", 36f);
        ImeCoordinator coordinator = new ImeCoordinator(
                new NoopImeBackend(),
                () -> new ImeCaretLocator.ViewportMetrics(1920, 824, 1280f, 824f / 1.5f, 1.5f));
        coordinator.register(focused);

        ImeCaretRect rect = coordinator.computeCurrentCaretRect();

        assertNotNull(rect);
        assertEquals(504, rect.x());
        assertEquals(188, rect.y());
        assertEquals(36, rect.height());
    }

    @Test
    void prefersTextLabelPositionForCaretSpot() {
        FakeTextField focused = new FakeTextField(true,
                300f, 100f, 220f, 24f,
                "中文", 36f,
                312f, 108f, 180f, 18f);
        ImeCoordinator coordinator = new ImeCoordinator(new NoopImeBackend(), () -> viewport(1280, 900, 1.0f));
        coordinator.register(focused);

        ImeCaretRect rect = coordinator.computeCurrentCaretRect();

        assertNotNull(rect);
        assertEquals(348, rect.x());
        assertEquals(774, rect.y());
        assertEquals(18, rect.height());
    }

    @Test
    void ignoresUninitializedLayoutAndFallsBackWhenLabelLayoutIsEmpty() {
        FakeTextField uninitialized = new FakeTextField(true, 0f, 0f, 0f, 0f, "", 0f);
        FakeImeBackend backend = new FakeImeBackend(List.of());
        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(2560, 1440, 1.0f));

        coordinator.onFocusGained(uninitialized);
        assertNull(coordinator.computeCurrentCaretRect());
        assertEquals(0, backend.spotUpdateCount);

        FakeTextField fieldWithEmptyLabel = new FakeTextField(true,
                600f, 500f, 240f, 24f,
                "abc", 30f,
                0f, 0f, 0f, 0f);
        coordinator.onFocusGained(fieldWithEmptyLabel);

        assertEquals(new ImeCaretRect(630, 916, 24), backend.lastSpot);
        assertEquals(1, backend.spotUpdateCount);
    }

    @Test
    void clampsCaretSpotIntoWindowClientArea() {
        FakeTextField overflowField = new FakeTextField(true, 2500f, 1430f, 200f, 24f, "overflow", 120f);
        ImeCoordinator coordinator = new ImeCoordinator(new NoopImeBackend(), () -> viewport(2560, 1440, 1.0f));
        coordinator.register(overflowField);

        ImeCaretRect rect = coordinator.computeCurrentCaretRect();
        assertEquals(new ImeCaretRect(2559, 0, 24), rect);
    }

    @Test
    void syncCaretSpotDeduplicatesUnchangedRectAndUpdatesAfterLayoutOrTextChanges() {
        FakeTextField focused = new FakeTextField(true, 0f, 0f, 0f, 0f, "", 0f);
        FakeImeBackend backend = new FakeImeBackend(List.of("测试"));
        ImeCoordinator coordinator = new ImeCoordinator(backend, () -> viewport(1920, 1080, 1.0f));

        coordinator.onFocusGained(focused);
        assertEquals(0, backend.spotUpdateCount);

        focused.moveTo(400f, 300f, 200f, 24f);
        coordinator.syncCaretSpot();
        assertEquals(1, backend.spotUpdateCount);
        assertEquals(new ImeCaretRect(400, 756, 24), backend.lastSpot);

        coordinator.syncCaretSpot();
        assertEquals(1, backend.spotUpdateCount);

        focused.setTextWidth(48f);
        coordinator.pollAndApplyCommittedText();
        assertEquals(2, backend.spotUpdateCount);
        assertEquals(new ImeCaretRect(448, 756, 24), backend.lastSpot);

        coordinator.onWindowFocusChanged(false);
        coordinator.onWindowFocusChanged(true);
        assertEquals(3, backend.spotUpdateCount);
    }

    private static final class FakeImeBackend implements ImeBackend {
        private final java.util.ArrayDeque<String> commits = new java.util.ArrayDeque<>();
        private       int                          focusInCount;
        private       int                          focusOutCount;
        private       int                          spotUpdateCount;
        private       ImeCaretRect                 lastSpot;

        private FakeImeBackend(List<String> commits) {
            this.commits.addAll(commits);
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public void focusIn() {
            focusInCount++;
        }

        @Override
        public void focusOut() {
            focusOutCount++;
        }

        @Override
        public void updateSpot(ImeCaretRect rect) {
            spotUpdateCount++;
            lastSpot = rect;
        }

        @Override
        public String pollCommittedText() {
            return commits.pollFirst();
        }

        @Override
        public String currentPreeditText() {
            return "";
        }

        @Override
        public boolean isComposing() {
            return false;
        }
    }

    private static final class FakeTextField implements TextFieldAPI {
        private final FakePosition position;
        private final FakeLabel    label;
        private       boolean      focused;
        private       String       text;
        private       float        opacity = 1f;

        private FakeTextField(boolean focused, float x, float y, float width, float height, String text, float textWidth) {
            this(focused, x, y, width, height, text, textWidth, x, y, width, height);
        }

        private FakeTextField(boolean focused,
                              float x,
                              float y,
                              float width,
                              float height,
                              String text,
                              float textWidth,
                              float labelX,
                              float labelY,
                              float labelWidth,
                              float labelHeight) {
            this.focused = focused;
            this.position = new FakePosition(x, y, width, height);
            this.label = new FakeLabel(text, textWidth, labelX, labelY, labelWidth, labelHeight);
            this.text = text;
        }

        @Override
        public PositionAPI getPosition() {
            return position;
        }

        public void setHint(String hint) {
        }

        @Override
        public LabelAPI getTextLabelAPI() {
            return label;
        }

        @Override
        public String getText() {
            return text;
        }

        @Override
        public void setText(String var1) {
            this.text = var1;
            this.label.text = var1;
        }

        @Override
        public boolean hasFocus() {
            return focused;
        }

        @Override
        public boolean appendCharIfPossible(char var1) {
            this.text += var1;
            this.label.text += var1;
            return true;
        }

        private void setFocused(boolean focused) {
            this.focused = focused;
        }

        private void moveTo(float x, float y, float width, float height) {
            this.position.update(x, y, width, height);
            this.label.position.update(x, y, width, height);
        }

        private void setTextWidth(float width) {
            this.label.width = width;
        }

        @Override
        public void setPad(float var1) {
        }

        @Override
        public void setMidAlignment() {
        }

        @Override
        public void setColor(Color var1) {
        }

        @Override
        public void setBgColor(Color var1) {
        }

        @Override
        public boolean isValidChar(char var1) {
            return true;
        }

        @Override
        public boolean isLimitByStringWidth() {
            return false;
        }

        @Override
        public void setLimitByStringWidth(boolean var1) {
        }

        @Override
        public boolean appendCharIfPossible(char var1, boolean var2) {
            return appendCharIfPossible(var1);
        }

        @Override
        public int getMaxChars() {
            return 0;
        }

        @Override
        public void setMaxChars(int var1) {
        }

        @Override
        public void deleteAll() {
        }

        @Override
        public void deleteAll(boolean var1) {
        }

        @Override
        public void deleteLastWord() {
        }

        @Override
        public void grabFocus() {
        }

        @Override
        public void grabFocus(boolean var1) {
        }

        @Override
        public boolean isUndoOnEscape() {
            return false;
        }

        @Override
        public void setUndoOnEscape(boolean var1) {
        }

        @Override
        public boolean isHandleCtrlV() {
            return false;
        }

        @Override
        public void setHandleCtrlV(boolean var1) {
        }

        @Override
        public Color getBorderColor() {
            return Color.WHITE;
        }

        @Override
        public void setBorderColor(Color var1) {
        }

        @Override
        public boolean isVerticalCursor() {
            return true;
        }

        @Override
        public void setVerticalCursor(boolean var1) {
        }

        @Override
        public void hideCursor() {
        }

        @Override
        public void showCursor() {
        }

        @Override
        public void render(float var1) {
        }

        @Override
        public void processInput(List<InputEventAPI> var1) {
        }

        @Override
        public void advance(float amount) {
        }

        @Override
        public float getOpacity() {
            return opacity;
        }

        @Override
        public void setOpacity(float opacity) {
            this.opacity = opacity;
        }
        public UIPanelAPI getParent() {
            return null;
        }

        public float getX() {
            return position.getX();
        }

        public float getY() {
            return position.getY();
        }

        public float getWidth() {
            return position.getWidth();
        }

        public float getHeight() {
            return position.getHeight();
        }

        public void focusLost() {
        }

        public void setParent2(UIPanelAPI parent) {
        }

        public void setPosition2(PositionAPI pos) {
        }
    }

    private static final class FakePosition implements PositionAPI {
        private float   x;
        private float   y;
        private float   width;
        private float   height;
        private boolean suspendRecompute;

        private FakePosition(float x, float y, float width, float height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        private void update(float x, float y, float width, float height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        @Override
        public float getX() {
            return x;
        }

        @Override
        public float getY() {
            return y;
        }

        @Override
        public float getWidth() {
            return width;
        }

        @Override
        public float getHeight() {
            return height;
        }

        @Override
        public float getCenterX() {
            return x + width / 2f;
        }

        @Override
        public float getCenterY() {
            return y + height / 2f;
        }

        @Override
        public PositionAPI setLocation(float var1, float var2) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PositionAPI setSize(float var1, float var2) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean containsEvent(InputEventAPI var1) {
            return false;
        }

        @Override
        public PositionAPI setXAlignOffset(float var1) {
            return this;
        }

        @Override
        public PositionAPI setYAlignOffset(float var1) {
            return this;
        }

        @Override
        public PositionAPI inTL(float var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI inTMid(float var1) {
            return this;
        }

        @Override
        public PositionAPI inTR(float var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI inRMid(float var1) {
            return this;
        }

        @Override
        public PositionAPI inMid() {
            return this;
        }

        @Override
        public PositionAPI inBR(float var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI inBMid(float var1) {
            return this;
        }

        @Override
        public PositionAPI inBL(float var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI inLMid(float var1) {
            return this;
        }

        @Override
        public PositionAPI leftOfTop(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI leftOfMid(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI leftOfBottom(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI rightOfTop(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI rightOfMid(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI rightOfBottom(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI aboveLeft(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI aboveMid(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI aboveRight(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI belowLeft(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI belowMid(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public PositionAPI belowRight(com.fs.starfarer.api.ui.UIComponentAPI var1, float var2) {
            return this;
        }

        @Override
        public boolean isSuspendRecompute() {
            return suspendRecompute;
        }

        @Override
        public void setSuspendRecompute(boolean suspendRecompute) {
            this.suspendRecompute = suspendRecompute;
        }

        public PositionAPI relativeTo2(UIComponentAPI other, float x1, float y1, float x2, float y2, float xOff, float yOff) {
            return this;
        }

        public boolean intersects2(PositionAPI other) {
            return false;
        }

        public PositionAPI getParent() {
            return null;
        }

        public PositionAPI setOffset(float x, float y) {
            return this;
        }

        public PositionAPI setParent2(PositionAPI parent) {
            return this;
        }

        public void add2(PositionAPI child) {
        }

        public void clearChildren() {
        }

        public void overlap2(PositionAPI other) {
        }

        public void recompute() {
        }

        public void remove2(PositionAPI child) {
        }

        public void setHeight(float height) {
            this.height = height;
        }

        public void setRoundCoordinates(boolean round) {
        }

        public void setWidth(float width) {
            this.width = width;
        }

        public void setWithSortRecurvsive(boolean sort) {
        }
    }

    private static final class FakeLabel implements LabelAPI {
        private       float        width;
        private final FakePosition position;
        private       String       text;

        private FakeLabel(String text, float width, float x, float y, float fieldWidth, float fieldHeight) {
            this.text = text;
            this.width = width;
            this.position = new FakePosition(x, y, fieldWidth, fieldHeight);
        }

        @Override
        public String getText() {
            return text;
        }

        @Override
        public void setText(String var1) {
            this.text = var1;
        }

        @Override
        public PositionAPI getPosition() {
            return position;
        }

        @Override
        public float computeTextWidth(String var1) {
            return width;
        }

        @Override
        public float computeTextHeight(String var1) {
            return position.getHeight();
        }

        @Override
        public void setHighlight(int var1, int var2) {
        }

        @Override
        public void highlightFirst(String var1) {
        }

        @Override
        public void highlightLast(String var1) {
        }

        @Override
        public void setHighlight(String... var1) {
        }

        @Override
        public void unhighlightIndex(int var1) {
        }

        @Override
        public void setHighlightColor(Color var1) {
        }

        @Override
        public void setHighlightColors(Color... var1) {
        }

        @Override
        public void setAlignment(Alignment var1) {
        }

        @Override
        public float getOpacity() {
            return 1f;
        }

        @Override
        public void setOpacity(float var1) {
        }

        @Override
        public void italicize() {
        }

        @Override
        public void italicize(float var1) {
        }

        @Override
        public void unitalicize() {
        }

        @Override
        public PositionAPI autoSizeToWidth(float var1) {
            return position;
        }

        @Override
        public void flash(float var1, float var2) {
        }

        @Override
        public void render(float var1) {
        }

        @Override
        public void advance(float var1) {
        }

        @Override
        public void setHighlightOnMouseover(boolean var1) {
        }

        @Override
        public Color getColor() {
            return Color.WHITE;
        }

        @Override
        public void setColor(Color var1) {
        }

        public void blink(float in, float out) {
        }

        public boolean isBlinking() {
            return false;
        }

        public void stopBlinking() {
        }

        public Color getAdditiveColor() {
            return null;
        }

        public void setAdditiveColor(Color color) {
        }

        public Color getBackgroundColor() {
            return null;
        }

        public void setBackgroundColor(Color color) {
        }

        public UIPanelAPI getParent() {
            return null;
        }

        public float getX() {
            return position.getX();
        }

        public float getY() {
            return position.getY();
        }

        public float getWidth() {
            return position.getWidth();
        }

        public float getHeight() {
            return position.getHeight();
        }

        public void focusLost() {
        }

        public void processInput(List<InputEventAPI> events) {
        }

        public void setParent2(UIPanelAPI parent) {
        }

        public void setPosition2(PositionAPI pos) {
        }
    }
}
