package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.backend.GlBackend;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntSupplier;

/**
 * 同上下文纪元内的无状态着色器程序共享缓存。
 * 仅对不含非采样器 {@code uniform} 的着色器共享 {@code programId}，避免跨管线写入自定义 uniform 互相污染；
 * 具备相同源码与采样器配置的多条管线（如仅模板/混合/颜色掩码不同的标准 2D 管线）复用同一程序句柄，消除冗余 {@code glUseProgram}。
 */
public final class ShaderProgramCache {

    private final Map<ProgramKey, Entry> entries = new HashMap<>();

    public @Nullable ProgramKey buildKeyIfShareable(final int contextEpoch,
                                                    final ShaderSource shader,
                                                    final int textureSlotCount) {
        Objects.requireNonNull(shader, "shader");
        if (!isStatelessSamplerOnly(shader.vertexSource(), shader.fragmentSource())) {
            return null;
        }
        return new ProgramKey(
                contextEpoch,
                shader.vertexSource(),
                shader.fragmentSource(),
                shader.textureSamplerUniforms(),
                shader.fragDataOutputs(),
                textureSlotCount
        );
    }

    /**
     * 获取或编译指定键对应的共享着色器程序。
     *
     * @return 若命中缓存返回已存在程序句柄（不触发 {@code compiler}）；未命中则调用 {@code compiler} 编译并登记。
     */
    int acquire(final ProgramKey key, final IntSupplier compiler, final boolean @Nullable [] compiledOut) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(compiler, "compiler");
        final Entry existing = entries.get(key);
        if (existing != null) {
            existing.refCount++;
            if (compiledOut != null && compiledOut.length > 0) {
                compiledOut[0] = false;
            }
            return existing.programId;
        }
        final int created = compiler.getAsInt();
        entries.put(key, new Entry(created));
        if (compiledOut != null && compiledOut.length > 0) {
            compiledOut[0] = true;
        }
        return created;
    }

    void release(final GlBackend backend, final @Nullable ProgramKey key) {
        if (key == null) {
            return;
        }
        final Entry entry = entries.get(key);
        if (entry == null) {
            return;
        }
        entry.refCount--;
        if (entry.refCount <= 0) {
            entries.remove(key);
            if (entry.programId != 0) {
                backend.deleteProgram(entry.programId);
            }
        }
    }

    /**
     * 上下文重建后丢弃旧纪元缓存条目（旧上下文对象已失效，不调用 {@code glDeleteProgram}）。
     */
    public void onContextRecreated() {
        entries.clear();
    }

    int cachedProgramCount() {
        return entries.size();
    }

    /**
     * 静态词法判定两段 GLSL 源码是否仅包含采样器类型（{@code sampler*}/{@code isampler*}/{@code usampler*}）
     * 的 {@code uniform} 声明，而不含任何可变状态 uniform（如 {@code mat4}/{@code vec4}/{@code float}）或 uniform block。
     */
    public static boolean isStatelessSamplerOnly(final @Nullable String vertexSource, final @Nullable String fragmentSource) {
        return hasOnlySamplerUniforms(vertexSource) && hasOnlySamplerUniforms(fragmentSource);
    }

    private static boolean hasOnlySamplerUniforms(final @Nullable String source) {
        if (source == null || source.isEmpty()) {
            return true;
        }
        final int len = source.length();
        int i = 0;
        while (i < len) {
            final char c = source.charAt(i);
            if (c == '/' && i + 1 < len) {
                final char next = source.charAt(i + 1);
                if (next == '/') {
                    i = skipLine(source, i + 2);
                    continue;
                }
                if (next == '*') {
                    i = skipBlockComment(source, i + 2);
                    continue;
                }
            }
            if (c == '#') {
                i = skipLine(source, i + 1);
                continue;
            }
            if (isIdentStart(c)) {
                final int start = i;
                i++;
                while (i < len && isIdentPart(source.charAt(i))) {
                    i++;
                }
                if (i - start == 7 && source.regionMatches(start, "uniform", 0, 7)) {
                    final int[] cursor = {i};
                    if (!isSamplerUniformDeclaration(source, cursor)) {
                        return false;
                    }
                    i = cursor[0];
                }
                continue;
            }
            i++;
        }
        return true;
    }

    private static boolean isSamplerUniformDeclaration(final String source, final int[] cursor) {
        final int len = source.length();
        while (cursor[0] < len) {
            skipWhitespaceAndComments(source, cursor);
            if (cursor[0] >= len) {
                return false;
            }
            final char c = source.charAt(cursor[0]);
            if (!isIdentStart(c)) {
                return false;
            }
            final int start = cursor[0];
            cursor[0]++;
            while (cursor[0] < len && isIdentPart(source.charAt(cursor[0]))) {
                cursor[0]++;
            }
            final String token = source.substring(start, cursor[0]);
            if ("layout".equals(token)) {
                skipWhitespaceAndComments(source, cursor);
                if (cursor[0] < len && source.charAt(cursor[0]) == '(') {
                    if (!skipBalancedParens(source, cursor)) {
                        return false;
                    }
                }
                continue;
            }
            if (isUniformQualifier(token)) {
                continue;
            }
            return isSamplerType(token);
        }
        return false;
    }

    private static boolean isUniformQualifier(final String token) {
        return switch (token) {
            case "lowp", "mediump", "highp", "flat", "smooth", "noperspective",
                 "centroid", "sample", "invariant", "precise", "coherent",
                 "volatile", "restrict", "readonly", "writeonly" ->
                true;
            default -> false;
        };
    }

    private static boolean isSamplerType(final String token) {
        return switch (token) {
            case "sampler1D", "sampler2D", "sampler3D", "samplerCube", "sampler2DRect",
                 "sampler1DArray", "sampler2DArray", "samplerCubeArray", "samplerBuffer",
                 "sampler2DMS", "sampler2DMSArray",
                 "sampler1DShadow", "sampler2DShadow", "samplerCubeShadow", "sampler2DRectShadow",
                 "sampler1DArrayShadow", "sampler2DArrayShadow", "samplerCubeArrayShadow",
                 "isampler1D", "isampler2D", "isampler3D", "isamplerCube", "isampler2DRect",
                 "isampler1DArray", "isampler2DArray", "isamplerCubeArray", "isamplerBuffer",
                 "isampler2DMS", "isampler2DMSArray",
                 "usampler1D", "usampler2D", "usampler3D", "usamplerCube", "usampler2DRect",
                 "usampler1DArray", "usampler2DArray", "usamplerCubeArray", "usamplerBuffer",
                 "usampler2DMS", "usampler2DMSArray",
                 "samplerExternalOES" ->
                true;
            default -> false;
        };
    }

    private static void skipWhitespaceAndComments(final String source, final int[] cursor) {
        final int len = source.length();
        int i = cursor[0];
        while (i < len) {
            final char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len) {
                final char next = source.charAt(i + 1);
                if (next == '/') {
                    i = skipLine(source, i + 2);
                    continue;
                }
                if (next == '*') {
                    i = skipBlockComment(source, i + 2);
                    continue;
                }
            }
            break;
        }
        cursor[0] = i;
    }

    private static boolean skipBalancedParens(final String source, final int[] cursor) {
        final int len = source.length();
        int depth = 0;
        int i = cursor[0];
        while (i < len) {
            final char c = source.charAt(i);
            if (c == '/' && i + 1 < len) {
                final char next = source.charAt(i + 1);
                if (next == '/') {
                    i = skipLine(source, i + 2);
                    continue;
                }
                if (next == '*') {
                    i = skipBlockComment(source, i + 2);
                    continue;
                }
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    cursor[0] = i + 1;
                    return true;
                }
            }
            i++;
        }
        cursor[0] = len;
        return false;
    }

    private static int skipLine(final String source, int i) {
        final int len = source.length();
        while (i < len && source.charAt(i) != '\n') {
            i++;
        }
        return i < len ? i + 1 : len;
    }

    private static int skipBlockComment(final String source, int i) {
        final int len = source.length();
        while (i + 1 < len) {
            if (source.charAt(i) == '*' && source.charAt(i + 1) == '/') {
                return i + 2;
            }
            i++;
        }
        return len;
    }

    private static boolean isIdentStart(final char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(final char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }

    public record ProgramKey(
            int contextEpoch,
            String vertexSource,
            String fragmentSource,
            List<String> textureSamplerUniforms,
            List<String> fragDataOutputs,
            int textureSlotCount
    ) {
    }

    private static final class Entry {

        final int programId;
        int       refCount = 1;

        Entry(final int programId) {
            this.programId = programId;
        }

    }

}
