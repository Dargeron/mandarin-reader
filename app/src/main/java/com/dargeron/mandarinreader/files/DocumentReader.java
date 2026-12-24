package com.dargeron.mandarinreader.files;

import android.content.Context;

import com.dargeron.mandarinreader.text.Chars;
import com.dargeron.mandarinreader.text.TextDecoder;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** Reads the text of a TXT, EPUB or PDF file. Large files go through a temporary copy, not through memory. */
public final class DocumentReader {
    public static final int MAX_TEXT = 4_000_000;
    private static final int MAX_TEXT_BYTES = 16_000_000;
    private static final long MAX_FILE = 400_000_000L;
    private static final int MAX_PAGE = 12_000_000;
    private static final Set<String> BLOCK = new HashSet<>(Arrays.asList(
            "article", "aside", "blockquote", "dd", "div", "dl", "dt", "figcaption", "footer", "h1", "h2", "h3", "h4",
            "h5", "h6", "header", "li", "main", "p", "pre", "section", "td", "th", "tr", "ul", "ol"));
    private static final Pattern CHAPTER = Pattern.compile(
            "(?m)^[ \\t\\u3000]*(第[0-9０-９零〇一二两三四五六七八九十百千]{1,9}[章回节節卷部集][^\\n。！？]{0,40}|序章|楔子|尾声|番外[^\\n。]{0,20})[ \\t\\u3000]*$");

    private DocumentReader() {}

    public record Section(String title, String text) {}

    public record Book(String title, List<Section> sections) {}

    /** An import problem that the user can act on. */
    public static final class ImportException extends IOException {
        public ImportException(String message) {
            super(message);
        }
    }

    public static Book read(Context context, String name, String mime, InputStream in) throws IOException {
        String file = name.toLowerCase(Locale.ROOT);
        String title = name.replaceFirst("(?i)\\.(txt|pdf|epub)$", "");
        List<Section> sections;
        if (file.endsWith(".epub") || "application/epub+zip".equals(mime)) {
            File copy = copy(context, in);
            try {
                Epub epub = new Epub(copy);
                sections = epub.sections;
                if (!epub.title.isBlank()) title = epub.title;
            } catch (ZipException e) {
                throw new ImportException("This EPUB is damaged and cannot be opened.");
            } finally {
                copy.delete();
            }
        } else if (file.endsWith(".pdf") || "application/pdf".equals(mime)) {
            File copy = copy(context, in);
            try {
                sections = chapters("Whole text", pdf(context, copy));
            } finally {
                copy.delete();
            }
        } else if (file.endsWith(".txt") || mime != null && mime.startsWith("text/")) {
            String text = TextDecoder.decode(bytes(in, MAX_TEXT_BYTES));
            if (text == null) throw new ImportException("The encoding of this file is not known. Save it as UTF-8 and import it again.");
            sections = chapters("Whole text", text);
        } else {
            throw new ImportException("This kind of file cannot be read. Choose a TXT, EPUB or PDF file.");
        }
        return checked(title, sections);
    }

    /** Pasted or edited text. */
    public static Book fromText(String title, String text) throws ImportException {
        return checked(title, chapters("Whole text", text));
    }

    private static Book checked(String title, List<Section> sections) throws ImportException {
        long length = 0;
        boolean chinese = false;
        for (Section section : sections) {
            length += section.text().length();
            chinese |= Chars.hasHan(section.text());
        }
        if (length == 0) throw new ImportException("No text was found. A scanned PDF needs text recognition (OCR) first.");
        if (!chinese) throw new ImportException("No Chinese text was found in this file.");
        if (length > MAX_TEXT) throw new ImportException("This text is too long: over four million characters.");
        return new Book(title, sections);
    }

    /** Divides a plain text at headings such as 第三章, if it has several. */
    static List<Section> chapters(String title, String raw) {
        String text = tidy(raw);
        List<Section> sections = new ArrayList<>();
        if (text.isEmpty()) return sections;
        List<int[]> headings = new ArrayList<>();
        Matcher heading = CHAPTER.matcher(text);
        while (heading.find()) headings.add(new int[]{heading.start(), heading.end()});
        if (headings.size() < 3) {
            sections.add(new Section(title, text));
            return sections;
        }
        add(sections, "Opening", text.substring(0, headings.get(0)[0]));
        for (int i = 0; i < headings.size(); i++) {
            int end = i + 1 < headings.size() ? headings.get(i + 1)[0] : text.length();
            // A table of contents lists the headings one after another; only one with text under it is a chapter.
            if (text.substring(headings.get(i)[1], end).isBlank()) continue;
            add(sections, text.substring(headings.get(i)[0], headings.get(i)[1]).strip(), text.substring(headings.get(i)[0], end));
        }
        return sections;
    }

