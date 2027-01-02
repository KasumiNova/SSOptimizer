package github.kasuminova.ssoglib.render.direct;

final class DirectMrtShaders {

    private DirectMrtShaders() {
    }

    static final String STENCIL_VERT = """
            #version 330 core

            layout(location = 0) in vec2 aLocalPos;

            uniform vec4 uOrtho;
            uniform vec4 uShipXform;

            void main() {
                vec2 worldPos = vec2(
                        uShipXform.x + aLocalPos.x * uShipXform.z - aLocalPos.y * uShipXform.w,
                        uShipXform.y + aLocalPos.x * uShipXform.w + aLocalPos.y * uShipXform.z);
                gl_Position = vec4(
                        (worldPos.x - uOrtho.x) * uOrtho.z - 1.0,
                        (worldPos.y - uOrtho.y) * uOrtho.w - 1.0,
                        0.0,
                        1.0);
            }
            """;

    static final String STENCIL_FRAG = """
            #version 330 core

            void main() {
            }
            """;

    static final String INSTANCED_VERT = """
            #version 330 core

            layout(location = 0) in vec4 aGeo0;
            layout(location = 1) in vec4 aGeo1;
            layout(location = 2) in vec4 aUvRect;
            layout(location = 3) in vec4 aMatTint;
            layout(location = 4) in vec2 aNormParams;
            layout(location = 5) in uvec2 aTexIndices;

            uniform vec4 uOrtho;

            out vec2 vUv;
            flat out vec4 vMatTint;
            flat out vec4 vNormMat;
            flat out vec2 vNormParams;
            flat out uvec2 vTexIndices;

            void main() {
                float s = float((gl_VertexID >> 1) & 1);
                float t = float(gl_VertexID & 1);

                vec2 pivot = aGeo0.xy;
                vec2 size = aGeo0.zw;
                vec2 center = aGeo1.xy;
                float spriteRad = aGeo1.z;
                float normRad = aGeo1.w;

                vec2 local = vec2(-center.x + s * size.x, -center.y + t * size.y);
                float c = cos(spriteRad);
                float sn = sin(spriteRad);
                vec2 worldPos = pivot + vec2(local.x * c - local.y * sn, local.x * sn + local.y * c);

                gl_Position = vec4(
                        (worldPos.x - uOrtho.x) * uOrtho.z - 1.0,
                        (worldPos.y - uOrtho.y) * uOrtho.w - 1.0,
                        0.0,
                        1.0);
                vUv = vec2(aUvRect.x + s * aUvRect.z, aUvRect.y + t * aUvRect.w);
                vMatTint = aMatTint;

                float flipH = (size.x < 0.0) ? -1.0 : 1.0;
                float flipV = (size.y < 0.0) ? -1.0 : 1.0;
                float nRad = -normRad;
                float nc = cos(nRad);
                float ns = sin(nRad);
                vNormMat = vec4(nc * flipH, -ns * flipV, ns * flipH, nc * flipV);

                vNormParams = aNormParams;
                vTexIndices = aTexIndices;
            }
            """;

    private static final String MRT_FRAG_BODY = """
            void main() {
                uint baseIdx = vTexIndices.x & 0xFFFFu;
                uint matIdx = (vTexIndices.x >> 16u) & 0xFFFFu;
                uint normIdx = vTexIndices.y & 0xFFFFu;
                uint surfIdx = (vTexIndices.y >> 16u) & 0xFFFFu;

                vec4 baseCol = sampleTex(baseIdx, vUv);
                float oneMinusFlatness = vNormParams.x;
                float normSurfAlpha = vNormParams.y;

                if (matIdx != 0xFFFFu) {
                    vec4 matCol = sampleTex(matIdx, vUv);
                    oMaterial = vec4(matCol.rgb * vMatTint.rgb, matCol.a * vMatTint.a);
                } else {
                    oMaterial = vec4(baseCol.rgb * vMatTint.rgb, baseCol.a * vMatTint.a);
                }

                if (normIdx == 0xFFFFu || oneMinusFlatness < -0.5) {
                    oNormal = vec4(0.5, 0.5, 0.5, baseCol.a * normSurfAlpha);
                } else {
                    vec4 normCol = sampleTex(normIdx, vUv);
                    vec3 vc = normCol.rgb * 2.0 - 1.0;
                    vec2 rot = vec2(
                            vc.x * vNormMat.x + vc.y * vNormMat.y,
                            vc.x * vNormMat.z + vc.y * vNormMat.w);
                    if (abs(oneMinusFlatness - 1.0) > 0.00001) {
                        vec3 rawNorm = vec3(rot * oneMinusFlatness, vc.z);
                        float normLenSq = dot(rawNorm, rawNorm);
                        vec3 n = (normLenSq > 1e-10 ? rawNorm * inversesqrt(normLenSq) : vec3(0.0, 0.0, 1.0)) * 0.5 + 0.5;
                        oNormal = vec4(n, normCol.a * normSurfAlpha);
                    } else {
                        oNormal = vec4(rot * 0.5 + 0.5, normCol.b, normCol.a * normSurfAlpha);
                    }
                }

                if (surfIdx != 0xFFFFu) {
                    vec4 surfCol = sampleTex(surfIdx, vUv);
                    oSurface = vec4(surfCol.rgb, surfCol.a * normSurfAlpha);
                } else {
                    oSurface = vec4(0.0, 0.0, 0.0, baseCol.a * normSurfAlpha);
                }
            }
            """;

