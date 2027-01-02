package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.io.xml.XmlFriendlyNameCoder;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 缓存经默认 XmlFriendlyNameCoder 转义后的 UTF-8 节点与属性字节序列。
 */
public final class XmlUtf8NameCache {

    private static final XmlFriendlyNameCoder DEFAULT_NAME_CODER = new XmlFriendlyNameCoder();

    private static final ConcurrentHashMap<String, EncodedXmlName> CACHE = new ConcurrentHashMap<>(512);

    private XmlUtf8NameCache() {
    }

    public static EncodedXmlName encode(final String rawName) {
        final EncodedXmlName cached = CACHE.get(rawName);
        if (cached != null) {
            return cached;
        }
        final EncodedXmlName created = buildEncodedName(rawName);
        final EncodedXmlName previous = CACHE.putIfAbsent(rawName, created);
        return previous != null ? previous : created;
    }

    public static byte[] encodeAttrPrefix(final String rawAttrName) {
        return encode(rawAttrName).attrPrefixBytes;
    }

    private static EncodedXmlName buildEncodedName(final String rawName) {
        final String encoded;
        synchronized (DEFAULT_NAME_CODER) {
            encoded = DEFAULT_NAME_CODER.encodeNode(rawName);
        }
        final byte[] nameBytes = encoded.getBytes(StandardCharsets.UTF_8);
        final byte[] openTagBytes = new byte[nameBytes.length + 2];
        openTagBytes[0] = '<';
        System.arraycopy(nameBytes, 0, openTagBytes, 1, nameBytes.length);
        openTagBytes[nameBytes.length + 1] = '>';

        final byte[] closeTagBytes = new byte[nameBytes.length + 3];
        closeTagBytes[0] = '<';
        closeTagBytes[1] = '/';
        System.arraycopy(nameBytes, 0, closeTagBytes, 2, nameBytes.length);
        closeTagBytes[nameBytes.length + 2] = '>';

        final byte[] attrPrefixBytes = new byte[nameBytes.length + 3];
        attrPrefixBytes[0] = ' ';
        System.arraycopy(nameBytes, 0, attrPrefixBytes, 1, nameBytes.length);
        attrPrefixBytes[nameBytes.length + 1] = '=';
        attrPrefixBytes[nameBytes.length + 2] = '"';

        return new EncodedXmlName(nameBytes, openTagBytes, closeTagBytes, attrPrefixBytes);
    }

    public static final class EncodedXmlName {

        public final byte[] nameBytes;
        public final byte[] openTagBytes;
        public final byte[] closeTagBytes;
        public final byte[] attrPrefixBytes;

        EncodedXmlName(final byte[] nameBytes,
                       final byte[] openTagBytes,
                       final byte[] closeTagBytes,
                       final byte[] attrPrefixBytes) {
            this.nameBytes = nameBytes;
            this.openTagBytes = openTagBytes;
            this.closeTagBytes = closeTagBytes;
            this.attrPrefixBytes = attrPrefixBytes;
        }

    }

}
