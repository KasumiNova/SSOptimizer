package github.kasuminova.ssoptimizer.common.render.atlas;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Objects;

final class AtlasPagePixels {

    private static final int BYTES_PER_PIXEL = Integer.BYTES;

    private AtlasPagePixels() {
    }

    static ByteBuffer compose(final AtlasPacker.Page page,
                              final Map<String, RawRgbaImage> images,
                              final int pageSize,
                              final int padding) {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(images, "images");
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive: " + pageSize);
        }
        if (padding < 0) {
            throw new IllegalArgumentException("padding must be non-negative: " + padding);
        }

        final int totalBytes = Math.multiplyExact(Math.multiplyExact(pageSize, pageSize), BYTES_PER_PIXEL);
        final ByteBuffer dst = DirectBufferPool.allocateGcManaged(totalBytes);
        if (page.placements().isEmpty()) {
            return dst;
        }

        int maxPlacementWidth = 0;
        for (AtlasPacker.Placement placement : page.placements()) {
            if (placement.width() > maxPlacementWidth) {
                maxPlacementWidth = placement.width();
            }
        }
        final byte[] paddedRow = new byte[Math.multiplyExact(maxPlacementWidth + padding * 2, BYTES_PER_PIXEL)];

        for (AtlasPacker.Placement placement : page.placements()) {
            final RawRgbaImage image = images.remove(placement.path());
            if (image == null) {
                throw new IllegalStateException("[SSOptimizer] Atlas page missing decoded image: " + placement.path());
            }
            blitWithPadding(dst, pageSize, image, placement, padding, paddedRow);
        }
        return dst;
    }

    private static void blitWithPadding(final ByteBuffer dst,
                                        final int pageSize,
                                        final RawRgbaImage image,
                                        final AtlasPacker.Placement placement,
                                        final int padding,
                                        final byte[] paddedRow) {
        final int x = placement.x();
        final int y = placement.y();
        final int w = placement.width();
        final int h = placement.height();
        if (image.width() != w || image.height() != h) {
            throw new IllegalArgumentException(
                    "Image dimensions mismatch for " + placement.path()
                            + ": expected=" + w + "x" + h + ", actual=" + image.width() + "x" + image.height());
        }
        final int left = x - padding;
        final int top = y - padding;
        final int right = x + w + padding;
        final int bottom = y + h + padding;
        if (left < 0 || top < 0 || right > pageSize || bottom > pageSize) {
            throw new IllegalArgumentException(
                    "Placement out of page bounds for " + placement.path()
                            + ": rect=[" + left + "," + top + "," + right + "," + bottom + "), pageSize=" + pageSize);
        }

        final byte[] src = image.rgba();
        final int rowBytes = w * BYTES_PER_PIXEL;
        final int paddingBytes = padding * BYTES_PER_PIXEL;
        final int paddedRowBytes = rowBytes + paddingBytes * 2;
        final int pageRowBytes = pageSize * BYTES_PER_PIXEL;

        for (int sy = 0; sy < h; sy++) {
            assemblePaddedRow(src, sy * rowBytes, rowBytes, paddingBytes, paddedRow);
            final int logicalY = y + sy;
            dst.put(dstOffset(pageSize, pageRowBytes, left, logicalY), paddedRow, 0, paddedRowBytes);

            if (sy == 0 && padding > 0) {
                for (int py = top; py < y; py++) {
                    dst.put(dstOffset(pageSize, pageRowBytes, left, py), paddedRow, 0, paddedRowBytes);
                }
            }
            if (sy == h - 1 && padding > 0) {
                for (int py = y + h; py < bottom; py++) {
                    dst.put(dstOffset(pageSize, pageRowBytes, left, py), paddedRow, 0, paddedRowBytes);
                }
            }
        }
    }

    private static void assemblePaddedRow(final byte[] src,
                                          final int srcOffset,
                                          final int rowBytes,
                                          final int paddingBytes,
                                          final byte[] paddedRow) {
        System.arraycopy(src, srcOffset, paddedRow, paddingBytes, rowBytes);
        final int bodyEnd = paddingBytes + rowBytes;
        for (int i = paddingBytes; i < bodyEnd; i += BYTES_PER_PIXEL) {
            if (paddedRow[i + 3] == 0) {
                paddedRow[i] = 0;
                paddedRow[i + 1] = 0;
                paddedRow[i + 2] = 0;
            }
        }
        if (paddingBytes > 0) {
            fillRepeatedPixel(paddedRow, 0, paddingBytes,
                    paddedRow[paddingBytes], paddedRow[paddingBytes + 1],
                    paddedRow[paddingBytes + 2], paddedRow[paddingBytes + 3]);
            final int lastPixel = bodyEnd - BYTES_PER_PIXEL;
            fillRepeatedPixel(paddedRow, bodyEnd, paddingBytes,
                    paddedRow[lastPixel], paddedRow[lastPixel + 1],
                    paddedRow[lastPixel + 2], paddedRow[lastPixel + 3]);
        }
    }

    private static void fillRepeatedPixel(final byte[] target,
                                          final int startOffset,
                                          final int byteLength,
                                          final byte r,
                                          final byte g,
                                          final byte b,
                                          final byte a) {
        final int endOffset = startOffset + byteLength;
        for (int i = startOffset; i < endOffset; i += BYTES_PER_PIXEL) {
            target[i] = r;
            target[i + 1] = g;
            target[i + 2] = b;
            target[i + 3] = a;
        }
    }

    private static int dstOffset(final int pageSize, final int pageRowBytes, final int left, final int logicalY) {
        // OpenGL 纹理数据按底向上（bottom-up）排列，与原版逻辑行 y -> pageSize - 1 - y 保持一致。
        return (pageSize - 1 - logicalY) * pageRowBytes + left * BYTES_PER_PIXEL;
    }

}
