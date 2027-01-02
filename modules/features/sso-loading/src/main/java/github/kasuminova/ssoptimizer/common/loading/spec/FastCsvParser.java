package github.kasuminova.ssoptimizer.common.loading.spec;

import github.kasuminova.ssoptimizer.util.collection.SchemaStringMap;
import github.kasuminova.ssoptimizer.util.collection.StringKeySchema;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.SsoJsonAccess;
import org.jspecify.annotations.Nullable;

/**
 * 保持与原版 {@code CSVParser.parseCsv} 相同的引号转义、注释行与报错语义，基于 {@code char[]} 裸索引扫描与 {@link String} 零压缩切片实现。
 */
public final class FastCsvParser {

    private static final int INITIAL_CELL_CAPACITY = 128;

    private FastCsvParser() {
    }

    public static JSONArray parseCsv(final String raw) throws JSONException {
        return parseCsvWithReservedKey(raw, null);
    }

    /**
     * 解析 CSV 文本，并为每行底层 {@link SchemaStringMap} 额外预留一个可选键槽位（例如 {@code fs_rowSource}），
     * 使调用方后续补充该元信息字段时不再触发整行升格。
     */
    public static JSONArray parseCsvWithReservedKey(final String raw, final @Nullable String reservedKey)
            throws JSONException {
        if (raw.isEmpty()) {
            return new JSONArray();
        }
        final String text = collapseCrlfIfPresent(raw);
        final int len = text.length();
        final int firstNewline = text.indexOf('\n');
        if (firstNewline < 0 || firstNewline + 1 >= len) {
            return new JSONArray();
        }

        // 冷启动期 C2 尚未内联 String.charAt，使用 char[] 裸索引扫字符，同时保留 text 做 substring 与 indexOf。
        final char[] chars = text.toCharArray();
        final String[] headers = parseHeaders(text, chars, firstNewline);
        final StringKeySchema schema = StringKeySchema.ofWithOptionalKey(headers, reservedKey);
        final JSONArray result = SsoJsonAccess.newArrayWithCapacity(Math.max(16, len >>> 7));
        parseBody(text, chars, firstNewline + 1, len, schema, headers.length, result);
        return result;
    }

    private static void parseBody(final String text,
                                  final char[] chars,
                                  final int bodyStart,
                                  final int len,
                                  final StringKeySchema schema,
                                  final int headerCount,
                                  final JSONArray result)
            throws JSONException {
        final StringBuilder cellBuf = new StringBuilder(INITIAL_CELL_CAPACITY);
        JSONObject lastAddedRow = null;
        int i = bodyStart;

        while (i < len) {
            final char first = chars[i];
            if (first == '\n') {
                i++;
                continue;
            }
            if (first == '#') {
                i = skipCommentRow(text, chars, i, len, lastAddedRow);
                continue;
            }

            final SchemaStringMap<Object> rowMap = new SchemaStringMap<>(schema);
            i = parseDataRow(text, chars, i, len, schema, headerCount, rowMap, cellBuf, lastAddedRow);
            final JSONObject row = SsoJsonAccess.wrapSchemaMap(rowMap);
            result.put(row);
            lastAddedRow = row;
        }
    }

