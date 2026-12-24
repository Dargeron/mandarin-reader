package com.dargeron.mandarinreader.text;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Read-only view of assets/lexicon.bin, which scripts/build_lexicon.py describes. Nothing is parsed or
 * copied up front, so opening costs the same whatever the size. Safe to use from several threads.
 */
public final class Lexicon {
    private static final int MAGIC = 0x324C524D;
    private static final int HEADER = 20;
    private static final int OFFSET_MASK = (1 << 22) - 1;
    private static final int FLAG_ALIAS = 1;
    private static final int FLAG_CLASSIFIER = 2;
    private static final int FLAG_SURNAME = 8;
    static final int HASH_SEED = 0x811C9DC5;
    static final int NONE = -1;

    private final ByteBuffer data;
    private final int slots;
    private final int ruleSlots;
    private final int body;
    final int words;
    final int longest;

    public Lexicon(ByteBuffer source) throws IOException {
        data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        if (data.limit() < HEADER || data.getInt(0) != MAGIC) {
            throw new IOException("The built-in dictionary is missing or damaged.");
        }
        slots = data.getInt(4);
        words = data.getInt(8);
        longest = data.getInt(12);
        ruleSlots = data.getInt(16);
        body = HEADER + 4 * (slots + ruleSlots);
        if (data.limit() <= body) throw new IOException("The built-in dictionary is incomplete.");
    }

    static int hashNext(int hash, char c) {
        return (hash ^ c) * 0x01000193;
    }

    /** Finds text[start, end) given its running hash; returns a record offset or NONE. */
    int find(CharSequence text, int start, int end, int hash) {
        return probe(text, start, end, hash, HEADER, slots, 6);
    }

    int find(CharSequence text, int start, int end) {
        int hash = HASH_SEED;
        for (int i = start; i < end; i++) hash = hashNext(hash, text.charAt(i));
        return find(text, start, end, hash);
    }

    private int probe(CharSequence text, int start, int end, int running, int table, int size, int charsAt) {
        int hash = running ^ (running >>> 15);
        int length = end - start;
        for (int at = hash & (size - 1); ; at = (at + 1) & (size - 1)) {
            int slot = data.getInt(table + 4 * at);
            if (slot == 0) return NONE;
            if (slot >>> 22 != hash >>> 22) continue;
            int record = body + 4 * ((slot & OFFSET_MASK) - 1);
            if (data.getShort(record) != length) continue;
            int i = 0;
            while (i < length && data.getChar(record + charsAt + 2 * i) == text.charAt(start + i)) i++;
            if (i == length) return record;
        }
    }

    int cost(int record) {
        return data.getShort(record + 2) & 0xffff;
    }

    boolean isClassifier(int record) {
        return (data.get(record + 5) & FLAG_CLASSIFIER) != 0;
    }

    boolean isSurname(int record) {
        return (data.get(record + 5) & FLAG_SURNAME) != 0;
    }

    private int resolve(int record) {
        if ((data.get(record + 5) & FLAG_ALIAS) == 0) return record;
        return body + data.getInt(record + 6 + 2 * data.getShort(record));
    }

    int readings(int record) {
        return data.get(resolve(record) + 4) & 0xff;
    }

    /** Numbered syllables such as "ni3 hao3"; a capital marks a proper name. */
    String pinyin(int record, int reading) {
        return string(skipTo(resolve(record), reading), StandardCharsets.US_ASCII);
    }

    String gloss(int record, int reading) {
        int at = skipTo(resolve(record), reading);
        return string(at + 1 + (data.get(at) & 0xff), StandardCharsets.UTF_8);
    }

    /** Index of the reading that matches the given syllables, ignoring case, or NONE. */
    int readingOf(int record, String syllables) {
        for (int i = 0, n = readings(record); i < n; i++) {
            if (pinyin(record, i).equalsIgnoreCase(syllables)) return i;
        }
        return NONE;
    }

    private int skipTo(int record, int reading) {
        int at = record + 6 + 2 * data.getShort(record);
        for (int i = 0; i < reading * 2; i++) at += 1 + (data.get(at) & 0xff);
        return at;
    }

    private String string(int at, java.nio.charset.Charset charset) {
        byte[] bytes = new byte[data.get(at) & 0xff];
        for (int i = 0; i < bytes.length; i++) bytes[i] = data.get(at + 1 + i);
        return new String(bytes, charset);
    }

    /** A context rule as weight * 256 + reading index, or NONE. */
    int rule(CharSequence key) {
        int hash = HASH_SEED;
        for (int i = 0; i < key.length(); i++) hash = hashNext(hash, key.charAt(i));
        int record = probe(key, 0, key.length(), hash, HEADER + 4 * slots, ruleSlots, 4);
        return record == NONE ? NONE : (data.get(record + 3) & 0xff) << 8 | (data.get(record + 2) & 0xff);
    }
}
