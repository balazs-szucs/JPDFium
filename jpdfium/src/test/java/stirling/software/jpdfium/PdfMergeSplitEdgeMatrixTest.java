package stirling.software.jpdfium;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentCatalog;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDDestinationNameTreeNode;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.model.StorageOptions;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.QpdfLib;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Structural edge matrix for merge/split: rotation, mixed boxes (incl */
class PdfMergeSplitEdgeMatrixTest {

    private static final StorageOptions FILE_ONLY = StorageOptions.builder().file().build();
    private static final StorageOptions MEMORY_ONLY = StorageOptions.builder().memory().build();


    private static PDPage addPage(PDDocument doc, PDRectangle box, int rotation, String text) throws Exception {
        PDPage page = new PDPage(box);
        doc.addPage(page);
        if (rotation != 0) page.setRotation(rotation);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
            cs.beginText();
            cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 20);
            cs.newLineAtOffset(72, Math.min(box.getHeight() - 72, 700));
            cs.showText(text);
            cs.endText();
        }
        return page;
    }

    private static PDOutlineItem outlineItem(String title, PDPage page) {
        PDOutlineItem item = new PDOutlineItem();
        item.setTitle(title);
        PDPageFitDestination dest = new PDPageFitDestination();
        dest.setPage(page);
        item.setDestination(dest);
        return item;
    }

    private static void addGoToLink(PDPage page, PDDestination dest) throws Exception {
        PDAnnotationLink link = new PDAnnotationLink();
        link.setRectangle(new PDRectangle(72, 600, 200, 20));
        PDActionGoTo action = new PDActionGoTo();
        action.setDestination(dest);
        link.setAction(action);
        page.getAnnotations().add(link);
    }

    private static void addUriLink(PDPage page, String uri) throws Exception {
        PDAnnotationLink link = new PDAnnotationLink();
        link.setRectangle(new PDRectangle(72, 560, 200, 20));
        PDActionURI action = new PDActionURI();
        action.setURI(uri);
        link.setAction(action);
        page.getAnnotations().add(link);
    }

    private static void addField(PDDocument doc, PDAcroForm form, String name, String value, PDPage page)
            throws Exception {
        PDTextField field = new PDTextField(form);
        field.setPartialName(name);
        form.getFields().add(field);
        PDAnnotationWidget widget = field.getWidgets().getFirst();
        widget.setRectangle(new PDRectangle(72, 480, 200, 20));
        widget.setPage(page);
        page.getAnnotations().add(widget);
        field.setValue(value);
    }

    private static PDComplexFileSpecification attachment(PDDocument doc, String name, String content)
            throws Exception {
        PDEmbeddedFile ef = new PDEmbeddedFile(doc, new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
        ef.setSubtype("text/plain");
        PDComplexFileSpecification spec = new PDComplexFileSpecification();
        spec.setFile(name);
        spec.setEmbeddedFile(ef);
        return spec;
    }

    private static byte[] richA() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage p0 = addPage(doc, PDRectangle.LETTER, 90, "A-one");
            PDPage p1 = addPage(doc, PDRectangle.A4, 0, "A-two");
            PDPage p2 = addPage(doc, PDRectangle.LETTER, 270, "A-three");

            p1.getCOSObject().removeItem(COSName.MEDIA_BOX);
            COSArray media = new COSArray();
            media.add(COSNumber.get("0"));
            media.add(COSNumber.get("0"));
            media.add(COSNumber.get("595"));
            media.add(COSNumber.get("842"));
            doc.getDocumentCatalog().getPages().getCOSObject().setItem(COSName.MEDIA_BOX, media);
            p1.setCropBox(new PDRectangle(10, 10, 575, 822));

            doc.getDocumentInformation().setTitle("Alpha Title");
            doc.getDocumentInformation().setAuthor("Ann A");
            PDDocumentCatalog catalog = doc.getDocumentCatalog();
            catalog.setLanguage("en-GB");

            PDDestinationNameTreeNode dests = new PDDestinationNameTreeNode();
            PDPageFitDestination aOnly = new PDPageFitDestination();
            aOnly.setPage(p0);
            PDPageFitDestination shared = new PDPageFitDestination();
            shared.setPage(p2);
            dests.setNames(Map.of("A-only", aOnly, "shared", shared));
            PDEmbeddedFilesNameTreeNode files = new PDEmbeddedFilesNameTreeNode();
            files.setNames(Map.of("a.txt", attachment(doc, "a.txt", "AAA-attachment")));
            PDDocumentNameDictionary names = new PDDocumentNameDictionary(catalog);
            names.setDests(dests);
            names.setEmbeddedFiles(files);
            catalog.setNames(names);

            PDDocumentOutline outline = new PDDocumentOutline();
            catalog.setDocumentOutline(outline);
            PDOutlineItem a1 = outlineItem("A1", p0);
            a1.addLast(outlineItem("A1a", p1));
            outline.addLast(a1);
            outline.addLast(outlineItem("A2", p2));
            PDOutlineItem aExt = new PDOutlineItem();
            aExt.setTitle("A-ext");
            PDActionURI uri = new PDActionURI();
            uri.setURI("https://example.org/a-outline");
            aExt.setAction(uri);
            outline.addLast(aExt);

            PDPageFitDestination toP2 = new PDPageFitDestination();
            toP2.setPage(p2);
            addGoToLink(p0, toP2);
            addGoToLink(p1, new PDNamedDestination("A-only"));
            addUriLink(p2, "https://example.org/a-page");

            PDAcroForm form = new PDAcroForm(doc);
            catalog.setAcroForm(form);
            form.setDefaultResources(new PDResources());
            form.getDefaultResources().put(COSName.getPDFName("Helv"),
                    new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultAppearance("/Helv 10 Tf 0 g");
            addField(doc, form, "Name", "A value", p1);
            addField(doc, form, "OnlyA", "only-a", p0);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** B: 2 pages (rot180 square, wide), colliding "shared"/"Name"/"a.txt" */
    private static byte[] richB() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage p0 = addPage(doc, new PDRectangle(300, 300), 180, "B-one");
            PDPage p1 = addPage(doc, new PDRectangle(1000, 400), 0, "B-two");

            doc.getDocumentInformation().setTitle("Beta Title");
            PDDocumentCatalog catalog = doc.getDocumentCatalog();

            PDDestinationNameTreeNode dests = new PDDestinationNameTreeNode();
            PDPageFitDestination shared = new PDPageFitDestination();
            shared.setPage(p1);
            PDPageFitDestination bOnly = new PDPageFitDestination();
            bOnly.setPage(p0);
            dests.setNames(Map.of("shared", shared, "B-only", bOnly));
            PDEmbeddedFilesNameTreeNode files = new PDEmbeddedFilesNameTreeNode();
            Map<String, PDComplexFileSpecification> attach = new LinkedHashMap<>();
            attach.put("b.txt", attachment(doc, "b.txt", "BBB-attachment"));
            attach.put("a.txt", attachment(doc, "a.txt", "BBB-clash"));
            files.setNames(attach);
            PDDocumentNameDictionary names = new PDDocumentNameDictionary(catalog);
            names.setDests(dests);
            names.setEmbeddedFiles(files);
            catalog.setNames(names);

            PDDocumentOutline outline = new PDDocumentOutline();
            catalog.setDocumentOutline(outline);
            PDOutlineItem b1 = outlineItem("B1", p0);
            b1.addLast(outlineItem("B2", p1));
            outline.addLast(b1);

            PDPageFitDestination toP1 = new PDPageFitDestination();
            toP1.setPage(p1);
            addGoToLink(p0, toP1);
            addGoToLink(p1, new PDNamedDestination("B-only"));
            addGoToLink(p1, new PDNamedDestination("shared"));

            PDAcroForm form = new PDAcroForm(doc);
            catalog.setAcroForm(form);
            form.setDefaultResources(new PDResources());
            form.getDefaultResources().put(COSName.getPDFName("Helv"),
                    new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultAppearance("/Helv 10 Tf 0 g");
            addField(doc, form, "Name", "B value", p0);
            addField(doc, form, "OnlyB", "only-b", p1);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }


    private static Map<String, Integer> namedDests(PDDocument doc) throws Exception {
        PDDocumentNameDictionary names = doc.getDocumentCatalog().getNames();
        if (names == null || names.getDests() == null) return Map.of();
        Map<String, Integer> result = new TreeMap<>();
        for (Map.Entry<String, org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination> e
                : names.getDests().getNames().entrySet()) {
            result.put(e.getKey(), e.getValue() == null ? -2 : e.getValue().retrievePageNumber());
        }
        return result;
    }

    private static Map<String, String> attachments(PDDocument doc) throws Exception {
        PDDocumentNameDictionary names = doc.getDocumentCatalog().getNames();
        if (names == null || names.getEmbeddedFiles() == null) return Map.of();
        Map<String, String> result = new TreeMap<>();
        for (Map.Entry<String, PDComplexFileSpecification> e : names.getEmbeddedFiles().getNames().entrySet()) {
            PDEmbeddedFile ef = e.getValue().getEmbeddedFile();
            result.put(e.getKey(), ef == null ? "<none>"
                    : new String(ef.createInputStream().readAllBytes(), StandardCharsets.UTF_8));
        }
        return result;
    }

    private static Map<String, String> fieldValues(PDAcroForm form) {
        return form == null ? Map.of() : form.getFields().stream()
                .collect(LinkedHashMap::new, (m, f) -> m.put(f.getFullyQualifiedName(), f.getValueAsString()),
                        Map::putAll);
    }

    private static List<String> flattenOutline(PDOutlineItem item, PDDocument doc, List<String> out)
            throws Exception {
        while (item != null) {
            PDDestination dest = item.getDestination();
            int page = dest instanceof PDPageDestination pd ? pd.retrievePageNumber() : -1;
            out.add(item.getTitle() + "@" + page);
            if (item.getFirstChild() != null) flattenOutline(item.getFirstChild(), doc, out);
            item = item.getNextSibling();
        }
        return out;
    }

    private static List<String> outline(PDDocument doc) throws Exception {
        PDDocumentOutline o = doc.getDocumentCatalog().getDocumentOutline();
        if (o == null || o.getFirstChild() == null) return List.of();
        return flattenOutline(o.getFirstChild(), doc, new ArrayList<>());
    }

    private static List<String> links(PDDocument doc, int pageIndex) throws Exception {
        PDPage page = doc.getPage(pageIndex);
        List<String> result = new ArrayList<>();
        Map<String, Integer> dests = namedDests(doc);
        for (PDAnnotation annot : page.getAnnotations()) {
            if (!(annot instanceof PDAnnotationLink link)) continue;
            if (link.getAction() instanceof PDActionURI uri) {
                result.add("uri:" + uri.getURI());
            } else if (link.getAction() instanceof PDActionGoTo gotoAction) {
                PDDestination dest = gotoAction.getDestination();
                if (dest instanceof PDNamedDestination named) {
                    result.add("named:" + named.getNamedDestination() + "->" + dests.get(named.getNamedDestination()));
                } else if (dest instanceof PDPageDestination pd) {
                    result.add("page:" + pd.retrievePageNumber());
                } else {
                    result.add("goto:other");
                }
            } else if (link.getDestination() instanceof PDPageDestination pd) {
                result.add("page:" + pd.retrievePageNumber());
            }
        }
        return result;
    }

    private static List<Integer> rotations(PDDocument doc) {
        List<Integer> result = new ArrayList<>();
        for (PDPage p : doc.getPages()) result.add(p.getRotation());
        return result;
    }

    private static List<String> texts(PDDocument doc) throws Exception {
        PDFTextStripper stripper = new PDFTextStripper();
        List<String> result = new ArrayList<>();
        for (int i = 0; i < doc.getNumberOfPages(); i++) {
            stripper.setStartPage(i + 1);
            stripper.setEndPage(i + 1);
            result.add(stripper.getText(doc).replaceAll("\\s+", ""));
        }
        return result;
    }

    private static void checkMerged(byte[] merged) throws Exception {
        try (PDDocument doc = Loader.loadPDF(merged)) {
            assertEquals(5, doc.getNumberOfPages(), "merged page count 3+2");
            assertEquals(List.of("A-one", "A-two", "A-three", "B-one", "B-two"), texts(doc), "page order/text");
            assertEquals(List.of(90, 0, 270, 180, 0), rotations(doc), "rotations survive merge");
            assertEquals(612f, doc.getPage(0).getMediaBox().getWidth(), 0.5f);
            assertEquals(595f, doc.getPage(1).getMediaBox().getWidth(), 0.5f, "inherited MediaBox width");
            assertEquals(842f, doc.getPage(1).getMediaBox().getHeight(), 0.5f, "inherited MediaBox height");
            assertEquals(575f, doc.getPage(1).getCropBox().getWidth(), 0.5f, "CropBox width");
            assertEquals(300f, doc.getPage(3).getMediaBox().getWidth(), 0.5f);
            assertEquals(1000f, doc.getPage(4).getMediaBox().getWidth(), 0.5f);

            assertEquals(List.of("A1@0", "A1a@1", "A2@2", "A-ext@-1", "B1@3", "B2@4"), outline(doc),
                    "outline titles+hierarchy with remapped page offsets (3+3 outline items)");

            Map<String, Integer> dests = namedDests(doc);
            Map<String, String> fieldsCensus = fieldValues(doc.getDocumentCatalog().getAcroForm());
            Map<String, String> attachmentsCensus = attachments(doc);
            System.out.println("MERGE-SURVIVAL namedDests=" + dests);
            System.out.println("MERGE-SURVIVAL fields=" + fieldsCensus);
            System.out.println("MERGE-SURVIVAL attachments=" + attachmentsCensus);
            assertEquals(Map.of("A-only", 0, "B-only", 3, "shared", 2), dests,
                    "named dests from BOTH inputs survive; collision first-wins (shared=A page2)");

            assertEquals(List.of("page:2"), links(doc, 0), "A explicit link p0->p2");
            assertEquals(List.of("named:A-only->0"), links(doc, 1), "A named link");
            assertEquals(List.of("uri:https://example.org/a-page"), links(doc, 2), "A URI link");
            assertEquals(List.of("page:4"), links(doc, 3), "B explicit link remapped +3");
            assertEquals(List.of("named:B-only->3", "named:shared->2"), links(doc, 4),
                    "B named links remapped; shared resolves first-input");

            PDAcroForm form = doc.getDocumentCatalog().getAcroForm();
            Map<String, String> fields = fieldValues(form);
            assertEquals(Map.of("Name", "A value", "Name+1", "B value", "OnlyA", "only-a", "OnlyB", "only-b"),
                    fields, "2+2 fields survive, collision renamed Name+1");
            Map<String, Integer> widgetPages = new TreeMap<>();
            for (PDField f : form.getFields()) {
                for (PDAnnotationWidget w : f.getWidgets()) {
                    widgetPages.put(f.getFullyQualifiedName(),
                            w.getPage() == null ? -1 : doc.getPages().indexOf(w.getPage()));
                }
            }
            assertEquals(Map.of("Name", 1, "Name+1", 3, "OnlyA", 0, "OnlyB", 4), widgetPages,
                    "field widgets stay on their source pages");

            Map<String, String> attach = attachments(doc);
            assertEquals(Map.of("a.txt", "AAA-attachment", "a.txt+1", "BBB-clash", "b.txt", "BBB-attachment"),
                    attach, "1+2 attachments survive; name collision renamed a.txt+1");

            assertEquals("Alpha Title", doc.getDocumentInformation().getTitle(), "metadata = first input");
            assertEquals("Ann A", doc.getDocumentInformation().getAuthor());
            assertEquals("en-GB", doc.getDocumentCatalog().getLanguage());
        }
    }


    @Test
    void mergeEdgeMatrixFilePath(@TempDir Path tmp) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        assumeTrue(QpdfLib.isMergeFilesSupported(), "needs file-backed qpdf merge symbol");
        Path a = tmp.resolve("a.pdf");
        Path b = tmp.resolve("b.pdf");
        Files.write(a, richA());
        Files.write(b, richB());
        Path out = tmp.resolve("merged.pdf");
        PdfMerge.mergeFilesToFile(List.of(a, b), out, FILE_ONLY);
        checkMerged(Files.readAllBytes(out));
    }

    @Test
    void mergeEdgeMatrixMemoryPath(@TempDir Path tmp) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        assumeTrue(QpdfLib.isMergeSupported(), "needs in-memory qpdf merge symbol");
        Path a = tmp.resolve("a.pdf");
        Path b = tmp.resolve("b.pdf");
        Files.write(a, richA());
        Files.write(b, richB());
        byte[] merged;
        try (PdfDocument doc = PdfMerge.mergeFiles(List.of(a, b), MEMORY_ONLY)) {
            merged = doc.saveBytes();
        }
        checkMerged(merged);
    }

    @Test
    void extractPagesSparseRemapsEverything(@TempDir Path tmp) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        Path src = tmp.resolve("a.pdf");
        Files.write(src, richA());
        byte[] part;
        try (PdfDocument doc = PdfDocument.open(src);
             PdfDocument extracted = PdfSplit.extractPages(doc, Set.of(2, 0), MEMORY_ONLY)) {
            assertEquals(2, extracted.pageCount());
            part = extracted.saveBytes();
        }
        try (PDDocument doc = Loader.loadPDF(part)) {
            assertEquals(List.of("A-one", "A-three"), texts(doc));
            assertEquals(List.of(90, 270), rotations(doc), "rotation survives sparse extract");
            assertEquals(List.of("A1@0", "A2@1"), outline(doc), "A1a (dropped page) removed, offsets remapped");
            assertEquals(Map.of("A-only", 0, "shared", 1), namedDests(doc), "named dests remap to extracted pages");
            assertEquals(List.of("page:1"), links(doc, 0), "explicit link to dropped-relative page remaps 2->1");
            assertEquals(List.of("uri:https://example.org/a-page"), links(doc, 1));
            assertEquals(Map.of("OnlyA", "only-a"), fieldValues(doc.getDocumentCatalog().getAcroForm()),
                    "only field on extracted pages survives (1 of 2)");
            assertEquals(Map.of("a.txt", "AAA-attachment"), attachments(doc), "attachment survives extract");
            assertEquals("Alpha Title", doc.getDocumentInformation().getTitle());
        }
    }

    @Test
    void extractInheritedBoxPageAlone(@TempDir Path tmp) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        assumeTrue(QpdfLib.isExtractFileSupported(), "needs file-backed qpdf extract symbol");
        Path src = tmp.resolve("a.pdf");
        Files.write(src, richA());
        Path out = tmp.resolve("part.pdf");
        PdfSplit.extractPageRangeToFile(src, 1, 1, out, FILE_ONLY);
        try (PDDocument doc = Loader.loadPDF(Files.readAllBytes(out))) {
            assertEquals(1, doc.getNumberOfPages());
            assertEquals(List.of("A-two"), texts(doc));
            assertEquals(595f, doc.getPage(0).getMediaBox().getWidth(), 0.5f,
                    "inherited MediaBox still resolves after extract");
            assertEquals(842f, doc.getPage(0).getMediaBox().getHeight(), 0.5f);
            assertEquals(575f, doc.getPage(0).getCropBox().getWidth(), 0.5f, "CropBox survives");
            assertEquals(Map.of(), namedDests(doc),
                    "named dests to dropped pages are dropped, not nulled/wrong-page");
            assertEquals(Map.of("Name", "A value"), fieldValues(doc.getDocumentCatalog().getAcroForm()));
            assertEquals(Map.of("a.txt", "AAA-attachment"), attachments(doc));
            assertEquals(List.of("named:A-only->null"), links(doc, 0),
                    "link via dropped named dest stays unresolved, never points at a wrong page");
        }

        Path multi = tmp.resolve("multi-part.pdf");
        PdfSplit.extractPageRangesToFiles(src, List.of(new int[] {1, 1}), List.of(multi), FILE_ONLY);
        try (PDDocument doc = Loader.loadPDF(Files.readAllBytes(multi))) {
            assertEquals(Map.of(), namedDests(doc), "multi-range extract drops dests to dropped pages");
            assertEquals(595f, doc.getPage(0).getMediaBox().getWidth(), 0.5f);
            assertEquals(Map.of("a.txt", "AAA-attachment"), attachments(doc));
        }
    }

    @Test
    void splitRangeValidationMatrix(@TempDir Path tmp) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        Path src = tmp.resolve("a.pdf");
        Files.write(src, richA());
        try (PdfDocument doc = PdfDocument.open(src)) {
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPageRange(doc, -1, 0));
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPageRange(doc, 2, 1));
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPageRange(doc, 0, 99));
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPages(doc, Set.of()));
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPages(doc, Set.of(-1)),
                    "negative page index must be rejected, not silently skipped");
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPages(doc, Set.of(99)),
                    "huge page index must be rejected, not silently skipped");
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPages(doc, Set.of(0, -5)));
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.SplitStrategy.everyNPages(0));
            assertThrows(IllegalArgumentException.class, () -> PdfSplit.SplitStrategy.everyNPages(-3));
        }
        Path out = tmp.resolve("part.pdf");
        assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPageRangeToFile(src, -1, 0, out));
        assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPageRangeToFile(src, 0, 99, out));
        assertThrows(IllegalArgumentException.class, () -> PdfSplit.extractPageRangeToFile(src, 2, 1, out));
        assertFalse(Files.exists(out), "rejected ranges must not create output");
    }

    @Test
    void splitByBookmarksParts(@TempDir Path tmp) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(richA())) {
            List<PdfDocument> parts = PdfSplit.split(doc, PdfSplit.SplitStrategy.byBookmarks(), MEMORY_ONLY);
            assertEquals(2, parts.size(), "bookmark split points {0,2} (URI item ignored)");
            List<Integer> counts = new ArrayList<>();
            for (PdfDocument part : parts) {
                counts.add(part.pageCount());
                part.close();
            }
            assertEquals(List.of(2, 1), counts);
        }
    }

    @Test
    void encryptedInputsEmptyUserOkPasswordRefusedCleanly(@TempDir Path tmp) throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        assumeTrue(QpdfLib.isMergeFilesSupported(), "needs file-backed qpdf merge symbol");

        Path b = tmp.resolve("b.pdf");
        Files.write(b, richB());

        Path encEmpty = tmp.resolve("enc-empty.pdf");
        try (PDDocument doc = Loader.loadPDF(richA())) {
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "",
                    new AccessPermission());
            policy.setEncryptionKeyLength(256);
            doc.protect(policy);
            doc.save(encEmpty.toFile());
        }
        Path merged = tmp.resolve("merged-enc-empty.pdf");
        PdfMerge.mergeFilesToFile(List.of(encEmpty, b), merged, FILE_ONLY);
        try (PDDocument doc = Loader.loadPDF(Files.readAllBytes(merged))) {
            assertFalse(doc.isEncrypted(), "merged output of empty-user input is unencrypted");
            assertEquals(5, doc.getNumberOfPages(), "3 encrypted + 2 plain pages survive");
        }

        Path encSecret = tmp.resolve("enc-secret.pdf");
        try (PDDocument doc = Loader.loadPDF(richA())) {
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "secret",
                    new AccessPermission());
            policy.setEncryptionKeyLength(256);
            doc.protect(policy);
            doc.save(encSecret.toFile());
        }
        Path out = tmp.resolve("merged-enc-secret.pdf");
        Files.writeString(out, "sentinel");
        assertThrows(Exception.class, () -> PdfMerge.mergeFilesToFile(List.of(encSecret, b), out, FILE_ONLY),
                "password-protected merge must refuse");
        assertEquals("sentinel", Files.readString(out), "existing output untouched on refusal");
        assertThrows(Exception.class, () -> PdfMerge.mergeFiles(List.of(encSecret, b), FILE_ONLY));
        Path part = tmp.resolve("part-enc-secret.pdf");
        Files.writeString(part, "sentinel");
        assertThrows(Exception.class, () -> PdfSplit.extractPageRangeToFile(encSecret, 0, 0, part, FILE_ONLY));
        assertEquals("sentinel", Files.readString(part), "existing extract output untouched on refusal");
    }
}
