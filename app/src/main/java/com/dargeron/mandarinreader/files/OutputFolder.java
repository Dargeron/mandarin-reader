package com.dargeron.mandarinreader.files;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The folder that finished subtitles go to, and folders that subtitles are taken from. */
public final class OutputFolder {
    private static final String SUBRIP = "application/x-subrip";
    private static final String PART = ".part";
    private static final int DEEPEST = 3;
    private static final int MOST_FILES = 500;

    private final ContentResolver resolver;
    private final Uri tree;

    public OutputFolder(Context context, Uri tree) {
        resolver = context.getContentResolver();
        this.tree = tree;
    }

    public record Entry(Uri uri, String name, String mime) {}

    /**
     * Writes a file so that it only gets its real name once it is complete.
     *
     * @param previous the file that this app wrote for the same item before, which it may replace, or null
     */
    public Uri write(String name, String text, Uri previous) throws IOException {
        Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri part = null;
        try {
            part = DocumentsContract.createDocument(resolver, folder, "application/octet-stream", name + PART);
            if (part == null) throw new IOException("no document");
            try (OutputStream out = resolver.openOutputStream(part, "wt")) {
                if (out == null) throw new IOException("no stream");
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (previous != null) delete(previous);
            try {
                Uri renamed = DocumentsContract.renameDocument(resolver, part, name);
                return renamed == null ? part : renamed;
            } catch (UnsupportedOperationException | FileNotFoundException | IllegalStateException cannotRename) {
                // Some cloud folders have no rename. Write under the real name and tidy up if that fails.
                delete(part);
                part = DocumentsContract.createDocument(resolver, folder, SUBRIP, name);
                if (part == null) throw new IOException("no document");
                try (OutputStream out = resolver.openOutputStream(part, "wt")) {
                    if (out == null) throw new IOException("no stream");
                    out.write(text.getBytes(StandardCharsets.UTF_8));
                }
                return part;
            }
        } catch (IOException | RuntimeException e) {
            if (part != null) delete(part);
            throw new IOException("The files could not be written to the output folder. Choose the folder again, then save.", e);
        }
    }

    private void delete(Uri document) {
        try {
            DocumentsContract.deleteDocument(resolver, document);
        } catch (FileNotFoundException | RuntimeException gone) {
            // Already moved or deleted by the user.
        }
    }

    /** Subtitles in this folder and a few levels below, by name, without the files that this app makes. */
    public List<Entry> subtitles() throws IOException {
        List<Entry> found = new ArrayList<>();
        try {
            collect(DocumentsContract.getTreeDocumentId(tree), 0, found);
        } catch (RuntimeException e) {
            throw new IOException("This folder cannot be read.", e);
        }
        found.sort((a, b) -> compareNatural(a.name(), b.name()));
        return found;
    }

    private void collect(String parent, int depth, List<Entry> found) {
        List<String> folders = new ArrayList<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
        try (Cursor cursor = resolver.query(children, new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (cursor != null && cursor.moveToNext() && found.size() < MOST_FILES) {
                String name = cursor.getString(1);
                if (Document.MIME_TYPE_DIR.equals(cursor.getString(2))) folders.add(cursor.getString(0));
                else if (name != null && isSource(name)) {
                    found.add(new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)), name, cursor.getString(2)));
                }
            }
        }
        if (depth < DEEPEST) for (String folder : folders) collect(folder, depth + 1, found);
    }

    static boolean isSource(String name) {
        return com.dargeron.mandarinreader.subs.SubtitleReader.isSubtitleName(name) && !name.startsWith(".")
                && !name.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(pinyin|pinyin-gloss|english)( \\(\\d+\\))?\\.srt");
    }

    /** Episode 2 before Episode 10. */
    public static int compareNatural(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i);
            char y = b.charAt(j);
            if (isDigit(x) && isDigit(y)) {
                int si = i;
                int sj = j;
                while (i < a.length() && isDigit(a.charAt(i))) i++;
                while (j < b.length() && isDigit(b.charAt(j))) j++;
                String p = a.substring(si, i).replaceFirst("^0+(?=.)", "");
                String q = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                int order = p.length() != q.length() ? Integer.compare(p.length(), q.length()) : p.compareTo(q);
                if (order != 0) return order;
            } else {
                int order = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
                if (order != 0) return order;
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }
}
