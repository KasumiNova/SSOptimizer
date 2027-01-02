package github.kasuminova.ssfwlib.pipeline;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class JniDescriptorParserTest {

    @Test
    void parsesPrimitivesObjectsAndNestedArrays() throws Exception {
        assertEquals("I", JniDescriptorParser.parseFieldDescriptor("I"));
        assertEquals("Ljava/lang/String;", JniDescriptorParser.parseFieldDescriptor("Ljava/lang/String;"));
        assertEquals("[[Lcom/fs/graphics/Sprite;", JniDescriptorParser.parseFieldDescriptor("[[Lcom/fs/graphics/Sprite;"));

        final var method = JniDescriptorParser.parseMethodDescriptor("(IF[Ljava/lang/String;[[I)Lcom/fs/graphics/Sprite;");
        assertEquals(List.of("I", "F", "[Ljava/lang/String;", "[[I"), method.parameterDescriptors());
        assertEquals("Lcom/fs/graphics/Sprite;", method.returnDescriptor());

        final var voidMethod = JniDescriptorParser.parseMethodDescriptor("()V");
        assertEquals(List.of(), voidMethod.parameterDescriptors());
        assertEquals("V", voidMethod.returnDescriptor());

        assertEquals(int.class, JniDescriptorParser.resolveType("I", name -> Class.forName(name.replace('/', '.'))));
        assertEquals(String[][].class, JniDescriptorParser.resolveType("[[Ljava/lang/String;", name -> Class.forName(name.replace('/', '.'))));
        assertEquals(float[].class, JniDescriptorParser.resolveType("[F", name -> Class.forName(name.replace('/', '.'))));
        assertEquals(void.class, JniDescriptorParser.resolveType("V", name -> Class.forName(name.replace('/', '.'))));
    }

    @Test
    void rejectsMalformedDescriptors() {
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor(null));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor(""));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor("V"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor("[V"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor("Ljava/lang/String"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor("L;"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor("Ljava.lang.String;"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseFieldDescriptor("II"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseMethodDescriptor("(V)V"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseMethodDescriptor("()"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseMethodDescriptor("()VV"));
        assertThrows(IllegalArgumentException.class, () -> JniDescriptorParser.parseMethodDescriptor("()Lcom/foo/Bar"));
    }

}
