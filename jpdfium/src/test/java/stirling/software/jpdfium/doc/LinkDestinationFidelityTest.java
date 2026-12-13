package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Link annotation destination resolution against a synthetic link-rich PDF:
 * URI actions, GoTo with explicit and named destinations (every fit type,
 * including null XYZ parameters), GoToR and Launch actions.
 *
 * <p>Object numbering mirrors the generator: 1 catalog, 2 pages, 3-5 pages,
 * 6 content, 7-24 link annotations on page 1, 25 font.
 */
class LinkDestinationFidelityTest {

    @TempDir
    Path tmp;

    private PdfDocument openSynth() throws Exception {
        Path pdf = tmp.resolve("links-synth.pdf");
        Files.write(pdf, synthPdf());
        return PdfDocument.open(pdf);
    }

    private static List<PdfLink> linksOnPage1(PdfDocument doc) throws Exception {
        try (PdfPage page = doc.page(0)) {
            return page.links();
        }
    }

    private static void assertDest(PdfLink link, int pageIndex, ViewType viewType, List<Float> params) {
        assertTrue(link.destination().isPresent(), "destination present for " + link);
        PdfDestination d = link.destination().get();
        assertEquals(pageIndex, d.pageIndex(), "destination pageIndex for " + link);
        assertEquals(viewType, d.viewType(), "viewType for " + link);
        assertEquals(params, d.params(), "params for " + link);
    }

