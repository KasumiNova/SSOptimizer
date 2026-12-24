package github.kasuminova.ssoglib.render;

public final class GlibShaderSources {
    private GlibShaderSources() {
    }

    public static final String MRT_BATCH_VERT = """
            #version 140

            in vec2 aPos;
            in vec2 aUv;
            in vec4 aMatTint;
            in vec4 aNormMat;
            in vec4 aFlags;

            uniform vec4 uOrtho;

            out vec2 vUv;
            out vec4 vMatTint;
            out vec4 vNormMat;
            flat out int vPackedSlots;
            out vec2 vNormParams;

            void main() {
                gl_Position = vec4(
                        (aPos.x - uOrtho.x) * uOrtho.z - 1.0,
                        (aPos.y - uOrtho.y) * uOrtho.w - 1.0,
                        0.0,
                        1.0);
                vUv = aUv;
                vMatTint = aMatTint;
                vNormMat = aNormMat;
                vPackedSlots = int(aFlags.x + 0.5);
                vNormParams = aFlags.yz;
            }
            """;

    public static final String MRT_BATCH_FRAG = """
            #version 140

            uniform sampler2D uTex0;
            uniform sampler2D uTex1;
            uniform sampler2D uTex2;
            uniform sampler2D uTex3;
            uniform sampler2D uTex4;
            uniform sampler2D uTex5;
            uniform sampler2D uTex6;
            uniform sampler2D uTex7;
            uniform sampler2D uTex8;
            uniform sampler2D uTex9;
            uniform sampler2D uTex10;
            uniform sampler2D uTex11;
            uniform sampler2D uTex12;
            uniform sampler2D uTex13;
            uniform sampler2D uTex14;
            uniform sampler2D uTex15;

            in vec2 vUv;
            in vec4 vMatTint;
            in vec4 vNormMat;
            flat in int vPackedSlots;
            in vec2 vNormParams;

            out vec4 oMaterial;
            out vec4 oNormal;
            out vec4 oSurface;

            vec4 sampleSlot(int s, vec2 uv) {
                if (s < 8) {
                    if (s < 4) {
                        if (s < 2) {
                            return (s == 0) ? texture(uTex0, uv) : texture(uTex1, uv);
                        }
                        return (s == 2) ? texture(uTex2, uv) : texture(uTex3, uv);
                    }
                    if (s < 6) {
                        return (s == 4) ? texture(uTex4, uv) : texture(uTex5, uv);
                    }
                    return (s == 6) ? texture(uTex6, uv) : texture(uTex7, uv);
                }
                if (s < 12) {
                    if (s < 10) {
                        return (s == 8) ? texture(uTex8, uv) : texture(uTex9, uv);
                    }
                    return (s == 10) ? texture(uTex10, uv) : texture(uTex11, uv);
                }
                if (s < 14) {
                    return (s == 12) ? texture(uTex12, uv) : texture(uTex13, uv);
                }
                return (s == 14) ? texture(uTex14, uv) : texture(uTex15, uv);
            }

            void main() {
                int baseSlot = vPackedSlots & 15;
                int matSlot = ((vPackedSlots >> 4) & 31) - 1;
                int normSlot = ((vPackedSlots >> 9) & 31) - 1;
                int surfSlot = ((vPackedSlots >> 14) & 31) - 1;

                vec4 baseCol = sampleSlot(baseSlot, vUv);
                float oneMinusFlatness = vNormParams.x;
                float normSurfAlpha = vNormParams.y;

                if (matSlot >= 0) {
                    vec4 matCol = sampleSlot(matSlot, vUv);
                    oMaterial = vec4(matCol.rgb * vMatTint.rgb, matCol.a * vMatTint.a);
                } else {
                    oMaterial = vec4(baseCol.rgb * vMatTint.rgb, baseCol.a * vMatTint.a);
                }

                if (normSlot < 0 || oneMinusFlatness < -0.5) {
                    oNormal = vec4(0.5, 0.5, 0.5, baseCol.a * normSurfAlpha);
                } else {
                    vec4 normCol = sampleSlot(normSlot, vUv);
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

                if (surfSlot >= 0) {
                    vec4 surfCol = sampleSlot(surfSlot, vUv);
                    oSurface = vec4(surfCol.rgb, surfCol.a * normSurfAlpha);
                } else {
                    oSurface = vec4(0.0, 0.0, 0.0, baseCol.a * normSurfAlpha);
                }
            }
            """;

