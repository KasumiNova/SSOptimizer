package github.kasuminova.ssoglib.pipeline;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

public final class FastPngEncoder implements AutoCloseable {

    private static final byte[] PNG_SIGNATURE = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final byte[] CHUNK_IHDR    = new byte[] {'I', 'H', 'D', 'R'};
    private static final byte[] CHUNK_IDAT    = new byte[] {'I', 'D', 'A', 'T'};
    private static final byte[] CHUNK_IEND    = new byte[] {'I', 'E', 'N', 'D'};
    private static final int    FILTER_SUB    = 1;

    private final Deflater deflater        = new Deflater(Deflater.BEST_SPEED);
    private final CRC32    crc32           = new CRC32();
    private final byte[]   deflateBuffer   = new byte[16384];
    private final byte[]   intScratch      = new byte[4];
    private byte[]         scanlineScratch = new byte[0];

    public byte[] encodeRgba(int width, int height, byte[] rgba) throws IOException {
        int expectedBytes = validateInputs(width, height, rgba);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, expectedBytes / 2));
        writeRgbaToStream(width, height, rgba, out);
        return out.toByteArray();
    }

    public void writeRgbaPng(Path targetFile, int width, int height, byte[] rgba) throws IOException {
        validateInputs(width, height, rgba);
        Path parent = targetFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempFile = targetFile.resolveSibling(targetFile.getFileName() + ".tmp." + Thread.currentThread().threadId());
        try {
            try (OutputStream out = Files.newOutputStream(tempFile)) {
                writeRgbaToStream(width, height, rgba, out);
            }
            Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static int validateInputs(int width, int height, byte[] rgba) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid PNG dimensions: " + width + "x" + height);
        }
        int expectedBytes = Math.multiplyExact(Math.multiplyExact(width, height), 4);
        if (rgba == null || rgba.length < expectedBytes) {
            throw new IllegalArgumentException("RGBA buffer too small for " + width + "x" + height);
        }
        return expectedBytes;
    }

    private void writeRgbaToStream(int width, int height, byte[] rgba, OutputStream out) throws IOException {
        out.write(PNG_SIGNATURE);

        byte[] ihdr = new byte[13];
        putIntBE(ihdr, 0, width);
        putIntBE(ihdr, 4, height);
        ihdr[8] = 8; // 8-bit per channel
        ihdr[9] = 6; // RGBA
        ihdr[10] = 0;
        ihdr[11] = 0;
        ihdr[12] = 0;
        writeChunk(out, CHUNK_IHDR, ihdr, ihdr.length);

        ByteArrayOutputStream compressed = new ByteArrayOutputStream(Math.max(128, width * height));
        int stride = width * 4;
        int scanlineLen = stride + 1;
        if (scanlineScratch.length < scanlineLen) {
            scanlineScratch = new byte[scanlineLen];
        }
        byte[] scanline = scanlineScratch;

        deflater.reset();
        for (int y = 0; y < height; y++) {
            int rowStart = y * stride;
            scanline[0] = FILTER_SUB;
            scanline[1] = rgba[rowStart];
            scanline[2] = rgba[rowStart + 1];
            scanline[3] = rgba[rowStart + 2];
            scanline[4] = rgba[rowStart + 3];
            for (int x = 4; x < stride; x++) {
                scanline[x + 1] = (byte) (rgba[rowStart + x] - rgba[rowStart + x - 4]);
            }
            deflater.setInput(scanline, 0, scanlineLen);
            drainDeflater(compressed, false);
        }
        deflater.finish();
        drainDeflater(compressed, true);

        byte[] idatBytes = compressed.toByteArray();
        writeChunk(out, CHUNK_IDAT, idatBytes, idatBytes.length);
        writeChunk(out, CHUNK_IEND, intScratch, 0);
    }

    private void drainDeflater(ByteArrayOutputStream compressed, boolean finishing) {
        while (finishing ? !deflater.finished() : !deflater.needsInput()) {
            int produced = deflater.deflate(deflateBuffer, 0, deflateBuffer.length);
            if (produced > 0) {
                compressed.write(deflateBuffer, 0, produced);
            } else if (!finishing && deflater.needsInput()) {
                break;
            }
        }
    }

    private void writeChunk(OutputStream out, byte[] type, byte[] data, int length) throws IOException {
        writeIntBE(out, length);
        out.write(type, 0, 4);
        if (length > 0) {
            out.write(data, 0, length);
        }
        crc32.reset();
        crc32.update(type, 0, 4);
        if (length > 0) {
            crc32.update(data, 0, length);
        }
        writeIntBE(out, (int) crc32.getValue());
    }

    private void writeIntBE(OutputStream out, int value) throws IOException {
        putIntBE(intScratch, 0, value);
        out.write(intScratch, 0, 4);
    }

    private static void putIntBE(byte[] dst, int offset, int value) {
        dst[offset] = (byte) (value >>> 24);
        dst[offset + 1] = (byte) (value >>> 16);
        dst[offset + 2] = (byte) (value >>> 8);
        dst[offset + 3] = (byte) value;
    }

    @Override
    public void close() {
        deflater.end();
    }

}
