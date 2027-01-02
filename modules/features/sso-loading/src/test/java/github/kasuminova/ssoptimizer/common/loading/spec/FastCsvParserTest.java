package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.CSVParser;
import com.fs.util.ResourceLoader;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

final class FastCsvParserTest {

    @Test
    void matchesVanillaAcrossStandardAndBoundaryInputs() throws JSONException {
        final List<String> cases = List.of(
                "",
                "id,name,value",
                "id,name,value\n",
                "id,name,value\r\n",
                "id,name,value\n1,alpha,100",
                "id,name,value\n1,alpha,100\n2,beta,200\n",
                "id,name,value\r\n1,alpha,100\r\n2,beta,200\r\n",
                "id,name,value\r\n1,alpha\r1,100\r\r\n2,beta,200",
                "\uFEFFid,name,value\n1,bomRow,42\n",
                "id,text,notes\n1,\"hello, world\",\"line1\nline2\"\n2,\"say \"\"hi\"\"\",\"a\"\"b\"\"c\"\n",
                "id,text,notes\r\n1,\"line1\r\nline2\",\"\"\"quoted\"\"\"\r\n",
                "id,a,b,c\n1,\"\",plain,\"\"\"\"\n2,\"\"\"x\",a\"b,c\"d,\"pre\"post\n",
                "id,val\n\n#comment,row\n1,#notComment\n\n \n# \"multiline\nstill comment\"\n2,ok\n",
                "a,b,c\n1\n1,2\n1,2,3,4,5\n,,\n",
                "  \"id\" , \"name\"\"x\" , val  \n1,two,3\n",
                "a,b,,\n1,2,3,4\n",
                "a, \n1,2\n",
                "\n1,2\n",
                ",,,\n1,2\n",
                "dup,dup\nfirst,second\n",
                "\"\", \"\"\"\" , \" \n1,2,3\n",
                "id,val\n  spaced  , \" inside \" \n",
                "id,val\n1,\"last\""
        );

        for (int idx = 0; idx < cases.size(); idx++) {
            final String csv = cases.get(idx);
            assertEquivalentToVanilla(csv, "case #" + idx);
        }
    }

    @Test
    void matchesVanillaMismatchedQuoteExceptions() {
        final List<String> malformedCases = List.of(
                "id,val\n1,\"unclosed",
                "id,val\n1,ok\n2,\"unclosed\"\"quote",
                "id,val\n1,\"",
                "id,val\n# \"unclosed comment quote\n1,2",
                "id,val\r\n1,ok\r\n2,\"line1\r\nline2"
        );

        for (int idx = 0; idx < malformedCases.size(); idx++) {
            final String csv = malformedCases.get(idx);
            final JSONException expected = assertThrows(JSONException.class, () -> CSVParser.parseCsv(csv));
            final JSONException actual = assertThrows(JSONException.class, () -> FastCsvParser.parseCsv(csv));
            assertEquals(expected.getMessage(), actual.getMessage(), "malformed case #" + idx);
        }
    }

    @Test
    void matchesVanillaOnRandomizedSyntheticCsvDocuments() throws JSONException {
        final Random rng = new Random(20261228L);
        final String[] tokens = {
                "", "abc", " 123 ", "a,b", "x\ny", "x\r\ny", "q\"\"r", "\"quoted\"",
                "\"has,comma\nand\nnewline\"", "#hash", "pre\"mid\"post", "\"\""
        };

        for (int doc = 0; doc < 200; doc++) {
            final StringBuilder sb = new StringBuilder();
            final String lineSep = rng.nextBoolean() ? "\n" : "\r\n";
            final int cols = 1 + rng.nextInt(6);
            for (int c = 0; c < cols; c++) {
                if (c > 0) {
                    sb.append(',');
                }
                sb.append(rng.nextBoolean() ? "\"h" + c + "\"" : " h" + c + " ");
            }
            if (rng.nextInt(5) == 0) {
                sb.append(',');
            }
            sb.append(lineSep);

            final int rows = rng.nextInt(25);
            for (int r = 0; r < rows; r++) {
                final int kind = rng.nextInt(10);
                if (kind == 0) {
                    sb.append(lineSep);
                    continue;
                }
                if (kind == 1) {
                    sb.append("#comment row ").append(r).append(lineSep);
                    continue;
                }
                final int rowCols = 1 + rng.nextInt(cols + 2);
                for (int c = 0; c < rowCols; c++) {
                    if (c > 0) {
                        sb.append(',');
                    }
                    sb.append(tokens[rng.nextInt(tokens.length)]);
                }
                if (r + 1 < rows || rng.nextBoolean()) {
                    sb.append(lineSep);
                }
            }

            final String csv = sb.toString();
            assertEquivalentToVanilla(csv, "random doc #" + doc);
        }
    }

