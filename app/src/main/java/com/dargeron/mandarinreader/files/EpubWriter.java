package com.dargeron.mandarinreader.files;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Writes a study EPUB chapter by chapter, so that a long book never sits in memory as a whole. */
public final class EpubWriter implements Closeable {
    private static final String XML = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n";
    private static final String CSS = "body{line-height:1.5} .sentence{margin:1.1em 0;break-inside:avoid}p{margin:.2em 0}"
            + ".pinyin,.gloss{color:#2b4c8c}.gloss span{color:#3e4143}.source{font-size:.92em}";

    private final ZipOutputStream zip;
    private final String title;
    private final List<String> chapters = new ArrayList<>();
    private StringBuilder page;

    public EpubWriter(OutputStream out, String title) throws IOException {
        this.title = title;
        zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
        // The type comes first and uncompressed, so that a reader can recognise the file from its first bytes.
        byte[] type = "application/epub+zip".getBytes(StandardCharsets.US_ASCII);
        ZipEntry entry = new ZipEntry("mimetype");
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(type.length);
        CRC32 crc = new CRC32();
        crc.update(type);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(type);
        zip.closeEntry();
        put("META-INF/container.xml", XML + "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">"
                + "<rootfiles><rootfile full-path=\"EPUB/book.opf\" media-type=\"application/oebps-package+xml\" /></rootfiles></container>");
        put("EPUB/reader.css", CSS);
    }

    public void chapter(String name, String note) throws IOException {
        endChapter();
        String shown = name.isBlank() ? title : name;
        chapters.add(shown);
        page = new StringBuilder(head(shown)).append("<h1>").append(escape(shown)).append("</h1>");
        if (!note.isEmpty()) page.append("<p class=\"source\">").append(escape(note)).append("</p>");
    }

    /** @param original the Chinese, or null to leave it out */
    public void sentence(String original, String pinyin, String gloss, String english) {
        page.append("<div class=\"sentence\">");
        if (original != null) page.append("<p class=\"source\" xml:lang=\"zh\">").append(escape(original)).append("</p>");
        page.append("<p class=\"pinyin\" xml:lang=\"zh-Latn\">").append(escape(pinyin)).append("</p><p class=\"gloss\">")
                .append(escape(gloss).replaceAll("\\[[^\\]]*]", "<span>$0</span>")).append("</p><p class=\"english\">")
                .append(escape(english)).append("</p></div>");
    }

    private void endChapter() throws IOException {
        if (page == null) return;
        put("EPUB/chapter-" + chapters.size() + ".xhtml", page.append("</body></html>").toString());
        page = null;
    }

    /** Adds the table of contents and the package file. Without this the EPUB is not valid. */
    public void finish() throws IOException {
        endChapter();
        StringBuilder nav = new StringBuilder(head("Contents")).append("<nav epub:type=\"toc\" id=\"toc\"><h1>Contents</h1><ol>");
        StringBuilder manifest = new StringBuilder();
        StringBuilder spine = new StringBuilder();
        for (int i = 1; i <= chapters.size(); i++) {
            nav.append("<li><a href=\"chapter-").append(i).append(".xhtml\">").append(escape(chapters.get(i - 1))).append("</a></li>");
            manifest.append("<item id=\"chapter-").append(i).append("\" href=\"chapter-").append(i)
                    .append(".xhtml\" media-type=\"application/xhtml+xml\" />");
            spine.append("<itemref idref=\"chapter-").append(i).append("\" />");
        }
        put("EPUB/nav.xhtml", nav.append("</ol></nav></body></html>").toString());
        put("EPUB/book.opf", XML + "<package version=\"3.0\" xmlns=\"http://www.idpf.org/2007/opf\" unique-identifier=\"book-id\">"
                + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"book-id\">urn:uuid:" + UUID.randomUUID()
                + "</dc:identifier><dc:title>" + escape(title) + "</dc:title><dc:language>en</dc:language><dc:language>zh-Latn</dc:language>"
                + "<meta property=\"dcterms:modified\">" + Instant.now().truncatedTo(ChronoUnit.SECONDS) + "</meta></metadata>"
                + "<manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\" />"
                + "<item id=\"css\" href=\"reader.css\" media-type=\"text/css\" />" + manifest + "</manifest><spine>" + spine
                + "</spine></package>");
        zip.finish();
    }

    private static String head(String title) {
        return XML + "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"en\" lang=\"en\">"
                + "<head><title>" + escape(title) + "</title><link rel=\"stylesheet\" href=\"reader.css\" /></head><body>";
    }

    private void put(String path, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            switch (cp) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> {
                    // Control characters and lone surrogates are not allowed in XML at all.
                    boolean allowed = cp == 9 || cp == 10 || cp == 13 || cp >= 0x20 && cp <= 0xD7FF || cp >= 0xE000 && cp <= 0xFFFD || cp >= 0x10000;
                    if (allowed) out.appendCodePoint(cp);
                }
            }
        }
        return out.toString();
    }

    @Override public void close() throws IOException {
        zip.close();
    }
}
