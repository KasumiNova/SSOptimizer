package github.kasuminova.ssoptimizer.common.save.xml;

import com.thoughtworks.xstream.converters.ErrorWriter;
import com.thoughtworks.xstream.io.ExtendedHierarchicalStreamReader;
import com.thoughtworks.xstream.io.HierarchicalStreamReader;
import com.thoughtworks.xstream.io.StreamException;
import com.thoughtworks.xstream.io.xml.XmlFriendlyNameCoder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * 直接解析 UTF-8 字节流的轻量 XML Pull Reader，跳过 Xerces StAX、命名空间栈与 InputStreamReader。
 * 遵循 StAX 语义：{@link #close()} 不关闭底层 {@link InputStream}。
 */
public final class FastUtf8XmlReader implements ExtendedHierarchicalStreamReader {
    private static final int DEFAULT_BUFFER_SIZE = 65_536;
    private static final int INITIAL_DEPTH = 32;
    private static final int INITIAL_ATTRS = 8;

    private static final int STATE_UNKNOWN = 0;
    private static final int STATE_HAS_CHILD = 1;
    private static final int STATE_END_CONSUMED = 2;

    private static final XmlFriendlyNameCoder DEFAULT_NAME_CODER = new XmlFriendlyNameCoder();

    private final InputStream input;
    private final byte[] buf;
    private int pos;
    private int limit;
    private boolean eof;

    private final XmlNameInterner nameInterner = new XmlNameInterner();
    private char[] textBuf = new char[256];

    private String[] nodeNameStack = new String[INITIAL_DEPTH];
    private int depth;

    private String curNodeName;
    private String[] curAttrNames = new String[INITIAL_ATTRS];
    private String[] curAttrValues = new String[INITIAL_ATTRS];
    private int curAttrCount;
    private boolean curEmpty;
    private int childState;

    private String peekedNodeName;
    private String[] peekedAttrNames = new String[INITIAL_ATTRS];
    private String[] peekedAttrValues = new String[INITIAL_ATTRS];
    private int peekedAttrCount;
    private boolean peekedEmpty;

    public FastUtf8XmlReader(final InputStream input) {
        this(input, DEFAULT_BUFFER_SIZE);
    }

    public FastUtf8XmlReader(final InputStream input, final int bufferSize) {
        this.input = input;
        this.buf = new byte[Math.max(4096, bufferSize)];
        skipBom();
        readRootStartTag();
    }

    @Override
    public boolean hasMoreChildren() {
        if (childState == STATE_END_CONSUMED) {
            return false;
        }
        if (childState == STATE_HAS_CHILD) {
            return true;
        }
        return scanToNextChildOrEnd();
    }

    @Override
    public String peekNextChild() {
        return hasMoreChildren() ? peekedNodeName : null;
    }

    @Override
    public void moveDown() {
        if (childState != STATE_HAS_CHILD && !scanToNextChildOrEnd()) {
            throw new StreamException("当前节点无子元素可进入: " + curNodeName);
        }
        if (depth == nodeNameStack.length) {
            nodeNameStack = Arrays.copyOf(nodeNameStack, nodeNameStack.length * 2);
        }
        nodeNameStack[depth++] = peekedNodeName;
        curNodeName = peekedNodeName;
        final String[] tmpNames = curAttrNames;
        curAttrNames = peekedAttrNames;
        peekedAttrNames = tmpNames;
        final String[] tmpValues = curAttrValues;
        curAttrValues = peekedAttrValues;
        peekedAttrValues = tmpValues;
        curAttrCount = peekedAttrCount;
        curEmpty = peekedEmpty;
        childState = curEmpty ? STATE_END_CONSUMED : STATE_UNKNOWN;
        peekedNodeName = null;
        peekedAttrCount = 0;
        peekedEmpty = false;
    }

    @Override
    public void moveUp() {
        if (childState == STATE_HAS_CHILD) {
            final int initialDepth = peekedEmpty ? 0 : 1;
            peekedNodeName = null;
            peekedAttrCount = 0;
            peekedEmpty = false;
            skipNestedElements(initialDepth);
        } else if (childState == STATE_UNKNOWN) {
            skipNestedElements(0);
        }
        if (depth > 0) {
            nodeNameStack[--depth] = null;
        }
        curNodeName = depth > 0 ? nodeNameStack[depth - 1] : null;
        curAttrCount = 0;
        curEmpty = false;
        childState = STATE_UNKNOWN;
    }

    @Override
    public String getNodeName() {
        return curNodeName;
    }

    @Override
    public String getValue() {
        if (childState == STATE_END_CONSUMED) {
            return "";
        }
        if (childState == STATE_HAS_CHILD) {
            return "";
        }
        return readElementText();
    }

    /** 尝试直接从当前 UTF-8 缓冲解析简单十进制 int 叶子节点，避免分配中间 String。 */
    public int getValueAsInt() {
        if (childState == STATE_UNKNOWN && !curEmpty) {
            int p = pos;
            final int lim = limit;
            if (p < lim) {
                boolean neg = false;
                byte b = buf[p];
                if (b == '-') {
                    neg = true;
                    p++;
                } else if (b == '+') {
                    p++;
                }
                final int digitStart = p;
                if (p < lim && !(buf[p] == '0' && p + 1 < lim && buf[p + 1] != '<')) {
                    long acc = 0L;
                    while (p < lim) {
                        b = buf[p];
                        final int d = b - '0';
                        if (d < 0 || d > 9) {
                            break;
                        }
                        acc = acc * 10L + d;
                        if (acc > 2_147_483_648L) {
                            break;
                        }
                        p++;
                    }
                    if (p > digitStart && p + 2 < lim && buf[p] == '<' && buf[p + 1] == '/') {
                        final int val = neg ? (int) -acc : (int) acc;
                        if (neg || acc <= Integer.MAX_VALUE) {
                            if (tryConsumeInlineEndTag(p + 2)) {
                                return val;
                            }
                        }
                    }
                }
            }
        }
        return Long.decode(getValue()).intValue();
    }

    /** 尝试直接从当前 UTF-8 缓冲解析简单十进制 long 叶子节点，避免分配中间 String。 */
    public long getValueAsLong() {
        if (childState == STATE_UNKNOWN && !curEmpty) {
            int p = pos;
            final int lim = limit;
            if (p < lim) {
                boolean neg = false;
                byte b = buf[p];
                if (b == '-') {
                    neg = true;
                    p++;
                } else if (b == '+') {
                    p++;
                }
                final int digitStart = p;
                if (p < lim && !(buf[p] == '0' && p + 1 < lim && buf[p + 1] != '<')) {
                    long acc = 0L;
                    boolean overflow = false;
                    while (p < lim) {
                        b = buf[p];
                        final int d = b - '0';
                        if (d < 0 || d > 9) {
                            break;
                        }
                        if (acc > 922_337_203_685_477_580L) {
                            overflow = true;
                            break;
                        }
                        acc = acc * 10L + d;
                        if (acc < 0L) {
                            if (!(neg && acc == Long.MIN_VALUE)) {
                                overflow = true;
                                break;
                            }
                        }
                        p++;
                    }
                    if (!overflow && p > digitStart && p + 2 < lim && buf[p] == '<' && buf[p + 1] == '/') {
                        if (tryConsumeInlineEndTag(p + 2)) {
                            return neg ? -acc : acc;
                        }
                    }
                }
            }
        }
        return Long.decode(getValue());
    }

    /** 尝试直接从当前 UTF-8 缓冲解析 true/false 叶子节点，避免分配中间 String。 */
    public boolean getValueAsBoolean() {
        if (childState == STATE_UNKNOWN && !curEmpty) {
            final int p = pos;
            final int lim = limit;
            if (p + 6 < lim
                    && buf[p] == 't' && buf[p + 1] == 'r' && buf[p + 2] == 'u' && buf[p + 3] == 'e'
                    && buf[p + 4] == '<' && buf[p + 5] == '/'
                    && tryConsumeInlineEndTag(p + 6)) {
                return true;
            }
            if (p + 7 < lim
                    && buf[p] == 'f' && buf[p + 1] == 'a' && buf[p + 2] == 'l' && buf[p + 3] == 's' && buf[p + 4] == 'e'
                    && buf[p + 5] == '<' && buf[p + 6] == '/'
                    && tryConsumeInlineEndTag(p + 7)) {
                return false;
            }
        }
        return "true".equalsIgnoreCase(getValue());
    }

    public float getValueAsFloat() {
        return Float.parseFloat(getValue());
    }

    public double getValueAsDouble() {
        return Double.parseDouble(getValue());
    }

    @Override
    public String getAttribute(final String name) {
        final int count = curAttrCount;
        final String[] names = curAttrNames;
        for (int i = 0; i < count; i++) {
            final String attrName = names[i];
            if (attrName == name || attrName.equals(name)) {
                return curAttrValues[i];
            }
        }
        return null;
    }

    @Override
    public String getAttribute(final int index) {
        if (index < 0 || index >= curAttrCount) {
            throw new IndexOutOfBoundsException("Attribute index out of range: " + index);
        }
        return curAttrValues[index];
    }

    @Override
    public int getAttributeCount() {
        return curAttrCount;
    }

    @Override
    public String getAttributeName(final int index) {
        if (index < 0 || index >= curAttrCount) {
            throw new IndexOutOfBoundsException("Attribute index out of range: " + index);
        }
        return curAttrNames[index];
    }

    @Override
    public Iterator<String> getAttributeNames() {
        final int count = curAttrCount;
        final String[] names = curAttrNames;
        return new Iterator<>() {
            private int idx;

            @Override
            public boolean hasNext() {
                return idx < count;
            }

            @Override
            public String next() {
                if (idx >= count) {
                    throw new NoSuchElementException();
                }
                return names[idx++];
            }
        };
    }

    @Override
    public void appendErrors(final ErrorWriter errorWriter) {
        errorWriter.add("node", curNodeName != null ? curNodeName : "<none>");
    }

    @Override
    public void close() {
        // 遵循 StAX 语义：不关闭底层 InputStream。
    }

    @Override
    public HierarchicalStreamReader underlyingReader() {
        return this;
    }

    private boolean tryConsumeInlineEndTag(int p) {
        final int lim = limit;
        while (p < lim) {
            if (buf[p] == '>') {
                pos = p + 1;
                childState = STATE_END_CONSUMED;
                return true;
            }
            p++;
        }
        return false;
    }

    private void skipBom() {
        if (ensureAvailable(3)
                && (buf[pos] & 0xFF) == 0xEF
                && (buf[pos + 1] & 0xFF) == 0xBB
                && (buf[pos + 2] & 0xFF) == 0xBF) {
            pos += 3;
        }
    }

    private void readRootStartTag() {
        while (true) {
            skipWhitespace();
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("XML 流为空，未找到根节点");
            }
            if (b != '<') {
                throw new StreamException("XML 根节点前出现非法字符: " + (char) b);
            }
            final int next = peekByteOrEof();
            if (next == '?') {
                pos++;
                skipProcessingInstruction();
            } else if (next == '!') {
                pos++;
                skipBangConstruct();
            } else {
                parseStartTagIntoCurrent();
                nodeNameStack[0] = curNodeName;
                depth = 1;
                return;
            }
        }
    }

    private boolean scanToNextChildOrEnd() {
        while (true) {
            if (!skipToLt()) {
                throw new StreamException("XML 流在节点内提前结束: " + curNodeName);
            }
            // '<' 已被消费
            final int next = peekByteOrEof();
            if (next == '/') {
                pos++;
                skipToGt();
                childState = STATE_END_CONSUMED;
                return false;
            }
            if (next == '?') {
                pos++;
                skipProcessingInstruction();
                continue;
            }
            if (next == '!') {
                pos++;
                skipBangConstruct();
                continue;
            }
            parseStartTagIntoPeeked();
            childState = STATE_HAS_CHILD;
            return true;
        }
    }

    private String readElementText() {
        // 缓冲内纯 ASCII 叶子文本快路径：直接跳过 textBuf 拷贝与 UTF-16 重编码。
        final int asciiStart = pos;
        int p = asciiStart;
        final int lim = limit;
        final byte[] localBuf = buf;
        while (p < lim) {
            final byte b = localBuf[p];
            if (b == '<') {
                if (p + 2 < lim && localBuf[p + 1] == '/' && tryConsumeInlineEndTag(p + 2)) {
                    final int len = p - asciiStart;
                    return len == 0 ? "" : new String(localBuf, asciiStart, len, StandardCharsets.ISO_8859_1);
                }
                break;
            }
            if (b < 0 || b == '&' || b == '\r') {
                break;
            }
            p++;
        }

        int charLen = 0;
        while (true) {
            // 优先扫描纯 ASCII 文本
            while (pos < limit) {
                final byte b = buf[pos];
                if (b == '<') {
                    pos++;
                    final int next = peekByteOrEof();
                    if (next == '/') {
                        pos++;
                        skipToGt();
                        childState = STATE_END_CONSUMED;
                        return charLen == 0 ? "" : new String(textBuf, 0, charLen);
                    }
                    if (next == '!') {
                        pos++;
                        if (tryMatchCdataStart()) {
                            charLen = readCdataIntoTextBuf(charLen);
                            continue;
                        }
                        skipCommentOrDoctypeAfterBang();
                        continue;
                    }
                    if (next == '?') {
                        pos++;
                        skipProcessingInstruction();
                        continue;
                    }
                    parseStartTagIntoPeeked();
                    childState = STATE_HAS_CHILD;
                    return charLen == 0 ? "" : new String(textBuf, 0, charLen);
                }
                if (b == '&') {
                    pos++;
                    charLen = decodeEntityIntoTextBuf(charLen);
                    continue;
                }
                if (b == '\r') {
                    pos++;
                    if (peekByteOrEof() == '\n') {
                        pos++;
                    }
                    charLen = appendChar(charLen, '\n');
                    continue;
                }
                if (b >= 0) {
                    charLen = appendChar(charLen, (char) b);
                    pos++;
                } else {
                    charLen = decodeUtf8CharIntoTextBuf(charLen);
                }
            }
            if (!refill()) {
                throw new StreamException("读取节点文本时意外到达 EOF: " + curNodeName);
            }
        }
    }

    private void skipNestedElements(int openDepth) {
        while (true) {
            if (!skipToLt()) {
                throw new StreamException("跳过子节点时意外到达 EOF: " + curNodeName);
            }
            final int next = peekByteOrEof();
            if (next == '/') {
                pos++;
                skipToGt();
                if (openDepth == 0) {
                    childState = STATE_END_CONSUMED;
                    return;
                }
                openDepth--;
            } else if (next == '?') {
                pos++;
                skipProcessingInstruction();
            } else if (next == '!') {
                pos++;
                skipBangConstruct();
            } else {
                final boolean selfClosing = skipStartTagBody();
                if (!selfClosing) {
                    openDepth++;
                }
            }
        }
    }

    private void parseStartTagIntoCurrent() {
        curNodeName = readXmlName();
        curAttrCount = 0;
        while (true) {
            skipWhitespace();
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("起始标签未闭合: " + curNodeName);
            }
            if (b == '>') {
                curEmpty = false;
                childState = STATE_UNKNOWN;
                return;
            }
            if (b == '/') {
                expectByte('>');
                curEmpty = true;
                childState = STATE_END_CONSUMED;
                return;
            }
            pos--;
            final String attrName = readXmlName();
            skipWhitespace();
            expectByte('=');
            skipWhitespace();
            final String attrVal = readAttributeValue();
            if (curAttrCount == curAttrNames.length) {
                final int nextLen = curAttrNames.length * 2;
                curAttrNames = Arrays.copyOf(curAttrNames, nextLen);
                curAttrValues = Arrays.copyOf(curAttrValues, nextLen);
            }
            curAttrNames[curAttrCount] = attrName;
            curAttrValues[curAttrCount] = attrVal;
            curAttrCount++;
        }
    }

    private void parseStartTagIntoPeeked() {
        peekedNodeName = readXmlName();
        peekedAttrCount = 0;
        while (true) {
            skipWhitespace();
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("起始标签未闭合: " + peekedNodeName);
            }
            if (b == '>') {
                peekedEmpty = false;
                return;
            }
            if (b == '/') {
                expectByte('>');
                peekedEmpty = true;
                return;
            }
            pos--;
            final String attrName = readXmlName();
            skipWhitespace();
            expectByte('=');
            skipWhitespace();
            final String attrVal = readAttributeValue();
            if (peekedAttrCount == peekedAttrNames.length) {
                final int nextLen = peekedAttrNames.length * 2;
                peekedAttrNames = Arrays.copyOf(peekedAttrNames, nextLen);
                peekedAttrValues = Arrays.copyOf(peekedAttrValues, nextLen);
            }
            peekedAttrNames[peekedAttrCount] = attrName;
            peekedAttrValues[peekedAttrCount] = attrVal;
            peekedAttrCount++;
        }
    }

    private boolean skipStartTagBody() {
        while (true) {
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("跳过起始标签时遇到 EOF");
            }
            if (b == '>') {
                return false;
            }
            if (b == '/') {
                expectByte('>');
                return true;
            }
            if (b == '"' || b == '\'') {
                final int quote = b;
                while (true) {
                    final int q = readByteOrEof();
                    if (q == -1) {
                        throw new StreamException("跳过属性值时遇到 EOF");
                    }
                    if (q == quote) {
                        break;
                    }
                }
            }
        }
    }

    private String readXmlName() {
        final int start = pos;
        int p = start;
        final int lim = limit;
        int hash = 0;
        while (p < lim) {
            final byte b = buf[p];
            if (b == ' ' || b == '>' || b == '/' || b == '=' || b == '\t' || b == '\n' || b == '\r') {
                pos = p;
                return nameInterner.internDecoded(buf, start, p - start, hash);
            }
            hash = 31 * hash + (b & 0xFF);
            p++;
        }
        // 跨越缓冲边界的慢路径
        int len = lim - start;
        byte[] spill = new byte[Math.max(32, len * 2)];
        System.arraycopy(buf, start, spill, 0, len);
        pos = lim;
        while (true) {
            if (pos >= limit && !refill()) {
                break;
            }
            final byte b = buf[pos];
            if (b == ' ' || b == '>' || b == '/' || b == '=' || b == '\t' || b == '\n' || b == '\r') {
                break;
            }
            if (len == spill.length) {
                spill = Arrays.copyOf(spill, spill.length * 2);
            }
            spill[len++] = b;
            hash = 31 * hash + (b & 0xFF);
            pos++;
        }
        return nameInterner.internDecoded(spill, 0, len, hash);
    }

    private String readAttributeValue() {
        final int quote = readByteOrEof();
        if (quote != '"' && quote != '\'') {
            throw new StreamException("属性值缺少引号");
        }
        // 纯 ASCII 无转义快路径
        final int start = pos;
        int p = start;
        final int lim = limit;
        while (p < lim) {
            final byte b = buf[p];
            if (b == quote) {
                final int len = p - start;
                pos = p + 1;
                return len == 0 ? "" : new String(buf, start, len, StandardCharsets.ISO_8859_1);
            }
            if (b < 0 || b == '&' || b == '\r' || b == '\n' || b == '\t') {
                break;
            }
            p++;
        }
        int charLen = 0;
        for (int i = start; i < p; i++) {
            charLen = appendChar(charLen, (char) buf[i]);
        }
        pos = p;
        while (true) {
            if (pos >= limit && !refill()) {
                throw new StreamException("属性值未闭合");
            }
            final byte b = buf[pos];
            if (b == quote) {
                pos++;
                return charLen == 0 ? "" : new String(textBuf, 0, charLen);
            }
            if (b == '&') {
                pos++;
                charLen = decodeEntityIntoTextBuf(charLen);
            } else if (b == '\r') {
                pos++;
                if (peekByteOrEof() == '\n') {
                    pos++;
                }
                charLen = appendChar(charLen, ' ');
            } else if (b == '\n' || b == '\t') {
                pos++;
                charLen = appendChar(charLen, ' ');
            } else if (b >= 0) {
                pos++;
                charLen = appendChar(charLen, (char) b);
            } else {
                charLen = decodeUtf8CharIntoTextBuf(charLen);
            }
        }
    }

    private int decodeEntityIntoTextBuf(int charLen) {
        final int first = readByteOrEof();
        if (first == -1) {
            throw new StreamException("XML 实体引用提前结束");
        }
        if (first == '#') {
            int cp = 0;
            final int next = readByteOrEof();
            if (next == 'x' || next == 'X') {
                int digits = 0;
                while (true) {
                    final int b = readByteOrEof();
                    if (b == ';') {
                        break;
                    }
                    final int d;
                    if (b >= '0' && b <= '9') {
                        d = b - '0';
                    } else if (b >= 'a' && b <= 'f') {
                        d = b - 'a' + 10;
                    } else if (b >= 'A' && b <= 'F') {
                        d = b - 'A' + 10;
                    } else {
                        throw new StreamException("非法十六进制字符引用");
                    }
                    cp = (cp << 4) | d;
                    digits++;
                    if (cp > 0x10FFFF) {
                        throw new StreamException("字符引用码点超出 Unicode 范围");
                    }
                }
                if (digits == 0) {
                    throw new StreamException("空的十六进制字符引用");
                }
            } else {
                if (next < '0' || next > '9') {
                    throw new StreamException("非法十进制字符引用");
                }
                cp = next - '0';
                while (true) {
                    final int b = readByteOrEof();
                    if (b == ';') {
                        break;
                    }
                    if (b < '0' || b > '9') {
                        throw new StreamException("非法十进制字符引用");
                    }
                    cp = cp * 10 + (b - '0');
                    if (cp > 0x10FFFF) {
                        throw new StreamException("字符引用码点超出 Unicode 范围");
                    }
                }
            }
            if ((cp >= 0xD800 && cp <= 0xDFFF) || cp > 0x10FFFF) {
                throw new StreamException("非法 Unicode 标量字符引用: 0x" + Integer.toHexString(cp));
            }
            if (cp <= 0xFFFF) {
                return appendChar(charLen, (char) cp);
            }
            charLen = appendChar(charLen, Character.highSurrogate(cp));
            return appendChar(charLen, Character.lowSurrogate(cp));
        }

        // 命名实体：amp / lt / gt / quot / apos
        final int b1 = readByteOrEof();
        final int b2 = readByteOrEof();
        if (first == 'l' && b1 == 't' && b2 == ';') {
            return appendChar(charLen, '<');
        }
        if (first == 'g' && b1 == 't' && b2 == ';') {
            return appendChar(charLen, '>');
        }
        final int b3 = readByteOrEof();
        if (first == 'a' && b1 == 'm' && b2 == 'p' && b3 == ';') {
            return appendChar(charLen, '&');
        }
        final int b4 = readByteOrEof();
        if (first == 'q' && b1 == 'u' && b2 == 'o' && b3 == 't' && b4 == ';') {
            return appendChar(charLen, '"');
        }
        if (first == 'a' && b1 == 'p' && b2 == 'o' && b3 == 's' && b4 == ';') {
            return appendChar(charLen, '\'');
        }
        throw new StreamException("不支持的 XML 命名实体");
    }

    private int decodeUtf8CharIntoTextBuf(int charLen) {
        final int b0 = readByteOrEof() & 0xFF;
        if ((b0 & 0xE0) == 0xC0) {
            final int b1 = readUtf8Continuation();
            final int cp = ((b0 & 0x1F) << 6) | b1;
            if (cp < 0x80) {
                throw new StreamException("非法 UTF-8 过长编码");
            }
            return appendChar(charLen, (char) cp);
        }
        if ((b0 & 0xF0) == 0xE0) {
            final int b1 = readUtf8Continuation();
            final int b2 = readUtf8Continuation();
            final int cp = ((b0 & 0x0F) << 12) | (b1 << 6) | b2;
            if (cp < 0x800 || (cp >= 0xD800 && cp <= 0xDFFF)) {
                throw new StreamException("非法三字节 UTF-8 编码");
            }
            return appendChar(charLen, (char) cp);
        }
        if ((b0 & 0xF8) == 0xF0) {
            final int b1 = readUtf8Continuation();
            final int b2 = readUtf8Continuation();
            final int b3 = readUtf8Continuation();
            final int cp = ((b0 & 0x07) << 18) | (b1 << 12) | (b2 << 6) | b3;
            if (cp < 0x10000 || cp > 0x10FFFF) {
                throw new StreamException("非法四字节 UTF-8 码点: 0x" + Integer.toHexString(cp));
            }
            charLen = appendChar(charLen, Character.highSurrogate(cp));
            return appendChar(charLen, Character.lowSurrogate(cp));
        }
        throw new StreamException("非法 UTF-8 首字节: 0x" + Integer.toHexString(b0));
    }

    private int readUtf8Continuation() {
        final int b = readRequiredByte();
        if ((b & 0xC0) != 0x80) {
            throw new StreamException("非法 UTF-8 续字节: 0x" + Integer.toHexString(b));
        }
        return b & 0x3F;
    }

    private int readCdataIntoTextBuf(int charLen) {
        while (true) {
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("CDATA 区块未闭合");
            }
            if (b == ']') {
                if (peekByteOrEof() == ']') {
                    pos++;
                    while (peekByteOrEof() == ']') {
                        pos++;
                        charLen = appendChar(charLen, ']');
                    }
                    if (peekByteOrEof() == '>') {
                        pos++;
                        return charLen;
                    }
                    charLen = appendChar(charLen, ']');
                    charLen = appendChar(charLen, ']');
                    continue;
                }
                charLen = appendChar(charLen, ']');
            } else if (b == '\r') {
                if (peekByteOrEof() == '\n') {
                    pos++;
                }
                charLen = appendChar(charLen, '\n');
            } else if ((b & 0x80) == 0) {
                charLen = appendChar(charLen, (char) b);
            } else {
                pos--;
                charLen = decodeUtf8CharIntoTextBuf(charLen);
            }
        }
    }

    private boolean tryMatchCdataStart() {
        if (ensureAvailable(7)
                && buf[pos] == '[' && buf[pos + 1] == 'C' && buf[pos + 2] == 'D'
                && buf[pos + 3] == 'A' && buf[pos + 4] == 'T' && buf[pos + 5] == 'A'
                && buf[pos + 6] == '[') {
            pos += 7;
            return true;
        }
        return false;
    }

    private void skipBangConstruct() {
        if (tryMatchCdataStart()) {
            skipCdataEnd();
            return;
        }
        skipCommentOrDoctypeAfterBang();
    }

    private void skipCommentOrDoctypeAfterBang() {
        final int b0 = readByteOrEof();
        if (b0 == '-' && readByteOrEof() == '-') {
            while (true) {
                final int b = readByteOrEof();
                if (b == -1) {
                    throw new StreamException("XML 注释未闭合");
                }
                if (b == '-' && peekByteOrEof() == '-') {
                    pos++;
                    if (peekByteOrEof() == '>') {
                        pos++;
                        return;
                    }
                }
            }
        }
        // DOCTYPE 或其他声明（处理内部 [...] 子集）
        int bracketDepth = 0;
        while (true) {
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("XML 声明未闭合");
            }
            if (b == '[') {
                bracketDepth++;
            } else if (b == ']' && bracketDepth > 0) {
                bracketDepth--;
            } else if (b == '>' && bracketDepth == 0) {
                return;
            }
        }
    }

    private void skipCdataEnd() {
        while (true) {
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("CDATA 未闭合");
            }
            if (b == ']' && peekByteOrEof() == ']') {
                pos++;
                while (peekByteOrEof() == ']') {
                    pos++;
                }
                if (peekByteOrEof() == '>') {
                    pos++;
                    return;
                }
            }
        }
    }

    private void skipProcessingInstruction() {
        while (true) {
            final int b = readByteOrEof();
            if (b == -1) {
                throw new StreamException("XML 处理指令未闭合");
            }
            if (b == '?' && peekByteOrEof() == '>') {
                pos++;
                return;
            }
        }
    }

    private boolean skipToLt() {
        while (true) {
            int p = pos;
            final int lim = limit;
            final byte[] localBuf = buf;
            while (p < lim) {
                if (localBuf[p] == '<') {
                    pos = p + 1;
                    return true;
                }
                p++;
            }
            pos = lim;
            if (!refill()) {
                return false;
            }
        }
    }

    private void skipToGt() {
        while (true) {
            int p = pos;
            final int lim = limit;
            final byte[] localBuf = buf;
            while (p < lim) {
                if (localBuf[p] == '>') {
                    pos = p + 1;
                    return;
                }
                p++;
            }
            pos = lim;
            if (!refill()) {
                throw new StreamException("XML 结束标签未闭合");
            }
        }
    }

    private void skipWhitespace() {
        while (true) {
            while (pos < limit) {
                final byte b = buf[pos];
                if (b != ' ' && b != '\n' && b != '\r' && b != '\t') {
                    return;
                }
                pos++;
            }
            if (!refill()) {
                return;
            }
        }
    }

    private int appendChar(final int charLen, final char c) {
        if (charLen == textBuf.length) {
            textBuf = Arrays.copyOf(textBuf, textBuf.length * 2);
        }
        textBuf[charLen] = c;
        return charLen + 1;
    }

    private void expectByte(final int expected) {
        final int actual = readByteOrEof();
        if (actual != expected) {
            throw new StreamException("期望字符 '" + (char) expected + "'，实际为: "
                    + (actual == -1 ? "EOF" : String.valueOf((char) actual)));
        }
    }

    private int readRequiredByte() {
        final int b = readByteOrEof();
        if (b == -1) {
            throw new StreamException("UTF-8 序列被提前截断");
        }
        return b;
    }

    private int readByteOrEof() {
        if (pos < limit) {
            return buf[pos++] & 0xFF;
        }
        if (!refill()) {
            return -1;
        }
        return buf[pos++] & 0xFF;
    }

    private int peekByteOrEof() {
        if (pos < limit) {
            return buf[pos] & 0xFF;
        }
        if (!refill()) {
            return -1;
        }
        return buf[pos] & 0xFF;
    }

    private boolean ensureAvailable(final int needed) {
        if (limit - pos >= needed) {
            return true;
        }
        if (eof) {
            return false;
        }
        final int remaining = limit - pos;
        if (remaining > 0 && pos > 0) {
            System.arraycopy(buf, pos, buf, 0, remaining);
        }
        pos = 0;
        limit = remaining;
        while (limit < needed) {
            final int n;
            try {
                n = input.read(buf, limit, buf.length - limit);
            } catch (final IOException e) {
                throw new StreamException("读取 XML 输入流失败", e);
            }
            if (n < 0) {
                eof = true;
                return false;
            }
            limit += n;
        }
        return true;
    }

    private boolean refill() {
        if (eof) {
            return false;
        }
        pos = 0;
        limit = 0;
        try {
            while (true) {
                final int n = input.read(buf, 0, buf.length);
                if (n < 0) {
                    eof = true;
                    return false;
                }
                if (n > 0) {
                    limit = n;
                    return true;
                }
            }
        } catch (final IOException e) {
            throw new StreamException("读取 XML 输入流失败", e);
        }
    }

    private static final class XmlNameInterner {
        private static final int INITIAL_CAPACITY = 1024;
        private byte[][] rawKeys = new byte[INITIAL_CAPACITY][];
        private int[] hashes = new int[INITIAL_CAPACITY];
        private String[] decodedValues = new String[INITIAL_CAPACITY];
        private int mask = INITIAL_CAPACITY - 1;
        private int size;

        String internDecoded(final byte[] data, final int off, final int len, final int hash) {
            int slot = mix(hash) & mask;
            while (true) {
                final byte[] existing = rawKeys[slot];
                if (existing == null) {
                    break;
                }
                if (hashes[slot] == hash && existing.length == len
                        && Arrays.equals(existing, 0, len, data, off, off + len)) {
                    return decodedValues[slot];
                }
                slot = (slot + 1) & mask;
            }
            final byte[] copy = Arrays.copyOfRange(data, off, off + len);
            final String raw = new String(copy, StandardCharsets.UTF_8);
            final String decoded;
            synchronized (DEFAULT_NAME_CODER) {
                decoded = DEFAULT_NAME_CODER.decodeNode(raw);
            }
            // intern 常用系统属性/标签名便于 == 快速比较。
            final String result = decoded.length() <= 16 ? decoded.intern() : decoded;
            rawKeys[slot] = copy;
            hashes[slot] = hash;
            decodedValues[slot] = result;
            if (++size * 2 >= rawKeys.length) {
                rehash();
            }
            return result;
        }

        private void rehash() {
            final int nextCap = rawKeys.length * 2;
            final int nextMask = nextCap - 1;
            final byte[][] nextKeys = new byte[nextCap][];
            final int[] nextHashes = new int[nextCap];
            final String[] nextValues = new String[nextCap];
            for (int i = 0; i < rawKeys.length; i++) {
                final byte[] k = rawKeys[i];
                if (k == null) {
                    continue;
                }
                int slot = mix(hashes[i]) & nextMask;
                while (nextKeys[slot] != null) {
                    slot = (slot + 1) & nextMask;
                }
                nextKeys[slot] = k;
                nextHashes[slot] = hashes[i];
                nextValues[slot] = decodedValues[i];
            }
            rawKeys = nextKeys;
            hashes = nextHashes;
            decodedValues = nextValues;
            mask = nextMask;
        }

        private static int mix(int h) {
            h ^= (h >>> 16);
            return h * 0x85ebca6b;
        }
    }
}
