package github.kasuminova.ssoptimizer.util.jvm;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StackMapTableValidatorTest {

    @Test
    void acceptsValidStackMapTableAcrossFrameKinds() throws IOException {
        byte[] smt = stackMapTable(
                // frame 0: same (delta=2 -> offset 2)
                new byte[] {2},
                // frame 1: same_locals_1_stack_item (delta=0 -> offset 3), ITEM_Object cp#2 (ThisClass)
                new byte[] {64, 7, 0, 2},
                // frame 2: full_frame (delta=1 -> offset 5), 2 locals (Object #2, Float), 1 stack (Uninitialized @ 0)
                new byte[] {(byte) 255, 0, 1, 0, 2, 7, 0, 2, 2, 0, 1, 8, 0, 0},
                // frame 3: append 1 (delta=0 -> offset 6), ITEM_Integer
                new byte[] {(byte) 252, 0, 0, 1},
                // frame 4: chop 1 (delta=0 -> offset 7)
                new byte[] {(byte) 250, 0, 0}
        );
        byte[] classBytes = buildClassWithStackMapTable(16, smt);
        assertNull(StackMapTableValidator.findMalformedReason(classBytes));
    }

    @Test
    void acceptsClassWithoutStackMapTable() throws IOException {
        byte[] classBytes = buildClassWithStackMapTable(8, null);
        assertNull(StackMapTableValidator.findMalformedReason(classBytes));
    }

    @Test
    void detectsInvalidVerificationTypeTag() throws IOException {
        // full_frame with invalid verification_type_info tag 0x63 (99)
        byte[] smt = stackMapTable(
                new byte[] {(byte) 255, 0, 1, 0, 1, 7, 0, 2, 0, 1, 0x63}
        );
        byte[] classBytes = buildClassWithStackMapTable(16, smt);
        String reason = StackMapTableValidator.findMalformedReason(classBytes);
        assertNotNull(reason);
        assertTrue(reason.contains("run()V"));
        assertTrue(reason.contains("99"));
    }

    @Test
    void detectsReservedFrameType() throws IOException {
        byte[] smt = stackMapTable(new byte[] {(byte) 200});
        String reason = StackMapTableValidator.findMalformedReason(buildClassWithStackMapTable(16, smt));
        assertNotNull(reason);
        assertTrue(reason.contains("200"));
    }

    @Test
    void detectsObjectReferencingNonClassConstantPoolEntry() throws IOException {
        // cp#1 is Utf8, not CONSTANT_Class
        byte[] smt = stackMapTable(new byte[] {64, 7, 0, 1});
        String reason = StackMapTableValidator.findMalformedReason(buildClassWithStackMapTable(16, smt));
        assertNotNull(reason);
        assertTrue(reason.contains("ITEM_Object"));
    }

    @Test
    void detectsOutOfBoundsBytecodeAndUninitializedOffsets() throws IOException {
        // cumulative offset 10 >= codeLength 8
        byte[] oobFrame = stackMapTable(new byte[] {10});
        assertNotNull(StackMapTableValidator.findMalformedReason(buildClassWithStackMapTable(8, oobFrame)));

        // ITEM_Uninitialized newOffset 8 >= codeLength 8
        byte[] oobUninit = stackMapTable(new byte[] {64, 8, 0, 8});
        assertNotNull(StackMapTableValidator.findMalformedReason(buildClassWithStackMapTable(8, oobUninit)));
    }

    @Test
    void detectsTruncatedOrTrailingStackMapTableBytes() throws IOException {
        byte[] truncated = new byte[] {0, 2, 1};
        assertNotNull(StackMapTableValidator.findMalformedReason(buildClassWithStackMapTable(16, truncated)));

        byte[] trailing = new byte[] {0, 1, 1, 0};
        String reason = StackMapTableValidator.findMalformedReason(buildClassWithStackMapTable(16, trailing));
        assertNotNull(reason);
        assertTrue(reason.contains("trailing"));
    }

    @Test
    void returnsNullForNonClassOrTruncatedClassHeader() {
        assertNull(StackMapTableValidator.findMalformedReason(null));
        assertNull(StackMapTableValidator.findMalformedReason(new byte[] {1, 2, 3, 4}));
        assertNull(StackMapTableValidator.findMalformedReason(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE, 0, 0, 0, 51, 0, 5}));
    }

    private static byte[] stackMapTable(byte[]... frames) throws IOException {
        var out = new ByteArrayOutputStream();
        var data = new DataOutputStream(out);
        data.writeShort(frames.length);
        for (byte[] frame : frames) {
            data.write(frame);
        }
        return out.toByteArray();
    }

    private static byte[] buildClassWithStackMapTable(int codeLength, byte @Nullable [] stackMapTableBytes) throws IOException {
        var out = new ByteArrayOutputStream();
        var d = new DataOutputStream(out);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(51);

        boolean hasSmt = stackMapTableBytes != null;
        int cpCount = hasSmt ? 9 : 8;
        d.writeShort(cpCount);
        // #1 Utf8 "example/Sample"
        writeUtf8(d, "example/Sample");
        // #2 Class #1
        d.writeByte(7);
        d.writeShort(1);
        // #3 Utf8 "java/lang/Object"
        writeUtf8(d, "java/lang/Object");
        // #4 Class #3
        d.writeByte(7);
        d.writeShort(3);
        // #5 Utf8 "run"
        writeUtf8(d, "run");
        // #6 Utf8 "()V"
        writeUtf8(d, "()V");
        // #7 Utf8 "Code"
        writeUtf8(d, "Code");
        if (hasSmt) {
            // #8 Utf8 "StackMapTable"
            writeUtf8(d, "StackMapTable");
        }

        d.writeShort(0x0021); // ACC_PUBLIC | ACC_SUPER
        d.writeShort(2);      // this_class
        d.writeShort(4);      // super_class
        d.writeShort(0);      // interfaces_count
        d.writeShort(0);      // fields_count
        d.writeShort(1);      // methods_count

        // method run()V
        d.writeShort(0x0001);
        d.writeShort(5);
        d.writeShort(6);
        d.writeShort(1);      // attributes_count (Code)

        var codeAttr = new ByteArrayOutputStream();
        var c = new DataOutputStream(codeAttr);
        c.writeShort(2);
        c.writeShort(2);
        c.writeInt(codeLength);
        byte[] code = new byte[codeLength];
        if (codeLength > 0) {
            code[codeLength - 1] = (byte) 0xB1; // RETURN
        }
        c.write(code);
        c.writeShort(0); // exception_table_length
        if (stackMapTableBytes != null) {
            c.writeShort(1);
            c.writeShort(8);
            c.writeInt(stackMapTableBytes.length);
            c.write(stackMapTableBytes);
        } else {
            c.writeShort(0);
        }

        byte[] codeAttrBytes = codeAttr.toByteArray();
        d.writeShort(7);
        d.writeInt(codeAttrBytes.length);
        d.write(codeAttrBytes);

        d.writeShort(0); // class attributes_count
        return out.toByteArray();
    }

    private static void writeUtf8(DataOutputStream d, String s) throws IOException {
        byte[] utf = s.getBytes(StandardCharsets.UTF_8);
        d.writeByte(1);
        d.writeShort(utf.length);
        d.write(utf);
    }

}
