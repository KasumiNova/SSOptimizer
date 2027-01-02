package github.kasuminova.ssoptimizer.util.jvm;

import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class JvmMemberNamesTest {

    @Test
    void detectsInvalidFieldAndMethodNamesAccordingToJvmSpec() {
        assertFalse(JvmMemberNames.isInvalid("normalName$1", false));
        assertFalse(JvmMemberNames.isInvalid("normalName$1", true));
        assertFalse(JvmMemberNames.isInvalid("<init>", true));
        assertFalse(JvmMemberNames.isInvalid("<clinit>", true));
        assertFalse(JvmMemberNames.isInvalid("<init>", false));

        assertTrue(JvmMemberNames.isInvalid("", false));
        assertTrue(JvmMemberNames.isInvalid("", true));
        assertTrue(JvmMemberNames.isInvalid(null, false));
        assertTrue(JvmMemberNames.isInvalid("a.b", false));
        assertTrue(JvmMemberNames.isInvalid("a;b", false));
        assertTrue(JvmMemberNames.isInvalid("a[b", false));
        assertTrue(JvmMemberNames.isInvalid("a/b", true));
        assertTrue(JvmMemberNames.isInvalid("<other>", true));
        assertTrue(JvmMemberNames.isInvalid("bad>name", true));
    }

    @Test
    void sanitizesInvalidNamesWithStableSha256PrefixAndPreservesValidNames() {
        assertEquals("validField", JvmMemberNames.sanitize("validField", false));
        assertEquals("<init>", JvmMemberNames.sanitize("<init>", true));
        assertEquals("$sso$" + Digests.sha256Hex("Object.super"),
                JvmMemberNames.sanitize("Object.super", false));
        assertEquals("$sso$" + Digests.sha256Hex("<bad>"),
                JvmMemberNames.sanitize("<bad>", true));
    }

}
