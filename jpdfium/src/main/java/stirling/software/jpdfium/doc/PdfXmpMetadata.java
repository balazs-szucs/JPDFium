package stirling.software.jpdfium.doc;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Reads the XMP metadata packet embedded in a PDF's catalog {@code /Metadata} stream.
 *
 * <p>The packet is located without loading it through PDFium, decoded when it is
 * Flate-compressed, and parsed with an XML parser that refuses DTDs and external
 * entities. Values are exposed by expanded XML name ({@code {namespace}localName})
 * with repeated values (such as {@code dc:creator} entries) kept in document order.
 * This class is read-only; use {@link PdfMetadataEditor} for {@code /Info} edits or
 * {@link stirling.software.jpdfium.redact.pii.XmpRedactor} to redact XMP fields.
 */
public final class PdfXmpMetadata {

    /** Dublin Core namespace. */
    public static final String DC = "http://purl.org/dc/elements/1.1/";
    /** XMP basic namespace. */
    public static final String XMP = "http://ns.adobe.com/xap/1.0/";
    /** Adobe PDF namespace used for Producer and Keywords in XMP. */
    public static final String PDF = "http://ns.adobe.com/pdf/1.3/";
    /** XMP media management namespace. */
    public static final String XMP_MM = "http://ns.adobe.com/xap/1.0/mm/";

