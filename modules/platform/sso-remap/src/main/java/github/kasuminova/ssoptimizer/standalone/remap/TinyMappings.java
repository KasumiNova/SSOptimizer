package github.kasuminova.ssoptimizer.standalone.remap;

import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.MappingVisitor;
import net.fabricmc.mappingio.format.MappingFormat;
import net.fabricmc.mappingio.tree.MemoryMappingTree;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.zip.GZIPInputStream;

/**
 * 读取普通或 GZIP 压缩的 Tiny v2（{@code obf -> named}）映射文件。
 */
public final class TinyMappings {

    private static final String SRC_NAMESPACE = "obf";
    private static final String DST_NAMESPACE = "named";

    private TinyMappings() {
    }

    /**
     * 读取 {@code obf -> named} 映射树；命名空间不符时抛出 {@link IOException}。
     */
    public static MemoryMappingTree readObfToNamed(final Path mapping) throws IOException {
        return readObfToNamed(mapping, false, UnaryOperator.identity(), IOException::new);
    }

    /**
     * 读取 {@code obf -> named} 映射树，支持强制校验 Tiny v2 文件头、自定义访问器校验以及指定输入异常类型。
     */
    public static MemoryMappingTree readObfToNamed(final Path mapping,
                                                   final boolean requireV2Header,
                                                   final UnaryOperator<MappingVisitor> visitorWrapper,
                                                   final Function<String, IOException> inputErrorFactory)
            throws IOException {
        Objects.requireNonNull(mapping, "mapping");
        Objects.requireNonNull(visitorWrapper, "visitorWrapper");
        Objects.requireNonNull(inputErrorFactory, "inputErrorFactory");

        final MemoryMappingTree tree = new MemoryMappingTree();
        try (var raw = new BufferedInputStream(Files.newInputStream(mapping))) {
            raw.mark(2);
            final boolean compressed = raw.read() == 0x1f && raw.read() == 0x8b;
            raw.reset();
            try (var reader = new BufferedReader(new InputStreamReader(
                    compressed ? new GZIPInputStream(raw) : raw, StandardCharsets.UTF_8))) {
                if (requireV2Header) {
                    reader.mark(65536);
                    final String header = reader.readLine();
                    if (header == null || !header.startsWith("tiny\t2\t0\t")) {
                        throw inputErrorFactory.apply("Expected Tiny v2 header: " + mapping);
                    }
                    reader.reset();
                    MappingReader.read(reader, visitorWrapper.apply(tree));
                } else {
                    MappingReader.read(reader, MappingFormat.TINY_2_FILE, visitorWrapper.apply(tree));
                }
            }
        }
        if (!SRC_NAMESPACE.equals(tree.getSrcNamespace()) || !tree.getDstNamespaces().contains(DST_NAMESPACE)) {
            throw inputErrorFactory.apply("Expected Tiny obf -> named mapping: " + mapping);
        }
        return tree;
    }

}
