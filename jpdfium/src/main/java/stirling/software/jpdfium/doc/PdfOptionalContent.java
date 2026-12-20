package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only reader for a PDF Optional Content configuration ({@code /OCProperties}).
 *
 * <p>Implements the catalog inspection model from ISO 32000-1 and ISO 32000-2
 * clause 8.11. It parses the PDF directly from bytes using classic cross-reference
 * tables and {@code /Prev} chains, without native code or third-party libraries.
 * It never modifies the document and does not touch annotation-based layer
 * markers handled by {@link PdfLayers}.
 *
 * <p>Only classic cross-reference tables are supported. Cross-reference streams,
 * object streams, and encrypted documents are declined honestly with
 * {@link Status#UNSUPPORTED_XREF} or {@link Status#ENCRYPTED}. Stream contents
 * are never inflated, so no decompression memory is allocated.
 *
 * <pre>{@code
 * PdfOptionalContent.OcProperties props =
 *     PdfOptionalContent.read(Path.of("layers.pdf"));
 * for (PdfOptionalContent.Ocg group : props.groups()) {
 *     System.out.println(group.name() + " visible=" + group.defaultVisible());
 * }
 * }</pre>
 */
public final class PdfOptionalContent {

    /** Default visibility base state declared by {@code /D /BaseState}. */
    public enum BaseState {
        /** Groups are visible unless listed in {@code /OFF}. */
        ON,
        /** Groups are hidden unless listed in {@code /ON}. */
        OFF,
        /** No explicit base state; treated as {@code ON} for a fresh reader. */
        UNCHANGED
    }

    /** Outcome of reading {@code /OCProperties}. */
    public enum Status {
        /** {@code /OCProperties} was parsed from a classic-xref PDF. */
        OK,
        /** The catalog has no {@code /OCProperties} dictionary. */
        ABSENT,
        /** The trailer carries {@code /Encrypt}; encrypted input is not parsed. */
        ENCRYPTED,
        /** Cross-reference streams, cyclic chains, or malformed input were declined. */
        UNSUPPORTED_XREF
    }

    /**
     * Reference to an indirect PDF object.
     *
     * @param objNum object number
     * @param gen generation number
     */
    public record OcgRef(int objNum, int gen) {}

    /**
     * Optional usage settings of an Optional Content Group.
     *
     * @param creator value of {@code /Usage /CreatorInfo /Creator}
     * @param language value of {@code /Usage /Language /Lang}
     * @param exportState value of {@code /Usage /Export /ExportState}
     * @param printState value of {@code /Usage /Print /PrintState}
     * @param viewState value of {@code /Usage /View /ViewState}
     * @param zoomMin value of {@code /Usage /Zoom /ZoomMin}
     * @param zoomMax value of {@code /Usage /Zoom /ZoomMax}
     */
    public record OcgUsage(
            Optional<String> creator,
            Optional<String> language,
            Optional<String> exportState,
            Optional<String> printState,
            Optional<String> viewState,
            Optional<Double> zoomMin,
            Optional<Double> zoomMax) {

        /** Validates that all optional components are present. */
        public OcgUsage {
            Objects.requireNonNull(creator, "creator");
            Objects.requireNonNull(language, "language");
            Objects.requireNonNull(exportState, "exportState");
            Objects.requireNonNull(printState, "printState");
            Objects.requireNonNull(viewState, "viewState");
            Objects.requireNonNull(zoomMin, "zoomMin");
            Objects.requireNonNull(zoomMax, "zoomMax");
        }
    }

    /**
     * One Optional Content Group from {@code /OCGs}.
     *
     * @param ref indirect reference identifying the group
     * @param name decoded {@code /Name} text (empty when missing)
     * @param intents parsed {@code /Intent} names (empty when omitted; the spec default is {@code View})
     * @param defaultVisible visibility from default configuration {@code /D}
     * @param locked whether the group appears in {@code /D /Locked}
     * @param usage parsed {@code /Usage} dictionary
     */
    public record Ocg(
            OcgRef ref,
            String name,
            List<String> intents,
            boolean defaultVisible,
            boolean locked,
            OcgUsage usage) {

        /** Validates components and makes the intent list immutable. */
        public Ocg {
            Objects.requireNonNull(ref, "ref");
            Objects.requireNonNull(name, "name");
            intents = List.copyOf(intents);
            Objects.requireNonNull(usage, "usage");
        }
    }

    /**
     * Node of the {@code /D /Order} hierarchy.
     *
     * @param label optional group label string supplied as the first array item
     * @param ocg group leaf reference; empty for group nodes
     * @param children ordered child nodes; empty for leaf nodes
     */
    public record OrderNode(Optional<String> label, Optional<OcgRef> ocg, List<OrderNode> children) {

        /** Validates components and makes the child list immutable. */
        public OrderNode {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(ocg, "ocg");
            children = List.copyOf(children);
        }
    }

    /**
     * Usage application event from {@code /D /AS}.
     *
     * @param event event name such as {@code Print} or {@code View}
     * @param ocgs groups the event applies to
     * @param categories optional categories listed by {@code /Category}
     */
    public record UsageApplicationEvent(
            String event,
            List<OcgRef> ocgs,
            List<String> categories) {

        /** Validates components and makes both lists immutable. */
        public UsageApplicationEvent {
            Objects.requireNonNull(event, "event");
            ocgs = List.copyOf(ocgs);
            categories = List.copyOf(categories);
        }
    }

    /**
     * Result of reading a document's {@code /OCProperties}.
     *
     * @param status read outcome
     * @param baseState effective default base state ({@code ON} when absent)
     * @param groups groups listed by {@code /OCGs}
     * @param order flattened node list of {@code /D /Order}
     * @param radioButtonGroups radio-button groups from {@code /D /RBGroups}
     * @param usageEvents usage application events from {@code /D /AS}
     * @param listMode value of {@code /D /ListMode} when present
     * @param note explanatory message for non-{@code OK} outcomes
     */
    public record OcProperties(
            Status status,
            BaseState baseState,
            List<Ocg> groups,
            List<OrderNode> order,
            List<List<OcgRef>> radioButtonGroups,
            List<UsageApplicationEvent> usageEvents,
            Optional<String> listMode,
            Optional<String> note) {

        /** Validates components and makes every collection immutable. */
        public OcProperties {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(baseState, "baseState");
            groups = List.copyOf(groups);
            order = List.copyOf(order);
            List<List<OcgRef>> copiedGroups = new ArrayList<>(radioButtonGroups.size());
            for (List<OcgRef> group : radioButtonGroups) {
                copiedGroups.add(List.copyOf(group));
            }
            radioButtonGroups = List.copyOf(copiedGroups);
            usageEvents = List.copyOf(usageEvents);
            Objects.requireNonNull(listMode, "listMode");
            Objects.requireNonNull(note, "note");
        }
    }

    private static final int MAX_DEPTH = 32;
    private static final int MAX_OBJECT_LOOKUPS = 4096;
    private static final int MAX_XREF_SECTIONS = 64;
    private static final int MAX_XREF_ENTRIES = 200_000;
    private static final int MAX_ARRAY_ITEMS = 100_000;
    private static final int MAX_DICT_ENTRIES = 4096;
    private static final int MAX_GROUPS = 10_000;
    private static final int MAX_ORDER_NODES = 20_000;
    private static final int MAX_STRING_BYTES = 4 * 1024 * 1024;
    private static final int MAX_INPUT_BYTES = 64 * 1024 * 1024;

    private static final OcgUsage EMPTY_USAGE = new OcgUsage(
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty());

    private static final char[] PDF_DOC_HIGH = {
        '\u2022', '\u2020', '\u2021', '\u2026', '\u2014', '\u2013', '\u0192', '\u2044',
        '\u2039', '\u203A', '\u2212', '\u2030', '\u201E', '\u201C', '\u201D', '\u2018',
        '\u2019', '\u201A', '\u2122', '\uFB01', '\uFB02', '\u0141', '\u0152', '\u0160',
        '\u0178', '\u017D', '\u0131', '\u0142', '\u0153', '\u0161', '\u017E', '\uFFFD'
    };

    private static final char[] PDF_DOC_CONTROLS = {
        '\u02D8', '\u02C7', '\u02C6', '\u02D9', '\u02DD', '\u02DB', '\u02DA', '\u02DC'
    };

    private PdfOptionalContent() {}

    /**
     * Read {@code /OCProperties} from in-memory PDF bytes.
     *
     * @param pdfBytes complete PDF file bytes
     * @return parsed properties, or a declined/absent status
     */
    public static OcProperties read(byte[] pdfBytes) {
        if (pdfBytes == null) throw new IllegalArgumentException("pdfBytes must not be null");
        if (pdfBytes.length > MAX_INPUT_BYTES) {
            return failure(Status.UNSUPPORTED_XREF,
                    "Input exceeds the " + MAX_INPUT_BYTES + " byte reader limit");
        }
        try {
            return new CatalogReader(pdfBytes).read();
        } catch (StatusSignal signal) {
            return failure(signal.status, signal.getMessage());
        }
    }

    /**
     * Read {@code /OCProperties} from a PDF file.
     *
     * @param path path to a PDF file
     * @return parsed properties, or a declined/absent status
     * @throws IOException if the file cannot be read
     */
    public static OcProperties read(Path path) throws IOException {
        if (path == null) throw new IllegalArgumentException("path must not be null");
        if (Files.size(path) > MAX_INPUT_BYTES) {
            return failure(Status.UNSUPPORTED_XREF,
                    "Input exceeds the " + MAX_INPUT_BYTES + " byte reader limit");
        }
        return read(Files.readAllBytes(path));
    }

    /**
     * Read {@code /OCProperties} from an open document without mutating it.
     *
     * <p>Prefers the open-time source bytes, then the original source path, and
     * only serializes through {@link PdfDocument#saveBytes()} when neither is
     * available.
     *
     * @param document open PDF document
     * @return parsed properties, or a declined/absent status
     */
    public static OcProperties read(PdfDocument document) {
        if (document == null) throw new IllegalArgumentException("document must not be null");
        byte[] bytes = document.sourceBytes();
        if (bytes == null) {
            Path source = document.sourcePath();
            if (source != null) {
                try {
                    if (Files.size(source) > MAX_INPUT_BYTES) {
                        return failure(Status.UNSUPPORTED_XREF,
                                "Input exceeds the " + MAX_INPUT_BYTES + " byte reader limit");
                    }
                    bytes = Files.readAllBytes(source);
                } catch (IOException e) {
                    return failure(Status.UNSUPPORTED_XREF,
                            "Cannot read document source path: " + e.getMessage());
                }
            } else {
                bytes = document.saveBytes();
            }
        }
        return read(bytes);
    }

    private static OcProperties failure(Status status, String note) {
        String message = note == null || note.isBlank() ? status.name() : note;
        return new OcProperties(
                status,
                BaseState.ON,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                Optional.empty(),
                Optional.of(message));
    }

    private static StatusSignal decline(String message) {
        return new StatusSignal(Status.UNSUPPORTED_XREF, message);
    }

    private static final class StatusSignal extends Exception {
        private static final long serialVersionUID = 1L;
        private final Status status;

        StatusSignal(Status status, String message) {
            super(message);
            this.status = status;
        }
    }

    private record XrefEntry(boolean inUse, int offset, int gen) {}

    private sealed interface PdfValue permits PdfName, PdfString, PdfInt, PdfReal, PdfBool,
            PdfNull, PdfArray, PdfDict, PdfRef {}

    private record PdfName(String value) implements PdfValue {}

    private record PdfString(String value) implements PdfValue {}

    private record PdfInt(long value) implements PdfValue {}

    private record PdfReal(double value) implements PdfValue {}

    private record PdfBool(boolean value) implements PdfValue {}

    private record PdfNull() implements PdfValue {}

    private record PdfRef(int objNum, int gen) implements PdfValue {}

    private record PdfArray(List<PdfValue> items) implements PdfValue {
        PdfArray {
            items = List.copyOf(items);
        }
    }

    private record PdfDict(Map<String, PdfValue> entries) implements PdfValue {
        PdfDict {
            entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        }
    }

    private static final class CatalogReader {
        private final byte[] data;
        private final Map<Integer, XrefEntry> xref = new HashMap<>();
        private final Map<Integer, PdfValue> objectCache = new HashMap<>();
        private int lookups;
        private PdfValue rootValue;

        CatalogReader(byte[] data) {
            this.data = data;
        }

        OcProperties read() throws StatusSignal {
            long startXref = findStartXref();
            loadXrefChain(startXref);
            if (rootValue == null) throw decline("Trailer does not contain /Root");
            PdfValue resolvedRoot = resolveValue(rootValue);
            if (!(resolvedRoot instanceof PdfDict catalog)) {
                throw decline("Catalog is not a dictionary");
            }
            PdfValue rawOc = catalog.entries().get("OCProperties");
            if (rawOc == null || rawOc instanceof PdfNull) {
                return failure(Status.ABSENT, "Catalog has no /OCProperties dictionary");
            }
            PdfValue resolvedOc = resolveValue(rawOc);
            if (!(resolvedOc instanceof PdfDict ocProps)) {
                throw decline("/OCProperties is not a dictionary");
            }
            return parseOcProperties(ocProps);
        }

        private long findStartXref() throws StatusSignal {
            byte[] needle = "startxref".getBytes(StandardCharsets.US_ASCII);
            int found = -1;
            search:
            for (int i = data.length - needle.length; i >= 0; i--) {
                for (int j = 0; j < needle.length; j++) {
                    if (data[i + j] != needle[j]) continue search;
                }
                found = i;
                break;
            }
            if (found < 0) throw decline("PDF has no startxref marker");
            Parser parser = new Parser(data);
            parser.pos = found + needle.length;
            long offset = parser.readUnsignedLong();
            if (offset < 0 || offset >= data.length) {
                throw decline("startxref offset is outside the file");
            }
            return offset;
        }

        private void loadXrefChain(long startOffset) throws StatusSignal {
            long offset = startOffset;
            Set<Long> visited = new HashSet<>();
            int sections = 0;
            while (true) {
                if (sections >= MAX_XREF_SECTIONS) throw decline("Too many /Prev xref sections");
                sections++;
                if (!visited.add(offset)) throw decline("Cyclic /Prev chain in xref tables");
                if (offset < 0 || offset >= data.length) {
                    throw decline("Xref offset is outside the file");
                }
                int intOffset = (int) offset;
                Parser parser = new Parser(data);
                parser.pos = intOffset;
                parser.skipSpaceAndComments();
                if (!parser.matchKeyword("xref")) {
                    if (probeXrefStream(intOffset)) {
                        throw decline("startxref points to an XRef stream; "
                                + "cross-reference streams are not supported");
                    }
                    throw decline("startxref points to data that is not a classic xref table");
                }
                parseXrefSection(parser);
                parser.skipSpaceAndComments();
                if (!parser.matchKeyword("trailer")) {
                    throw decline("Classic xref section is missing trailer");
                }
                PdfValue trailerValue = parser.parseValue(0);
                if (!(trailerValue instanceof PdfDict trailer)) {
                    throw decline("Trailer is not a dictionary");
                }
                if (trailer.entries().get("Encrypt") != null) {
                    throw new StatusSignal(Status.ENCRYPTED,
                            "Trailer contains /Encrypt; encrypted documents are not parsed");
                }
                if (trailer.entries().get("XRefStm") != null) {
                    throw decline("Trailer contains /XRefStm; hybrid-reference streams are not supported");
                }
                if (rootValue == null) {
                    PdfValue root = trailer.entries().get("Root");
                    if (root != null && !(root instanceof PdfNull)) rootValue = root;
                }
                PdfValue prev = trailer.entries().get("Prev");
                if (prev == null || prev instanceof PdfNull) break;
                if (!(prev instanceof PdfInt prevInt) || prevInt.value() < 0) {
                    throw decline("Trailer /Prev is not a non-negative integer");
                }
                offset = prevInt.value();
            }
        }

        private boolean probeXrefStream(int offset) {
            Parser probe = new Parser(data);
            probe.pos = offset;
            try {
                probe.readUnsignedLong();
                probe.readUnsignedLong();
                if (!probe.matchKeyword("obj")) return false;
                PdfValue value = probe.parseValue(0);
                if (!(value instanceof PdfDict dict)) return false;
                PdfValue type = dict.entries().get("Type");
                return type instanceof PdfName name && "XRef".equals(name.value());
            } catch (StatusSignal e) {
                return false;
            }
        }

        private void parseXrefSection(Parser parser) throws StatusSignal {
            int total = 0;
            while (true) {
                parser.skipSpaceAndComments();
                if (parser.atKeyword("trailer")) return;
                long start = parser.readUnsignedLong();
                long count = parser.readUnsignedLong();
                if (start < 0 || count < 0 || start > MAX_XREF_ENTRIES
                        || count > MAX_XREF_ENTRIES || start + count > MAX_XREF_ENTRIES) {
                    throw decline("Xref subsection exceeds entry limit");
                }
                int startObj = (int) start;
                int entries = (int) count;
                total += entries;
                if (total > MAX_XREF_ENTRIES) throw decline("Too many xref entries");
                for (int i = 0; i < entries; i++) {
                    long objOffset = parser.readUnsignedLong();
                    long generation = parser.readUnsignedLong();
                    boolean inUse = parser.readXrefFlag();
                    if (generation > 65535) throw decline("Xref generation out of range");
                    if (objOffset > Integer.MAX_VALUE) {
                        throw decline("Xref object offset out of range");
                    }
                    int objNum = startObj + i;
                    if (!xref.containsKey(objNum)) {
                        xref.put(objNum, new XrefEntry(inUse, (int) objOffset, (int) generation));
                    }
                }
            }
        }

        private PdfValue loadObject(PdfRef ref) throws StatusSignal {
            if (ref.objNum() <= 0) return null;
            XrefEntry entry = xref.get(Integer.valueOf(ref.objNum()));
            if (entry == null || !entry.inUse() || entry.gen() != ref.gen()) return null;
            if (entry.offset() < 0 || entry.offset() >= data.length) {
                throw decline("Indirect object offset is outside the file");
            }
            if (objectCache.containsKey(ref.objNum())) return objectCache.get(ref.objNum());
            if (lookups >= MAX_OBJECT_LOOKUPS) throw decline("Object lookup limit exceeded");
            lookups++;
            Parser parser = new Parser(data);
            parser.pos = entry.offset();
            long objNum = parser.readUnsignedLong();
            long gen = parser.readUnsignedLong();
            if (objNum != ref.objNum() || gen != ref.gen()) {
                throw decline("Xref entry does not match indirect object header");
            }
            if (!parser.matchKeyword("obj")) {
                throw decline("Indirect object is missing the obj keyword");
            }
            PdfValue value = parser.parseValue(0);
            objectCache.put(ref.objNum(), value);
            return value;
        }

        private PdfValue resolveValue(PdfValue value) throws StatusSignal {
            PdfValue current = value;
            Set<Integer> seen = new HashSet<>();
            for (int hops = 0; hops <= MAX_DEPTH; hops++) {
                if (!(current instanceof PdfRef ref)) return current;
                if (!seen.add(ref.objNum())) {
                    throw decline("Cyclic indirect reference chain");
                }
                current = loadObject(ref);
            }
            throw decline("Indirect reference chain exceeds depth limit");
        }

        private OcProperties parseOcProperties(PdfDict ocProps) throws StatusSignal {
            List<OcgRef> groupRefs = readRefArray(
                    ocProps.entries().get("OCGs"), "/OCGs", MAX_GROUPS);
            Optional<PdfDict> defaultConfig = optionalDict(ocProps.entries().get("D"), "/D");
            BaseState baseState = BaseState.ON;
            Set<OcgRef> onRefs = Set.of();
            Set<OcgRef> offRefs = Set.of();
            Set<OcgRef> lockedRefs = Set.of();
            Optional<String> listMode = Optional.empty();
            List<OrderNode> order = List.of();
            List<List<OcgRef>> radioGroups = List.of();
            List<UsageApplicationEvent> usageEvents = List.of();
            if (defaultConfig.isPresent()) {
                PdfDict config = defaultConfig.get();
                baseState = parseBaseState(config.entries().get("BaseState"));
                onRefs = new HashSet<>(readRefArray(
                        config.entries().get("ON"), "/D /ON", MAX_GROUPS));
                offRefs = new HashSet<>(readRefArray(
                        config.entries().get("OFF"), "/D /OFF", MAX_GROUPS));
                lockedRefs = new HashSet<>(readRefArray(
                        config.entries().get("Locked"), "/D /Locked", MAX_GROUPS));
                listMode = scalarText(config.entries().get("ListMode"));
                order = parseOrder(config.entries().get("Order"));
                radioGroups = parseRadioGroups(config.entries().get("RBGroups"));
                usageEvents = parseUsageEvents(config.entries().get("AS"));
            }
            List<Ocg> groups = new ArrayList<>(groupRefs.size());
            for (OcgRef ref : groupRefs) {
                boolean defaultVisible = baseState != BaseState.OFF;
                if (onRefs.contains(ref)) defaultVisible = true;
                if (offRefs.contains(ref)) defaultVisible = false;
                boolean locked = lockedRefs.contains(ref);
                PdfValue resolved = resolveValue(new PdfRef(ref.objNum(), ref.gen()));
                String name = "";
                List<String> intents = List.of();
                OcgUsage usage = EMPTY_USAGE;
                if (resolved instanceof PdfDict groupDict) {
                    name = scalarText(groupDict.entries().get("Name")).orElse("");
                    intents = readIntentList(groupDict.entries().get("Intent"));
                    usage = parseUsage(groupDict.entries().get("Usage"));
                } else if (resolved != null && !(resolved instanceof PdfNull)) {
                    throw decline("OCG reference does not resolve to a dictionary");
                }
                groups.add(new Ocg(ref, name, intents, defaultVisible, locked, usage));
            }
            return new OcProperties(
                    Status.OK,
                    baseState,
                    groups,
                    order,
                    radioGroups,
                    usageEvents,
                    listMode,
                    Optional.empty());
        }

        private Optional<PdfDict> optionalDict(PdfValue raw, String label) throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return Optional.empty();
            PdfValue resolved = resolveValue(raw);
            if (resolved == null || resolved instanceof PdfNull) return Optional.empty();
            if (!(resolved instanceof PdfDict dict)) {
                throw decline(label + " is not a dictionary");
            }
            return Optional.of(dict);
        }

        private BaseState parseBaseState(PdfValue raw) throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return BaseState.ON;
            PdfValue resolved = resolveValue(raw);
            if (resolved instanceof PdfName name) {
                return switch (name.value()) {
                    case "ON" -> BaseState.ON;
                    case "OFF" -> BaseState.OFF;
                    case "UNCHANGED" -> BaseState.UNCHANGED;
                    default -> throw decline("Unknown /BaseState value: " + name.value());
                };
            }
            throw decline("/BaseState is not a name");
        }

        private List<OcgRef> readRefArray(PdfValue raw, String label, int limit)
                throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return List.of();
            PdfValue resolved = resolveValue(raw);
            if (resolved == null || resolved instanceof PdfNull) return List.of();
            if (!(resolved instanceof PdfArray array)) throw decline(label + " is not an array");
            List<OcgRef> refs = new ArrayList<>();
            for (PdfValue item : array.items()) {
                if (!(item instanceof PdfRef ref)) {
                    throw decline(label + " contains a non-reference entry");
                }
                if (refs.size() >= limit) throw decline(label + " exceeds reference limit");
                refs.add(new OcgRef(ref.objNum(), ref.gen()));
            }
            return refs;
        }

        private Optional<String> scalarText(PdfValue raw) throws StatusSignal {
            if (raw == null) return Optional.empty();
            PdfValue resolved = resolveValue(raw);
            if (resolved instanceof PdfString text) return Optional.of(text.value());
            if (resolved instanceof PdfName name) return Optional.of(name.value());
            return Optional.empty();
        }

        private List<String> readIntentList(PdfValue raw) throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return List.of();
            PdfValue resolved = resolveValue(raw);
            if (resolved == null || resolved instanceof PdfNull) return List.of();
            if (resolved instanceof PdfName || resolved instanceof PdfString) {
                return List.of(scalarText(resolved).orElse(""));
            }
            if (!(resolved instanceof PdfArray array)) {
                throw decline("/Intent is not a name or array");
            }
            List<String> intents = new ArrayList<>();
            for (PdfValue item : array.items()) {
                if (intents.size() >= MAX_GROUPS) throw decline("/Intent exceeds entry limit");
                Optional<String> value = scalarText(item);
                if (value.isEmpty()) throw decline("/Intent contains a non-name entry");
                intents.add(value.get());
            }
            return intents;
        }

        private OcgUsage parseUsage(PdfValue raw) throws StatusSignal {
            Optional<PdfDict> rawUsage = optionalDict(raw, "/Usage");
            if (rawUsage.isEmpty()) return EMPTY_USAGE;
            PdfDict usage = rawUsage.get();
            Optional<String> creator = Optional.empty();
            Optional<PdfDict> creatorInfo = optionalDict(
                    usage.entries().get("CreatorInfo"), "/Usage /CreatorInfo");
            if (creatorInfo.isPresent()) {
                creator = scalarText(creatorInfo.get().entries().get("Creator"));
            }
            Optional<String> language = Optional.empty();
            Optional<PdfDict> languageDict = optionalDict(
                    usage.entries().get("Language"), "/Usage /Language");
            if (languageDict.isPresent()) {
                language = scalarText(languageDict.get().entries().get("Lang"));
            }
            Optional<String> exportState = subState(usage, "Export", "ExportState");
            Optional<String> printState = subState(usage, "Print", "PrintState");
            Optional<String> viewState = subState(usage, "View", "ViewState");
            Optional<Double> zoomMin = Optional.empty();
            Optional<Double> zoomMax = Optional.empty();
            Optional<PdfDict> zoom = optionalDict(usage.entries().get("Zoom"), "/Usage /Zoom");
            if (zoom.isPresent()) {
                zoomMin = scalarNumber(zoom.get().entries().get("ZoomMin"));
                zoomMax = scalarNumber(zoom.get().entries().get("ZoomMax"));
            }
            return new OcgUsage(
                    creator, language, exportState, printState, viewState, zoomMin, zoomMax);
        }

        private Optional<String> subState(PdfDict usage, String dictionaryKey, String fieldKey)
                throws StatusSignal {
            Optional<PdfDict> sub = optionalDict(
                    usage.entries().get(dictionaryKey), "/Usage /" + dictionaryKey);
            if (sub.isEmpty()) return Optional.empty();
            return scalarText(sub.get().entries().get(fieldKey));
        }

        private Optional<Double> scalarNumber(PdfValue raw) throws StatusSignal {
            if (raw == null) return Optional.empty();
            PdfValue resolved = resolveValue(raw);
            if (resolved instanceof PdfInt number) return Optional.of((double) number.value());
            if (resolved instanceof PdfReal number && Double.isFinite(number.value())) {
                return Optional.of(number.value());
            }
            return Optional.empty();
        }

        private List<OrderNode> parseOrder(PdfValue raw) throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return List.of();
            PdfValue resolved = resolveValue(raw);
            if (resolved == null || resolved instanceof PdfNull) return List.of();
            if (!(resolved instanceof PdfArray array)) throw decline("/Order is not an array");
            Set<Integer> activeRefs = new HashSet<>();
            int[] nodeCount = {0};
            List<OrderNode> result = new ArrayList<>();
            for (PdfValue item : array.items()) {
                result.add(parseOrderItem(item, 1, activeRefs, nodeCount));
            }
            return result;
        }

        private OrderNode parseOrderItem(
                PdfValue item, int depth, Set<Integer> activeRefs, int[] nodeCount)
                throws StatusSignal {
            if (depth > MAX_DEPTH) throw decline("/Order nesting exceeds depth limit");
            if (item instanceof PdfRef ref) {
                PdfValue target = resolveValue(ref);
                if (target instanceof PdfArray array) {
                    if (!activeRefs.add(ref.objNum())) {
                        throw decline("Cyclic /Order array reference");
                    }
                    try {
                        return parseOrderArrayNode(array, depth + 1, activeRefs, nodeCount);
                    } finally {
                        activeRefs.remove(ref.objNum());
                    }
                }
                countOrderNode(nodeCount);
                return new OrderNode(
                        Optional.empty(),
                        Optional.of(new OcgRef(ref.objNum(), ref.gen())),
                        List.of());
            }
            if (item instanceof PdfArray array) {
                return parseOrderArrayNode(array, depth + 1, activeRefs, nodeCount);
            }
            throw decline("/Order contains an unsupported entry");
        }

        private OrderNode parseOrderArrayNode(
                PdfArray array, int depth, Set<Integer> activeRefs, int[] nodeCount)
                throws StatusSignal {
            if (depth > MAX_DEPTH) throw decline("/Order nesting exceeds depth limit");
            List<PdfValue> items = array.items();
            int start = 0;
            Optional<String> label = Optional.empty();
            if (!items.isEmpty() && items.get(0) instanceof PdfString text) {
                label = Optional.of(text.value());
                start = 1;
            }
            List<OrderNode> children = new ArrayList<>();
            for (int i = start; i < items.size(); i++) {
                OrderNode child = parseOrderItem(items.get(i), depth + 1, activeRefs, nodeCount);
                children.add(child);
            }
            countOrderNode(nodeCount);
            return new OrderNode(label, Optional.empty(), children);
        }

        private void countOrderNode(int[] nodeCount) throws StatusSignal {
            nodeCount[0]++;
            if (nodeCount[0] > MAX_ORDER_NODES) throw decline("/Order exceeds node limit");
        }

        private List<List<OcgRef>> parseRadioGroups(PdfValue raw) throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return List.of();
            PdfValue resolvedRaw = resolveValue(raw);
            if (resolvedRaw == null || resolvedRaw instanceof PdfNull) return List.of();
            if (!(resolvedRaw instanceof PdfArray outer)) {
                throw decline("/D /RBGroups is not an array");
            }
            List<List<OcgRef>> groups = new ArrayList<>();
            int totalRefs = 0;
            for (PdfValue item : outer.items()) {
                PdfValue resolvedItem = resolveValue(item);
                if (!(resolvedItem instanceof PdfArray inner)) {
                    throw decline("/D /RBGroups entry is not an array");
                }
                if (groups.size() >= MAX_GROUPS) throw decline("/D /RBGroups exceeds group limit");
                List<OcgRef> refs = new ArrayList<>();
                for (PdfValue member : inner.items()) {
                    if (!(member instanceof PdfRef ref)) {
                        throw decline("/D /RBGroups contains a non-reference entry");
                    }
                    totalRefs++;
                    if (totalRefs > MAX_GROUPS) {
                        throw decline("/D /RBGroups exceeds total reference limit");
                    }
                    refs.add(new OcgRef(ref.objNum(), ref.gen()));
                }
                groups.add(refs);
            }
            return groups;
        }

        private List<UsageApplicationEvent> parseUsageEvents(PdfValue raw) throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return List.of();
            PdfValue resolvedRaw = resolveValue(raw);
            if (resolvedRaw == null || resolvedRaw instanceof PdfNull) return List.of();
            if (!(resolvedRaw instanceof PdfArray outer)) {
                throw decline("/D /AS is not an array");
            }
            List<UsageApplicationEvent> events = new ArrayList<>();
            for (PdfValue item : outer.items()) {
                if (events.size() >= MAX_GROUPS) throw decline("/D /AS exceeds event limit");
                PdfValue resolvedItem = resolveValue(item);
                if (!(resolvedItem instanceof PdfDict eventDict)) {
                    throw decline("/D /AS entry is not a dictionary");
                }
                String event = scalarText(eventDict.entries().get("Event")).orElse("");
                List<OcgRef> ocgs = readRefArray(
                        eventDict.entries().get("OCGs"), "/D /AS /OCGs", MAX_GROUPS);
                List<String> categories = readCategories(eventDict.entries().get("Category"));
                events.add(new UsageApplicationEvent(event, ocgs, categories));
            }
            return events;
        }

        private List<String> readCategories(PdfValue raw) throws StatusSignal {
            if (raw == null || raw instanceof PdfNull) return List.of();
            PdfValue resolved = resolveValue(raw);
            if (resolved == null || resolved instanceof PdfNull) return List.of();
            if (resolved instanceof PdfName || resolved instanceof PdfString) {
                return List.of(scalarText(resolved).orElse(""));
            }
            if (!(resolved instanceof PdfArray array)) {
                throw decline("/D /AS /Category is not a name or array");
            }
            List<String> categories = new ArrayList<>();
            for (PdfValue item : array.items()) {
                if (categories.size() >= MAX_GROUPS) {
                    throw decline("/D /AS /Category exceeds entry limit");
                }
                Optional<String> value = scalarText(item);
                if (value.isEmpty()) throw decline("/D /AS /Category contains a non-name entry");
                categories.add(value.get());
            }
            return categories;
        }
    }

    private static final class Parser {
        private final byte[] data;
        private int pos;

        Parser(byte[] data) {
            this.data = data;
        }

        void skipSpaceAndComments() {
            while (pos < data.length) {
                int b = data[pos] & 0xFF;
                if (isPdfWhitespace(b)) {
                    pos++;
                    continue;
                }
                if (b == '%') {
                    pos++;
                    while (pos < data.length) {
                        int c = data[pos] & 0xFF;
                        if (c == '\r' || c == '\n') break;
                        pos++;
                    }
                    continue;
                }
                break;
            }
        }

        boolean atKeyword(String keyword) {
            if (pos + keyword.length() > data.length) return false;
            for (int i = 0; i < keyword.length(); i++) {
                if ((data[pos + i] & 0xFF) != keyword.charAt(i)) return false;
            }
            int after = pos + keyword.length();
            return after >= data.length || isDelimiter(data[after] & 0xFF);
        }

        boolean matchKeyword(String keyword) {
            skipSpaceAndComments();
            if (!atKeyword(keyword)) return false;
            pos += keyword.length();
            return true;
        }

        long readUnsignedLong() throws StatusSignal {
            skipSpaceAndComments();
            if (pos >= data.length) throw decline("Unexpected end of PDF while reading integer");
            int start = pos;
            while (pos < data.length) {
                int b = data[pos] & 0xFF;
                if (b < '0' || b > '9') break;
                pos++;
            }
            if (pos == start) throw decline("Expected an unsigned integer in PDF");
            if (pos - start > 18) throw decline("Integer exceeds supported range");
            long value = 0;
            for (int i = start; i < pos; i++) {
                value = value * 10L + (data[i] - '0');
            }
            return value;
        }

        boolean readXrefFlag() throws StatusSignal {
            skipSpaceAndComments();
            if (pos >= data.length) throw decline("Unexpected end of PDF in xref entry");
            int b = data[pos] & 0xFF;
            if (b != 'n' && b != 'f') throw decline("Invalid xref entry status");
            pos++;
            if (pos < data.length && !isDelimiter(data[pos] & 0xFF)) {
                throw decline("Malformed xref entry status");
            }
            return b == 'n';
        }

        PdfValue parseValue(int depth) throws StatusSignal {
            if (depth > MAX_DEPTH) throw decline("PDF object nesting exceeds depth limit");
            skipSpaceAndComments();
            if (pos >= data.length) throw decline("Unexpected end of PDF");
            int b = data[pos] & 0xFF;
            if (b == '/') return parseName();
            if (b == '(') return parseLiteralString();
            if (b == '[') return parseArray(depth);
            if (b == '<') {
                if (pos + 1 < data.length && data[pos + 1] == '<') return parseDictionary(depth);
                return parseHexString();
            }
            if (b == '+' || b == '-' || b == '.' || (b >= '0' && b <= '9')) {
                return parseNumberOrRef();
            }
            if (isAsciiLetter(b)) return parseKeyword();
            throw decline("Unexpected PDF token byte 0x" + Integer.toHexString(b));
        }

        private PdfValue parseKeyword() throws StatusSignal {
            int start = pos;
            while (pos < data.length && isAsciiLetter(data[pos] & 0xFF)) pos++;
            String keyword = new String(data, start, pos - start, StandardCharsets.US_ASCII);
            return switch (keyword) {
                case "true" -> new PdfBool(true);
                case "false" -> new PdfBool(false);
                case "null" -> new PdfNull();
                default -> throw decline("Unexpected PDF keyword: " + keyword);
            };
        }

        private PdfName parseName() throws StatusSignal {
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (pos < data.length) {
                int b = data[pos] & 0xFF;
                if (isDelimiter(b)) break;
                if (b == '#') {
                    if (pos + 2 >= data.length) {
                        throw decline("Truncated # escape in PDF name");
                    }
                    int hi = hexValue(data[pos + 1] & 0xFF);
                    int lo = hexValue(data[pos + 2] & 0xFF);
                    if (hi < 0 || lo < 0) throw decline("Invalid # escape in PDF name");
                    out.write((hi << 4) | lo);
                    pos += 3;
                } else {
                    out.write(b);
                    pos++;
                }
                if (out.size() > MAX_STRING_BYTES) throw decline("PDF name exceeds size limit");
            }
            return new PdfName(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }

        private PdfString parseLiteralString() throws StatusSignal {
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int nesting = 1;
            while (pos < data.length) {
                int b = data[pos++] & 0xFF;
                if (b == '\\') {
                    if (pos >= data.length) break;
                    int escaped = data[pos++] & 0xFF;
                    switch (escaped) {
                        case 'n' -> out.write('\n');
                        case 'r' -> out.write('\r');
                        case 't' -> out.write('\t');
                        case 'b' -> out.write('\b');
                        case 'f' -> out.write('\f');
                        case '(' -> out.write('(');
                        case ')' -> out.write(')');
                        case '\\' -> out.write('\\');
                        case '\r' -> {
                            if (pos < data.length && data[pos] == '\n') pos++;
                        }
                        case '\n' -> {
                            // Line continuation: no byte is emitted.
                        }
                        default -> writeEscapedByte(out, escaped);
                    }
                } else if (b == '(') {
                    nesting++;
                    out.write(b);
                } else if (b == ')') {
                    nesting--;
                    if (nesting == 0) {
                        return new PdfString(decodeTextString(out.toByteArray()));
                    }
                    out.write(b);
                } else if (b == '\r') {
                    out.write('\n');
                    if (pos < data.length && data[pos] == '\n') pos++;
                } else {
                    out.write(b);
                }
                if (out.size() > MAX_STRING_BYTES) {
                    throw decline("PDF string exceeds size limit");
                }
            }
            throw decline("Unterminated literal string in PDF");
        }

        private void writeEscapedByte(ByteArrayOutputStream out, int escaped) {
            if (escaped >= '0' && escaped <= '7') {
                int value = escaped - '0';
                for (int i = 0; i < 2 && pos < data.length; i++) {
                    int next = data[pos] & 0xFF;
                    if (next < '0' || next > '7') break;
                    value = (value << 3) | (next - '0');
                    pos++;
                }
                out.write(value & 0xFF);
            } else {
                out.write(escaped);
            }
        }

        private PdfString parseHexString() throws StatusSignal {
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int high = -1;
            while (pos < data.length) {
                int b = data[pos++] & 0xFF;
                if (b == '>') {
                    if (high >= 0) out.write(high << 4);
                    return new PdfString(decodeTextString(out.toByteArray()));
                }
                if (isPdfWhitespace(b)) continue;
                int nibble = hexValue(b);
                if (nibble < 0) throw decline("Invalid hex digit in PDF hex string");
                if (high < 0) {
                    high = nibble;
                } else {
                    out.write((high << 4) | nibble);
                    high = -1;
                }
                if (out.size() > MAX_STRING_BYTES) {
                    throw decline("PDF hex string exceeds size limit");
                }
            }
            throw decline("Unterminated hex string in PDF");
        }

        private PdfArray parseArray(int depth) throws StatusSignal {
            pos++;
            List<PdfValue> items = new ArrayList<>();
            while (true) {
                skipSpaceAndComments();
                if (pos >= data.length) throw decline("Unterminated array in PDF");
                if (data[pos] == ']') {
                    pos++;
                    return new PdfArray(items);
                }
                if (items.size() >= MAX_ARRAY_ITEMS) throw decline("PDF array exceeds item limit");
                items.add(parseValue(depth + 1));
            }
        }

        private PdfDict parseDictionary(int depth) throws StatusSignal {
            pos += 2;
            Map<String, PdfValue> entries = new LinkedHashMap<>();
            while (true) {
                skipSpaceAndComments();
                if (pos >= data.length) throw decline("Unterminated dictionary in PDF");
                if (pos + 1 < data.length && data[pos] == '>' && data[pos + 1] == '>') {
                    pos += 2;
                    return new PdfDict(entries);
                }
                if (entries.size() >= MAX_DICT_ENTRIES) {
                    throw decline("PDF dictionary exceeds entry limit");
                }
                PdfValue key = parseValue(depth + 1);
                if (!(key instanceof PdfName name)) {
                    throw decline("PDF dictionary key is not a name");
                }
                PdfValue value = parseValue(depth + 1);
                entries.put(name.value(), value);
            }
        }

        private PdfValue parseNumberOrRef() throws StatusSignal {
            int start = pos;
            boolean hasSign = false;
            boolean hasDot = false;
            boolean hasDigits = false;
            int first = data[pos] & 0xFF;
            if (first == '+' || first == '-') {
                hasSign = true;
                pos++;
            }
            while (pos < data.length && isPdfDigit(data[pos] & 0xFF)) {
                hasDigits = true;
                pos++;
            }
            if (pos < data.length && data[pos] == '.') {
                hasDot = true;
                pos++;
                while (pos < data.length && isPdfDigit(data[pos] & 0xFF)) {
                    hasDigits = true;
                    pos++;
                }
            }
            if (!hasDigits) throw decline("Malformed number in PDF");
            if (pos < data.length && !isDelimiter(data[pos] & 0xFF)) {
                throw decline("Malformed number in PDF");
            }
            String raw = new String(data, start, pos - start, StandardCharsets.US_ASCII);
            if (!hasDot && !hasSign) {
                long value = parseLong(raw);
                int savedPos = pos;
                skipSpaceAndComments();
                if (pos < data.length && isPdfDigit(data[pos] & 0xFF)) {
                    int secondStart = pos;
                    while (pos < data.length && isPdfDigit(data[pos] & 0xFF)) pos++;
                    String secondRaw = new String(
                            data, secondStart, pos - secondStart, StandardCharsets.US_ASCII);
                    if (secondRaw.length() <= 10) {
                        long generation = parseLong(secondRaw);
                        skipSpaceAndComments();
                        if (pos < data.length && data[pos] == 'R'
                                && (pos + 1 >= data.length
                                        || isDelimiter(data[pos + 1] & 0xFF))) {
                            pos++;
                            if (value > Integer.MAX_VALUE || generation > Integer.MAX_VALUE) {
                                throw decline("Indirect reference exceeds supported range");
                            }
                            return new PdfRef((int) value, (int) generation);
                        }
                    }
                }
                pos = savedPos;
                return new PdfInt(value);
            }
            if (hasDot) {
                double value;
                try {
                    value = Double.parseDouble(raw);
                } catch (NumberFormatException e) {
                    throw decline("Malformed real number in PDF");
                }
                if (!Double.isFinite(value)) throw decline("Non-finite number in PDF");
                return new PdfReal(value);
            }
            return new PdfInt(parseLong(raw));
        }

        private static long parseLong(String raw) throws StatusSignal {
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException e) {
                throw decline("Integer exceeds supported range");
            }
        }

        private static String decodeTextString(byte[] bytes) {
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
                return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
            }
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
                return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
            }
            if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                    && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
                return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
            }
            StringBuilder builder = new StringBuilder(bytes.length);
            for (byte rawByte : bytes) {
                int b = rawByte & 0xFF;
                if (b >= 0x18 && b <= 0x1F) {
                    builder.append(PDF_DOC_CONTROLS[b - 0x18]);
                } else if (b >= 0x80 && b <= 0x9F) {
                    builder.append(PDF_DOC_HIGH[b - 0x80]);
                } else if (b == 0xA0) {
                    builder.append('\u20AC');
                } else if (b == 0x7F) {
                    builder.append('\uFFFD');
                } else {
                    builder.append((char) b);
                }
            }
            return builder.toString();
        }

        private static boolean isPdfWhitespace(int b) {
            return b == 0x00 || b == 0x09 || b == 0x0A || b == 0x0C || b == 0x0D || b == 0x20;
        }

        private static boolean isDelimiter(int b) {
            return isPdfWhitespace(b) || b == '(' || b == ')' || b == '<' || b == '>'
                    || b == '[' || b == ']' || b == '{' || b == '}' || b == '/' || b == '%';
        }

        private static boolean isPdfDigit(int b) {
            return b >= '0' && b <= '9';
        }

        private static boolean isAsciiLetter(int b) {
            return (b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z');
        }

        private static int hexValue(int b) {
            if (b >= '0' && b <= '9') return b - '0';
            if (b >= 'a' && b <= 'f') return b - 'a' + 10;
            if (b >= 'A' && b <= 'F') return b - 'A' + 10;
            return -1;
        }
    }
}
