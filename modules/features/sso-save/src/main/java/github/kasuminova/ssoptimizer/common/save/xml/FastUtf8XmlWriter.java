package github.kasuminova.ssoptimizer.common.save.xml;

import com.thoughtworks.xstream.io.ExtendedHierarchicalStreamWriter;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.io.StreamException;
import github.kasuminova.ssoptimizer.common.save.SaveProgressOverlayCoordinator;
import github.kasuminova.ssoptimizer.common.save.xstream.NodeIdAwareWriter;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamReferenceIdHelper;
import github.kasuminova.ssoptimizer.common.save.xstream.XmlUtf8NameCache;
import org.apache.log4j.Logger;
import org.jctools.queues.SpscArrayQueue;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/**
 * 直接向 UTF-8 字节块编码 XML 并经 SPSC 队列交由后台写线程刷入底层流的写入器。
 * 遵循 StAX 语义：{@link #close()} 仅刷新并回收后台线程，不关闭底层 {@link OutputStream}。
 */
public final class FastUtf8XmlWriter implements ExtendedHierarchicalStreamWriter, NodeIdAwareWriter {

    private static final Logger LOGGER = Logger.getLogger(FastUtf8XmlWriter.class);

    private static final int DEFAULT_CHUNK_SIZE     = 65_536;
    private static final int DEFAULT_QUEUE_CAPACITY = 32;
    private static final int INITIAL_STACK_DEPTH    = 32;

    private static final byte OP_DATA   = 0;
    private static final byte OP_FLUSH  = 1;
    private static final byte OP_FINISH = 2;

