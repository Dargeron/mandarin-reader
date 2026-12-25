package com.dargeron.mandarinreader.text;

/** Turns numbered syllables ("nu:3 er2") into marked, joined pinyin ("nǚ’ér"). */
public final class Pinyin {
    private static final String[] MARKED = {
            "aāáǎà", "eēéěè", "iīíǐì", "oōóǒò", "uūúǔù", "üǖǘǚǜ"};

    private Pinyin() {}

    public static String join(String numbered) {
        StringBuilder word = new StringBuilder(numbered.length() + 4);
        int start = 0;
        while (start < numbered.length()) {
            int end = numbered.indexOf(' ', start);
            if (end < 0) end = numbered.length();
            if (end > start) {
                // A capital starts a new part of a name: Máo Zédōng.
                if (word.length() > 0 && Character.isUpperCase(numbered.charAt(start))) word.append(' ');
                append(word, numbered.substring(start, end));
            }
            start = end + 1;
        }
        return word.toString();
    }

    /** Each syllable apart: "shì bu shì". */
    public static String spaced(String numbered) {
        StringBuilder line = new StringBuilder(numbered.length() + 4);
        for (String syllable : numbered.split(" ")) {
            StringBuilder one = new StringBuilder();
            append(one, syllable);
            if (line.length() > 0 && !syllable.equals("r5")) line.append(' ');
            line.append(one);
        }
        return line.toString();
    }

    private static void append(StringBuilder word, String syllable) {
        String s = syllable.replace("u:", "ü").replace("U:", "Ü").replace("E^", "Ê").replace("e^", "ê");
        int last = s.length() - 1;
        char digit = s.charAt(last);
        if (last == 0 || digit < '1' || digit > '5' || !isLetter(s.charAt(0))) {
            word.append(s);
            return;
        }
        int tone = digit - '0';
        String letters = s.substring(0, last);
        char first = Character.toLowerCase(letters.charAt(0));
        if (word.length() > 0 && word.charAt(word.length() - 1) != ' ' && (first == 'a' || first == 'e' || first == 'o')) {
            word.append('’');
        }
        int accent = tone == 5 ? -1 : accentAt(letters);
        if (accent < 0) {
            word.append(letters);
            return;
        }
        word.append(letters, 0, accent).append(mark(letters.charAt(accent), tone))
                .append(letters, accent + 1, letters.length());
    }

    private static boolean isLetter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == 'ü' || c == 'Ü' || c == 'ê' || c == 'Ê';
    }

    private static int accentAt(String letters) {
        String lower = letters.toLowerCase(java.util.Locale.ROOT);
        for (char c : new char[]{'a', 'e', 'ê'}) {
            int at = lower.indexOf(c);
            if (at >= 0) return at;
        }
        int at = lower.indexOf("ou");
        if (at >= 0) return at;
        for (int i = lower.length() - 1; i >= 0; i--) {
            if ("iouü".indexOf(lower.charAt(i)) >= 0) return i;
        }
        return lower.length() - 1;
    }

    private static String mark(char vowel, int tone) {
        char lower = Character.toLowerCase(vowel);
        for (String row : MARKED) {
            if (row.charAt(0) != lower) continue;
            char marked = row.charAt(tone);
            return String.valueOf(vowel == lower ? marked : Character.toUpperCase(marked));
        }
        // ê, m, n and ng carry the tone as a combining mark.
        String marks = "\u0304\u0301\u030c\u0300";
        return java.text.Normalizer.normalize("" + vowel + marks.charAt(tone - 1), java.text.Normalizer.Form.NFC);
    }

    /** Writes 不 and 一 with the tones they are spoken in. Other sandhi is never written, as in textbooks. */
    static String spokenTone(String syllable, int nextTone, boolean ordinal) {
        if (syllable.equalsIgnoreCase("bu4") && nextTone == 4) return syllable.charAt(0) + "u2";
        if (syllable.equalsIgnoreCase("yi1") && !ordinal && nextTone > 0) {
            return syllable.charAt(0) + (nextTone == 4 || nextTone == 5 ? "i2" : "i4");
        }
        return syllable;
    }

    static int tone(String syllable) {
        char last = syllable.isEmpty() ? 0 : syllable.charAt(syllable.length() - 1);
        return last >= '1' && last <= '5' ? last - '0' : 0;
    }
}