    private static void add(List<Section> sections, String title, String raw) {
        String text = tidy(raw);
        if (!text.isEmpty()) sections.add(new Section(title, text));
    }

    private static String tidy(String raw) {
        return ordinary(raw).replace("\r\n", "\n").replace('\r', '\n').replaceAll("[ \\t\\u00a0\\u3000]*\\n[ \\t\\u00a0\\u3000]*", "\n")
                .replaceAll("\\n{3,}", "\n\n").strip();
    }

    /** Many PDFs encode 子 and 里 as the look-alike radicals ⼦ and ⾥, which no dictionary knows. */
    static String ordinary(String text) {
        StringBuilder out = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean lookAlike = c >= 0x2E80 && c <= 0x2FDF || c >= 0xF900 && c <= 0xFAFF;
            if (lookAlike && out == null) out = new StringBuilder(text.length()).append(text, 0, i);
            if (lookAlike) out.append(java.text.Normalizer.normalize(String.valueOf(c), java.text.Normalizer.Form.NFKC));
            else if (out != null) out.append(c);
        }
        return out == null ? text : out.toString();
    }

    private static String pdf(Context context, File file) throws IOException {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        MemoryUsageSetting memory = MemoryUsageSetting.setupMixed(20_000_000).setTempDir(context.getCacheDir());
        try (PDDocument document = PDDocument.load(file, memory)) {
            if (!document.getCurrentAccessPermission().canExtractContent()) {
                throw new ImportException("This PDF does not allow its text to be copied.");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return joinRows(stripper.getText(document));
        } catch (InvalidPasswordException e) {
            throw new ImportException("This PDF is protected with a password.");
        }
    }

    /**
     * A PDF has one line for each printed row. Joins a row to the next if it runs to the edge of the column
     * without ending a sentence; a short row, such as a heading, stands alone.
     */
    static String joinRows(String text) {
        List<String> rows = new ArrayList<>();
        for (String row : text.split("\\R")) if (!row.isBlank()) rows.add(row.strip());
        List<Integer> lengths = new ArrayList<>();
        for (String row : rows) lengths.add(row.length());
        lengths.sort(null);
        int full = lengths.isEmpty() ? 0 : lengths.get(lengths.size() * 4 / 5) * 6 / 10;
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < rows.size(); i++) {
            String row = rows.get(i);
            out.append(row);
            if (i + 1 == rows.size()) break;
            char last = row.charAt(row.length() - 1);
            boolean runsOn = row.length() >= full && "。！？!?…”」』：:".indexOf(last) < 0;
            if (!runsOn) out.append('\n');
            else if (last < 0x2e80 && rows.get(i + 1).charAt(0) < 0x2e80) out.append(' ');
        }
        return out.toString();
    }

    private static File copy(Context context, InputStream in) throws IOException {
        File file = File.createTempFile("import", null, context.getCacheDir());
        try (OutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[65_536];
            long total = 0;
            for (int n; (n = in.read(buffer)) != -1; ) {
                total += n;
                if (total > MAX_FILE) throw new ImportException("This file is too large.");
                out.write(buffer, 0, n);
            }
            return file;
        } catch (IOException e) {
            file.delete();
            throw e;
        }
    }

    public static byte[] bytes(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16_384];
        for (int n; (n = in.read(buffer)) != -1; ) {
            if (out.size() + n > limit) throw new ImportException("This file is too large.");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** The chapters of an EPUB in reading order, with the names that its table of contents gives them. */
    static final class Epub {
        final List<Section> sections = new ArrayList<>();
        String title = "";
        private final ZipFile zip;

        Epub(File file) throws IOException {
            try (ZipFile open = new ZipFile(file)) {
                zip = open;
                read();
            }
        }

        private void read() throws IOException {
            Element container = xml("META-INF/container.xml");
            Element root = container == null ? null : container.selectFirst("rootfile");
            if (root == null) throw new ImportException("This EPUB has no readable package file.");
            String packagePath = root.attr("full-path");
            Element opf = xml(packagePath);
            Element spine = opf == null ? null : opf.selectFirst("spine");
            if (spine == null) throw new ImportException("This EPUB has no readable list of chapters.");
            Element name = opf.selectFirst("metadata > dc|title, metadata > title");
            if (name != null) title = name.text();

            Map<String, Element> manifest = new HashMap<>();
            for (Element item : opf.select("manifest > item")) manifest.put(item.id(), item);
            Map<String, String> labels = labels(packagePath, manifest, spine.attr("toc"));
            long length = 0;
            int unreadable = 0;
            for (Element reference : spine.select("itemref")) {
                Element item = manifest.get(reference.attr("idref"));
                if (item == null || "no".equals(reference.attr("linear")) || isNavigation(item)) continue;
                String path = resolve(packagePath, item.attr("href"));
                Document page = page(path);
                if (page == null) {
                    unreadable++;
                    continue;
                }
                page.select("script, style, nav, rt, rp, [hidden], [aria-hidden=true]").remove();
                StringBuilder text = new StringBuilder();
                append(page.body(), text);
                Element heading = page.selectFirst("h1, h2, h3");
                String label = labels.getOrDefault(path, heading == null ? "" : heading.text());
                add(sections, label.isBlank() ? "Section " + (sections.size() + 1) : label, text.toString());
                length += text.length();
                if (length > MAX_TEXT) throw new ImportException("This book is too long: over four million characters.");
            }
            if (sections.isEmpty() && (unreadable > 0 || zip.getEntry("META-INF/rights.xml") != null
                    || zip.getEntry("META-INF/encryption.xml") != null)) {
                throw new ImportException("This EPUB is copy-protected, so its text cannot be read.");
            }
        }

        private static boolean isNavigation(Element item) {
            return Arrays.asList(item.attr("properties").split("\\s+")).contains("nav");
        }

        private Map<String, String> labels(String packagePath, Map<String, Element> manifest, String ncxId) throws IOException {
            Map<String, String> labels = new HashMap<>();
            for (Element item : manifest.values()) {
                String path = resolve(packagePath, item.attr("href"));
                if (isNavigation(item)) {
                    Document nav = page(path);
                    if (nav == null) continue;
                    for (Element link : nav.select("nav a[href]")) labels.putIfAbsent(resolve(path, link.attr("href")), link.text());
                } else if (item.id().equals(ncxId) || item.attr("media-type").contains("dtbncx")) {
                    Element ncx = xml(path);
                    if (ncx == null) continue;
                    for (Element point : ncx.select("navPoint")) {
                        Element text = point.selectFirst("navLabel > text");
                        Element content = point.selectFirst("content");
                        if (text != null && content != null) labels.putIfAbsent(resolve(path, content.attr("src")), text.text());
                    }
                }
            }
            return labels;
        }

        private byte[] entry(String path) throws IOException {
            ZipEntry entry = zip.getEntry(path);
            if (entry == null) return null;
            try (InputStream in = zip.getInputStream(entry)) {
                return bytes(in, MAX_PAGE);
            }
        }

        private Element xml(String path) throws IOException {
            byte[] bytes = entry(path);
            return bytes == null ? null : Jsoup.parse(new java.io.ByteArrayInputStream(bytes), null, "", Parser.xmlParser());
        }

        private Document page(String path) throws IOException {
            byte[] bytes = entry(path);
            return bytes == null ? null : Jsoup.parse(new java.io.ByteArrayInputStream(bytes), null, "");
        }

        /** Resolves a link inside the archive, without its fragment. */
        static String resolve(String from, String link) {
            String target = link.replaceFirst("[#?].*$", "");
            try {
                target = URLDecoder.decode(target.replace("+", "%2B"), "UTF-8");
            } catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) {
                // Not encoded after all: take it as it is.
            }
            Deque<String> parts = new ArrayDeque<>();
            int slash = from.lastIndexOf('/');
            String path = target.startsWith("/") ? target : from.substring(0, slash + 1) + target;
            for (String part : path.split("/")) {
                if (part.equals("..")) parts.pollLast();
                else if (!part.isEmpty() && !part.equals(".")) parts.addLast(part);
            }
            return String.join("/", parts);
        }

        private static void append(Node node, StringBuilder out) {
            if (node instanceof TextNode text) {
                out.append(text.text());
                return;
            }
            String tag = node.normalName();
            boolean block = BLOCK.contains(tag);
            if (block || tag.equals("br")) out.append('\n');
            for (Node child : node.childNodes()) append(child, out);
            if (block) out.append('\n');
        }
    }
}
