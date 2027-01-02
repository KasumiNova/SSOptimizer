package github.kasuminova.ssomagiclib.render;

public final class TrailShaderSources {

    public static final String TRAIL_VERT = """
            #version 330 core

            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;
            layout(location = 3) in int aTexSlot;

            uniform vec4 uOrtho;

            out vec2 vUv;
            out vec4 vColor;
            flat out int vTexSlot;

            void main() {
                gl_Position = vec4(
                        (aPos.x - uOrtho.x) * uOrtho.z - 1.0,
                        (aPos.y - uOrtho.y) * uOrtho.w - 1.0,
                        0.0,
                        1.0);
                vUv = aUv;
                vColor = aColor;
                vTexSlot = aTexSlot;
            }
            """;

    private TrailShaderSources() {
    }

    public static String buildSlottedFrag(int slotCount) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("#version 330 core\n\n");
        for (int i = 0; i < slotCount; i++) {
            sb.append("uniform sampler2D uTex").append(i).append(";\n");
        }
        sb.append('\n');
        sb.append("in vec2 vUv;\n");
        sb.append("in vec4 vColor;\n");
        sb.append("flat in int vTexSlot;\n\n");
        sb.append("out vec4 oColor;\n\n");
        sb.append("vec4 sampleSlot(int slot, vec2 uv) {\n");
        sb.append("    switch (slot) {\n");
        for (int i = 0; i < slotCount; i++) {
            sb.append("        case ").append(i).append(": return texture(uTex").append(i).append(", uv);\n");
        }
        sb.append("        default: return vec4(1.0);\n");
        sb.append("    }\n");
        sb.append("}\n\n");
        sb.append("void main() {\n");
        sb.append("    oColor = sampleSlot(vTexSlot, vUv) * vColor;\n");
        sb.append("}\n");
        return sb.toString();
    }

}
