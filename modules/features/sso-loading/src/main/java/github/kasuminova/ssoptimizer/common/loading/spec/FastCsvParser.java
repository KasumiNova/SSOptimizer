package github.kasuminova.ssoptimizer.common.loading.spec;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 保持与原版 {@code CSVParser.parseCsv} 相同的引号转义、注释行与报错语义，基于单遍字符数组扫描实现。
 */
public final class FastCsvParser {
    private static final int INITIAL_CELL_CAPACITY = 128;

    private FastCsvParser() {
    }

    public static JSONArray parseCsv(final String raw) throws JSONException {
        final JSONArray result = new JSONArray();
        final int rawLen = raw.length();
        if (rawLen == 0) {
            return result;
        }

        // 末尾预留两个哨兵位：chars[len] = '\n' 等价于原版在主体末尾补 "\n"，chars[len + 1] = ' ' 供超前读取。
        final char[] chars = new char[rawLen + 2];
        raw.getChars(0, rawLen, chars, 0);
        final int len = collapseCrlfInPlace(raw, chars, rawLen);

        int firstNewline = -1;
        for (int i = 0; i < len; i++) {
            if (chars[i] == '\n') {
                firstNewline = i;
                break;
            }
        }
        if (firstNewline == -1 || len <= firstNewline + 1) {
            return result;
        }

        chars[len] = '\n';
        chars[len + 1] = ' ';

        final String[] headers = parseHeaders(chars, 0, firstNewline);
        final int headerCount = headers.length;
        final StringBuilder cellBuf = new StringBuilder(INITIAL_CELL_CAPACITY);

        JSONObject currRow = null;
        JSONObject lastAddedRow = null;
        int colIndex = 0;
        boolean inQuotes = false;
        boolean atRowStart = true;
        boolean isCommentRow = false;
        int lastQuoteOpenIndex = -1;

        boolean usingBuf = false;
        int runStart = firstNewline + 1;
        int sliceStart = -1;
        int sliceEnd = -1;

        char next = chars[firstNewline + 1];
        for (int i = firstNewline + 1; i <= len; i++) {
            final char c = next;
            next = chars[i + 1];

            if (atRowStart) {
                if (c == '\n') {
                    continue;
                }
                atRowStart = false;
                if (c == '#') {
                    isCommentRow = true;
                    currRow = null;
                } else {
                    isCommentRow = false;
                    currRow = new JSONObject();
                }
                colIndex = 0;
                usingBuf = false;
                sliceStart = -1;
                runStart = i;
            }

            if (c == '"') {
                if (next == '"') {
                    if (!isCommentRow && colIndex < headerCount) {
                        if (!usingBuf) {
                            cellBuf.setLength(0);
                            if (sliceStart >= 0) {
                                cellBuf.append(chars, sliceStart, sliceEnd - sliceStart);
                                sliceStart = -1;
                            }
                            usingBuf = true;
                        }
                        if (runStart < i) {
                            cellBuf.append(chars, runStart, i - runStart);
                        }
                        cellBuf.append('"');
                    }
                    i++;
                    runStart = i + 1;
                    next = chars[runStart];
                } else {
                    final boolean closing = inQuotes;
                    inQuotes = !closing;
                    if (inQuotes) {
                        lastQuoteOpenIndex = i;
                    }
                    if (!isCommentRow && colIndex < headerCount) {
                        if (!usingBuf) {
                            if (runStart < i) {
                                if (closing && sliceStart < 0 && (next == ',' || next == '\n')) {
                                    sliceStart = runStart;
                                    sliceEnd = i;
                                } else {
                                    cellBuf.setLength(0);
                                    if (sliceStart >= 0) {
                                        cellBuf.append(chars, sliceStart, sliceEnd - sliceStart);
                                        sliceStart = -1;
                                    }
                                    cellBuf.append(chars, runStart, i - runStart);
                                    usingBuf = true;
                                }
                            }
                        } else if (runStart < i) {
                            cellBuf.append(chars, runStart, i - runStart);
                        }
                        runStart = i + 1;
                    }
                }
            } else if ((c == ',' || c == '\n') && !inQuotes) {
                if (!isCommentRow && colIndex < headerCount) {
                    final String value;
                    if (usingBuf) {
                        if (runStart < i) {
                            cellBuf.append(chars, runStart, i - runStart);
                        }
                        value = cellBuf.length() == 0 ? "" : cellBuf.toString();
                    } else if (sliceStart >= 0) {
                        value = new String(chars, sliceStart, sliceEnd - sliceStart);
                    } else {
                        value = runStart == i ? "" : new String(chars, runStart, i - runStart);
                    }
                    currRow.put(headers[colIndex], value);
                }

                if (c == ',') {
                    colIndex++;
                    usingBuf = false;
                    sliceStart = -1;
                    runStart = i + 1;
                } else {
                    if (!isCommentRow) {
                        result.put(currRow);
                        lastAddedRow = currRow;
                    }
                    atRowStart = true;
                }
            }
        }

        if (inQuotes) {
            final String lastQuote = rebuildLastQuote(chars, len, lastQuoteOpenIndex);
            final String lastRowStr = lastAddedRow != null ? lastAddedRow.toString(2) : null;
            throw new JSONException(
                    "Mismatched quotes in the string; last quote: [" + lastQuote + "], last added row:\n" + lastRowStr
            );
        }

        return result;
    }

    /** 仅将 CRLF 折叠为 LF，保留孤立 CR，与原版 {@code replaceAll("\r\n", "\n")} 一致。 */
    private static int collapseCrlfInPlace(final String raw, final char[] chars, final int rawLen) {
        final int firstCrlf = raw.indexOf("\r\n");
        if (firstCrlf < 0) {
            return rawLen;
        }
        int write = firstCrlf;
        for (int read = firstCrlf; read < rawLen; read++) {
            final char ch = chars[read];
            if (ch == '\r' && read + 1 < rawLen && chars[read + 1] == '\n') {
                chars[write++] = '\n';
                read++;
            } else {
                chars[write++] = ch;
            }
        }
        return write;
    }

    /**
     * 按原版 {@code headerLine.split(",")}（limit=0）规则切分表头，再对各列执行 trim、剥除首尾单个引号及反转义 {@code ""}。
     */
    private static String[] parseHeaders(final char[] chars, final int start, final int end) {
        if (start == end) {
            return new String[]{""};
        }

        int commaCount = 0;
        for (int i = start; i < end; i++) {
            if (chars[i] == ',') {
                commaCount++;
            }
        }
        final int totalParts = commaCount + 1;
        final int[] starts = new int[totalParts];
        final int[] ends = new int[totalParts];
        int idx = 0;
        int colStart = start;
        for (int i = start; i < end; i++) {
            if (chars[i] == ',') {
                starts[idx] = colStart;
                ends[idx] = i;
                idx++;
                colStart = i + 1;
            }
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
            String header = s == e ? "" : new String(chars, s, e - s);
            if (header.indexOf("\"\"") >= 0) {
                header = header.replace("\"\"", "\"");
            }
            headers[i] = header;
        }
        return headers;
    }

    private static String rebuildLastQuote(final char[] chars, final int len, final int openQuoteIndex) {
        final StringBuilder sb = new StringBuilder(Math.max(16, len - openQuoteIndex));
        for (int i = openQuoteIndex + 1; i <= len; i++) {
            final char c = chars[i];
            final char next = chars[i + 1];
            if (c == '"') {
                if (next == '"') {
                    sb.append('"');
                    i++;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
