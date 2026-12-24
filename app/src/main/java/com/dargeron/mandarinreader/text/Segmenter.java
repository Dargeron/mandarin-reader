package com.dargeron.mandarinreader.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Splits text into words. Runs of Chinese take the cheapest path through the dictionary, where a word's
 * cost is -log of its frequency; everything else is split into words, numbers and single marks.
 */
final class Segmenter {
    /** A slice of the source with its dictionary record, or with a name found in the text. */
    static final class Word {
        final int start;
        final int end;
        final int record;
        final String name;
        int reading;

        Word(int start, int end, int record, String name) {
            this.start = start;
            this.end = end;
            this.record = record;
            this.name = name;
        }

        int length() {
            return end - start;
        }
    }

    private static final int UNKNOWN_COST = 2200;
    private static final int NAME_COST = 1100;
    private final Lexicon lexicon;

    Segmenter(Lexicon lexicon) {
        this.lexicon = lexicon;
    }

    /** @param names known names mapped to their numbered pinyin */
    List<Word> split(String text, Map<String, String> names) {
        List<Word> words = new ArrayList<>(text.length());
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (Character.isWhitespace(cp) || cp == 0xA0 || cp == 0x3000 || Character.getType(cp) == Character.FORMAT) {
                i = next;
            } else if (Chars.isHan(cp)) {
                int end = next;
                while (end < text.length() && Chars.isHan(text.codePointAt(end))) {
                    end += Character.charCount(text.codePointAt(end));
                }
                splitHan(text, i, end, names, words);
                i = end;
            } else if (Chars.isMark(cp)) {
                // Keep …… and —— together: they are one mark.
                while (next < text.length() && text.charAt(next) == cp && (cp == '…' || cp == '—' || cp == '.')) next++;
                words.add(new Word(i, next, Lexicon.NONE, null));
                i = next;
            } else {
                int end = next;
                while (end < text.length() && continues(text, end)) end += Character.charCount(text.codePointAt(end));
                words.add(new Word(i, end, Lexicon.NONE, null));
                i = end;
            }
        }
        return words;
    }

    /** Inside a foreign word or number, including the marks in don't, 3.5 and 10:30. */
    private static boolean continues(String text, int at) {
        int cp = text.codePointAt(at);
        if (Character.isWhitespace(cp) || Chars.isHan(cp)) return false;
        if (!Chars.isMark(cp)) return true;
        return ("'’.,:-".indexOf(cp) >= 0) && at + 1 < text.length() && isLatinOrDigit(text.charAt(at - 1))
                && isLatinOrDigit(text.charAt(at + 1));
    }

    private static boolean isLatinOrDigit(char c) {
        return c < 0x250 && Character.isLetterOrDigit(c);
    }

    private void splitHan(String text, int from, int to, Map<String, String> names, List<Word> out) {
        int n = to - from;
        int[] cost = new int[n + 1];
        int[] back = new int[n + 1];
        int[] record = new int[n + 1];
        java.util.Arrays.fill(cost, 1, n + 1, Integer.MAX_VALUE);
        for (int i = 0; i < n; i++) {
            if (cost[i] == Integer.MAX_VALUE) continue;
            int start = from + i;
            int hash = Lexicon.HASH_SEED;
            int single = Character.charCount(text.codePointAt(start));
            int limit = Math.min(to, start + lexicon.longest);
            for (int end = start + 1; end <= limit; end++) {
                hash = Lexicon.hashNext(hash, text.charAt(end - 1));
                int length = end - start;
                if (length < single) continue;
                int found = lexicon.find(text, start, end, hash);
                int step = found != Lexicon.NONE ? lexicon.cost(found) : length == single ? UNKNOWN_COST : -1;
                if (step >= 0 && cost[i] + step < cost[i + length]) {
                    cost[i + length] = cost[i] + step;
                    back[i + length] = i;
                    record[i + length] = found;
                }
                if (length >= 2 && length <= 4 && !names.isEmpty() && cost[i] + NAME_COST < cost[i + length]
                        && names.containsKey(text.substring(start, end))) {
                    cost[i + length] = cost[i] + NAME_COST;
                    back[i + length] = i;
                    record[i + length] = Lexicon.NONE - 1;
                }
            }
        }
        int at = out.size();
        for (int end = n; end > 0; end = back[end]) {
            int start = from + back[end];
            boolean isName = record[end] == Lexicon.NONE - 1;
            out.add(at, new Word(start, from + end, isName ? Lexicon.NONE : record[end],
                    isName ? names.get(text.substring(start, from + end)) : null));
        }
    }
}
