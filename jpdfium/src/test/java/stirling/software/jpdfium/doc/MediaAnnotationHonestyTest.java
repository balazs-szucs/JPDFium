package stirling.software.jpdfium.doc;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationSound;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationUnknown;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.model.RenderQuality;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.text.PdfTextExtractor;

import java.awt.image.BufferedImage;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Sound/Movie/RichMedia annotations synthesised with PDFBox: JPDFium must enumerate them
 * truthfully, render only their poster appearances without crashing, keep their contents
 * and media payloads out of page-text extraction, and never pretend to create, play,
 * flatten or exchange media it cannot carry.
 *
 * <p>Fixture (one page, 612x792pt, page text {@code PAGE TEXT ALPHA}): a Sound, a Movie and
 * a RichMedia annotation with a poster appearance and a contents marker, the same three
 * bare (no appearance, no media payload), and a Text annotation as control.
 */
class MediaAnnotationHonestyTest {

    private static Path synth;

    @BeforeAll
    static void loadNative() throws Exception {
        NativeLoader.ensureLoaded();
        synth = synthesise();
    }

    private static void assumeFull() {
        assumeTrue(NativeRuntime.isFull(), "requires the full native build");
    }

    private static Path copyOfSynth() throws Exception {
        Path copy = Files.createTempFile("fd482-copy-", ".pdf");
        Files.copy(synth, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return copy;
    }

    // --- PDFBox synthesis ---------------------------------------------------

    private static PDAppearanceDictionary poster(PDDocument doc, float w, float h,
                                                  float r, float g, float b, String label) throws Exception {
        PDAppearanceStream ap = new PDAppearanceStream(doc);
        ap.setBBox(new PDRectangle(0, 0, w, h));
        ap.setResources(new PDResources());
        try (PDPageContentStream cs = new PDPageContentStream(doc, ap)) {
            cs.setNonStrokingColor(r, g, b);
            cs.addRect(0, 0, w, h);
            cs.fill();
            cs.setNonStrokingColor(1, 1, 1);
            cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 10);
            cs.beginText();
            cs.newLineAtOffset(4, h / 2 - 3);
            cs.showText(label);
            cs.endText();
        }
        PDAppearanceDictionary ad = new PDAppearanceDictionary();
        ad.setNormalAppearance(ap);
        return ad;
    }

    private static PDAnnotationUnknown rawAnnot(String subtype) {
        COSDictionary dict = new COSDictionary();
        dict.setItem(COSName.TYPE, COSName.getPDFName("Annot"));
        dict.setItem(COSName.SUBTYPE, COSName.getPDFName(subtype));
        return new PDAnnotationUnknown(dict);
    }