    @Test
    void parseCsvWithReservedKeyAndLinearMergeMatchesVanillaOrderAndDedup() throws IOException, JSONException {
        final String modACsv = "id,val\nmod_only,a1\nshared,from_mod_a\n,empty_id_ignored\n";
        final String modBCsv = "id,val\nshared,from_mod_b\nmod_b_only,b1\n";
        final String coreCsv = "id,val\ncore_1,c1\nshared,from_core\ncore_2,c2\n";

        final FastCsvLoader.CsvStreamWork wA = new FastCsvLoader.CsvStreamWork(
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, "mods/modA"), null);
        wA.rows = FastCsvParser.parseCsvWithReservedKey(modACsv, "fs_rowSource");
        assertFalse(wA.rows.getJSONObject(0).has("fs_rowSource"));

        final FastCsvLoader.CsvStreamWork wB = new FastCsvLoader.CsvStreamWork(
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, "mods/modB"), null);
        wB.rows = FastCsvParser.parseCsvWithReservedKey(modBCsv, "fs_rowSource");

        final FastCsvLoader.CsvStreamWork wCore = new FastCsvLoader.CsvStreamWork(
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, "starsector-core"), null);
        wCore.rows = FastCsvParser.parseCsvWithReservedKey(coreCsv, "fs_rowSource");

        final JSONArray merged = FastCsvLoader.mergeParsedTables(
                List.of(wA, wB, wCore),
                List.of("id"),
                "data/campaign/rules.csv",
                true,
                "fs_rowSource",
                null
        );

        assertEquals(5, merged.length());
        assertEquals("core_1", merged.getJSONObject(0).getString("id"));
        assertEquals("starsector-core/data/campaign/rules.csv", merged.getJSONObject(0).getString("fs_rowSource"));
        assertEquals("core_2", merged.getJSONObject(1).getString("id"));
        assertEquals("mod_only", merged.getJSONObject(2).getString("id"));
        assertEquals("shared", merged.getJSONObject(3).getString("id"));
        assertEquals("from_mod_a", merged.getJSONObject(3).getString("val"));
        assertEquals("mods/modA/data/campaign/rules.csv", merged.getJSONObject(3).getString("fs_rowSource"));
        assertEquals("mod_b_only", merged.getJSONObject(4).getString("id"));

        final FastCsvLoader.CsvStreamWork dupWork = new FastCsvLoader.CsvStreamWork(
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, "mods/dup"), null);
        dupWork.rows = FastCsvParser.parseCsvWithReservedKey("id,val\nrepeated,1\nrepeated,2\n", "fs_rowSource");
        final RuntimeException dupEx = assertThrows(RuntimeException.class, () -> FastCsvLoader.mergeParsedTables(
                List.of(dupWork), List.of("id"), "data/test.csv", true, "fs_rowSource", null));
        assertNotNull(dupEx.getMessage());
        assertTrue(dupEx.getMessage().contains("Duplicate key [repeated |] while loading [data/test.csv from [mods/dup]"));

        final FastCsvLoader.CsvStreamWork multiKeyWork = new FastCsvLoader.CsvStreamWork(
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, "mods/multi"), null);
        multiKeyWork.rows = FastCsvParser.parseCsvWithReservedKey("id,type,text\n,,ignored\na,SHIP,t1\na,WEAPON,t2\n", "fs_rowSource");
        final JSONArray multiMerged = FastCsvLoader.mergeParsedTables(
                List.of(multiKeyWork), List.of("id", "type"), "data/strings/descriptions.csv", false, "fs_rowSource", null);
        assertEquals(2, multiMerged.length());
        assertEquals("t1", multiMerged.getJSONObject(0).getString("text"));
        assertEquals("t2", multiMerged.getJSONObject(1).getString("text"));
    }

    private static void assertEquivalentToVanilla(final String csv, final String label) throws JSONException {
        JSONArray expected = null;
        JSONException expectedEx = null;
        try {
            expected = CSVParser.parseCsv(csv);
        } catch (final JSONException e) {
            expectedEx = e;
        }

        if (expectedEx != null) {
            final JSONException actualEx = assertThrows(JSONException.class, () -> FastCsvParser.parseCsv(csv), label);
            assertEquals(expectedEx.getMessage(), actualEx.getMessage(), label);
            return;
        }

        assertNotNull(expected);
        final JSONArray actual = FastCsvParser.parseCsv(csv);
        assertEquals(expected.length(), actual.length(), label + " row count");
        for (int i = 0; i < expected.length(); i++) {
            final JSONObject expRow = expected.getJSONObject(i);
            final JSONObject actRow = actual.getJSONObject(i);
            final Set<String> expKeys = collectKeys(expRow);
            final Set<String> actKeys = collectKeys(actRow);
            assertEquals(expKeys, actKeys, label + " row " + i + " keys");
            for (final String key : expKeys) {
                assertEquals(expRow.getString(key), actRow.getString(key),
                        label + " row " + i + " col [" + key + "]");
            }
        }
    }

    private static Set<String> collectKeys(final JSONObject obj) {
        final Set<String> keys = new TreeSet<>();
        final Iterator<?> it = obj.keys();
        while (it.hasNext()) {
            final Object key = it.next();
            if (!(key instanceof String str)) {
                fail("Unexpected non-string JSON key: " + key);
                return keys;
            }
            keys.add(str);
        }
        return keys;
    }

}