    @Test
    void uriActionIsPreserved() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(0);
            assertEquals(ActionType.URI, link.actionType());
            assertTrue(link.isExternal());
            assertEquals(Optional.of("https://example.com/a?x=1&y=2"), link.uri());
            assertEquals(Optional.empty(), link.filePath());
            assertEquals(Optional.empty(), link.destination());
        }
    }

    @Test
    void explicitXyzGoToPreservesZoom() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(1);
            assertEquals(ActionType.GOTO, link.actionType());
            assertTrue(link.isInternal());
            assertEquals(1, link.pageIndex());
            assertDest(link, 1, ViewType.XYZ, List.of(100f, 700f, 2.5f));
            PdfDestination d = link.destination().get();
            assertEquals(Optional.of(100f), d.x());
            assertEquals(Optional.of(700f), d.y());
            assertEquals(Optional.of(2.5f), d.zoom());
        }
    }

    @Test
    void explicitFitDestPreservesNoParams() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(2);
            assertEquals(2, link.pageIndex());
            assertDest(link, 2, ViewType.FIT, List.of());
        }
    }

    @Test
    void namedGoToViaActionResolvesDestination() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(3);
            assertEquals(1, link.pageIndex());
            assertDest(link, 1, ViewType.FIT_H, List.of(500f));
            assertEquals(Optional.of(500f), link.destination().get().y());
            // The name of an action-referenced named destination cannot be
            // read back through PDFium's public API; the resolved
            // destination above is what the model preserves.
            assertEquals(Optional.empty(), link.namedDestination());
        }
    }

    @Test
    void namedDestEntryPreservesName() throws Exception {
        try (PdfDocument doc = openSynth()) {
            List<PdfLink> links = linksOnPage1(doc);

            // /Dest /chap2 (name object, catalog /Dests dictionary)
            PdfLink byName = links.get(4);
            assertEquals(Optional.of("chap2"), byName.namedDestination());
            assertEquals(2, byName.pageIndex());
            assertDest(byName, 2, ViewType.FIT_V, List.of(200f));
            assertEquals(Optional.of(200f), byName.destination().get().x());

            // /Dest (chap3) (string, name tree)
            PdfLink byString = links.get(5);
            assertEquals(Optional.of("chap3"), byString.namedDestination());
            assertEquals(2, byString.pageIndex());
            assertDest(byString, 2, ViewType.XYZ, xyzNulls());
            assertEquals(Optional.empty(), byString.destination().get().x());
            assertEquals(Optional.empty(), byString.destination().get().y());
            assertEquals(Optional.of(0f), byString.destination().get().zoom());
        }
    }

    private static List<Float> xyzNulls() {
        List<Float> params = new ArrayList<>();
        params.add(null);
        params.add(null);
        params.add(0f);
        return params;
    }

    @Test
    void remoteGoToKeepsFileAndRemotePageOutOfInternalIndex() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(6);
            assertEquals(ActionType.REMOTE_GOTO, link.actionType());
            assertTrue(link.isRemote());
            assertFalse(link.isInternal());
            assertEquals(-1, link.pageIndex(), "remote page must not leak into the in-document pageIndex");
            assertEquals(Optional.of("other.pdf"), link.filePath());
            // Explicit numeric remote destination: pageIndex is in the remote file.
            assertDest(link, 1, ViewType.FIT_H, List.of(300f));
        }
    }

    @Test
    void launchPreservesFilePath() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(7);
            assertEquals(ActionType.LAUNCH, link.actionType());
            assertEquals(Optional.of("docs\\readme.txt"), link.filePath());
            assertEquals(Optional.empty(), link.destination());
            assertEquals(-1, link.pageIndex());
        }
    }

    @Test
    void fitRectangleAndBoundedFitsPreserveParams() throws Exception {
        try (PdfDocument doc = openSynth()) {
            List<PdfLink> links = linksOnPage1(doc);

            PdfLink fitR = links.get(8);
            assertEquals(0, fitR.pageIndex());
            assertDest(fitR, 0, ViewType.FIT_R, List.of(10f, 20f, 300f, 400f));
            assertEquals(Optional.of(10f), fitR.destination().get().x());
            assertEquals(Optional.of(20f), fitR.destination().get().y());
            assertEquals(Optional.empty(), fitR.destination().get().zoom());

            PdfLink fitBH = links.get(9);
            assertDest(fitBH, 1, ViewType.FIT_BH, List.of(600f));
            assertEquals(Optional.of(600f), fitBH.destination().get().y());

            PdfLink fitBV = links.get(16);
            assertDest(fitBV, 1, ViewType.FIT_BV, List.of(42f));
            assertEquals(Optional.of(42f), fitBV.destination().get().x());

            PdfLink fitB = links.get(17);
            assertDest(fitB, 2, ViewType.FIT_B, List.of());
        }
    }

    @Test
    void destEntryWinsOverGoToActionWhenBothPresent() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(11);
            assertEquals(1, link.pageIndex());
            assertDest(link, 1, ViewType.FIT, List.of());
        }
    }

    @Test
    void unresolvedAndDegenerateLinksHaveNoDestination() throws Exception {
        try (PdfDocument doc = openSynth()) {
            List<PdfLink> links = linksOnPage1(doc);
            assertEquals(18, links.size());

            PdfLink missingNamed = links.get(12);
            assertEquals(ActionType.GOTO, missingNamed.actionType());
            assertEquals(-1, missingNamed.pageIndex());
            assertEquals(Optional.empty(), missingNamed.destination());

            PdfLink noAction = links.get(13);
            assertEquals(ActionType.UNSUPPORTED, noAction.actionType());
            assertEquals(Optional.empty(), noAction.destination());

            // Remote named destination: file is preserved, destination cannot
            // be resolved against this document.
            PdfLink remoteNamed = links.get(15);
            assertEquals(ActionType.REMOTE_GOTO, remoteNamed.actionType());
            assertEquals(Optional.of("other2.pdf"), remoteNamed.filePath());
            assertEquals(Optional.empty(), remoteNamed.destination());
        }
    }

    @Test
    void xyzNullParametersArePreserved() throws Exception {
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(14);
            List<Float> expected = new ArrayList<>();
            expected.add(null);
            expected.add(250f);
            expected.add(null);
            assertDest(link, 2, ViewType.XYZ, expected);
            assertEquals(Optional.empty(), link.destination().get().x());
            assertEquals(Optional.of(250f), link.destination().get().y());
            assertEquals(Optional.empty(), link.destination().get().zoom());
        }
    }

    @Test
    void paOnlyUriIsNotAnActionInPdfium() throws Exception {
        // PDFium (like MuPDF) ignores a /PA-only URI action; PDFBox exposes
        // it separately as the previous URI. Documented limitation, locked
        // here so a PDFium behaviour change is noticed deliberately.
        try (PdfDocument doc = openSynth()) {
            PdfLink link = linksOnPage1(doc).get(10);
            assertEquals(ActionType.UNSUPPORTED, link.actionType());
            assertEquals(Optional.empty(), link.uri());
        }
    }

    @Test
    void namedDestinationsMapParametersSemantically() throws Exception {
        try (PdfDocument doc = openSynth()) {
            List<NamedDestination> dests = PdfNamedDestinations.list(doc.rawHandleForRead());
            assertEquals(10, dests.size());

            NamedDestination chap1 = PdfNamedDestinations.find(doc.rawHandleForRead(), "chap1");
            assertFalse(chap1.x() == 500f, "FitH parameter is the top (y), not x");
            assertEquals(500f, chap1.y(), 0.001f);
            assertEquals(ViewType.FIT_H, chap1.viewType());
            assertEquals(List.of(500f), chap1.params());

            NamedDestination chap5 = PdfNamedDestinations.find(doc.rawHandleForRead(), "chap5");
            assertEquals(ViewType.FIT_R, chap5.viewType());
            assertEquals(List.of(1f, 2f, 3f, 4f), chap5.params());
            assertEquals(1f, chap5.x(), 0.001f);
            assertEquals(2f, chap5.y(), 0.001f);
            assertEquals(0f, chap5.zoom(), 0.001f);

            NamedDestination chap6 = PdfNamedDestinations.find(doc.rawHandleForRead(), "chap6");
            assertEquals(123f, chap6.y(), 0.001f);

            NamedDestination chap2 = PdfNamedDestinations.find(doc.rawHandleForRead(), "chap2");
            assertEquals(200f, chap2.x(), 0.001f);
            assertEquals(2, chap2.pageIndex());

            NamedDestination chap3 = PdfNamedDestinations.find(doc.rawHandleForRead(), "chap3");
            assertEquals(xyzNulls(), chap3.params());
            assertEquals(Optional.empty(), chap3.destination().x());
            assertEquals(Optional.of(0f), chap3.destination().zoom());

            NamedDestination chapZ = PdfNamedDestinations.find(doc.rawHandleForRead(), "chapZ");
            assertEquals(11f, chapZ.x(), 0.001f);
            assertEquals(22f, chapZ.y(), 0.001f);
            assertEquals(0.5f, chapZ.zoom(), 0.001f);

            assertNull(PdfNamedDestinations.find(doc.rawHandleForRead(), "no-such-dest"));
        }
    }

    @Test
    void legacyConstructorsStillWork() {
        PdfLink legacy = new PdfLink(null, -1, Optional.empty(), ActionType.URI);
        assertEquals(Optional.empty(), legacy.filePath());
        assertEquals(Optional.empty(), legacy.destination());
        assertEquals(Optional.empty(), legacy.namedDestination());

        NamedDestination legacyDest = new NamedDestination("n", 0, 1f, 2f, 3f, ViewType.XYZ);
        assertEquals(List.of(1f, 2f, 3f), legacyDest.params());
        assertEquals(Optional.of(1f), legacyDest.destination().x());
    }

    // --- synthetic PDF builder (mirrors subagents probe generator) ---

    private static byte[] synthPdf() {
        List<String> annots = List.of(
            "/A << /S /URI /URI (https://example.com/a?x=1&y=2) >>",
            "/A << /S /GoTo /D [4 0 R /XYZ 100 700 2.5] >>",
            "/Dest [5 0 R /Fit]",
            "/A << /S /GoTo /D (chap1) >>",
            "/Dest /chap2",
            "/Dest (chap3)",
            "/A << /S /GoToR /F (other.pdf) /D [1 /FitH 300] /NewWindow true >>",
            "/A << /S /Launch /F (docs\\\\readme.txt) >>",
            "/Dest [3 0 R /FitR 10 20 300 400]",
            "/A << /S /GoTo /D [4 0 R /FitBH 600] >>",
            "/PA << /S /URI /URI (https://example.com/pa-only) >>",
            "/Dest [4 0 R /Fit] /A << /S /GoTo /D [5 0 R /XYZ 1 2 3] >>",
            "/A << /S /GoTo /D (no-such-dest) >>",
            "",
            "/A << /S /GoTo /D [5 0 R /XYZ null 250 null] >>",
            "/A << /S /GoToR /F (other2.pdf) /D (remote-chap) >>",
            "/Dest [4 0 R /FitBV 42]",
            "/A << /S /GoTo /D [5 0 R /FitB] >>"
        );
        List<String> bodies = new ArrayList<>();
        bodies.add("<< /Type /Catalog /Pages 2 0 R "
            + "/Names << /Dests << /Names [(chap1) [4 0 R /FitH 500] (chap3) [5 0 R /XYZ null null 0] "
            + "(chap4) [5 0 R /Fit] (chap5) [4 0 R /FitR 1 2 3 4] (chap6) [4 0 R /FitBH 123] "
            + "(chap7) [4 0 R /FitV 77] (chap8) [5 0 R /FitBV 88] (chap9) [5 0 R /FitB] "
            + "(chapZ) [3 0 R /XYZ 11 22 0.5]] >> >> "
            + "/Dests << /chap2 [5 0 R /FitV 200] >> >>");
        bodies.add("<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>");
        StringBuilder annotRefs = new StringBuilder();
        for (int i = 0; i < annots.size(); i++) annotRefs.append(7 + i).append(" 0 R ");
        bodies.add(page("/Annots [" + annotRefs + "]"));
        bodies.add(page(""));
        bodies.add(page(""));
        String content = "BT /F1 12 Tf 100 750 Td (links) Tj ET";
        bodies.add("<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream");
        for (int i = 0; i < annots.size(); i++) {
            int y = 700 - i * 40;
            bodies.add("<< /Type /Annot /Subtype /Link /Rect [100 " + y + " 320 " + (y + 20)
                + "] /Border [0 0 0] " + annots.get(i) + " >>");
        }
        bodies.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");

        StringBuilder out = new StringBuilder("%PDF-1.7\n");
        List<Integer> offsets = new ArrayList<>();
        offsets.add(0);
        for (int i = 0; i < bodies.size(); i++) {
            offsets.add(out.length());
            out.append(i + 1).append(" 0 obj\n").append(bodies.get(i)).append("\nendobj\n");
        }
        int xref = out.length();
        int n = bodies.size() + 1;
        out.append("xref\n0 ").append(n).append("\n0000000000 65535 f \n");
        for (int i = 1; i < n; i++) out.append(String.format("%010d 00000 n \n", offsets.get(i)));
        out.append("trailer\n<< /Size ").append(n).append(" /Root 1 0 R >>\nstartxref\n")
           .append(xref).append("\n%%EOF\n");
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String page(String extra) {
        return "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 6 0 R "
            + "/Resources << /Font << /F1 25 0 R >> >> " + extra + " >>";
    }
}