    private static Path synthesise() throws Exception {
        Path out = Files.createTempFile("fd482-media-", ".pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.beginText();
                cs.newLineAtOffset(72, 720);
                cs.showText("PAGE TEXT ALPHA");
                cs.endText();
            }

            // Sound with poster appearance and a minimal /Sound stream.
            // (PDFBox's own sound appearance handler is a no-op, so the poster is manual.)
            PDAnnotationSound sound = new PDAnnotationSound();
            sound.setRectangle(new PDRectangle(72, 600, 120, 40));
            sound.setContents("SOUND_CONTENTS_MARKER");
            sound.setTitlePopup("Sound Author");
            sound.setPrinted(true);
            sound.setAppearance(poster(doc, 120, 40, 1, 0, 0, "SOUND POSTER"));
            COSStream sndStream = doc.getDocument().createCOSStream();
            sndStream.setItem(COSName.TYPE, COSName.getPDFName("Sound"));
            sndStream.setItem(COSName.getPDFName("Encoding"), COSName.getPDFName("Raw"));
            sndStream.setItem(COSName.getPDFName("BitsPerSample"), org.apache.pdfbox.cos.COSInteger.get(8));
            sndStream.setItem(COSName.getPDFName("Channels"), org.apache.pdfbox.cos.COSInteger.get(1));
            sndStream.setItem(COSName.getPDFName("Rate"), org.apache.pdfbox.cos.COSInteger.get(8000));
            try (OutputStream os = sndStream.createOutputStream()) {
                os.write(new byte[]{1, 2, 3, 4});
            }
            sound.getCOSObject().setItem(COSName.getPDFName("Sound"), new COSObject(sndStream));
            page.getAnnotations().add(sound);

            // Bare Sound: no appearance, no /Sound stream.
            PDAnnotationSound soundBare = new PDAnnotationSound();
            soundBare.setRectangle(new PDRectangle(72, 540, 120, 40));
            soundBare.setContents("SOUND_BARE_MARKER");
            soundBare.setPrinted(true);
            page.getAnnotations().add(soundBare);

            // Movie with poster and a minimal /Movie dictionary.
            PDAnnotationUnknown movie = rawAnnot("Movie");
            movie.setRectangle(new PDRectangle(72, 440, 140, 50));
            movie.setContents("MOVIE_CONTENTS_MARKER");
            movie.setPrinted(true);
            movie.setAppearance(poster(doc, 140, 50, 0, 0, 1, "MOVIE POSTER"));
            COSDictionary movieDict = new COSDictionary();
            movieDict.setItem(COSName.TYPE, COSName.getPDFName("Movie"));
            COSDictionary fileSpec = new COSDictionary();
            fileSpec.setItem(COSName.TYPE, COSName.FILESPEC);
            fileSpec.setItem(COSName.getPDFName("F"), new COSString("clip.mp4"));
            fileSpec.setItem(COSName.getPDFName("UF"), new COSString("clip.mp4"));
            movieDict.setItem(COSName.F, new COSObject(fileSpec));
            movieDict.setItem(COSName.getPDFName("Activation"), COSName.getPDFName("Auto"));
            movie.getCOSObject().setItem(COSName.getPDFName("Movie"), new COSObject(movieDict));
            page.getAnnotations().add(movie);

            // Bare Movie.
            PDAnnotationUnknown movieBare = rawAnnot("Movie");
            movieBare.setRectangle(new PDRectangle(72, 380, 140, 50));
            movieBare.setContents("MOVIE_BARE_MARKER");
            movieBare.setPrinted(true);
            page.getAnnotations().add(movieBare);

            // RichMedia with poster and minimal content/configuration dictionaries.
            PDAnnotationUnknown rich = rawAnnot("RichMedia");
            rich.setRectangle(new PDRectangle(72, 280, 140, 50));
            rich.setContents("RICHMEDIA_CONTENTS_MARKER");
            rich.setPrinted(true);
            rich.setAppearance(poster(doc, 140, 50, 0, 0.6f, 0, "RICH POSTER"));
            COSStream asset = doc.getDocument().createCOSStream();
            try (OutputStream os = asset.createOutputStream()) {
                os.write("FAKEFLASH".getBytes(StandardCharsets.UTF_8));
            }
            COSDictionary assets = new COSDictionary();
            assets.setItem(COSName.getPDFName("clip.swf"), new COSObject(asset));
            COSDictionary config = new COSDictionary();
            config.setItem(COSName.TYPE, COSName.getPDFName("RichMediaConfiguration"));
            config.setItem(COSName.SUBTYPE, COSName.getPDFName("Flash"));
            COSArray configs = new COSArray();
            configs.add(new COSObject(config));
            COSDictionary content = new COSDictionary();
            content.setItem(COSName.getPDFName("Assets"), new COSObject(assets));
            content.setItem(COSName.getPDFName("Configurations"), configs);
            rich.getCOSObject().setItem(COSName.getPDFName("RichMediaContent"), new COSObject(content));
            COSDictionary activation = new COSDictionary();
            activation.setItem(COSName.getPDFName("Condition"), COSName.getPDFName("XA"));
            activation.setItem(COSName.getPDFName("AA"), COSName.getPDFName("PO"));
            rich.getCOSObject().setItem(COSName.getPDFName("Activations"), new COSObject(activation));
            page.getAnnotations().add(rich);

            // Bare RichMedia.
            PDAnnotationUnknown richBare = rawAnnot("RichMedia");
            richBare.setRectangle(new PDRectangle(72, 220, 140, 50));
            richBare.setContents("RICHMEDIA_BARE_MARKER");
            richBare.setPrinted(true);
            page.getAnnotations().add(richBare);

            // Text control.
            PDAnnotationText text = new PDAnnotationText();
            text.setRectangle(new PDRectangle(300, 600, 30, 30));
            text.setContents("TEXT_CONTENTS_MARKER");
            text.setTitlePopup("Text Author");
            text.setPrinted(true);
            text.constructAppearances(doc);
            page.getAnnotations().add(text);

            doc.save(out.toFile());
        }
        return out;
    }

    // --- helpers ------------------------------------------------------------

    private static int nonWhite(BufferedImage img, int x0, int y0, int x1, int y1) {
        int n = 0;
        for (int y = Math.max(0, y0); y < Math.min(img.getHeight(), y1); y++) {
            for (int x = Math.max(0, x0); x < Math.min(img.getWidth(), x1); x++) {
                int rgb = img.getRGB(x, y);
                if ((rgb & 0xFFFFFF) != 0xFFFFFF) n++;
            }
        }
        return n;
    }

    /** Non-white pixel count inside a PDF rect (origin bottom-left) at 72dpi on a 612x792 page. */
    private static int nonWhiteInPdfRect(BufferedImage img, float px, float py, float pw, float ph) {
        int x0 = (int) px;
        int x1 = (int) (px + pw);
        int yTop = (int) (792 - (py + ph));
        int yBottom = (int) (792 - py);
        return nonWhite(img, x0, yTop, x1, yBottom);
    }

    private static long countOccurrences(String haystack, String needle) {
        long n = 0;
        int i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            n++;
            i += needle.length();
        }
        return n;
    }

    private static List<Annotation> mediaOf(List<Annotation> annots) {
        return annots.stream().filter(Annotation::isMedia).toList();
    }

    // --- tests --------------------------------------------------------------

    @Test
    void annotationTypeTagsAndMediaFlag() {
        assertEquals("sound", AnnotationType.SOUND.xfdfTag());
        assertEquals("Sound", AnnotationType.SOUND.fdfName());
        assertEquals("movie", AnnotationType.MOVIE.xfdfTag());
        assertEquals("Movie", AnnotationType.MOVIE.fdfName());
        assertEquals("richmedia", AnnotationType.RICH_MEDIA.xfdfTag());
        assertEquals("RichMedia", AnnotationType.RICH_MEDIA.fdfName());
        for (AnnotationType t : List.of(AnnotationType.SOUND, AnnotationType.MOVIE, AnnotationType.RICH_MEDIA)) {
            assertTrue(t.isMedia(), t.name());
            assertEquals(t, AnnotationType.fromXfdfTag(t.xfdfTag()), t.name());
            assertEquals(t, AnnotationType.fromFdfName(t.fdfName()), t.name());
        }
        assertFalse(AnnotationType.TEXT.isMedia());
        assertFalse(AnnotationType.SCREEN.isMedia());
    }

    @Test
    void enumeratedWithTruthfulTypesRectsAndContents() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(synth); PdfPage page = doc.page(0)) {
            List<Annotation> annots = page.annotations();
            assertEquals(7, annots.size());
            List<AnnotationType> expected = List.of(
                    AnnotationType.SOUND, AnnotationType.SOUND,
                    AnnotationType.MOVIE, AnnotationType.MOVIE,
                    AnnotationType.RICH_MEDIA, AnnotationType.RICH_MEDIA,
                    AnnotationType.TEXT);
            assertEquals(expected, annots.stream().map(Annotation::type).toList());

            // Rects and contents are exactly the synthesised ones for the media annotations.
            assertEquals(new Rect(72, 600, 120, 40), annots.get(0).rect());
            assertEquals(new Rect(72, 540, 120, 40), annots.get(1).rect());
            assertEquals(new Rect(72, 440, 140, 50), annots.get(2).rect());
            assertEquals(new Rect(72, 380, 140, 50), annots.get(3).rect());
            assertEquals(new Rect(72, 280, 140, 50), annots.get(4).rect());
            assertEquals(new Rect(72, 220, 140, 50), annots.get(5).rect());
            List<String> markers = List.of(
                    "SOUND_CONTENTS_MARKER", "SOUND_BARE_MARKER",
                    "MOVIE_CONTENTS_MARKER", "MOVIE_BARE_MARKER",
                    "RICHMEDIA_CONTENTS_MARKER", "RICHMEDIA_BARE_MARKER",
                    "TEXT_CONTENTS_MARKER");
            for (int i = 0; i < markers.size(); i++) {
                assertEquals(java.util.Optional.of(markers.get(i)), annots.get(i).contents(), "contents[" + i + "]");
                assertTrue(annots.get(i).isPrintable(), "printable[" + i + "]");
            }
            assertEquals(6, mediaOf(annots).size());
            assertFalse(annots.get(6).isMedia());
        }

        try (PdfDocument doc = PdfDocument.open(synth)) {
            var stats = PdfAnnotationStats.analyze(doc);
            assertEquals(7, stats.totalCount());
            assertEquals(2, stats.countByType().get(AnnotationType.SOUND));
            assertEquals(2, stats.countByType().get(AnnotationType.MOVIE));
            assertEquals(2, stats.countByType().get(AnnotationType.RICH_MEDIA));
            assertEquals(1, stats.countByType().get(AnnotationType.TEXT));

            var analytics = PdfAnalytics.analyze(doc);
            assertEquals(7, analytics.annotationCount());
            assertEquals(2, analytics.annotationBreakdown().get(AnnotationType.SOUND));
            assertEquals(2, analytics.annotationBreakdown().get(AnnotationType.MOVIE));
            assertEquals(2, analytics.annotationBreakdown().get(AnnotationType.RICH_MEDIA));
        }
    }

    @Test
    void renderShowsPosterAppearancesOnlyAndNeverCrashes() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(synth); PdfPage page = doc.page(0)) {
            BufferedImage img = page.renderImage(72, RenderQuality.SCREEN);
            assertNotNull(img);
            // Poster appearances are drawn as static images; nothing is "played".
            assertTrue(nonWhiteInPdfRect(img, 72, 600, 120, 40) > 1000, "sound poster should render");
            assertTrue(nonWhiteInPdfRect(img, 72, 440, 140, 50) > 1000, "movie poster should render");
            assertTrue(nonWhiteInPdfRect(img, 72, 280, 140, 50) > 1000, "richmedia poster should render");
            // Bare media annotations draw nothing.
            assertEquals(0, nonWhiteInPdfRect(img, 72, 540, 120, 40), "bare sound");
            assertEquals(0, nonWhiteInPdfRect(img, 72, 380, 140, 50), "bare movie");
            assertEquals(0, nonWhiteInPdfRect(img, 72, 220, 140, 50), "bare richmedia");

            // Appearance presence reporting is truthful for posters vs bare media.
            assertTrue(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandle(), 0, 0), "sound poster AP");
            assertFalse(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandle(), 1, 0), "bare sound AP");
            assertTrue(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandle(), 2, 0), "movie poster AP");
            assertFalse(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandle(), 3, 0), "bare movie AP");
            assertTrue(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandle(), 4, 0), "richmedia poster AP");
            assertFalse(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandle(), 5, 0), "bare richmedia AP");
        }
    }

    @Test
    void generateAppearanceOnBareMediaFailsHonestly() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(copyOfSynth()); PdfPage page = doc.page(0)) {
            // No appearance can be synthesised for bare Sound/Movie/RichMedia annotations.
            assertThrows(JPDFiumException.class,
                    () -> EmbedPdfAnnotations.generateAppearance(page.rawHandle(), 5));
            assertThrows(JPDFiumException.class,
                    () -> EmbedPdfAnnotations.generateAppearance(page.rawHandle(), 1));
        }
    }

    @Test
    void pageTextExtractionContainsPageTextOnly() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(synth)) {
            String text = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertTrue(text.contains("PAGE TEXT ALPHA"), text);
            for (String marker : List.of(
                    "SOUND_CONTENTS_MARKER", "SOUND_BARE_MARKER",
                    "MOVIE_CONTENTS_MARKER", "MOVIE_BARE_MARKER",
                    "RICHMEDIA_CONTENTS_MARKER", "RICHMEDIA_BARE_MARKER",
                    "TEXT_CONTENTS_MARKER", "SOUND POSTER", "MOVIE POSTER", "RICH POSTER")) {
                assertFalse(text.contains(marker), "page text must not contain annot marker: " + marker);
            }
        }
    }

    @Test
    void jsonExportCarriesContentsAndCorrectRects() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(synth)) {
            var data = PdfAnnotationExporter.export(doc);
            assertEquals(7, data.size());

            var sound = data.get(0);
            assertEquals("SOUND", sound.type());
            assertEquals(72f, sound.left(), 0.001f);
            assertEquals(600f, sound.bottom(), 0.001f);
            assertEquals(192f, sound.right(), 0.001f);
            assertEquals(640f, sound.top(), 0.001f);
            assertEquals("SOUND_CONTENTS_MARKER", sound.contents());

            assertEquals("MOVIE", data.get(2).type());
            assertEquals(440f, data.get(2).bottom(), 0.001f);
            assertEquals(490f, data.get(2).top(), 0.001f);
            assertEquals("MOVIE_CONTENTS_MARKER", data.get(2).contents());

            assertEquals("RICH_MEDIA", data.get(4).type());
            assertEquals(280f, data.get(4).bottom(), 0.001f);
            assertEquals(330f, data.get(4).top(), 0.001f);
            assertEquals("RICHMEDIA_CONTENTS_MARKER", data.get(4).contents());
            assertEquals("TEXT_CONTENTS_MARKER", data.get(6).contents());

            String json = PdfAnnotationExporter.exportJson(doc);
            assertTrue(json.contains("\"type\":\"RICH_MEDIA\""), json);
            assertTrue(json.contains("\"contents\":\"MOVIE_BARE_MARKER\""), json);
            assertTrue(json.contains("\"rect\":[72.0,600.0,192.0,640.0]"), json);
        }
    }

    @Test
    void jsonImportCreatesOnlyWhatPdfiumCanCreate() throws Exception {
        assumeFull();
        List<PdfAnnotationExporter.AnnotationData> data;
        Annotation textOriginal;
        try (PdfDocument doc = PdfDocument.open(synth)) {
            data = PdfAnnotationExporter.export(doc);
            try (PdfPage page = doc.page(0)) {
                textOriginal = page.annotations().get(6);
            }
        }
        try (PdfDocument target = PdfDocument.open(copyOfSynth())) {
            int created = PdfAnnotationExporter.importAnnotations(target, data);
            // Only the Text control can be created; the six media annotations are
            // skipped by the native create call and are not pretended into existence.
            assertEquals(1, created);
            try (PdfPage page = target.page(0)) {
                var annots = page.annotations();
                assertEquals(6, mediaOf(annots).size());
                var texts = annots.stream().filter(a -> a.type() == AnnotationType.TEXT).toList();
                assertEquals(2, texts.size(), annots.toString());
                var imported = texts.get(1);
                assertEquals(textOriginal.rect(), imported.rect());
                assertEquals(java.util.Optional.of("TEXT_CONTENTS_MARKER"), imported.contents());
            }
        }
    }

    @Test
    void xfdfExportIncludesEveryMediaAnnotation() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(synth)) {
            String xfdf = PdfAnnotationExchange.exportXfdf(doc);
            assertEquals(2, countOccurrences(xfdf, "<sound "), xfdf);
            assertEquals(2, countOccurrences(xfdf, "<movie "), xfdf);
            assertEquals(2, countOccurrences(xfdf, "<richmedia "), xfdf);
            assertEquals(1, countOccurrences(xfdf, "<text "), xfdf);
            // Rects are written left,bottom,right,top (never inverted).
            assertTrue(xfdf.contains("rect=\"72.0,600.0,192.0,640.0\""), xfdf);
            assertTrue(xfdf.contains("rect=\"72.0,440.0,212.0,490.0\""), xfdf);
            assertTrue(xfdf.contains("SOUND_CONTENTS_MARKER"), xfdf);
            assertTrue(xfdf.contains("MOVIE_CONTENTS_MARKER"), xfdf);
            assertTrue(xfdf.contains("RICHMEDIA_CONTENTS_MARKER"), xfdf);
        }
    }

    @Test
    void xfdfImportWarnsInsteadOfPretendingMediaWasImported() throws Exception {
        assumeFull();
        String xfdf;
        Annotation textOriginal;
        try (PdfDocument doc = PdfDocument.open(synth)) {
            xfdf = PdfAnnotationExchange.exportXfdf(doc);
            try (PdfPage page = doc.page(0)) {
                textOriginal = page.annotations().get(6);
            }
        }
        try (PdfDocument target = PdfDocument.open(copyOfSynth())) {
            var result = PdfAnnotationExchange.importXfdf(target, xfdf);
            assertEquals(1, result.annotationsImported(), result.toString());
            String warnings = String.join("\n", result.warnings());
            assertTrue(warnings.contains("SOUND"), warnings);
            assertTrue(warnings.contains("MOVIE"), warnings);
            assertTrue(warnings.contains("RICH_MEDIA"), warnings);
            try (PdfPage page = target.page(0)) {
                var annots = page.annotations();
                assertEquals(6, mediaOf(annots).size());
                var texts = annots.stream().filter(a -> a.type() == AnnotationType.TEXT).toList();
                assertEquals(2, texts.size(), annots.toString());
                // The imported Text annotation keeps a sane, positive-height rect.
                assertEquals(textOriginal.rect(), texts.get(1).rect());
                assertEquals(java.util.Optional.of("TEXT_CONTENTS_MARKER"), texts.get(1).contents());
            }
        }
    }

    @Test
    void handWrittenMediaXfdfIsNotSilentlyIgnored() throws Exception {
        assumeFull();
        String hand = """
                <?xml version="1.0" encoding="UTF-8"?>
                <xfdf xmlns="http://ns.adobe.com/xfdf/"><annots>
                <movie page="0" rect="10,10,90,40" color="#0000FF"><contents-richtext>MOVIE_XFDF_MARKER</contents-richtext></movie>
                <richmedia page="0" rect="10,60,90,40"><contents-richtext>RICH_XFDF_MARKER</contents-richtext></richmedia>
                <sound page="0" rect="10,110,90,40"><contents-richtext>SOUND_XFDF_MARKER</contents-richtext></sound>
                </annots></xfdf>
                """;
        try (PdfDocument target = PdfDocument.open(copyOfSynth())) {
            var result = PdfAnnotationExchange.importXfdf(target, hand);
            assertEquals(0, result.annotationsImported(), result.toString());
            String warnings = String.join("\n", result.warnings());
            assertTrue(warnings.contains("MOVIE"), warnings);
            assertTrue(warnings.contains("RICH_MEDIA"), warnings);
            assertTrue(warnings.contains("SOUND"), warnings);
            try (PdfPage page = target.page(0)) {
                // No bare media annotation was pretended into existence.
                assertEquals(6, mediaOf(page.annotations()).size());
                assertEquals(7, page.annotations().size());
            }
        }
    }

    @Test
    void fdfExportIncludesMediaAndImportRoundTripsHonestly() throws Exception {
        assumeFull();
        byte[] fdf;
        try (PdfDocument doc = PdfDocument.open(synth)) {
            fdf = PdfAnnotationExchange.exportFdf(doc);
        }
        String fdfText = new String(fdf, StandardCharsets.UTF_8);
        assertEquals(2, countOccurrences(fdfText, "/Subtype /Sound"), fdfText);
        assertEquals(2, countOccurrences(fdfText, "/Subtype /Movie"), fdfText);
        assertEquals(2, countOccurrences(fdfText, "/Subtype /RichMedia"), fdfText);
        assertEquals(1, countOccurrences(fdfText, "/Subtype /Text"), fdfText);
        assertTrue(fdfText.contains("/Rect [72.0 600.0 192.0 640.0]"), fdfText);

        try (PdfDocument target = PdfDocument.open(copyOfSynth())) {
            var result = PdfAnnotationExchange.importFdf(target, fdf);
            // The Text annotation imports; each media subtype fails with a warning
            // naming the type, instead of the whole import silently yielding nothing.
            assertEquals(1, result.annotationsImported(), result.toString());
            String warnings = String.join("\n", result.warnings());
            assertTrue(warnings.contains("SOUND"), warnings);
            assertTrue(warnings.contains("MOVIE"), warnings);
            assertTrue(warnings.contains("RICH_MEDIA"), warnings);
            try (PdfPage page = target.page(0)) {
                var annots = page.annotations();
                assertEquals(8, annots.size(), annots.toString());
                assertEquals(6, mediaOf(annots).size());
            }
        }
    }

    @Test
    void mediaAnnotationsCannotBeCreated() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(copyOfSynth()); PdfPage page = doc.page(0)) {
            int before = page.annotations().size();
            for (AnnotationType t : List.of(AnnotationType.SOUND, AnnotationType.MOVIE, AnnotationType.RICH_MEDIA)) {
                assertThrows(JPDFiumException.class,
                        () -> PdfAnnotations.create(page.rawHandle(), t, new Rect(400, 100, 80, 30)),
                        t.name());
                assertThrows(JPDFiumException.class,
                        () -> PdfAnnotationBuilder.on(page.rawHandle()).type(t).rect(400, 150, 80, 30).build(),
                        t.name());
            }
            assertEquals(before, PdfAnnotations.count(page.rawHandleForRead()));
        }
    }

    @Test
    void selectiveFlattenNeverPretendsToBakeMediaPosters() throws Exception {
        assumeFull();
        try (PdfDocument doc = PdfDocument.open(copyOfSynth()); PdfPage page = doc.page(0)) {
            int flattened = PdfSelectiveFlatten.flatten(page.rawHandle(),
                    EnumSet.of(AnnotationType.SOUND, AnnotationType.MOVIE, AnnotationType.RICH_MEDIA));
            assertEquals(0, flattened);
            var annots = page.annotations();
            assertEquals(6, mediaOf(annots).size());
            BufferedImage img = page.renderImage(72, RenderQuality.SCREEN);
            assertTrue(nonWhiteInPdfRect(img, 72, 440, 140, 50) > 1000, "movie poster must survive");
            assertTrue(nonWhiteInPdfRect(img, 72, 280, 140, 50) > 1000, "richmedia poster must survive");
        }
    }

    @Test
    void unknownJsonTypeNameDoesNotCrashImport() throws Exception {
        assumeFull();
        var bogus = List.of(
                new PdfAnnotationExporter.AnnotationData(0, "NO_SUCH_TYPE", 10, 10, 50, 40, "x", 0, 0, 0, 255),
                new PdfAnnotationExporter.AnnotationData(0, "TEXT", 300, 610, 318, 630, "TEXT_CONTENTS_MARKER", 0, 0, 0, 255));
        try (PdfDocument target = PdfDocument.open(copyOfSynth())) {
            int created = PdfAnnotationExporter.importAnnotations(target, bogus);
            assertEquals(1, created);
        }
    }
}
