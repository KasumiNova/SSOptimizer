package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.util.buffer.BufferSnapshotPool;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.ContextCapabilities;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.IntSupplier;

public final class UniformLookup {

    // sso-audit:ignore-field-alignment
    public static final String NS_ATTRIB                          = "\0a:";
    public static final String NS_UNIFORM_BLOCK                   = "\0ub:";
    public static final String NS_FRAG_DATA_LOCATION              = "\0fdl:";
    public static final String NS_FRAG_DATA_INDEX                 = "\0fdi:";
    public static final String NS_SUBROUTINE_INDEX                = "\0si:";
    public static final String NS_SUBROUTINE_UNIFORM              = "\0su:";
    public static final String NS_PROGRAM_RESOURCE_INDEX          = "\0pri:";
    public static final String NS_PROGRAM_RESOURCE_LOCATION       = "\0prl:";
    public static final String NS_PROGRAM_RESOURCE_LOCATION_INDEX = "\0prli:";

    private static final UniformLocations       LOCATIONS   = new UniformLocations();
    private static final ThreadLocal<IntBuffer> LINK_STATUS = ThreadLocal
            .withInitial(() -> DirectBufferPool.allocatePermanent(Integer.BYTES).asIntBuffer());

    private static volatile @Nullable ContextCapabilities capabilities;

    private UniformLookup() {
    }

    public static void clear() {
        capabilities = null;
        LOCATIONS.clear();
    }

    public static int created(int program) {
        if (program == 0) {
            return 0;
        }
        BridgeSupport.onSharedProgramCreated(program);
        if (!BridgeSupport.queue().isRenderThread()) {
            LOCATIONS.invalidate(program);
            return program;
        }
        observeCapabilities();
        LOCATIONS.created(program);
        return program;
    }

    public static int createdLinked(int program) {
        if (program == 0) {
            return 0;
        }
        BridgeSupport.onSharedProgramCreated(program);
        if (!BridgeSupport.queue().isRenderThread()) {
            LOCATIONS.invalidate(program);
            return program;
        }
        if (linked(program, observeCapabilities(), false)) {
            LOCATIONS.createdLinked(program);
        } else {
            LOCATIONS.created(program);
        }
        return program;
    }

    private static ContextCapabilities observeCapabilities() {
        return capabilities = org.lwjgl.opengl.GLContext.getCapabilities();
    }

    public static int core(int program, CharSequence name) {
        return lookupCharSequence(program, name.toString(), false);
    }

    public static int arb(int program, CharSequence name) {
        return lookupCharSequence(program, name.toString(), true);
    }

    public static int core(int program, ByteBuffer name) {
        return lookupByteBuffer(program, name, false);
    }

    public static int arb(int program, ByteBuffer name) {
        return lookupByteBuffer(program, name, true);
    }

    /**
     * 缓存链接期不变的着色器名称反射查询（attrib、UBO block、fragData、subroutine、programResource）。
     */
    public static int lookupNamed(final int program, final @Nullable String cacheKey, final IntSupplier blockingQuery) {
        if (program <= 0) {
            return -1;
        }
        if (cacheKey == null || !canUseNamedCache()) {
            return blockingQuery.getAsInt();
        }
        final int cached = LOCATIONS.findCached(program, cacheKey);
        if (cached != UniformLocations.CACHE_MISS) {
            return cached;
        }
        return LOCATIONS.resolve(program, cacheKey, blockingQuery);
    }

    public static int lookupNamedByteBuffer(final int program, final String keyPrefix,
                                            final ByteBuffer name, final IntSupplier blockingQuery) {
        if (program <= 0) {
            return -1;
        }
        final String ascii = asciiName(name);
        if (ascii == null || !canUseNamedCache()) {
            return blockingQuery.getAsInt();
        }
        final String cacheKey = keyPrefix + ascii;
        final int cached = LOCATIONS.findCached(program, cacheKey);
        if (cached != UniformLocations.CACHE_MISS) {
            return cached;
        }
        return LOCATIONS.resolve(program, cacheKey, blockingQuery);
    }

    private static boolean canUseNamedCache() {
        if (capabilities == null || !BridgeSupport.isMainRecordingThread()) {
            return false;
        }
        final RecordingContext ctx = BridgeSupport.recordingContext();
        return !ctx.auxNative && !ctx.vertexStream.hasOpenSegment() && !ctx.isRecordingDisplayList()
                && !BridgeSupport.isCompilingDisplayList();
    }

    private static @Nullable String asciiName(@Nullable ByteBuffer name) {
        if (name == null || !name.isDirect() || !name.hasRemaining() || name.get(name.limit() - 1) != 0) {
            return null;
        }
        int start = name.position();
        int end = start;
        for (; end < name.limit() - 1; end++) {
            byte b = name.get(end);
            if (b < 0) {
                return null;
            }
            if (b == 0) {
                break;
            }
        }
        return StandardCharsets.US_ASCII.decode(name.slice(start, end - start)).toString();
    }

    private static boolean canUseCache(@Nullable String key, boolean arb) {
        ContextCapabilities caps = capabilities;
        if (key == null || caps == null || !(arb ? caps.GL_ARB_shader_objects : caps.OpenGL20)
                || !BridgeSupport.isMainRecordingThread()) {
            return false;
        }
        RecordingContext ctx = BridgeSupport.recordingContext();
        return !ctx.auxNative && !ctx.vertexStream.hasOpenSegment() && !ctx.isRecordingDisplayList()
                && !BridgeSupport.isCompilingDisplayList();
    }

