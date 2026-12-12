package stirling.software.jpdfium;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.AfRelationship;
import stirling.software.jpdfium.doc.AnnotationType;
import stirling.software.jpdfium.doc.Attachment;
import stirling.software.jpdfium.doc.PdfAnnotations;
import stirling.software.jpdfium.doc.PdfAttachments;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.AttachmentBindings;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AttachmentApiTest {

    private static final Path MULTI = Path.of("src/test/resources/pdfs/general/attachment-multi-af.pdf");
    private static final Path DUP = Path.of("src/test/resources/pdfs/general/attachment-dup-uf.pdf");
    private static final Path LINKED = Path.of("src/test/resources/pdfs/general/attachment-annot-linked.pdf");
    private static final Path PDFJS_ANNOT =
            Path.of("src/test/resources/pdfs/general/pdfjs_annotation-fileattachment.pdf");
    private static final Path MINIMAL = Path.of("src/test/resources/pdfs/general/minimal.pdf");

    private static final String[] MULTI_NAMES =
            {"a-source.txt", "b-data.bin", "c-alt.txt", "d-supp.txt", "e-unspec.txt"};
    private static final String[] MULTI_SHA = {
            "79f4ceedc1a170532bfa820896ccf8d78fdb25d18cc87bf11b93491885a789ec",
            "785b0751fc2c53dc14a4ce3d800e69ef9ce1009eb327ccf458afe09c242c26c9",
            "36babf0000b2f4cc7da7170a712d736ddd93b2a399f1c847ad741dd127682398",
            "c62076abf188984947173c0a893d1afdbac40313afec434a9ee984b56b99d7f3",
            "641cec7fb2d2fbecd9be19154b33e8fe45db3bc07e0c0d8f17df995388694c6e"};
    private static final String[] MULTI_MD5 = {
            "dca3d39dfab621159c7c2be2daa8c5ef",
            "b2ea9f7fcea831a4a63b213f41a8855b",
            "6b6d3915859e84403b084c1f4a8643d9",
            "d305a70d1fcf5b5f1f2cffafe8844090",
            "e7f2925993b48aeff0933f5e871a410e"};
    private static final AfRelationship[] MULTI_AF = {
            AfRelationship.SOURCE, AfRelationship.DATA, AfRelationship.ALTERNATIVE,
            AfRelationship.SUPPLEMENT, AfRelationship.UNSPECIFIED};
    private static final String[] MULTI_MIME = {
            "text/plain", "application/octet-stream", "text/plain", "text/plain", "text/plain"};
    private static final int[] MULTI_PARAM_SIZE = {136, 1024, 22, 21, 29};

    @TempDir
    Path tempDir;

    @BeforeEach
    void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "attachments require the full native build");
    }

    private static String sha256(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    private static String md5(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(b));
    }

    @Test
    void multiAfExtractionIsByteIdenticalAndParamsReported() throws Exception {
        try (PdfDocument doc = PdfDocument.open(MULTI)) {
            List<Attachment> atts = doc.attachments();
            assertEquals(5, atts.size(), "count before");
            boolean hasIntParam = AttachmentBindings.EPDFAttachment_GetIntegerValue != null;
            for (int i = 0; i < 5; i++) {
                Attachment a = atts.get(i);
                assertEquals(i, a.index());
                assertEquals(MULTI_NAMES[i], a.name(), "name-tree order at " + i);
                assertEquals(MULTI_SHA[i], sha256(a.data()), "payload hash " + MULTI_NAMES[i]);
                assertEquals(Optional.of(MULTI_AF[i]), a.afRelationship(), "AF " + MULTI_NAMES[i]);
                assertEquals(MULTI_AF[i].pdfName(), a.afRelationshipName().orElseThrow());
                assertEquals(Optional.of(MULTI_MIME[i]), a.mimeType(), "mime " + MULTI_NAMES[i]);
                assertEquals(Optional.of("D:20230102030405Z"), a.creationDate());
                assertEquals(Optional.of("D:20240102030405Z"), a.modDate());
                assertTrue(a.description().isPresent(), "desc " + MULTI_NAMES[i]);
                if (hasIntParam) {
                    assertEquals(OptionalInt.of(MULTI_PARAM_SIZE[i]), a.paramSize(),
                            "stored Size " + MULTI_NAMES[i]);
                    assertEquals(i < 4, a.paramSizeMatchesData(),
                            "Size lie only on e-unspec.txt");
                }
                assertEquals(Optional.of(MULTI_MD5[i]), a.checkSumHex(), "checksum " + MULTI_NAMES[i]);
                assertEquals(MULTI_MD5[i], md5(a.data()), "md5(data) " + MULTI_NAMES[i]);
                assertTrue(a.checkSumMatchesData(), "checksum matches data " + MULTI_NAMES[i]);
            }
            var raw = doc.rawHandle();
            assertEquals(PdfAttachments.PARAM_TYPE_NUMBER, PdfAttachments.paramType(raw, 0, "Size"));
            assertEquals(PdfAttachments.PARAM_TYPE_STRING, PdfAttachments.paramType(raw, 0, "ModDate"));
            assertTrue(PdfAttachments.hasParam(raw, 0, "CheckSum"));
            assertFalse(PdfAttachments.hasParam(raw, 0, "AFRelationship"));
            assertEquals(OptionalInt.of(136),
                    AttachmentBindings.EPDFAttachment_GetIntegerValue != null
                            ? PdfAttachments.paramInt(raw, 0, "Size") : OptionalInt.empty());
        }
    }

    @Test
    void duplicateUfNamesKeepDistinctKeysAndData() throws Exception {
        try (PdfDocument doc = PdfDocument.open(DUP)) {
            List<Attachment> atts = doc.attachments();
            assertEquals(2, atts.size());
            assertEquals("dup.txt", atts.get(0).name());
            assertEquals("dup.txt", atts.get(1).name());
            assumeTrue(AttachmentBindings.EPDFDoc_GetAttachmentKey != null,
                    "name-tree keys need the EPDF lookup");
            assertEquals(Optional.of("one.txt"), atts.get(0).key());
            assertEquals(Optional.of("two.txt"), atts.get(1).key());
            assertEquals("48a601807ec482141fe7e6b18d927fe73eddb1427ec15fbee83a3150f45afb84",
                    sha256(atts.get(0).data()));
            assertEquals("2b016169ec875bc884f9a6def1fdeb90b4e013d83bb271e2d200562f589e3d05",
                    sha256(atts.get(1).data()));
            assertEquals("48a601807ec482141fe7e6b18d927fe73eddb1427ec15fbee83a3150f45afb84",
                    sha256(doc.attachmentByKey("one.txt").orElseThrow().data()));
            assertTrue(doc.attachmentByKey("dup.txt").isEmpty(),
                    "no entry has key dup.txt (keys are one.txt/two.txt)");
            assertTrue(atts.get(0).afRelationship().isEmpty(), "no /AFRelationship in fixture");
        }
    }

    @Test
    void duplicateAddRejectedAndEmptyEdgeCases() throws Exception {
        try (PdfDocument doc = PdfDocument.open(DUP)) {
            assertEquals(2, doc.attachments().size(), "count before");
            assertFalse(doc.addAttachment("one.txt", new byte[]{9}),
                    "PDFium rejects a name-tree key that already exists");
            assertEquals(2, doc.attachments().size(), "count unchanged after rejected add");
            assertTrue(doc.addAttachment("dup.txt", "third".getBytes(StandardCharsets.UTF_8)),
                    "dup.txt is a free key although two /UF values collide");
            assertEquals(3, doc.attachments().size(), "count after free-key add");
            assertFalse(doc.addAttachment("", new byte[]{1}), "empty name rejected");
            assertTrue(doc.addAttachment("empty.bin", new byte[0]), "empty payload accepted");
            List<Attachment> atts = doc.attachments();
            assertEquals(4, atts.size());
            Attachment empty = atts.stream().filter(a -> a.name().equals("empty.bin"))
                    .findFirst().orElseThrow();
            assertEquals(0, empty.data().length);
            assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                    sha256(empty.data()));
            assertEquals(Optional.of("d41d8cd98f00b204e9800998ecf8427e"), empty.checkSumHex());
            assertTrue(empty.checkSumMatchesData());
            if (AttachmentBindings.EPDFAttachment_GetIntegerValue != null) {
                assertEquals(OptionalInt.of(0), empty.paramSize());
            }
        }
    }

    @Test
    void orderingIsNameTreeOrderNotInsertionOrder() throws Exception {
        try (PdfDocument doc = PdfDocument.open(DUP)) {
            assertTrue(doc.deleteAttachment(1));
            assertTrue(doc.deleteAttachment(0));
            assertEquals(0, doc.attachments().size());
            assertTrue(doc.addAttachment("b.txt", new byte[]{2}));
            assertTrue(doc.addAttachment("a.txt", new byte[]{1}));
            assertTrue(doc.addAttachment("c.txt", new byte[]{3}));
            List<Attachment> atts = doc.attachments();
            assertEquals(List.of("a.txt", "b.txt", "c.txt"),
                    atts.stream().map(Attachment::name).toList());
            assertEquals(1, atts.get(0).data()[0]);
            assertEquals(2, atts.get(1).data()[0]);
            assertEquals(3, atts.get(2).data()[0]);
        }
    }

    @Test
    void addedFileGetsFullParamsAndReplacePreservesMetadata() throws Exception {
        byte[] v1 = "hello-attach-v1".getBytes(StandardCharsets.UTF_8);
        byte[] v2 = "hello-attach-v2-longer".getBytes(StandardCharsets.UTF_8);
        Path out = tempDir.resolve("added.pdf");
        try (PdfDocument doc = PdfDocument.open(MINIMAL)) {
            assertTrue(doc.addAttachment("note.txt", v1));
            Attachment a = doc.attachments().get(0);
            assertTrue(a.creationDate().isPresent(), "SetFile stamps CreationDate");
            assertTrue(a.modDate().isPresent(), "add() stamps ModDate (qpdf parity)");
            assertEquals(Optional.of(md5(v1)), a.checkSumHex());
            assertTrue(a.checkSumMatchesData());
            if (AttachmentBindings.EPDFAttachment_GetIntegerValue != null) {
                assertEquals(OptionalInt.of(v1.length), a.paramSize());
            }
            assumeTrue(AttachmentBindings.EPDFAttachment_SetSubtype != null,
                    "subtype setter needs EPDF build");
            assertTrue(doc.setAttachmentMimeType(0, "text/plain"));
            assertTrue(doc.setAttachmentDescription(0, "my desc"));
            assertTrue(doc.setAttachmentParam(0, "ModDate", "D:20200101000000Z"));
            doc.save(out);
        }
        try (PdfDocument doc = PdfDocument.open(out)) {
            Attachment a = doc.attachments().get(0);
            assertArrayEquals(v1, a.data());
            assertEquals(Optional.of("text/plain"), a.mimeType());
            assertEquals(Optional.of("my desc"), a.description());
            assertEquals(Optional.of("D:20200101000000Z"), a.modDate());
            assertTrue(doc.replaceAttachment(0, v2), "in-place replace");
        }
        try (PdfDocument doc = PdfDocument.open(MINIMAL)) {
            assertTrue(doc.addAttachment("note.txt", v1));
            assumeTrue(AttachmentBindings.EPDFAttachment_SetSubtype != null);
            assertTrue(doc.setAttachmentMimeType(0, "text/plain"));
            assertTrue(doc.setAttachmentDescription(0, "my desc"));
            assertTrue(doc.setAttachmentParam(0, "ModDate", "D:20200101000000Z"));
            assertTrue(doc.replaceAttachment(0, v2));
            Attachment a = doc.attachments().get(0);
            assertArrayEquals(v2, a.data());
            assertEquals(Optional.of("text/plain"), a.mimeType(), "Subtype restored by replace");
            assertEquals(Optional.of("my desc"), a.description(), "/Desc survives SetFile");
            assertEquals(Optional.of("D:20200101000000Z"), a.modDate(), "ModDate preserved by replace");
            assertEquals(Optional.of(md5(v2)), a.checkSumHex(), "CheckSum refreshed by replace");
            if (AttachmentBindings.EPDFAttachment_GetIntegerValue != null) {
                assertEquals(OptionalInt.of(v2.length), a.paramSize());
            }
            doc.save(out);
        }
        try (PdfDocument doc = PdfDocument.open(out)) {
            Attachment a = doc.attachmentByKey("note.txt").orElseThrow();
            assertArrayEquals(v2, a.data());
            assertEquals(Optional.of("D:20200101000000Z"), a.modDate());
            assertTrue(a.checkSumMatchesData());
        }
    }

    @Test
    void replaceOnAfFixturePreservesAfRelationship() throws Exception {
        byte[] replacement = "replacement-source-payload".getBytes(StandardCharsets.UTF_8);
        try (PdfDocument doc = PdfDocument.open(MULTI)) {
            assertTrue(doc.replaceAttachment(0, replacement));
            Attachment a = doc.attachments().get(0);
            assertArrayEquals(replacement, a.data());
            assertEquals(Optional.of(AfRelationship.SOURCE), a.afRelationship(),
                    "/AFRelationship (filespec) survives SetFile-based replace");
            assertEquals(Optional.of("source file"), a.description());
            assertEquals(Optional.of("text/plain"), a.mimeType());
            assertEquals(Optional.of("D:20240102030405Z"), a.modDate(), "fixture ModDate preserved");
            assertEquals(5, doc.attachments().size(), "count unchanged by replace");
        }
    }

    @Test
    void afRelationshipParamTrapAndNoSetter() throws Exception {
        try (PdfDocument doc = PdfDocument.open(DUP)) {
            var raw = doc.rawHandle();
            assertTrue(PdfAttachments.setParam(raw, 0, "AFRelationship", "Data"));
            assertTrue(PdfAttachments.hasParam(raw, 0, "AFRelationship"),
                    "the /Params trap entry was stored");
            assertTrue(doc.attachments().get(0).afRelationship().isEmpty(),
                    "filespec /AFRelationship still absent: param write does not reach it");
        }
    }

    @Test
    void annotOnlyFileIsInvisibleToNameTreeButReachableViaAnnot() throws Exception {
        try (PdfDocument doc = PdfDocument.open(PDFJS_ANNOT)) {
            assertEquals(0, doc.attachments().size(),
                    "qpdf agrees: this file has no EmbeddedFiles name tree");
            try (PdfPage page = doc.page(0)) {
                assertEquals(AnnotationType.FILE_ATTACHMENT, page.annotations().get(0).type());
                Attachment a = page.fileAttachment(0).orElseThrow();
                assertEquals(-1, a.index(), "annot-reached files have no name-tree index");
                assertEquals("Test.txt", a.name());
                assertTrue(a.key().isEmpty(), "no name-tree key for annot-only file");
                assertTrue(a.afRelationship().isEmpty());
                assertEquals(0, a.data().length,
                        "UF-only filespec: PDFium GetFileStream misses EF/F without /F");
                assertTrue(a.mimeType().isEmpty(), "stream dict unreachable through this handle");
                assertTrue(a.modDate().isEmpty());
                assertTrue(a.creationDate().isEmpty());
                assertTrue(a.paramSize().isEmpty());
                assertTrue(a.checkSumHex().isEmpty());
            }
        }
    }

    @Test
    void linkedAnnotAndTreeShareOneFilespec() throws Exception {
        try (PdfDocument doc = PdfDocument.open(LINKED)) {
            Attachment tree = doc.attachments().get(0);
            assertEquals(Optional.of(AfRelationship.DATA), tree.afRelationship());
            try (PdfPage page = doc.page(0)) {
                Attachment viaAnnot = page.fileAttachment(0).orElseThrow();
                assertEquals(tree.name(), viaAnnot.name());
                assertArrayEquals(tree.data(), viaAnnot.data());
                assertEquals(Optional.of(AfRelationship.DATA), viaAnnot.afRelationship());
            }
            assertTrue(doc.setAttachmentDescription(0, "changed via tree"));
            try (PdfPage page = doc.page(0)) {
                assertEquals(Optional.of("changed via tree"),
                        page.fileAttachment(0).orElseThrow().description());
            }
        }
    }

    @Test
    void addFileAttachmentToAnnotStaysOutOfNameTree() throws Exception {
        Path out = tempDir.resolve("annot-attached.pdf");
        byte[] payload = "annot-payload-42".getBytes(StandardCharsets.UTF_8);
        try (PdfDocument doc = PdfDocument.open(MINIMAL);
             PdfPage page = doc.page(0)) {
            int idx = PdfAnnotations.create(page.rawHandle(), AnnotationType.FILE_ATTACHMENT,
                    new Rect(10, 10, 20, 20));
            assertTrue(page.addFileAttachment(idx, "annot-only.txt", payload));
            assertEquals(0, doc.attachments().size(), "annot file is not in the name tree");
            Attachment a = page.fileAttachment(idx).orElseThrow();
            assertEquals("annot-only.txt", a.name());
            assertArrayEquals(payload, a.data());
            assertTrue(a.modDate().isPresent(), "annot add also stamps ModDate");
            doc.save(out);
        }
        try (PdfDocument doc = PdfDocument.open(out);
             PdfPage page = doc.page(0)) {
            assertEquals(0, doc.attachments().size());
            assertArrayEquals(payload, page.fileAttachment(0).orElseThrow().data());
        }
    }

    @Test
    void deleteResidueLinkedVsUnlinked() throws Exception {
        Path fullLinked = tempDir.resolve("linked-deleted-full.pdf");
        try (PdfDocument doc = PdfDocument.open(LINKED)) {
            assertTrue(doc.deleteAttachment(0));
            assertEquals(0, doc.attachments().size());
            byte[] incr = doc.saveBytesIncremental();
            long incrLen = incr.length;
            doc.save(fullLinked);
            assertTrue(Files.size(fullLinked) < incrLen,
                    "incremental output keeps the original bytes; full rewrite is smaller here");
            try (PdfPage page = doc.page(0)) {
                Attachment stillThere = page.fileAttachment(0).orElseThrow();
                assertEquals("6bbe82b782bf24a0f9d502e6cb83feab3bdd0b64fffabef7be7a91878d772aef",
                        sha256(stillThere.data()),
                        "bytes survive delete+full-save through the FileAttachment annot");
            }
        }
        Path purged = tempDir.resolve("linked-purged.pdf");
        try (PdfDocument doc = PdfDocument.open(fullLinked)) {
            assertEquals(0, doc.attachments().size(), "reopened full: tree entry gone");
            try (PdfPage page = doc.page(0)) {
                assertTrue(PdfAnnotations.remove(page.rawHandle(), 0));
                assertTrue(page.annotations().isEmpty());
            }
            doc.save(purged);
        }
        try (PdfDocument doc = PdfDocument.open(purged);
             PdfPage page = doc.page(0)) {
            assertEquals(0, doc.attachments().size());
            assertTrue(page.fileAttachment(0).isEmpty(), "bytes purged after annot removal + full save");
        }
        Path multiOut = tempDir.resolve("multi-deleted-full.pdf");
        try (PdfDocument doc = PdfDocument.open(MULTI)) {
            for (int i = doc.attachments().size() - 1; i >= 0; i--) {
                assertTrue(doc.deleteAttachment(i));
            }
            assertEquals(0, doc.attachments().size());
            doc.save(multiOut);
        }
        try (PdfDocument doc = PdfDocument.open(multiOut)) {
            assertEquals(0, doc.attachments().size(), "count after delete-all + full save");
            assertTrue(Files.size(multiOut) < Files.size(MULTI),
                    "full rewrite shrank after purging unlinked attachments");
        }
    }

    @Test
    void setNameChangesUfButNotKey() throws Exception {
        assumeTrue(AttachmentBindings.EPDFAttachment_SetName != null,
                "SetName needs the EPDF build");
        try (PdfDocument doc = PdfDocument.open(DUP)) {
            assertTrue(doc.setAttachmentName(0, "renamed.txt"));
            Attachment a = doc.attachments().get(0);
            assertEquals("renamed.txt", a.name(), "/UF and /F follow SetName");
            assertEquals(Optional.of("one.txt"), a.key(), "name-tree key unchanged");
            assertEquals(0, PdfAttachments.indexOfKey(doc.rawHandle(), "one.txt"));
            assertTrue(doc.attachmentByKey("one.txt").isPresent());
        }
    }

    @Test
    void metadataReadsDoNotMarkModifiedButWritesDo() {
        try (PdfDocument doc = PdfDocument.open(MULTI)) {
            assertFalse(doc.isContentModified());
            doc.attachments();
            doc.attachmentByKey("a-source.txt");
            assertFalse(doc.isContentModified(), "reads through PdfDocument must not mark modified");
            assertTrue(doc.setAttachmentParam(0, "ModDate", "D:20240102030405Z"));
            assertTrue(doc.isContentModified(), "a successful param write marks modified");
        }
    }

    @Test
    void savedOutputsCarryPlaintextPayloads() throws Exception {
        byte[] payload = new byte[512];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i * 31 + 7);
        Path out = tempDir.resolve("binary.pdf");
        try (PdfDocument doc = PdfDocument.open(MINIMAL)) {
            assertTrue(doc.addAttachment("blob.bin", payload));
            doc.save(out);
        }
        try (PdfDocument doc = PdfDocument.open(out)) {
            Attachment a = doc.attachmentByKey("blob.bin").orElseThrow();
            assertArrayEquals(payload, a.data());
            assertTrue(a.checkSumMatchesData());
            if (AttachmentBindings.EPDFAttachment_GetIntegerValue != null) {
                assertEquals(OptionalInt.of(payload.length), a.paramSize());
            }
        }
    }
}
