package com.dargeron.mandarinreader;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class DocumentImport {
    private static final int MAX_TEXT = 2_000_000;
    private static final int MAX_EPUB_ENTRY = 12_000_000;
    private static final int MAX_EPUB_TEXT = 45_000_000;
    private static final Set<String> BLOCK = new HashSet<>(Arrays.asList(
            "article", "aside", "blockquote", "dd", "div", "dl", "dt", "figcaption",
            "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "li", "main", "p",
            "pre", "section", "td", "th", "tr", "ul", "ol"));

    private DocumentImport() {}

    static JSONObject read(Context context, String name, String mime, InputStream in)
            throws IOException, JSONException {
        String file = name.toLowerCase(Locale.ROOT);
        String title = name.replaceFirst("(?i)\\.(txt|pdf|epub)$", "");
        JSONArray sections = new JSONArray();
        if (file.endsWith(".epub") || "application/epub+zip".equals(mime)) {
            String bookTitle = readEpub(sections, in);
            if (!bookTitle.trim().isEmpty()) title = bookTitle;
        } else if (file.endsWith(".pdf") || "application/pdf".equals(mime)) {
            addSection(sections, "PDF text", readPdf(context, in));
        } else if (file.endsWith(".txt") || "text/plain".equals(mime)) {
            byte[] bytes = readBytes(in, MAX_TEXT);
            String text = new String(bytes, StandardCharsets.UTF_8).replaceFirst("^\\uFEFF", "");
            if (text.indexOf('\0') >= 0 || text.indexOf('\ufffd') >= 0) {
                throw new ImportException("Save your text file as UTF-8 and import it again.");
            }
            addSection(sections, title, text);
        } else {
            throw new ImportException("Choose a TXT, EPUB, or text-based PDF file.");
        }
        if (sections.length() == 0) {
            throw new ImportException("No selectable text was found. Scanned PDFs need OCR first.");
        }
        int length = 0;
        for (int i = 0; i < sections.length(); i++) {
            length += sections.getJSONObject(i).getString("text").length();
            if (length > MAX_TEXT) throw new ImportException("This file has too much text to import at once.");
        }
        return new JSONObject().put("title", title).put("sections", sections);
    }

    private static String readEpub(JSONArray sections, InputStream in)
            throws IOException, JSONException {
        Map<String, byte[]> files = new HashMap<>();
        long textBytes = 0;
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(in)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; zip.closeEntry()) {
                if (++count > 12_000) throw new ImportException("This EPUB contains too many files.");
                String path = entry.getName();
                if (entry.isDirectory() || !path.toLowerCase(Locale.ROOT)
                        .matches(".*\\.(xml|opf|xhtml|html|htm)$")) continue;
                byte[] bytes = readBytes(zip, MAX_EPUB_ENTRY);
                textBytes += bytes.length;
                if (textBytes > MAX_EPUB_TEXT) throw new ImportException("The EPUB text is too large to import.");
                files.put(path, bytes);
            }
        }
        Element container = xml(files.get("META-INF/container.xml")).selectFirst("rootfile");
        if (container == null) throw new ImportException("This EPUB has no readable package file.");
        String opfPath = container.attr("full-path");
        Element opf = xml(files.get(opfPath));
        Element spine = opf.selectFirst("spine");
        if (spine == null) throw new ImportException("This EPUB has no readable chapter list.");

        Map<String, Element> manifest = new HashMap<>();
        for (Element item : opf.select("manifest > item")) manifest.put(item.id(), item);
        int chapter = 0;
        for (Element ref : spine.select("itemref")) {
            if ("no".equals(ref.attr("linear"))) continue;
            Element item = manifest.get(ref.attr("idref"));
            if (item == null || Arrays.asList(item.attr("properties").split("\\s+")).contains("nav")) continue;
            String href = item.attr("href").replace(" ", "%20");
            String documentPath;
            try {
                documentPath = URI.create("/" + opfPath.replace(" ", "%20")).resolve(href).getPath();
                if (documentPath == null || !documentPath.startsWith("/")) continue;
            } catch (IllegalArgumentException e) {
                continue;
            }
            byte[] bytes = files.get(documentPath.substring(1));
            if (bytes == null) continue;
            org.jsoup.nodes.Document page = Jsoup.parse(new String(bytes, StandardCharsets.UTF_8));
            page.select("script, style, nav, rt, rp, [hidden], [aria-hidden=true]").remove();
            Element heading = page.selectFirst("h1, h2, h3");
            String label = heading == null ? "Section " + (chapter + 1) : heading.text();
            StringBuilder text = new StringBuilder();
            appendText(page.body(), text);
            if (addSection(sections, label, text.toString())) chapter++;
        }
        Element title = opf.selectFirst("metadata > dc|title, metadata > title");
        return title == null ? "" : title.text();
    }

    private static Element xml(byte[] bytes) throws ImportException {
        if (bytes == null) throw new ImportException("This EPUB has missing package information.");
        return Jsoup.parse(new String(bytes, StandardCharsets.UTF_8), "", Parser.xmlParser());
    }

    private static void appendText(Node node, StringBuilder out) {
        if (node instanceof TextNode text) {
            out.append(text.text());
            return;
        }
        String tag = node.normalName();
        if ("br".equals(tag)) out.append('\n');
        if (BLOCK.contains(tag)) out.append('\n');
        for (Node child : node.childNodes()) appendText(child, out);
        if (BLOCK.contains(tag)) out.append('\n');
    }

    private static String readPdf(Context context, InputStream in) throws IOException {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        byte[] bytes = readBytes(in, 50_000_000);
        try (PDDocument document = PDDocument.load(bytes)) {
            if (!document.getCurrentAccessPermission().canExtractContent()) {
                throw new ImportException("This PDF restricts text extraction.");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.setParagraphEnd("\n");
            String raw = stripper.getText(document);
            // PDF extraction emits one line per physical row. Join likely Mandarin line wraps.
            return raw.replaceAll("(?<=[\\p{IsHan}，、：；])\\h*\\R\\h*(?=[\\p{IsHan}])", "");
        } catch (com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
            throw new ImportException("This PDF is password protected.");
        }
    }

    private static boolean addSection(JSONArray sections, String title, String raw)
            throws JSONException, ImportException {
        String text = raw.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("\\h*\\n\\h*", "\n").replaceAll("\\n{3,}", "\n\n").trim();
        if (text.isEmpty()) return false;
        if (text.length() > MAX_TEXT) throw new ImportException("This section has too much text to import at once.");
        sections.put(new JSONObject().put("title", title).put("text", text));
        return true;
    }

    static byte[] readBytes(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = in.read(buffer)) != -1; ) {
            if (output.size() + count > limit) {
                throw new ImportException("This file is too large to read at once.");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    static final class ImportException extends IOException {
        ImportException(String message) { super(message); }
    }
}