    public static final String MRT_BARREL_VERT = """
            #version 130

            out vec2 vUv;
            out vec4 vColor;

            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
                vUv = gl_MultiTexCoord0.xy;
                vColor = gl_Color;
            }
            """;

    public static final String MRT_BARREL_FRAG = """
            #version 130

            uniform sampler2D uTexBase;
            uniform sampler2D uTexMat;
            uniform sampler2D uTexNorm;
            uniform sampler2D uTexSurf;
            uniform vec4 uNormMat;
            uniform vec4 uFlags;

            in vec2 vUv;
            in vec4 vColor;

            out vec4 oMaterial;
            out vec4 oNormal;
            out vec4 oSurface;

            void main() {
                vec4 baseCol = texture(uTexBase, vUv);
                float alpha = vColor.a;

                if (uFlags.x > 0.5) {
                    vec4 matCol = texture(uTexMat, vUv);
                    oMaterial = vec4(matCol.rgb * vColor.rgb, matCol.a * alpha);
                } else {
                    oMaterial = vec4(baseCol.rgb * vColor.rgb, baseCol.a * alpha);
                }

                if (uFlags.y < -0.5) {
                    oNormal = vec4(0.5, 0.5, 0.5, baseCol.a * alpha);
                } else {
                    vec4 normCol = texture(uTexNorm, vUv);
                    vec3 vc = normCol.rgb * 2.0 - 1.0;
                    vec2 rot = vec2(
                            vc.x * uNormMat.x + vc.y * uNormMat.y,
                            vc.x * uNormMat.z + vc.y * uNormMat.w);
                    if (abs(uFlags.y - 1.0) > 0.00001) {
                        vec3 rawNorm = vec3(rot * uFlags.y, vc.z);
                        float normLenSq = dot(rawNorm, rawNorm);
                        vec3 n = (normLenSq > 1e-10 ? rawNorm * inversesqrt(normLenSq) : vec3(0.0, 0.0, 1.0)) * 0.5 + 0.5;
                        oNormal = vec4(n, normCol.a * alpha);
                    } else {
                        oNormal = vec4(rot * 0.5 + 0.5, normCol.b, normCol.a * alpha);
                    }
                }

                if (uFlags.z > 0.5) {
                    vec4 surfCol = texture(uTexSurf, vUv);
                    oSurface = vec4(surfCol.rgb, surfCol.a * alpha);
                } else {
                    oSurface = vec4(0.0, 0.0, 0.0, baseCol.a * alpha);
                }
            }
            """;

    public static final String FULLSCREEN_QUAD_VERT = """
            #version 140

            uniform vec2 uVisibleUv;

            out vec2 vCoord;

            void main() {
                vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
                gl_Position = vec4(pos, 0.0, 1.0);
                vCoord = vec2((gl_VertexID == 1) ? 2.0 : 0.0, (gl_VertexID == 2) ? 2.0 : 0.0) * uVisibleUv;
            }
            """;