    static String buildBindlessFrag(boolean useCore43, boolean useCore42, int ssboBindingSlot) {
        StringBuilder sb = new StringBuilder(1536);
        if (useCore43) {
            sb.append("#version 430 core\n");
            sb.append("#extension GL_ARB_bindless_texture : require\n\n");
        } else if (useCore42) {
            sb.append("#version 420 core\n");
            sb.append("#extension GL_ARB_shader_storage_buffer_object : require\n");
            sb.append("#extension GL_ARB_bindless_texture : require\n\n");
        } else {
            sb.append("#version 330 core\n");
            sb.append("#extension GL_ARB_shader_storage_buffer_object : require\n");
            sb.append("#extension GL_ARB_shading_language_420pack : require\n");
            sb.append("#extension GL_ARB_bindless_texture : require\n\n");
        }
        sb.append("layout(std430, binding = ").append(ssboBindingSlot)
                .append(") readonly buffer TextureHandleBlock {\n");
        sb.append("    uvec2 uHandles[];\n");
        sb.append("};\n\n");
        sb.append("""
                in vec2 vUv;
                flat in vec4 vMatTint;
                flat in vec4 vNormMat;
                flat in vec2 vNormParams;
                flat in uvec2 vTexIndices;

                layout(location = 0) out vec4 oMaterial;
                layout(location = 1) out vec4 oNormal;
                layout(location = 2) out vec4 oSurface;

                vec4 sampleTex(uint idx, vec2 uv) {
                    return texture(sampler2D(uHandles[idx]), uv);
                }

                """);
        sb.append(MRT_FRAG_BODY);
        return sb.toString();
    }

    static String buildSlottedFrag(int slotCount) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("#version 330 core\n\n");
        for (int i = 0; i < slotCount; i++) {
            sb.append("uniform sampler2D uTex").append(i).append(";\n");
        }
        sb.append("""

                in vec2 vUv;
                flat in vec4 vMatTint;
                flat in vec4 vNormMat;
                flat in vec2 vNormParams;
                flat in uvec2 vTexIndices;

                layout(location = 0) out vec4 oMaterial;
                layout(location = 1) out vec4 oNormal;
                layout(location = 2) out vec4 oSurface;

                vec4 sampleTex(uint idx, vec2 uv) {
                    int s = int(idx);
                """);
        appendBinarySearch(sb, 0, slotCount, 4);
        sb.append("}\n\n");
        sb.append(MRT_FRAG_BODY);
        return sb.toString();
    }

    private static void appendBinarySearch(StringBuilder sb, int lo, int hi, int indent) {
        int count = hi - lo;
        if (count <= 1) {
            appendIndent(sb, indent);
            sb.append("return texture(uTex").append(lo).append(", uv);\n");
            return;
        }
        if (count == 2) {
            appendIndent(sb, indent);
            sb.append("return (s == ").append(lo).append(") ? texture(uTex").append(lo)
                    .append(", uv) : texture(uTex").append(lo + 1).append(", uv);\n");
            return;
        }
        int mid = lo + (count >>> 1);
        appendIndent(sb, indent);
        sb.append("if (s < ").append(mid).append(") {\n");
        appendBinarySearch(sb, lo, mid, indent + 4);
        appendIndent(sb, indent);
        sb.append("}\n");
        appendBinarySearch(sb, mid, hi, indent);
    }

    private static void appendIndent(StringBuilder sb, int spaces) {
        for (int i = 0; i < spaces; i++) {
            sb.append(' ');
        }
    }

}