    private static final int MAX_PACKET_BYTES = 4 << 20;
    private static final String RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";
    private static final String XML_NS = "http://www.w3.org/XML/1998/namespace";
    private static final String XMPMETA_NS = "adobe:ns:meta/";
    private static final byte[] METADATA_KEY = "/Metadata".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] STREAM_KEY = "stream".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ENDSTREAM_KEY = "endstream".getBytes(StandardCharsets.US_ASCII);

    private final byte[] rawPacket;
    private final Map<String, List<String>> properties;

    private PdfXmpMetadata(byte[] rawPacket, Map<String, List<String>> properties) {
        this.rawPacket = rawPacket;
        this.properties = properties;
    }

    /**
     * Read XMP metadata from raw PDF bytes.
     *
     * @param pdfBytes complete PDF file bytes
     * @return the XMP metadata, or empty when the PDF has no readable XMP packet
     */
    public static Optional<PdfXmpMetadata> read(byte[] pdfBytes) {
        Objects.requireNonNull(pdfBytes, "pdfBytes");
        byte[] packet = findPacket(pdfBytes);
        if (packet == null || packet.length == 0) {
            return Optional.empty();
        }
        return Optional.of(new PdfXmpMetadata(packet.clone(), parse(packet)));
    }

    /**
     * Read XMP metadata from a PDF file.
     *
     * @param path path to the PDF
     * @return the XMP metadata, or empty when the file has no readable XMP packet
     * @throws IOException if the file cannot be read
     */
    public static Optional<PdfXmpMetadata> read(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        return read(Files.readAllBytes(path));
    }

    /**
     * Read XMP metadata from an open document's original bytes or source path.
     *
     * <p>Documents created in memory without a source have no original XMP packet;
     * use {@link #read(byte[])} with {@link PdfDocument#saveBytes()} if needed.
     *
     * @param document open document
     * @return the XMP metadata, or empty when no source bytes are available or no packet exists
     */
    public static Optional<PdfXmpMetadata> read(PdfDocument document) {
        Objects.requireNonNull(document, "document");
        byte[] bytes = document.sourceBytes();
        if (bytes != null) {
            return read(bytes);
        }
        Path source = document.sourcePath();
        if (source == null) {
            return Optional.empty();
        }
        try {
            return read(source);
        } catch (IOException e) {
            throw new JPDFiumException("Failed to read XMP metadata from " + source, e);
        }
    }

    /** Raw XMP packet bytes (UTF-8 XML, without PDF stream framing). */
    public byte[] rawPacket() {
        return rawPacket.clone();
    }

    /** XMP packet decoded as UTF-8 XML text. */
    public String xml() {
        return new String(rawPacket, StandardCharsets.UTF_8);
    }

    /** All parsed values keyed by expanded XML name, each list in document order. */
    public Map<String, List<String>> values() {
        return properties;
    }

    /** Values for an expanded XML name, for example {@code values(PdfXmpMetadata.DC, "title")}. */
    public List<String> values(String namespaceUri, String localName) {
        return properties.getOrDefault(expandedName(namespaceUri, localName), List.of());
    }

    /** First value for an expanded XML name. */
    public Optional<String> value(String namespaceUri, String localName) {
        List<String> all = values(namespaceUri, localName);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getFirst());
    }

    /** Expanded name for a namespace URI and local name. */
    public static String expandedName(String namespaceUri, String localName) {
        String ns = namespaceUri == null ? "" : namespaceUri;
        return "{" + ns + "}" + Objects.requireNonNull(localName, "localName");
    }

    private static Map<String, List<String>> parse(byte[] bytes) {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        try {
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        } catch (ParserConfigurationException ignored) {
            // Every supported JDK supports these features.
        }
        try {
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        } catch (IllegalArgumentException ignored) {
            // Optional hardening attribute on older parsers.
        }
        try {
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            builder.setErrorHandler(new ErrorHandler() {
                @Override public void warning(SAXParseException e) {}
                @Override public void error(SAXParseException e) throws SAXException { throw e; }
                @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
            });
            Document document = builder.parse(new ByteArrayInputStream(bytes));
            Map<String, List<String>> found = new LinkedHashMap<>();
            walk(document.getDocumentElement(), null, found);
            Map<String, List<String>> immutable = new LinkedHashMap<>();
            found.forEach((key, values) -> immutable.put(key, List.copyOf(values)));
            return Collections.unmodifiableMap(immutable);
        } catch (SAXException | IOException | ParserConfigurationException e) {
            throw new JPDFiumException("Invalid XMP metadata packet: " + e.getMessage(), e);
        }
    }

    private static void walk(Element element, String inheritedKey, Map<String, List<String>> out) {
        String ns = nullToEmpty(element.getNamespaceURI());
        String local = element.getLocalName() != null ? element.getLocalName() : element.getNodeName();
        String ownKey = isPropertyElement(ns, local) ? expandedName(ns, local) : null;
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            String attrNs = nullToEmpty(attr.getNamespaceURI());
            String attrName = attr.getLocalName() != null ? attr.getLocalName() : attr.getNodeName();
            if (XML_NS.equals(attrNs) || attrName.startsWith("xmlns")) {
                continue;
            }
            if (RDF_NS.equals(attrNs) && "about".equals(attrName)) {
                continue;
            }
            addValue(out, expandedName(attrNs, attrName), attr.getNodeValue());
        }
        boolean hasElementChild = false;
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() == Node.ELEMENT_NODE) {
                hasElementChild = true;
                break;
            }
        }
        String childKey = ownKey != null ? ownKey : inheritedKey;
        if (!hasElementChild) {
            String text = element.getTextContent() == null ? "" : element.getTextContent().trim();
            if (!text.isEmpty() && childKey != null) {
                addValue(out, childKey, text);
            }
            return;
        }
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element childElement = (Element) child;
            String childNs = nullToEmpty(childElement.getNamespaceURI());
            String childLocal = childElement.getLocalName() != null
                    ? childElement.getLocalName() : childElement.getNodeName();
            if (RDF_NS.equals(childNs) && "li".equals(childLocal)) {
                NamedNodeMap liAttrs = childElement.getAttributes();
                for (int a = 0; a < liAttrs.getLength(); a++) {
                    Node attr = liAttrs.item(a);
                    String attrNs = nullToEmpty(attr.getNamespaceURI());
                    String attrName = attr.getLocalName() != null ? attr.getLocalName() : attr.getNodeName();
                    if (!XML_NS.equals(attrNs) && !attrName.startsWith("xmlns")) {
                        addValue(out, expandedName(attrNs, attrName), attr.getNodeValue());
                    }
                }
                String text = childElement.getTextContent() == null
                        ? "" : childElement.getTextContent().trim();
                if (!text.isEmpty() && childKey != null) {
                    addValue(out, childKey, text);
                }
                continue;
            }
            walk(childElement, childKey, out);
        }
    }

    private static boolean isPropertyElement(String ns, String local) {
        if (isStructural(ns, local)) {
            return false;
        }
        if (XMPMETA_NS.equals(ns)) {
            return false;
        }
        return !(RDF_NS.equals(ns) && "value".equals(local));
    }

    private static boolean isStructural(String ns, String local) {
        if (RDF_NS.equals(ns)) {
            return "RDF".equals(local) || "Description".equals(local)
                    || "Bag".equals(local) || "Seq".equals(local) || "Alt".equals(local)
                    || "li".equals(local);
        }
        return XMPMETA_NS.equals(ns) && "xmpmeta".equals(local);
    }

    private static void addValue(Map<String, List<String>> out, String key, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        out.computeIfAbsent(key, k -> new ArrayList<>()).add(value.trim());
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static byte[] findPacket(byte[] pdf) {
        if (pdf.length == 0) {
            return null;
        }
        int from = 0;
        while (from < pdf.length) {
            int at = indexOf(pdf, METADATA_KEY, from);
            if (at < 0) {
                break;
            }
            int next = at + METADATA_KEY.length;
            int skip = skipWhitespace(pdf, next);
            int[] ref = parseIndirectRef(pdf, skip);
            if (ref != null) {
                byte[] decoded = decodeStreamObject(pdf, ref[0], ref[1]);
                if (decoded != null) {
                    return decoded;
                }
            }
            from = next;
        }
        return findRawPacket(pdf);
    }

    private static int[] parseIndirectRef(byte[] pdf, int start) {
        long[] first = readNumber(pdf, start);
        if (first == null) {
            return null;
        }
        long[] second = readNumber(pdf, (int) first[1]);
        if (second == null) {
            return null;
        }
        int end = skipWhitespace(pdf, (int) second[1]);
        if (end < pdf.length && pdf[end] == 'R' && first[0] <= Integer.MAX_VALUE && second[0] <= Integer.MAX_VALUE) {
            return new int[] {(int) first[0], (int) second[0]};
        }
        return null;
    }

    private static long[] readNumber(byte[] pdf, int start) {
        int at = skipWhitespace(pdf, start);
        if (at >= pdf.length || pdf[at] < '0' || pdf[at] > '9') {
            return null;
        }
        long value = 0;
        while (at < pdf.length && pdf[at] >= '0' && pdf[at] <= '9') {
            value = value * 10 + (pdf[at] - '0');
            if (value > Integer.MAX_VALUE) {
                return null;
            }
            at++;
        }
        return new long[] {value, at};
    }

    private static int skipWhitespace(byte[] pdf, int at) {
        while (at < pdf.length && isWhitespace(pdf[at])) {
            at++;
        }
        return at;
    }

    private static boolean isWhitespace(byte b) {
        return b == ' ' || b == '\n' || b == '\r' || b == '\t' || b == '\f' || b == 0;
    }

    private static byte[] decodeStreamObject(byte[] pdf, int objectNumber, int generation) {
        byte[] header = (objectNumber + " " + generation + " obj").getBytes(StandardCharsets.US_ASCII);
        int from = 0;
        while (from < pdf.length) {
            int at = indexOf(pdf, header, from);
            if (at < 0) {
                return null;
            }
            from = at + 1;
            if (at > 0 && !isWhitespace(pdf[at - 1])) {
                continue;
            }
            int dictStart = skipWhitespace(pdf, at + header.length);
            if (dictStart + 1 >= pdf.length || pdf[dictStart] != '<' || pdf[dictStart + 1] != '<') {
                continue;
            }
            int dictEnd = dictionaryEnd(pdf, dictStart);
            if (dictEnd < 0) {
                continue;
            }
            String dict = new String(pdf, dictStart, dictEnd - dictStart, StandardCharsets.ISO_8859_1);
            int streamAt = skipWhitespace(pdf, dictEnd);
            if (!startsWith(pdf, streamAt, STREAM_KEY)) {
                continue;
            }
            int dataStart = streamAt + STREAM_KEY.length;
            if (dataStart < pdf.length && pdf[dataStart] == '\r') {
                dataStart++;
            }
            if (dataStart < pdf.length && pdf[dataStart] == '\n') {
                dataStart++;
            }
            int dataEnd = streamDataEnd(pdf, dataStart, dict);
            if (dataEnd < 0) {
                continue;
            }
            byte[] data = Arrays.copyOfRange(pdf, dataStart, dataEnd);
            if (data.length > MAX_PACKET_BYTES) {
                return null;
            }
            byte[] decoded = decodeFilters(dict, data);
            if (decoded != null) {
                return decoded;
            }
        }
        return null;
    }

    private static int dictionaryEnd(byte[] pdf, int start) {
        int depth = 0;
        int i = start;
        while (i + 1 < pdf.length) {
            if (pdf[i] == '<' && pdf[i + 1] == '<') {
                depth++;
                i += 2;
                continue;
            }
            if (pdf[i] == '>' && pdf[i + 1] == '>') {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
                continue;
            }
            i++;
        }
        return -1;
    }

    private static int streamDataEnd(byte[] pdf, int dataStart, String dict) {
        long length = directLength(dict);
        if (length >= 0 && length <= MAX_PACKET_BYTES) {
            int end = dataStart + (int) length;
            if (end <= pdf.length) {
                return end;
            }
        }
        return indexOf(pdf, ENDSTREAM_KEY, dataStart);
    }

    private static long directLength(String dict) {
        int at = dict.indexOf("/Length");
        if (at < 0) {
            return -1;
        }
        int i = at + "/Length".length();
        while (i < dict.length() && Character.isWhitespace(dict.charAt(i))) {
            i++;
        }
        long value = 0;
        boolean digits = false;
        while (i < dict.length() && dict.charAt(i) >= '0' && dict.charAt(i) <= '9') {
            value = value * 10 + (dict.charAt(i) - '0');
            digits = true;
            if (value > MAX_PACKET_BYTES) {
                return -1;
            }
            i++;
        }
        return digits ? value : -1;
    }

    private static byte[] decodeFilters(String dict, byte[] data) {
        int at = dict.indexOf("/Filter");
        if (at < 0) {
            return data;
        }
        List<String> filters = filterNames(dict, at + "/Filter".length());
        if (filters.isEmpty()) {
            return null;
        }
        byte[] current = data;
        for (String filter : filters) {
            switch (filter) {
                case "FlateDecode", "Fl" -> {
                    current = inflate(current);
                }
                case "ASCIIHexDecode", "AHx" -> {
                    current = decodeAsciiHex(current);
                }
                case "ASCII85Decode", "A85" -> {
                    current = decodeAscii85(current);
                }
                default -> {
                    return null;
                }
            }
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private static List<String> filterNames(String dict, int start) {
        int i = skipDictionarySpace(dict, start);
        List<String> names = new ArrayList<>(2);
        if (i < dict.length() && dict.charAt(i) == '[') {
            i++;
            while (i < dict.length()) {
                i = skipDictionarySpace(dict, i);
                if (i >= dict.length() || dict.charAt(i) == ']') {
                    break;
                }
                if (dict.charAt(i) != '/') {
                    return List.of();
                }
                int end = nameEnd(dict, i + 1);
                names.add(dict.substring(i + 1, end));
                i = end;
            }
            return names;
        }
        if (i >= dict.length() || dict.charAt(i) != '/') {
            return List.of();
        }
        int end = nameEnd(dict, i + 1);
        names.add(dict.substring(i + 1, end));
        return names;
    }

    private static int skipDictionarySpace(String dict, int i) {
        while (i < dict.length() && Character.isWhitespace(dict.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int nameEnd(String dict, int from) {
        int i = from;
        while (i < dict.length()) {
            char c = dict.charAt(i);
            if (Character.isWhitespace(c) || c == '[' || c == ']' || c == '/' || c == '<' || c == '>') {
                break;
            }
            i++;
        }
        return i;
    }

    private static byte[] inflate(byte[] data) {
        try (Inflater inflater = new Inflater()) {
            inflater.setInput(data);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.max(64, data.length * 2));
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n > 0) {
                    if (out.size() + n > MAX_PACKET_BYTES) {
                        return null;
                    }
                    out.write(buffer, 0, n);
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break;
                }
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            return null;
        }
    }

    private static byte[] decodeAsciiHex(byte[] data) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(data.length / 2 + 1);
        int high = -1;
        for (byte b : data) {
            if (b == '>') {
                break;
            }
            int digit = Character.digit((char) (b & 0xFF), 16);
            if (digit < 0) {
                if (isWhitespace(b)) continue;
                return null;
            }
            if (high < 0) {
                high = digit;
            } else {
                out.write((high << 4) | digit);
                high = -1;
            }
            if (out.size() > MAX_PACKET_BYTES) {
                return null;
            }
        }
        if (high >= 0) {
            out.write(high << 4);
        }
        return out.toByteArray();
    }

    private static byte[] decodeAscii85(byte[] data) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(data.length);
        long tuple = 0;
        int count = 0;
        for (byte raw : data) {
            int c = raw & 0xFF;
            if (c == '~') break;
            if (isWhitespace(raw)) continue;
            if (c == 'z' && count == 0) {
                out.write(0); out.write(0); out.write(0); out.write(0);
                if (out.size() > MAX_PACKET_BYTES) return null;
                continue;
            }
            if (c < '!' || c > 'u') return null;
            tuple = tuple * 85 + (c - '!');
            count++;
            if (count == 5) {
                for (int shift = 24; shift >= 0; shift -= 8) out.write((int) (tuple >> shift) & 0xFF);
                if (out.size() > MAX_PACKET_BYTES) return null;
                tuple = 0;
                count = 0;
            }
        }
        if (count > 1) {
            for (int i = count; i < 5; i++) tuple = tuple * 85 + 84;
            for (int i = 0; i < count - 1; i++) {
                out.write((int) (tuple >> (24 - 8 * i)) & 0xFF);
            }
            if (out.size() > MAX_PACKET_BYTES) return null;
        }
        return out.toByteArray();
    }

    private static byte[] findRawPacket(byte[] pdf) {
        byte[] start = "<?xpacket begin".getBytes(StandardCharsets.US_ASCII);
        byte[] end = "<?xpacket end".getBytes(StandardCharsets.US_ASCII);
        int at = indexOf(pdf, start, 0);
        if (at < 0) {
            return null;
        }
        int stop = indexOf(pdf, end, at);
        if (stop < 0) {
            return null;
        }
        int close = indexOf(pdf, "?>".getBytes(StandardCharsets.US_ASCII), stop);
        if (close < 0) {
            return null;
        }
        int endAt = close + 2;
        if (endAt - at > MAX_PACKET_BYTES) {
            return null;
        }
        return Arrays.copyOfRange(pdf, at, endAt);
    }

    private static boolean startsWith(byte[] haystack, int at, byte[] needle) {
        if (at < 0 || at + needle.length > haystack.length) {
            return false;
        }
        for (int i = 0; i < needle.length; i++) {
            if (haystack[at + i] != needle[i]) {
                return false;
            }
        }
        return true;
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        int last = haystack.length - needle.length;
        outer:
        for (int i = Math.max(from, 0); i <= last; i++) {
            if (haystack[i] != needle[0]) {
                continue;
            }
            for (int j = 1; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
