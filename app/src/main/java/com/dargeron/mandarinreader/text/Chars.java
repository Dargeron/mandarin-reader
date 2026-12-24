package com.dargeron.mandarinreader.text;

/** Character tests shared by the segmenter, the subtitle parsers and the reply checks. */
public final class Chars {
    private static final String OPENING = "“‘「『【（《〈([";
    private static final String NUMERALS = "零〇一二三四五六七八九十百千万萬亿億两兩几幾多每这這那哪半整0123456789";

    private Chars() {}

    public static boolean isHan(int cp) {
        if (cp < 0x2e80) return false;
        if (cp >= 0x4e00 && cp <= 0x9fff) return true;
        return Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
    }

    public static boolean hasHan(CharSequence text) {
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            if (isHan(cp)) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    public static int countHan(CharSequence text) {
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            if (isHan(cp)) count++;
            i += Character.charCount(cp);
        }
        return count;
    }

    static boolean isMark(int cp) {
        return switch (Character.getType(cp)) {
            case Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                 Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                 Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
                 Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true;
            default -> false;
        };
    }

    static boolean isMark(String text) {
        if (text.isEmpty()) return false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (!isMark(cp)) return false;
            i += Character.charCount(cp);
        }
        return true;
    }

    static boolean isOpening(String text) {
        return text.length() == 1 && OPENING.indexOf(text.charAt(0)) >= 0;
    }

    static boolean isNumeral(char c) {
        return NUMERALS.indexOf(c) >= 0;
    }
}
