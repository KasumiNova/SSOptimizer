package github.kasuminova.flare2d.bridge.opengl.batch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StreamMatrixOpsTest {

    @Test
    void matrixOpsBreakDrawMergeInArrayBatch() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        stream.vertex2f(0f, 0f);
        stream.vertex2f(1f, 0f);
        stream.vertex2f(1f, 1f);
        stream.vertex2f(0f, 1f);
        stream.end();
        stream.pushMatrix();
        stream.translatef(5f, 6f, 0f);
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        stream.vertex2f(2f, 0f);
        stream.vertex2f(3f, 0f);
        stream.vertex2f(3f, 1f);
        stream.vertex2f(2f, 1f);
        stream.end();
        stream.popMatrix();

        VertexArrayBatch batch = new VertexArrayBatch();
        byte[] data = new byte[stream.length()];
        stream.copyTo(data);
        VertexStream.replay(data, data.length, batch);

        assertEquals(5, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(4, batch.opArg(0, 2));
        assertEquals(VertexArrayBatch.OP_PUSH_MATRIX, batch.opKind(1));
        assertEquals(VertexArrayBatch.OP_TRANSLATE_F, batch.opKind(2));
        assertEquals(Float.floatToRawIntBits(5f), batch.opArg(2, 0));
        assertEquals(Float.floatToRawIntBits(6f), batch.opArg(2, 1));
        assertEquals(Float.floatToRawIntBits(0f), batch.opArg(2, 2));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(3));
        assertEquals(4, batch.opArg(3, 1));
        assertEquals(4, batch.opArg(3, 2));
        assertEquals(VertexArrayBatch.OP_POP_MATRIX, batch.opKind(4));
    }

    @Test
    void matrixOpsKeepOrderAcrossMergedBatchBoundary() {
        VertexArrayBatch batch = new VertexArrayBatch();
        batch.startReplay();

        VertexStream first = new VertexStream();
        first.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        first.vertex2f(0f, 0f);
        first.vertex2f(1f, 0f);
        first.vertex2f(1f, 1f);
        first.vertex2f(0f, 1f);
        first.end();
        byte[] firstData = new byte[first.length()];
        first.copyTo(firstData);
        VertexStream.replayBody(firstData, firstData.length, batch);

        VertexStream second = new VertexStream();
        second.pushMatrix();
        second.scalef(2f, 2f, 1f);
        second.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        second.vertex2f(2f, 0f);
        second.vertex2f(3f, 0f);
        second.vertex2f(3f, 1f);
        second.vertex2f(2f, 1f);
        second.end();
        second.popMatrix();
        byte[] secondData = new byte[second.length()];
        second.copyTo(secondData);
        VertexStream.replayBody(secondData, secondData.length, batch);
        batch.finishReplay();

        assertEquals(5, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_PUSH_MATRIX, batch.opKind(1));
        assertEquals(VertexArrayBatch.OP_SCALE_F, batch.opKind(2));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(3));
        assertEquals(4, batch.opArg(3, 1));
        assertEquals(VertexArrayBatch.OP_POP_MATRIX, batch.opKind(4));
    }

}
