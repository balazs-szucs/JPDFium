import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.doc.PdfEncryption;
import stirling.software.jpdfium.panama.EmbedPdfDocumentBindings;
import java.nio.file.Files;
import java.nio.file.Path;

public class EncryptFixture {
    public static void main(String[] args) throws Exception {
        Path in = Path.of(args[0]);
        Path out = Path.of(args[1]);
        long perms = EmbedPdfDocumentBindings.EPDF_PERM_PRINT
                | EmbedPdfDocumentBindings.EPDF_PERM_COPY
                | EmbedPdfDocumentBindings.EPDF_PERM_PRINT_HIGH;
        try (PdfDocument doc = PdfDocument.open(in)) {
            PdfEncryption.setEncryption(doc.rawHandle(), args[2], args[3], perms);
            doc.save(out);
        }
        System.out.println("encrypted bytes=" + Files.size(out));
    }
}
