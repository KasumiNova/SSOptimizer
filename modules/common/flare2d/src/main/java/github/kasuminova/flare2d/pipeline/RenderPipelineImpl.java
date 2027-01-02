package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.backend.GlBackend;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL20;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class RenderPipelineImpl implements RenderPipeline {

    private final GlBackend backend;

    private final RenderPipelineDescriptor     descriptor;
    private final @Nullable ShaderProgramCache programCache;
    private final Map<String, Integer>         uniformLocations = new HashMap<>();

    private boolean ready;
    private int     programId;

    private ShaderProgramCache.@Nullable ProgramKey sharedProgramKey;

    private boolean lastPrepareBoundProgram;
    private int     vaoId;
    private int     preparedContextEpoch;
    private int     boundVertexBufferId;
    private long    boundBaseByteOffset = -1L;

    private final Map<String, Integer> fallbackUniformLocations = new HashMap<>();

    private boolean fallbackReady;
    private int     fallbackProgramId;
    private int     fallbackPreparedContextEpoch;

    RenderPipelineImpl(final GlBackend backend,
                       final RenderPipelineDescriptor descriptor,
                       final @Nullable ShaderProgramCache programCache) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        this.programCache = programCache;
    }

    @Override
    public RenderPipelineDescriptor descriptor() {
        return descriptor;
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public int programId() {
        return programId;
    }

    @Override
    public int vaoId() {
        return vaoId;
    }

    @Override
    public int preparedContextEpoch() {
        return preparedContextEpoch;
    }

    @Override
    public boolean lastPrepareBoundProgram() {
        return lastPrepareBoundProgram;
    }

    @Override
    public int uniformLocation(final String name) {
        Objects.requireNonNull(name, "name");
        if (!ready || programId == 0) {
            throw new IllegalStateException("管线尚未就绪，无法查询 uniform: " + descriptor.name() + "." + name);
        }
        final Integer cached = uniformLocations.get(name);
        if (cached != null) {
            return cached;
        }
        final int location = backend.getUniformLocation(programId, name);
        uniformLocations.put(name, location);
        return location;
    }

    @Override
    public boolean prepare(final int vertexBufferId, final long baseByteOffset, final int contextEpoch) {
        if (ready
                && preparedContextEpoch == contextEpoch
                && boundVertexBufferId == vertexBufferId
                && boundBaseByteOffset == baseByteOffset) {
            lastPrepareBoundProgram = false;
            return false;
        }
        if (!ready || preparedContextEpoch != contextEpoch) {
            compileAndInitialize(vertexBufferId, baseByteOffset, contextEpoch);
            return true;
        }
        lastPrepareBoundProgram = false;
        descriptor.vertexLayout().applyToVao(backend, vaoId, vertexBufferId, baseByteOffset);
        boundVertexBufferId = vertexBufferId;
        boundBaseByteOffset = baseByteOffset;
        return true;
    }

    private void compileAndInitialize(final int vertexBufferId, final long baseByteOffset, final int contextEpoch) {
        if (ready && preparedContextEpoch != contextEpoch) {
            if (vaoId != 0) {
                backend.deleteVertexArray(vaoId);
                vaoId = 0;
            }
            if (sharedProgramKey != null && programCache != null) {
                programCache.release(backend, sharedProgramKey);
                sharedProgramKey = null;
                programId = 0;
            } else if (programId != 0) {
                backend.deleteProgram(programId);
                programId = 0;
            }
            ready = false;
        }
        final ShaderSource shader = descriptor.shader();
        final ShaderProgramCache.ProgramKey cacheKey = programCache != null
                ? programCache.buildKeyIfShareable(contextEpoch, shader, descriptor.textureSlotCount())
                : null;
        int createdProgram = 0;
        int createdVao = 0;
        boolean acquiredFromCache = false;
        boolean boundProgram = false;
        boolean boundVao = false;
        boolean succeeded = false;
        try {
            if (cacheKey != null && programCache != null) {
                final boolean[] compiledOut = new boolean[1];
                createdProgram = programCache.acquire(cacheKey, () -> compileAndBindNewProgram(shader), compiledOut);
                acquiredFromCache = true;
                boundProgram = compiledOut[0];
            } else {
                createdProgram = compileAndBindNewProgram(shader);
                boundProgram = true;
            }

            createdVao = backend.createVertexArray();
            boundVao = true;
            descriptor.vertexLayout().applyToVao(backend, createdVao, vertexBufferId, baseByteOffset);

            uniformLocations.clear();
            programId = createdProgram;
            sharedProgramKey = cacheKey;
            lastPrepareBoundProgram = boundProgram;
            vaoId = createdVao;
            preparedContextEpoch = contextEpoch;
            boundVertexBufferId = vertexBufferId;
            boundBaseByteOffset = baseByteOffset;
            ready = true;
            succeeded = true;
        } finally {
            if (!succeeded) {
                if (boundVao) {
                    backend.bindVertexArray(0);
                }
                if (createdVao != 0) {
                    backend.deleteVertexArray(createdVao);
                }
                if (boundProgram) {
                    backend.useProgram(0);
                }
                if (acquiredFromCache && programCache != null) {
                    programCache.release(backend, cacheKey);
                } else if (createdProgram != 0) {
                    backend.deleteProgram(createdProgram);
                }
            }
        }
    }

    private int compileAndBindNewProgram(final ShaderSource shader) {
        int vertexShader = 0;
        int fragmentShader = 0;
        int createdProgram = 0;
        boolean boundProgram = false;
        boolean succeeded = false;
        try {
            vertexShader = backend.compileShader(GL20.GL_VERTEX_SHADER, shader.vertexSource());
            fragmentShader = backend.compileShader(GL20.GL_FRAGMENT_SHADER, shader.fragmentSource());
            createdProgram = backend.linkProgram(vertexShader, fragmentShader, shader.fragDataOutputs());
            backend.useProgram(createdProgram);
            boundProgram = true;
            bindTextureSamplerUniforms(createdProgram, shader.textureSamplerUniforms(), descriptor.textureSlotCount());
            succeeded = true;
            return createdProgram;
        } finally {
            if (vertexShader != 0) {
                backend.deleteShader(vertexShader);
            }
            if (fragmentShader != 0) {
                backend.deleteShader(fragmentShader);
            }
            if (!succeeded) {
                if (boundProgram) {
                    backend.useProgram(0);
                }
                if (createdProgram != 0) {
                    backend.deleteProgram(createdProgram);
                }
            }
        }
    }

    private void bindTextureSamplerUniforms(final int program,
                                            final List<String> explicitUniforms,
                                            final int textureSlotCount) {
        if (!explicitUniforms.isEmpty()) {
            for (int i = 0; i < explicitUniforms.size(); i++) {
                final int loc = backend.getUniformLocation(program, explicitUniforms.get(i));
                if (loc >= 0) {
                    backend.uniform1i(loc, i);
                }
            }
            return;
        }
        for (int i = 0; i < textureSlotCount; i++) {
            final int loc = backend.getUniformLocation(program, "uTextures[" + i + "]");
            if (loc >= 0) {
                backend.uniform1i(loc, i);
            }
        }
    }

    @Override
    public boolean prepareFallbackGl21(final int contextEpoch) {
        if (fallbackReady && fallbackPreparedContextEpoch == contextEpoch && fallbackProgramId != 0) {
            return false;
        }
        final ShaderSource shader = descriptor.shader();
        final String fallbackVert = shader.fallbackVertexSource();
        final String fallbackFrag = shader.fallbackFragmentSource();
        if (fallbackVert == null || fallbackFrag == null) {
            throw new IllegalStateException("管线未提供 GL 2.1 兼容着色器源码: " + descriptor.name());
        }
        int vertexShader = 0;
        int fragmentShader = 0;
        int createdProgram = 0;
        boolean boundProgram = false;
        boolean succeeded = false;
        try {
            vertexShader = backend.compileShader(GL20.GL_VERTEX_SHADER, fallbackVert);
            fragmentShader = backend.compileShader(GL20.GL_FRAGMENT_SHADER, fallbackFrag);
            createdProgram = backend.linkProgram(
                    vertexShader, fragmentShader, shader.fragDataOutputs(), shader.attributeBindings());
            backend.useProgram(createdProgram);
            boundProgram = true;
            bindTextureSamplerUniforms(createdProgram, shader.textureSamplerUniforms(), descriptor.textureSlotCount());
            fallbackUniformLocations.clear();
            fallbackProgramId = createdProgram;
            fallbackPreparedContextEpoch = contextEpoch;
            fallbackReady = true;
            succeeded = true;
            return true;
        } finally {
            if (vertexShader != 0) {
                backend.deleteShader(vertexShader);
            }
            if (fragmentShader != 0) {
                backend.deleteShader(fragmentShader);
            }
            if (!succeeded) {
                if (boundProgram) {
                    backend.useProgram(0);
                }
                if (createdProgram != 0) {
                    backend.deleteProgram(createdProgram);
                }
            }
        }
    }

    @Override
    public boolean isFallbackReady() {
        return fallbackReady;
    }

    @Override
    public int fallbackProgramId() {
        return fallbackProgramId;
    }

    @Override
    public int fallbackUniformLocation(final String name) {
        Objects.requireNonNull(name, "name");
        if (!fallbackReady || fallbackProgramId == 0) {
            throw new IllegalStateException("GL 2.1 兼容管线尚未就绪，无法查询 uniform: " + descriptor.name() + "." + name);
        }
        final Integer cached = fallbackUniformLocations.get(name);
        if (cached != null) {
            return cached;
        }
        final int location = backend.getUniformLocation(fallbackProgramId, name);
        fallbackUniformLocations.put(name, location);
        return location;
    }

    @Override
    public void onContextRecreated() {
        ready = false;
        programId = 0;
        sharedProgramKey = null;
        lastPrepareBoundProgram = false;
        vaoId = 0;
        preparedContextEpoch = 0;
        boundVertexBufferId = 0;
        boundBaseByteOffset = -1L;
        uniformLocations.clear();
        fallbackReady = false;
        fallbackProgramId = 0;
        fallbackPreparedContextEpoch = 0;
        fallbackUniformLocations.clear();
    }

    @Override
    public void close() {
        if (vaoId != 0) {
            backend.deleteVertexArray(vaoId);
            vaoId = 0;
        }
        if (sharedProgramKey != null && programCache != null) {
            programCache.release(backend, sharedProgramKey);
            sharedProgramKey = null;
            programId = 0;
        } else if (programId != 0) {
            backend.deleteProgram(programId);
            programId = 0;
        }
        if (fallbackProgramId != 0) {
            backend.deleteProgram(fallbackProgramId);
            fallbackProgramId = 0;
        }
        ready = false;
        lastPrepareBoundProgram = false;
        preparedContextEpoch = 0;
        boundVertexBufferId = 0;
        boundBaseByteOffset = -1L;
        uniformLocations.clear();
        fallbackReady = false;
        fallbackPreparedContextEpoch = 0;
        fallbackUniformLocations.clear();
    }

}
