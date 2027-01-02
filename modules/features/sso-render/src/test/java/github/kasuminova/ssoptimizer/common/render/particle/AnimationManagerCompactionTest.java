package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.anim.Animation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnimationManagerCompactionTest {

    @Test
    void compactRemovedAndFinishedPreservesOrderAndSkipsFinishedForRemoved() {
        List<Animation> animations = new ArrayList<>();
        List<Animation> removing = new ArrayList<>();
        List<String> events = new ArrayList<>();

        // 同时覆盖小集合 (<= 4) 与大集合 (> 4) 两条分支
        for (int removeCount : new int[] {0, 2, 7}) {
            animations.clear();
            removing.clear();
            events.clear();

            List<StubAnimation> all = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                boolean done = (i % 3 == 0);
                StubAnimation anim = new StubAnimation("a" + i, done, events, null);
                all.add(anim);
                animations.add(anim);
            }
            for (int i = 0; i < removeCount; i++) {
                // 刻意覆盖同时 isDone() 的元素，验证移除后不得触发 finished()
                removing.add(all.get(i * 2));
            }
            List<Animation> expectedKept = new ArrayList<>();
            List<String> expectedFinished = new ArrayList<>();
            for (StubAnimation anim : all) {
                if (removing.contains(anim)) {
                    continue;
                }
                if (anim.done) {
                    expectedFinished.add(anim.name);
                } else {
                    expectedKept.add(anim);
                }
            }

            ParticleParallelCoordinator.compactRemovedAndFinished(animations, removing);

            assertTrue(removing.isEmpty());
            assertEquals(expectedKept, animations, "removeCount=" + removeCount);
            assertEquals(expectedFinished, events, "removeCount=" + removeCount);
        }
    }

    @Test
    void finishedCallbackMutatingRemovingOrClearingAnimationsIsHandledSafely() {
        List<Animation> animations = new ArrayList<>();
        List<Animation> removing = new ArrayList<>();
        List<String> events = new ArrayList<>();

        StubAnimation keep = new StubAnimation("keep", false, events, null);
        StubAnimation deferredRemove = new StubAnimation("deferred", false, events, null);
        StubAnimation trigger = new StubAnimation("trigger", true, events, () -> removing.add(deferredRemove));
        StubAnimation initialRemoved = new StubAnimation("initialRemoved", true, events, null);

        animations.add(initialRemoved);
        animations.add(trigger);
        animations.add(deferredRemove);
        animations.add(keep);
        removing.add(initialRemoved);

        ParticleParallelCoordinator.compactRemovedAndFinished(animations, removing);

        // trigger.finished() 中新增进 removing 的元素必须保留到下一帧，不得在当前帧被误清空
        assertEquals(List.of(deferredRemove), removing);
        assertEquals(List.of(deferredRemove, keep), animations);
        assertEquals(List.of("trigger"), events);

        // finished() 中清空 animations 时应安全退出不越界
        List<Animation> clearCase = new ArrayList<>();
        StubAnimation clearing = new StubAnimation("clearing", true, events, clearCase::clear);
        clearCase.add(clearing);
        clearCase.add(keep);
        ParticleParallelCoordinator.compactFinished(clearCase);
        assertTrue(clearCase.isEmpty());
    }

    @Test
    void nestedCompactRemovedAndFinishedDoesNotCorruptOuterLookup() {
        List<String> outerEvents = new ArrayList<>();
        List<String> innerEvents = new ArrayList<>();

        List<Animation> innerAnims = new ArrayList<>();
        List<Animation> innerRemoving = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            StubAnimation a = new StubAnimation("in" + i, false, innerEvents, null);
            innerAnims.add(a);
            if (i < 6) {
                innerRemoving.add(a);
            }
        }

        List<Animation> outerAnims = new ArrayList<>();
        List<Animation> outerRemoving = new ArrayList<>();
        StubAnimation nestedTrigger = new StubAnimation("outerTrigger", true, outerEvents,
                () -> ParticleParallelCoordinator.compactRemovedAndFinished(innerAnims, innerRemoving));
        outerAnims.add(nestedTrigger);
        for (int i = 0; i < 10; i++) {
            StubAnimation a = new StubAnimation("out" + i, true, outerEvents, null);
            outerAnims.add(a);
            if (i < 6) {
                outerRemoving.add(a);
            }
        }

        ParticleParallelCoordinator.compactRemovedAndFinished(outerAnims, outerRemoving);

        assertEquals(2, innerAnims.size());
        assertTrue(innerRemoving.isEmpty());
        assertTrue(outerRemoving.isEmpty());
        // outerRemoving 中的 6 个元素虽 isDone=true，但因外层查找表未遭内层破坏，绝不会触发 finished()
        assertEquals(List.of("outerTrigger", "out6", "out7", "out8", "out9"), outerEvents);
        assertTrue(outerAnims.isEmpty());
    }

    private static final class StubAnimation implements Animation {

        final String       name;
        final boolean      done;
        final List<String> events;

        final @Nullable Runnable onFinish;

        StubAnimation(String name, boolean done, List<String> events, @Nullable Runnable onFinish) {
            this.name = name;
            this.done = done;
            this.events = events;
            this.onFinish = onFinish;
        }

        @Override
        public void advance(float amount) {
        }

        @Override
        public void started() {
        }

        @Override
        public void finished() {
            events.add(name);
            if (onFinish != null) {
                onFinish.run();
            }
        }

        @Override
        public boolean isDone() {
            return done;
        }

    }

}