    private static final String LIGHT_HELPERS = """
            vec3 safeNormalize(in vec3 v) {
                float lenSq = dot(v, v);
                return (lenSq > 1e-10) ? (v * inversesqrt(lenSq)) : vec3(0.0, 0.0, 1.0);
            }

            float lineSquareDistance(in vec2 v, in vec2 w, out vec2 d) {
                vec2 e = w - v;
                vec2 es = vec2(e.x * uTrans, e.y);
                float l2 = dot(es, es);
                d = vCoord - v;
                d.x *= uTrans;
                if (l2 == 0.0) {
                    return dot(d, d);
                }
                float t = dot(d, es) / l2;
                if (t < 0.0) {
                    return dot(d, d);
                }
                if (t > 1.0) {
                    d = vCoord - w;
                    d.x *= uTrans;
                    return dot(d, d);
                }
                vec2 p = v + t * e;
                d = vCoord - p;
                d.x *= uTrans;
                return dot(d, d);
            }

            float getShortestRotation(in float start, in float end) {
                float d = (end - start) + 3.1415927;
                d = d / 6.2831853;
                return ((d - floor(d)) * 6.2831853) - 3.1415927;
            }

            float coneCutoff(in vec2 arc, in vec2 d) {
                if (dot(d, d) <= 1e-12) {
                    return 1.0;
                }
                float angle = mod(atan(d.y, d.x), 6.2831853);
                if (angle < 0.0) {
                    angle += 6.2831853;
                }
                if (((arc.x > arc.y) && ((angle < arc.x) && (angle > arc.y))) ||
                    ((arc.x < arc.y) && ((angle < arc.x) || (angle > arc.y)))) {
                    return 0.0;
                }
                float width = (arc.y - arc.x) * 0.5;
                if (width < 0.0) {
                    width += 3.1415927;
                }
                if (width <= 1e-6) {
                    return 1.0;
                }
                float diff = min(abs(getShortestRotation(arc.x, angle)), abs(getShortestRotation(arc.y, angle)));
                return (diff < width) ? (diff / width) : 1.0;
            }
            """;