    private static int parseDataRow(final String text,
                                    final char[] chars,
                                    int i,
                                    final int len,
                                    final StringKeySchema schema,
                                    final int headerCount,
                                    final SchemaStringMap<Object> rowMap,
                                    final StringBuilder cellBuf,
                                    final @Nullable JSONObject lastAddedRow)
            throws JSONException {
        int colIndex = 0;
        while (true) {
            if (i >= len) {
                if (colIndex < headerCount) {
                    rowMap.setAtSlot(schema.slotForColumn(colIndex), "");
                }
                return len;
            }

            final char ch = chars[i];
            if (ch == ',') {
                if (colIndex < headerCount) {
                    rowMap.setAtSlot(schema.slotForColumn(colIndex), "");
                }
                colIndex++;
                i++;
                continue;
            }
            if (ch == '\n') {
                if (colIndex < headerCount) {
                    rowMap.setAtSlot(schema.slotForColumn(colIndex), "");
                }
                return i + 1;
            }

            if (ch == '"') {
                // 仅在首字符开启普通引号且闭合引号紧跟分隔符或结尾时走单次 indexOf 快路径，避免误切 "" 或 "a"b。
                if (i + 1 < len && chars[i + 1] != '"') {
                    final int close = text.indexOf('"', i + 1);
                    if (close > i) {
                        final int after = close + 1;
                        if (after == len) {
                            if (colIndex < headerCount) {
                                rowMap.setAtSlot(schema.slotForColumn(colIndex), text.substring(i + 1, close));
                            }
                            return len;
                        }
                        final char next = chars[after];
                        if (next == ',') {
                            if (colIndex < headerCount) {
                                rowMap.setAtSlot(schema.slotForColumn(colIndex), text.substring(i + 1, close));
                            }
                            colIndex++;
                            i = after + 1;
                            continue;
                        }
                        if (next == '\n') {
                            if (colIndex < headerCount) {
                                rowMap.setAtSlot(schema.slotForColumn(colIndex), text.substring(i + 1, close));
                            }
                            return after + 1;
                        }
                    }
                }
                final int nextPos = parseComplexCell(
                        chars, i, len, colIndex < headerCount, cellBuf, rowMap, schema, colIndex, lastAddedRow);
                if (nextPos < 0) {
                    return ~nextPos;
                }
                colIndex++;
                i = nextPos;
                continue;
            }

            final int cellStart = i;
            int p = i + 1;
            boolean hasQuote = false;
            while (p < len) {
                final char c = chars[p];
                if (c == ',' || c == '\n') {
                    break;
                }
                if (c == '"') {
                    hasQuote = true;
                    break;
                }
                p++;
            }

            if (hasQuote) {
                final int nextPos = parseComplexCell(
                        chars, cellStart, len, colIndex < headerCount, cellBuf, rowMap, schema, colIndex, lastAddedRow);
                if (nextPos < 0) {
                    return ~nextPos;
                }
                colIndex++;
                i = nextPos;
                continue;
            }

            if (colIndex < headerCount) {
                rowMap.setAtSlot(schema.slotForColumn(colIndex), text.substring(cellStart, p));
            }
            if (p >= len) {
                return len;
            }
            if (chars[p] == '\n') {
                return p + 1;
            }
            colIndex++;
            i = p + 1;
        }
    }

    /**
     * 解析含转义引号、内嵌引号或跨行引号的单元格。
     * 返回非负值表示遇到逗号后的下一列起始下标；返回按位取反的负值（{@code ~nextRowStart}）表示本行结束。
     */
    private static int parseComplexCell(final char[] chars,
                                        final int cellStart,
                                        final int len,
                                        final boolean recordValue,
                                        final StringBuilder cellBuf,
                                        final SchemaStringMap<Object> rowMap,
                                        final StringKeySchema schema,
                                        final int colIndex,
                                        final @Nullable JSONObject lastAddedRow)
            throws JSONException {
        cellBuf.setLength(0);
        boolean inQuotes = false;
        int lastQuoteOpenIndex = -1;
        int runStart = cellStart;
        int i = cellStart;

        while (i < len) {
            final char c = chars[i];
            if (c == '"') {
                final char next = i + 1 < len ? chars[i + 1] : '\n';
                if (next == '"') {
                    if (recordValue) {
                        if (runStart < i) {
                            cellBuf.append(chars, runStart, i - runStart);
                        }
                        cellBuf.append('"');
                    }
                    i += 2;
                    runStart = i;
                } else {
                    inQuotes = !inQuotes;
                    if (inQuotes) {
                        lastQuoteOpenIndex = i;
                    }
                    if (recordValue && runStart < i) {
                        cellBuf.append(chars, runStart, i - runStart);
                    }
                    i++;
                    runStart = i;
                }
            } else if ((c == ',' || c == '\n') && !inQuotes) {
                if (recordValue) {
                    if (runStart < i) {
                        cellBuf.append(chars, runStart, i - runStart);
                    }
                    final String value = cellBuf.length() == 0 ? "" : cellBuf.toString();
                    rowMap.setAtSlot(schema.slotForColumn(colIndex), value);
                }
                return c == ',' ? (i + 1) : ~(i + 1);
            } else {
                i++;
            }
        }

        if (inQuotes) {
            throw mismatchedQuoteException(chars, len, lastQuoteOpenIndex, lastAddedRow);
        }

        if (recordValue) {
            if (runStart < len) {
                cellBuf.append(chars, runStart, len - runStart);
            }
            final String value = cellBuf.length() == 0 ? "" : cellBuf.toString();
            rowMap.setAtSlot(schema.slotForColumn(colIndex), value);
        }
        return ~len;
    }

