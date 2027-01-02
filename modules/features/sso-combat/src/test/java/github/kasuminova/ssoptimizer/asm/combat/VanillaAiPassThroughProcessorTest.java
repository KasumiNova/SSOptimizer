package github.kasuminova.ssoptimizer.asm.combat;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VanillaAiPassThroughProcessorTest {

    private static final String BRIDGE_OWNER    = "github/kasuminova/ssoptimizer/asm/combat/VanillaAiPassThroughProcessorTest$TestBridge";
    private static final String TARGET_INTERNAL = "github/kasuminova/ssoptimizer/asm/combat/SyntheticVanillaAi";
    private static final String TARGET_DOTTED   = "github.kasuminova.ssoptimizer.asm.combat.SyntheticVanillaAi";

    public interface SyntheticAdvance { void advance(float amount); }

    public static final class TestBridge {

        static final List<String> EVENTS = new ArrayList<>();

        static int nextToken = 10;

        static @Nullable SyntheticAdvance registeredInstance;

        public static int onVanillaAiEnter() {
            final int token = nextToken++;
            EVENTS.add("enter:" + token);
            return token;
        }

        public static void onVanillaAiExit(final int token) {
            EVENTS.add("exit:" + token);
        }

        public static void register(final SyntheticAdvance instance) {
            registeredInstance = instance;
        }

    }

    @Test
    void processorWrapsAllReturnsAndExceptionEscapeWithPairedExitCalls() throws Exception {
        final byte[] raw;
        try (InputStream in = VanillaAiPassThroughProcessorTest.class.getResourceAsStream("SyntheticVanillaAi.class")) {
            assertNotNull(in);
            raw = in.readAllBytes();
        }

        final VanillaAiPassThroughProcessor processor = new VanillaAiPassThroughProcessor(Set.of(TARGET_INTERNAL), BRIDGE_OWNER);
        final byte[] transformed = processor.process(raw);
        assertNotNull(transformed);

        TestBridge.registeredInstance = null;
        final ClassLoader isolatedLoader = new ClassLoader(VanillaAiPassThroughProcessorTest.class.getClassLoader()) {

            @Override
            protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                if (TARGET_DOTTED.equals(name)) {
                    final Class<?> loaded = findLoadedClass(name);
                    if (loaded != null) {
                        return loaded;
                    }
                    final Class<?> defined = defineClass(name, transformed, 0, transformed.length);
                    if (resolve) {
                        resolveClass(defined);
                    }
                    return defined;
                }
                return super.loadClass(name, resolve);
            }

        };
        Class.forName(TARGET_DOTTED, true, isolatedLoader);
        final SyntheticAdvance runner = TestBridge.registeredInstance;
        assertNotNull(runner);

        TestBridge.EVENTS.clear();
        TestBridge.nextToken = 10;
        runner.advance(0.0f);
        assertEquals(List.of("enter:10", "exit:10"), TestBridge.EVENTS);

        TestBridge.EVENTS.clear();
        runner.advance(1.0f);
        assertEquals(List.of("enter:11", "exit:11"), TestBridge.EVENTS);

        TestBridge.EVENTS.clear();
        runner.advance(2.0f);
        assertEquals(List.of("enter:12", "exit:12"), TestBridge.EVENTS);

        TestBridge.EVENTS.clear();
        assertThrows(IllegalStateException.class, () -> runner.advance(-1.0f));
        assertEquals(List.of("enter:13", "exit:13"), TestBridge.EVENTS);
    }

}