    private static int lookupCharSequence(int program, String key, boolean arb) {
        if (program <= 0) {
            return -1;
        }
        if (!canUseCache(key, arb)) {
            return queryCharSequence(program, key, arb);
        }
        final int cached = LOCATIONS.findCached(program, key);
        if (cached != UniformLocations.CACHE_MISS) {
            return cached;
        }
        return LOCATIONS.resolve(program, key, () -> queryCharSequence(program, key, arb));
    }

    private static int lookupByteBuffer(int program, ByteBuffer name, boolean arb) {
        if (program <= 0) {
            return -1;
        }
        final String key = asciiName(name);
        if (key == null || !canUseCache(key, arb)) {
            return queryByteBuffer(program, name, arb);
        }
        final int cached = LOCATIONS.findCached(program, key);
        if (cached != UniformLocations.CACHE_MISS) {
            return cached;
        }
        return LOCATIONS.resolve(program, key, () -> queryByteBuffer(program, name, arb));
    }

    private static int queryCharSequence(int program, String key, boolean arb) {
        return BridgeSupport.blockingGetResource(() -> arb
                ? org.lwjgl.opengl.ARBShaderObjects.glGetUniformLocationARB(program, key)
                : org.lwjgl.opengl.GL20.glGetUniformLocation(program, key));
    }

    private static int queryByteBuffer(int program, ByteBuffer name, boolean arb) {
        return BridgeSupport.blockingGetResource(() -> arb
                ? org.lwjgl.opengl.ARBShaderObjects.glGetUniformLocationARB(program, name)
                : org.lwjgl.opengl.GL20.glGetUniformLocation(program, name));
    }

    public static void delete(int program, Runnable operation) {
        LOCATIONS.invalidate(program);
        BridgeSupport.enqueue(() -> {
            try {
                operation.run();
            } finally {
                LOCATIONS.invalidate(program);
            }
        });
    }

    public static void link(int program, Runnable operation, boolean arb) {
        submit(new Link(program, arb, operation, null, null));
    }

    public static void binary(int program, ByteBuffer data, BridgeSupport.SnapshotCommand operation) {
        BufferSnapshotPool pool = BridgeSupport.snapshotPool();
        ByteBuffer snapshot = pool.snapshot(data);
        Link link;
        try {
            link = new Link(program, false, () -> operation.execute(snapshot), pool, snapshot);
        } catch (RuntimeException | Error failure) {
            pool.release(snapshot);
            throw failure;
        }
        submit(link);
    }

    private static void submit(Link link) {
        try {
            BridgeSupport.enqueue(link);
        } catch (RuntimeException | Error failure) {
            link.discard();
            throw failure;
        }
    }

    private static boolean linked(int program, ContextCapabilities caps, boolean preferArb) {
        IntBuffer status = LINK_STATUS.get();
        // 驱动遇到错误时保留输出缓冲原值，禁止沿用上一次链接的结果。
        status.put(0, 0);
        if (caps.OpenGL20 && (!preferArb || !caps.GL_ARB_shader_objects)) {
            org.lwjgl.opengl.GL20.glGetProgram(program, org.lwjgl.opengl.GL20.GL_LINK_STATUS, status);
        } else if (caps.GL_ARB_shader_objects) {
            org.lwjgl.opengl.ARBShaderObjects.glGetObjectParameterARB(
                    program, org.lwjgl.opengl.ARBShaderObjects.GL_OBJECT_LINK_STATUS_ARB, status);
        }
        return status.get(0) == org.lwjgl.opengl.GL11.GL_TRUE;
    }

    private static final class Link implements DiscardableGlCommand {

        private final int     program;
        private final boolean arb;
        private final boolean canQuery;

        private final UniformLocations.LinkToken token;

        private final Runnable operation;

        private final @Nullable BufferSnapshotPool pool;
        private final @Nullable ByteBuffer         snapshot;

        private boolean finished;

        Link(int program, boolean arb, Runnable operation,
             @Nullable BufferSnapshotPool pool, @Nullable ByteBuffer snapshot) {
            this.program = program;
            this.arb = arb;
            this.operation = operation;
            this.pool = pool;
            this.snapshot = snapshot;
            canQuery = !BridgeSupport.recordingContext().vertexStream.hasOpenSegment();
            token = LOCATIONS.recordLink(program);
        }

        @Override
        public void execute() {
            boolean queried = false;
            boolean success = false;
            try {
                LOCATIONS.beginLink(token);
                operation.run();
                if (canQuery && token.knownProgram() && BridgeSupport.queue().isRenderThread()) {
                    success = linked(program, observeCapabilities(), arb);
                    queried = true;
                }
            } finally {
                finish(queried, success);
            }
        }

        @Override
        public void discard() {
            if (!finished) {
                finish(false, false);
            }
        }

        private void finish(boolean queried, boolean linked) {
            finished = true;
            try {
                LOCATIONS.finishLink(token, queried, linked);
            } finally {
                if (pool != null && snapshot != null) {
                    pool.release(snapshot);
                }
            }
        }

    }

}
