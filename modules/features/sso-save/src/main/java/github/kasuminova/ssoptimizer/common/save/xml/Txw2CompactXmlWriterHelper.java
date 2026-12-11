package github.kasuminova.ssoptimizer.common.save.xml;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

public final class Txw2CompactXmlWriterHelper {
    private static final int DEFAULT_QUEUE_CAPACITY = 16_384;
    private static final int DEFAULT_BATCH_SIZE = 256;

    private Txw2CompactXmlWriterHelper() {
    }

    public static XMLStreamWriter optimizeWriter(final XMLStreamWriter writer) {
        if (!SsoConfig.getBoolean(SsoConfigSchema.SAVE_QUEUED_XML_WRITER)
                || writer instanceof QueuedXmlStreamWriter) {
            return writer;
        }

        return new QueuedXmlStreamWriter(writer, DEFAULT_QUEUE_CAPACITY, DEFAULT_BATCH_SIZE);
    }

    public static void writeStartDocument(final XMLStreamWriter writer) throws XMLStreamException {
        writer.writeStartDocument();
    }

    public static void writeStartDocument(final XMLStreamWriter writer,
                                          final String version) throws XMLStreamException {
        writer.writeStartDocument(version);
    }

    public static void writeStartDocument(final XMLStreamWriter writer,
                                          final String encoding,
                                          final String version) throws XMLStreamException {
        writer.writeStartDocument(encoding, version);
    }

    public static void writeStartElement(final XMLStreamWriter writer,
                                         final String localName) throws XMLStreamException {
        writer.writeStartElement(localName);
    }

    public static void writeStartElement(final XMLStreamWriter writer,
                                         final String namespaceUri,
                                         final String localName) throws XMLStreamException {
        writer.writeStartElement(namespaceUri, localName);
    }

    public static void writeStartElement(final XMLStreamWriter writer,
                                         final String prefix,
                                         final String localName,
                                         final String namespaceUri) throws XMLStreamException {
        writer.writeStartElement(prefix, localName, namespaceUri);
    }

    public static void writeEmptyElement(final XMLStreamWriter writer,
                                         final String namespaceUri,
                                         final String localName) throws XMLStreamException {
        writer.writeEmptyElement(namespaceUri, localName);
    }

    public static void writeEmptyElement(final XMLStreamWriter writer,
                                         final String prefix,
                                         final String localName,
                                         final String namespaceUri) throws XMLStreamException {
        writer.writeEmptyElement(prefix, localName, namespaceUri);
    }

    public static void writeEmptyElement(final XMLStreamWriter writer,
                                         final String localName) throws XMLStreamException {
        writer.writeEmptyElement(localName);
    }

    public static void writeEndElement(final XMLStreamWriter writer) throws XMLStreamException {
        writer.writeEndElement();
    }
}