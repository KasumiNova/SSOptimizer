package github.kasuminova.ssoptimizer.util.digest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * SHA-256 摘要与十六进制编码工具，所有方法均为无状态纯函数且线程安全。
 */
public final class Digests {

    private static final HexFormat LOWER_HEX = HexFormat.of();

    private Digests() {
    }

    /**
     * 创建新的 SHA-256 {@link MessageDigest} 实例。
     */
    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new AssertionError("JDK 缺少必需的 SHA-256 算法实现", e);
        }
    }

    /**
     * 计算字节数组的 SHA-256 原始摘要字节。
     */
    public static byte[] sha256Bytes(final byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        return sha256().digest(bytes);
    }

    /**
     * 计算字节数组的小写十六进制 SHA-256 摘要。
     */
    public static String sha256Hex(final byte[] bytes) {
        return hex(sha256Bytes(bytes));
    }

    /**
     * 计算 UTF-8 字符串的小写十六进制 SHA-256 摘要。
     */
    public static String sha256Hex(final String value) {
        Objects.requireNonNull(value, "value");
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 流式读取文件内容并计算小写十六进制 SHA-256 摘要。
     */
    public static String sha256Hex(final Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        final MessageDigest digest = sha256();
        final byte[] buffer = new byte[64 * 1024];
        try (InputStream input = Files.newInputStream(file)) {
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return hex(digest.digest());
    }

    /**
     * 将字节数组编码为小写十六进制字符串。
     */
    public static String hex(final byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        return LOWER_HEX.formatHex(bytes);
    }

    /**
     * 以 4 字节大端长度前缀与 UTF-8 字节序列更新摘要，避免多个变长字段顺序写入时出现边界歧义。
     */
    public static void updateUtf8(final MessageDigest digest, final String value) {
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(value, "value");
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
    }

}