    public static String buildLightsNormalFrag(boolean useUbo) {
        String storageDecl = useUbo
                ? """
                  layout(std140) uniform LightBlock {
                      vec4 uLights[1116];
                  };
                  vec4 fetchL0(int i) { return uLights[i * 3]; }
                  vec4 fetchL1(int i) { return uLights[i * 3 + 1]; }
                  vec4 fetchL2(int i) { return uLights[i * 3 + 2]; }
                  """
                : """
                  uniform sampler1D uLightDataTex;
                  vec4 fetchL0(int i) { return texelFetch(uLightDataTex, i * 3, 0); }
                  vec4 fetchL1(int i) { return texelFetch(uLightDataTex, i * 3 + 1, 0); }
                  vec4 fetchL2(int i) { return texelFetch(uLightDataTex, i * 3 + 2, 0); }
                  """;

        return """
                #version 140

                uniform sampler2D uTex;
                uniform sampler2D uBuf;
                uniform sampler2D uNormal;
                uniform sampler2D uSurface;
                uniform float uTrans;
                uniform ivec4 uRanges;
                uniform float uHdr;
                uniform float uSpecHard;
                uniform float uSpecMult;

                """ + storageDecl + """

                in vec2 vCoord;
                out vec4 oColor;

                """ + LIGHT_HELPERS + """

                void main() {
                    vec3 color = texture(uTex, vCoord).rgb;
                    vec4 color2 = texture(uBuf, vCoord);
                    float alpha = color2.a;

                    if (alpha > 0.0) {
                        vec3 norm = texture(uNormal, vCoord).rgb * 2.0 - 1.0;
                        vec3 surface = texture(uSurface, vCoord).rgb;
                        float useSurface = min((surface.r + surface.g + surface.b) * 50000.0, 1.0);
                        float baseSpecFactor = uSpecMult * mix(dot(color2.rgb, vec3(0.3333333)), surface.g, useSurface);
                        float hardness = uSpecHard * mix(1.0, 5.0 * max(surface.b, 0.05), useSurface);
                        bool flatNormal = (abs(norm.x) + abs(norm.y) + abs(norm.z)) < 0.5;

                        vec3 illum = vec3(0.0);

                        for (int i = 0; i < uRanges.x; i++) {
                            vec4 v0 = fetchL0(i);
                            vec4 v1 = fetchL1(i);
                            float sf = baseSpecFactor * v0.w;
                            if (flatNormal) {
                                illum += (sf * 0.75 + v1.w) * v1.rgb * clamp(v0.z * 0.75 + 0.25, 0.0, 1.0);
                            } else {
                                vec4 v2 = fetchL2(i);
                                float diff = clamp(dot(norm, v0.xyz), 0.0, 1.0);
                                float spec = pow(clamp(dot(norm, v2.xyz), 0.0, 1.0), hardness);
                                illum += (diff * v1.w + spec * sf) * v1.rgb;
                            }
                        }

                        for (int i = uRanges.x; i < uRanges.y; i++) {
                            vec4 v0 = fetchL0(i);
                            vec2 d = vCoord - v0.xy;
                            d.x *= uTrans;
                            float distSq = dot(d, d);
                            vec4 v2 = fetchL2(i);
                            if (distSq < v2.z) {
                                vec4 v1 = fetchL1(i);
                                float mag = v1.w * (v0.z - sqrt(distSq)) * v0.w;
                                if (flatNormal) {
                                    illum += mag * v1.rgb;
                                } else {
                                    vec3 ldir = safeNormalize(vec3(-d.x, d.y, v2.y));
                                    float diff = clamp(dot(norm, ldir), 0.0, 1.0);
                                    vec3 H = safeNormalize(ldir + vec3(0.0, 0.0, 1.0));
                                    float spec = pow(clamp(dot(norm, H), 0.0, 1.0), hardness);
                                    illum += (diff + spec * (baseSpecFactor * v2.x)) * mag * v1.rgb;
                                }
                            }
                        }

                        for (int i = uRanges.y; i < uRanges.z; i++) {
                            vec4 v0 = fetchL0(i);
                            vec4 v2 = fetchL2(i);
                            vec2 d;
                            float distSq = lineSquareDistance(v0.xy, v2.xy, d);
                            if (distSq < v2.w) {
                                vec4 v1 = fetchL1(i);
                                float mag = v1.w * (v0.z - sqrt(distSq)) * v0.w;
                                if (flatNormal) {
                                    illum += mag * v1.rgb;
                                } else {
                                    vec3 ldir = safeNormalize(vec3(-d.x, d.y, v2.z));
                                    float diff = clamp(dot(norm, ldir), 0.0, 1.0);
                                    vec3 H = safeNormalize(ldir + vec3(0.0, 0.0, 1.0));
                                    float spec = pow(clamp(dot(norm, H), 0.0, 1.0), hardness);
                                    illum += (diff + spec * baseSpecFactor) * mag * v1.rgb;
                                }
                            }
                        }

                        for (int i = uRanges.z; i < uRanges.w; i++) {
                            vec4 v0 = fetchL0(i);
                            vec2 d = vCoord - v0.xy;
                            d.x *= uTrans;
                            float distSq = dot(d, d);
                            vec4 v2 = fetchL2(i);
                            if (distSq < v2.w) {
                                float cutoff = coneCutoff(v2.xy, d);
                                if (cutoff > 0.0) {
                                    vec4 v1 = fetchL1(i);
                                    float mag = cutoff * v1.w * (v0.z - sqrt(distSq)) * v0.w;
                                    if (flatNormal) {
                                        illum += mag * v1.rgb;
                                    } else {
                                        vec3 ldir = safeNormalize(vec3(-d.x, d.y, v2.z));
                                        float diff = clamp(dot(norm, ldir), 0.0, 1.0);
                                        vec3 H = safeNormalize(ldir + vec3(0.0, 0.0, 1.0));
                                        float spec = pow(clamp(dot(norm, H), 0.0, 1.0), hardness);
                                        illum += (diff + spec * baseSpecFactor) * mag * v1.rgb;
                                    }
                                }
                            }
                        }

                        illum *= alpha;
                        color += min(color, color2.rgb) * (illum + surface.r);
                    }

                    color *= uHdr;
                    oColor = vec4(color, 1.0);
                }
                """;
    }

