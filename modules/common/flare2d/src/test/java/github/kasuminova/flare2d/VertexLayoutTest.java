package github.kasuminova.flare2d;

import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexAttribute;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class VertexLayoutTest {

    @Test
    void acceptsValidLayoutAndAppliesBaseOffsetToVao() {
        final VertexLayout layout = VertexLayout.builder(24)
                .floatAttribute(0, 2, 0, 1)
                .attribute(1, 4, GL11.GL_UNSIGNED_BYTE, true, 8, 1)
                .floatAttribute(2, 3, 12, 1)
                .build();

        assertEquals(24, layout.strideBytes());
        assertEquals(3, layout.attributes().size());
        assertEquals(8, layout.attributes().get(0).byteSize());
        assertEquals(4, layout.attributes().get(1).byteSize());
        assertEquals(12, layout.attributes().get(2).byteSize());

        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        layout.applyToVao(backend, 15, 105, 48L);
        assertEquals(48L, backend.vaoAttribOffsets.get(0));
        assertEquals(56L, backend.vaoAttribOffsets.get(1));
        assertEquals(60L, backend.vaoAttribOffsets.get(2));
    }

    @Test
    void rejectsDuplicateLocationsOutOfBoundsOffsetsAndInvalidTypes() {
        assertThrows(IllegalArgumentException.class, () -> VertexLayout.builder(16)
                .floatAttribute(0, 2, 0, 1)
                .floatAttribute(0, 2, 8, 1)
                .build());

        assertThrows(IllegalArgumentException.class, () -> VertexLayout.builder(16)
                .floatAttribute(0, 3, 8, 1)
                .build());

        assertThrows(IllegalArgumentException.class, () -> VertexLayout.builder(16).build());

        assertThrows(IllegalArgumentException.class, () -> new VertexAttribute(0, 5, GL11.GL_FLOAT, false, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new VertexAttribute(0, 2, 0x9999, false, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new VertexAttribute(-1, 2, GL11.GL_FLOAT, false, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new VertexAttribute(0, 2, GL11.GL_FLOAT, false, -4, 1));
        assertThrows(IllegalArgumentException.class, () -> new VertexAttribute(0, 2, GL11.GL_FLOAT, false, 0, -1));
    }

    @Test
    void integerAttributeDispatchesIPointerAndRejectsInvalidTypeOrNormalized() {
        final VertexLayout layout = VertexLayout.builder(24)
                .floatAttribute(0, 4, 0, 1)
                .uintAttribute(1, 2, 16, 1)
                .build();

        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        layout.applyToVao(backend, 20, 110, 32L);

        assertTrue(backend.calls.contains("vertexAttribPointer:0:4:24:32"));
        assertTrue(backend.calls.contains("vertexAttribIPointer:1:2:" + GL11.GL_UNSIGNED_INT + ":24:48"));

        assertThrows(IllegalArgumentException.class, () -> new VertexAttribute(0, 2, GL11.GL_FLOAT, false, 0, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new VertexAttribute(0, 2, GL11.GL_UNSIGNED_INT, true, 0, 1, true));
    }

    @Test
    void pipelineDescriptorAllows32ExplicitSlotsButCapsAutoBatchingAt16() {
        final VertexLayout layout = VertexLayout.builder(16)
                .floatAttribute(0, 4, 0, 1)
                .build();
        final ShaderSource shader = ShaderSource.of("test", "v", "f");

        final RenderPipelineDescriptor explicit32 = RenderPipelineDescriptor.builder("explicit-32")
                .shader(shader)
                .vertexLayout(layout)
                .textureSlotCount(32)
                .texSlotAttributeByteOffset(-1)
                .build();
        assertEquals(32, explicit32.textureSlotCount());

        assertThrows(IllegalArgumentException.class, () -> RenderPipelineDescriptor.builder("auto-batch-32")
                .shader(shader)
                .vertexLayout(layout)
                .textureSlotCount(32)
                .texSlotAttributeByteOffset(0)
                .build());
        assertThrows(IllegalArgumentException.class, () -> RenderPipelineDescriptor.builder("over-32")
                .shader(shader)
                .vertexLayout(layout)
                .textureSlotCount(33)
                .build());
    }

}
