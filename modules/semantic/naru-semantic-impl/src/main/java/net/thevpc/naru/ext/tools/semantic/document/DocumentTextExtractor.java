package net.thevpc.naru.ext.tools.semantic.document;

import net.thevpc.nuts.io.NPath;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Text extraction for common document formats: UTF-8 text, HTML, PDF, and OOXML
 * DOCX/PPTX/XLSX. PDF uses PDFBox; OOXML formats are read directly from their ZIP
 * XML parts so no Office dependency is needed.
 */
public final class DocumentTextExtractor {

    public static final long MAX_INPUT_BYTES = 50L * 1024L * 1024L;
    private static final Pattern SLIDE = Pattern.compile("ppt/slides/slide(\\d+)\\.xml");
    private static final Pattern SHEET = Pattern.compile("xl/worksheets/sheet(\\d+)\\.xml");

    private DocumentTextExtractor() {
    }

    public static String extract(NPath file) throws IOException {
        if (file == null) throw new IOException("file is required");
        return extract(file.toFile().get().toPath());
    }

    public static String extract(Path file) throws IOException {
        if (file == null) throw new IOException("file is required");
        if (!Files.isRegularFile(file)) throw new IOException("file not found: " + file);
        if (Files.size(file) > MAX_INPUT_BYTES) {
            throw new IOException("file is too large to extract (limit " + MAX_INPUT_BYTES + " bytes): " + file);
        }
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".pdf")) {
            return extractPdf(file);
        }
        if (name.endsWith(".docx")) {
            return extractDocx(file);
        }
        if (name.endsWith(".pptx")) {
            return extractPptx(file);
        }
        if (name.endsWith(".xlsx")) {
            return extractXlsx(file);
        }
        if (name.endsWith(".html") || name.endsWith(".htm")) {
            return htmlToText(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        }
        byte[] bytes = Files.readAllBytes(file);
        if (looksBinary(bytes)) {
            throw new IOException("unsupported binary document format: " + name);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static boolean supports(String fileName) {
        if (fileName == null) return false;
        String name = fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".pdf") || name.endsWith(".docx") || name.endsWith(".pptx")
                || name.endsWith(".xlsx") || name.endsWith(".html") || name.endsWith(".htm")
                || name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv")
                || name.endsWith(".tsv") || name.endsWith(".json") || name.endsWith(".xml")
                || name.endsWith(".yaml") || name.endsWith(".yml");
    }

    private static boolean looksBinary(byte[] bytes) {
        int limit = Math.min(bytes.length, 8192);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) return true;
        }
        return false;
    }

    private static String extractPdf(Path file) throws IOException {
        try (PDDocument doc = PDDocument.load(file.toFile())) {
            if (doc.isEncrypted()) {
                throw new IOException("encrypted PDF documents are not supported");
            }
            return new PDFTextStripper().getText(doc).trim();
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("could not read PDF: " + e.getMessage(), e);
        }
    }

    private static String extractDocx(Path file) throws IOException {
        byte[] xml = readZipEntry(file, "word/document.xml");
        if (xml == null) throw new IOException("DOCX has no word/document.xml");
        StringBuilder out = new StringBuilder();
        parseWordprocessingXml(xml, out);
        return out.toString().strip();
    }

    private static String extractPptx(Path file) throws IOException {
        Map<String, byte[]> entries = readZipEntries(file);
        List<Map.Entry<Integer, String>> slides = new ArrayList<>();
        for (String name : entries.keySet()) {
            Matcher m = SLIDE.matcher(name);
            if (m.matches()) {
                slides.add(Map.entry(Integer.parseInt(m.group(1)), name));
            }
        }
        slides.sort(Comparator.comparingInt(Map.Entry::getKey));
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Integer, String> slide : slides) {
            if (out.length() > 0) out.append("\n\n");
            out.append("[Slide ").append(slide.getKey()).append("]\n");
            parseWordprocessingXml(entries.get(slide.getValue()), out);
        }
        return out.toString().strip();
    }

    private static String extractXlsx(Path file) throws IOException {
        Map<String, byte[]> entries = readZipEntries(file);
        List<String> shared = new ArrayList<>();
        if (entries.containsKey("xl/sharedStrings.xml")) {
            parseSharedStrings(entries.get("xl/sharedStrings.xml"), shared);
        }
        List<Map.Entry<Integer, String>> sheets = new ArrayList<>();
        for (String name : entries.keySet()) {
            Matcher m = SHEET.matcher(name);
            if (m.matches()) {
                sheets.add(Map.entry(Integer.parseInt(m.group(1)), name));
            }
        }
        sheets.sort(Comparator.comparingInt(Map.Entry::getKey));
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Integer, String> sheet : sheets) {
            if (out.length() > 0) out.append("\n\n");
            out.append("[Sheet ").append(sheet.getKey()).append("]\n");
            parseWorksheet(entries.get(sheet.getValue()), shared, out);
        }
        return out.toString().strip();
    }

    private static void parseWordprocessingXml(byte[] xml, StringBuilder out) throws IOException {
        XMLStreamReader r = reader(xml);
        try {
            while (r.hasNext()) {
                int ev = r.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    String local = r.getLocalName();
                    if ("t".equals(local)) {
                        out.append(r.getElementText());
                    } else if ("tab".equals(local)) {
                        out.append('\t');
                    } else if ("br".equals(local) || "cr".equals(local)) {
                        out.append('\n');
                    }
                } else if (ev == XMLStreamConstants.END_ELEMENT && "p".equals(r.getLocalName())) {
                    out.append('\n');
                }
            }
        } catch (javax.xml.stream.XMLStreamException e) {
            throw new IOException("invalid XML: " + e.getMessage(), e);
        } finally {
            try { r.close(); } catch (Exception ignored) { }
        }
    }

    private static void parseSharedStrings(byte[] xml, List<String> shared) throws IOException {
        XMLStreamReader r = reader(xml);
        StringBuilder current = new StringBuilder();
        try {
            while (r.hasNext()) {
                int ev = r.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    String local = r.getLocalName();
                    if ("si".equals(local)) {
                        current.setLength(0);
                    } else if ("t".equals(local)) {
                        current.append(r.getElementText());
                    }
                } else if (ev == XMLStreamConstants.END_ELEMENT && "si".equals(r.getLocalName())) {
                    shared.add(current.toString());
                }
            }
        } catch (javax.xml.stream.XMLStreamException e) {
            throw new IOException("invalid XML: " + e.getMessage(), e);
        } finally {
            try { r.close(); } catch (Exception ignored) { }
        }
    }

    private static void parseWorksheet(byte[] xml, List<String> shared, StringBuilder out) throws IOException {
        XMLStreamReader r = reader(xml);
        StringBuilder row = new StringBuilder();
        String cellType = null;
        String cellValue = null;
        StringBuilder inline = new StringBuilder();
        boolean inInline = false;
        try {
            while (r.hasNext()) {
                int ev = r.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    String local = r.getLocalName();
                    switch (local) {
                        case "row" -> row.setLength(0);
                        case "c" -> {
                            cellType = r.getAttributeValue(null, "t");
                            cellValue = null;
                            inline.setLength(0);
                        }
                        case "is" -> inInline = true;
                        case "t" -> {
                            if (inInline) inline.append(r.getElementText());
                            else if ("inlineStr".equals(cellType)) inline.append(r.getElementText());
                        }
                        case "v" -> cellValue = r.getElementText();
                        default -> {
                        }
                    }
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    String local = r.getLocalName();
                    if ("c".equals(local)) {
                        String value = cellValue;
                        if ("s".equals(cellType) && cellValue != null) {
                            try {
                                int idx = Integer.parseInt(cellValue.trim());
                                value = idx >= 0 && idx < shared.size() ? shared.get(idx) : cellValue;
                            } catch (NumberFormatException ignored) {
                            }
                        } else if ("inlineStr".equals(cellType) || inInline) {
                            value = inline.toString();
                        }
                        if (row.length() > 0) row.append('\t');
                        row.append(value == null ? "" : value);
                        cellType = null;
                        inInline = false;
                    } else if ("row".equals(local)) {
                        out.append(row.toString().stripTrailing()).append('\n');
                    }
                }
            }
        } catch (javax.xml.stream.XMLStreamException e) {
            throw new IOException("invalid XML: " + e.getMessage(), e);
        } finally {
            try { r.close(); } catch (Exception ignored) { }
        }
    }

    private static XMLStreamReader reader(byte[] xml) throws IOException {
        try {
            XMLInputFactory factory = XMLInputFactory.newFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            return factory.createXMLStreamReader(new ByteArrayInputStream(xml));
        } catch (Exception e) {
            throw new IOException("invalid XML: " + e.getMessage(), e);
        }
    }

    private static byte[] readZipEntry(Path file, String wanted) throws IOException {
        return readZipEntries(file).get(wanted);
    }

    private static Map<String, byte[]> readZipEntries(Path file) throws IOException {
        Map<String, byte[]> out = new HashMap<>();
        try (InputStream in = Files.newInputStream(file); ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                out.put(entry.getName(), zip.readAllBytes());
            }
        } catch (IOException e) {
            throw new IOException("invalid ZIP/Office document: " + e.getMessage(), e);
        }
        return out;
    }

    static String htmlToText(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?is)<(script|style)\\b[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|li|tr|h[1-6]|section|article|header|footer|blockquote|pre)\\s*>", "\n");
        s = s.replaceAll("(?s)<[^>]+>", " ");
        s = s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'");
        s = s.replaceAll("[\\t\\x0B\\f\\r]+", " ");
        s = s.replaceAll(" *\\n *", "\n");
        s = s.replaceAll("\\n{3,}", "\n\n");
        s = s.replaceAll(" {2,}", " ");
        return s.strip();
    }
}
