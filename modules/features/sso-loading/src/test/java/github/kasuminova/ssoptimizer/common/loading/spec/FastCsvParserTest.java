package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.CSVParser;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
                // UTF-8 BOM
                "\uFEFFid,name,value\n1,bomRow,42\n",
                // 引号、转义引号、字段内逗号与换行
                "id,text,notes\n1,\"hello, world\",\"line1\nline2\"\n2,\"say \"\"hi\"\"\",\"a\"\"b\"\"c\"\n",
                "id,text,notes\r\n1,\"line1\r\nline2\",\"\"\"quoted\"\"\"\r\n",
                "id,a,b,c\n1,\"\",plain,\"\"\"\"\n2,\"\"\"x\",a\"b,c\"d,\"pre\"post\n",
                // 注释行与空行（含注释行内跨行引号与非首列 #）
                "id,val\n\n#comment,row\n1,#notComment\n\n \n# \"multiline\nstill comment\"\n2,ok\n",
                // 缺列与多列
                "a,b,c\n1\n1,2\n1,2,3,4,5\n,,\n",
                // 表头空白、引号、尾随逗号、尾随空格列、空表头、重复列名
                "  \"id\" , \"name\"\"x\" , val  \n1,two,3\n",
                "a,b,,\n1,2,3,4\n",
                "a, \n1,2\n",
                "\n1,2\n",
                ",,,\n1,2\n",
                "dup,dup\nfirst,second\n",
                "\"\", \"\"\"\" , \" \n1,2,3\n",
                // 数据单元格首尾空白不裁切
                "id,val\n  spaced  , \" inside \" \n",
                // 末尾带引号闭合且无尾随换行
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
