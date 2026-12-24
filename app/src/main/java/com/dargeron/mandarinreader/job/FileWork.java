package com.dargeron.mandarinreader.job;

import com.dargeron.mandarinreader.text.Chars;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** One item while a run works on it. Guarded by the runner's lock. */
final class FileWork {
    /** Shorter lines than this mean different things in different places, so their neighbours count too. */
    private static final int STANDS_ALONE = 6;

    final long id;
    final boolean subtitles;
    final String title;
    final String[] text;
    final String[] key;
    final byte[] attempts;
    final boolean[] filled;
    /** Lines waiting to be sent, in order. */
    final TreeSet<Integer> pending = new TreeSet<>();
    int inFlight;
    int filledCount;
    int missing;
    boolean finished;
    /** Lines whose glosses are still to be checked, or null when that pass is not wanted or is over. */
    TreeSet<Integer> unchecked;
    boolean checking;
    boolean englishWanted = true;

    FileWork(Item item, List<Store.Line> lines, Map<String, String> terms) {
        id = item.id;
        title = item.title;
        subtitles = item.kind.equals(Item.SUBTITLES);
        int n = lines.size();
        text = new String[n];
        key = new String[n];
        attempts = new byte[n];
        filled = new boolean[n];
        for (int i = 0; i < n; i++) text[i] = lines.get(i).text();
        for (int i = 0; i < n; i++) {
            key[i] = key(i, terms);
            if (lines.get(i).english() != null) {
                filled[i] = true;
                filledCount++;
            }
        }
    }

    private String key(int i, Map<String, String> terms) {
        StringBuilder value = new StringBuilder(subtitles ? "s1 " : "t1 ").append(text[i]);
        if (Chars.countHan(text[i]) < STANDS_ALONE) {
            value.append("\n<").append(i > 0 ? text[i - 1] : "").append("\n>").append(i + 1 < text.length ? text[i + 1] : "");
        }
        for (Map.Entry<String, String> term : terms.entrySet()) {
            if (text[i].contains(term.getKey())) value.append('\n').append(term.getKey()).append('=').append(term.getValue());
        }
        return hash(value.toString());
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (int i = 0; i < 16; i++) hex.append(String.format("%02x", digest[i]));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean translated() {
        return !englishWanted || filledCount + missing == text.length;
    }

    /** Source lines just before or after a position, as context. */
    List<String> around(int from, int to) {
        List<String> lines = new ArrayList<>();
        for (int i = Math.max(0, from); i < Math.min(text.length, to); i++) lines.add(text[i]);
        return lines;
    }
}
