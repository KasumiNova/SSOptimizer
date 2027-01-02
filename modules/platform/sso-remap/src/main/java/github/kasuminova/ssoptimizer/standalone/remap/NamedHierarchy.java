package github.kasuminova.ssoptimizer.standalone.remap;

import net.fabricmc.tinyremapper.TinyRemapper;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class NamedHierarchy {

    private NamedHierarchy() {
    }

    static byte[] header(final byte[] bytes) {
        final var writer = new ClassWriter(0);
        new ClassReader(bytes).accept(writer, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return writer.toByteArray();
    }

    static Path project(final MappingProjection mapping, final Map<String, byte[]> headers, final List<Path> dependencies,
                        final Path output)
            throws IOException {
        final Path input = output.resolveSibling("named-hierarchy-input.jar");
        writeStored(input, headers);
        final int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
        final TinyRemapper reverse = TinyRemapper.newRemapper().withMappings(mapping.reverseProvider())
                .ignoreConflicts(false).removeFrames(true).threads(threads).build();
        final Map<String, byte[]> projected = new TreeMap<>();
        try {
            reverse.readClassPath(dependencies.toArray(Path[]::new));
            reverse.readInputs(input);
            reverse.apply((name, bytes) -> {
                final String entry = (name.startsWith("/META-INF/versions/") ? name.substring(1) : name) + ".class";
                synchronized (projected) {
                    if (projected.putIfAbsent(entry, bytes) != null) {
                        throw new IllegalArgumentException("Conflicting projected hierarchy entry: " + entry);
                    }
                }
            });
        } finally {
            reverse.finish();
        }
        writeStored(output, projected);
        return output;
    }

    private static void writeStored(final Path output, final Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(output, StandardOpenOption.CREATE_NEW))) {
            final CRC32 crc = new CRC32();
            for (var entry : entries.entrySet()) {
                ArchiveEntries.validateName(entry.getKey());
                final byte[] data = entry.getValue();
                final ZipEntry zipEntry = new ZipEntry(entry.getKey());
                zipEntry.setMethod(ZipEntry.STORED);
                zipEntry.setSize(data.length);
                zipEntry.setCompressedSize(data.length);
                crc.reset();
                crc.update(data);
                zipEntry.setCrc(crc.getValue());
                zip.putNextEntry(zipEntry);
                zip.write(data);
                zip.closeEntry();
            }
        }
    }

}
