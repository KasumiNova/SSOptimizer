package github.kasuminova.ssoptimizer.util.jvm;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 从 Starsector 核心归档的 {@code com/fs/starfarer/Version.class} 常量池解析游戏版本号，无状态且线程安全。
 */
public final class GameVersionReader {

    public static final String UNKNOWN = "unknown";

    private static final String VERSION_CLASS_ENTRY = "com/fs/starfarer/Version.class";

    private static final System.Logger LOG = System.getLogger(GameVersionReader.class.getName());

    private GameVersionReader() {
    }

    /**
     * 从 {@code starfarer_obf.jar} 读取 {@code Version.class} 并解析游戏版本号；文件缺失或读取失败时记录警告并返回 {@link #UNKNOWN}。
     */
    public static String readFromJar(final Path starfarerObfJar) {
        Objects.requireNonNull(starfarerObfJar, "starfarerObfJar");
        if (!Files.isRegularFile(starfarerObfJar)) {
            LOG.log(System.Logger.Level.WARNING, "未找到核心归档，无法识别游戏版本：{0}", starfarerObfJar);
            return UNKNOWN;
        }
        try (ZipFile zip = new ZipFile(starfarerObfJar.toFile())) {
            final ZipEntry entry = zip.getEntry(VERSION_CLASS_ENTRY);
            if (entry == null) {
                LOG.log(System.Logger.Level.WARNING, "核心归档缺少 Version.class，无法识别游戏版本：{0}", starfarerObfJar);
                return UNKNOWN;
            }
            try (InputStream stream = zip.getInputStream(entry)) {
                return readFromClassBytes(stream.readAllBytes());
            }
        } catch (final IOException e) {
            LOG.log(System.Logger.Level.WARNING, "无法从 {0} 读取游戏版本信息：{1}", starfarerObfJar, e.getMessage());
            return UNKNOWN;
        }
    }

    /**
     * 直接解析 {@code Version.class} 字节流中的常量池 UTF-8 条目并提取游戏版本号。
     * 魔数无效或未命中版本字符串时返回 {@link #UNKNOWN}；常量池损坏或遇到未知标签时抛出 {@link IOException}。
     */
    public static String readFromClassBytes(final byte[] classBytes) throws IOException {
        Objects.requireNonNull(classBytes, "classBytes");
        if (classBytes.length < 10) {
            LOG.log(System.Logger.Level.WARNING, "Version.class 字节流过短，无法识别游戏版本");
            return UNKNOWN;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(classBytes))) {
            if (in.readInt() != 0xCAFEBABE) {
                LOG.log(System.Logger.Level.WARNING, "Version.class 魔数无效，无法识别游戏版本");
                return UNKNOWN;
            }
            in.readUnsignedShort();
            in.readUnsignedShort();
            final int cpCount = in.readUnsignedShort();
            String fallback = null;
            for (int i = 1; i < cpCount; i++) {
                final int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> {
                        final String utf = in.readUTF();
                        if (utf.startsWith("Starsector ") && !utf.endsWith("p")) {
                            final String version = utf.substring("Starsector ".length()).trim();
                            if (!version.isEmpty() && Character.isDigit(version.charAt(0))) {
                                return version;
                            }
                        }
                        if (fallback == null && utf.startsWith("0.9") && utf.contains("RC")) {
                            fallback = utf.trim();
                        }
                    }
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> skipFully(in, 4);
                    case 5, 6 -> {
                        skipFully(in, 8);
                        i++;
                    }
                    case 7, 8, 16, 19, 20 -> skipFully(in, 2);
                    case 15 -> skipFully(in, 3);
                    default -> throw new IOException("无法识别的常量池标记：" + tag);
                }
            }
            return fallback != null ? fallback : UNKNOWN;
        }
    }

    private static void skipFully(final DataInputStream in, final int bytes) throws IOException {
        int remaining = bytes;
        while (remaining > 0) {
            final int skipped = in.skipBytes(remaining);
            if (skipped <= 0) {
                throw new IOException("Version.class 常量池意外截断");
            }
            remaining -= skipped;
        }
    }

}
