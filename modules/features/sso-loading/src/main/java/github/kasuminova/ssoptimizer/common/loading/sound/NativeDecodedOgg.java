package github.kasuminova.ssoptimizer.common.loading.sound;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 原生 OGG 解码结果，PCM 缓冲为小端 16-bit signed 交错采样且处于可读状态（position=0）。
 */
public record NativeDecodedOgg(int channels, int sampleRate, ByteBuffer pcmData) {

    public NativeDecodedOgg {
        if (channels <= 0) {
            throw new IllegalArgumentException("channels must be positive: " + channels);
        }
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be positive: " + sampleRate);
        }
        if (pcmData == null || !pcmData.isDirect() || pcmData.remaining() <= 0) {
            throw new IllegalArgumentException("pcmData must be a non-empty direct ByteBuffer");
        }
        pcmData.order(ByteOrder.LITTLE_ENDIAN);
    }

}