    public static String buildLightsFlatFrag(boolean useUbo) {
        String storageDecl = useUbo
                ? """
                  layout(std140) uniform LightBlock {
                      vec4 uLights[1116];
                  };
                  vec4 fetchL0(int i) { return uLights[i * 3]; }
                  vec4 fetchL1(int i) { return uLights[i * 3 + 1]; }
                  vec4 fetchL2(int i) { return uLights[i * 3 + 2]; }
                  """
                : """
                  uniform sampler1D uLightDataTex;
                  vec4 fetchL0(int i) { return texelFetch(uLightDataTex, i * 3, 0); }
                  vec4 fetchL1(int i) { return texelFetch(uLightDataTex, i * 3 + 1, 0); }
                  vec4 fetchL2(int i) { return texelFetch(uLightDataTex, i * 3 + 2, 0); }
                  """;

        return """
                #version 140

                uniform sampler2D uTex;
                uniform sampler2D uBuf;
                uniform float uTrans;
                uniform ivec4 uRanges;
                uniform float uHdr;
                uniform float uSpecMult;

                """ + storageDecl + """

                in vec2 vCoord;
                out vec4 oColor;

                """ + LIGHT_HELPERS + """

                void main() {
                    vec3 color = texture(uTex, vCoord).rgb;
                    vec4 color2 = texture(uBuf, vCoord);
                    float alpha = color2.a;

                    if (alpha > 0.0) {
                        float baseSpecFactor = uSpecMult * dot(color2.rgb, vec3(0.3333333));
                        vec3 illum = vec3(0.0);

                        for (int i = 0; i < uRanges.x; i++) {
                            vec4 v0 = fetchL0(i);
                            vec4 v1 = fetchL1(i);
                            float sf = baseSpecFactor * v0.w;
                            illum += (sf * 0.75 + v1.w) * v1.rgb * clamp(v0.z * 0.75 + 0.25, 0.0, 1.0);
                        }

                        for (int i = uRanges.x; i < uRanges.y; i++) {
                            vec4 v0 = fetchL0(i);
                            vec2 d = vCoord - v0.xy;
                            d.x *= uTrans;
                            float distSq = dot(d, d);
                            vec4 v2 = fetchL2(i);
                            if (distSq < v2.z) {
                                vec4 v1 = fetchL1(i);
                                float atten = (v0.z - sqrt(distSq)) * v0.w;
                                float mag = ((baseSpecFactor * v2.x * 0.75 + v1.w) * 0.571428571429) * atten;
                                illum += mag * v1.rgb;
                            }
                        }

                        for (int i = uRanges.y; i < uRanges.z; i++) {
                            vec4 v0 = fetchL0(i);
                            vec4 v2 = fetchL2(i);
                            vec2 d;
                            float distSq = lineSquareDistance(v0.xy, v2.xy, d);
                            if (distSq < v2.w) {
                                vec4 v1 = fetchL1(i);
                                float mag = v1.w * (v0.z - sqrt(distSq)) * v0.w;
                                illum += mag * v1.rgb;
                            }
                        }

                        for (int i = uRanges.z; i < uRanges.w; i++) {
                            vec4 v0 = fetchL0(i);
                            vec2 d = vCoord - v0.xy;
                            d.x *= uTrans;
                            float distSq = dot(d, d);
                            vec4 v2 = fetchL2(i);
                            if (distSq < v2.w) {
                                float cutoff = coneCutoff(v2.xy, d);
                                if (cutoff > 0.0) {
                                    vec4 v1 = fetchL1(i);
                                    float mag = cutoff * v1.w * (v0.z - sqrt(distSq)) * v0.w;
                                    illum += mag * v1.rgb;
                                }
                            }
                        }

                        illum *= alpha;
                        color += min(color, color2.rgb) * illum;
                    }

                    color *= uHdr;
                    oColor = vec4(color, 1.0);
                }
                """;
    }

    private static final String[][] BLOOM_WEIGHTS = {
            {"0.328244536", "0.239892535", "0.095985197"},
            {"0.255334592", "0.209853498", "0.117031243", "0.045447963"},
            {"0.209135737", "0.183021177", "0.122825005", "0.063596805", "0.025989145"},
            {"0.176956307", "0.160736935", "0.120525658", "0.074756096", "0.038593269", "0.016909888"},
            {"0.153493233", "0.142740489", "0.11482017", "0.079960182", "0.048316408", "0.025484836", "0.011931298"}
    };

