package github.kasuminova.ssoptimizer.tool.mapping;

import net.fabricmc.mappingio.tree.MappingTree;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class MappingMigratorTest {
    @TempDir
    Path tempDir;

    @Test
    void migratesMatchesWithIllegalIdentifiersIdentityFallbackAndOverlay() throws IOException {
        final Path oldMapping = tempDir.resolve("old.tiny");
        Files.writeString(oldMapping, """
                tiny\t2\t0\tobf\tnamed
                c\tcom/fs/A\tcom/fs/Alpha
                \tf\tI\tObject.super\tcount
                \tf\tLcom/fs/B;\tpayload\tpayload
                \tm\t()I\tÒ00000\tgetCount
                \tm\t(Lcom/fs/B;)V\taccept\taccept
                c\tcom/fs/B\tcom/fs/Beta
                \tf\tF\ta\tvalue
                """, StandardCharsets.UTF_8);

        final Path matches = tempDir.resolve("a-to-b.matches");
        Files.writeString(matches, """
                Matches saved 2026-12-19T00:00:00Z, input files:
                \ta:
                \t\t100\tSHA256\tAAAA\tgame.jar
                \tb:
                \t\t100\tSHA256\tBBBB\tgame.jar
                c\tLcom/fs/A;\tLcom/fs/X;
                \tf\tObject.super;;I\treturn.super;;I
                \tm\tÒ00000()I\tÓ00000()I
                """, StandardCharsets.UTF_8);

        final Path overlay = tempDir.resolve("overlay.tiny");
        Files.writeString(overlay, """
                tiny\t2\t0\tobf\tnamed
                c\tcom/fs/Y\tcom/fs/Beta
                \tf\tF\tb\tvalue
                """, StandardCharsets.UTF_8);

        final Path newGameJar = tempDir.resolve("new-game.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(newGameJar))) {
            writeClass(zip, "com/fs/X", cw -> {
                cw.visitField(Opcodes.ACC_PRIVATE, "return.super", "I", null, null).visitEnd();
                cw.visitField(Opcodes.ACC_PRIVATE, "payload", "Lcom/fs/Y;", null, null).visitEnd();
                cw.visitMethod(Opcodes.ACC_PUBLIC, "Ó00000", "()I", null, null).visitEnd();
                cw.visitMethod(Opcodes.ACC_PUBLIC, "accept", "(Lcom/fs/Y;)V", null, null).visitEnd();
            });
            writeClass(zip, "com/fs/X$1", cw -> {});
            writeClass(zip, "com/fs/Y", cw ->
                    cw.visitField(Opcodes.ACC_PRIVATE, "b", "F", null, null).visitEnd());
        }

        final Path output = tempDir.resolve("migrated.tiny.gz");
        final Path report = tempDir.resolve("report.txt");
        final MappingMigrator.MigrationStats stats = MappingMigrator.migrateToFile(
                oldMapping, matches, List.of(newGameJar), List.of(overlay), output, report);

        assertEquals(3, stats.migratedClasses());
        assertEquals(3, stats.migratedFields());
        assertEquals(2, stats.migratedMethods());
        assertEquals(1, stats.identityFallbackFields());
        assertEquals(1, stats.identityFallbackMethods());
        assertTrue(stats.missedClasses().isEmpty());
        assertTrue(stats.missedFields().isEmpty());
        assertTrue(stats.missedMethods().isEmpty());

        final MemoryMappingTree tree = MappingSubsetProjector.readTinyTree(output);
        final MappingTree.ClassMapping clsX = tree.getClass("com/fs/X");
        assertNotNull(clsX);
        assertEquals("com/fs/Alpha", clsX.getDstName(0));
        assertEquals("count", clsX.getField("return.super", "I").getDstName(0));
        assertEquals("payload", clsX.getField("payload", "Lcom/fs/Y;").getDstName(0));
        assertEquals("getCount", clsX.getMethod("Ó00000", "()I").getDstName(0));
        assertEquals("accept", clsX.getMethod("accept", "(Lcom/fs/Y;)V").getDstName(0));
        assertEquals("com/fs/Alpha$1", tree.getClass("com/fs/X$1").getDstName(0));

        final MappingTree.ClassMapping clsY = tree.getClass("com/fs/Y");
        assertNotNull(clsY);
        assertEquals("com/fs/Beta", clsY.getDstName(0));
        assertEquals("value", clsY.getField("b", "F").getDstName(0));
    }

    @Test
    void failsOnDuplicateNamedClassCollision() throws IOException {
        final Path oldMapping = tempDir.resolve("old.tiny");
        Files.writeString(oldMapping, """
                tiny\t2\t0\tobf\tnamed
                c\tcom/fs/A\tcom/fs/Same
                c\tcom/fs/B\tcom/fs/Other
                """, StandardCharsets.UTF_8);

        final Path matches = tempDir.resolve("a-to-b.matches");
        Files.writeString(matches, """
                Matches saved 2026-12-19T00:00:00Z, input files:
                c\tLcom/fs/A;\tLcom/fs/X;
                c\tLcom/fs/B;\tLcom/fs/Y;
                """, StandardCharsets.UTF_8);

        final Path overlay = tempDir.resolve("overlay.tiny");
        Files.writeString(overlay, """
                tiny\t2\t0\tobf\tnamed
                c\tcom/fs/Y\tcom/fs/Same
                """, StandardCharsets.UTF_8);

        final Path newGameJar = tempDir.resolve("new-game.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(newGameJar))) {
            writeClass(zip, "com/fs/X", cw -> {});
            writeClass(zip, "com/fs/Y", cw -> {});
        }

        final IOException error = assertThrows(IOException.class, () -> MappingMigrator.migrateToFile(
                oldMapping, matches, List.of(newGameJar), List.of(overlay), tempDir.resolve("out.tiny"), null));
        assertTrue(error.getMessage().contains("重复的 named 类名"));
    }

    private static void writeClass(final ZipOutputStream zip, final String internalName,
                                   final java.util.function.Consumer<ClassWriter> customizer) throws IOException {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        customizer.accept(cw);
        cw.visitEnd();
        zip.putNextEntry(new ZipEntry(internalName + ".class"));
        zip.write(cw.toByteArray());
        zip.closeEntry();
    }
}
