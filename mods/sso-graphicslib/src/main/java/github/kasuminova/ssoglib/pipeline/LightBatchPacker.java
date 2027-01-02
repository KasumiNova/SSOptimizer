package github.kasuminova.ssoglib.pipeline;

import github.kasuminova.flare2d.memory.NativeDirectBuffers;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

public final class LightBatchPacker {

    public static final int MAX_LIGHTS       = 372;
    public static final int FLOATS_PER_LIGHT = 12;
    public static final int BYTES_PER_LIGHT  = FLOATS_PER_LIGHT * Float.BYTES;
    public static final int MAX_UBO_BYTES    = MAX_LIGHTS * BYTES_PER_LIGHT;

    private final float[] dirBuf   = new float[MAX_LIGHTS * FLOATS_PER_LIGHT];
    private final float[] pointBuf = new float[MAX_LIGHTS * FLOATS_PER_LIGHT];
    private final float[] lineBuf  = new float[MAX_LIGHTS * FLOATS_PER_LIGHT];
    private final float[] coneBuf  = new float[MAX_LIGHTS * FLOATS_PER_LIGHT];

    private int dirCount;
    private int pointCount;
    private int lineCount;
    private int coneCount;

    private final ByteBuffer  uploadBytes  = NativeDirectBuffers.allocateGcManaged(MAX_UBO_BYTES);
    private final FloatBuffer uploadFloats = uploadBytes.asFloatBuffer();

    public void reset() {
        dirCount = 0;
        pointCount = 0;
        lineCount = 0;
        coneCount = 0;
    }

    public int totalCount() {
        return dirCount + pointCount + lineCount + coneCount;
    }

    public int dirEnd() {
        return dirCount;
    }

    public int pointEnd() {
        return dirCount + pointCount;
    }

    public int lineEnd() {
        return dirCount + pointCount + lineCount;
    }

    public int coneEnd() {
        return dirCount + pointCount + lineCount + coneCount;
    }

    public void addDirectional(float rawDirX, float rawDirY, float rawDirZ,
                               float r, float g, float b,
                               float specIntensity, float intensity) {
        if (totalCount() >= MAX_LIGHTS) {
            return;
        }
        // 与原版 lightsnormal.frag:221 一致：d = vec3(-dir.x, dir.y, -dir.z)
        float dx = -rawDirX;
        float dy = rawDirY;
        float dz = -rawDirZ;
        float hx = dx;
        float hy = dy;
        float hz = dz + 1.0f;
        float hLen = (float) Math.sqrt(hx * hx + hy * hy + hz * hz);
        if (hLen > 1e-6f) {
            float inv = 1.0f / hLen;
            hx *= inv;
            hy *= inv;
            hz *= inv;
        } else {
            hx = 0.0f;
            hy = 0.0f;
            hz = 1.0f;
        }
        int base = dirCount++ * FLOATS_PER_LIGHT;
        dirBuf[base] = dx;
        dirBuf[base + 1] = dy;
        dirBuf[base + 2] = dz;
        dirBuf[base + 3] = specIntensity;
        dirBuf[base + 4] = r;
        dirBuf[base + 5] = g;
        dirBuf[base + 6] = b;
        dirBuf[base + 7] = intensity;
        dirBuf[base + 8] = hx;
        dirBuf[base + 9] = hy;
        dirBuf[base + 10] = hz;
        dirBuf[base + 11] = 0.0f;
    }

    public void addPoint(float uvX, float uvY, float uvSize,
                         float r, float g, float b,
                         float intensity, float specIntensity, float uvHeight) {
        if (totalCount() >= MAX_LIGHTS || uvSize <= 0.0f) {
            return;
        }
        int base = pointCount++ * FLOATS_PER_LIGHT;
        pointBuf[base] = uvX;
        pointBuf[base + 1] = uvY;
        pointBuf[base + 2] = uvSize;
        pointBuf[base + 3] = 1.0f / uvSize;
        pointBuf[base + 4] = r;
        pointBuf[base + 5] = g;
        pointBuf[base + 6] = b;
        pointBuf[base + 7] = intensity;
        pointBuf[base + 8] = specIntensity;
        pointBuf[base + 9] = uvHeight;
        pointBuf[base + 10] = uvSize * uvSize;
        pointBuf[base + 11] = 0.0f;
    }

    public void addLine(float uvX1, float uvY1, float uvX2, float uvY2, float uvSize,
                        float r, float g, float b,
                        float intensity, float uvHeight) {
        if (totalCount() >= MAX_LIGHTS || uvSize <= 0.0f) {
            return;
        }
        int base = lineCount++ * FLOATS_PER_LIGHT;
        lineBuf[base] = uvX1;
        lineBuf[base + 1] = uvY1;
        lineBuf[base + 2] = uvSize;
        lineBuf[base + 3] = 1.0f / uvSize;
        lineBuf[base + 4] = r;
        lineBuf[base + 5] = g;
        lineBuf[base + 6] = b;
        lineBuf[base + 7] = intensity;
        lineBuf[base + 8] = uvX2;
        lineBuf[base + 9] = uvY2;
        lineBuf[base + 10] = uvHeight;
        lineBuf[base + 11] = uvSize * uvSize;
    }

    public void addCone(float uvX, float uvY, float uvSize,
                        float r, float g, float b,
                        float intensity, float arcStartRad, float arcEndRad, float uvHeight) {
        if (totalCount() >= MAX_LIGHTS || uvSize <= 0.0f) {
            return;
        }
        int base = coneCount++ * FLOATS_PER_LIGHT;
        coneBuf[base] = uvX;
        coneBuf[base + 1] = uvY;
        coneBuf[base + 2] = uvSize;
        coneBuf[base + 3] = 1.0f / uvSize;
        coneBuf[base + 4] = r;
        coneBuf[base + 5] = g;
        coneBuf[base + 6] = b;
        coneBuf[base + 7] = intensity;
        coneBuf[base + 8] = arcStartRad;
        coneBuf[base + 9] = arcEndRad;
        coneBuf[base + 10] = uvHeight;
        coneBuf[base + 11] = uvSize * uvSize;
    }

    public FloatBuffer packForUpload() {
        uploadFloats.clear();
        if (dirCount > 0) {
            uploadFloats.put(dirBuf, 0, dirCount * FLOATS_PER_LIGHT);
        }
        if (pointCount > 0) {
            uploadFloats.put(pointBuf, 0, pointCount * FLOATS_PER_LIGHT);
        }
        if (lineCount > 0) {
            uploadFloats.put(lineBuf, 0, lineCount * FLOATS_PER_LIGHT);
        }
        if (coneCount > 0) {
            uploadFloats.put(coneBuf, 0, coneCount * FLOATS_PER_LIGHT);
        }
        uploadFloats.flip();
        return uploadFloats;
    }

    public int copyPackedTo(float[] dst) {
        int offset = 0;
        if (dirCount > 0) {
            int len = dirCount * FLOATS_PER_LIGHT;
            System.arraycopy(dirBuf, 0, dst, offset, len);
            offset += len;
        }
        if (pointCount > 0) {
            int len = pointCount * FLOATS_PER_LIGHT;
            System.arraycopy(pointBuf, 0, dst, offset, len);
            offset += len;
        }
        if (lineCount > 0) {
            int len = lineCount * FLOATS_PER_LIGHT;
            System.arraycopy(lineBuf, 0, dst, offset, len);
            offset += len;
        }
        if (coneCount > 0) {
            int len = coneCount * FLOATS_PER_LIGHT;
            System.arraycopy(coneBuf, 0, dst, offset, len);
        }
        return totalCount();
    }

}
