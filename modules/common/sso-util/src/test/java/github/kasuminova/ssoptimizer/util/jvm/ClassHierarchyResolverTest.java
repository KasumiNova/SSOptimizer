package github.kasuminova.ssoptimizer.util.jvm;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassHierarchyResolverTest {

    @Test
    void parsesValidClassHeaderAndRejectsTruncatedInput() throws IOException {
        byte[] cls = minimalClass("pkg/Child", "pkg/Base", false, "pkg/IfaceA", "pkg/IfaceB");
        var header = ClassHierarchyResolver.parseHeader(cls);
        assertNotNull(header);
        assertEquals("pkg/Base", header.superName());
        assertFalse(header.isInterface());
        assertArrayEquals(new String[] {"pkg/IfaceA", "pkg/IfaceB"}, header.interfaces());

        assertNull(ClassHierarchyResolver.parseHeader(null));
        assertNull(ClassHierarchyResolver.parseHeader(new byte[] {0, 1, 2}));
    }

    @Test
    void resolvesCommonSuperClassAcrossClassesInterfacesArraysAndCycles() throws IOException {
        Map<String, byte[]> classes = Map.of(
                "pkg/Api", minimalClass("pkg/Api", "java/lang/Object", true),
                "pkg/Base", minimalClass("pkg/Base", "java/lang/Object", false, "pkg/Api"),
                "pkg/SubA", minimalClass("pkg/SubA", "pkg/Base", false),
                "pkg/SubB", minimalClass("pkg/SubB", "pkg/Base", false),
                "pkg/CycleA", minimalClass("pkg/CycleA", "pkg/CycleB", false),
                "pkg/CycleB", minimalClass("pkg/CycleB", "pkg/CycleA", false)
        );
        Map<String, ClassHierarchyResolver.@Nullable ClassHeader> cache = new HashMap<>();

        assertEquals("pkg/Base", ClassHierarchyResolver.resolveCommonSuperClass("pkg/SubA", "pkg/SubB", classes::get, cache));
        assertEquals("pkg/Api", ClassHierarchyResolver.resolveCommonSuperClass("pkg/Api", "pkg/SubA", classes::get, cache));
        assertEquals("[[Lpkg/Base;", ClassHierarchyResolver.resolveCommonSuperClass("[[Lpkg/SubA;", "[[Lpkg/SubB;", classes::get, cache));
        assertEquals("[Ljava/lang/Object;",
                ClassHierarchyResolver.resolveCommonSuperClass("[[Ljava/lang/String;", "[Ljava/lang/Object;", classes::get, cache));
        assertEquals("java/io/Serializable", ClassHierarchyResolver.resolveCommonSuperClass("[I", "java/io/Serializable", classes::get, cache));
        assertEquals("java/lang/Cloneable", ClassHierarchyResolver.resolveCommonSuperClass("[I", "java/lang/Cloneable", classes::get, cache));
        assertEquals("[Ljava/io/Serializable;",
                ClassHierarchyResolver.resolveCommonSuperClass("[[I", "[Ljava/io/Serializable;", classes::get, cache));
        assertEquals("java/lang/Object", ClassHierarchyResolver.resolveCommonSuperClass("[I", "[J", classes::get, cache));
        assertEquals("java/lang/Object", ClassHierarchyResolver.resolveCommonSuperClass("pkg/SubA", "pkg/Missing", classes::get, cache));
        assertEquals("java/lang/Object", ClassHierarchyResolver.resolveCommonSuperClass("pkg/CycleA", "pkg/SubA", classes::get, cache));
        assertTrue(cache.containsKey("pkg/SubA"));
    }

    @Test
    void decodesModifiedUtf8ClassNamesIncludingEmbeddedNull() throws IOException {
        byte[] cls = minimalClassWithRawSuperUtf8("pkg/Obf", new byte[] {'p', 'k', 'g', '/', (byte) 0xC0, (byte) 0x80, 'A'});
        var header = ClassHierarchyResolver.parseHeader(cls);
        assertNotNull(header);
        assertEquals("pkg/\u0000A", header.superName());
    }

    private static byte[] minimalClassWithRawSuperUtf8(String name, byte[] superRawUtf8) throws IOException {
        var out = new ByteArrayOutputStream();
        var d = new DataOutputStream(out);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(61);
        d.writeShort(5);
        writeUtf8(d, name);
        d.writeByte(7);
        d.writeShort(1);
        d.writeByte(1);
        d.writeShort(superRawUtf8.length);
        d.write(superRawUtf8);
        d.writeByte(7);
        d.writeShort(3);
        d.writeShort(0x0021);
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(0);
        d.writeShort(0);
        d.writeShort(0);
        d.writeShort(0);
        return out.toByteArray();
    }

    private static byte[] minimalClass(String name, String superName, boolean isInterface, String... interfaces) throws IOException {
        var out = new ByteArrayOutputStream();
        var d = new DataOutputStream(out);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(61);

        int cpCount = 1 + 2 * (2 + interfaces.length);
        d.writeShort(cpCount);

        writeUtf8(d, name);          // #1
        d.writeByte(7);
        d.writeShort(1);             // #2
        writeUtf8(d, superName);     // #3
        d.writeByte(7);
        d.writeShort(3);             // #4

        int next = 5;
        int[] ifaceClassIndices = new int[interfaces.length];
        for (int i = 0; i < interfaces.length; i++) {
            writeUtf8(d, interfaces[i]);
            int utfIdx = next++;
            d.writeByte(7);
            d.writeShort(utfIdx);
            ifaceClassIndices[i] = next++;
        }

        d.writeShort(isInterface ? 0x0601 : 0x0021);
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(interfaces.length);
        for (int idx : ifaceClassIndices) {
            d.writeShort(idx);
        }
        d.writeShort(0); // fields
        d.writeShort(0); // methods
        d.writeShort(0); // attrs
        return out.toByteArray();
    }

    private static void writeUtf8(DataOutputStream d, String s) throws IOException {
        byte[] utf = s.getBytes(StandardCharsets.UTF_8);
        d.writeByte(1);
        d.writeShort(utf.length);
        d.write(utf);
    }

}