    private static String[] bloomWeights(int quality) {
        int clamped = Math.max(1, Math.min(BLOOM_WEIGHTS.length, quality));
        return BLOOM_WEIGHTS[clamped - 1];
    }

    public static String buildBloomHorizFrag(int quality) {
        String[] w = bloomWeights(quality);
        StringBuilder sb = new StringBuilder(1024);
        sb.append("""
                #version 140

                uniform sampler2D uTex;
                uniform vec2 uScreen;
                uniform float uHdr;
                uniform float uScale;

                in vec2 vCoord;
                out vec4 oColor;

                vec3 getFragment(float position, vec2 screenEdge) {
                    position = clamp(position, screenEdge.x, screenEdge.y);
                    return texture(uTex, vec2(position, vCoord.y)).rgb;
                }

                void main() {
                    float pixelDistance = 1.0 / uScreen.x;
                    float scaledPixelDistance = uScale * pixelDistance;
                    vec2 screenEdge = vec2(pixelDistance * 0.5, uScreen.y - pixelDistance * 0.5);
                    float hdrScale = 1.0 / uHdr;

                """);
        sb.append("    vec3 increasedColor = max(texture(uTex, vCoord).rgb - hdrScale, 0.0) * ")
                .append(w[0]).append(";\n");
        for (int k = 1; k < w.length; k++) {
            String step = (k == 1) ? "scaledPixelDistance" : (k + ".0 * scaledPixelDistance");
            sb.append("    increasedColor += max(getFragment(vCoord.x + ").append(step)
                    .append(", screenEdge) - hdrScale, 0.0) * ").append(w[k]).append(";\n");
            sb.append("    increasedColor += max(getFragment(vCoord.x - ").append(step)
                    .append(", screenEdge) - hdrScale, 0.0) * ").append(w[k]).append(";\n");
        }
        sb.append("""
                    increasedColor *= uHdr;
                    oColor = vec4(increasedColor, 1.0);
                }
                """);
        return sb.toString();
    }

    public static String buildBloomVertFrag(int quality) {
        String[] w = bloomWeights(quality);
        StringBuilder sb = new StringBuilder(1024);
        sb.append("""
                #version 140

                uniform sampler2D uTex;
                uniform vec2 uScreen;
                uniform float uIntensity;
                uniform float uScale;

                in vec2 vCoord;
                out vec4 oColor;

                vec3 getFragment(float position, vec2 screenEdge) {
                    position = clamp(position, screenEdge.x, screenEdge.y);
                    return texture(uTex, vec2(vCoord.x, position)).rgb;
                }

                void main() {
                    float pixelDistance = 1.0 / uScreen.x;
                    float scaledPixelDistance = uScale * pixelDistance;
                    vec2 screenEdge = vec2(pixelDistance * 0.5, uScreen.y - pixelDistance * 0.5);

                """);
        sb.append("    vec3 increasedColor = texture(uTex, vCoord).rgb * ")
                .append(w[0]).append(";\n");
        for (int k = 1; k < w.length; k++) {
            String step = (k == 1) ? "scaledPixelDistance" : (k + ".0 * scaledPixelDistance");
            sb.append("    increasedColor += getFragment(vCoord.y + ").append(step)
                    .append(", screenEdge) * ").append(w[k]).append(";\n");
            sb.append("    increasedColor += getFragment(vCoord.y - ").append(step)
                    .append(", screenEdge) * ").append(w[k]).append(";\n");
        }
        sb.append("""
                    increasedColor *= uIntensity;
                    oColor = vec4(increasedColor, 1.0);
                }
                """);
        return sb.toString();
    }

    public static final String BLOOM_COMPOSITE_FRAG = """
            #version 140

            uniform sampler2D uTex;
            uniform sampler2D uGlow;
            uniform float uHdr;

            in vec2 vCoord;
            out vec4 oColor;

            void main() {
                vec3 color = texture(uTex, vCoord).rgb * uHdr;
                vec3 glow = texture(uGlow, vCoord).rgb;
                color += max(1.0 - color, 0.0) * glow;
                oColor = vec4(color, 1.0);
            }
            """;
}
