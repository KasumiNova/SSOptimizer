package github.kasuminova.flare2d.bridge.opengl.batch;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VertexArrayBatchTest {

    private static VertexArrayBatch replay(VertexStream stream) {
        VertexArrayBatch batch = new VertexArrayBatch();
        byte[] data = new byte[stream.length()];
        stream.copyTo(data);
        VertexStream.replay(data, data.length, batch);
        return batch;
    }

    @Test
    void singleQuadSnapshot() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_QUADS);
        stream.texCoord2f(0.25f, 0.75f);
        stream.color4ub((byte) 10, (byte) 20, (byte) 30, (byte) 40);
        stream.vertex2f(1.0f, 2.0f);
        stream.vertex2f(3.0f, 2.0f);
        stream.texCoord2f(0.5f, 0.75f);
        stream.vertex2f(3.0f, 4.0f);
        stream.vertex2f(1.0f, 4.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(1, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(GL11.GL_QUADS, batch.opArg(0, 0));
        assertEquals(0, batch.opArg(0, 1));
        assertEquals(4, batch.opArg(0, 2));
        assertEquals(VertexArrayBatch.FLAG_TEX | VertexArrayBatch.FLAG_COLOR, batch.opDrawFlags(0));

        assertEquals(4, batch.vertexCount());
        assertEquals(0.25f, batch.texAt(0, 0));
        assertEquals(0.75f, batch.texAt(0, 1));
        assertEquals(10, batch.colorAt(0, 0));
        assertEquals(40, batch.colorAt(0, 3));
        assertEquals(0.5f, batch.texAt(2, 0));
        assertEquals(10, batch.colorAt(2, 0));
        assertEquals(0.0f, batch.posAt(0, 2));
    }

    @Test
    void bindTextureSeparatesDrawOpsInOrder() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.vertex2f(1.0f, 0.0f);
        stream.end();
        stream.bindTexture(1234);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(2.0f, 0.0f);
        stream.vertex2f(3.0f, 0.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(3, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_BIND_TEXTURE, batch.opKind(1));
        assertEquals(1234, batch.opArg(1, 0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(2));
        assertEquals(2, batch.opArg(2, 1));
        assertEquals(2, batch.opArg(2, 2));
    }

    @Test
    void attributeActivationSplitsOpenSegment() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_TRIANGLE_STRIP);
        stream.vertex2f(0.0f, 0.0f);
        stream.vertex2f(1.0f, 0.0f);
        stream.texCoord2f(0.5f, 0.5f);
        stream.vertex2f(2.0f, 0.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(2, batch.opCount());
        assertEquals(0, batch.opDrawFlags(0));
        assertEquals(0, batch.opArg(0, 1));
        assertEquals(2, batch.opArg(0, 2));
        assertEquals(VertexArrayBatch.FLAG_TEX, batch.opDrawFlags(1));
        assertEquals(2, batch.opArg(1, 1));
        assertEquals(1, batch.opArg(1, 2));
        assertEquals(0.5f, batch.texAt(2, 0));
    }

    @Test
    void color3fConvertsToUnsignedBytes() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_QUADS);
        stream.color3f(1.0f, 0.5f, 0.0f);
        stream.vertex2f(0.0f, 0.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(VertexArrayBatch.FLAG_COLOR, batch.opDrawFlags(0));
        assertEquals(255, batch.colorAt(0, 0));
        assertEquals(128, batch.colorAt(0, 1));
        assertEquals(0, batch.colorAt(0, 2));
        assertEquals(255, batch.colorAt(0, 3));
    }

    @Test
    void emptySegmentsProduceNoDraw() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_QUADS);
        stream.end();
        stream.enable(GL11.GL_BLEND);
        stream.begin(GL11.GL_QUADS);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(1, batch.opCount());
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(0));
        assertEquals(GL11.GL_BLEND, batch.opArg(0, 0));
        assertEquals(0, batch.vertexCount());
    }

    @Test
    void stateOpsKeepRecordingOrder() {
        VertexStream stream = new VertexStream();
        stream.enable(GL11.GL_BLEND);
        stream.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.end();
        stream.disable(GL11.GL_BLEND);

        VertexArrayBatch batch = replay(stream);

        assertEquals(4, batch.opCount());
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_BLEND_FUNC, batch.opKind(1));
        assertEquals(GL11.GL_SRC_ALPHA, batch.opArg(1, 0));
        assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, batch.opArg(1, 1));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(2));
        assertEquals(VertexArrayBatch.OP_DISABLE, batch.opKind(3));
    }

    @Test
    void startReplayResetsAccumulatedState() {
        VertexArrayBatch batch = new VertexArrayBatch();
        VertexStream first = new VertexStream();
        first.begin(GL11.GL_QUADS);
        first.color4ub((byte) 1, (byte) 2, (byte) 3, (byte) 4);
        first.vertex2f(0.0f, 0.0f);
        first.end();
        byte[] firstData = new byte[first.length()];
        first.copyTo(firstData);
        VertexStream.replay(firstData, firstData.length, batch);
        assertEquals(1, batch.vertexCount());

        VertexStream second = new VertexStream();
        second.begin(GL11.GL_QUADS);
        second.vertex2f(9.0f, 9.0f);
        second.end();
        byte[] secondData = new byte[second.length()];
        second.copyTo(secondData);
        VertexStream.replay(secondData, secondData.length, batch);

        assertEquals(1, batch.vertexCount());
        assertEquals(1, batch.opCount());
        assertEquals(0, batch.opDrawFlags(0));
        assertEquals(9.0f, batch.posAt(0, 0));
    }

    @Test
    void spriteSequenceCollapsesToOneDrawPerStateRun() {
        VertexStream stream = new VertexStream();
        for (int i = 0; i < 3; i++) {
            stream.color4ub((byte) 255, (byte) 255, (byte) 255, (byte) 255);
            stream.enable(GL11.GL_TEXTURE_2D);
            stream.enable(GL11.GL_BLEND);
            stream.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            stream.begin(GL11.GL_QUADS);
            stream.texCoord2f(0.0f, 0.0f);
            stream.vertex2f(i * 10.0f, 0.0f);
            stream.vertex2f(i * 10.0f + 5.0f, 0.0f);
            stream.vertex2f(i * 10.0f + 5.0f, 5.0f);
            stream.vertex2f(i * 10.0f, 5.0f);
            stream.end();
            stream.disable(GL11.GL_BLEND);
        }

        VertexArrayBatch batch = replay(stream);

        assertEquals(7, batch.opCount());
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(0));
        assertEquals(GL11.GL_TEXTURE_2D, batch.opArg(0, 0));
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(1));
        assertEquals(GL11.GL_BLEND, batch.opArg(1, 0));
        assertEquals(VertexArrayBatch.OP_BLEND_FUNC, batch.opKind(2));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(3));
        assertEquals(0, batch.opArg(3, 1));
        assertEquals(12, batch.opArg(3, 2));
        assertEquals(VertexArrayBatch.OP_NOOP, batch.opKind(4));
        assertEquals(VertexArrayBatch.OP_NOOP, batch.opKind(5));
        assertEquals(VertexArrayBatch.OP_DISABLE, batch.opKind(6));
        assertEquals(GL11.GL_BLEND, batch.opArg(6, 0));
    }

    @Test
    void disableObservedByDrawIsKept() {
        VertexStream stream = new VertexStream();
        stream.enable(GL11.GL_BLEND);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.end();
        stream.disable(GL11.GL_BLEND);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(1.0f, 1.0f);
        stream.end();
        stream.enable(GL11.GL_BLEND);

        VertexArrayBatch batch = replay(stream);

        assertEquals(5, batch.opCount());
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
        assertEquals(1, batch.opArg(1, 2));
        assertEquals(VertexArrayBatch.OP_DISABLE, batch.opKind(2));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(3));
        assertEquals(1, batch.opArg(3, 1));
        assertEquals(1, batch.opArg(3, 2));
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(4));
    }

    @Test
    void unobservedBlendFuncIsOverwrittenInPlace() {
        VertexStream stream = new VertexStream();
        stream.blendFunc(GL11.GL_ONE, GL11.GL_ZERO);
        stream.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(2, batch.opCount());
        assertEquals(VertexArrayBatch.OP_BLEND_FUNC, batch.opKind(0));
        assertEquals(GL11.GL_SRC_ALPHA, batch.opArg(0, 0));
        assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, batch.opArg(0, 1));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
    }

    @Test
    void sameTextureRebindIsSkippedAndDrawsMerge() {
        VertexStream stream = new VertexStream();
        for (int i = 0; i < 3; i++) {
            if (i > 0) {
                stream.bindTexture(5);
            }
            stream.begin(GL11.GL_QUADS);
            stream.texCoord2f(0.0f, 0.0f);
            stream.vertex2f(i, 0.0f);
            stream.vertex2f(i + 1.0f, 0.0f);
            stream.vertex2f(i + 1.0f, 1.0f);
            stream.vertex2f(i, 1.0f);
            stream.end();
        }

        VertexArrayBatch batch = replay(stream);

        assertEquals(3, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(4, batch.opArg(0, 2));
        assertEquals(VertexArrayBatch.OP_BIND_TEXTURE, batch.opKind(1));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(2));
        assertEquals(4, batch.opArg(2, 1));
        assertEquals(8, batch.opArg(2, 2));
    }

    @Test
    void spriteQuadRoundTrip() {
        VertexStream stream = new VertexStream();
        stream.color4ub((byte) 255, (byte) 0, (byte) 0, (byte) 255);
        stream.spriteQuad(
                10.0f, 20.0f, 10.0f, 30.0f, 20.0f, 30.0f, 20.0f, 20.0f,
                0.25f, 0.5f, 0.125f, 0.25f);

        VertexArrayBatch batch = replay(stream);

        assertEquals(1, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(GL11.GL_QUADS, batch.opArg(0, 0));
        assertEquals(4, batch.opArg(0, 2));
        assertEquals(VertexArrayBatch.FLAG_TEX | VertexArrayBatch.FLAG_COLOR, batch.opDrawFlags(0));
        assertEquals(0.25f, batch.texAt(0, 0));
        assertEquals(0.5f, batch.texAt(0, 1));
        assertEquals(0.75f, batch.texAt(1, 1));
        assertEquals(0.375f, batch.texAt(2, 0));
        assertEquals(0.5f, batch.texAt(3, 1));
        assertEquals(20.0f, batch.posAt(3, 0));
        assertEquals(255, batch.colorAt(0, 0));
    }

    @Test
    void mergedRunDeduplicatesAcrossBatchBoundary() {
        VertexArrayBatch batch = new VertexArrayBatch();
        batch.startReplay();
        for (int i = 0; i < 2; i++) {
            VertexStream stream = new VertexStream();
            stream.enable(GL11.GL_BLEND);
            stream.begin(GL11.GL_QUADS);
            stream.vertex2f(i * 10.0f, 0.0f);
            stream.vertex2f(i * 10.0f + 5.0f, 0.0f);
            stream.vertex2f(i * 10.0f + 5.0f, 5.0f);
            stream.vertex2f(i * 10.0f, 5.0f);
            stream.end();
            stream.disable(GL11.GL_BLEND);
            byte[] data = new byte[stream.length()];
            stream.copyTo(data);
            VertexStream.replayBody(data, data.length, batch);
        }
        batch.finishReplay();

        assertEquals(4, batch.opCount());
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
        assertEquals(0, batch.opArg(1, 1));
        assertEquals(8, batch.opArg(1, 2));
        assertEquals(VertexArrayBatch.OP_NOOP, batch.opKind(2));
        assertEquals(VertexArrayBatch.OP_DISABLE, batch.opKind(3));
        assertEquals(8, batch.vertexCount());
    }

    @Test
    void startReplayResetsSealedBufferLimits() {
        VertexArrayBatch batch = new VertexArrayBatch();
        VertexStream small = new VertexStream();
        small.begin(GL11.GL_QUADS);
        small.vertex2f(0.0f, 0.0f);
        small.end();
        byte[] smallData = new byte[small.length()];
        small.copyTo(smallData);
        VertexStream.replay(smallData, smallData.length, batch);
        batch.sealBuffers();

        VertexStream large = new VertexStream();
        large.begin(GL11.GL_TRIANGLES);
        for (int i = 0; i < 3000; i++) {
            large.vertex3f(i, i + 1, i + 2);
        }
        large.end();
        byte[] largeData = new byte[large.length()];
        large.copyTo(largeData);
        VertexStream.replay(largeData, largeData.length, batch);

        assertEquals(3000, batch.vertexCount());
        assertEquals(2999.0f, batch.posAt(2999, 0));
    }

    @Test
    void vertexCapacityGrowsForLargeBatch() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_TRIANGLES);
        for (int i = 0; i < 5000; i++) {
            stream.vertex3f(i, i + 1, i + 2);
        }
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(5000, batch.vertexCount());
        assertEquals(1, batch.opCount());
        assertEquals(5000, batch.opArg(0, 2));
        assertEquals(4999.0f, batch.posAt(4999, 0));
        assertEquals(5001.0f, batch.posAt(4999, 2));
    }

    @Test
    void oddLineSegmentIsNotMergedAcrossPrimitiveBoundary() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_LINES);
        stream.vertex2f(0.0f, 0.0f);
        stream.vertex2f(1.0f, 0.0f);
        stream.vertex2f(2.0f, 0.0f);
        stream.end();
        stream.begin(GL11.GL_LINES);
        stream.vertex2f(0.0f, 1.0f);
        stream.vertex2f(1.0f, 1.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(2, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(GL11.GL_LINES, batch.opArg(0, 0));
        assertEquals(0, batch.opArg(0, 1));
        assertEquals(3, batch.opArg(0, 2));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
        assertEquals(GL11.GL_LINES, batch.opArg(1, 0));
        assertEquals(3, batch.opArg(1, 1));
        assertEquals(2, batch.opArg(1, 2));
        assertEquals(5, batch.vertexCount());
        assertEquals(0.0f, batch.posAt(0, 0));
        assertEquals(1.0f, batch.posAt(1, 0));
        assertEquals(2.0f, batch.posAt(2, 0));
        assertEquals(0.0f, batch.posAt(3, 0));
        assertEquals(1.0f, batch.posAt(4, 0));
        assertEquals(1.0f, batch.posAt(3, 1));
        assertEquals(1.0f, batch.posAt(4, 1));
    }

    @Test
    void lineStripIsNeverMerged() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_LINE_STRIP);
        stream.vertex2f(0.0f, 0.0f);
        stream.vertex2f(1.0f, 0.0f);
        stream.vertex2f(2.0f, 0.0f);
        stream.end();
        stream.begin(GL11.GL_LINE_STRIP);
        stream.vertex2f(0.0f, 1.0f);
        stream.vertex2f(1.0f, 1.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(2, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(GL11.GL_LINE_STRIP, batch.opArg(0, 0));
        assertEquals(3, batch.opArg(0, 2));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
        assertEquals(GL11.GL_LINE_STRIP, batch.opArg(1, 0));
        assertEquals(3, batch.opArg(1, 1));
        assertEquals(2, batch.opArg(1, 2));
    }

    @Test
    void alignedLineSegmentsStillMerge() {
        VertexStream stream = new VertexStream();
        stream.begin(GL11.GL_LINES);
        stream.vertex2f(0.0f, 0.0f);
        stream.vertex2f(1.0f, 0.0f);
        stream.vertex2f(2.0f, 0.0f);
        stream.vertex2f(3.0f, 0.0f);
        stream.end();
        stream.begin(GL11.GL_LINES);
        stream.vertex2f(0.0f, 1.0f);
        stream.vertex2f(1.0f, 1.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(1, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(0));
        assertEquals(GL11.GL_LINES, batch.opArg(0, 0));
        assertEquals(0, batch.opArg(0, 1));
        assertEquals(6, batch.opArg(0, 2));
    }

    @Test
    void lookaheadSkipsIdempotentStatesBeforeSpriteAndPreservesBoundaries() {
        VertexArrayBatch batch = new VertexArrayBatch();
        batch.startReplay();
        batch.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 10, 0xFFFFFFFF,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                0, 0, 16, 16, 8, 8, 0, 0, 0, 1, 1);
        batch.enable(GL11.GL_TEXTURE_2D);
        batch.disable(GL11.GL_BLEND);
        batch.enable(GL11.GL_BLEND);
        batch.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        batch.bindTexture(99);
        batch.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 11, 0xFFFFFFFF,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                16, 0, 16, 16, 8, 8, 0, 0, 0, 1, 1);
        batch.bindTexture(77);
        batch.sprite(0, 0, 0xFFFFFFFF,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                32, 0, 16, 16, 8, 8, 0, 0, 0, 1, 1);
        batch.enable(GL11.GL_ALPHA_TEST);
        batch.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 12, 0xFFFFFFFF,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                48, 0, 16, 16, 8, 8, 0, 0, 0, 1, 1);
        batch.enable(GL11.GL_BLEND);
        batch.finishReplay();

        assertEquals(VertexArrayBatch.OP_SPRITE, batch.opKind(0));
        int idx = 1;
        while (batch.opKind(idx) != VertexArrayBatch.OP_SPRITE) {
            assertTrue(batch.canSkipSpriteRedundantStateOp(idx),
                    "直达带 BIND_TEXTURE 的 OP_SPRITE 前的幂等状态应可跳过 (idx=" + idx + ")");
            if (batch.opKind(idx) == VertexArrayBatch.OP_BIND_TEXTURE
                    || (batch.opKind(idx) == VertexArrayBatch.OP_ENABLE
                            && batch.opArg(idx, 0) == GL11.GL_TEXTURE_2D)) {
                assertFalse(batch.canSkipSpriteRedundantStateOp(idx, false),
                        "非 0 纹理单元下禁止跳过纹理状态操作 (idx=" + idx + ")");
            }
            idx++;
        }
        int bindBeforeNoBind = idx + 1;
        assertEquals(VertexArrayBatch.OP_BIND_TEXTURE, batch.opKind(bindBeforeNoBind));
        assertFalse(batch.canSkipSpriteRedundantStateOp(bindBeforeNoBind),
                "后续 OP_SPRITE 不带 BIND_TEXTURE 时禁止跳过 OP_BIND_TEXTURE");

        int alphaEnable = bindBeforeNoBind + 2;
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(alphaEnable));
        assertFalse(batch.canSkipSpriteRedundantStateOp(alphaEnable),
                "非 Sprite 覆盖能力 GL_ALPHA_TEST 禁止跳过");

        int trailingBlend = batch.opCount() - 1;
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(trailingBlend));
        assertFalse(batch.canSkipSpriteRedundantStateOp(trailingBlend),
                "流末尾无后续 OP_SPRITE 时不得跳过状态，确保离开末态一致");
    }

    @Test
    void unknownInitialEnableThenDisableOverwritesToDisableInsteadOfNoop() {
        VertexStream stream = new VertexStream();
        stream.enable(GL11.GL_TEXTURE_2D);
        stream.disable(GL11.GL_TEXTURE_2D);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.vertex2f(1.0f, 0.0f);
        stream.vertex2f(1.0f, 1.0f);
        stream.vertex2f(0.0f, 1.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(2, batch.opCount());
        assertEquals(VertexArrayBatch.OP_DISABLE, batch.opKind(0),
                "批前真实状态未知时 enable->disable 必须覆写保留 OP_DISABLE，禁止抵消为 OP_NOOP");
        assertEquals(GL11.GL_TEXTURE_2D, batch.opArg(0, 0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
    }

    @Test
    void unknownInitialDisableThenEnableOverwritesToEnableInsteadOfNoop() {
        VertexStream stream = new VertexStream();
        stream.disable(GL11.GL_BLEND);
        stream.enable(GL11.GL_BLEND);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(2, batch.opCount());
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(0),
                "批前真实状态未知时 disable->enable 必须覆写保留 OP_ENABLE，禁止抵消为 OP_NOOP");
        assertEquals(GL11.GL_BLEND, batch.opArg(0, 0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
    }

    @Test
    void capFlipAfterSpriteClearsTablePreservesFinalState() {
        VertexStream stream = new VertexStream();
        stream.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 5, 0xFFFFFFFF,
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                0.0f, 0.0f, 10.0f, 10.0f, 5.0f, 5.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 1.0f);
        stream.enable(GL11.GL_TEXTURE_2D);
        stream.disable(GL11.GL_TEXTURE_2D);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(3, batch.opCount());
        assertEquals(VertexArrayBatch.OP_SPRITE, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_DISABLE, batch.opKind(1),
                "OP_SPRITE 清空状态表后 enable->disable 必须保留 OP_DISABLE");
        assertEquals(GL11.GL_TEXTURE_2D, batch.opArg(1, 0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(2));
    }

    @Test
    void tripleCapFlipAfterObservedDrawCancelsFirstPairAndEmitsFinalDisable() {
        VertexStream stream = new VertexStream();
        stream.enable(GL11.GL_BLEND);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(0.0f, 0.0f);
        stream.end();
        stream.disable(GL11.GL_BLEND);
        stream.enable(GL11.GL_BLEND);
        stream.disable(GL11.GL_BLEND);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(1.0f, 1.0f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(5, batch.opCount());
        assertEquals(VertexArrayBatch.OP_ENABLE, batch.opKind(0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(1));
        assertEquals(VertexArrayBatch.OP_NOOP, batch.opKind(2), "翻回已观测状态的前两次操作应安全抵消");
        assertEquals(VertexArrayBatch.OP_DISABLE, batch.opKind(3), "第三次翻转脱离观测态，必须发出 OP_DISABLE");
        assertEquals(GL11.GL_BLEND, batch.opArg(3, 0));
        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(4));
    }

    @Test
    void shouldFlushIntermediateHonorsThresholdsAndOpenSegmentGuard() {
        VertexArrayBatch vertexBatch = new VertexArrayBatch();
        vertexBatch.startReplay();
        vertexBatch.begin(GL11.GL_QUADS);
        for (int i = 0; i < VertexArrayBatch.INTERMEDIATE_FLUSH_VERTICES; i++) {
            vertexBatch.vertex2f(i, 0.0f);
        }
        assertFalse(vertexBatch.shouldFlushIntermediate(),
                "开放图元段内即使顶点达到阈值也不得中途刷出");
        vertexBatch.end();
        assertTrue(vertexBatch.shouldFlushIntermediate(),
                "图元段闭合且顶点达到阈值时应触发中途刷出");

        VertexArrayBatch opBatch = new VertexArrayBatch();
        opBatch.startReplay();
        for (int i = 0; i < VertexArrayBatch.INTERMEDIATE_FLUSH_OPS; i++) {
            opBatch.pushMatrix();
        }
        assertTrue(opBatch.shouldFlushIntermediate(),
                "操作数达到阈值且无开放图元段时应触发中途刷出");
        opBatch.begin(GL11.GL_TRIANGLES);
        assertFalse(opBatch.shouldFlushIntermediate(),
                "重新进入开放图元段后不得中途刷出");
        opBatch.end();

        VertexArrayBatch spriteBatch = new VertexArrayBatch();
        spriteBatch.startReplay();
        for (int i = 0; i < VertexArrayBatch.INTERMEDIATE_FLUSH_SPRITES; i++) {
            spriteBatch.sprite(VertexStream.SPRITE_FLAG_BIND_TEXTURE, 1, 0xFFFFFFFF,
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    0.0f, 0.0f, 4.0f, 4.0f, 2.0f, 2.0f, 0.0f,
                    0.0f, 0.0f, 1.0f, 1.0f);
        }
        assertTrue(spriteBatch.shouldFlushIntermediate(),
                "Sprite 数达到阈值且无开放图元段时应触发中途刷出");
    }

    @Test
    void shrinkHysteresisRetainsCapacityUnderLoadAndShrinksToTargetAfterQuietReplays() {
        VertexArrayBatch batch = new VertexArrayBatch();
        batch.startReplay();
        emitDummyVertices(batch, VertexArrayBatch.MAX_RETAINED_VERTICES + 1);
        int grownCapacity = batch.vertexCapacity();
        assertTrue(grownCapacity > VertexArrayBatch.MAX_RETAINED_VERTICES,
                "超大数据应触发扩容超过保留阈值");

        for (int round = 0; round < 3; round++) {
            batch.startReplay();
            assertEquals(grownCapacity, batch.vertexCapacity(),
                    "持续处于大顶点数批次时不得缩容，避免反复重建缓冲");
            emitDummyVertices(batch, VertexArrayBatch.RETAINED_SHRINK_TARGET + 1);
        }

        // 先切回小批次：连续 SHRINK_HYSTERESIS_REPLAYS - 1 轮低用量（第 1 次 startReplay 消费前一轮大顶点数）
        batch.startReplay();
        assertEquals(grownCapacity, batch.vertexCapacity());
        for (int i = 0; i < VertexArrayBatch.SHRINK_HYSTERESIS_REPLAYS - 1; i++) {
            emitDummyVertices(batch, 4);
            batch.startReplay();
            assertEquals(grownCapacity, batch.vertexCapacity(),
                    "未满连续低用量轮数前不得提前缩容 (i=" + i + ")");
        }

        // 中途再次出现大顶点数批次应清空低用量计数
        emitDummyVertices(batch, VertexArrayBatch.RETAINED_SHRINK_TARGET + 1);
        batch.startReplay();
        assertEquals(grownCapacity, batch.vertexCapacity());

        for (int i = 0; i < VertexArrayBatch.SHRINK_HYSTERESIS_REPLAYS - 1; i++) {
            emitDummyVertices(batch, 4);
            batch.startReplay();
            assertEquals(grownCapacity, batch.vertexCapacity(),
                    "大顶点数批次清空计数后应重新累计低用量轮数 (i=" + i + ")");
        }

        emitDummyVertices(batch, 4);
        batch.startReplay();
        assertEquals(VertexArrayBatch.RETAINED_SHRINK_TARGET, batch.vertexCapacity(),
                "连续低用量达到缩容等待轮数后应缩回 RETAINED_SHRINK_TARGET 而非初始 1024");
    }

    @Test
    void multiTexCoordHandlesUnitZeroFastPathAndNonZeroMultiTexPath() {
        VertexStream stream = new VertexStream();
        // 图元外非零单元设置应生成独立状态指令。
        stream.multiTexCoord1f(GL13.GL_TEXTURE1, 0.5f);
        stream.multiTexCoord2f(GL13.GL_TEXTURE2, 0.25f, 0.75f);

        // 仅使用 GL_TEXTURE0 走原有单纹理数组快路径且保持可合并。
        stream.begin(GL11.GL_QUADS);
        stream.multiTexCoord1f(GL13.GL_TEXTURE0, 0.2f);
        stream.vertex2f(0f, 0f);
        stream.multiTexCoord2f(GL13.GL_TEXTURE0, 0.4f, 0.6f);
        stream.vertex2f(1f, 0f);
        stream.vertex2f(1f, 1f);
        stream.vertex2f(0f, 1f);
        stream.end();

        // 图元内含非零单元多纹理坐标：保留全部单元记录，标记 FLAG_MULTI_TEX 且不与前段合并。
        stream.begin(GL11.GL_QUADS);
        stream.multiTexCoord2f(GL13.GL_TEXTURE0, 0.0f, 0.0f);
        stream.multiTexCoord2f(GL13.GL_TEXTURE1, 0.1f, 0.2f);
        stream.vertex2f(2f, 0f);
        stream.multiTexCoord1f(GL13.GL_TEXTURE2, 0.9f);
        stream.vertex2f(3f, 0f);
        stream.vertex2f(3f, 1f);
        stream.vertex2f(2f, 1f);
        stream.end();

        // 空图元段内修改非零单元坐标不得丢弃。
        stream.begin(GL11.GL_LINES);
        stream.multiTexCoord2f(GL13.GL_TEXTURE3, 0.3f, 0.8f);
        stream.end();

        VertexArrayBatch batch = replay(stream);

        assertEquals(5, batch.opCount());
        assertEquals(VertexArrayBatch.OP_MULTI_TEXCOORD1F, batch.opKind(0));
        assertEquals(GL13.GL_TEXTURE1, batch.opArg(0, 0));
        assertEquals(0.5f, Float.intBitsToFloat(batch.opArg(0, 1)));
        assertFalse(batch.canSkipSpriteRedundantStateOp(0));

        assertEquals(VertexArrayBatch.OP_MULTI_TEXCOORD2F, batch.opKind(1));
        assertEquals(GL13.GL_TEXTURE2, batch.opArg(1, 0));
        assertEquals(0.25f, Float.intBitsToFloat(batch.opArg(1, 1)));
        assertEquals(0.75f, Float.intBitsToFloat(batch.opArg(1, 2)));

        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(2));
        assertEquals(VertexArrayBatch.FLAG_TEX, batch.opDrawFlags(2));
        assertEquals(0, batch.opArg(2, 1));
        assertEquals(4, batch.opArg(2, 2));
        assertEquals(0.2f, batch.texAt(0, 0));
        assertEquals(0.0f, batch.texAt(0, 1));
        assertEquals(0.4f, batch.texAt(1, 0));
        assertEquals(0.6f, batch.texAt(1, 1));

        assertEquals(VertexArrayBatch.OP_DRAW, batch.opKind(3));
        assertEquals(VertexArrayBatch.FLAG_TEX | VertexArrayBatch.FLAG_MULTI_TEX, batch.opDrawFlags(3));
        assertEquals(4, batch.opArg(3, 1));
        assertEquals(4, batch.opArg(3, 2));
        assertEquals(0, batch.opArg(3, 3));
        assertEquals(2, batch.opArg(3, 4));

        assertEquals(4, batch.extraTexVertexIndex(0));
        assertEquals(GL13.GL_TEXTURE1, batch.extraTexTarget(0));
        assertEquals(0.1f, batch.extraTexS(0));
        assertEquals(0.2f, batch.extraTexT(0));
        assertFalse(batch.extraTexIs1f(0));

        assertEquals(5, batch.extraTexVertexIndex(1));
        assertEquals(GL13.GL_TEXTURE2, batch.extraTexTarget(1));
        assertEquals(0.9f, batch.extraTexS(1));
        assertTrue(batch.extraTexIs1f(1));

        assertEquals(VertexArrayBatch.OP_MULTI_TEXCOORD2F, batch.opKind(4));
        assertEquals(GL13.GL_TEXTURE3, batch.opArg(4, 0));
        assertEquals(0.3f, Float.intBitsToFloat(batch.opArg(4, 1)));
        assertEquals(0.8f, Float.intBitsToFloat(batch.opArg(4, 2)));
    }

    private static void emitDummyVertices(VertexArrayBatch batch, int count) {
        batch.begin(GL11.GL_QUADS);
        for (int i = 0; i < count; i++) {
            batch.vertex2f(i, 0.0f);
        }
        batch.end();
    }

    @Test
    void privateVaoDrawEligibilityMatchesPrimitiveAndDriverRules() {
        assertTrue(VertexArrayBatch.shouldUseSharedQuadEbo(GL11.GL_QUADS, 4, true));
        assertTrue(VertexArrayBatch.shouldUseSharedQuadEbo(GL11.GL_QUADS, 16_383 * 4, true));
        assertTrue(VertexArrayBatch.shouldUseSharedQuadEbo(GL11.GL_QUADS, 16_384 * 4, true));
        assertFalse(VertexArrayBatch.shouldUseSharedQuadEbo(GL11.GL_QUADS, 3, true));
        assertFalse(VertexArrayBatch.shouldUseSharedQuadEbo(GL11.GL_QUADS, 4, false));
        assertFalse(VertexArrayBatch.shouldUseSharedQuadEbo(GL11.GL_TRIANGLES, 6, true));

        assertTrue(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_TRIANGLES, 3, false));
        assertTrue(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_TRIANGLE_STRIP, 4, false));
        assertTrue(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_LINES, 2, false));
        assertTrue(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_QUADS, 8, true));
        assertFalse(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_QUADS, 8, false));
        assertFalse(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_QUAD_STRIP, 8, true));
        assertFalse(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_POLYGON, 5, true));
        assertFalse(VertexArrayBatch.canUsePrivateVaoDraw(GL11.GL_TRIANGLES, 0, true));
    }

    @Test
    void foldsNestedPure2dPushPopBlocksAndMergesAdjacentQuads() {
        VertexStream stream = new VertexStream();
        stream.pushMatrix();
        stream.translatef(100.0f, 200.0f, 0.0f);

        // 第一颗粒子：平移 (10, 20) + 逆时针旋转 90 度
        stream.pushMatrix();
        stream.translatef(10.0f, 20.0f, 0.0f);
        stream.rotatef(90.0f, 0.0f, 0.0f, 1.0f);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(1.0f, 0.0f);
        stream.vertex2f(2.0f, 0.0f);
        stream.vertex2f(2.0f, 1.0f);
        stream.vertex2f(1.0f, 1.0f);
        stream.end();
        stream.popMatrix();

        // 第二颗粒子：平移 (-5, 3) + 缩放 (2, 3, 1)
        stream.pushMatrix();
        stream.translatef(-5.0f, 3.0f, 0.0f);
        stream.scalef(2.0f, 3.0f, 1.0f);
        stream.begin(GL11.GL_QUADS);
        stream.vertex2f(1.0f, 2.0f);
        stream.vertex2f(2.0f, 2.0f);
        stream.vertex2f(2.0f, 4.0f);
        stream.vertex2f(1.0f, 4.0f);
        stream.end();
        stream.popMatrix();

        stream.popMatrix();

        VertexArrayBatch batch = replay(stream);
        batch.foldPure2dPushPopDrawsAndMerge(true, true);

        int drawOps = 0;
        int matrixOps = 0;
        int mergedFirst = -1;
        int mergedCount = -1;
        for (int i = 0; i < batch.opCount(); i++) {
            int kind = batch.opKind(i);
            if (kind == VertexArrayBatch.OP_DRAW) {
                drawOps++;
                mergedFirst = batch.opArg(i, 1);
                mergedCount = batch.opArg(i, 2);
            } else if (kind != VertexArrayBatch.OP_NOOP) {
                matrixOps++;
            }
        }
        assertEquals(1, drawOps);
        assertEquals(0, matrixOps);
        assertEquals(0, mergedFirst);
        assertEquals(8, mergedCount);

        // 顶点 0：(1, 0) 旋转 90° -> (0, 1)，再加 (110, 220) -> (110, 221)
        assertEquals(110.0f, batch.posAt(0, 0), 1e-4f);
        assertEquals(221.0f, batch.posAt(0, 1), 1e-4f);
        // 顶点 4：(1, 2) 缩放 (2, 3) -> (2, 6)，再加 (95, 203) -> (97, 209)
        assertEquals(97.0f, batch.posAt(4, 0), 1e-4f);
        assertEquals(209.0f, batch.posAt(4, 1), 1e-4f);
    }

    @Test
    void skipsMatrixFoldingWhen3dTransformNormalsOrUnclosedBlockPresent() {
        // 含 Z 轴平移的矩阵块不得折叠
        VertexStream stream3d = new VertexStream();
        stream3d.pushMatrix();
        stream3d.translatef(10.0f, 20.0f, 5.0f);
        stream3d.begin(GL11.GL_QUADS);
        stream3d.vertex2f(1.0f, 2.0f);
        stream3d.vertex2f(2.0f, 2.0f);
        stream3d.vertex2f(2.0f, 3.0f);
        stream3d.vertex2f(1.0f, 3.0f);
        stream3d.end();
        stream3d.popMatrix();

        VertexArrayBatch batch3d = replay(stream3d);
        batch3d.foldPure2dPushPopDrawsAndMerge(true, true);
        assertEquals(VertexArrayBatch.OP_PUSH_MATRIX, batch3d.opKind(0));
        assertEquals(1.0f, batch3d.posAt(0, 0), 1e-4f);

        // 含法线的矩阵块不得折叠
        VertexStream streamNorm = new VertexStream();
        streamNorm.pushMatrix();
        streamNorm.translatef(10.0f, 20.0f, 0.0f);
        streamNorm.begin(GL11.GL_QUADS);
        streamNorm.normal3f(0.0f, 0.0f, 1.0f);
        streamNorm.vertex2f(1.0f, 2.0f);
        streamNorm.vertex2f(2.0f, 2.0f);
        streamNorm.vertex2f(2.0f, 3.0f);
        streamNorm.vertex2f(1.0f, 3.0f);
        streamNorm.end();
        streamNorm.popMatrix();

        VertexArrayBatch batchNorm = replay(streamNorm);
        batchNorm.foldPure2dPushPopDrawsAndMerge(true, true);
        assertEquals(VertexArrayBatch.OP_PUSH_MATRIX, batchNorm.opKind(0));
        assertEquals(1.0f, batchNorm.posAt(0, 0), 1e-4f);

        // 未闭合 pushMatrix 不得折叠
        VertexStream streamUnclosed = new VertexStream();
        streamUnclosed.pushMatrix();
        streamUnclosed.translatef(10.0f, 20.0f, 0.0f);
        streamUnclosed.begin(GL11.GL_QUADS);
        streamUnclosed.vertex2f(1.0f, 2.0f);
        streamUnclosed.vertex2f(2.0f, 2.0f);
        streamUnclosed.vertex2f(2.0f, 3.0f);
        streamUnclosed.vertex2f(1.0f, 3.0f);
        streamUnclosed.end();

        VertexArrayBatch batchUnclosed = replay(streamUnclosed);
        batchUnclosed.foldPure2dPushPopDrawsAndMerge(true, true);
        assertEquals(VertexArrayBatch.OP_PUSH_MATRIX, batchUnclosed.opKind(0));
        assertEquals(1.0f, batchUnclosed.posAt(0, 0), 1e-4f);

        // 块外开启光照或自动纹理坐标生成后，后续矩阵块不得折叠
        VertexStream streamLit = new VertexStream();
        streamLit.enable(GL11.GL_LIGHTING);
        streamLit.pushMatrix();
        streamLit.translatef(10.0f, 20.0f, 0.0f);
        streamLit.begin(GL11.GL_QUADS);
        streamLit.vertex2f(1.0f, 2.0f);
        streamLit.vertex2f(2.0f, 2.0f);
        streamLit.vertex2f(2.0f, 3.0f);
        streamLit.vertex2f(1.0f, 3.0f);
        streamLit.end();
        streamLit.popMatrix();

        VertexArrayBatch batchLit = replay(streamLit);
        batchLit.foldPure2dPushPopDrawsAndMerge(true, true);
        assertEquals(VertexArrayBatch.OP_PUSH_MATRIX, batchLit.opKind(1));
        assertEquals(1.0f, batchLit.posAt(0, 0), 1e-4f);
    }

}
