package stirling.software.jpdfium;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.model.FlattenMode;
import stirling.software.jpdfium.panama.NativeRuntime;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class FlattenJp20ProbeTest {

    @Test
    void probeAll() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(NativeRuntime.isFull(), "needs real natives");
        String corpus = System.getProperty("jpdfium.test.jp20corpus");
        String out = System.getProperty("jpdfium.test.jp20out");
        org.junit.jupiter.api.Assumptions.assumeTrue(corpus != null && out != null, "jp20 props");
        Path outDir = Path.of(out);
        Files.createDirectories(outDir);
        List<Path> files = new ArrayList<>();
        try (Stream<Path> s = Files.list(Path.of(corpus))) {
            s.filter(p -> p.toString().endsWith(".pdf")).sorted().forEach(files::add);
        }
        for (Path in : files) {
            String base = in.getFileName().toString().replace(".pdf", "");
            flat(in, outDir.resolve(base + ".docann.pdf"), d -> d.flatten(FlattenMode.ANNOTATIONS));
            flat(in, outDir.resolve(base + ".pageann.pdf"), d -> {
                for (int i = 0; i < d.pageCount(); i++) d.flattenPage(i, FlattenMode.ANNOTATIONS);
            });
            flat(in, outDir.resolve(base + ".docfull.pdf"), d -> d.flatten(FlattenMode.FULL, 150));
            flat(in, outDir.resolve(base + ".pagefull.pdf"), d -> {
                try (PdfPage p = d.page(0)) { p.flatten(FlattenMode.FULL, 150); }
            });
        }
    }

    @Test
    void debugPageFull() throws IOException {
        String corpus = System.getProperty("jpdfium.test.jp20corpus");
        org.junit.jupiter.api.Assumptions.assumeTrue(corpus != null, "jp20 props");
        Path in = Path.of(corpus, "01_text_ap.pdf");
        try (PdfDocument doc = PdfDocument.open(in)) {
            try (PdfPage page = doc.page(0)) {
                System.out.println("DEBUG V1 before dark=" + dark(page));
                page.flattenForDisplay();
                System.out.println("DEBUG V1 annots=" + stirling.software.jpdfium.doc.PdfAnnotations.count(page.rawHandleForRead()));
                System.out.println("DEBUG V1 samePage dark=" + dark(page));
            }
            try (PdfPage page = doc.page(0)) {
                System.out.println("DEBUG V1 reopened dark=" + dark(page));
            }
        }
        try (PdfDocument doc = PdfDocument.open(in)) {
            try (PdfPage page = doc.page(0)) {
                page.flatten();
                System.out.println("DEBUG V2 samePage dark=" + dark(page));
            }
            byte[] out = doc.saveBytes();
            try (PdfDocument d2 = PdfDocument.open(out); PdfPage p2 = d2.page(0)) {
                System.out.println("DEBUG V2 saved dark=" + dark(p2));
            }
        }
        try (PdfDocument doc = PdfDocument.open(in)) {
            try (PdfPage page = doc.page(0)) {
                page.flatten(stirling.software.jpdfium.model.FlattenMode.FULL, 100);
            }
            byte[] out = doc.saveBytes();
            try (PdfDocument d2 = PdfDocument.open(out); PdfPage p2 = d2.page(0)) {
                System.out.println("DEBUG V3 pageFULLsaved dark=" + dark(p2));
            }
        }
    }

    @Test
    void debugPdfBoxFixture() throws Exception {
        byte[] input;
        try (org.apache.pdfbox.pdmodel.PDDocument pdf =
                new org.apache.pdfbox.pdmodel.PDDocument()) {
            org.apache.pdfbox.pdmodel.PDPage page =
                    new org.apache.pdfbox.pdmodel.PDPage(
                            new org.apache.pdfbox.pdmodel.common.PDRectangle(300, 300));
            pdf.addPage(page);
            org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm form =
                    new org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm(pdf);
            pdf.getDocumentCatalog().setAcroForm(form);
            org.apache.pdfbox.pdmodel.PDResources resources =
                    new org.apache.pdfbox.pdmodel.PDResources();
            resources.put(
                    org.apache.pdfbox.cos.COSName.getPDFName("Helv"),
                    new org.apache.pdfbox.pdmodel.font.PDType1Font(
                            org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 12 Tf 0 g");
            org.apache.pdfbox.pdmodel.interactive.form.PDTextField field =
                    new org.apache.pdfbox.pdmodel.interactive.form.PDTextField(form);
            field.setPartialName("tf");
            field.setDefaultAppearance("/Helv 12 Tf 0 g");
            org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget widget =
                    new org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget();
            widget.setRectangle(
                    new org.apache.pdfbox.pdmodel.common.PDRectangle(50, 100, 200, 30));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            field.setWidgets(List.of(widget));
            form.getFields().add(field);
            field.setValue("FILLEDVALUE");
            org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary appearance =
                    new org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary();
            org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream stream =
                    new org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(pdf);
            stream.setBBox(new org.apache.pdfbox.pdmodel.common.PDRectangle(0, 0, 200, 30));
            stream.setResources(resources);
            try (var output = stream.getContentStream().createOutputStream()) {
                output.write(
                        "q BT /Helv 12 Tf 0 g 2 10 Td (FILLEDVALUE) Tj ET Q"
                                .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            appearance.setNormalAppearance(stream);
            widget.setAppearance(appearance);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            pdf.save(out);
            input = out.toByteArray();
        }
        try (PdfDocument doc = PdfDocument.open(input)) {
            try (PdfPage page = doc.page(0)) {
                System.out.println("DEBUG W1 before dark=" + dark(page)
                        + " annots=" + stirling.software.jpdfium.doc.PdfAnnotations.count(page.rawHandleForRead()));
                page.flattenForDisplay();
                System.out.println("DEBUG W1 annots=" + stirling.software.jpdfium.doc.PdfAnnotations.count(page.rawHandleForRead())
                        + " samePage dark=" + dark(page));
            }
            try (PdfPage page = doc.page(0)) {
                System.out.println("DEBUG W1 reopened dark=" + dark(page));
            }
        }
        try (PdfDocument doc = PdfDocument.open(input)) {
            try (PdfPage page = doc.page(0)) {
                page.flatten(stirling.software.jpdfium.model.FlattenMode.FULL, 100);
            }
            byte[] out = doc.saveBytes();
            try (PdfDocument d2 = PdfDocument.open(out); PdfPage p2 = d2.page(0)) {
                System.out.println("DEBUG W3 pageFULLsaved dark=" + dark(p2));
            }
        }
        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.flatten(stirling.software.jpdfium.model.FlattenMode.ANNOTATIONS);
            try (PdfPage page = doc.page(0)) {
                System.out.println("DEBUG W4 docann dark=" + dark(page));
            }
        }
    }

    private static int dark(PdfPage page) {
        java.awt.image.BufferedImage img = page.renderImage(100);
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++)
            for (int x = 0; x < img.getWidth(); x++) {
                int rgb = img.getRGB(x, y) & 0xFFFFFF;
                if ((rgb >> 16 & 255) < 80 && (rgb >> 8 & 255) < 80 && (rgb & 255) < 80) n++;
            }
        return n;
    }

    private static void flat(Path in, Path out, java.util.function.Consumer<PdfDocument> op)
            throws IOException {
        try (PdfDocument doc = PdfDocument.open(in)) {
            try {
                op.accept(doc);
                doc.save(out);
            } catch (RuntimeException e) {
                Files.writeString(out.resolveSibling(out.getFileName() + ".ERR.txt"),
                        e.toString());
            }
        }
    }
}
