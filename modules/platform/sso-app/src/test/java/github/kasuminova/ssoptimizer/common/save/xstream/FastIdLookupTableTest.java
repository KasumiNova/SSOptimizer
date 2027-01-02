package github.kasuminova.ssoptimizer.common.save.xstream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastIdLookupTableTest {

    @Test
    void parsesBijectiveBase36AndRejectsLeadingZerosUppercaseAndOverflow() {
        assertEquals(0, FastIdLookupTable.parseBijectiveBase36("0"));
        assertEquals(1, FastIdLookupTable.parseBijectiveBase36("1"));
        assertEquals(35, FastIdLookupTable.parseBijectiveBase36("z"));
        assertEquals(36, FastIdLookupTable.parseBijectiveBase36("10"));
        assertEquals(46_655, FastIdLookupTable.parseBijectiveBase36("zzz"));
        assertEquals(2_147_483_647, FastIdLookupTable.parseBijectiveBase36("zik0zj"));

        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36(""));
        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36("01"));
        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36("00"));
        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36("A1"));
        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36("zik0zk"));
        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36("zzzzzz"));
        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36("1234567"));
        assertEquals(-1, FastIdLookupTable.parseBijectiveBase36("custom_id"));
    }

    @Test
    void handlesDenseSequentialSparseDecimalAndFallbackStringKeysTogether() {
        final FastIdLookupTable table = new FastIdLookupTable(64);

        final Object[] denseObjs = new Object[3000];
        for (int i = 1; i < denseObjs.length; i++) {
            final String key = XStreamReferenceIdHelper.nextReferenceId(i);
            denseObjs[i] = new Object();
            table.put(key, denseObjs[i]);
        }

        // 模拟原版十进制大序号（在 36 进制空间属于稀疏整数）以及非标准字符串 ID
        final Object sparseObj = new Object();
        final Object customObj = new Object();
        final Object leadingZeroObj = new Object();
        table.put("100000", sparseObj);
        table.put("custom_ref_key", customObj);
        table.put("01", leadingZeroObj);

        for (int i = 1; i < denseObjs.length; i++) {
            final String key = XStreamReferenceIdHelper.nextReferenceId(i);
            assertSame(denseObjs[i], table.get(key));
        }
        assertSame(sparseObj, table.get("100000"));
        assertSame(customObj, table.get("custom_ref_key"));
        assertSame(leadingZeroObj, table.get("01"));
        assertTrue(table.containsKey("100000"));
        assertEquals(2999 + 3, table.size());

        // 覆盖 sparse -> dense 晋升并再次写入同一 key，确保 size 不重复累加。
        final FastIdLookupTable promoTable = new FastIdLookupTable(64);
        final String sparseKey = XStreamReferenceIdHelper.nextReferenceId(20_000);
        final Object v1 = new Object();
        final Object v2 = new Object();
        promoTable.put(sparseKey, v1);
        assertEquals(1, promoTable.size());
        promoTable.put(XStreamReferenceIdHelper.nextReferenceId(15_000), new Object());
        promoTable.put(sparseKey, v2);
        assertSame(v2, promoTable.get(sparseKey));
        assertEquals(2, promoTable.size());
    }

}