    private static int skipCommentRow(final String text,
                                      final char[] chars,
                                      final int rowStart,
                                      final int len,
                                      final @Nullable JSONObject lastAddedRow)
            throws JSONException {
        final int nl = text.indexOf('\n', rowStart);
        final int lineEnd = nl >= 0 ? nl : len;
        final int firstQuote = text.indexOf('"', rowStart);
        if (firstQuote < 0 || firstQuote >= lineEnd) {
            return nl >= 0 ? nl + 1 : len;
        }

        boolean inQuotes = false;
        int lastQuoteOpenIndex = -1;
        int i = firstQuote;
        while (i < len) {
            final char c = chars[i];
            if (c == '"') {
                if (i + 1 < len && chars[i + 1] == '"') {
                    i += 2;
                } else {
                    inQuotes = !inQuotes;
                    if (inQuotes) {
                        lastQuoteOpenIndex = i;
                    }
                    i++;
                }
            } else if (c == '\n' && !inQuotes) {
                return i + 1;
            } else {
                i++;
            }
        }

        if (inQuotes) {
            throw mismatchedQuoteException(chars, len, lastQuoteOpenIndex, lastAddedRow);
        }
        return len;
    }

    /**
     * 仅将 CRLF 折叠为 LF，保留孤立 CR，与原版 {@code replaceAll("\r\n", "\n")} 一致。
     */
    private static String collapseCrlfIfPresent(final String raw) {
        final int firstCrlf = raw.indexOf("\r\n");
        if (firstCrlf < 0) {
            return raw;
        }
        final int len = raw.length();
        final StringBuilder sb = new StringBuilder(len);
        sb.append(raw, 0, firstCrlf);
        int i = firstCrlf;
        while (i < len) {
            final int nextCrlf = raw.indexOf("\r\n", i);
            if (nextCrlf < 0) {
                sb.append(raw, i, len);
                break;
            }
            if (nextCrlf > i) {
                sb.append(raw, i, nextCrlf);
            }
            sb.append('\n');
            i = nextCrlf + 2;
        }
        return sb.toString();
    }

    /**
     * 按原版 {@code headerLine.split(",")}（limit=0）规则切分表头，再对各列执行 trim、剥除首尾单个引号及反转义 {@code ""}。
     */
    private static String[] parseHeaders(final String text, final char[] chars, final int end) {
        if (end == 0) {
            return new String[] {""};
        }

        int commaCount = 0;
        for (int pos = text.indexOf(','); pos >= 0 && pos < end; pos = text.indexOf(',', pos + 1)) {
            commaCount++;
        }
        final int totalParts = commaCount + 1;
        final int[] starts = new int[totalParts];
        final int[] ends = new int[totalParts];
        int idx = 0;
        int colStart = 0;
        for (int pos = text.indexOf(','); pos >= 0 && pos < end; pos = text.indexOf(',', pos + 1)) {
            starts[idx] = colStart;
            ends[idx] = pos;
            idx++;
            colStart = pos + 1;
        }
        starts[idx] = colStart;
        ends[idx] = end;

        int count = totalParts;
        while (count > 0 && starts[count - 1] == ends[count - 1]) {
            count--;
        }

        final String[] headers = new String[count];
        for (int i = 0; i < count; i++) {
            int s = starts[i];
            int e = ends[i];
            while (s < e && chars[s] <= ' ') {
                s++;
            }
            while (e > s && chars[e - 1] <= ' ') {
                e--;
            }
            if (s < e && chars[s] == '"') {
                s++;
            }
            if (s < e && chars[e - 1] == '"') {
                e--;
            }
            String header = s == e ? "" : text.substring(s, e);
            if (header.indexOf("\"\"") >= 0) {
                header = header.replace("\"\"", "\"");
            }
            headers[i] = header;
        }
        return headers;
    }

    private static JSONException mismatchedQuoteException(final char[] chars,
                                                          final int len,
                                                          final int lastQuoteOpenIndex,
                                                          final @Nullable JSONObject lastAddedRow)
            throws JSONException {
        final String lastQuote = rebuildLastQuote(chars, len, lastQuoteOpenIndex);
        final String lastRowStr = lastAddedRow != null ? lastAddedRow.toString(2) : null;
        return new JSONException(
                "Mismatched quotes in the string; last quote: [" + lastQuote + "], last added row:\n" + lastRowStr
        );
    }

    /**
     * 仅在未闭合引号错误路径执行，按原版 {@code lastQuote} 累积规则重建报错片段。
     */
    private static String rebuildLastQuote(final char[] chars, final int len, final int lastQuoteOpenIndex) {
        if (lastQuoteOpenIndex < 0) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(Math.max(16, len - lastQuoteOpenIndex + 1));
        for (int i = lastQuoteOpenIndex + 1; i < len; i++) {
            final char c = chars[i];
            if (c == '"' && i + 1 < len && chars[i + 1] == '"') {
                sb.append('"');
                i++;
            } else {
                sb.append(c);
            }
        }
        // 原版在正文末尾补 "\n"，未闭合引号会将其一并收入 lastQuote。
        sb.append('\n');
        return sb.toString();
    }

}