    private static final byte[] EMPTY_BYTES     = new byte[0];
    private static final byte[] XML_DECLARATION = "<?xml version=\"1.0\" ?>".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ESC_AMP         = "&amp;".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ESC_LT          = "&lt;".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ESC_GT          = "&gt;".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ESC_QUOT        = "&quot;".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ESC_CR          = "&#xd;".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ESC_LF          = "&#xa;".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ESC_TAB         = "&#x9;".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] TRUE_BYTES      = "true".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] FALSE_BYTES     = "false".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MIN_INT_BYTES   = "-2147483648".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MIN_LONG_BYTES  = "-9223372036854775808".getBytes(StandardCharsets.US_ASCII);

    private final OutputStream outputStream;
    private final int          chunkSize;
    private final Thread       workerThread;

    private final SpscArrayQueue<ByteChunk> freeQueue;
    private final SpscArrayQueue<ByteChunk> readyQueue;

    private volatile boolean running = true;
    private volatile boolean closed;

    private volatile @Nullable Throwable failure;

    private volatile long completedBarrierSequence;

    private @Nullable ByteChunk currentChunk;

    private byte[] buf = EMPTY_BYTES;
    private int    pos;

    private XmlUtf8NameCache.@Nullable EncodedXmlName[] tagStack = new XmlUtf8NameCache.@Nullable EncodedXmlName[INITIAL_STACK_DEPTH];

    private int[]   nodeIdStack         = new int[INITIAL_STACK_DEPTH];
    private int     depth;
    private int     nextNodeId;
    private boolean startTagOpen;
    private boolean documentEnded;
    private long    nextBarrierSequence = 1L;
    private int     pumpOpCounter;

    public FastUtf8XmlWriter(final OutputStream outputStream) {
        this(outputStream, DEFAULT_CHUNK_SIZE, DEFAULT_QUEUE_CAPACITY, true);
    }

    public FastUtf8XmlWriter(final OutputStream outputStream,
                             final int chunkSize,
                             final int queueCapacity,
                             final boolean writeXmlDeclaration) {
        this.outputStream = outputStream;
        this.chunkSize = Math.max(4096, chunkSize);
        final int powerOfTwoCapacity = roundUpPowerOfTwo(Math.max(4, queueCapacity));
        this.freeQueue = new SpscArrayQueue<>(powerOfTwoCapacity);
        this.readyQueue = new SpscArrayQueue<>(powerOfTwoCapacity);
        for (int i = 0; i < powerOfTwoCapacity; i++) {
            this.freeQueue.offer(new ByteChunk(this.chunkSize));
        }
        this.workerThread = Thread.ofPlatform()
                .daemon(true)
                .name("ssoptimizer-xml-writer")
                .start(this::runLoop);

        acquireChunk();
        if (writeXmlDeclaration) {
            writeRawBytes(XML_DECLARATION);
        }
    }

    @Override
    public void startNode(final String name) {
        startEncodedNode(XmlUtf8NameCache.encode(name));
    }

    @Override
    public void startNode(final String name, final @Nullable Class clazz) {
        startEncodedNode(XmlUtf8NameCache.encode(name));
    }

    public void startEncodedNode(final XmlUtf8NameCache.EncodedXmlName encodedName) {
        if ((++pumpOpCounter & 0x3FF) == 0) {
            SaveProgressOverlayCoordinator.hintMainThreadPump();
        }
        if (startTagOpen) {
            writeByte((byte) '>');
        }
        if (depth == tagStack.length) {
            final int nextCapacity = tagStack.length * 2;
            tagStack = Arrays.copyOf(tagStack, nextCapacity);
            nodeIdStack = Arrays.copyOf(nodeIdStack, nextCapacity);
        }
        tagStack[depth] = encodedName;
        nodeIdStack[depth] = ++nextNodeId;
        depth++;

        final byte[] nameBytes = encodedName.nameBytes;
        ensureCapacity(1 + nameBytes.length);
        buf[pos++] = '<';
        System.arraycopy(nameBytes, 0, buf, pos, nameBytes.length);
        pos += nameBytes.length;
        startTagOpen = true;
    }

    @Override
    public void addAttribute(final String name, final @Nullable String value) {
        addEncodedAttribute(XmlUtf8NameCache.encodeAttrPrefix(name), value);
    }

    public void addEncodedAttribute(final byte[] attrPrefixBytes, final @Nullable String value) {
        writeRawBytes(attrPrefixBytes);
        if (value != null && !value.isEmpty()) {
            writeEscapedUtf8(value, true);
        }
        writeByte((byte) '"');
    }

    public void addEncodedIdAttribute(final byte[] attrPrefixBytes, final int referenceId) {
        ensureCapacity(attrPrefixBytes.length + 8);
        System.arraycopy(attrPrefixBytes, 0, buf, pos, attrPrefixBytes.length);
        pos += attrPrefixBytes.length;
        pos += XStreamReferenceIdHelper.writeCompactAscii(referenceId, buf, pos);
        buf[pos++] = '"';
    }

    public void addEncodedIntAttribute(final byte[] attrPrefixBytes, final int value) {
        ensureCapacity(attrPrefixBytes.length + 12);
        System.arraycopy(attrPrefixBytes, 0, buf, pos, attrPrefixBytes.length);
        pos += attrPrefixBytes.length;
        writeIntAsciiUnchecked(value);
        buf[pos++] = '"';
    }

    public void addEncodedLongAttribute(final byte[] attrPrefixBytes, final long value) {
        ensureCapacity(attrPrefixBytes.length + 21);
        System.arraycopy(attrPrefixBytes, 0, buf, pos, attrPrefixBytes.length);
        pos += attrPrefixBytes.length;
        writeLongAsciiUnchecked(value);
        buf[pos++] = '"';
    }

    public void addEncodedBooleanAttribute(final byte[] attrPrefixBytes, final boolean value) {
        final byte[] lit = value ? TRUE_BYTES : FALSE_BYTES;
        ensureCapacity(attrPrefixBytes.length + lit.length + 1);
        System.arraycopy(attrPrefixBytes, 0, buf, pos, attrPrefixBytes.length);
        pos += attrPrefixBytes.length;
        System.arraycopy(lit, 0, buf, pos, lit.length);
        pos += lit.length;
        buf[pos++] = '"';
    }

    public void addEncodedFloatAttribute(final byte[] attrPrefixBytes, final float value) {
        writeRawBytes(attrPrefixBytes);
        writeSafeAsciiString(Float.toString(value));
        writeByte((byte) '"');
    }

    public void addEncodedDoubleAttribute(final byte[] attrPrefixBytes, final double value) {
        writeRawBytes(attrPrefixBytes);
        writeSafeAsciiString(Double.toString(value));
        writeByte((byte) '"');
    }

    public void writeEncodedLeafInt(final XmlUtf8NameCache.EncodedXmlName name, final int value) {
        closePendingStartTag();
        final byte[] open = name.openTagBytes;
        final byte[] close = name.closeTagBytes;
        ensureCapacity(open.length + 11 + close.length);
        System.arraycopy(open, 0, buf, pos, open.length);
        pos += open.length;
        writeIntAsciiUnchecked(value);
        System.arraycopy(close, 0, buf, pos, close.length);
        pos += close.length;
    }

    public void writeEncodedLeafLong(final XmlUtf8NameCache.EncodedXmlName name, final long value) {
        closePendingStartTag();
        final byte[] open = name.openTagBytes;
        final byte[] close = name.closeTagBytes;
        ensureCapacity(open.length + 20 + close.length);
        System.arraycopy(open, 0, buf, pos, open.length);
        pos += open.length;
        writeLongAsciiUnchecked(value);
        System.arraycopy(close, 0, buf, pos, close.length);
        pos += close.length;
    }

    public void writeEncodedLeafBoolean(final XmlUtf8NameCache.EncodedXmlName name, final boolean value) {
        closePendingStartTag();
        final byte[] open = name.openTagBytes;
        final byte[] lit = value ? TRUE_BYTES : FALSE_BYTES;
        final byte[] close = name.closeTagBytes;
        ensureCapacity(open.length + lit.length + close.length);
        System.arraycopy(open, 0, buf, pos, open.length);
        pos += open.length;
        System.arraycopy(lit, 0, buf, pos, lit.length);
        pos += lit.length;
        System.arraycopy(close, 0, buf, pos, close.length);
        pos += close.length;
    }

    public void writeEncodedLeafFloat(final XmlUtf8NameCache.EncodedXmlName name, final float value) {
        closePendingStartTag();
        writeRawBytes(name.openTagBytes);
        writeSafeAsciiString(Float.toString(value));
        writeRawBytes(name.closeTagBytes);
    }

    public void writeEncodedLeafDouble(final XmlUtf8NameCache.EncodedXmlName name, final double value) {
        closePendingStartTag();
        writeRawBytes(name.openTagBytes);
        writeSafeAsciiString(Double.toString(value));
        writeRawBytes(name.closeTagBytes);
    }

    public void writeEncodedLeafString(final XmlUtf8NameCache.EncodedXmlName name, final String value) {
        closePendingStartTag();
        writeRawBytes(name.openTagBytes);
        writeEscapedUtf8(value, false);
        writeRawBytes(name.closeTagBytes);
    }

    @Override
    public void setValue(final @Nullable String text) {
        closePendingStartTag();
        if (text != null && !text.isEmpty()) {
            writeEscapedUtf8(text, false);
        }
    }

    @Override
    public void endNode() {
        depth--;
        final XmlUtf8NameCache.EncodedXmlName encodedName = tagStack[depth];
        tagStack[depth] = null;
        if (startTagOpen) {
            ensureCapacity(2);
            buf[pos++] = '/';
            buf[pos++] = '>';
            startTagOpen = false;
        } else {
            if (encodedName == null) {
                throw new StreamException("XML 标签栈状态异常，缺少待闭合节点名");
            }
            writeRawBytes(encodedName.closeTagBytes);
        }
        if (depth == 0) {
            documentEnded = true;
        }
    }

    @Override
    public int ssoptimizer$currentNodeId() {
        return depth == 0 ? 0 : nodeIdStack[depth - 1];
    }

    @Override
    public void flush() {
        if (closed) {
            checkFailure();
            return;
        }
        finishOrFlush(documentEnded ? OP_FINISH : OP_FLUSH);
    }

    @Override
    public void close() {
        if (closed) {
            checkFailure();
            return;
        }
        finishOrFlush(OP_FINISH);
    }

    @Override
    public HierarchicalStreamWriter underlyingWriter() {
        return this;
    }

    private void closePendingStartTag() {
        if (startTagOpen) {
            writeByte((byte) '>');
            startTagOpen = false;
        }
    }

    private void writeByte(final byte b) {
        if (pos == buf.length) {
            rotateChunk();
        }
        buf[pos++] = b;
    }

    private void writeRawBytes(final byte[] bytes) {
        final int len = bytes.length;
        if (pos + len <= buf.length) {
            System.arraycopy(bytes, 0, buf, pos, len);
            pos += len;
            return;
        }
        if (len <= chunkSize) {
            rotateChunk();
            System.arraycopy(bytes, 0, buf, pos, len);
            pos += len;
            return;
        }
        int offset = 0;
        while (offset < len) {
            if (pos == buf.length) {
                rotateChunk();
            }
            final int copy = Math.min(len - offset, buf.length - pos);
            System.arraycopy(bytes, offset, buf, pos, copy);
            pos += copy;
            offset += copy;
        }
    }

    private void writeSafeAsciiString(final String s) {
        final int len = s.length();
        ensureCapacity(len);
        for (int i = 0; i < len; i++) {
            buf[pos++] = (byte) s.charAt(i);
        }
    }

    private void writeEscapedUtf8(final String text, final boolean attribute) {
        final int len = text.length();
        int i = 0;
        while (i < len) {
            final char c = text.charAt(i);
            if (c < 0x80) {
                if (c >= 0x20 && c != '&' && c != '<' && c != '>' && (!attribute || c != '"')) {
                    int remaining = buf.length - pos;
                    if (remaining == 0) {
                        rotateChunk();
                        remaining = buf.length - pos;
                    }
                    final int limit = Math.min(len, i + remaining);
                    int p = pos;
                    final byte[] localBuf = buf;
                    while (i < limit) {
                        final char ch = text.charAt(i);
                        if (ch >= 0x80 || ch < 0x20 || ch == '&' || ch == '<' || ch == '>'
                                || (attribute && ch == '"')) {
                            break;
                        }
                        localBuf[p++] = (byte) ch;
                        i++;
                    }
                    pos = p;
                    continue;
                }
                switch (c) {
                    case '&' -> writeRawBytes(ESC_AMP);
                    case '<' -> writeRawBytes(ESC_LT);
                    case '>' -> writeRawBytes(ESC_GT);
                    case '"' -> writeRawBytes(ESC_QUOT);
                    case '\r' -> writeRawBytes(ESC_CR);
                    case '\n' -> {
                        if (attribute) {
                            writeRawBytes(ESC_LF);
                        } else {
                            writeByte((byte) '\n');
                        }
                    }
                    case '\t' -> {
                        if (attribute) {
                            writeRawBytes(ESC_TAB);
                        } else {
                            writeByte((byte) '\t');
                        }
                    }
                    default -> writeByte((byte) c);
                }
                i++;
            } else if (c < 0x800) {
                ensureCapacity(2);
                buf[pos++] = (byte) (0xC0 | (c >> 6));
                buf[pos++] = (byte) (0x80 | (c & 0x3F));
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1))) {
                final int cp = Character.toCodePoint(c, text.charAt(i + 1));
                ensureCapacity(4);
                buf[pos++] = (byte) (0xF0 | (cp >> 18));
                buf[pos++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                buf[pos++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                buf[pos++] = (byte) (0x80 | (cp & 0x3F));
                i += 2;
            } else if (Character.isSurrogate(c)) {
                writeByte((byte) '?');
                i++;
            } else {
                ensureCapacity(3);
                buf[pos++] = (byte) (0xE0 | (c >> 12));
                buf[pos++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                buf[pos++] = (byte) (0x80 | (c & 0x3F));
                i++;
            }
        }
    }

    private void writeIntAsciiUnchecked(final int value) {
        if (value == Integer.MIN_VALUE) {
            System.arraycopy(MIN_INT_BYTES, 0, buf, pos, MIN_INT_BYTES.length);
            pos += MIN_INT_BYTES.length;
            return;
        }
        int v = value;
        if (v < 0) {
            buf[pos++] = '-';
            v = -v;
        }
        if (v < 10) {
            buf[pos++] = (byte) ('0' + v);
            return;
        }
        final int start = pos;
        while (v != 0) {
            final int q = v / 10;
            buf[pos++] = (byte) ('0' + (v - q * 10));
            v = q;
        }
        reverseBytes(buf, start, pos - 1);
    }

    private void writeLongAsciiUnchecked(final long value) {
        if (value == Long.MIN_VALUE) {
            System.arraycopy(MIN_LONG_BYTES, 0, buf, pos, MIN_LONG_BYTES.length);
            pos += MIN_LONG_BYTES.length;
            return;
        }
        long v = value;
        if (v < 0L) {
            buf[pos++] = '-';
            v = -v;
        }
        if (v < 10L) {
            buf[pos++] = (byte) ('0' + (int) v);
            return;
        }
        final int start = pos;
        while (v != 0L) {
            final long q = v / 10L;
            buf[pos++] = (byte) ('0' + (int) (v - q * 10L));
            v = q;
        }
        reverseBytes(buf, start, pos - 1);
    }

    private static void reverseBytes(final byte[] array, int left, int right) {
        while (left < right) {
            final byte tmp = array[left];
            array[left] = array[right];
            array[right] = tmp;
            left++;
            right--;
        }
    }

    private void ensureCapacity(final int needed) {
        if (pos + needed > buf.length) {
            rotateChunk();
        }
    }

    private void rotateChunk() {
        checkFailure();
        final ByteChunk chunk = currentChunk;
        if (chunk != null && pos > 0) {
            chunk.length = pos;
            chunk.controlOp = OP_DATA;
            submitChunk(chunk);
            currentChunk = null;
            buf = EMPTY_BYTES;
            pos = 0;
        }
        acquireChunk();
    }

    private ByteChunk acquireChunk() {
        int waitCount = 0;
        while (true) {
            final ByteChunk chunk = freeQueue.relaxedPoll();
            if (chunk != null) {
                chunk.length = 0;
                chunk.controlOp = OP_DATA;
                chunk.barrierSequence = 0L;
                currentChunk = chunk;
                buf = chunk.buf;
                pos = 0;
                return chunk;
            }
            checkFailure();
            if (!workerThread.isAlive()) {
                throw new StreamException("后台 UTF-8 XML 写线程已终止");
            }
            if ((++waitCount & 0x3FF) == 0) {
                SaveProgressOverlayCoordinator.maybePumpFrame();
            }
            pauseWhileIdle(waitCount);
        }
    }

    private void submitChunk(final ByteChunk chunk) {
        int waitCount = 0;
        while (!readyQueue.offer(chunk)) {
            checkFailure();
            if (!workerThread.isAlive()) {
                throw new StreamException("后台 UTF-8 XML 写线程已终止");
            }
            if ((++waitCount & 0x3FF) == 0) {
                SaveProgressOverlayCoordinator.maybePumpFrame();
            }
            pauseWhileIdle(waitCount);
        }
    }

    private void finishOrFlush(final byte controlOp) {
        checkFailure();
        final long sequence = nextBarrierSequence++;
        ByteChunk chunk = currentChunk;
        if (chunk == null) {
            chunk = acquireChunk();
        }
        chunk.length = pos;
        chunk.controlOp = controlOp;
        chunk.barrierSequence = sequence;
        submitChunk(chunk);
        currentChunk = null;
        buf = EMPTY_BYTES;
        pos = 0;

        int waitCount = 0;
        while (completedBarrierSequence < sequence && failure == null) {
            if (!workerThread.isAlive()) {
                break;
            }
            if ((++waitCount & 0x3FF) == 0) {
                SaveProgressOverlayCoordinator.maybePumpFrame();
            }
            pauseWhileIdle(waitCount);
        }
        checkFailure();
        if (completedBarrierSequence < sequence) {
            throw new StreamException("后台 UTF-8 XML 写线程已提前终止，未能完成写入屏障");
        }

        if (controlOp == OP_FINISH) {
            closed = true;
            try {
                workerThread.join();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new StreamException("等待 UTF-8 XML 写线程结束被中断", e);
            }
        } else {
            acquireChunk();
        }
    }

    private void checkFailure() {
        final Throwable err = failure;
        if (err == null) {
            return;
        }
        if (err instanceof StreamException se) {
            throw se;
        }
        throw new StreamException("后台 UTF-8 XML 写出失败", err);
    }

    private void runLoop() {
        int idleCount = 0;
        while (running) {
            final ByteChunk chunk = readyQueue.relaxedPoll();
            if (chunk == null) {
                pauseWhileIdle(++idleCount);
                continue;
            }
            idleCount = 0;
            try {
                if (chunk.length > 0) {
                    outputStream.write(chunk.buf, 0, chunk.length);
                }
                final byte op = chunk.controlOp;
                if (op == OP_FLUSH) {
                    outputStream.flush();
                    completedBarrierSequence = chunk.barrierSequence;
                } else if (op == OP_FINISH) {
                    outputStream.flush();
                    completedBarrierSequence = chunk.barrierSequence;
                    running = false;
                }
            } catch (final IOException | RuntimeException e) {
                LOGGER.error("[SSOptimizer] 后台 UTF-8 XML 写出失败", e);
                failure = e;
                completedBarrierSequence = Long.MAX_VALUE;
                running = false;
            } catch (final Error e) {
                LOGGER.error("[SSOptimizer] 后台 UTF-8 XML 写出发生错误", e);
                failure = e;
                completedBarrierSequence = Long.MAX_VALUE;
                running = false;
                throw e;
            } finally {
                chunk.length = 0;
                chunk.controlOp = OP_DATA;
                chunk.barrierSequence = 0L;
                int recycleWait = 0;
                while (!freeQueue.offer(chunk)) {
                    pauseWhileIdle(++recycleWait);
                }
            }
        }
    }

    private static void pauseWhileIdle(final int waitCount) {
        if (waitCount < 64) {
            Thread.onSpinWait();
            return;
        }
        final int shift = Math.min(10, waitCount - 64);
        LockSupport.parkNanos(Math.min(1_000_000L, 1_000L << shift));
    }

    private static int roundUpPowerOfTwo(final int value) {
        int rounded = 1;
        while (rounded < value) {
            rounded <<= 1;
        }
        return rounded;
    }

    private static final class ByteChunk {

        final byte[] buf;
        int          length;
        byte         controlOp;
        long         barrierSequence;

        ByteChunk(final int capacity) {
            this.buf = new byte[capacity];
        }

    }

}
