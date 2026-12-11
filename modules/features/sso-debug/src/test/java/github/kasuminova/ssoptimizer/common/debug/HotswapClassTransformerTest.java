package github.kasuminova.ssoptimizer.common.debug;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HotswapClassTransformerTest {
    @Test
    void ignoresInitialClassLoadWhenClassBeingRedefinedIsNull() {
        final ClassLoader loader = HotswapClassTransformerTest.class.getClassLoader();
        final AtomicInteger calls = new AtomicInteger();
        final HotswapClassTransformer transformer = new HotswapClassTransformer(loader, (name, bytes) -> {
            calls.incrementAndGet();
            return new byte[]{9, 9, 9};
        });

        final byte[] result = transformer.transform(
                loader, "com/fs/starfarer/combat/entities/Ship", null, null, new byte[]{1, 2, 3});
        assertNull(result);
        assertEquals(0, calls.get());
    }

    @Test
    void skipsExcludedPrefixes() {
        final ClassLoader loader = HotswapClassTransformerTest.class.getClassLoader();
        final AtomicInteger calls = new AtomicInteger();
        final HotswapClassTransformer transformer = new HotswapClassTransformer(loader, (name, bytes) -> {
            calls.incrementAndGet();
            return new byte[]{9, 9};
        });

        final List<String> excludedClasses = List.of(
                "java/lang/String",
                "jdk/internal/misc/Unsafe",
                "sun/misc/Unsafe",
                "javax/swing/JPanel",
                "org/lwjgl/opengl/GL11",
                "org/spongepowered/asm/mixin/Mixins",
                "com/llamalad7/mixinextras/MixinExtrasBootstrap",
                "net/minecraft/launchwrapper/LaunchClassLoader",
                "com/gtnewhorizons/retrofuturabootstrap/RfbSystemClassLoader",
                "github/kasuminova/ssoptimizer/bridge/opengl/GL11",
                "github/kasuminova/ssoptimizer/util/io/AtomicFileWriter",
                "ssoptimizer/standalone/host/StandaloneTweaker"
        );

        for (String name : excludedClasses) {
            final byte[] result = transformer.transform(
                    loader, name, Object.class, null, new byte[]{1, 2, 3});
            assertNull(result, "排除前缀类不应被变换: " + name);
        }
        assertEquals(0, calls.get());
    }

    @Test
    void skipsDifferentClassLoader() throws Exception {
        final ClassLoader targetLoader = HotswapClassTransformerTest.class.getClassLoader();
        final AtomicInteger calls = new AtomicInteger();
        final HotswapClassTransformer transformer = new HotswapClassTransformer(targetLoader, (name, bytes) -> {
            calls.incrementAndGet();
            return new byte[]{42};
        });

        try (URLClassLoader otherLoader = new URLClassLoader(new URL[0], null)) {
            final byte[] result = transformer.transform(
                    otherLoader, "com/fs/starfarer/combat/entities/Ship", Object.class, null, new byte[]{1, 2, 3});
            assertNull(result);
            assertEquals(0, calls.get());
        }
    }

    @Test
    void appliesPipelineOnRedefineAndReturnsNullWhenUnchanged() {
        final ClassLoader loader = HotswapClassTransformerTest.class.getClassLoader();
        final byte[] input = new byte[]{1, 2, 3};
        final byte[] output = new byte[]{1, 2, 99};

        final HotswapClassTransformer transformer = new HotswapClassTransformer(loader, (name, bytes) -> {
            assertEquals("com/fs/starfarer/combat/entities/Ship", name);
            assertArrayEquals(input, bytes);
            return output;
        });

        final byte[] transformed = transformer.transform(
                loader, "com/fs/starfarer/combat/entities/Ship", Object.class, null, input);
        assertSame(output, transformed);

        // 内容完全一致的新数组也必须返回 null，避免无意义替换。
        transformer.updatePipeline((name, bytes) -> bytes.clone());
        assertNull(transformer.transform(
                loader, "com/fs/starfarer/combat/entities/Ship", Object.class, null, input));

        // 原引用直接返回时也必须返回 null。
        transformer.updatePipeline((name, bytes) -> bytes);
        assertNull(transformer.transform(
                loader, "com/fs/starfarer/combat/entities/Ship", Object.class, null, input));
    }

    @Test
    void preventsReentrancyWithinSameThread() {
        final ClassLoader loader = HotswapClassTransformerTest.class.getClassLoader();
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<HotswapClassTransformer> ref = new AtomicReference<>();
        final AtomicReference<byte[]> nestedResult = new AtomicReference<>(new byte[]{7});

        final HotswapClassTransformer transformer = new HotswapClassTransformer(loader, (name, bytes) -> {
            calls.incrementAndGet();
            final byte[] inner = ref.get().transform(
                    loader, "com/fs/starfarer/combat/entities/Other", Object.class, null, new byte[]{4, 5});
            nestedResult.set(inner);
            return new byte[]{8, 8};
        });
        ref.set(transformer);

        final byte[] outer = transformer.transform(
                loader, "com/fs/starfarer/combat/entities/Ship", Object.class, null, new byte[]{1, 2});
        assertArrayEquals(new byte[]{8, 8}, outer);
        assertNull(nestedResult.get());
        assertEquals(1, calls.get());
    }

    @Test
    void logsWarningAndReturnsNullWhenPipelineThrows() {
        final ClassLoader loader = HotswapClassTransformerTest.class.getClassLoader();
        final Logger logger = Logger.getLogger(HotswapClassTransformer.class);
        final List<LoggingEvent> captured = new ArrayList<>();
        final AppenderSkeleton appender = new AppenderSkeleton() {
            @Override
            protected void append(final LoggingEvent event) {
                captured.add(event);
            }

            @Override
            public void close() {
            }

            @Override
            public boolean requiresLayout() {
                return false;
            }
        };
        logger.addAppender(appender);
        try {
            final HotswapClassTransformer transformer = new HotswapClassTransformer(loader, (name, bytes) -> {
                throw new IllegalStateException("simulated failure");
            });

            final byte[] result = transformer.transform(
                    loader, "com/fs/starfarer/combat/entities/Ship", Object.class, null, new byte[]{1, 2, 3});
            assertNull(result);
            assertTrue(captured.stream().anyMatch(e ->
                    e.getLevel() == Level.WARN
                            && String.valueOf(e.getMessage()).contains("com/fs/starfarer/combat/entities/Ship")
                            && e.getThrowableInformation() != null),
                    "异常发生时必须输出 WARN 日志并保留异常堆栈");
        } finally {
            logger.removeAppender(appender);
        }
    }
}
