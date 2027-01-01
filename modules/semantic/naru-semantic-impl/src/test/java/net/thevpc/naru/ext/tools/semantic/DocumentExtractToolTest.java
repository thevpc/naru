package net.thevpc.naru.ext.tools.semantic;

import net.thevpc.naru.api.access.NaruAccessEffect;
import net.thevpc.naru.api.access.NaruAction;
import net.thevpc.naru.api.access.NaruPermissionRule;
import net.thevpc.naru.api.access.NaruResourceType;
import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.agent.NaruWorkspace;
import net.thevpc.naru.api.registry.NaruToolCallContextImpl;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.api.task.NaruTaskSpec;
import net.thevpc.naru.ext.tools.semantic.document.DocumentTextExtractor;
import net.thevpc.naru.ext.tools.semantic.embed.TfIdfEmbeddingProvider;
import net.thevpc.naru.ext.tools.semantic.rag.RagIndex;
import net.thevpc.naru.ext.tools.semantic.tools.DocumentExtractTool;
import net.thevpc.naru.impl.interaction.NaruStreamInteraction;
import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.io.NPath;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentExtractToolTest {

    @BeforeAll
    static void require() {
        Nuts.require();
    }

    private static void writeZip(Path file, Map<String, String> entries) throws Exception {
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    private static Path writeDocx(Path dir) throws Exception {
        Path file = dir.resolve("sample.docx");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("word/document.xml", """
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>Hello DOCX</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """);
        writeZip(file, entries);
        return file;
    }

    private static Path writePptx(Path dir) throws Exception {
        Path file = dir.resolve("slides.pptx");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("ppt/slides/slide2.xml", """
                <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                       xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody>
                    <a:p><a:r><a:t>Second slide</a:t></a:r></a:p>
                  </p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
                """);
        entries.put("ppt/slides/slide1.xml", """
                <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                       xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody>
                    <a:p><a:r><a:t>First slide</a:t></a:r></a:p>
                  </p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
                """);
        writeZip(file, entries);
        return file;
    }

    private static Path writeXlsx(Path dir) throws Exception {
        Path file = dir.resolve("sheet.xlsx");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("xl/sharedStrings.xml", """
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>Name</t></si><si><t>Alice</t></si>
                </sst>
                """);
        entries.put("xl/worksheets/sheet1.xml", """
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                    <row r="2"><c r="A2"><v>42</v></c><c r="B2" t="inlineStr"><is><t>Inline</t></is></c></row>
                  </sheetData>
                </worksheet>
                """);
        writeZip(file, entries);
        return file;
    }

    private static Path writePdf(Path dir) throws Exception {
        Path file = dir.resolve("hello.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(PDType1Font.HELVETICA, 12);
                cs.newLineAtOffset(72, 700);
                cs.showText("Hello PDF");
                cs.endText();
            }
            doc.save(file.toFile());
        }
        return file;
    }

    private static NaruWorkspace workspace(Path dir) {
        return NaruWorkspace.of().projectDirectory(NPath.of(dir));
    }

    private static NaruTask task(NaruWorkspace ws, Path dir) {
        NaruSession session = ws.newSession()
                .sessionDir(NPath.of(dir))
                .interaction(new NaruStreamInteraction(o -> { }))
                .configureDefaults(false)
                .build();
        NaruTask task = session.newTask(NaruTaskSpec.of());
        task.setWorkingDir(NPath.of(dir));
        return task;
    }

    private static String tool(NaruTask task, String path, Integer maxChars) {
        Map<String, NElement> args = new LinkedHashMap<>();
        args.put("path", NElement.of(path));
        if (maxChars != null) args.put("max_chars", NElement.of(maxChars));
        return new DocumentExtractTool().execute(new NaruToolCallContextImpl(args, task));
    }

    @Test
    void extractsTextHtmlPdfAndOfficeDocuments() throws Exception {
        Path dir = Files.createTempDirectory("naru-doc-extract-");
        Path txt = dir.resolve("notes.md");
        Files.writeString(txt, "# Notes\nplain text\n");
        Path html = dir.resolve("page.html");
        Files.writeString(html, "<html><head><style>p{color:red}</style></head>"
                + "<body><h1>Hello &amp; HTML</h1><p>First&nbsp;line</p><script>boom()</script></body></html>");
        Path docx = writeDocx(dir);
        Path pptx = writePptx(dir);
        Path xlsx = writeXlsx(dir);
        Path pdf = writePdf(dir);

        assertTrue(DocumentTextExtractor.extract(txt).contains("plain text"));
        String htmlText = DocumentTextExtractor.extract(html);
        assertTrue(htmlText.contains("Hello & HTML"), htmlText);
        assertTrue(htmlText.contains("First line"), htmlText);
        assertFalse(htmlText.contains("boom"), htmlText);

        String docxText = DocumentTextExtractor.extract(docx);
        assertTrue(docxText.contains("Hello DOCX"), docxText);
        assertTrue(docxText.contains("Second paragraph"), docxText);

        String pptxText = DocumentTextExtractor.extract(pptx);
        assertTrue(pptxText.indexOf("First slide") < pptxText.indexOf("Second slide"), pptxText);

        String xlsxText = DocumentTextExtractor.extract(xlsx);
        assertTrue(xlsxText.contains("Name\tAlice"), xlsxText);
        assertTrue(xlsxText.contains("42\tInline"), xlsxText);

        String pdfText = DocumentTextExtractor.extract(pdf);
        assertTrue(pdfText.contains("Hello PDF"), pdfText);

        RagIndex rag = RagIndex.inMemory(new TfIdfEmbeddingProvider());
        assertTrue(rag.indexFile("docx-doc", NPath.of(docx.toString()), 200, 20) >= 1);
        assertFalse(rag.search("DOCX paragraph", 2).isEmpty());
    }

    @Test
    void toolExtractsTruncatesAndHonorsReadPermission() throws Exception {
        Path dir = Files.createTempDirectory("naru-doc-tool-");
        Files.writeString(dir.resolve("long.txt"), "0123456789abcdefghij");
        Files.createDirectories(dir.resolve("secret"));
        Files.writeString(dir.resolve("secret/hidden.txt"), "top secret");

        NaruWorkspace ws = workspace(dir);
        NaruTask task = task(ws, dir);
        String full = tool(task, "long.txt", null);
        assertEquals("0123456789abcdefghij", full);
        String truncated = tool(task, "long.txt", 10);
        assertTrue(truncated.startsWith("0123456789\n... [truncated 10 chars]"), truncated);

        task.session().accessPolicy().putRule(new NaruPermissionRule()
                .id("deny-secret-doc")
                .resourceType(NaruResourceType.FILE)
                .patterns("secret/**")
                .actions(NaruAction.READ)
                .effect(NaruAccessEffect.DENY));
        String denied = tool(task, "secret/hidden.txt", null);
        assertTrue(denied.startsWith("ERROR: permission denied"), denied);
        assertTrue(denied.contains("deny-secret-doc"), denied);
    }
}
